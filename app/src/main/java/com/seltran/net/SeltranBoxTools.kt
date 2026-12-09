package com.seltran.net

import android.content.Context
import com.seltran.seltranbox.SeltranBoxCapture
import com.seltran.seltranbox.SeltranBoxNet
import com.seltran.seltranbox.SeltranBoxRuntime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * SeltranBox 脚本匣引擎的 AI 入口 —— **一个工具、全动作**。
 *
 * 为什么收成一个：和 `kaleidobox` / `browser` / `speak` 同一条规矩
 * （用户裁定「不管多少个动作，一个工具调用」）。模型一次调用就能
 * 「写脚本包 → 打包 → 跑 → 看产物」，或直接一条 HTTP / 一次爬取 / 一段抓包。
 *
 * 能力（**零闸门**：没有域名白名单、robots、限额、脱敏、路径锁、强制签名）：
 *  · 固定脚本包：write / pack / unpack / info / list / run / exec
 *  · 完整 HTTP：任意方法/头/体/cookie/认证/代理/不校验证书；完整响应含正文 base64
 *  · 完整爬虫：CSS 选择器、schema 结构化抽取、链接、表格、正则、队列爬取、四种导出
 *  · 完整抓包：本地代理 + CONNECT 隧道 + 完整 HAR（请求/响应头与正文不脱敏不截断）+ CA
 *  · Shell / 文件读写删列 / 存储
 *
 * 真正的实现在 `com.seltran.seltranbox`（Rhino 引擎 + OkHttp + Jsoup），这里只是薄门面。
 */
object SeltranBoxTools {

    const val TOOL = "seltranbox"

    fun owns(name: String): Boolean = name == TOOL

