package com.seltranbox.api

import com.seltranbox.channel.ChannelProvider
import com.seltranbox.channel.ScreenFrame
import com.seltranbox.channel.ShellResult
import com.seltranbox.core.model.Limits
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 真机侧「完整抓包 + 爬虫」能力骨架。
 * 与原型 runtime/netservice.py 语义一一对应：
 *   白名单 → robots → 限速/预算 → 真实请求 → HAR 录制（脱敏）→ Jsoup 解析/抽取/队列爬取
 *
 * 合规底线（与文档 docs/08 一致）：
 *   - network.allowHosts 为空 = 拒绝一切真实请求
 *   - 敏感头 Authorization / Cookie / Set-Cookie 在 HAR 里脱敏
 *   - HTTPS 抓包默认只记 CONNECT 元数据；解密需用户自装 CA + 独立授权，本文件不实现
 *   - 不提供绕过登录、验证码、反爬机制的能力
 */
private val REDACT = setOf("authorization", "proxy-authorization", "cookie",
    "set-cookie", "x-api-key", "x-auth-token", "x-csrf-token")

data class NetworkPolicy(
    val allowHosts: List<String> = emptyList(),
    val respectRobots: Boolean = true,
    val userAgent: String = "SeltranBox/1.2 (+contact: owner)",
    val followRedirects: Boolean = true,
    val selfCapture: Boolean = false,
    val limits: Limits = Limits.HARD,
) {
    companion object {
        fun fromManifest(m: JSONObject, limits: Limits): NetworkPolicy {
            val n = m.optJSONObject("network") ?: JSONObject()
            val arr = n.optJSONArray("allowHosts")
            val hosts = (0 until (arr?.length() ?: 0)).mapNotNull { i -> arr?.optString(i) }
            return NetworkPolicy(
                allowHosts = hosts,
                respectRobots = n.optBoolean("respectRobots", true),
                userAgent = n.optString("userAgent", "SeltranBox/1.2 (+contact: owner)"),
                followRedirects = n.optBoolean("followRedirects", true),
                selfCapture = n.optBoolean("selfCapture", false),
                limits = limits,
            )
        }
    }
}

class NetworkDenied(val code: String, msg: String) : Exception("[$code] $msg")

object HostGate {
    /** 精确或 *.example.com 后缀匹配；空白名单全拒绝，不隐式放行内网。 */
    fun check(url: String, policy: NetworkPolicy): String {
        val host = try { URI(url).host?.lowercase() } catch (e: Exception) { null }
            ?: throw NetworkDenied("E_BAD_URL", "仅支持绝对 http/https URL")
        val ok = policy.allowHosts.any { raw ->
            val p = raw.lowercase().trim().trimEnd('.')
            if (p.startsWith("*.")) {
                val suffix = p.removePrefix("*.")
                host == suffix || host.endsWith(".$suffix")
            } else host == p
        }
        if (!ok) throw NetworkDenied("E_HOST_DENIED", "$host 不在 network.allowHosts 白名单内")
        return host
    }
}

/** HAR 1.2 录制：只留响应体摘要，敏感头打码。 */
class HarRecorder(private val file: File) {
    private val entries = JSONArray()
    private val lock = Any()

    fun add(method: String, url: String, status: Int, reqHeaders: Map<String, String>,
            respHeaders: Map<String, String>, bodyPreview: String, ms: Long,
            note: String, tunnel: Boolean = false) {
        fun headers(map: Map<String, String>): JSONObject {
            val o = JSONObject()
            map.forEach { (k, v) ->
                o.put(k, if (k.lowercase() in REDACT) "<redacted>" else v.take(500))
            }
            return o
        }
        val e = JSONObject()
            .put("request", JSONObject().put("method", method).put("url", url)
                .put("headers", headers(reqHeaders)))
            .put("response", JSONObject().put("status", status)
                .put("headers", headers(respHeaders))
                .put("content", JSONObject().put("preview", if (tunnel) "" else bodyPreview.take(2048))))
            .put("time", ms)
            .put("_seltranbox", JSONObject().put("note", note).put("tunnel", tunnel)
                .put("host", try { URI(url).host } catch (e: Exception) { "" }))
        synchronized(lock) { entries.put(e) }
    }

    fun save(): File {
        val doc = JSONObject().put("log", JSONObject()
            .put("version", "1.2")
            .put("creator", JSONObject().put("name", "SeltranBox").put("version", "1.2.0"))
            .put("entries", entries))
        synchronized(lock) {
            file.parentFile?.mkdirs()
            file.writeText(doc.toString(2))
        }
        return file
    }

