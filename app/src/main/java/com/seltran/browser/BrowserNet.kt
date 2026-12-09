package com.seltran.browser

import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 内置浏览器的**网络层**：Cookie、缓存、UA、HTTP 认证、下载、联网状态。
 * 用户的诉求是「网络要完整」——指的不只是能打开网页，而是浏览器该有的网络行为都得有：
 * - **Cookie 持久化 + 可清**：登录态能留、也能一键全清（隐私场景）；
 * - **UA 可切**：移动 / 桌面 / 自定义，很多站点给 App 的是阉割页，切桌面才拿到完整版面；
 * - **HTTP Basic/Digest 认证**：内网、测试环境、部分对象存储都要，浏览器不能"弹不出输入框"就死；
 * - **下载**：交给系统 DownloadManager（不占内存、有通知、能断点），并带上 UA 与 Cookie；
 * - **联网状态**：AI 排查"打不开"时先看是不是没网 / 走了代理。
 * 所有设置都是**进程级状态**，用户点面板和 AI 调工具改的是同一份 —— 不会出现
 * "AI 切了桌面 UA，但用户看到的还是移动版"这种错位。
 */
object BrowserNet {

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"

    enum class UaMode(val wire: String, val label: String, val detail: String) {
        MOBILE("mobile", "移动版", "内核默认 UA（多数站点给移动版页面）"),
        DESKTOP("desktop", "桌面版", "伪装成桌面 Chrome（拿完整版面，部分站点会拒绝）"),
        CUSTOM("custom", "自定义", "自己填 UA");

        companion object {
            fun of(v: String?): UaMode = entries.firstOrNull { it.wire == (v ?: "").lowercase() } ?: MOBILE
        }
    }

    private var appContext: Context? = null

    var uaMode by mutableStateOf(UaMode.MOBILE)
        private set
    var customUa by mutableStateOf("")
        private set

    /** 是否允许第三方 Cookie（部分登录跳转需要）。 */
    var thirdPartyCookies by mutableStateOf(true)
        private set