    private val ACTIONS = listOf(
        // 固定脚本包（自写 → 打包 → 运行）
        "write", "pack", "unpack", "info", "list", "run", "exec",
        // 网络 / 爬虫
        "http", "fetch", "download",
        "select", "extract", "links", "table", "text", "regex", "crawl", "export",
        // 抓包
        "capture.start", "capture.stop", "capture.status", "capture.entries",
        "capture.export", "capture.clear", "capture.ca", "har.summary",
        // Shell / 文件
        "shell", "files.read", "files.write", "files.list", "files.delete", "files.mkdir",
        // 元
        "status", "apis",
    )

    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", TOOL)
                put(
                    "description",
                    "脚本匣引擎（无限制）：自写固定脚本包并运行，附带完整 HTTP / 爬虫 / 抓包 / Shell / 文件能力。\n" +
                        "\n" +
                        "【固定脚本包】脚本包是 .sbox（ZIP，根目录 manifest.json + 入口 main.js），" +
                        "用户/AI 可以自己写、打包、反复运行。\n" +
                        "· write：写脚本包源码。参数 id/name/code 或 files（{相对路径:内容}）。落盘后可直接 run。\n" +
                        "· pack / unpack / info / list：打包成 .sbox（源目录传 src）/ 解包 / 看清单 / 列已装包。\n" +
                        "· run：运行 .sbox 或目录，参数 src（路径或包 id）、config、timeoutMs（0=不限时）。" +
                        "返回 state/stdout/apiCalls/result（最后一个表达式的值）/out（脚本写出的文件全文）。\n" +
                        "· exec：直接跑一段 JS，不用先建包。参数 code 或 files。结果同样在 result 里。\n" +
                        "\n" +
                        "【结果判读（重要，别瞎试）】ok=true 才算脚本跑成功。ok=false 时先看 error.where：" +
                        "engine=引擎/依赖故障（改脚本一点用没有，先调 status 看 engineProbe.ok，" +
                        "它同时给出 phase 与缺的类名）；script=脚本自身报错（按 error.message 与 stdout 里 " +
                        "[fatal] [脚本] 那行改）；timeout=超时（调大 timeoutMs 或把步骤拆小）。" +
                        "engineProbe.actual 正常为 \"2:pong:json:6\"（一条表达式同时自证算术、" +
                        "JavaMembers 反射、JSON 全局三条链路）。\n" +
                        "\n" +
                        "【脚本 API 契约｜照这个写，别按平常用 JS 的直觉猜】\n" +
                        "1) 所有 API 返回**包封对象**，不是裸值：net.get(u)={status,body,headers,bytes}；" +
                        "files.read(p)={ok,path,text,bytes}；crawler.select(...)={ok,result:[...]}；" +
                        "shell.exec(c)={code,stdout,stderr}。一律取字段：.body/.text/.result/.stdout。\n" +
                        "2) \$sb 上的字段全是**方法**：\$sb.runId()、\$sb.manifest()、\$sb.config()、" +
                        "\$sb.unrestricted()。不想加括号就用取值版 \$sb.meta.runId / \$sb.meta.pkgDir / " +
                        "\$sb.meta.version。\n" +
                        "3) crawler.select(html, sel[, opts])：opts 是对象，mode=text|attr|html|node，" +
                        "attr 只在 mode='attr' 时用。第三个参数传 'text' 这类字符串现在也认，但别依赖。\n" +
                        "4) 结果怎么拿：入口脚本**最后一个表达式的值**会回传到 result（exec 与 run 都有）；" +
                        "要落文件就 files.write('x.json', ...)，相对路径写进 out/，run 结束时 out 字段回传全文。" +
                        "两者都没给时返回里会带一句 hint 告诉你缺什么。\n" +
                        "5) 同一作用域**不能重复 const/let**（Rhino ES6 会报 redeclaration）：换名，或用 var。\n" +
                        "6) require 只加载包内其它文件，如 require('lib/a.js')；require 入口自身会抛 " +
                        "E_REQUIRE_SELF（旧版是静默把整个脚本重跑一遍，日志和副作用出现两遍）。\n" +
                        "7) pack 的源目录参数是 src（别名 dir/path/source 也认），值是 write 返回的 dir；" +
                        ".sbox 落点用 out。\n" +
                        "脚本示例：\n" +
                        "  var r = net.get('https://example.com');\n" +
                        "  console.log(r.status, r.bytes);\n" +
                        "  var titles = crawler.select(r.body, 'h1').result;\n" +
                        "  files.write('titles.json', JSON.stringify(titles));\n" +
                        "  titles.length;   // ← 最后一个表达式，会回传到 result\n" +
                        "\n" +
                        "【完整 HTTP】http/fetch/download：method、url、headers（Authorization/Cookie 原样发送）、" +
                        "params、body、bodyBase64、json、cookies、auth、proxy/proxies、verifySsl、followRedirects、timeoutMs。" +
                        "返回完整 status/headers/body/bodyBase64/bytes/elapsedMs/cookies/history。\n" +
                        "\n" +
                        "【完整爬虫】select（CSS，mode=text/attr/html/node）、extract（schema={字段:{selector,mode,attr,multiple,regex}}）、" +
                        "links、table、text、regex、crawl（start/url、depth、maxPages=0 不限、linkPattern、sameHost、delayMs、out、format）、" +
                        "export（jsonl/json/csv/tsv）。可直接给 url 代替 html。\n" +
                        "\n" +
                        "【完整抓包】capture.start（host/port，port=0 自动选端口）起本地 HTTP 代理，" +
                        "HTTP 请求/响应全量落 HAR；HTTPS 走 CONNECT 隧道记元数据；" +
                        "**脚本自身的 HTTPS 无需 MITM——响应在 HAR 里就是完整明文**。" +
                        "capture.status/entries/export/clear 管理，capture.ca 生成可导出的本地 CA。" +
                        "所有 net.* 调用都会自动完整落 HAR（不脱敏、不截断正文）。\n" +
                        "\n" +
                        "【其它】shell（cmd，返回完整 stdout/stderr/code）、files.read/write/list/delete/mkdir（任意路径）、status（引擎状态）、apis（可用 API 清单）。",
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            put("description", "要执行的动作")
                            putJsonArray("enum") { ACTIONS.forEach { add(JsonPrimitive(it)) } }
                        }
                        putJsonObject("code") { put("type", "string"); put("description", "exec 的 JS 源码") }
                        putJsonObject("files") {
                            put("type", "object")
                            put("description", "write/exec 的文件表 {相对路径: 内容}，至少含 main.js 或由 code 提供")
                        }
                        putJsonObject("id") { put("type", "string"); put("description", "脚本包 id，如 com.me.spider") }
                        putJsonObject("name") { put("type", "string"); put("description", "脚本包显示名") }
                        putJsonObject("src") { put("type", "string"); put("description", "run 的源：.sbox 路径、目录路径或包 id") }
                        putJsonObject("package") { put("type", "string"); put("description", "unpack/info 的 .sbox 路径") }
                        putJsonObject("dest") { put("type", "string"); put("description", "unpack 的目标目录") }
                        putJsonObject("out") { put("type", "string"); put("description", "输出路径（pack/export/download/files.write）") }
                        putJsonObject("config") { put("type", "object"); put("description", "运行期配置，注入脚本 \$sb.config()") }
                        putJsonObject("timeoutMs") { put("type", "integer"); put("description", "超时毫秒；0/不填 = 不限时") }
                        putJsonObject("format") { put("type", "string"); put("description", "导出格式 jsonl/json/csv/tsv") }