    fun count() = synchronized(lock) { entries.length() }
}

/** 预算：单运行请求数、累计字节、最小间隔。 */
class NetworkBudget(private val limits: Limits) {
    @Volatile private var requests = 0
    @Volatile private var bytes = 0L
    @Volatile private var last = 0L
    private val lock = Any()

    fun acquire() {
        synchronized(lock) {
            if (requests >= limits.maxRequestsPerRun)
                throw NetworkDenied("E_LIMIT_EXCEEDED", "单运行请求数超限")
            if (bytes >= limits.maxCaptureBytes)
                throw NetworkDenied("E_LIMIT_EXCEEDED", "累计流量超限")
            val wait = limits.minDelayMs - (System.currentTimeMillis() - last)
            if (wait in 1..60000) Thread.sleep(wait)
            last = System.currentTimeMillis()
        }
    }

    fun commit(n: Long) = synchronized(lock) { requests++; bytes += n }
}

/** 真实 HTTP 客户端：OkHttp + CookieJar + HAR 拦截器 + 体积夹取。 */
class SeltranHttpClient(
    private val policy: NetworkPolicy,
    private val har: HarRecorder,
    private val budget: NetworkBudget,
    private val robotGate: (String) -> Boolean = { true },
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(policy.limits.requestTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(policy.limits.requestTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(policy.followRedirects)
        .followSslRedirects(policy.followRedirects)
        .addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            HostGate.check(url, policy)
            if (policy.respectRobots && !robotGate(url))
                throw NetworkDenied("E_ROBOTS_DENIED", "robots.txt 不允许抓取")
            budget.acquire()
            val t0 = System.currentTimeMillis()
            val resp: Response = chain.proceed(req)
            val bodyBytes = resp.body?.bytes() ?: ByteArray(0)
            val clipped = bodyBytes.copyOf(minOf(bodyBytes.size, policy.limits.maxBodyBytes.toInt()))
            budget.commit(bodyBytes.size.toLong())
            if (policy.selfCapture) {
                har.add(req.method, url, resp.code,
                    req.headers.toMap(), resp.headers.toMap(),
                    String(clipped, Charsets.UTF_8), System.currentTimeMillis() - t0, "self")
                har.save()
            }
            resp.newBuilder()
                .body(okhttp3.ResponseBody.create(resp.body?.contentType(), clipped))
                .build()
        })
        .build()

    fun get(url: String): HttpResponse {
        val resp = client.newCall(Request.Builder().url(url)
            .header("User-Agent", policy.userAgent).build()).execute()
        return resp.use {
            HttpResponse(it.code, it.request.url.toString(),
                it.headers.toMap(), it.body?.string().orEmpty())
        }
    }
}

data class HttpResponse(val status: Int, val url: String,
                        val headers: Map<String, String>, val body: String)

/** Jsoup 解析：CSS 选择器 / schema 抽取 / 链接 / 表格 / 纯文本。 */
object HtmlParser {
    fun parse(html: String): Document = Jsoup.parse(html)
    fun select(html: String, selector: String, mode: String = "text",
               attr: String? = null, limit: Int = 500): List<String> =
        parse(html).select(selector).take(limit).map { el ->
            when (mode) {
                "attr" -> el.attr(attr ?: "href")
                "html" -> el.outerHtml().take(20000)
                else -> el.text()
            }
        }

    fun extract(html: String, schema: JSONObject): JSONObject {
        val doc = parse(html)
        val out = JSONObject()
        schema.keys().forEach { key ->
            val rule = schema.getJSONObject(key)
            val els = doc.select(rule.optString("selector"))
            val vals = els.take(5000).map { el ->
                when (rule.optString("mode", "text")) {
                    "attr" -> el.attr(rule.optString("attr", "href"))
                    "html" -> el.outerHtml().take(20000)
                    else -> el.text()
                }
            }
            if (rule.optBoolean("multiple")) {
                out.put(key, JSONArray(vals))
            } else out.put(key, vals.firstOrNull().orEmpty())
        }
        return out
    }

    fun links(html: String, base: String, sameHost: Boolean = true,
              pattern: Regex? = null, limit: Int = 1000): List<String> {
        val baseHost = runCatching { URI(base).host }.getOrNull()
        return parse(html).select("a[href]").map { it.absUrl("href").ifEmpty { it.attr("href") } }
            .filter { it.startsWith("http") }
            .filter { pattern == null || pattern.containsMatchIn(it) }
            .filter { !sameHost || baseHost == null || runCatching { URI(it).host }.getOrNull() == baseHost }
            .distinct().take(limit)
    }

