package com.seltran.net

import com.seltran.data.ModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit

/** OpenAI 兼容接口的流式客户端（SSE），支持思考模型与工具调用循环。 */
class OpenAiClient {

    /**
     * 工具名 → 是否属于用户勾选的**来源**。
     *
     * @Deprecated（v1.9.40）这里是「功能选择器架构混乱」的第二半：调用方
     * [com.seltran.ui.ChatViewModel] 传进来的其实是**展开后的工具全名**，
     * 而本函数按**来源 id** 比对，两边语义不一致 → 只选内置工具时
     * `"web_search" != "builtin"` 成立，整张工具表被清空。
     *
     * 现在来源 id → 工具白名单的唯一翻译点是
     * [ToolCatalog.allowedNames]，OpenAiClient 只做 `allowed.contains(name)`。
     * 保留此函数仅为兼容旧调用点，勿在新代码里使用。
     */
    @Deprecated("使用 ToolCatalog.allowedNames + name in allowed")
    private fun sourceAllows(name: String, allowed: Collection<String>): Boolean = allowed.any { a ->
        when {
            a == "phone" -> PhoneTools.owns(name)
            a == "builtin" -> !name.startsWith("mcp_") && !name.startsWith("conn_") && !PhoneTools.owns(name)
            a.startsWith("mcp_") -> name.startsWith("mcp_")
            a.startsWith("conn_") -> name.startsWith("conn_")
            else -> a == name
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    sealed interface StreamEvent {
        data class Delta(val text: String) : StreamEvent
        data class ThinkingDelta(val text: String) : StreamEvent
        /**
         * 端点自报的用量（v1.9.51）。
         *
         * `reasoningTokens > 0` 是「思考强度真的生效了」的硬证据 —— 用户在 UI 上
         * 把档位从低调到高，这个数字应变大。旧实现完全不读 usage，
         * 所以用户除了「感觉好像慢了点」没有任何可验证的依据。
         */
        data class Usage(val reasoningTokens: Int, val totalTokens: Int) : StreamEvent
        /** 模型发起的工具调用增量（index, id, name, 参数片段）。 */
        data class ToolCallDelta(val index: Int, val id: String?, val name: String?, val argsFragment: String) : StreamEvent
        data class Failure(val message: String, val code: Int = 0) : StreamEvent
        data object Done : StreamEvent
    }

    /** 一次工具调用（本地执行后回传给模型）。 */
    data class ToolCallData(
        var id: String,
        var name: String,
        val arguments: String,
        var result: String = ""
    )

    /**
     * 多模态输入：给模型的一张图片或一段文档文本。
     * type="image" → image_url(data URL)；type="file" → 内联文本块。
     */
    data class InputPart(val type: String, val data: String, val name: String = "")

    /** 一轮对话内容。role 可为 system/user/assistant/tool。 */
    data class ChatTurn(
        val role: String,
        val text: String,
        val images: List<String> = emptyList(),
        /** 结构化多模态输入（图片/文档），与 images 合并发送。 */
        val parts: List<InputPart> = emptyList(),
        val toolCalls: List<ToolCallData> = emptyList(),   // assistant 发起的调用
        val toolCallId: String = "",                        // role=tool 时对应的调用 id
        /**
         * assistant 轮次的思考原文（reasoning_content）。
         * 🔴 小米 MiMo 等严格推理上游要求：回放带 tool_calls 的 assistant 消息时必须原样回传
         * reasoning_content，否则拒收（500/400）—— 这就是「很多软件都不行、可以」的原因。
         */
        val reasoning: String = "",
    )

    fun stream(
        config: ModelConfig,
        history: List<ChatTurn>,
        context: android.content.Context? = null,
        /**
         * 工具白名单（**工具全名**，不是来源 id）。
         *
         * null / 空 = 全量下发；非空 = 只下发其中列出的工具。
         * 来源 id（"builtin"/"phone"/"mcp_xxx"/"conn_xxx"）→ 工具全名的翻译由
         * [com.seltran.net.ToolCatalog.allowedNames] 唯一负责，本类不再做归类猜测。
         */
        enabledTools: Set<String>? = null,
        /**
         * 思考规格（v1.9.51）。
         *
         * null = 本类自己按 [com.seltran.data.ReasoningEngine.resolve] 推断；
         * 非 null = 用调用方解析好的（它可能带入了实测确认过的方言）。
         */
        reasoning: com.seltran.data.ReasoningSpec? = null,
        /** 强制「不干预思考」—— 用于 400 自愈后的降级重试。 */
        suppressReasoning: Boolean = false,
    ): Flow<StreamEvent> = callbackFlow {
        val selected = enabledTools?.takeIf { it.isNotEmpty() }
        val spec = reasoning ?: com.seltran.data.ReasoningEngine.resolve(config)
        // 🔴 小米 MiMo 官方协议（platform.xiaomimimo.com/docs）：
        //   认证头是 `api-key`（不是 Authorization Bearer）；
        //   输出上限用 `max_completion_tokens`；思考用 thinking:{type:"disabled"|"enabled"}。
        //   Bearer 也接受，但 max_tokens 会被某些 v2.6 端点拒收 → 用官方字段最稳。
        val isMimo = config.url.contains("xiaomimimo.com", true) ||
            config.provider == com.seltran.data.ApiProviderType.MIMO
        // 🔴 MiMo v2.5 系（mimo-v2.5 / -pro / -flash）已于 2026-10-21 正式下线，旧模型名直接报错
        //    （10-14~10-21 间官方曾把旧名自动路由到 v2.6 并按新价计费，下线后不再路由）。
        //    迁移逻辑收口在 mimoMigratedModel()。
        val requestModel = mimoMigratedModel(config.model)
        // 🔴 MiMo v2.6 思考态判定：v2.6 默认开启深度思考（非 OpenAI 标准的 thinking 参数）。
        //    只有**显式**下发 thinking:{type:"disabled"}（档位 off 且非自愈降级）才算关闭；
        //    其余情况（auto=服务端默认开 / low / medium / high / 自愈降级后不发参数）思考都在跑，
        //    而思考模式下 temperature/top_p 被端点固定 1.0/0.95 不可自定义，
        //    发自定义温度就是「空回复/截断/参数报错」的直接来源。
        val mimoThinkingOn = isMimo && (suppressReasoning || spec.level != "off")
        // 🔴 丢字修复见下方 onEvent：trySend 改 trySendBlocking（默认 channel 容量 64，
        //    消费慢时 trySend 静默失败 → 长回复掉 token）
        val bodyJson = buildJsonObject {
            put("model", requestModel)
            put("stream", true)
            // temperature/topP：MiMo 思考态下端点固定 1.0/0.95，自定义值会被拒或致空回复 → 整体不发
            if (!mimoThinkingOn) {
                // 🔴 Float→Double 直转会带出浮点尾数（0.7 → 0.699999988079071），
                //    严格上游会当「非法参数」拒收；统一四舍五入到 2 位小数再发。
                put("temperature", kotlin.math.round(config.temperature.toDouble() * 100.0) / 100.0)
                // topP（v1.9.49）：只有显式启用才下发，避免端点把 1.0 当成有意义的采样限制
                if (config.topPEnabled) put("top_p", kotlin.math.round(config.topP.toDouble() * 100.0) / 100.0)
            }
            // ── 思考强度（v1.9.51）──
            // 🔴 这里是**唯一写入点**。旧实现在此处手写 `enable_thinking:false` 与
            //    `reasoning_effort`，两家之外全都不认（智谱/豆包/Kimi/Claude/OpenRouter
            //    的真实字段一个没发），UI 上点档位等于空转。
            //    现在交给 ReasoningEngine 按方言翻译成该厂商真正认的字段。
            if (!suppressReasoning) {
                com.seltran.data.ReasoningEngine.applyTo(this, spec, config.maxTokens)
            }
            // 内置工具定义（可在设置中关闭 —— 对齐 上游 SeltranModelConfig.enableTools）
            if (config.enableTools) put("tools", kotlinx.serialization.json.buildJsonArray {
                // 🔴 工具注册收口（v1.9.40）：唯一权威是 ToolCatalog。
                //    它把 内置 / 手机 / 每个 MCP 服务器 / 每个已连接连接器 的真实工具
                //    聚合成带来源标记的定义表；白名单（enabledTools，元素=工具全名）
                //    由 ChatViewModel 经 ToolCatalog.allowedNames 翻译后传进来。
                //
                //    历史坑（勿重犯）：
                //      · 旧代码这里拿 `n in allowed` 直接比对**来源 id** → 勾任何一项都清空全表；
                //      · 随后改成 sourceAllows(n, allowed) 又和调用方"已展开成工具名"打架。
                //    现在只做一件事：allowed == null → 全量；否则 `n in allowed`。
                // N5 护栏：坏工具名/坏 schema 会让严格上游
                // 把整个请求按 400「Invalid request parameters」拒收 —— 不是「少一个工具」，
                // 而是本轮对话连同所有工具调用一起失效。逐项兜底，绝不因一个坏工具拖垮整轮。
                val seenNames = mutableSetOf<String>()
                ToolCatalog.defs(context)
                    .filter { selected == null || it.name in selected }
                    .forEach { def ->
                        if (!LEGAL_TOOL_NAME.matches(def.name)) return@forEach  // 非法名跳过（绝不改名下发）
                        if (!seenNames.add(def.name)) return@forEach           // 同名去重（防撞名 400）
                        if (def.json["function"] !is kotlinx.serialization.json.JsonObject) return@forEach
                        add(guardToolJson(def.json))
                    }
            })
            // 输出 token 上限：MiMo 官方用 max_completion_tokens；其它端点保持 max_tokens。
            // 🔴 MiMo v2.6 的 max_completion_tokens **同时计算思考+正文**（官方默认 131072）。
            //    老客户端习惯传 4096 这种小值 → 思考把额度吃光，正文空/截断（官方点名的坑）。
            //    思考态下用户值过小（<32768）就不下发、交给服务端默认；关思考时按用户值下发。
            if (config.maxTokens > 0) {
                if (isMimo) {
                    if (!mimoThinkingOn || config.maxTokens >= 32768) {
                        put("max_completion_tokens", config.maxTokens)
                    }
                } else put("max_tokens", config.maxTokens)
            }
            // MiMo 思考控制已统一交给 ReasoningEngine（THINKING_OBJECT 方言）按档位下发：
            //   off → thinking:{type:"disabled"}；low/medium/high → {type:"enabled"}；auto → 不干预（v2.6 默认开）。
            // 旧版这里硬编码 disabled 会与档位选择打架，已移除。
            put("messages", turnsJson(history))
        }.toString()
        // 请求体原文留给诊断落地（失败时写进 Download/seltran_llm_diag.txt，一文件定位）
        val body = bodyJson.toRequestBody("application/json".toMediaType())

        // 🔴 端点归一化 + Key/端点配对纠正，收口在 buildEndpoint()（流式/test/complete 三处共用）。
        val endpoint = buildEndpoint(config.url, config.key, isMimo)
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.key}")
            // 小米 MiMo 官方要求 api-key 头（官方文档示例），同时保留 Bearer 兼容两种网关
            .apply { if (isMimo) header("api-key", config.key) }
            .post(body)
            .build()

        var es: EventSource? = null
        es = EventSources.createFactory(client).newEventSource(request, object : EventSourceListener() {
            override fun onEvent(es: EventSource, id: String?, type: String?, data: String) {
                if (data == "[DONE]") { trySendBlocking(StreamEvent.Done); close(); return }
                runCatching {
                    val obj = json.parseToJsonElement(data) as? kotlinx.serialization.json.JsonObject ?: return
                    // 用量：部分端点会在末帧（甚至只有 choices 为空的末帧）带 usage。
                    // 有就取，没有就不发事件 —— 不额外索要，避免 stream_options 被拒 400。
                    (obj["usage"] as? kotlinx.serialization.json.JsonObject)?.let { u ->
                        fun num(o: kotlinx.serialization.json.JsonObject, k: String): Int =
                            (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
                        val details = u["completion_tokens_details"] as? kotlinx.serialization.json.JsonObject
                        val rt = details?.let { num(it, "reasoning_tokens") } ?: 0
                        val tt = num(u, "total_tokens")
                        if (rt > 0 || tt > 0) trySendBlocking(StreamEvent.Usage(rt, tt))
                    }
                    val delta = obj["choices"]?.let { c ->
                        (c as? kotlinx.serialization.json.JsonArray)?.firstOrNull()
                    }?.let { ch -> (ch as? kotlinx.serialization.json.JsonObject)?.get("delta") }
                        ?.let { d -> (d as? kotlinx.serialization.json.JsonObject) } ?: return

                    // 思考内容（v1.9.51 起字段名全量兼容）：
                    //   reasoning_content —— DeepSeek / 通义 / 硅基 / 智谱 / 豆包（主流）
                    //   reasoning         —— OpenRouter 聚合层
                    //   thinking          —— 部分自建网关
                    //   reasoning_details —— OpenRouter 新版（数组，元素含 text/summary）
                    // 🔴 旧实现只取前两个，用户在「自写 AI / 自建网关」上开思考会一句都看不到，
                    //    于是判定"思考强度没生效"——实际是这里把内容丢了。
                    val thinkingRaw = delta["reasoning_content"]
                        ?: delta["reasoning"]
                        ?: delta["thinking"]
                    // textOrNull：JSON null（"reasoning_content":null 帧）不当成 "null" 文本
                    var thinking = thinkingRaw.textOrNull()
                    if (thinking.isNullOrEmpty()) {
                        // reasoning_details: [{type, text|summary}, ...]
                        val details = delta["reasoning_details"] as? kotlinx.serialization.json.JsonArray
                        thinking = details?.mapNotNull { el ->
                            val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                            o["text"].textOrNull() ?: o["summary"].textOrNull()
                        }?.joinToString("")?.takeIf { it.isNotEmpty() }
                    }
                    if (!thinking.isNullOrEmpty()) trySendBlocking(StreamEvent.ThinkingDelta(thinking))

                    // 正文：textOrNull 同款防御 —— 思考帧/工具帧的 "content":null 不得拼进正文
                    val content = delta["content"].textOrNull()
                    if (!content.isNullOrEmpty()) trySendBlocking(StreamEvent.Delta(content))

                    // 工具调用增量
                    (delta["tool_calls"] as? kotlinx.serialization.json.JsonArray)?.forEach { el ->
                        val tc = el as? kotlinx.serialization.json.JsonObject ?: return@forEach
                        val idx = tc["index"].textOrNull()?.toIntOrNull() ?: 0
                        val fn = tc["function"] as? kotlinx.serialization.json.JsonObject
                        trySendBlocking(StreamEvent.ToolCallDelta(
                            index = idx,
                            id = tc["id"].textOrNull(),
                            name = fn?.get("name").textOrNull(),
                            argsFragment = fn?.get("arguments").textOrNull() ?: ""
                        ))
                    }
                }
            }
            override fun onFailure(es: EventSource, t: Throwable?, resp: okhttp3.Response?) {
                // 🔴 必须带响应体：① 用户看得懂到底哪错了；② 思考参数被拒时
                //    ReasoningEngine.matchReject 要靠 body 里的字段名判断是否该降级重试。
                //    只回「HTTP 400」等于把最有用的信息丢了。
                val respBody = resp?.let { r -> runCatching { r.peekBody(4096).string() }.getOrNull() }
                    ?.replace(Regex("\\s+"), " ")?.trim()?.take(300).orEmpty()
                // 落地诊断到 Download：用户可直接把文件发出来，不必 adb 抓日志
                context?.let { ctx ->
                    com.seltran.data.LlmDiagnostics.logFailure(
                        ctx = ctx,
                        url = endpoint,
                        model = config.model,
                        headerNames = request.headers.names().joinToString(","),
                        code = resp?.code ?: -1,
                        body = respBody.ifBlank { t?.message ?: "" },
                        reqBody = bodyJson,
                    )
                }
                val msg = when {
                    resp != null && resp.code == 401 -> "认证失败（HTTP 401）：API Key 不正确"
                    resp != null && resp.code == 404 -> "接口不存在（HTTP 404）：请检查 Base URL 是否以 /v1 结尾"
                    resp != null && respBody.isNotBlank() -> "请求失败（HTTP ${resp.code}）：$respBody"
                    resp != null -> "请求失败（HTTP ${resp.code}）"
                    t?.message?.contains("cleartext") == true -> "明文 HTTP 被系统拦截：本地服务请使用 10.0.2.2（模拟器）或配置网络安全策略"
                    else -> t?.message ?: "未知网络错误"
                }
                trySendBlocking(StreamEvent.Failure(msg, resp?.code ?: 0))
                close()
            }
            override fun onClosed(es: EventSource) {
                trySendBlocking(StreamEvent.Done); close()
            }
        })
        awaitClose { es?.cancel() }
    }.flowOn(Dispatchers.IO)

    /**
     * 🔴 JSON null 防御（2026-12-07「nullnullnullnullnull」真凶）：
     * kotlinx 里 [kotlinx.serialization.json.JsonNull] 是 JsonPrimitive 子类，
     * `.content` 会返回**字面量 "null"**。流式帧经常带 `"content":null` /
     * `"reasoning_content":null`（思考阶段每一帧、工具调用轮尤其常见），
     * 旧解析把 "null" 一帧帧拼进回复正文 —— 用户看到的「nullnullnullnullnull」就是这么来的。
     * 非流式路径早已防过（complete() 里有同款注释），这里补上流式侧。
     * JSON null 一律视为「无内容」；真正的字面量文本 "null"（带引号字符串）原样保留。
     */
    private fun kotlinx.serialization.json.JsonElement?.textOrNull(): String? =
        (this as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it !is kotlinx.serialization.json.JsonNull }
            ?.content

    /**
     * 🔴 不能把所有图都写成 image/jpeg：虚拟屏/截图工具返回的是 PNG。
     * MIME 写错会让部分模型解码成全黑或拒收，于是出现"截到图了却说一片黑"。
     * 直接在 base64 头部判签名，无需解码整张图。
     */
    internal fun imageDataUrl(b64: String): String {
        val mime = when {
            b64.startsWith("iVBORw0KGgo") -> "image/png"
            b64.startsWith("/9j/") -> "image/jpeg"
            b64.startsWith("R0lGOD") -> "image/gif"
            b64.startsWith("UklGR") -> "image/webp"
            b64.startsWith("PHN2Zy") || b64.startsWith("<?xml") -> "image/svg+xml"
            else -> "image/png" // 工具截图绝大多数是 PNG，兜底也比写死 jpeg 强
        }
        return "data:$mime;base64,$b64"
    }

    // ───────────────── 严格上游护栏─────────────────

    /** 合法工具名（OpenAI function-calling）：`[A-Za-z0-9_-]` 且 ≤64 字符。 */
    private val LEGAL_TOOL_NAME = Regex("^[A-Za-z0-9_-]{1,64}$")

    /** 参数 schema 缺失/非法时的退化 schema：空对象 —— 工具仍可调用，而不是整轮 400。 */
    private val EMPTY_TOOL_SCHEMA: kotlinx.serialization.json.JsonObject = buildJsonObject {
        put("type", "object"); put("properties", buildJsonObject {})
    }

    /**
     * tool_calls 回放参数清洗。
     * 历史 tool_calls 的 arguments 可能是模型流式产出的坏 JSON（单引号 / 尾逗号 / 未引号键 / 截断），
     * 严格上游（如 MiMo）会按「Invalid request parameters」把**整轮**拒收 ——
     * 这里先启发式修复，修复后仍非法则回退空对象，绝不把脏 JSON 甩给上游。
     */
    private fun sanitizeToolArguments(json: String): String {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return "{}"
        // 已是合法 JSON 对象 → 规整化（统一 key 引号）后原样返回。
        runCatching { org.json.JSONObject(trimmed) }.onSuccess { return it.toString() }
        // 已是合法 JSON 数组 / 标量 → 直接返回（参数理论上应是对象，但容错）。
        runCatching { org.json.JSONArray(trimmed) }.onSuccess { return it.toString() }
        // 否则进入启发式修复；修复后仍非法 → 回退空对象。
        val repaired = repairToolArguments(trimmed)
        return if (runCatching { org.json.JSONObject(repaired) }.isSuccess) {
            repaired
        } else {
            "{}"
        }
    }

    /** 启发式修复非法 JSON 对象字符串（单引号 / 尾逗号 / 未引号键 / 截断括号）。 */
    private fun repairToolArguments(s: String): String {
        var t = s
        // 1) 单引号 → 双引号：模型常以单引号作 JSON 定界符（{'k':'v'} → {"k":"v"}）。
        //    注：最佳努力修复；若字符串值内本身含裸单引号（罕见）可能受损，
        //    此时后续解析失败并回退 "{}"，不会把脏数据甩给上游。
        t = t.replace('\'', '"')
        // 2) 去尾随逗号：{,} / {, ] / ,} 等处的多余逗号。
        t = t.replace(Regex(""",\s*([\]}])"""), "$1")
        // 3) 给未加引号的键补双引号：{ key: 或 , key: → 补引号（key 为合法标识符）。
        //    已正确加引号的键（前导字符是 "）不会命中，故不会重复加引号。
        t = t.replace(Regex("""([{,]\s*)([A-Za-z_][A-Za-z0-9_]*)\s*(:)"""), "$1\"$2\"$3")
        // 4) 截断修复：闭合未结束的字符串与未闭合的 {。
        t = closeToolBrackets(t)
        return t
    }

    /** 闭合未结束的字符串与未闭合的 {（tool 参数通常是纯对象，简化只补 }）。 */
    private fun closeToolBrackets(s: String): String {
        var depth = 0
        var inStr = false
        var esc = false
        for (ch in s) {
            if (esc) { esc = false; continue }
            when (ch) {
                '\\' -> esc = true
                '"' -> inStr = !inStr
                '{' -> if (!inStr) depth++
                '}' -> if (!inStr) depth--
            }
        }
        var r = s
        if (inStr) r += "\"" // 闭合未结束的字符串
        if (depth > 0) r += "}".repeat(depth) // 闭合未闭合的对象
        return r
    }

    /**
     * N5 tools 下发护栏：`tools` 是一整段 JSON，只要有一个工具的 schema 是坏 JSON，
     * 严格上游就把**整个请求**按 400「Invalid request parameters」拒收 ——
     * 不是少一个工具，而是本轮对话连同所有工具调用一起失效。
     * 逐项兜底：坏/缺 schema 退化为空对象 schema（工具仍可调用）；
     * 并递归规整 schema 树（见 normalizeToolSchema）。
     */
    private fun guardToolJson(json: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
        val fn = json["function"] as? kotlinx.serialization.json.JsonObject ?: return json
        val fixedParams = when (val params = fn["parameters"]) {
            is kotlinx.serialization.json.JsonObject -> normalizeToolSchema(params)
            else -> EMPTY_TOOL_SCHEMA
        }
        val fn2 = kotlinx.serialization.json.JsonObject(
            fn.toMutableMap().apply { put("parameters", fixedParams) }
        )
        return kotlinx.serialization.json.JsonObject(
            json.toMutableMap().apply { put("function", fn2) }
        )
    }

    /**
     * 递归规整参数 schema（严格上游拒收任何非法 schema，整轮 400）。修两类历史顽疾：
     *  1) 「参数名→schema」裸 map 被误塞进某个 schema 键（PhoneTools.domain() 旧 bug：
     *     put("properties", props)）——参数名全变成 schema 关键字，phone_device 的参数
     *     恰好叫 "type"，产出 "type":{...} 结构性非法 schema，MiMo 直接 400。
     *     检测到裸 map 条目 → 把它的条目**摊平合并进父 properties**（与运行时
     *     needArg 扁平读参契约一致），删掉误导包装键。
     *  2) `type` 值不是 string/array → 兜底 "object"。
     *  properties / items 子树递归。
     */
    private fun normalizeToolSchema(params: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
        if (looksLikeBarePropMap(params)) {
            return buildJsonObject {
                put("type", "object")
                put("properties", normalizePropsMap(params))
            }
        }
        return normalizeSchemaNode(params) as kotlinx.serialization.json.JsonObject
    }

    /** 节点是否是被误构造成的「参数名→schema」裸 map（值全是 schema 对象、type 不是字符串、无 schema 关键字）。 */
    private fun looksLikeBarePropMap(o: kotlinx.serialization.json.JsonObject): Boolean {
        if (o.isEmpty()) return false
        if (o.containsKey("properties") || o.containsKey("items") || o.containsKey("enum") ||
            o.containsKey("required") || o.containsKey("description")
        ) return false
        val t = o["type"]
        if (t is kotlinx.serialization.json.JsonPrimitive || t is kotlinx.serialization.json.JsonArray) return false
        return o.values.all { it is kotlinx.serialization.json.JsonObject }
    }

    /** 规整 properties 映射：值为裸 map 的条目摊平合并进父级，其余递归规整。 */
    private fun normalizePropsMap(obj: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonObject {
        val map = obj as? kotlinx.serialization.json.JsonObject
            ?: return kotlinx.serialization.json.JsonObject(emptyMap())
        val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for ((k, v) in map) {
            val node = v as? kotlinx.serialization.json.JsonObject
            if (node != null && looksLikeBarePropMap(node)) {
                for ((k2, v2) in node) out[k2] = normalizeSchemaNode(v2)
            } else {
                out[k] = normalizeSchemaNode(v)
            }
        }
        return kotlinx.serialization.json.JsonObject(out)
    }

    /** 单个 schema 节点递归规整（type 非法值兜底 / properties、items 递归）。 */
    private fun normalizeSchemaNode(node: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
        val o = node as? kotlinx.serialization.json.JsonObject ?: return node
        if (looksLikeBarePropMap(o)) {
            return buildJsonObject {
                put("type", "object")
                put("properties", normalizePropsMap(o))
            }
        }
        return buildJsonObject {
            for ((k, v) in o) {
                when (k) {
                    "properties" -> put(k, normalizePropsMap(v))
                    "items" -> put(k, normalizeSchemaNode(v))
                    "type" -> put(
                        k,
                        if (v is kotlinx.serialization.json.JsonPrimitive || v is kotlinx.serialization.json.JsonArray) {
                            v
                        } else {
                            kotlinx.serialization.json.JsonPrimitive("object")
                        }
                    )
                    else -> put(k, v)
                }
            }
        }
    }

    /** 清洗非法字符（孤立代理项 / 控制字符），保证请求体 JSON 合法且严格上游不拒收。 */
    private fun sanitizeForLlm(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                        sb.append(c); sb.append(s[i + 1]); i += 2
                    } else { sb.append('\uFFFD'); i += 1 }
                }
                c.isLowSurrogate() -> { sb.append('\uFFFD'); i += 1 }
                c < '\u0020' -> {
                    if (c == '\n' || c == '\r' || c == '\t') sb.append(c)
                    i += 1
                }
                else -> { sb.append(c); i += 1 }
            }
        }
        return sb.toString()
    }

    /**
     * toolfix-deepseek 同款顺序不变式：assistant[tool_calls] 之后必须紧跟它的 tool 结果，
     * 否则严格上游（DeepSeek / MiMo）直接 400。两步：
     * ① 剔除没有结果的孤儿 tool_calls，以及指向已被剔除调用的孤儿 tool 结果；
     * ② 落在 tool_calls 组中间的其它消息（进度占位 assistant 等）先暂存，
     *    组闭合后按原序追加 —— 顺序合法且不丢内容。
     */
    private fun normalizeToolTurns(input: List<ChatTurn>): List<ChatTurn> {
        val answered = input.filter { it.role == "tool" && it.toolCallId.isNotEmpty() }
            .map { it.toolCallId }.toSet()
        val keptCalls = mutableSetOf<String>()
        val stage1 = input.mapNotNull { t ->
            if (t.toolCalls.isEmpty()) t
            else {
                val calls = t.toolCalls.filter { it.id in answered }
                if (calls.isEmpty()) null
                else {
                    keptCalls += calls.map { it.id }
                    t.copy(toolCalls = calls)
                }
            }
        }.filterNot { it.role == "tool" && it.toolCallId !in keptCalls }
        val out = ArrayList<ChatTurn>(stage1.size)
        val pending = ArrayList<ChatTurn>()
        val open = linkedSetOf<String>()
        for (t in stage1) {
            when {
                t.toolCalls.isNotEmpty() -> {
                    open += t.toolCalls.map { it.id }
                    out += t
                }
                t.role == "tool" -> {
                    out += t
                    open.remove(t.toolCallId)
                    if (open.isEmpty() && pending.isNotEmpty()) { out += pending; pending.clear() }
                }
                open.isEmpty() -> out += t
                else -> pending += t
            }
        }
        if (pending.isNotEmpty()) out += pending
        return out
    }

    private fun turnsJson(history: List<ChatTurn>): kotlinx.serialization.json.JsonArray =
        kotlinx.serialization.json.buildJsonArray {
            normalizeToolTurns(history).forEach { turn ->
                when {
                    turn.role == "tool" -> add(buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", turn.toolCallId)
                        // toolfix8：严格上游拒收空 tool content（""）→ 整轮失败；无输出给占位串
                        put("content", sanitizeForLlm(turn.text).ifBlank { "(工具无输出)" })
                    })
                    turn.toolCalls.isNotEmpty() -> add(buildJsonObject {
                        put("role", "assistant")
                        // 🔴 assistant 带 tool_calls 且无正文时，content 必须显式发 JSON null
                        //（OpenAI/DeepSeek 规范）；整个键缺失会被严格上游按格式错误拒收。
                        val safeText = sanitizeForLlm(turn.text)
                        if (safeText.isNotBlank()) put("content", safeText)
                        else put("content", kotlinx.serialization.json.JsonNull)
                        // 🔴 reasoning_content 字段必须**无条件下发**（哪怕空串）。
                        //    MiMo 官方硬要求：思考模式下回传的 assistant 只要带 tool_calls，
                        //    reasoning_content 字段缺失即 400「Invalid request parameters」。
                        //    旧版 `if (reasoning.isNotBlank())` 让空思考的工具轮整个字段消失 ——
                        //    这正是诊断里自愈重试（思考默认开）仍然 400 的真因。
                        //    「完整回传」指内容不截断；字段在、空内容发 "" 即合规。
                        put("reasoning_content", sanitizeForLlm(turn.reasoning))
                        put("tool_calls", kotlinx.serialization.json.buildJsonArray {
                            turn.toolCalls.forEach { call ->
                                add(buildJsonObject {
                                    put("id", call.id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", call.name)
                                        // 🔴 arguments 必须是合法 JSON 文本：历史里可能残留模型
                                        //    产出的坏 JSON（截断/单引号/尾逗号），原样回传会被
                                        // 严格上游按参数错误整轮拒收
                                        put("arguments", sanitizeToolArguments(call.arguments))
                                    })
                                })
                            }
                        })
                    })
                    turn.images.isEmpty() && turn.parts.isEmpty() -> add(buildJsonObject {
                        put("role", turn.role); put("content", sanitizeForLlm(turn.text))
                    })
                    else -> add(buildJsonObject {
                        put("role", turn.role)
                        put("content", kotlinx.serialization.json.buildJsonArray {
                            add(buildJsonObject { put("type", "text"); put("text", sanitizeForLlm(turn.text)) })
                            turn.images.forEach { b64 ->
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject { put("url", imageDataUrl(b64)) })
                                })
                            }
                            // 结构化附件：图片走 data URL，文档走内联文本块。
                            turn.parts.forEach { part ->
                                when (part.type) {
                                    "image" -> add(buildJsonObject {
                                        put("type", "image_url")
                                        put("image_url", buildJsonObject { put("url", part.data) })
                                    })
                                    "file", "text" -> add(buildJsonObject {
                                        put("type", "text")
                                        put("text", "[附件：${part.name}]\n${part.data}")
                                    })
                                }
                            }
                        })
                    })
                }
            }
        }

    /** 模型信息 —— 移植自 上游 SeltranModelInfo：id + 服务端返回的真实上下文长度（0=未知）。 */
    data class ModelInfo(val id: String, val contextLength: Int = 0)

    /**
     * 获取服务端可用模型列表 —— 移植自 上游 SeltranModelListFetcher：
     * OpenAI 兼容端点用 GET /models；Ollama 自动回退 /api/tags；本地回环无 key 时不带鉴权头。
     */
    suspend fun listModels(config: ModelConfig): Result<List<ModelInfo>> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val base = config.url.trim().trimEnd('/')
                val likelyOllama = base.lowercase().contains(":11434") || base.lowercase().contains("ollama")
                val url = if (likelyOllama) "$base/api/tags" else "$base/models"

                fun req(u: String): Request {
                    val b = Request.Builder().url(u).header("Content-Type", "application/json")
                    if (config.key.isNotBlank()) b.header("Authorization", "Bearer ${config.key}")
                    return b.get().build()
                }
                val resp = client.newCall(req(url)).execute()
                // 🔴 use{}：响应体必须关闭，否则连接池泄漏
                var text = ""
                resp.use { r ->
                    text = r.body?.string().orEmpty()
                    if (!r.isSuccessful && !likelyOllama && (base.contains("localhost") || base.contains("127.0.0.1"))) {
                        // 回环地址回退 Ollama 格式（🔴 原条件 &&/|| 优先级错误，非回环失败也走此分支）
                        client.newCall(req("$base/api/tags")).execute().use { r2 ->
                            if (r2.isSuccessful) text = r2.body?.string().orEmpty() else throw IllegalStateException("HTTP ${r.code}: ${text.take(200)}")
                        }
                    } else if (!r.isSuccessful) {
                        throw IllegalStateException("HTTP ${r.code}: ${text.take(200)}")
                    }
                } // resp.use

                if (text.contains("\"models\"") && !text.contains("\"object\":\"list\"")) {
                    // Ollama /api/tags：{"models":[{"name":"..","...}]}
                    val obj = json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                    val arr = obj["models"] as? kotlinx.serialization.json.JsonArray ?: emptyList()
                    arr.mapNotNull { el ->
                        val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                        val id = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                        ModelInfo(id, (o["context_length"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0)
                    }.sortedBy { it.id }
                } else {
                    val obj = json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
                    val arr = obj["data"] as? kotlinx.serialization.json.JsonArray ?: emptyList<kotlinx.serialization.json.JsonElement>()
                    arr.mapNotNull { el ->
                        val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                        val id = (o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                        // OpenRouter 等会在模型对象上带 context_length
                        val ctx = (o["context_length"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
                        ModelInfo(id, ctx)
                    }.sortedBy { it.id }
                }
            }
        }

    // ── MiMo v2.6 共享助手（流式 / test / complete 三处共用，勿再各写一份）──

    /**
     * MiMo v2.5 系（mimo-v2.5 / -pro / -flash）已于 2026-10-21 正式下线，旧模型名直接报错。
     * 请求时自动迁移到 v2.6，老配置/老预设无需手改。
     * ASR/TTS（mimo-v2.5-asr / mimo-v2.5-tts*）官方仍用 v2.5 名且不走本通道，不迁。
     */
    private fun mimoMigratedModel(model: String): String = when (model.trim()) {
        "mimo-v2.5", "mimo-v2.5-pro" -> "mimo-v2.6-pro"
        "mimo-v2.5-flash" -> "mimo-v2.6-flash"
        else -> model
    }

    /**
     * 端点归一化 + MiMo Key/端点配对纠正：
     * ① 用户可能填裸 host /v1 / 完整 chat/completions 三种形式；
     * ② MiMo 按量 Key（sk-）↔ api.xiaomimimo.com、Token Plan Key（tp-/ttp-）↔
     *    token-plan-cn.xiaomimimo.com，两套混用必 401 → 按 Key 前缀自动纠正官方端点
     *    （自建中转 URL 不动）。
     */
    private fun buildEndpoint(rawUrl: String, key: String, isMimo: Boolean): String {
        var u = rawUrl.trim().trimEnd('/')
        if (isMimo) {
            val k = key.trim()
            u = when {
                (k.startsWith("tp-") || k.startsWith("ttp-")) &&
                    u.contains("api.xiaomimimo.com", true) ->
                    u.replace("api.xiaomimimo.com", "token-plan-cn.xiaomimimo.com", true)
                k.startsWith("sk-") && u.contains("token-plan-cn.xiaomimimo.com", true) ->
                    u.replace("token-plan-cn.xiaomimimo.com", "api.xiaomimimo.com", true)
                else -> u
            }
        }
        return when {
            u.endsWith("/chat/completions", true) -> u      // 已填完整路径：原样，不再追加
            u.endsWith("/v1", true) -> "$u/chat/completions" // 标准 baseUrl
            android.net.Uri.parse(u).path.orEmpty().length <= 1 ->
                "$u/v1/chat/completions"                     // 裸 host：补 /v1
            else -> "$u/chat/completions"                    // 带自定义子路径：保持旧行为
        }
    }

    /** 简单的一次性连通性测试。 */
    suspend fun test(config: ModelConfig): Result<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            val isMimo = config.url.contains("xiaomimimo.com", true) ||
                config.provider == com.seltran.data.ApiProviderType.MIMO
            val body = buildJsonObject {
                put("model", mimoMigratedModel(config.model))
                if (isMimo) {
                    // 轻量连通性测试：显式关思考，否则 v2.6 默认思考吃光 8 token 预算
                    put("thinking", kotlinx.serialization.json.buildJsonObject { put("type", "disabled") })
                    put("max_completion_tokens", 8)
                } else put("max_tokens", 8)
                put("messages", turnsJson(listOf(ChatTurn("user", "回复\"好\""))))
            }.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(buildEndpoint(config.url, config.key, isMimo))
                .header("Authorization", "Bearer ${config.key}")
                .apply { if (isMimo) header("api-key", config.key) }
                .post(body).build()
            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) "连接成功，模型 ${config.model} 可用"
                else throw IllegalStateException("HTTP ${resp.code}：${resp.body?.string()?.take(160) ?: ""}")
            }
        }
    }

    /**
     * 非流式补全（**可指定 temperature** 的版本）。
     * 工作流的 `AI` 节点要用它：那里的 prompt 是用户编排好的、可能要求严格 JSON，
     * 固定 0.3 太死（创意类节点需要更活），所以把采样温度也交出去。
     * 其余与 [complete] 完全一致（同一个端点推导、同一个 MiMo 思考关闭逻辑、同样的空内容判定）。
     */
    suspend fun completeEx(
        config: ModelConfig,
        prompt: String,
        temperature: Float = 0.3f,
        maxTokens: Int = 2048,
    ): Result<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            val isMimo = config.url.contains("xiaomimimo.com", true) ||
                config.provider == com.seltran.data.ApiProviderType.MIMO
            val body = buildJsonObject {
                put("model", mimoMigratedModel(config.model))
                put("temperature", temperature)
                if (isMimo) {
                    put("thinking", kotlinx.serialization.json.buildJsonObject { put("type", "disabled") })
                    put("max_completion_tokens", maxTokens)
                } else put("max_tokens", maxTokens)
                put("messages", turnsJson(listOf(ChatTurn("user", prompt))))
            }.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(buildEndpoint(config.url, config.key, isMimo))
                .header("Authorization", "Bearer ${config.key}")
                .apply { if (isMimo) header("api-key", config.key) }
                .post(body).build()
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}：${text.take(200)}")
                val obj = json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject
                obj?.get("choices")?.let { c ->
                    (c as? kotlinx.serialization.json.JsonArray)?.firstOrNull()
                }?.let { ch -> (ch as? kotlinx.serialization.json.JsonObject)?.get("message") }
                    ?.let { m -> (m as? kotlinx.serialization.json.JsonObject)?.get("content") }
                    ?.let { c ->
                        val prim = c as? kotlinx.serialization.json.JsonPrimitive
                        if (prim != null && !prim.isString && prim.content == "null") null else prim?.content
                    }
                    ?.takeIf { !it.isNullOrBlank() }
                    ?: throw IllegalStateException("模型返回了空内容")
            }
        }
    }

    /**
     * 非流式补全（**多轮 history** 的版本）。
     *
     * 与 [completeEx] 的唯一差别是历史由调用方给全量 turns，而不是把一整段拼进一条 user 消息。
     * 主动发言必须走它：人格主动开口时要看到「我是谁 + 我们刚才聊到哪 + 现在过了多久」，
     * 只塞一段 prompt 等于让一个失忆的人突然搭话。
     *
     * 不下发工具表：主动发言是"说一句人话"，不是跑任务 —— 带了工具它会开始截图查天气。
     */
    suspend fun completeTurns(
        config: ModelConfig,
        history: List<ChatTurn>,
        temperature: Float = 0.8f,
        maxTokens: Int = 800,
    ): Result<String> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            val isMimo = config.url.contains("xiaomimimo.com", true) ||
                config.provider == com.seltran.data.ApiProviderType.MIMO
            val body = buildJsonObject {
                put("model", mimoMigratedModel(config.model))
                put("temperature", temperature)
                // topP 只在用户显式开过时下发（与对话框同一规则：显式 1.0 会改变部分端点行为）
                if (config.topPEnabled) put("top_p", config.topP.toDouble())
                if (isMimo) {
                    put("thinking", kotlinx.serialization.json.buildJsonObject { put("type", "disabled") })
                    put("max_completion_tokens", maxTokens)
                } else put("max_tokens", maxTokens)
                put("messages", turnsJson(history))
            }.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(buildEndpoint(config.url, config.key, isMimo))
                .header("Authorization", "Bearer ${config.key}")
                .apply { if (isMimo) header("api-key", config.key) }
                .post(body).build()
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}：${text.take(200)}")
                val obj = json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject
                obj?.get("choices")?.let { c ->
                    (c as? kotlinx.serialization.json.JsonArray)?.firstOrNull()
                }?.let { ch -> (ch as? kotlinx.serialization.json.JsonObject)?.get("message") }
                    ?.let { m -> (m as? kotlinx.serialization.json.JsonObject)?.get("content") }
                    ?.let { c ->
                        val prim = c as? kotlinx.serialization.json.JsonPrimitive
                        if (prim != null && !prim.isString && prim.content == "null") null else prim?.content
                    }
                    ?.takeIf { !it.isNullOrBlank() }
                    ?: throw IllegalStateException("模型返回了空内容")
            }
        }
    }

    /** 非流式一次性补全（自动起标题等轻量后台任务用：小 max_tokens，不进聊天流）。 */
    suspend fun complete(config: ModelConfig, prompt: String, maxTokens: Int = 32): Result<String> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val isMimo = config.url.contains("xiaomimimo.com", true) ||
                    config.provider == com.seltran.data.ApiProviderType.MIMO
                val body = buildJsonObject {
                    put("model", mimoMigratedModel(config.model))
                    put("temperature", 0.3)
                    if (isMimo) {
                        // 轻量后台任务（自动起标题等）：显式关思考，否则 v2.6 默认思考把
                        // 32 token 预算吃光 → 正文空（官方点名的「空回复」坑）。
                        put("thinking", kotlinx.serialization.json.buildJsonObject { put("type", "disabled") })
                        put("max_completion_tokens", maxTokens)
                    } else put("max_tokens", maxTokens)
                    put("messages", turnsJson(listOf(ChatTurn("user", prompt))))
                }.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url(buildEndpoint(config.url, config.key, isMimo))
                    .header("Authorization", "Bearer ${config.key}")
                    .apply { if (isMimo) header("api-key", config.key) }
                    .post(body).build()
                client.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val obj = json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject
                    obj?.get("choices")?.let { c ->
                        (c as? kotlinx.serialization.json.JsonArray)?.firstOrNull()
                    }?.let { ch -> (ch as? kotlinx.serialization.json.JsonObject)?.get("message") }
                        ?.let { m -> (m as? kotlinx.serialization.json.JsonObject)?.get("content") }
                        ?.let { c ->
                            val prim = c as? kotlinx.serialization.json.JsonPrimitive
                            // content 为 JSON null 时返回 null 字符串会污染调用方（曾把标题写成 "null"）
                            if (prim != null && !prim.isString && prim.content == "null") null else prim?.content
                        }
                        ?.takeIf { !it.isNullOrBlank() }
                        ?: throw IllegalStateException("模型返回了空内容")
                }
            }
        }
}