                        // HTTP
                        putJsonObject("method") { put("type", "string"); put("description", "HTTP 方法，默认 GET") }
                        putJsonObject("url") { put("type", "string"); put("description", "目标 URL（任意域名）") }
                        putJsonObject("headers") { put("type", "object"); put("description", "请求头，原样发送不脱敏") }
                        putJsonObject("params") { put("type", "object"); put("description", "URL 查询参数") }
                        putJsonObject("body") { put("type", "string"); put("description", "请求体文本") }
                        putJsonObject("bodyBase64") { put("type", "string"); put("description", "二进制请求体 base64") }
                        putJsonObject("json") { put("type", "object"); put("description", "JSON 请求体") }
                        putJsonObject("cookies") { put("type", "object"); put("description", "附加 cookies") }
                        putJsonObject("proxy") { put("type", "string"); put("description", "代理 host:port，可指向 capture.start 的端口") }
                        putJsonObject("verifySsl") { put("type", "boolean"); put("description", "是否校验证书，默认 true") }

                        // 爬虫
                        putJsonObject("html") { put("type", "string"); put("description", "HTML 源码（与 url 二选一）") }
                        putJsonObject("selector") { put("type", "string"); put("description", "CSS 选择器") }
                        putJsonObject("mode") { put("type", "string"); put("description", "select 模式 text/attr/html/node") }
                        putJsonObject("attr") { put("type", "string"); put("description", "mode=attr 的属性名") }
                        putJsonObject("schema") { put("type", "object"); put("description", "extract 的结构化规则") }
                        putJsonObject("base") { put("type", "string"); put("description", "links 的相对链接基准") }
                        putJsonObject("pattern") { put("type", "string"); put("description", "链接/正文正则") }
                        putJsonObject("text") { put("type", "string"); put("description", "regex 的输入文本") }
                        putJsonObject("group") { put("type", "integer"); put("description", "regex 捕获组编号") }
                        putJsonObject("depth") { put("type", "integer"); put("description", "crawl 深度，默认 2；0=不限") }
                        putJsonObject("maxPages") { put("type", "integer"); put("description", "crawl 页数上限，0=不限") }
                        putJsonObject("sameHost") { put("type", "boolean"); put("description", "crawl/links 是否只留同域") }
                        putJsonObject("delayMs") { put("type", "integer"); put("description", "crawl 每页间隔毫秒") }
                        putJsonObject("limit") { put("type", "integer"); put("description", "条数上限，0=全量") }
                        putJsonObject("rows") { put("type", "array"); put("description", "export 的数据行") }

                        // 抓包
                        putJsonObject("port") { put("type", "integer"); put("description", "抓包代理端口，0=自动") }
                        putJsonObject("host") { put("type", "string"); put("description", "抓包代理绑定地址，默认 127.0.0.1") }

