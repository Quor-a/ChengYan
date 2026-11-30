package com.chengyan.app.net

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 域名 / 远程访问架构（澄言原创）。
 *
 * 一套完整的「本机 MCP 服务 → 局域网域名 → 公网入口」配置：
 *  - localName：本机域名标签（mDNS 风格，如 chengyan.local，APK 内 selfTest 也用它）
 *  - port：MCP HTTP 服务监听端口
 *  - publicDomain：内网穿透后分配的公网域名（Cloudflare Tunnel / ngrok / 自建反代）
 *  - tunnelToken：穿透工具凭据，只存本地，不上传
 *
 * 本层只做配置与探测，不替用户凭空申请公网域名：没有凭据时明确回报「未配置」。
 */
object DomainManager {

    data class Config(
        val localName: String = "chengyan.local",
        val port: Int = 8787,
        val publicDomain: String = "",
        val tunnelType: String = "NONE",   // NONE | CLOUDFLARE | NGROK | REVERSE_PROXY
        val tunnelToken: String = "",
        val allowExternal: Boolean = false,
    ) {
        /** APK 内可用的 MCP 地址（本机域名优先，局域网/公网域名由用户填 publicDomain）。 */
        fun mcpUrl(): String = "http://$localName:$port/mcp"
        fun publicMcpUrl(): String = if (publicDomain.isBlank()) "" else "https://$publicDomain/mcp"
    }

    private const val PREF = "chengyan_domain"
    private const val KEY = "config"

    fun load(ctx: Context): Config = runCatching {
        val s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
        if (s.isBlank()) Config()
        else {
            val o = JSONObject(s)
            Config(
                localName = o.optString("localName", "chengyan.local"),
                port = o.optInt("port", 8787),
                publicDomain = o.optString("publicDomain"),
                tunnelType = o.optString("tunnelType", "NONE"),
                tunnelToken = o.optString("tunnelToken"),
                allowExternal = o.optBoolean("allowExternal", false),
            )
        }
    }.getOrDefault(Config())

    fun save(ctx: Context, c: Config) {
        val o = JSONObject().apply {
            put("localName", c.localName.trim().ifBlank { "chengyan.local" })
            put("port", c.port.coerceIn(1024, 65535))
            put("publicDomain", c.publicDomain.trim())
            put("tunnelType", c.tunnelType)
            put("tunnelToken", c.tunnelToken.trim())
            put("allowExternal", c.allowExternal)
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
    }

    /** 公网出口 IP（失败返回空；只用于显示，不声称做了端口映射）。 */
    fun publicIp(): String = runCatching {
        val c = URL("https://api.ipify.org").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
    }.getOrDefault("")

    /** DNS 解析检查（Cloudflare DoH），返回 A 记录列表。 */
    fun resolve(domain: String): List<String> = runCatching {
        val d = domain.trim().ifBlank { return emptyList() }
        val c = URL("https://cloudflare-dns.com/dns-query?name=$d&type=A").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("accept", "application/dns-json")
        val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        (JSONObject(text).optJSONArray("Answer") ?: return emptyList()).let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optString("data")?.takeIf { it.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) }
            }.distinct()
        }
    }.getOrDefault(emptyList())

    /** APK 内自测：本机 MCP 端点是否能握手（服务端没起会失败）。 */
    fun selfTest(port: Int): String = runCatching {
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"chengyan-self-test","version":"1"}}}"""
        val c = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 6000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        if (text.contains("\"serverInfo\"") || text.contains("\"protocolVersion\"")) {
            "本机 MCP 端点可用（HTTP ${c.responseCode}）"
        } else "端点有响应但不是 MCP 握手结果：" + text.take(120)
    }.getOrElse { "自测失败：${it.message}（先启动 MCP 服务）" }

    /** 架构完整性提示：告诉用户当前缺哪一环，而不是假装已经公网可达。 */
    fun describe(cfg: Config): String = buildString {
        append("本机：").append(cfg.mcpUrl()).append("\n")
        append("监听：").append(if (cfg.allowExternal) "0.0.0.0（局域网可达）" else "127.0.0.1（仅本机）").append("\n")
        append("公网：").append(if (cfg.publicDomain.isBlank()) "未配置（需要内网穿透或反代域名）" else cfg.publicMcpUrl()).append("\n")
        append("穿透方式：").append(cfg.tunnelType).append("\n")
        append("凭据：").append(if (cfg.tunnelToken.isBlank()) "未填写" else "已填写（仅存本机）")
    }
}
