package com.seltran.auto.wf.executor
import android.content.Context
import com.seltran.auto.JsSandbox
import com.seltran.auto.wf.data.NotesRepository
import com.seltran.auto.wf.data.RunStore
import com.seltran.auto.wf.data.WorkflowRepository
import com.seltran.auto.wf.data.model.FlowNode
import com.seltran.auto.wf.data.model.NodeType
import com.seltran.auto.wf.data.model.Workflow
import com.seltran.auto.wf.platform.Device
import com.seltran.data.SettingsStore
import com.seltran.net.OpenAiClient
import com.seltran.net.ToolDispatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Random
import java.util.UUID

/**
 * 工作流执行引擎（状态机解释器）。
 * 把工作流当作一张有向图来解释执行：
 *  - 从 start 节点进入，沿 next / onError / branches / children 边推进；
 *  - 支持顺序、CONDITION 分支、SWITCH 多路、LOOP 循环、PARALLEL 并行扇出；
 *  - 每个节点执行失败可经 onError 边恢复；没有恢复则整次运行失败；
 *  - 变量（vars）贯穿全程，参数支持 ${var} 替换；CONDITION/LOOP 用表达式求值；
 *  - 运行过程写入 RunStore（runs.json），进程死亡后仍可回看；
 *  - 本地「运行」按钮与 ACI wf_trigger 共用同一入口。
 */
object WorkflowEngine {

    private lateinit var appCtx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    /** 入队一次运行（异步）。返回 runId，供调用方轮询 wf_run_status。 */
    fun run(wfId: String, inputs: Map<String, String> = emptyMap()): String {
        val runId = UUID.randomUUID().toString()
        scope.launch { execute(wfId, runId, inputs) }
        return runId
    }

    private suspend fun execute(wfId: String, runId: String, inputs: Map<String, String>) {
        val wf = WorkflowRepository.get(wfId)
        if (wf == null) {
            RunStore.start(runId, wfId, "?", inputs)
            RunStore.finish(runId, "failed", "workflow not found: $wfId", System.currentTimeMillis())
            return
        }
        if (!wf.enabled) {
            RunStore.start(runId, wfId, wf.name, inputs)
            RunStore.finish(runId, "failed", "workflow 已停用，未执行", System.currentTimeMillis())
            return
        }

        val nodeMap = wf.nodes.associateBy { it.id }
        val vars = LinkedHashMap<String, String>().apply {
            wf.variables.forEach { put(it.name, it.default) }
            putAll(inputs)
        }
        val log = StringBuilder()
        RunStore.start(runId, wfId, wf.name, inputs)
        log.appendLine("运行开始 · 输入: ${if (vars.isEmpty()) "(无)" else vars.entries.joinToString { "${it.key}=${it.value}" }}")
        log.appendLine("隐式变量：\${last}=上一节点结果 · \${http_body}/\${http_status}=最近一次 HTTP · \${loop}=循环当前轮次")

        val failed = execChain(wf.start.ifBlank { wf.nodes.firstOrNull()?.id }, vars, log, nodeMap, null, LinkedHashSet())

        val status = if (failed) "failed" else "success"
        val finishedAt = System.currentTimeMillis()
        log.appendLine(if (failed) "运行结束 · 失败" else "运行结束 · 成功")
        val logText = log.toString().trim()
        RunStore.finish(runId, status, logText, finishedAt)
        WorkflowRepository.updateRun(wfId, status, logText, runId)
    }