                        // Shell / 文件
                        putJsonObject("cmd") { put("type", "string"); put("description", "shell 命令") }
                        putJsonObject("path") { put("type", "string"); put("description", "文件/目录路径") }
                        putJsonObject("data") { put("type", "string"); put("description", "files.write 的内容") }
                    }
                    putJsonArray("required") { add(JsonPrimitive("action")) }
                }
            }
        },
    )

    fun execute(ctx: Context, name: String, argsJson: String): String {
        if (name != TOOL) return "未知工具：$name"
        val a = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrElse { JSONObject() }
        val action = a.optString("action", "").trim().lowercase()
        if (action.isEmpty()) return "需要 action。可用：${ACTIONS.joinToString(", ")}"
        return try {
            val out: JSONObject = when (action) {
                // ---------- 固定脚本包 ----------
                "write" -> SeltranBoxRuntime.write(ctx, a)
                "pack" -> SeltranBoxRuntime.pack(ctx, a)
                "unpack" -> SeltranBoxRuntime.unpack(ctx, a)
                "info" -> SeltranBoxRuntime.info(ctx, a)
                "list" -> SeltranBoxRuntime.list(ctx)
                "run" -> SeltranBoxRuntime.run(ctx, a)
                "exec" -> SeltranBoxRuntime.exec(ctx, a)

                // ---------- HTTP ----------
                "http" -> SeltranBoxNet.http(ctx, a)
                "fetch" -> SeltranBoxNet.fetch(ctx, a.optString("url"), a)
                "download" -> SeltranBoxNet.download(ctx, a)

                // ---------- 爬虫 ----------
                "select" -> htmlOf(ctx, a) { body ->
                    JSONObject().put("ok", true).put("result", SeltranBoxNet.select(
                        body, a.optString("selector"), a.optString("mode", "text"),
                        a.optString("attr", "href"), a.optInt("limit", 0)))
                }
                "extract" -> htmlOf(ctx, a) { body ->
                    JSONObject().put("ok", true).put("result", SeltranBoxNet.extract(
                        body, a.optJSONObject("schema") ?: JSONObject()))
                }
                "links" -> htmlOf(ctx, a) { body ->
                    JSONObject().put("ok", true).put("result", SeltranBoxNet.links(
                        body, a.optString("base", a.optString("url")),
                        a.optString("pattern", "").takeIf { it.isNotBlank() },
                        a.optBoolean("sameHost", false), a.optInt("limit", 0)))
                }
                "table" -> htmlOf(ctx, a) { body ->
                    JSONObject().put("ok", true).put("result",
                        SeltranBoxNet.table(body, a.optString("selector", "table")))
                }
                "text" -> htmlOf(ctx, a) { body ->
                    JSONObject().put("ok", true).put("result", SeltranBoxNet.text(body))
                }
                "regex" -> JSONObject().put("ok", true).put("result", SeltranBoxNet.regexAll(
                    a.optString("text", a.optString("html")), a.optString("pattern"),
                    a.optInt("group", 0)))
                "crawl" -> SeltranBoxNet.crawl(ctx, absOut(ctx, a))
                "export" -> JSONObject().put("ok", true).put("result", SeltranBoxNet.export(
                    a.optJSONArray("rows") ?: JSONArray(),
                    absPath(ctx, a.optString("out", "export.jsonl")),
                    a.optString("format", "jsonl")))

                // ---------- 抓包 ----------
                "capture.start" -> SeltranBoxCapture.start(ctx, a)
                "capture.stop" -> SeltranBoxCapture.stop(ctx)
                "capture.status" -> SeltranBoxCapture.status(ctx)
                "capture.entries" -> {
                    val all = SeltranBoxNet.Har.merged(ctx)
                    val limit = a.optInt("limit", 100)
                    val slice = JSONArray()
                    val n = if (limit <= 0) all.length() else minOf(limit, all.length())
                    for (i in 0 until n) slice.put(all.getJSONObject(i))
                    JSONObject().put("ok", true).put("total", all.length())
                        .put("returned", slice.length()).put("entries", slice)
                        .put("hint", "默认返回 100 条；limit=0 取全量，或 capture.export 落到文件")
                }
                "capture.export" -> {
                    val f = File(absPath(ctx, a.optString("out", "capture.har")))
                    f.parentFile?.mkdirs()
                    val src = SeltranBoxNet.Har.file(ctx)
                    val doc = JSONObject().put("log", JSONObject()
                        .put("version", "1.2")
                        .put("creator", JSONObject().put("name", "SeltranBox")
                            .put("version", SeltranBoxRuntime.RUNTIME_VERSION))
                        .put("entries", SeltranBoxNet.Har.merged(ctx)))
                    f.writeText(doc.toString())
                    JSONObject().put("ok", true).put("path", f.absolutePath)
                        .put("bytes", f.length())
                        .put("sourceEntries", SeltranBoxNet.Har.merged(ctx).length())
                        .put("source", src.absolutePath)
                }
                "capture.clear" -> {
                    SeltranBoxNet.Har.clear(ctx)
                    JSONObject().put("ok", true).put("cleared", true)
                }
                "capture.ca" -> SeltranBoxCapture.ca(ctx)
                "har.summary" -> JSONObject().put("ok", true)
                    .put("result", SeltranBoxNet.Har.summary(ctx))

                // ---------- Shell / 文件 ----------
                "shell" -> {
                    val cmd = a.optString("cmd", "")
                    if (cmd.isBlank()) JSONObject().put("ok", false)
                        .put("error", JSONObject().put("code", "E_BAD_ARGS").put("message", "cmd 不能为空"))
                    else {
                        val t0 = System.currentTimeMillis()
                        val p = Runtime.getRuntime().exec(arrayOf("/system/bin/sh", "-c", cmd))
                        val so = p.inputStream.bufferedReader().readText()
                        val se = p.errorStream.bufferedReader().readText()
                        val t = a.optLong("timeoutMs", 0)
                        val done = if (t > 0) p.waitFor(t, java.util.concurrent.TimeUnit.MILLISECONDS)
                        else { p.waitFor(); true }
                        val code = if (done) p.exitValue() else { p.destroyForcibly(); 124 }
                        JSONObject().put("ok", true).put("code", code)
                            .put("stdout", so).put("stderr", se)
                            .put("timedOut", !done).put("truncated", false)
                            .put("durationMs", System.currentTimeMillis() - t0).put("cmd", cmd)
                    }
                }
                "files.read" -> {
                    val f = File(absPath(ctx, a.optString("path")))
                    if (!f.isFile) JSONObject().put("ok", false)
                        .put("error", JSONObject().put("code", "E_NOT_FOUND").put("message", f.absolutePath))
                    else JSONObject().put("ok", true).put("path", f.absolutePath)
                        .put("text", f.readText()).put("bytes", f.length())
                }
                "files.write" -> {
                    val f = File(absPath(ctx, a.optString("path")))
                    f.parentFile?.mkdirs()
                    f.writeText(a.optString("data", a.optString("content", "")))
                    JSONObject().put("ok", true).put("path", f.absolutePath).put("bytes", f.length())
                }
                "files.list" -> {
                    val f = File(absPath(ctx, a.optString("path", ".")))
                    val d = if (f.isDirectory) f else f.parentFile
                    val arr = JSONArray()
                    d?.listFiles()?.sortedBy { it.name }?.forEach {
                        arr.put(JSONObject().put("name", it.name).put("dir", it.isDirectory)
                            .put("bytes", if (it.isFile) it.length() else 0))
                    }
                    JSONObject().put("ok", true).put("path", d?.absolutePath ?: "")
                        .put("items", arr).put("count", arr.length())
                }
                "files.delete" -> {
                    val f = File(absPath(ctx, a.optString("path")))
                    JSONObject().put("ok", true).put("deleted", f.delete())
                        .put("path", f.absolutePath)
                }
                "files.mkdir" -> {
                    val f = File(absPath(ctx, a.optString("path")))
                    JSONObject().put("ok", f.mkdirs() || f.isDirectory).put("path", f.absolutePath)
                }

                // ---------- 元 ----------
                "status" -> JSONObject().put("ok", true)
                    .put("runtime", SeltranBoxRuntime.RUNTIME_VERSION)
                    .put("engine", SeltranBoxRuntime.ENGINE_NAME)
                    .put("engineVersion", SeltranBoxRuntime.ENGINE_VERSION)
                    // 引擎自检（缓存 30s）：直接回答「引擎活着吗、缺哪个类」，
                    // 免得再靠一段空脚本去试出 Failed resolution of: Ljavax/lang/model/SourceVersion。
                    .put("engineProbe", engineProbeCached())
                    .put("unrestricted", true)
                    .put("captureRunning", SeltranBoxCapture.isRunning())
                    .put("har", SeltranBoxNet.Har.file(ctx).absolutePath)
                    .put("harEntries", SeltranBoxNet.Har.merged(ctx).length())
                    .put("root", SeltranBoxRuntime.root(ctx).absolutePath)
                    .put("packages", SeltranBoxRuntime.list(ctx).optInt("count"))
                "apis" -> JSONObject().put("ok", true)
                    .put("globals", JSONArray(listOf(
                        "console", "\$sb", "net", "crawler", "capture", "shell",
                        "files", "storage", "app", "device", "require")))
                    .put("net", JSONArray(listOf(
                        "net.http", "net.get", "net.post", "net.put", "net.patch",
                        "net.delete", "net.download", "net.check", "net.robots")))
                    .put("crawler", JSONArray(listOf(
                        "crawler.fetch", "crawler.select", "crawler.selectUrl",
                        "crawler.extract", "crawler.links", "crawler.table",
                        "crawler.text", "crawler.regex", "crawler.crawl", "crawler.export")))
                    .put("capture", JSONArray(listOf(
                        "capture.start", "capture.stop", "capture.status",
                        "capture.entries", "capture.export", "capture.clear",
                        "capture.har", "capture.ca")))
                    .put("files", JSONArray(listOf(
                        "files.read", "files.write", "files.readBinary",
                        "files.writeBinary", "files.list", "files.exists",
                        "files.info", "files.delete", "files.mkdir", "files.join")))

                else -> JSONObject().put("ok", false).put("error", JSONObject()
                    .put("code", "E_UNKNOWN_ACTION")
                    .put("message", "未知 action：'$action'（可用：${ACTIONS.joinToString(", ")}）"))
            }
            out.toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", JSONObject()
                .put("code", "E_INTERNAL")
                .put("message", "${e.javaClass.simpleName}: ${e.message}")).toString()
        }
    }

    /** html 参数优先，否则按 url 抓取。 */
    private inline fun htmlOf(ctx: Context, a: JSONObject, block: (String) -> JSONObject): JSONObject {
        if (a.has("html")) return block(a.optString("html"))
        val url = a.optString("url", "")
        if (url.isBlank()) return JSONObject().put("ok", false)
            .put("error", JSONObject().put("code", "E_BAD_ARGS").put("message", "需要 html 或 url"))
        val r = SeltranBoxNet.fetch(ctx, url, a)
        if (!r.optBoolean("ok")) return r
        return block(r.optString("body"))
    }

    /** 抓包导出与文件类动作：相对路径落 app 私有 seltranbox/out/。 */
    private fun absPath(ctx: Context, p: String): String {
        val s = p.trim().ifBlank { "out.txt" }
        val f = File(s)
        if (f.isAbsolute) return f.absolutePath
        val dir = File(SeltranBoxRuntime.root(ctx), "out").apply { mkdirs() }
        return File(dir, s).absolutePath
    }

    /**
     * 引擎自检结果（缓存 30s）。
     *
     * 为什么要缓存：`status` 是高频调用（模型经常连着查），而自检要起一次 Rhino 上下文。
     * 正常情况下它只要几十毫秒，但引擎真挂死时要等 6s 超时 —— 缓存让「连续问」只付一次代价，
     * 同时 30s 后又会重新测，不会把一次性的故障当成永久结论。
     */
    @Volatile private var probeCache: JSONObject? = null
    @Volatile private var probeAt: Long = 0L

    private fun engineProbeCached(): JSONObject {
        val now = System.currentTimeMillis()
        val c = probeCache
        if (c != null && now - probeAt < 30_000L) return c
        val fresh = runCatching { SeltranBoxRuntime.engineProbe() }
            .getOrElse { e ->
                JSONObject().put("ok", false).put("engine", SeltranBoxRuntime.ENGINE_NAME)
                    .put("version", SeltranBoxRuntime.ENGINE_VERSION)
                    .put("error", JSONObject()
                        .put("code", "E_ENGINE_BOOT")
                        .put("message", e.message ?: e.javaClass.simpleName))
            }
        probeCache = fresh
        probeAt = now
        return fresh
    }

    private fun absOut(ctx: Context, a: JSONObject): JSONObject {
        val o = JSONObject(a.toString())
        val out = o.optString("out", "")
        if (out.isNotBlank()) o.put("out", absPath(ctx, out))
        return o
    }
}
