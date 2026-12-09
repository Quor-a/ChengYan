package com.seltran.browser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 批量动作执行器 —— AI 与内置浏览器之间**唯一**的动作通道。
 * ## 为什么是一批而不是一个个工具
 * 用户裁定：「不管有多少个动作，一个工具调用，不要多个注册」。
 * 所以模型一次调用就能把「打开 → 点搜索框 → 输入 → 回车 → 读结果」写成
 * `actions` 数组，服务端只看到一个 tool call，客户端顺序执行完再一次性回结果：
 * 既省 token（不用每步一次往返），又让"整段操作"有原子语义（中途失败停在原地并回报）。
 * ## 支持的 op
 * `open` `back` `forward` `reload` `stop` `wait` `click` `type` `press` `scroll`
 * `read` `links` `forms` `info` `js` `tab` `ready`（等页面静下来）
 * 开发者工具：`capture`（抓包 list/detail/curl/har/clear）、`console`、`crawl`（真实页面抓取）、
 * `table`（读表格）、`devtools`（把面板叫出来）
 */
object BrowserAutomation {

    /** 渲染内核固定为系统 WebView；工程里不再有第二内核。 */
    const val RENDERER = "系统 WebView（Blink）"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 把一个 URL 或一句搜索词变成可导航地址。 */
    fun normalizeUrl(input: String): String {
        val t = input.trim()
        if (t.isBlank()) return ""
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("file:") ||
            t.startsWith("about:") || t.startsWith("data:") || t.startsWith("javascript:")
        ) return t
        // 形如 example.com / example.com/path?q=1：补 https
        val hostPart = t.substringBefore('/').substringBefore('?')
        if (hostPart.contains('.') && !hostPart.contains(' ')) return "https://$t"
        // 其余当搜索词
        return "https://www.bing.com/search?q=" + java.net.URLEncoder.encode(t, "UTF-8")
    }

    private fun str(o: JsonObject?, key: String): String? =
        (o?.get(key) as? JsonPrimitive)?.takeIf { it.isString || it.content !in setOf("null", "undefined") }?.content

    private fun int(o: JsonObject?, key: String): Int? =
        (o?.get(key) as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()

    private fun bool(o: JsonObject?, key: String): Boolean =
        (o?.get(key) as? JsonPrimitive)?.content == "true"

    /**
     * 执行一整批动作，返回给模型看的文本（JSON）。
     * 每一步都进 `steps` 数组：模型据此判断下一步该怎么走；失败不会抛异常，
     * 而是 `ok:false` + `why`，避免"整批动作因为一个按钮没找到就全废"。
     */
    suspend fun run(argsJson: String): String {
        // 自动化期间把"正在干活"这个事实放到全局：悬浮球 / 小窗据此显示活动指示，
        // 用户就算把它收成一个球，也能看出 AI 还在操作。
        BrowserHub.agentBusy = true
        BrowserHub.agentLabel = ""
        return try {
            runBatch(argsJson)
        } finally {
            BrowserHub.agentBusy = false
            BrowserHub.agentLabel = ""
        }
    }

    private suspend fun runBatch(argsJson: String): String = withContext(Dispatchers.Main) {
        val root = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"why":"参数不是合法 JSON 对象"}"""

        val actions = (root["actions"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?: return@withContext """{"ok":false,"why":"缺少 actions 数组（一次调用请把所有步骤放进 actions）"}"""

        ensureBrowser()

        var engine = awaitEngine(8_000L)
            ?: return@withContext """{"ok":false,"why":"内置浏览器没有准备好（界面未打开或内核初始化失败）。已请求打开浏览器，可稍后重试。"}"""

        val steps = StringBuilder()
        var stepIndex = 0

        fun push(ok: Boolean, op: String, detail: String) {
            if (steps.isNotEmpty()) steps.append(',')
            steps.append("{\"i\":").append(stepIndex).append(",\"op\":").append(JsKit.q(op))
                .append(",\"ok\":").append(ok).append(",\"result\":").append(JsKit.q(detail)).append('}')
            stepIndex++
        }

        /**
         * 把 engine 对齐到「当前活动标签的内核」。
         * 标签页新建 / 切换 / 关闭之后，活动标签换了，但新标签的内核是由界面在下一帧
         * 才挂上的；这里缓存的旧引用会继续在**上一个标签**上干活 —— 用户实测的
         * 「tab new 之后紧跟 open，结果开在旧标签」就是这么来的。
         * 所以每步动手前先对一次；内核还没建好就等它一下。
         */
        suspend fun resync(waitMs: Long = 5_000L): Boolean {
            val live = BrowserHub.activeEngine
            if (live != null) {
                engine = live
                return true
            }
            val e = awaitEngine(waitMs) ?: return false
            engine = e
            return true
        }

        for (a in actions) {
            val op = (str(a, "op") ?: str(a, "action") ?: "").lowercase()
            // 活动标签变了就换引擎，别拿旧 WebView 假装还在当前页
            if (BrowserHub.activeEngine?.let { it !== engine } == true) resync(1_500L)
            // 球/小窗标题条上显示的"它现在在干什么"
            BrowserHub.agentLabel = op
            when (op) {
                "open", "goto", "navigate" -> {
                    val target = normalizeUrl(str(a, "url") ?: str(a, "text") ?: "")
                    if (target.isBlank()) { push(false, op, "缺少 url"); continue }
                    engine.load(target)
                    // 默认 30s：跨境/慢站 25s 常常刚好差一口气，超时后模型会以为打开了、
                    // 其实还停在上一页（后续 read/js 全落空）。宁可多等，也不要假成功。
                    val r = engine.awaitIdle((int(a, "timeout_ms") ?: 30_000).toLong())
                    delay(180) // 等首屏脚本渲染完，否则紧接着 read 会拿到空壳
                    push(
                        r.ok, op,
                        if (r.ok) "已打开 ${r.url}（${r.title}）· 标签 ${BrowserHub.activeIndex + 1}/${BrowserHub.tabs.size}"
                        else "${r.reason}。页面没换来，后续 read/js 仍会读到上一页；" +
                            "可以再发一次 open、或先 wait{ms:2000} 再试。",
                    )
                }

                "back" -> {
                    val gone = engine.goBack()
                    if (!gone) push(false, op, "已在历史起点，退不了")
                    else {
                        val r = engine.awaitIdle((int(a, "timeout_ms") ?: 15_000).toLong())
                        push(r.ok, op, if (r.ok) "已后退到 ${r.url}（${r.title}）" else "已后退：${r.reason}")
                    }
                }

                "forward" -> {
                    val gone = engine.goForward()
                    if (!gone) push(false, op, "已在历史末尾，前进不了")
                    else {
                        val r = engine.awaitIdle((int(a, "timeout_ms") ?: 15_000).toLong())
                        push(r.ok, op, if (r.ok) "已前进到 ${r.url}（${r.title}）" else "已前进：${r.reason}")
                    }
                }

                "reload" -> {
                    engine.reload(); val r = engine.awaitIdle(25_000)
                    push(r.ok, op, if (r.ok) "已刷新 ${r.url}" else "已刷新：${r.reason}")
                }
                "stop" -> { engine.stopLoading(); push(true, op, "已停止加载") }

                // 显式等页面静下来（不要求跳转）：慢站连续 read 之前先来一发
                "ready", "settle", "wait_ready" -> {
                    val r = engine.settle((int(a, "timeout_ms") ?: 10_000).toLong())
                    push(r.ok, op, if (r.ok) "页面已就绪：${r.url}（${r.title}）" else r.reason)
                }

                "wait" -> {
                    val sel = str(a, "selector")
                    val ms = int(a, "ms") ?: int(a, "ms_total") ?: 600
                    if (!sel.isNullOrBlank()) {
                        val ok = withTimeoutOrNull((int(a, "timeout_ms") ?: 8_000).toLong()) {
                            var found = false
                            while (!found) {
                                val r = engine.eval(JsKit.existsSelector(sel)) ?: ""
                                found = JsKit.unquote(r).contains("true")
                                if (!found) delay(150)
                            }
                            true
                        } ?: false
                        push(ok, op, if (ok) "元素已出现：$sel" else "等待元素超时：$sel")
                    } else {
                        delay(ms.toLong().coerceIn(0, 15_000)); push(true, op, "已等待 ${ms}ms")
                    }
                }

                "click" -> {
                    val sel = str(a, "selector")
                    val txt = str(a, "text")
                    val waitMs = (int(a, "timeout_ms") ?: 6_000).toLong()
                    val before = engine.url
                    if (!sel.isNullOrBlank()) {
                        val body = JsKit.unquote(engine.eval(JsKit.clickSelector(sel)))
                        val hit = body.contains("\"ok\":true")
                        push(hit, op, if (hit) tapped(sel, before, engine.settle(waitMs)) else needle(body, "", "点击失败：$sel"))
                    } else if (!txt.isNullOrBlank()) {
                        val body = JsKit.unquote(engine.eval(JsKit.clickText(txt)))
                        val hit = body.contains("\"ok\":true")
                        push(hit, op, if (hit) tapped("「$txt」", before, engine.settle(waitMs)) else needle(body, "", "点击失败「$txt」"))
                    } else push(false, op, "click 需要 selector 或 text")
                }

                "type", "input", "fill" -> {
                    val sel = str(a, "selector")
                    val val_ = str(a, "value") ?: str(a, "text") ?: ""
                    if (sel.isNullOrBlank()) { push(false, op, "type 需要 selector"); continue }
                    val enter = bool(a, "enter") || a["submit"]?.toString() == "true"
                    val before = engine.url
                    val body = JsKit.unquote(engine.eval(JsKit.typeInto(sel, val_, enter)))
                    val hit = body.contains("\"ok\":true")
                    if (!hit) {
                        push(false, op, needle(body, "", "写入失败：$sel"))
                    } else if (enter) {
                        // 回车常常触发整页跳转：必须等新页面，否则下一步读到的是旧结果页
                        push(true, op, tapped("回车提交 $sel", before, engine.settle((int(a, "timeout_ms") ?: 8_000).toLong())))
                    } else {
                        delay(120)
                        push(true, op, "已写入 $sel = $val_")
                    }
                }

                "press" -> {
                    val sel = str(a, "selector")
                    if (sel.isNullOrBlank()) { push(false, op, "press 需要 selector"); continue }
                    val before = engine.url
                    val body = JsKit.unquote(engine.eval(JsKit.typeInto(sel, str(a, "value") ?: "", true)))
                    val hit = body.contains("\"ok\":true")
                    push(
                        hit, op,
                        if (hit) tapped("回车提交 $sel", before, engine.settle((int(a, "timeout_ms") ?: 8_000).toLong()))
                        else needle(body, "", "提交失败：$sel"),
                    )
                }

                "scroll" -> {
                    val sel = str(a, "selector")
                    val dy = int(a, "dy") ?: int(a, "y") ?: 600
                    val r = if (!sel.isNullOrBlank()) engine.eval(JsKit.scrollTo(sel))
                            else engine.eval(JsKit.scrollBy(dy))
                    delay(320)
                    push(JsKit.unquote(r).contains("\"ok\":true"), op, "已滚动")
                }

                "read", "text", "extract" -> {
                    val sel = str(a, "selector")
                    val chars = int(a, "chars") ?: 4000
                    // mode=main / main=true：只要正文，剥掉导航与页脚（读文章、公告、文档时必用）
                    val mainOnly = (str(a, "mode") ?: "").equals("main", true) || bool(a, "main")
                    if (mainOnly && sel.isNullOrBlank()) {
                        val txt = JsKit.unquote(engine.eval(JsKit.mainText(chars)))
                        push(txt.isNotBlank(), op, txt.ifBlank { "没有抽到正文（页面可能是纯 canvas / 需要登录）" })
                        continue
                    }
                    val snap = engine.snapshot(chars)
                    val text = if (sel.isNullOrBlank()) snap.text else runCatching {
                        JsKit.unquote(engine.eval("(document.querySelector(${JsKit.q(sel)})||{}).innerText||''") ?: "")
                    }.getOrDefault("")
                    // 页面还没 complete 就把内容回给模型，它会当成"结果页"——必须标明
                    val warn = if (snap.ready.isNotBlank() && snap.ready != "complete") {
                        "\n（注意：页面仍在加载 readyState=${snap.ready}，正文可能不完整；先 ready/timeout 再读更稳）"
                    } else ""
                    push(text.isNotBlank(), op, text.ifBlank { "（页面没有可见正文：${snap.error}）" } + warn)
                }

                "links" -> {
                    val snap = engine.snapshot(0)
                    val kw = str(a, "filter") ?: str(a, "text") ?: ""
                    val list = snap.links
                        .filter { kw.isBlank() || it.text.contains(kw, true) || it.href.contains(kw, true) }
                        .take(int(a, "limit") ?: 30)
                        .joinToString("\n") { "· ${it.text} → ${it.href}" }
                    push(list.isNotBlank(), op, list.ifBlank { "页面上没有匹配的链接（filter=$kw）" })
                }

                /** 在页面文本里定位一段字，回传片段与选择器。 */
                "find", "search" -> {
                    val want = str(a, "text") ?: str(a, "value") ?: str(a, "query") ?: ""
                    if (want.isBlank()) push(false, op, "find 需要 text")
                    else {
                        val body = JsKit.unquote(engine.eval(JsKit.findText(want, int(a, "limit") ?: 10)))
                        val o = runCatching { org.json.JSONObject(body) }.getOrNull()
                        val n = o?.optInt("n") ?: 0
                        val hits = o?.optJSONArray("hits")
                        val text = buildString {
                            append("命中 $n 处：\n")
                            if (hits != null) for (i in 0 until hits.length()) {
                                val h = hits.optJSONObject(i) ?: continue
                                append("· ").append(h.optString("selector")).append("\n  ")
                                    .append(h.optString("snippet")).append('\n')
                            }
                        }
                        push(n > 0, op, if (n > 0) text else "页面里没有「$want」")
                    }
                }

                "forms" -> {
                    val snap = engine.snapshot(0)
                    val list = snap.inputs.take(int(a, "limit") ?: 30)
                        .joinToString("\n") { "· <${it.tag}> type=${it.type} name=${it.name} placeholder=${it.placeholder}" }
                    push(list.isNotBlank(), op, list.ifBlank { "页面上没有表单控件" })
                }

                "info" -> {
                    val snap = engine.snapshot(0)
                    push(true, op, "url=${snap.url}\ntitle=${snap.title}\nready=${snap.ready}\n渲染=${RENDERER}")
                }

                "js", "eval" -> {
                    val script = str(a, "script") ?: str(a, "code") ?: str(a, "expression") ?: str(a, "js")
                    if (script.isNullOrBlank()) { push(false, op, "js 需要 script"); continue }
                    // 交给 JsKit 包一层：表达式 / return 写法 / 语句块都能跑，且错误原样回报
                    var body = JsKit.unquote(engine.eval(JsKit.wrapUserScript(script)))
                    // 刚切完标签 / 页面还在导航时，第一次 eval 可能空手而归（上下文还没就绪）。
                    // 让页面静一下再打一次 —— 与其让模型以为 js 坏了，不如自己重试一遍。
                    if (body.isBlank() || !body.contains("\"ok\"")) {
                        val r = engine.settle(3_000)
                        if (r.ok || !engine.loading) {
                            val again = JsKit.unquote(engine.eval(JsKit.wrapUserScript(script)))
                            if (again.isNotBlank()) body = again
                        }
                    }
                    val o = runCatching { org.json.JSONObject(body) }.getOrNull()
                    when {
                        o == null -> push(
                            false, op,
                            body.ifBlank { "JS 没有回传任何内容（页面可能正在导航，先 ready 或 wait 一下）" },
                        )
                        !o.optBoolean("ok") -> push(false, op, "JS 报错：${o.optString("why")}")
                        o.optString("kind") == "undefined" -> push(
                            true, op,
                            "脚本已执行，但没有返回值。要取值请让最后一句是一个表达式" +
                                "（如 document.querySelectorAll('.b_algo').length），或写成 return 一个值。",
                        )
                        else -> push(true, op, o.optString("v").ifBlank { "（空字符串）" })
                    }
                }

                "tab" -> {
                    when ((str(a, "tab") ?: "list").lowercase()) {
                        "new", "open" -> {
                            val u = normalizeUrl(str(a, "url") ?: "")
                            BrowserHub.newTab(u)
                            // 新标签的内核要等界面下一帧挂上；不等就会拿到 null 或旧引擎，
                            // 于是紧接着的 open/js 全落在旧标签（用户实测踩过）。
                            if (!resync(6_000L)) {
                                push(false, op, "已新建标签页，但内核还没挂上（界面未就绪），请稍后再试一次")
                            } else {
                                val e = engine
                                // 内核自己会按 t.url 首载；这里只在还没往目标地址走时补一次
                                if (u.isNotBlank() && e.url.trimEnd('/') != u.trimEnd('/')) e.load(u)
                                val r = e.awaitIdle((int(a, "timeout_ms") ?: 25_000).toLong())
                                push(
                                    true, op,
                                    "已新建标签页（共 ${BrowserHub.tabs.size} 个，当前 #${BrowserHub.activeIndex + 1}）：" +
                                        if (r.ok) "${r.url}（${r.title}）" else "加载未完成：${r.reason}",
                                )
                            }
                        }
                        "close" -> {
                            val cur = BrowserHub.activeTab
                            if (cur == null) push(false, op, "没有可关闭的标签页")
                            else {
                                BrowserHub.closeTab(cur)
                                val left = BrowserHub.tabs.size
                                if (left == 0) push(true, op, "已关闭最后一个标签页（共 0 个）")
                                else if (resync(5_000L)) {
                                    val r = engine.settle((int(a, "timeout_ms") ?: 6_000).toLong())
                                    push(true, op, "已关闭，当前 #${BrowserHub.activeIndex + 1}：${r.url}（剩余 $left 个）")
                                } else push(true, op, "已关闭（剩余 $left 个）")
                            }
                        }
                        "next", "prev" -> {
                            val n = BrowserHub.tabs.size
                            if (n <= 1) push(false, op, "只有一个标签页")
                            else {
                                val step = if ((str(a, "tab") ?: "next") == "prev") -1 else 1
                                BrowserHub.select(((BrowserHub.activeIndex + step) % n + n) % n)
                                resync(5_000L)
                                // 切过去的可能是还没加载完的新标签：等它静下来再回话，
                                // 否则紧接一步的 js 会读到空标题（用户实测踩过）。
                                val r = engine.settle((int(a, "timeout_ms") ?: 8_000).toLong())
                                push(
                                    true, op,
                                    "已切到标签 ${BrowserHub.activeIndex + 1}/$n：${r.url}（${r.title}）" +
                                        if (r.ok) "" else "（${r.reason}）",
                                )
                            }
                        }
                        else -> push(
                            true, op,
                            BrowserHub.tabs.mapIndexed { i, t -> "${if (i == BrowserHub.activeIndex) "▸" else " "} ${i + 1}. ${t.title} — ${t.url}" }
                                .joinToString("\n").ifBlank { "（无标签页）" },
                        )
                    }
                }

                // ── 证书与 TLS ──────────────────────────────────────────────
                "cert" -> {
                    val sub = (str(a, "do") ?: str(a, "sub") ?: "list").lowercase()
                    when (sub) {
                        "list", "status" -> push(true, op, BrowserCerts.describe())

                        "import" -> {
                            val b64 = str(a, "p12_base64") ?: str(a, "base64")
                            val path = str(a, "path")
                            val pwd = str(a, "password") ?: ""
                            val name = str(a, "name") ?: str(a, "label") ?: ""
                            val bytes = when {
                                !b64.isNullOrBlank() -> runCatching {
                                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                }.getOrNull()
                                !path.isNullOrBlank() -> runCatching {
                                    java.io.File(path).readBytes()
                                }.getOrNull()
                                else -> null
                            }
                            if (bytes == null || bytes.isEmpty()) {
                                push(false, op, "cert import 需要 p12_base64（或 path）与 password")
                            } else {
                                BrowserCerts.importP12(name, bytes, pwd).fold(
                                    onSuccess = { c ->
                                        engine.applyNetSettings()
                                        push(
                                            true, op,
                                            "已导入并启用客户端证书「${c.label}」：${BrowserCerts.shortName(c.subject)}" +
                                                "（到期 ${BrowserCerts.fmt(c.notAfter)}）",
                                        )
                                    },
                                    onFailure = { push(false, op, "导入失败：${it.message}") },
                                )
                            }
                        }

                        "select", "use" -> {
                            val id = str(a, "id") ?: str(a, "name") ?: str(a, "label")
                            if (id.isNullOrBlank()) {
                                push(false, op, "cert select 需要 id（先用 cert list 看有哪些）")
                            } else {
                                val hit = BrowserCerts.certs.firstOrNull { it.id == id || it.label == id }
                                if (hit == null) {
                                    push(
                                        false, op,
                                        "没有 id/名称 为「$id」的证书。现有：" +
                                            BrowserCerts.certs.joinToString("、") { it.id + "/" + it.label }
                                                .ifBlank { "（无，先用 cert import 导入）" },
                                    )
                                } else if (BrowserCerts.select(hit.id)) {
                                    engine.applyNetSettings()
                                    push(
                                        true, op,
                                        "已切换到客户端证书「${hit.label}」" +
                                            (if (hit.expired()) "（⚠️ 这张证已过期）" else ""),
                                    )
                                } else push(false, op, "切换失败")
                            }
                        }

                        "remove", "delete" -> {
                            val id = str(a, "id") ?: str(a, "name") ?: ""
                            val hit = BrowserCerts.certs.firstOrNull { it.id == id || it.label == id }
                            if (hit != null && BrowserCerts.remove(hit.id)) {
                                push(true, op, "已删除「${hit.label}」")
                            } else push(false, op, "没有找到要删除的证书")
                        }

                        "none", "clear" -> {
                            BrowserCerts.select(null)
                            push(true, op, "已停用客户端证书")
                        }

                        "system" -> {
                            // 系统证书必须由用户在系统选择器里点一下（Android 的硬性设计），
                            // 这里只把界面推到证书面板并说明，不假装已经换好。
                            // 面板长在全屏页上：先把浏览器展开成整页，否则小窗/球上没处显示。
                            BrowserHub.fullRequest = true
                            BrowserHub.panelRequest = "certs"
                            val alias = str(a, "alias")
                            if (!alias.isNullOrBlank()) {
                                BrowserCerts.selectSystem(alias)
                                engine.applyNetSettings()
                                push(true, op, "已选用系统证书别名「$alias」")
                            } else {
                                push(
                                    true, op,
                                    "已打开证书面板：请点「选择系统证书」在系统选择器里挑一张" +
                                        "（Android 不允许程序静默选用系统证书）。" +
                                        "若已知别名，可改用 cert{do:\"system\",alias:\"<别名>\"} 直接指定。" +
                                        "当前：${BrowserCerts.systemAlias ?: "未选用"}",
                                )
                            }
                        }

                        else -> push(
                            false, op,
                            "未知 cert 子动作：$sub（可用 list/import/select/remove/none/system）",
                        )
                    }
                }

                "tls" -> {
                    val sub = (str(a, "do") ?: str(a, "sub") ?: "status").lowercase()
                    when (sub) {
                        "status", "list" -> push(
                            true, op,
                            "策略=${BrowserCerts.policy.label}（${BrowserCerts.policy.wire}）" +
                                "｜信任主机=${BrowserCerts.trustedHosts.joinToString("、").ifBlank { "无" }}" +
                                "｜待确认=${BrowserCerts.challenges.size}" +
                                (BrowserCerts.lastHandshakeNote.takeIf { it.isNotBlank() }
                                    ?.let { "｜最近：$it" } ?: ""),
                        )

                        "policy" -> {
                            val v = str(a, "value") ?: str(a, "policy")
                            if (v.isNullOrBlank()) {
                                push(true, op, "当前策略=${BrowserCerts.policy.wire}（可选 strict / prompt / trust_all）")
                            } else {
                                val p = BrowserCerts.TlsPolicy.of(v)
                                BrowserCerts.changePolicy(p)
                                // 策略收紧后把已排队的挑战清掉，避免挂着不动
                                if (p == BrowserCerts.TlsPolicy.STRICT) {
                                    while (BrowserCerts.challenges.isNotEmpty()) {
                                        BrowserCerts.challenges.first().cancel()
                                        BrowserCerts.challenges.removeAt(0)
                                    }
                                }
                                push(true, op, "TLS 策略已改为 ${p.label}：${p.detail}")
                            }
                        }

                        "trust" -> {
                            val host = str(a, "host") ?: str(a, "value") ?: ""
                            if (host.isBlank()) push(false, op, "tls trust 需要 host")
                            else {
                                BrowserCerts.trustHost(host)
                                // 当前页若正卡在这台主机的警告上，直接放行
                                BrowserCerts.challenges.filter { it.host == host.lowercase() }.forEach { it.proceed() }
                                BrowserCerts.challenges.removeAll { it.host == host.lowercase() }
                                push(true, op, "已信任主机 $host 的证书（仅这一个主机）")
                            }
                        }

                        "untrust" -> {
                            val host = str(a, "host") ?: str(a, "value") ?: ""
                            BrowserCerts.untrustHost(host)
                            push(host.isNotBlank(), op, "已取消信任 $host")
                        }

                        "allow", "continue" -> {
                            val id = (str(a, "id") ?: str(a, "challenge"))?.toLongOrNull()
                            val ok = BrowserCerts.resolveChallenge(id, true)
                            push(ok, op, if (ok) "已放行该证书并继续加载" else "没有待确认的证书警告")
                        }

                        "deny", "block" -> {
                            val id = (str(a, "id") ?: str(a, "challenge"))?.toLongOrNull()
                            val ok = BrowserCerts.resolveChallenge(id, false)
                            push(ok, op, if (ok) "已拒绝该证书，页面会被拦截" else "没有待确认的证书警告")
                        }

                        "pending" -> {
                            val list = BrowserCerts.challenges.joinToString("\n") { "· #${it.id} ${it.host} — ${it.summary}" }
                            push(true, op, list.ifBlank { "没有待确认的证书警告" })
                        }

                        else -> push(
                            false, op,
                            "未知 tls 子动作：$sub（可用 status/policy/trust/untrust/allow/deny/pending）",
                        )
                    }
                }

                // ── 网络 ────────────────────────────────────────────────────
                "cookie" -> {
                    when ((str(a, "do") ?: str(a, "sub") ?: "list").lowercase()) {
                        "list", "show" -> {
                            val u = str(a, "url") ?: engine.url
                            val c = BrowserNet.cookies(u)
                            push(c.isNotBlank(), op, if (c.isBlank()) "$u 下没有 cookie" else "$u 的 cookie：\n$c")
                        }
                        "clear" -> {
                            BrowserNet.clearCookies()
                            push(true, op, "已清空全部 cookie（当前已加载页面刷新后生效）")
                        }
                        else -> push(false, op, "未知 cookie 子动作（可用 list/clear）")
                    }
                }

                "cache" -> {
                    when ((str(a, "do") ?: str(a, "sub") ?: "clear").lowercase()) {
                        "clear" -> {
                            BrowserNet.clearCache()
                            push(true, op, "已清空缓存")
                        }
                        "site", "all" -> {
                            BrowserNet.clearSiteData()
                            push(true, op, "已清 cookie + 缓存（登录态与本地存储一并清掉）")
                        }
                        else -> push(false, op, "未知 cache 子动作（可用 clear/site）")
                    }
                }

                "ua" -> {
                    val v = str(a, "value") ?: str(a, "mode")
                    if (v.isNullOrBlank()) {
                        push(true, op, "当前 UA 模式=${BrowserNet.uaMode.wire}（可选 mobile / desktop / custom）")
                    } else {
                        val custom = str(a, "ua") ?: str(a, "user_agent") ?: ""
                        BrowserNet.setUa(BrowserNet.UaMode.of(v), custom)
                        engine.reload()
                        val r = engine.awaitIdle((int(a, "timeout_ms") ?: 20_000).toLong())
                        push(true, op, "UA 已切到 ${BrowserNet.uaMode.label}，页面已重载（${if (r.ok) r.url else "超时"}）")
                    }
                }

                "auth" -> {
                    when ((str(a, "do") ?: str(a, "sub") ?: "list").lowercase()) {
                        "set", "add" -> {
                            val host = str(a, "host") ?: ""
                            if (host.isBlank()) push(false, op, "auth set 需要 host")
                            else {
                                BrowserNet.putAuth(host, str(a, "user") ?: "", str(a, "password") ?: "")
                                push(true, op, "已保存 $host 的 HTTP 认证凭据（刷新页面即可生效）")
                            }
                        }
                        "remove" -> {
                            val host = str(a, "host") ?: ""
                            push(BrowserNet.removeAuth(host), op, "已删除 $host 的认证凭据")
                        }
                        else -> push(
                            true, op,
                            BrowserNet.httpAuths.joinToString("\n") { "· ${it.host} → ${it.user}" }
                                .ifBlank { "没有保存任何 HTTP 认证凭据" },
                        )
                    }
                }

                "download" -> {
                    val u = normalizeUrl(str(a, "url") ?: "")
                    if (u.isBlank()) push(false, op, "download 需要 url")
                    else {
                        val item = BrowserNet.startDownload(u, "", null, "", 0)
                        push(item != null, op, if (item != null) "已交给系统下载：${item.fileName}" else "下载没能启动")
                    }
                }

                "net" -> {
                    val dl = BrowserHub.downloads.take(5).joinToString("\n") {
                        "· ${it.fileName}（${BrowserNet.downloadState(it.id)}）"
                    }
                    push(true, op, BrowserNet.netInfo() + (if (dl.isNotBlank()) "\n下载：\n$dl" else ""))
                }


                // ── 开发者工具：抓包 / 控制台 / 抓取 / 表格 ─────────────
                "capture", "netlog", "requests" -> {
                    val sub = (str(a, "do") ?: str(a, "sub") ?: "list").lowercase()
                    when (sub) {
                        "list", "show" -> push(
                            true, op,
                            BrowserDevTools.brief(int(a, "limit") ?: 40, str(a, "filter") ?: ""),
                        )

                        "detail" -> {
                            BrowserDevTools.flushNow()
                            val id = (str(a, "id") ?: "").toLongOrNull()
                            val rec = BrowserDevTools.net.lastOrNull { it.id == id }
                            if (rec == null) push(false, op, "没有 #$id 这条记录（先 capture{do:\"list\"} 看编号）")
                            else push(
                                true, op,
                                buildString {
                                    append("#${rec.id} ${rec.method} ${rec.url}\n")
                                    append("状态 ${rec.statusText()} · ${rec.mime} · ${rec.ms}ms · ${rec.sizeLabel}\n")
                                    if (rec.reqHeaders.isNotEmpty()) {
                                        append("\n[请求头]\n")
                                        rec.reqHeaders.forEach { (k, v) -> append("$k: $v\n") }
                                    }
                                    if (rec.reqBody.isNotBlank()) append("\n[请求体]\n").append(rec.reqBody.take(4000)).append('\n')
                                    if (rec.resHeaders.isNotEmpty()) {
                                        append("\n[响应头]\n")
                                        rec.resHeaders.forEach { (k, v) -> append("$k: $v\n") }
                                    }
                                    if (rec.resBody.isNotBlank()) append("\n[响应体]\n").append(rec.resBody.take(6000))
                                },
                            )
                        }

                        "clear" -> {
                            BrowserDevTools.clearNet()
                            push(true, op, "已清空抓包记录")
                        }

                        "har" -> {
                            val har = BrowserDevTools.toHar(engine.url, engine.title)
                            push(true, op, har.take(20000) + if (har.length > 20000) "\n…（已截断，共 ${har.length} 字符）" else "")
                        }

                        "curl" -> {
                            BrowserDevTools.flushNow()
                            val id = (str(a, "id") ?: "").toLongOrNull()
                            val rec = BrowserDevTools.net.lastOrNull { it.id == id }
                            if (rec == null) push(false, op, "没有 #$id 这条记录")
                            else push(true, op, BrowserDevTools.curlOf(rec))
                        }

                        else -> push(false, op, "未知 capture 子动作（可用 list/detail/curl/har/clear）")
                    }
                }

                "console" -> {
                    when ((str(a, "do") ?: str(a, "sub") ?: "list").lowercase()) {
                        "list", "show" -> push(
                            true, op,
                            BrowserDevTools.consoleText(int(a, "limit") ?: 60),
                        )
                        "clear" -> {
                            BrowserDevTools.clearConsole(); push(true, op, "已清空控制台")
                        }
                        else -> push(false, op, "未知 console 子动作（可用 list/clear）")
                    }
                }

                /**
                 * 抓取：列表页 → 字段 → 翻页。
                 * 与 SeltranBox 的 crawler 不同：这条线跑在真实页面里，能带登录态、能点"下一页"、
                 * 能滚懒加载 —— 静态 HTML 抓不到的站点用它。
                 */
                "crawl", "scrape" -> {
                    val fieldsRaw = a["fields"]
                    val fields = when (fieldsRaw) {
                        is JsonArray -> fieldsRaw.mapNotNull { el ->
                            when (el) {
                                is JsonPrimitive -> BrowserCrawler.parseFields(el.content).firstOrNull()
                                is JsonObject -> {
                                    val name = str(el, "name") ?: str(el, "key") ?: return@mapNotNull null
                                    BrowserCrawler.Field(name, str(el, "selector") ?: "", str(el, "attr") ?: "")
                                }
                                else -> null
                            }
                        }
                        is JsonPrimitive -> BrowserCrawler.parseFields(fieldsRaw.content)
                        else -> emptyList()
                    }
                    val recipe = BrowserCrawler.Recipe(
                        url = str(a, "url") ?: "",
                        itemSelector = str(a, "item") ?: str(a, "item_selector") ?: "",
                        listSelector = str(a, "list") ?: str(a, "list_selector") ?: "",
                        fields = fields,
                        nextSelector = str(a, "next") ?: str(a, "next_selector") ?: "",
                        maxPages = int(a, "pages") ?: int(a, "max_pages") ?: 1,
                        maxItems = int(a, "limit") ?: int(a, "max_items") ?: 100,
                        delayMs = (int(a, "delay_ms") ?: 700).toLong(),
                        scrollTimes = int(a, "scroll") ?: 0,
                        waitSelector = str(a, "wait") ?: str(a, "wait_selector") ?: "",
                    )
                    val bad = recipe.validate()
                    if (bad != null) push(false, op, bad)
                    else {
                        val r = BrowserCrawler.run(engine, recipe) { BrowserHub.agentLabel = it }
                        push(
                            r.rows.isNotEmpty(), op,
                            "抓到 ${r.rows.size} 条 / ${r.pages} 页（${r.stopReason}，${r.ms}ms）\n" +
                                r.table(int(a, "preview") ?: 20) + "\n\n完整 JSON：\n" + r.toJson().take(12000),
                        )
                    }
                }

                /** 把页面里的表格读成行列（工资条、赛程、价格表这种，read 会读成一条长文本）。 */
                "table", "tables" -> {
                    val sel = str(a, "selector") ?: "table"
                    val limit = int(a, "limit") ?: 20
                    val js = """
                        (function(){
                          var out = [];
                          var tables = document.querySelectorAll(${JsKit.q(sel)});
                          for (var t = 0; t < tables.length && t < 5; t++) {
                            var rows = tables[t].querySelectorAll('tr');
                            var data = [];
                            for (var i = 0; i < rows.length && data.length < $limit; i++) {
                              var cells = rows[i].querySelectorAll('th,td');
                              var row = [];
                              for (var c = 0; c < cells.length; c++) row.push((cells[c].innerText || '').trim().replace(/\s+/g, ' '));
                              if (row.length) data.push(row);
                            }
                            if (data.length) out.push({index: t, rows: data});
                          }
                          return JSON.stringify({tables: out.length, data: out});
                        })()
                    """.trimIndent()
                    val body = JsKit.unquote(engine.eval(js))
                    val o = runCatching { org.json.JSONObject(body) }.getOrNull()
                    if (o == null || o.optInt("tables") == 0) push(false, op, "页面上没有匹配的表格（$sel）")
                    else push(true, op, o.toString())
                }

                /** 把开发者工具面板叫到前台：用户可以亲眼看抓到的请求与日志。 */
                "devtools", "dev" -> {
                    val t = (str(a, "tab") ?: "net").lowercase()
                    BrowserHub.fullRequest = true
                    BrowserHub.panelRequest = t
                    push(true, op, "已打开开发者工具（$t）")
                }

                else -> push(false, op, "未知 op：$op")
            }
        }

        // 收尾：给一份当前页面的概览，模型不额外调用就能判断成败
        val snap = engine.snapshot(600)
        buildString {
            append("{\"ok\":true,\"renderer\":").append(JsKit.q(RENDERER))
            append(",\"url\":").append(JsKit.q(snap.url.ifBlank { engine.url }))
            append(",\"title\":").append(JsKit.q(snap.title.ifBlank { engine.title }))
            append(",\"steps\":[").append(steps).append(']')
            append(",\"tls\":").append(JsKit.q(BrowserCerts.policy.wire))
            append(",\"cert\":").append(JsKit.q(
                BrowserCerts.activeCertId?.let { id -> BrowserCerts.certs.firstOrNull { it.id == id }?.label }
                    ?: BrowserCerts.systemAlias ?: ""
            ))
            append(",\"page\":").append(snap.toJson()).append('}')
        }
    }

    /**
     * 点击/提交后的一句话结论 —— 必须**区分三种情况**：
     * 跳走了 / 页面没动 / 没稳定下来。混成一句"已点击"，模型就会想当然往下读，
     * 读到的其实是旧页面（用户实测到的"跳转滞后、内容还是上一页"就是这么来的）。
     */
    private fun tapped(what: String, before: String, r: LoadResult): String = when {
        !r.ok -> "已点击 $what，但页面没准备好：${r.reason}"
        r.url.isNotBlank() && before.isNotBlank() && !r.url.trimEnd('/').equals(before.trimEnd('/'), true) ->
            "已点击 $what → 已跳转到 ${r.url}（${r.title}）"
        else -> "已点击 $what（页面没有跳转，仍在 ${r.url.ifBlank { before }}）"
    }

    /** 从 JS 返回体里挑一句人话（失败原因原样带出）。 */
    private fun needle(body: String, ok: String, fail: String): String {
        if (body.contains("\"ok\":true")) return ok
        val why = runCatching {
            org.json.JSONObject(
                if (body.trimStart().startsWith("{")) body else "{}",
            ).optString("why")
        }.getOrDefault("")
        return if (why.isNotBlank()) "$fail（$why）" else fail
    }

    /**
     * 让界面把浏览器摆出来（AI 主动唤起；用户不用先手动点开）。
     * 🔴 用户裁定（v1.9.72）：**先球，点击球才进小窗**。
     *   - AI 跑自动化时只浮一颗球，不占屏、不打断用户正在看的对话；
     *   - 球态下内核照建、页面照跑（球态沿用同一个视口尺寸，只是挪到屏外），
     *     所以 click / type / read 全部照旧可用；
     *   - 用户点球 → 小窗；小窗右上角「全屏」→ 全屏页。
     */
    private suspend fun ensureBrowser() {
        if (BrowserHub.activeEngine != null) {
            if (BrowserHub.presence == Presence.HIDDEN) BrowserHub.toBubble()
            return
        }
        // 标签与内核由悬浮层的 ensureReady 在建：这里只负责把形态摆成球。
        // 🔴 直接赋 BUBBLE 而不是 toBubble()：此刻可能还没有活动标签，
        //    toBubble() 会因为"没有可显示的东西"折回 HIDDEN，悬浮层就永远不会去建内核。
        BrowserHub.presence = Presence.BUBBLE
        // 等界面把 View 挂上去（悬浮层组合 + 首帧）
        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline && BrowserHub.activeEngine == null) delay(120)
    }

    private suspend fun awaitEngine(timeoutMs: Long): BrowserEngine? =
        withTimeoutOrNull(timeoutMs) {
            while (BrowserHub.activeEngine == null) delay(100)
            BrowserHub.activeEngine
        }
}