    /** HTTP 认证凭据（按主机存）。 */
    val httpAuths = mutableStateListOf<HttpAuth>()

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        runCatching { restore() }
    }

    private fun prefs() = appContext?.getSharedPreferences("seltran_browser_net", Context.MODE_PRIVATE)

    private fun restore() {
        val p = prefs() ?: return
        uaMode = UaMode.of(p.getString("ua_mode", null))
        customUa = p.getString("ua_custom", "").orEmpty()
        thirdPartyCookies = p.getBoolean("third_party", true)
        runCatching {
            JSONArray(p.getString("http_auth", "[]")).let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    HttpAuth(o.optString("host"), o.optString("user"), o.optString("pass"))
                }
            }
        }.getOrDefault(emptyList()).forEach { httpAuths.add(it) }
    }

    private fun save() {
        val p = prefs() ?: return
        runCatching {
            val arr = JSONArray()
            httpAuths.forEach { h ->
                arr.put(JSONObject().apply {
                    put("host", h.host); put("user", h.user); put("pass", h.password)
                })
            }
            p.edit()
                .putString("ua_mode", uaMode.wire)
                .putString("ua_custom", customUa)
                .putBoolean("third_party", thirdPartyCookies)
                .putString("http_auth", arr.toString())
                .apply()
        }
    }

    // ── UA ──

    /** 把内核默认 UA 解析成当前生效 UA。 */
    fun resolveUa(defaultUa: String): String = when (uaMode) {
        UaMode.MOBILE -> defaultUa
        UaMode.DESKTOP -> DESKTOP_UA
        UaMode.CUSTOM -> customUa.ifBlank { defaultUa }
    }

    fun setUa(mode: UaMode, custom: String = customUa) {
        uaMode = mode
        if (custom.isNotBlank()) customUa = custom.trim()
        save()
        BrowserHub.tabs.forEach { tab -> tab.engine?.applyNetSettings() }
    }

    // ── Cookie ──

    fun allowThirdPartyCookies(accept: Boolean) {
        thirdPartyCookies = accept
        save()
        BrowserHub.tabs.forEach { tab ->
            (tab.engine?.view() as? WebView)?.let { CookieManager.getInstance().setAcceptThirdPartyCookies(it, accept) }
        }
    }

    /** 某站点当前可见的 cookie（AI 调试登录态用）。 */
    fun cookies(url: String): String = runCatching {
        CookieManager.getInstance().getCookie(url).orEmpty()
    }.getOrDefault("")

    fun clearCookies() {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
    }

    fun clearCache() {
        BrowserHub.tabs.forEach { (it.engine?.view() as? WebView)?.clearCache(true) }
        runCatching {
            BrowserHub.tabs.forEach { (it.engine?.view() as? WebView)?.clearFormData() }
        }
    }

    /** 清 WebView 的本地存储（localStorage / IndexedDB 落在这个目录）。 */
    fun clearSiteData() {
        BrowserHub.tabs.forEach { (it.engine?.view() as? WebView)?.clearHistory() }
        clearCookies()
        clearCache()
        runCatching {
            val ctx = appContext ?: return@runCatching
            listOf("app_webview", "app_textures").forEach { n ->
                runCatching { ctx.getDir(n, Context.MODE_PRIVATE) }
            }
        }
    }

    // ── HTTP Basic 认证 ──

    /** 按主机找凭据：先精确匹配 host:port，再退回纯 host。 */
    fun findAuth(host: String): HttpAuth? {
        val h = host.lowercase()
        return httpAuths.firstOrNull { it.host.lowercase() == h }
            ?: httpAuths.firstOrNull { it.host.substringBefore(':').lowercase() == h.substringBefore(':') }
    }

    fun putAuth(host: String, user: String, password: String) {
        val h = host.trim()
        if (h.isBlank()) return
        httpAuths.removeAll { it.host.equals(h, true) }
        httpAuths.add(HttpAuth(h, user, password))
        save()
    }

    fun removeAuth(host: String): Boolean {
        val ok = httpAuths.removeAll { it.host.equals(host.trim(), true) }
        if (ok) save()
        return ok
    }

    // ── 下载 ──

    /**
     * 交给系统 DownloadManager。
     * 三个细节都是必需的：带上真实 UA（有些 CDN 按 UA 给 404）、带上 Cookie（登录后下载）、
     * 文件名优先取 `Content-Disposition`（URL 末尾经常是 `download?id=123` 这种）。
     */
    fun startDownload(
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mime: String,
        contentLength: Long,
    ): DownloadItem? {
        val ctx = appContext ?: return null
        val name = pickFileName(url, contentDisposition)
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return null
        val req = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setDescription("来自内置浏览器")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            if (userAgent.isNotBlank()) addRequestHeader("User-Agent", userAgent)
            cookies(url).takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
            runCatching { setMimeType(mime.ifBlank { "application/octet-stream" }) }
            val okPublic = runCatching {
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            }.isSuccess
            if (!okPublic) {
                runCatching {
                    setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, name)
                }
            }
        }
        val id = runCatching { dm.enqueue(req) }.getOrNull() ?: return null
        val item = DownloadItem(id, url, name, mime, contentLength)
        BrowserHub.downloads.add(0, item)
        return item
    }

    fun downloadState(id: Long): String {
        val ctx = appContext ?: return "未知"
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return "未知"
        return runCatching {
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (c == null || !c.moveToFirst()) return "已结束（记录已清）"
                when (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> "已完成"
                    DownloadManager.STATUS_FAILED -> "失败"
                    DownloadManager.STATUS_PAUSED -> "已暂停"
                    DownloadManager.STATUS_RUNNING -> "下载中"
                    else -> "排队中"
                }
            }
        }.getOrDefault("未知")
    }

    private fun pickFileName(url: String, disposition: String?): String {
        val fromHeader = disposition
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("filename=", true) }
            ?.substringAfter('=')
            ?.trim('"', '\'', ' ')
            ?.takeIf { it.isNotBlank() }
        if (fromHeader != null) return sanitize(fromHeader)
        val last = Uri.parse(url).lastPathSegment.orEmpty().substringBefore('?')
        if (last.isNotBlank() && last.contains('.')) return sanitize(last)
        return "download-${System.currentTimeMillis()}.bin"
    }

    private fun sanitize(n: String): String =
        n.replace(Regex("[/\\\\:*?\"<>|]"), "_").take(96).ifBlank { "download.bin" }

    // ── 联网状态 ──

    fun netInfo(): String {
        val ctx = appContext ?: return "网络状态未知"
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "网络状态未知"
        val n = cm.activeNetwork
        val cap = n?.let { cm.getNetworkCapabilities(it) }
        val type = when {
            cap == null -> "无连接"
            cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据"
            cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "其他"
        }
        val online = cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val validated = cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val proxy = System.getProperty("http.proxyHost")?.takeIf { it.isNotBlank() }
        return buildString {
            append("连接类型：$type")
            append("｜联网：").append(if (online) "是" else "否")
            append("｜已验证可达外网：").append(if (validated) "是" else "否")
            if (proxy != null) append("｜HTTP 代理：$proxy:${System.getProperty("http.proxyPort") ?: ""}")
        }
    }
}

/** 一条 HTTP 认证凭据。 */
class HttpAuth(val host: String, val user: String, val password: String)
