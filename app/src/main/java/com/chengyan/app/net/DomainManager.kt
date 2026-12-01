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

    /** 单条 DNS 记录（分类型解析结果）。 */
    data class DnsRecord(
        val type: String,   // A / AAAA / CNAME / MX / NS / TXT
        val name: String,
        val data: String,
        val ttl: Int,
    )

    data class Config(
        val localName: String = "chengyan.local",
        val port: Int = 8787,
        val publicDomain: String = "",
        val tunnelType: String = "NONE",   // NONE | IPV6 | TUNNEL | REVERSE_PROXY
        val tunnelToken: String = "",
        val allowExternal: Boolean = false,
        // ── DNS 记录管理（不是只读解析，要能真的增删改）──
        val dnsProvider: String = "NONE",  // NONE | CLOUDFLARE | DNSPOD
        val dnsToken: String = "",          // Cloudflare API Token / DNSPod "ID,TOKEN"
        val dnsZoneId: String = "",         // Cloudflare Zone ID（DNSPod 不需要）
        val dnsDomain: String = "",         // DNSPod 主域名（如 example.com）；留空则用 publicDomain 推断
        val dnsRecordName: String = "",     // 要管理的记录主机名（如 mcp）
    ) {
        /** APK 内可用的 MCP 地址（本机域名优先，局域网/公网域名由用户填 publicDomain）。 */
        fun mcpUrl(): String = "http://$localName:$port/mcp"
        fun publicMcpUrl(): String = if (publicDomain.isBlank()) "" else "https://$publicDomain/mcp"
        /** DNSPod 需要的是主域（example.com），优先用 dnsDomain，其次从 publicDomain 取后两段。 */
        fun rootDomain(): String {
            if (dnsDomain.isNotBlank()) return dnsDomain.trim()
            val parts = publicDomain.trim().lowercase().split('.')
            return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else publicDomain.trim()
        }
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
                dnsProvider = o.optString("dnsProvider", "NONE"),
                dnsToken = o.optString("dnsToken"),
                dnsZoneId = o.optString("dnsZoneId"),
                dnsDomain = o.optString("dnsDomain"),
                dnsRecordName = o.optString("dnsRecordName"),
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
            put("dnsProvider", c.dnsProvider)
            put("dnsToken", c.dnsToken.trim())
            put("dnsZoneId", c.dnsZoneId.trim())
            put("dnsDomain", c.dnsDomain.trim())
            put("dnsRecordName", c.dnsRecordName.trim())
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
    }

    /** 公网出口 IP（国内优先，失败回退境外；失败返回空；只用于显示，不声称做了端口映射）。 */
    fun publicIp(): String = runCatching {
        // 国内可达优先：4.ipw.cn 只返回纯 IP，最稳；失败再试 ipify
        val c = URL("https://4.ipw.cn").openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 4000
        c.setRequestProperty("User-Agent", "curl/8")
        val t = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
        if (t.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+"))) t else throw java.io.IOException("not ip")
    }.recoverCatching {
        val c = URL("https://api.ipify.org").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
    }.getOrDefault("")

    // ══════════════════════════════════════════════════════════
    // DoH 多源解析（国内优先）—— 只用一个源会「查不到就说没记录」
    // ══════════════════════════════════════════════════════════

    /** DoH JSON 的数字 type → 类型名（RFC 1035 及常用扩展）。 */
    private val DNS_TYPE_BY_CODE = mapOf(
        1 to "A", 2 to "NS", 5 to "CNAME", 6 to "SOA", 12 to "PTR", 15 to "MX",
        16 to "TXT", 28 to "AAAA", 33 to "SRV", 99 to "SPF", 255 to "ANY", 257 to "CAA",
    )

    private data class DohSource(val label: String, val build: (String, String) -> String)

    /** 顺序即优先级：国内可达的放前面，境外兜底。 */
    private val DOH_SOURCES = listOf(
        DohSource("阿里云 DoH") { d, t -> "https://dns.alidns.com/resolve?name=$d&type=$t" },
        DohSource("DNSPod DoH") { d, t -> "https://doh.pub/dns-query?name=$d&type=$t" },
        DohSource("Cloudflare DoH") { d, t -> "https://cloudflare-dns.com/dns-query?name=$d&type=$t" },
        DohSource("Google DoH") { d, t -> "https://dns.google/resolve?name=$d&type=$t" },
    )

    /** 把用户可能贴进来的 URL / 带路径串规范成裸域名。 */
    fun normalizeDomain(raw: String): String = raw.trim()
        .removePrefix("https://").removePrefix("http://")
        .substringBefore('/')
        .substringBefore(':')
        .trim()

    private fun dohQueryFrom(url: String, wantType: String): List<DnsRecord> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.setRequestProperty("accept", "application/dns-json")
        c.setRequestProperty("User-Agent", "chengyan/1.9")
        val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONObject(text).optJSONArray("Answer") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val typeName = DNS_TYPE_BY_CODE[o.optInt("type", -1)] ?: wantType
            DnsRecord(
                type = typeName,
                name = o.optString("name").trimEnd('.'),
                data = o.optString("data"),
                ttl = o.optInt("TTL"),
            )
        }.filter { it.data.isNotBlank() }
    }

    /** 完整解析结果：记录 + 实际生效的源 + 失败原因（区分「没记录」与「查不了」）。 */
    data class ResolveResult(
        val domain: String,
        val records: List<DnsRecord> = emptyList(),
        val source: String = "",
        val error: String = "",
    ) {
        val ok: Boolean get() = error.isBlank()
        fun of(vararg types: String): List<DnsRecord> =
            records.filter { r -> types.any { it.equals(r.type, true) } }
        fun ips(): List<String> = of("A", "AAAA").map { it.data }.distinct()
    }

    private val ALL_TYPES = listOf("A", "AAAA", "CNAME", "MX", "NS", "TXT")

    /**
     * 完整 DNS 解析：按类型逐个查，每个类型在 4 个 DoH 源上依次尝试。
     *
     * 旧实现只打 Cloudflare DoH，国内网络下常常整段超时 → UI 只能显示「无任何记录」，
     * 用户看到的就是「解析根本不完整」。现在任何源成功就算成功，并回报实际用的源。
     */
    fun resolveFullDetailed(domain: String): ResolveResult {
        val d = normalizeDomain(domain)
        if (d.isBlank()) return ResolveResult("", error = "域名为空")
        val out = mutableListOf<DnsRecord>()
        var used = ""
        val errs = mutableListOf<String>()
        for (t in ALL_TYPES) {
            var ok = false
            for (src in DOH_SOURCES) {
                val r = runCatching { dohQueryFrom(src.build(d, t), t) }
                if (r.isSuccess) {
                    ok = true
                    if (used.isBlank()) used = src.label
                    out += r.getOrThrow()
                    break
                } else {
                    val m = r.exceptionOrNull()?.message ?: "未知错误"
                    errs += "${src.label} $t → $m"
                }
                if (ok) break
            }
        }
        return if (out.isEmpty() && used.isBlank()) {
            ResolveResult(d, emptyList(), "", "所有 DoH 源均不可达（网络受限？）：\n" + errs.take(5).joinToString("\n"))
        } else {
            ResolveResult(d, out.distinctBy { it.type + "|" + it.data }, used.ifBlank { "未知源" })
        }
    }

    /** 兼容旧调用：只返回 A 记录 IP（保留给别处用）。 */
    fun resolve(domain: String): List<String> {
        val d = normalizeDomain(domain)
        if (d.isBlank()) return emptyList()
        for (src in DOH_SOURCES) {
            val r = runCatching { dohQueryFrom(src.build(d, "A"), "A") }
            if (r.isSuccess) {
                return r.getOrThrow().map { it.data }
                    .filter { it.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) }.distinct()
            }
        }
        return emptyList()
    }

    /** 完整 DNS 解析（旧签名，保留给其它调用方）。 */
    fun resolveFull(domain: String): List<DnsRecord> = resolveFullDetailed(domain).records

    // ══════════════════════════════════════════════════════════
    // DNS 记录管理 —— 真增删改，不是只读解析
    // ══════════════════════════════════════════════════════════

    data class ManagedRecord(
        val id: String,          // 服务商侧记录 id（Cloudflare 必需；DNSPod 返回 record id）
        val type: String,
        val name: String,        // 完整主机名
        val content: String,
        val ttl: Int,
        val proxied: Boolean = false,
    )

    // ── Cloudflare API Token ──
    private fun cfRequest(
        token: String, method: String, path: String, body: JSONObject? = null,
    ): JSONObject {
        if (token.isBlank()) throw java.io.IOException("未填写 Cloudflare API Token")
        val c = URL("https://api.cloudflare.com/client/v4$path").openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        val o = runCatching { JSONObject(text) }
            .getOrElse { throw java.io.IOException("Cloudflare HTTP $code：${text.take(160)}") }
        if (!o.optBoolean("success", false)) {
            val msgs = o.optJSONArray("errors")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("message") }
            }.orEmpty()
            throw java.io.IOException("Cloudflare 拒绝：${msgs.joinToString("; ").ifBlank { "HTTP $code" }}")
        }
        return o
    }

    fun cfListRecords(token: String, zoneId: String): List<ManagedRecord> {
        if (zoneId.isBlank()) throw java.io.IOException("未填写 Zone ID")
        val o = cfRequest(token, "GET", "/zones/$zoneId/dns_records?per_page=100")
        val arr = o.optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            ManagedRecord(
                id = r.optString("id"), type = r.optString("type"), name = r.optString("name"),
                content = r.optString("content"), ttl = r.optInt("ttl", 1),
                proxied = r.optBoolean("proxied", false),
            )
        }
    }

    /** recordId 为空 → 新建；非空 → 覆盖更新。返回记录 id。 */
    fun cfUpsertRecord(
        token: String, zoneId: String, recordId: String?,
        type: String, name: String, content: String, ttl: Int = 1, proxied: Boolean = false,
    ): String {
        if (zoneId.isBlank()) throw java.io.IOException("未填写 Zone ID")
        if (name.isBlank()) throw java.io.IOException("记录名不能为空")
        if (content.isBlank()) throw java.io.IOException("记录值不能为空")
        val body = JSONObject().apply {
            put("type", type.uppercase())
            put("name", name.trim())
            put("content", content.trim())
            put("ttl", if (ttl <= 0) 1 else ttl)
            // proxied 只对 A/AAAA/CNAME 有效，其它类型传 true 会被 API 拒
            put("proxied", proxied && type.uppercase() in listOf("A", "AAAA", "CNAME"))
        }
        val path = if (recordId.isNullOrBlank()) "/zones/$zoneId/dns_records"
        else "/zones/$zoneId/dns_records/$recordId"
        val o = cfRequest(token, if (recordId.isNullOrBlank()) "POST" else "PUT", path, body)
        return o.optJSONObject("result")?.optString("id").orEmpty()
    }

    fun cfDeleteRecord(token: String, zoneId: String, recordId: String) {
        if (zoneId.isBlank() || recordId.isBlank()) throw java.io.IOException("Zone ID / 记录 id 不能为空")
        cfRequest(token, "DELETE", "/zones/$zoneId/dns_records/$recordId")
    }

    // ── DNSPod API（token 形如 "12345,abcdef..."）──
    private fun dnspodPost(token: String, path: String, params: Map<String, String>): JSONObject {
        if (token.isBlank()) throw java.io.IOException("未填写 DNSPod Token（格式 ID,TOKEN）")
        val c = URL("https://dnsapi.cn/$path").openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.setRequestProperty("User-Agent", "chengyan/1.9 (android)")
        val body = (params + mapOf("login_token" to token, "format" to "json"))
            .entries.joinToString("&") { (k, v) ->
                "$k=" + java.net.URLEncoder.encode(v, "UTF-8")
            }
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val text = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val o = runCatching { JSONObject(text) }
            .getOrElse { throw java.io.IOException("DNSPod HTTP ${c.responseCode}：${text.take(160)}") }
        val st = o.optJSONObject("status")
        val code = st?.optString("code").orEmpty()
        if (code != "1") {
            throw java.io.IOException("DNSPod 拒绝：${st?.optString("message").orEmpty().ifBlank { text.take(160) }}")
        }
        return o
    }

    fun dnspodListRecords(token: String, domain: String): List<ManagedRecord> {
        if (domain.isBlank()) throw java.io.IOException("未填写主域名（如 example.com）")
        val o = dnspodPost(token, "Record.List", mapOf("domain" to domain, "length" to "100"))
        val arr = o.optJSONArray("records") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            val sub = r.optString("name")
            ManagedRecord(
                id = r.optString("id"), type = r.optString("type"),
                name = if (sub == "@") domain else "$sub.$domain",
                content = r.optString("value"), ttl = r.optInt("ttl", 600),
            )
        }
    }

    /** DNSPod 只支持新建 / 修改 / 删除，recordId 为空即新建。 */
    fun dnspodUpsertRecord(
        token: String, domain: String, recordId: String?,
        type: String, subName: String, content: String, ttl: Int = 600,
    ): String {
        if (domain.isBlank()) throw java.io.IOException("未填写主域名")
        val params = mutableMapOf(
            "domain" to domain,
            "record_type" to type.uppercase(),
            "record_line" to "默认",
            "value" to content.trim(),
            "ttl" to (if (ttl <= 0) 600 else ttl).toString(),
            "sub_domain" to (subName.trim().ifBlank { "@" }),
        )
        val path: String
        if (recordId.isNullOrBlank()) {
            path = "Record.Create"
        } else {
            path = "Record.Modify"
            params["record_id"] = recordId
        }
        val o = dnspodPost(token, path, params)
        return o.optJSONObject("record")?.optString("id") ?: recordId.orEmpty()
    }

    fun dnspodDeleteRecord(token: String, domain: String, recordId: String) {
        if (recordId.isBlank()) throw java.io.IOException("记录 id 不能为空")
        dnspodPost(token, "Record.Remove", mapOf("domain" to domain, "record_id" to recordId))
    }

    /** 按配置拉取记录（UI 一个入口）。 */
    fun listRecords(cfg: Config): List<ManagedRecord> = when (cfg.dnsProvider.uppercase()) {
        "CLOUDFLARE" -> cfListRecords(cfg.dnsToken, cfg.dnsZoneId)
        "DNSPOD" -> dnspodListRecords(cfg.dnsToken, cfg.rootDomain())
        else -> throw java.io.IOException("未选择 DNS 服务商（当前：${cfg.dnsProvider}）")
    }

    /** 公网域名连通性探测：尝试对 https://domain/mcp 发 initialize 握手，验证域名是否真的指向本机服务。 */
    fun probePublicDomain(domain: String): String = runCatching {
        val d = domain.trim().ifBlank { return "未填公网域名" }
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"chengyan-probe","version":"1"}}}"""
        val c = URL("https://$d/mcp").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        when {
            text.contains("\"serverInfo\"") || text.contains("\"protocolVersion\"") ->
                "公网域名可用：MCP 握手成功（HTTP $code）"
            code in 200..299 -> "域名可达但不是 MCP 握手结果（HTTP $code）：${text.take(120)}"
            else -> "域名不可达或服务未暴露（HTTP $code）"
        }
    }.getOrElse { "探测失败：${it.message}（域名未解析 / 服务未起 / 未配置反代）" }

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