    /**
     * 从 startId 开始解释执行一条链，返回本次是否失败。
     * stopAt 非 null 时，遇到 next == stopAt 即停止（用于 LOOP/PARALLEL 子图回边）。
     */
    private suspend fun execChain(
        startId: String?,
        vars: MutableMap<String, String>,
        log: StringBuilder,
        nodeMap: Map<String, FlowNode>,
        stopAt: String?,
        visited: MutableSet<String>
    ): Boolean {
        var currentId = startId
        var localFailed = false
        var guard = 0
        val maxSteps = 5000

        while (currentId != null && currentId != stopAt) {
            if (guard++ > maxSteps) {
                log.appendLine("✗ 步数超过上限 $maxSteps，疑似死循环，已中止")
                return true
            }
            val node = nodeMap[currentId]
            if (node == null) {
                log.appendLine("✗ 节点不存在: $currentId")
                return true
            }
            if (!visited.add(currentId) && node.type != NodeType.LOOP) {
                log.appendLine("⚠ 检测到环（非 LOOP）: $currentId，已停止以避免死循环")
                break
            }

            val label = when (node.type) {
                NodeType.CONDITION -> "CONDITION ${node.params["expr"] ?: ""}"
                NodeType.SWITCH -> "SWITCH ${node.params["value"] ?: ""}"
                NodeType.LOOP -> "LOOP[${node.params["mode"] ?: "count"}]"
                NodeType.PARALLEL -> "PARALLEL ×${node.children.size}"
                NodeType.AI -> "AI ${(node.params["prompt"] ?: "").take(8)}"
                else -> node.type.value.uppercase()
            }
            log.appendLine("▶ $label (${node.id})")

            val outcome = runNode(node, vars, log)
            if (!outcome.ok) {
                log.appendLine("  ✗ ${node.type.value} 失败: ${outcome.error}")
                val errNext = node.onError
                if (errNext != null) {
                    log.appendLine("  ↳ onError → $errNext")
                    currentId = errNext
                    continue
                } else {
                    localFailed = true
                    break
                }
            }

            currentId = when (node.type) {
                NodeType.CONDITION -> {
                    val expr = node.params["expr"] ?: ""
                    val branch = if (Expression.eval(expr, vars)) "true" else "false"
                    log.appendLine("  CONDITION → $branch")
                    node.branches[branch] ?: node.branches["default"] ?: node.next
                }
                NodeType.SWITCH -> {
                    val value = Expression.substitute(node.params["value"] ?: "", vars)
                    log.appendLine("  SWITCH value=$value")
                    node.branches[value] ?: node.branches["default"] ?: node.next
                }
                NodeType.LOOP -> {
                    val mode = (node.params["mode"] ?: "count").lowercase()
                    val counterKey = "__loop_${node.id}"
                    val cnt = (vars[counterKey]?.toIntOrNull() ?: 0) + 1
                    vars[counterKey] = cnt.toString()
                    // 当前是第几轮：while 模式写条件时唯一能引用的轮次变量（否则没法自增）
                    vars["loop"] = cnt.toString()
                    var bad = false
                    val cont: Boolean = if (mode == "while") {
                        val expr = node.params["while"] ?: ""
                        val max = node.params["max"]?.toIntOrNull() ?: 1000
                        if (expr.isBlank()) {
                            log.appendLine("  ✗ LOOP[while] 缺少 while 条件表达式（例：i < 5），已中止")
                            bad = true; false
                        } else if (cnt > max) {
                            log.appendLine("  ⚠ LOOP[while] 已迭代 $max 次（max），强制走 exit")
                            false
                        } else Expression.eval(expr, vars)
                    } else {
                        // 🔴 count 缺失时以前默认 Int.MAX_VALUE：循环体早就跑完了，
                        //    节点还是一遍遍回到自己，直到 5000 步护栏掐断 ——
                        //    用户实测的 loop「原地空转」根因就在这一行。宁可报错也不空转。
                        val raw = node.params["count"] ?: node.params["times"]
                        val limit = raw?.toIntOrNull()
                        if (limit == null || limit <= 0) {
                            log.appendLine(
                                "  ✗ LOOP[count] 缺少有效次数：count（或 times）读到「${raw ?: "空"}」。" +
                                    "不给次数会无限空转，已中止",
                            )
                            bad = true; false
                        } else cnt <= limit
                    }
                    if (bad) localFailed = true
                    val branch = if (cont) "body" else "exit"
                    log.appendLine("  LOOP #$cnt ($mode) → $branch")
                    if (cont) {
                        val body = node.branches["body"] ?: node.children.firstOrNull()
                        if (body == null) {
                            // 只写 next 不写 branches.body = 没有循环体。这里必须明说，
                            // 否则现象就是"原地空转到死循环护栏"，根本看不出缺东西。
                            log.appendLine(
                                "  ✗ LOOP 没有循环体：请写 branches{\"body\":\"<首节点id>\"}" +
                                    "（或 children:[\"<首节点id>\"]），exit 用 branches.exit 或 next。已中止",
                            )
                            localFailed = true
                            vars.remove(counterKey)
                            node.branches["exit"] ?: node.next
                        } else if (execChain(body, vars, log, nodeMap, node.id, LinkedHashSet())) {
                            // 循环体出错就不再往下数：否则会连着失败 N 次，日志全是噪声
                            log.appendLine("  ↯ 循环体执行失败，跳出循环")
                            localFailed = true
                            vars.remove(counterKey)
                            node.branches["exit"] ?: node.next
                        } else {
                            node.id // 回到本节点继续循环
                        }
                    } else {
                        // 退出时清计数器：同一个 loop 被第二次进入应重新从 1 数起
                        vars.remove(counterKey)
                        node.branches["exit"] ?: node.next
                    }
                }
                NodeType.PARALLEL -> {
                    val childVars = node.children.map { LinkedHashMap(vars) }
                    val results = withContext(Dispatchers.Default) {
                        node.children.mapIndexed { idx, childId ->
                            async {
                                execChain(childId, childVars[idx], log, nodeMap, node.id, LinkedHashSet())
                            }
                        }.awaitAll()
                    }
                    if (results.any { it }) localFailed = true
                    node.next
                }
                else -> node.next
            }
        }
        return localFailed
    }

