package com.seltran.seltranbox

import android.content.Context
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SeltranBox 端侧网络层：**完整 HTTP + 完整 HAR + 完整爬虫**，零闸门。
 *
 * 与 `runtime/netservice.py`（PC 侧）语义一致，只是换 OkHttp / Jsoup 实现：
 *  - 任意域名 / 任意方法 / 任意头（Authorization、Cookie 原样发送，不脱敏）
 *  - 响应返回完整状态码、全部响应头、完整正文（文本 + base64）、重定向历史、耗时
 *  - 每次请求自动完整落 HAR（请求/响应头、查询串、cookies、POST 正文、响应正文均不截断）
 *  - 代理可指向 [SeltranBoxCapture] 起的本地端口，也可指向任意外部代理
 *
 * 没有域名白名单、没有 robots 拦截、没有请求数/体积上限、没有正文截断。
 */
object SeltranBoxNet {

    private const val UA = "SeltranBox/2.0 (unrestricted script engine; Android)"

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)   // 0 = 不限时
            .writeTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** verifySsl=false 时用的「信任一切」客户端（自签证书 / MITM 场景）。 */
    private val insecure: OkHttpClient by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
        base.newBuilder()
            .sslSocketFactory(ssl.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    // ------------------------------------------------------------------ //
    // 完整 HTTP
    // ------------------------------------------------------------------ //
    fun http(ctx: Context, a: JSONObject): JSONObject {
        val method = (a.optString("method", "GET").ifBlank { "GET" }).uppercase()
        var url = a.optString("url").trim()
        if (url.isEmpty()) return err("E_BAD_ARGS", "url 不能为空")

        // 查询参数
        a.optJSONObject("params")?.let { p ->
            val sb = StringBuilder()
            p.keys().forEach { k ->
                if (sb.isNotEmpty()) sb.append('&')
                sb.append(java.net.URLEncoder.encode(k, "UTF-8"))
                    .append('=')
                    .append(java.net.URLEncoder.encode(p.optString(k, ""), "UTF-8"))
            }
            if (sb.isNotEmpty()) url += (if (url.contains('?')) "&" else "?") + sb
        }

        val builder = Request.Builder().url(url)
        builder.header("User-Agent", a.optString("userAgent", UA))
        a.optJSONObject("headers")?.let { h ->
            h.keys().forEach { k -> builder.header(k, h.optString(k, "")) }  // 不脱敏、不过滤
        }
        a.optJSONObject("cookies")?.let { c ->
            val sb = StringBuilder()
            c.keys().forEach { k ->
                if (sb.isNotEmpty()) sb.append("; ")
                sb.append(k).append('=').append(c.optString(k, ""))
            }
            if (sb.isNotEmpty()) builder.header("Cookie", sb.toString())
        }
        a.optJSONArray("auth")?.let { au ->
            if (au.length() >= 2) {
                val token = android.util.Base64.encodeToString(
                    "${au.optString(0)}:${au.optString(1)}".toByteArray(), android.util.Base64.NO_WRAP)
                builder.header("Authorization", "Basic $token")
            }
        }

        val bodyText: String = when {
            a.has("bodyBase64") && a.optString("bodyBase64").isNotEmpty() ->
                String(android.util.Base64.decode(a.optString("bodyBase64"),
                    android.util.Base64.DEFAULT), Charsets.UTF_8)
            a.has("json") && !a.isNull("json") -> {
                builder.header("Content-Type", "application/json")
                a.opt("json").let { if (it is String) it else (it?.toString() ?: "") }
            }
            else -> a.optString("body", "")
        }
        if (method != "GET" && method != "HEAD" || bodyText.isNotEmpty()) {
            val ct = a.optString("contentType", "").ifBlank {
                builder.build().header("Content-Type") ?: "application/octet-stream"
            }
            builder.method(method, if (bodyText.isEmpty()) null
            else bodyText.toRequestBody(ct.toMediaTypeOrNull()))
        } else {
            builder.method(method, null)
        }

        val client = buildClient(a)
        val started = System.currentTimeMillis()
        return try {
            client.newCall(builder.build()).execute().use { r ->
                val raw = r.body?.bytes() ?: ByteArray(0)
                val text = String(raw, Charsets.UTF_8)
                val dur = (System.currentTimeMillis() - started).toInt()
                val out = JSONObject()
                    .put("ok", true)
                    .put("status", r.code)
                    .put("reason", r.message)
                    .put("url", r.request.url.toString())
                    .put("bytes", raw.size)
                    .put("elapsedMs", dur)
                    .put("body", text)
                    .put("bodyBase64", android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP))
                val hs = JSONObject()
                r.headers.forEach { (k, v) -> hs.put(k, v) }
                out.put("headers", hs)
                val hist = JSONArray()
                r.priorResponse?.let { pr ->
                    hist.put(JSONObject().put("status", pr.code).put("url", pr.request.url.toString()))
                }
                out.put("history", hist)
                val ck = JSONObject()
                r.headers("Set-Cookie").forEach { c -> c.substringBefore('=').let { ck.put(it.trim(), c) } }
                out.put("cookies", ck)
                Har.add(ctx, method, r.request.url.toString(), r.code, r.message,
                    requestHeaders(builder.build()), responseHeaders(r),
                    bodyText, text, dur, "self")
                Har.save(ctx)
                out
            }
        } catch (e: Throwable) {
            err("E_NETWORK", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun buildClient(a: JSONObject): OkHttpClient {
        var c = if (a.optBoolean("verifySsl", true)) base else insecure
        a.optJSONObject("proxies")?.let { p ->
            val pu = p.optString("http", p.optString("https", ""))
            if (pu.isNotEmpty()) {
                runCatching {
                    val u = java.net.URI(pu)
                    c = c.newBuilder()
                        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(u.host, u.port))).build()
                }
            }
        }
        a.optString("proxy", "").takeIf { it.isNotBlank() }?.let { pu ->
            runCatching {
                val u = java.net.URI(if (pu.contains("://")) pu else "http://$pu")
                c = c.newBuilder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(u.host, u.port))).build()
            }
        }
        val follow = a.optBoolean("followRedirects", true)
        c = c.newBuilder().followRedirects(follow).followSslRedirects(follow).build()
        val t = a.optLong("timeoutMs", 0)
        if (t > 0) c = c.newBuilder().callTimeout(t, TimeUnit.MILLISECONDS).build()
        return c
    }

    private fun requestHeaders(r: Request): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        r.headers.forEach { (k, v) -> m[k] = v }
        return m
    }

    private fun responseHeaders(r: okhttp3.Response): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        r.headers.forEach { (k, v) -> m[k] = v }
        return m
    }

    fun fetch(ctx: Context, url: String, extra: JSONObject? = null): JSONObject {
        val a = JSONObject(extra?.toString() ?: "{}").put("url", url).put("method", "GET")
        return http(ctx, a)
    }

    /** 下载到任意本地路径（无体积上限）。 */
    fun download(ctx: Context, a: JSONObject): JSONObject {
        val r = http(ctx, JSONObject(a.toString()).put("method", "GET"))
        if (!r.optBoolean("ok")) return r
        val out = File(a.optString("out").ifBlank { "download.bin" })
        out.parentFile?.mkdirs()
        val raw = android.util.Base64.decode(r.optString("bodyBase64"), android.util.Base64.DEFAULT)
        out.writeBytes(raw)
        return JSONObject().put("ok", true).put("path", out.absolutePath)
            .put("bytes", raw.size).put("status", r.optInt("status"))
    }

    // ------------------------------------------------------------------ //
    // 完整 HAR
    // ------------------------------------------------------------------ //
    object Har {
        private val entries = ArrayList<JSONObject>()
        private val lock = Any()

        fun file(ctx: Context): File = File(File(ctx.filesDir, "seltranbox"), "capture.har")

        fun add(
            ctx: Context?, method: String, url: String, status: Int, reason: String,
            reqHeaders: Map<String, String>, respHeaders: Map<String, String>,
            reqBody: String, respBody: String, durationMs: Int, note: String,
            tunnel: Boolean = false,
        ) {
            val u = runCatching { java.net.URI(url) }.getOrNull()
            val hm = JSONObject()
            reqHeaders.forEach { (k, v) -> hm.put(k, v) }       // 不脱敏
            val rhm = JSONObject()
            respHeaders.forEach { (k, v) -> rhm.put(k, v) }
            val reqH = JSONArray()
            reqHeaders.forEach { (k, v) -> reqH.put(JSONObject().put("name", k).put("value", v)) }
            val respH = JSONArray()
            respHeaders.forEach { (k, v) -> respH.put(JSONObject().put("name", k).put("value", v)) }

            val post = if (reqBody.isNotEmpty()) JSONObject()
                .put("mimeType", "text/plain")
                .put("text", reqBody)                                  // 完整，不截断
                .put("base64", android.util.Base64.encodeToString(reqBody.toByteArray(), android.util.Base64.NO_WRAP))
                .put("size", reqBody.toByteArray().size) else null
            val content = if (tunnel) null else JSONObject()
                .put("size", respBody.toByteArray().size)
                .put("mimeType", respHeaders.entries.firstOrNull {
                    it.key.equals("Content-Type", true) }?.value ?: "text/plain")
                .put("text", respBody)                                 // 完整，不截断
                .put("base64", android.util.Base64.encodeToString(respBody.toByteArray(), android.util.Base64.NO_WRAP))

            val qs = JSONArray()
            u?.rawQuery?.split('&')?.forEach { kv ->
                if (kv.isNotEmpty()) {
                    val p = kv.split('=', limit = 2)
                    qs.put(JSONObject().put("name", p[0] /* 不 URL 解码，保留原文 */)
                        .put("value", p.getOrElse(1) { "" }))
                }
            }
            val cookies = JSONArray()
            reqHeaders.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
                ?.split(';')?.forEach { c ->
                    val p = c.trim().split('=', limit = 2)
                    if (p.size == 2) cookies.put(JSONObject().put("name", p[0]).put("value", p[1]))
                }

            val e = JSONObject()
                .put("startedDateTime", java.text.SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US).format(java.util.Date()))
                .put("time", durationMs)
                .put("request", JSONObject()
                    .put("method", method).put("url", url).put("httpVersion", "HTTP/1.1")
                    .put("headers", reqH).put("headersMap", hm)
                    .put("queryString", qs).put("cookies", cookies)
                    .put("postData", post ?: JSONObject.NULL))
                .put("response", JSONObject()
                    .put("status", status).put("statusText", reason).put("httpVersion", "HTTP/1.1")
                    .put("headers", respH).put("headersMap", rhm)
                    .put("redirectURL", respHeaders.entries.firstOrNull {
                        it.key.equals("Location", true) }?.value ?: "")
                    .put("content", content ?: JSONObject.NULL))
                .put("timings", JSONObject().put("send", 0).put("wait", durationMs).put("receive", 0))
                .put("_seltranbox", JSONObject()
                    .put("note", note).put("tunnel", tunnel)
                    .put("host", u?.host ?: "").put("path", u?.path ?: "/")
                    .put("scheme", u?.scheme ?: ""))
            synchronized(lock) { entries.add(e) }
        }

        fun all(): List<JSONObject> = synchronized(lock) { entries.toList() }

        fun save(ctx: Context): File {
            val f = file(ctx)
            f.parentFile?.mkdirs()
            val doc = JSONObject()
                .put("log", JSONObject()
                    .put("version", "1.2")
                    .put("creator", JSONObject().put("name", "SeltranBox").put("version", "2.0.0"))
                    .put("entries", JSONArray(synchronized(lock) { entries.toList() })))
            f.writeText(doc.toString())
            return f
        }

        fun load(ctx: Context): JSONArray {
            val f = file(ctx)
            if (!f.isFile) return JSONArray()
            return runCatching {
                JSONObject(f.readText()).optJSONObject("log")?.optJSONArray("entries") ?: JSONArray()
            }.getOrDefault(JSONArray())
        }

        /** 文件里已有的 + 本次内存里的（前者覆盖外部客户端流量，后者是脚本自身流量）。 */
        fun merged(ctx: Context): JSONArray {
            val out = JSONArray()
            load(ctx).let { for (i in 0 until it.length()) out.put(it.getJSONObject(i)) }
            all().let { for (i in it.indices) out.put(it[i]) }
            return out
        }

        fun summary(ctx: Context): JSONObject {
            val all = merged(ctx)
            val hosts = LinkedHashSet<String>()
            for (i in 0 until all.length()) {
                val h = all.getJSONObject(i).optJSONObject("_seltranbox")?.optString("host") ?: ""
                if (h.isNotEmpty()) hosts.add(h)
            }
            val f = file(ctx)
            return JSONObject().put("entries", all.length())
                .put("hosts", JSONArray(hosts.toList()))
                .put("path", f.absolutePath)
                .put("bytes", if (f.isFile) f.length() else 0L)
        }

        fun clear(ctx: Context) {
            synchronized(lock) { entries.clear() }
            save(ctx)
        }
    }

    // ------------------------------------------------------------------ //
    // HTML / 爬虫
    // ------------------------------------------------------------------ //
    private fun doc(html: String): Document = Jsoup.parse(html)

    fun select(html: String, selector: String, mode: String = "text",
               attr: String? = null, limit: Int = 0): JSONArray {
        val out = JSONArray()
        val els = doc(html).select(selector)
        val n = if (limit > 0) minOf(limit, els.size) else els.size
        for (i in 0 until n) {
            val el: Element = els[i]
            out.put(when (mode) {
                "attr" -> el.attr(attr ?: "href")
                "html" -> el.outerHtml()
                "node" -> JSONObject().put("tag", el.tagName())
                    .put("text", el.text()).put("attrs", JSONObject(el.attributes().associate {
                        it.key to it.value
                    }))
                else -> el.text()
            })
        }
        return out
    }

    fun extract(html: String, schema: JSONObject): JSONObject {
        val out = JSONObject()
        val d = doc(html)
        schema.keys().forEach { key ->
            val rule = schema.optJSONObject(key) ?: JSONObject().put("selector", schema.optString(key))
            val sel = rule.optString("selector", "")
            val mode = rule.optString("mode", "text")
            val many = rule.optBoolean("multiple", false)
            val rx = rule.optString("regex", "").takeIf { it.isNotBlank() }
            val vals = JSONArray()
            d.select(sel).forEach { el ->
                var v = when (mode) {
                    "attr" -> el.attr(rule.optString("attr", "href"))
                    "html" -> el.outerHtml()
                    else -> el.text()
                }
                if (rx != null) {
                    val m = Pattern.compile(rx).matcher(v)
                    v = if (m.find())
                        (if (m.groupCount() >= 1) (m.group(1) ?: "") else (m.group(0) ?: ""))
                    else ""
                }
                vals.put(v)
            }
            out.put(key, if (many) vals else (if (vals.length() > 0) vals.get(0) else JSONObject.NULL))
        }
        return out
    }

    fun links(html: String, base: String, pattern: String?, sameHost: Boolean,
              limit: Int): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        val host = runCatching { java.net.URI(base).host ?: "" }.getOrDefault("")
        val rx = pattern?.takeIf { it.isNotBlank() }?.let { Pattern.compile(it) }
        for (a in doc(html).select("a[href]")) {
            var href = a.attr("href")
            if (href.startsWith("/") && base.isNotEmpty()) {
                href = base.trimEnd('/') + href
            }
            if (!href.startsWith("http")) continue
            if (rx != null && !rx.matcher(href).find()) continue
            if (sameHost && host.isNotEmpty()) {
                val h2 = runCatching { java.net.URI(href).host ?: "" }.getOrDefault("")
                if (h2 != host) continue
            }
            href = href.substringBefore('#')
            if (!seen.add(href)) continue
            out.put(href)
            if (limit > 0 && out.length() >= limit) break
        }
        return out
    }

    fun table(html: String, selector: String): JSONArray {
        val out = JSONArray()
        doc(html).select(selector).firstOrNull()?.select("tr")?.forEach { tr ->
            val row = JSONArray()
            tr.select("th,td").forEach { c -> row.put(c.text()) }
            if (row.length() > 0) out.put(row)
        }
        return out
    }

    fun text(html: String): String = doc(html).text()

    fun regexAll(text: String, pattern: String, group: Int): JSONArray {
        val out = JSONArray()
        val m = Pattern.compile(pattern).matcher(text)
        while (m.find()) out.put(m.group(group.coerceIn(0, m.groupCount())))
        return out
    }

    /** 队列爬取：BFS、去重、深度、页数（0=不限）、延迟、逐页抽取、导出。 */
    fun crawl(ctx: Context, a: JSONObject): JSONObject {
        val starts = ArrayList<String>()
        a.optJSONArray("start")?.let { for (i in 0 until it.length()) starts.add(it.optString(i)) }
        a.optString("url").takeIf { it.isNotBlank() }?.let { starts.add(it) }
        if (starts.isEmpty()) return err("E_BAD_ARGS", "需要 start 或 url")
        val select = a.optString("select", "").takeIf { it.isNotBlank() }
        val schema = a.optJSONObject("schema")
        val maxPages = a.optInt("maxPages", 0)          // 0 = 不限
        val depth = a.optInt("depth", 2)                // 0/负数 = 不限
        val linkPattern = a.optString("linkPattern", "").takeIf { it.isNotBlank() }
        val sameHost = a.optBoolean("sameHost", false)
        val delay = a.optLong("delayMs", 0)
        val outPath = a.optString("out", "")
        val format = a.optString("format", "jsonl")

        val queue = ArrayDeque<Pair<String, Int>>()
        starts.forEach { queue.add(it to 0) }
        val seen = HashSet<String>()
        val rows = JSONArray()
        var pages = 0
        val startedAt = System.currentTimeMillis()

        while (queue.isNotEmpty()) {
            if (maxPages > 0 && pages >= maxPages) break
            val (url, d) = queue.removeFirst()
            if (!seen.add(url)) continue
            val r = fetch(ctx, url)
            if (!r.optBoolean("ok")) continue
            val html = r.optString("body")
            pages++
            val row = JSONObject().put("url", url).put("status", r.optInt("status"))
            if (select != null) row.put("value", select(html, select).let {
                if (it.length() == 1) it.get(0) else it
            })
            if (schema != null) row.put("data", extract(html, schema))
            rows.put(row)
            if (depth <= 0 || d < depth) {
                val ls = links(html, url, linkPattern, sameHost, 0)
                for (i in 0 until ls.length()) {
                    val u = ls.optString(i)
                    if (!seen.contains(u)) queue.add(u to d + 1)
                }
            }
            if (delay > 0) Thread.sleep(delay)
        }
        val res = JSONObject().put("ok", true)
            .put("pages", pages).put("rows", rows)
            .put("queued", seen.size)
            .put("elapsedMs", System.currentTimeMillis() - startedAt)
        if (outPath.isNotBlank()) res.put("export", export(rows, outPath, format))
        return res
    }

    /** 导出 jsonl / json / csv / tsv 到任意路径。 */
    fun export(rows: JSONArray, out: String, format: String): JSONObject {
        val f = File(out)
        f.parentFile?.mkdirs()
        val list = (0 until rows.length()).map { rows.get(it) }
        val sb = StringBuilder()
        when (format.lowercase()) {
            "json" -> sb.append(JSONArray(list).toString(2))
            "csv", "tsv" -> {
                val sep = if (format.equals("csv", true)) "," else "\t"
                val keys = LinkedHashSet<String>()
                list.forEach { r -> (r as? JSONObject)?.keys()?.forEach { keys.add(it) } }
                sb.append(keys.joinToString(sep)).append('\n')
                list.forEach { r ->
                    sb.append(keys.joinToString(sep) { k ->
                        val v = (r as? JSONObject)?.opt(k)?.toString() ?: ""
                        v.replace("\"", "\"\"").let { if (it.contains(sep) || it.contains('"')) "\"$it\"" else it }
                    }).append('\n')
                }
            }
            else -> list.forEach { sb.append(it.toString()).append('\n') }
        }
        f.writeText(sb.toString())
        return JSONObject().put("rows", list.size).put("path", f.absolutePath)
            .put("bytes", f.length()).put("format", format)
    }

    fun err(code: String, message: String): JSONObject =
        JSONObject().put("ok", false)
            .put("error", JSONObject().put("code", code).put("message", message))
}