    fun table(html: String, selector: String = "table"): List<List<String>> =
        parse(html).selectFirst(selector)?.select("tr")?.map { tr ->
            tr.select("th,td").map { it.text() }
        }?.filter { it.isNotEmpty() } ?: emptyList()

    fun text(html: String) = parse(html).text()
}

/** 队列爬虫：去重、深度、页数上限、限速、导出 JSONL/CSV。 */
class Crawler(private val http: SeltranHttpClient, private val policy: NetworkPolicy) {
    fun run(start: List<String>, selector: String?, schema: JSONObject?,
            linkPattern: Regex?, maxPages: Int, depth: Int, out: File?): JSONObject {
        val max = minOf(maxPages, policy.limits.maxCrawlPages)
        val queue = ArrayDeque<Pair<String, Int>>().also {
            start.forEach { u -> it.add(u to 0) }
        }
        val seen = mutableSetOf<String>()
        val rows = JSONArray()
        var pages = 0
        while (queue.isNotEmpty() && pages < max) {
            val (url, d) = queue.removeFirst()
            if (!seen.add(url)) continue
            val res = try { http.get(url) } catch (e: NetworkDenied) { continue }
            val row = JSONObject().put("url", res.url).put("status", res.status)
            if (selector != null) row.put("items", JSONArray(HtmlParser.select(res.body, selector)))
            if (schema != null) row.put("data", HtmlParser.extract(res.body, schema))
            rows.put(row)
            pages++
            if (d < depth) {
                HtmlParser.links(res.body, res.url, pattern = linkPattern)
                    .filter { it !in seen }.forEach { queue.add(it to d + 1) }
            }
            if (policy.limits.minDelayMs > 0) Thread.sleep(policy.limits.minDelayMs)
        }
        out?.let { f ->
            f.parentFile?.mkdirs()
            f.writeText((0 until rows.length()).joinToString("\n") { rows.getJSONObject(it).toString() })
        }
        return JSONObject().put("pages", pages).put("items", rows.length())
            .put("truncated", queue.isNotEmpty())
            .put("out", out?.absolutePath ?: "")
    }
}

/**
 * VpnService 抓包骨架（L2 通道）。真机实现：
 *   Builder().addAddress(...).addRoute(...) → 读 ParcelFileDescriptor 的 IP 包
 *   → 解析 TCP/HTTP 头写 HAR；HTTPS 默认只记 SNI/目标/字节数，不解密
 *   → 用户必须亲手在系统 VPN 授权弹窗确认，且声明 capture.proxy 能力
 * 解密 HTTPS 需要用户安装自签 CA 并单独授权 capture.mitm，本骨架不提供。
 */
abstract class VpnCaptureService : android.net.VpnService() {
    protected abstract fun onPacketMeta(host: String, port: Int, bytes: Long)
    protected val activeSessions = ConcurrentHashMap<String, Long>()
    // TODO: 建立 tun fd → 解析 IPv4/TCP → 提取 HTTP 明文请求头 → HarRecorder.add()
    // TODO: CONNECT/SNI 只记元数据；不缓存用户数据、不上传任何抓包内容
}

/** Manifest 注册的具体服务：只做元数据录制，不缓存/上传抓包内容。 */
class SeltranVpnCaptureService : VpnCaptureService() {
    override fun onPacketMeta(host: String, port: Int, bytes: Long) {
        activeSessions[host] = (activeSessions[host] ?: 0L) + bytes
        // TODO: 写 HAR 条目（method/status 未知时记 0），HTTPS 只记 host:port 与字节数
    }
}

/** 网络能力也作为一种 ChannelProvider，供 ApiBridge 统一路由。 */
class NetworkChannel(
    private val http: SeltranHttpClient,
    private val crawler: Crawler,
    private val har: HarRecorder,
) : ChannelProvider {
    override val id = "network"
    override fun available() = true
    override fun rootNode(): com.seltranbox.channel.UiNode? = null
    override fun tap(x: Int, y: Int) = false
    override fun gesture(points: List<Pair<Int, Int>>, durationMs: Long) = false
    override fun capture(): ScreenFrame? = null
    override fun launchApp(pkg: String) = false
    override fun shell(cmd: String, timeoutMs: Long) =
        ShellResult(-1, "", "网络通道不提供 Shell")
    override fun release(runId: String) { har.save() }
}