    private data class Outcome(val ok: Boolean, val error: String = "")

    /**
     * 简易 JSON 路径取值：按 "." 分隔逐级下钻（数组用数字下标）。
     * 例：path="data.0.name" → root.data[0].name。命中返回其字符串；对象/数组返回整段 toString。
     */
    private fun jsonPath(root: Any?, path: String): String? {
        var cur: Any? = root
        for (seg in path.split(".")) {
            if (seg.isBlank()) continue
            // 🔴 必须先取一份局部 val：直接 when(cur) 时 Kotlin 会因 "cur 被可变的
            //    when 分支捕获" 拒绝 smart cast（报 captured by a changing closure）。
            val c: Any? = cur
            cur = when (c) {
                is org.json.JSONObject -> c.opt(seg)
                is org.json.JSONArray -> seg.toIntOrNull()?.let { c.opt(it) }
                else -> null
            }
        }
        return when (cur) {
            null -> null
            is org.json.JSONObject, is org.json.JSONArray -> cur.toString()
            else -> cur.toString()
        }
    }

    private suspend fun runNode(node: FlowNode, vars: MutableMap<String, String>, log: StringBuilder): Outcome {
        val p = node.params.mapValues { (_, v) -> Expression.substitute(v, vars) }
        return try {
            when (node.type) {
                NodeType.HTTP -> {
                    val url = p["url"] ?: throw IllegalArgumentException("HTTP 缺少 url")
                    val method = (p["method"] ?: "GET")
                    val headers = p["headers"] ?: "{}"
                    val body = p["body"] ?: ""
                    // 简易 HTTP 实现（替代 HttpCapability）
                    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = method.uppercase()
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    try {
                        val parsedHeaders = org.json.JSONObject(headers)
                        for (key in parsedHeaders.keys()) {
                            conn.setRequestProperty(key, parsedHeaders.getString(key))
                        }
                    } catch (_: Exception) {}
                    if (method.uppercase() in listOf("POST", "PUT", "PATCH")) {
                        conn.doOutput = true
                        conn.outputStream.write(body.toByteArray())
                    }
                    val code = conn.responseCode
                    // 4xx/5xx 时 inputStream 会直接抛，正文在 errorStream 里 ——
                    // 抓接口报错原因时读不到正文等于白抓。
                    val stream = if (code >= 400) conn.errorStream else conn.inputStream
                    val respBody = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()
                    log.appendLine("  HTTP ${method.uppercase()} $url → $code")
                    // 🔴 恒定写一组通用变量。以前只有显式给了 out 才存变量，
                    //    于是 `${last}` 抓不到正文（用户实测 BODY=[]），extract 抽了个空。
                    //    现在：last=本节点结果、http_body/response_body=正文、http_status=状态码。
                    vars["last"] = respBody
                    vars["http_body"] = respBody
                    vars["response_body"] = respBody
                    vars["http_status"] = code.toString()
                    val outVar = p["out"]
                    if (outVar != null) {
                        vars[outVar] = respBody
                        log.appendLine("  HTTP 响应体 → 存入 \$$outVar (${respBody.length} 字符)")
                    } else {
                        log.appendLine(
                            "  HTTP 响应体 (${respBody.length} 字符) → 后续可用 \${last} / \${http_body} 引用",
                        )
                    }
                    Outcome(true)
                }
                NodeType.NOTE -> {
                    val text = p["text"] ?: ""
                    NotesRepository.add(text)
                    log.appendLine("  NOTE: $text")
                    Outcome(true)
                }
                NodeType.WAIT -> {
                    val ms = (p["ms"] ?: "0").toLongOrNull() ?: 0L
                    delay(ms)
                    log.appendLine("  WAIT ${ms}ms")
                    Outcome(true)
                }
                NodeType.OPEN_APP -> {
                    val pkg = p["package"] ?: throw IllegalArgumentException("OPEN_APP 缺少 package")
                    val ok = Device.launchApp(appCtx, pkg)
                    log.appendLine("  OPEN_APP $pkg → ${if (ok) "ok" else "未找到"}")
                    Outcome(ok)
                }
                NodeType.BROADCAST -> {
                    val action = p["action"] ?: throw IllegalArgumentException("BROADCAST 缺少 action")
                    val ordered = (p["ordered"] ?: "false").toBooleanStrictOrNull() ?: false
                    val ok = Device.sendBroadcast(appCtx, action, p["extras"], ordered)
                    log.appendLine("  BROADCAST $action → ${if (ok) "ok" else "失败"}")
                    Outcome(ok)
                }
                NodeType.NOTIFY -> {
                    Device.notify(appCtx, p["title"] ?: "Seltran 工作流", p["body"] ?: "")
                    log.appendLine("  NOTIFY: ${p["title"]} / ${p["body"]}")
                    Outcome(true)
                }
                NodeType.FILE -> {
                    val out = Device.fileOp(appCtx, p["path"], p["mode"], p["content"])
                    vars["last"] = out
                    val outVar = p["out"]
                    if (outVar != null) {
                        vars[outVar] = out
                        log.appendLine("  FILE ${p["mode"]} ${p["path"]} → 存入 \$$outVar (${out.length} 字符)")
                    } else {
                        log.appendLine("  FILE ${p["mode"]} ${p["path"]} (${out.length} 字符)")
                    }
                    Outcome(true)
                }
                // 控制流节点由 execChain 解释，此处无副作用
                NodeType.CONDITION, NodeType.SWITCH, NodeType.LOOP, NodeType.PARALLEL ->
                    Outcome(true)
                // 多媒体节点：本地 Intent + FileProvider（无新依赖）
                NodeType.OPEN_MEDIA -> {
                    val ok = Device.openMedia(appCtx, p["target"])
                    log.appendLine("  OPEN_MEDIA ${p["target"]} → ${if (ok) "已发起查看" else "失败/文件不存在"}")
                    Outcome(ok)
                }
                NodeType.PLAY_MEDIA -> {
                    val ok = Device.playMedia(appCtx, p["target"])
                    log.appendLine("  PLAY_MEDIA ${p["target"]} → ${if (ok) "已发起播放" else "失败/文件不存在"}")
                    Outcome(ok)
                }
                    NodeType.CAPTURE_PHOTO -> {
                    val ok = Device.capturePhoto(appCtx, p["path"])
                    log.appendLine("  CAPTURE_PHOTO → ${if (ok) "已调起相机" else "失败"}")
                    Outcome(ok)
                }
                // AI 节点：接入 Seltran 模型能力（「需要模型才能做到」的核心落点）。
                // 复用**对话页用的同一份**模型配置（SettingsStore 的 ModelConfig），
                // 否则用户在对话框里配好了模型，工作流却报「未配置」。
                NodeType.AI -> {
                    val prompt = p["prompt"] ?: throw IllegalArgumentException("AI 节点缺少 prompt")
                    val system = p["system"]
                    val cfg = SettingsStore(appCtx).config.first()
                    if (cfg.key.isBlank() || cfg.url.isBlank()) {
                        throw IllegalStateException("AI 节点需要模型配置，请先在「设置」里填好 baseUrl / API Key / 模型名")
                    }
                    val temp = p["temperature"]?.toFloatOrNull() ?: cfg.temperature
                    val maxT = p["maxTokens"]?.toIntOrNull() ?: 2048
                    val finalPrompt = if (system.isNullOrBlank()) prompt else "$system\n\n$prompt"
                    log.appendLine("  AI 推理 model=${cfg.model} temp=$temp maxTokens=$maxT…")
                    val res = OpenAiClient().completeEx(cfg, finalPrompt, temp, maxT)
                    res.fold(
                        onSuccess = { content ->
                            vars["last"] = content
                            val outVar = p["out"]
                            if (outVar != null) {
                                vars[outVar] = content
                                log.appendLine("  AI 回复 → 存入 \$$outVar (${content.length} 字符)")
                            } else {
                                log.appendLine("  AI 回复: ${content.take(200)}")
                            }
                            Outcome(true)
                        },
                        onFailure = { e -> Outcome(false, "AI 推理失败：${e.message}") },
                    )
                }
                // ══ 数据抽取节点：从文本/JSON 抽取值或生成随机量，结果写入 out 变量 ══
                NodeType.EXTRACT -> {
                    val op = (p["op"] ?: "regex").lowercase()
                    // 源文本：显式 text 优先；留空/替换成空串时回落到「上一节点结果」，
                    // 这样 http → extract 这类最常见的两步链不用再写一遍 ${last}。
                    val source = p["text"]?.takeIf { it.isNotBlank() }
                        ?: vars["last"]?.takeIf { it.isNotBlank() }
                        ?: vars["http_body"].orEmpty()
                    val result: String = when (op) {
                        "json" -> {
                            val text = source.ifBlank { throw IllegalArgumentException("EXTRACT[json] 没有源文本（text 留空且上一节点无结果）") }
                            val path = p["path"] ?: throw IllegalArgumentException("EXTRACT[json] 缺少 path")
                            val root = try { org.json.JSONObject(text) } catch (_: Exception) { org.json.JSONArray(text) }
                            jsonPath(root, path) ?: throw IllegalArgumentException("EXTRACT[json] 路径 $path 无匹配")
                        }
                        "substring" -> {
                            val text = source
                            val start = (p["start"] ?: "0").toIntOrNull() ?: 0
                            val len = p["len"]?.toIntOrNull() ?: 0
                            if (start < 0 || start > text.length) ""
                            else {
                                val end = if (len <= 0) text.length else minOf(start + len, text.length)
                                text.substring(start, end.coerceAtMost(text.length))
                            }
                        }
                        "concat" -> {
                            val sep = p["sep"] ?: ""
                            (p["parts"] ?: "").split("|").joinToString(sep)
                        }
                        "random" -> {
                            val min = (p["min"]?.toIntOrNull() ?: 0)
                            val max = (p["max"]?.toIntOrNull() ?: 1000)
                            if (max <= min) max.toString()
                            else (Random().nextInt(max - min + 1) + min).toString()
                        }
                        else -> { // regex
                            val text = source
                            val pattern = p["pattern"] ?: throw IllegalArgumentException("EXTRACT[regex] 缺少 pattern")
                            val group = (p["group"] ?: "0").toIntOrNull() ?: 0
                            val global = (p["global"] ?: "false").toBooleanStrictOrNull() ?: false
                            val m = java.util.regex.Pattern.compile(pattern).matcher(text)
                            if (global) {
                                val sb = StringBuilder()
                                while (m.find()) {
                                    if (sb.isNotEmpty()) sb.append("\n")
                                    sb.append(if (group == 0) m.group() else (m.group(group) ?: ""))
                                }
                                sb.toString()
                            } else if (m.find()) {
                                if (group == 0) m.group() else (m.group(group) ?: "")
                            } else ""
                        }
                    }
                    vars["last"] = result
                    val outVar = p["out"]
                    if (outVar != null) {
                        vars[outVar] = result
                        log.appendLine("  EXTRACT[$op] → 存入 \$$outVar (${result.length} 字符)")
                    } else {
                        log.appendLine("  EXTRACT[$op] → $result")
                    }
                    if (result.isEmpty()) {
                        log.appendLine(
                            "  ⚠ 抽到空值：源文本 ${source.length} 字符。" +
                                "若是刚跑完 http，正文在 \${last}/\${http_body}；正则没匹配也可能，先用 substring 看开头。",
                        )
                    }
                    Outcome(true)
                }
                // ══ 通用执行节点：tool 调已注册 AI 工具（含 browser / 定时任务等全部工具）；
                //    js 走端侧 JS 沙箱。结果写入 out 变量 ══
                NodeType.EXEC -> {
                    val mode = (p["mode"] ?: "js").lowercase()
                    val result: String = when (mode) {
                        "tool" -> {
                            val toolName = p["tool"] ?: throw IllegalArgumentException("EXEC[tool] 缺少 tool")
                            val args = p["args"] ?: "{}"
                            val cfg = runCatching { SettingsStore(appCtx).config.first() }.getOrNull()
                            val out = ToolDispatch.execute(appCtx, toolName, args, cfg)
                            out.result
                        }
                        else -> { // js
                            val code = p["code"] ?: throw IllegalArgumentException("EXEC[js] 缺少 code")
                            JsSandbox.eval(code)
                        }
                    }
                    val outVar = p["out"]
                    if (outVar != null) {
                        vars[outVar] = result
                        log.appendLine("  EXEC[$mode] → 存入 \$$outVar (${result.length} 字符)")
                    } else {
                        log.appendLine("  EXEC[$mode] → $result")
                    }
                    vars["last"] = result
                    Outcome(true)
                }
            }
        } catch (e: Exception) {
            Outcome(false, e.message ?: "unknown")
        }
    }
}