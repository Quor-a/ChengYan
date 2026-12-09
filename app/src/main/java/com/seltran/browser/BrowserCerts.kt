package com.seltran.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.KeyChain
import android.webkit.ClientCertRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 内置浏览器的**证书与 TLS 层**。
 * 用户要求：「证书可以更换，不只是自己能换，AI 也可以直接换」。
 * 所以证书在这里是**一等状态**，而不是藏在系统的某个设置里：
 * - **客户端证书（mTLS）** 有两路来源
 *   1. 从 PKCS12 导入到应用私有仓库（[importP12]）：完整的增删选，**AI 可以直接换**；
 *   2. 系统证书（KeyChain）：用户或 AI 触发系统选择器，选中的别名长期记住。
 * - **服务端证书（TLS 校验）** 有明确策略，且策略本身也可被 AI 调整：
 *   `STRICT` 拒绝一切不受信任链 / `PROMPT` 弹给用户或 AI 决策 / `TRUST_ALL` 全放行，
 *   另有**按主机信任**的白名单 —— 自签站点的正确做法是信任那一个主机，而不是全局裸奔。
 * ## 为什么 TLS 挑战要排队
 * `onReceivedSslError` 的 `SslErrorHandler` 只能 **proceed/cancel 一次**，且必须在
 * 主线程决策。用户可能在忙、AI 可能在等下一步结果，所以这里把 handler 包成
 * [TlsChallenge] 放进队列：界面能看到、AI 也能用 `tls allow/deny` 收尾，
 * 谁先处理谁生效，重复处理无效。
 */
object BrowserCerts {

    /** TLS 策略。字符串值同时是工具协议里的取值。 */
    enum class TlsPolicy(val wire: String, val label: String, val detail: String) {
        STRICT("strict", "严格", "只信任系统根证书链，其他一律拦截"),
        PROMPT("prompt", "询问", "遇到不受信任证书时交给用户或 AI 决定"),
        TRUST_ALL("trust_all", "放行", "所有证书都继续（含自签名，风险自负）");

        companion object {
            fun of(v: String?): TlsPolicy = entries.firstOrNull { it.wire == (v ?: "").lowercase() } ?: PROMPT
        }
    }

    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())

    // ── 可观察状态（界面直接读，Compose 自动重组） ──

    var policy by mutableStateOf(TlsPolicy.PROMPT)
        private set

    /** 按主机信任名单：自签站点正确姿势（只放这一个主机，不是全放）。 */
    val trustedHosts = mutableStateListOf<String>()

    /** 已导入的客户端证书。 */
    val certs = mutableStateListOf<ClientCert>()

    /** 当前生效的客户端证书 id（null = 不用客户端证书）。 */
    var activeCertId by mutableStateOf<String?>(null)
        private set

    /** 当前生效的系统证书别名（KeyChain alias）。 */
    var systemAlias by mutableStateOf<String?>(null)
        private set

    /** 等待决策的 TLS 挑战（界面顶部提示 / AI 用 tls 动作收尾）。 */
    val challenges = mutableStateListOf<TlsChallenge>()

    /** 最近一次握手/证书相关失败，供 AI 诊断。 */
    var lastHandshakeNote by mutableStateOf("")
        private set

    /** 站点请求了客户端证书但我们没有可用证书时的记录（AI 据此提示用户换证书）。 */
    var lastClientCertRequest by mutableStateOf("")
        private set

    // ── 生命周期与持久化 ──

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        runCatching { restore() }
    }

    private fun prefs() = appContext?.getSharedPreferences("seltran_browser_certs", Context.MODE_PRIVATE)

    private fun restore() {
        val p = prefs() ?: return
        policy = TlsPolicy.of(p.getString("policy", null))
        trustedHosts.clear()
        runCatching {
            JSONArray(p.getString("trusted_hosts", "[]")).let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
            }
        }.getOrDefault(emptyList()).forEach { trustedHosts.add(it) }
        systemAlias = p.getString("system_alias", null)?.takeIf { it.isNotBlank() }
        activeCertId = p.getString("active_cert", null)?.takeIf { it.isNotBlank() }

        certs.clear()
        runCatching {
            JSONArray(p.getString("certs", "[]")).let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    val file = File(o.optString("file"))
                    if (!file.exists()) return@mapNotNull null
                    ClientCert(
                        id = o.optString("id"),
                        label = o.optString("label"),
                        subject = o.optString("subject"),
                        issuer = o.optString("issuer"),
                        notAfter = o.optLong("notAfter"),
                        file = file,
                        password = o.optString("password"),
                        keyAlias = o.optString("keyAlias"),
                    )
                }
            }
        }.getOrDefault(emptyList()).forEach { certs.add(it) }

        if (activeCertId != null && certs.none { it.id == activeCertId }) activeCertId = null
    }

    private fun save() {
        val p = prefs() ?: return
        runCatching {
            val arr = JSONArray()
            certs.forEach { c ->
                arr.put(JSONObject().apply {
                    put("id", c.id); put("label", c.label); put("subject", c.subject)
                    put("issuer", c.issuer); put("notAfter", c.notAfter)
                    put("file", c.file.absolutePath); put("password", c.password)
                    put("keyAlias", c.keyAlias)
                })
            }
            val hosts = JSONArray().apply { trustedHosts.forEach { put(it) } }
            p.edit()
                .putString("policy", policy.wire)
                .putString("certs", arr.toString())
                .putString("trusted_hosts", hosts.toString())
                .putString("system_alias", systemAlias)
                .putString("active_cert", activeCertId)
                .apply()
        }
    }

    // ── 证书仓库操作（用户与 AI 共用同一套） ──

    /** 导入 PKCS12（.p12/.pfx）。密码错、没有私钥都会如实失败。 */
    fun importP12(label: String, bytes: ByteArray, password: String): Result<ClientCert> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("证书仓库未初始化"))
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(File.createTempFile("import", ".p12", ctx.cacheDir).also { it.writeBytes(bytes) })
                .use { ks.load(it, password.toCharArray()) }
            val alias = (0 until ks.size()).mapNotNull { ks.aliases().toList().getOrNull(it) }
                .firstOrNull { ks.isKeyEntry(it) }
                ?: error("PKCS12 里没有带私钥的条目")
            val cert = ks.getCertificate(alias) as? X509Certificate ?: error("条目缺少 X.509 证书")
            val chain = (ks.getCertificateChain(alias) ?: arrayOf(cert))
                .filterIsInstance<X509Certificate>().toTypedArray()
            val key = ks.getKey(alias, password.toCharArray()) as? PrivateKey ?: error("私钥解密失败（密码不对？）")

            val id = "c" + System.currentTimeMillis().toString(36)
            val dir = File(ctx.filesDir, "browser-certs").apply { mkdirs() }
            val file = File(dir, "$id.p12")
            file.writeBytes(bytes)

            val entry = ClientCert(
                id = id,
                label = label.ifBlank { alias },
                subject = cert.subjectX500Principal.name,
                issuer = cert.issuerX500Principal.name,
                notAfter = cert.notAfter.time,
                file = file,
                password = password,
                keyAlias = alias,
            )
            entry.cache(key, chain)
            certs.add(entry)
            // 导入即启用：用户/AI 导入的目的就是要用它
            activeCertId = id
            systemAlias = null
            save()
            entry
        }
    }

    fun remove(id: String): Boolean {
        val c = certs.firstOrNull { it.id == id } ?: return false
        runCatching { c.file.delete() }
        certs.remove(c)
        if (activeCertId == id) activeCertId = certs.firstOrNull()?.id
        save()
        return true
    }

    /** 选一个已导入的证书生效；null 表示不用客户端证书。 */
    fun select(id: String?): Boolean {
        if (id == null) {
            activeCertId = null
            save(); return true
        }
        val c = certs.firstOrNull { it.id == id } ?: return false
        activeCertId = c.id
        systemAlias = null
        save()
        return true
    }

    /** 记下系统证书别名（由系统选择器返回）。 */
    fun selectSystem(alias: String?) {
        systemAlias = alias?.takeIf { it.isNotBlank() }
        if (systemAlias != null) activeCertId = null
        save()
    }

    // ── TLS 策略 ──

    fun changePolicy(p: TlsPolicy) {
        policy = p
        save()
    }

    fun trustHost(host: String) {
        val h = host.trim().lowercase()
        if (h.isBlank() || trustedHosts.contains(h)) return
        trustedHosts.add(h); save()
    }

    fun untrustHost(host: String) {
        if (trustedHosts.remove(host.trim().lowercase())) save()
    }

    /**
     * `onReceivedSslError` 的决策入口。
     * 顺序很重要：**按主机信任 > 全局放行 > 严格拒绝 > 询问**。
     * 这样"我只信任这一台自签服务器"不会被全局策略覆盖，
     * 而 STRICT 模式下连询问都不给（企业场景要的就是硬失败）。
     */
    fun onSslError(
        url: String,
        host: String,
        code: Int,
        description: String,
        onProceed: () -> Unit,
        onCancel: () -> Unit,
        // 排队等决策时立刻回调一次：让"打开"动作马上回报"证书待确认"，
        // 而不是卡到 25s 超时才给模型一句"等待超时"。
        onPending: () -> Unit = {},
    ) {
        val h = host.lowercase()
        val summary = describeSslCode(code, description)
        if (trustedHosts.contains(h)) { onProceed(); return }
        when (policy) {
            TlsPolicy.TRUST_ALL -> { onProceed(); return }
            TlsPolicy.STRICT -> {
                lastHandshakeNote = "证书不受信任（$h）：$summary"
                onCancel(); return
            }
            TlsPolicy.PROMPT -> {
                lastHandshakeNote = "证书待确认（$h）：$summary"
                onPending()
                challenges.add(
                    TlsChallenge(
                        id = System.nanoTime(),
                        host = h,
                        url = url,
                        summary = summary,
                        onProceed = onProceed,
                        onCancel = onCancel,
                    )
                )
            }
        }
    }

    /** 处理队首（或指定 id）的挑战。返回是否真的处理了。 */
    fun resolveChallenge(id: Long?, proceed: Boolean): Boolean {
        val c = challenges.firstOrNull { id == null || it.id == id } ?: return false
        if (proceed) c.proceed() else c.cancel()
        challenges.remove(c)
        return true
    }

    // ── 客户端证书（mTLS） ──

    /** 是否有可直接用的客户端证书。 */
    fun hasClientCert(): Boolean = activeCertId != null || systemAlias != null

    /**
     * `onReceivedClientCertRequest` 的处理。
     * KeyChain 读私钥是**阻塞**调用，必须离开主线程；`proceed` 再回主线程。
     * 返回 true 表示已接手（含"没有可用证书 → 取消"），由调用方直接 return。
     */
    fun handleClientCertRequest(request: ClientCertRequest): Boolean {
        val ctx = appContext ?: return false
        val imported = activeCertId?.let { id -> certs.firstOrNull { it.id == id } }
        if (imported != null) {
            Thread {
                val ok = imported.ensureLoaded() && !imported.expired()
                val key = imported.privateKey()
                val chain = imported.chain()
                main.post {
                    if (ok && key != null && chain != null && chain.isNotEmpty()) {
                        lastClientCertRequest = "已用「${imported.label}」响应 ${request.host}"
                        runCatching { request.proceed(key, chain) }
                    } else {
                        lastClientCertRequest = "客户端证书「${imported.label}」不可用（过期或私钥读取失败）"
                        runCatching { request.cancel() }
                    }
                }
            }.start()
            return true
        }
        val alias = systemAlias
        if (alias != null) {
            Thread {
                val key = runCatching { KeyChain.getPrivateKey(ctx, alias) }.getOrNull()
                val chain = runCatching { KeyChain.getCertificateChain(ctx, alias) }.getOrNull()
                main.post {
                    if (key != null && chain != null && chain.isNotEmpty()) {
                        lastClientCertRequest = "已用系统证书「$alias」响应 ${request.host}"
                        runCatching { request.proceed(key, chain) }
                    } else {
                        lastClientCertRequest = "系统证书「$alias」读取失败（可能已被移除）"
                        runCatching { request.cancel() }
                    }
                }
            }.start()
            return true
        }
        // 没证书：如实取消并记录，AI 会看到"站点要证书"从而提示换证书
        lastClientCertRequest = "${request.host}:${request.port} 要求客户端证书，但当前未选择任何证书"
        request.cancel()
        return true
    }

    // ── 给 AI / 面板看的摘要 ──

    fun describe(): String = buildString {
        append("TLS 策略：${policy.label}（${policy.detail}）\n")
        append("按主机信任：")
        append(if (trustedHosts.isEmpty()) "（无）" else trustedHosts.joinToString("、"))
        append("\n客户端证书：")
        if (certs.isEmpty() && systemAlias == null) {
            append("（无）")
        } else {
            append("\n")
            certs.forEach { c ->
                val mark = if (c.id == activeCertId) "▸ 生效" else "  备用"
                append("· $mark ${c.label}｜${shortName(c.subject)}｜到期 ${fmt(c.notAfter)}${if (c.expired()) "（已过期）" else ""}\n")
            }
            systemAlias?.let { append("· 系统证书（KeyChain）：$it\n") }
        }
        if (challenges.isNotEmpty()) append("待确认的证书警告：${challenges.size} 个（用 tls allow/deny 处理）\n")
        if (lastClientCertRequest.isNotBlank()) append("最近 mTLS：$lastClientCertRequest\n")
    }

    fun describeSslCode(code: Int, description: String): String = when (code) {
        android.net.http.SslError.SSL_UNTRUSTED -> "签发者不受信任"
        android.net.http.SslError.SSL_IDMISMATCH -> "证书域名与访问域名不符"
        android.net.http.SslError.SSL_EXPIRED -> "证书已过期"
        android.net.http.SslError.SSL_NOTYETVALID -> "证书尚未生效"
        android.net.http.SslError.SSL_DATE_INVALID -> "证书日期无效"
        android.net.http.SslError.SSL_INVALID -> "证书无效"
        else -> description.ifBlank { "证书错误（code=$code）" }
    }

    fun shortName(dn: String): String =
        dn.split(",").firstOrNull { it.trim().startsWith("CN=") }?.trim()?.removePrefix("CN=")
            ?: dn.take(40)

    fun fmt(t: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(t))
}

/** 一条已导入的客户端证书（PKCS12 落在应用私有目录）。 */
class ClientCert(
    val id: String,
    val label: String,
    val subject: String,
    val issuer: String,
    val notAfter: Long,
    val file: File,
    val password: String,
    val keyAlias: String,
) {
    private var key: PrivateKey? = null
    private var chainArr: Array<X509Certificate>? = null

    fun cache(k: PrivateKey, c: Array<X509Certificate>) {
        key = k; chainArr = c
    }

    /** 从磁盘重新加载（进程被杀后恢复）。 */
    fun ensureLoaded(): Boolean {
        if (key != null && chainArr != null) return true
        if (!file.exists()) return false
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            FileInputStream(file).use { ks.load(it, password.toCharArray()) }
            val k = ks.getKey(keyAlias, password.toCharArray()) as? PrivateKey ?: return false
            val c = (ks.getCertificateChain(keyAlias) ?: return false)
                .filterIsInstance<X509Certificate>().toTypedArray()
            cache(k, c)
            true
        }.getOrDefault(false)
    }

    fun privateKey(): PrivateKey? { ensureLoaded(); return key }
    fun chain(): Array<X509Certificate>? { ensureLoaded(); return chainArr }
    fun expired(): Boolean = notAfter <= System.currentTimeMillis()
}

/**
 * 一次待决策的 TLS 警告。
 * handler 只能被消费一次，所以 [proceed]/[cancel] 里都带 `resolved` 闸门：
 * 用户点了"继续"之后 AI 再发 `tls allow` 不会把已结束的请求再 proceed 一遍。
 */
class TlsChallenge(
    val id: Long,
    val host: String,
    val url: String,
    val summary: String,
    private val onProceed: () -> Unit,
    private val onCancel: () -> Unit,
) {
    var resolved by mutableStateOf(false)
        private set

    fun proceed() {
        if (resolved) return
        resolved = true
        runCatching { onProceed() }
    }

    fun cancel() {
        if (resolved) return
        resolved = true
        runCatching { onCancel() }
    }
}
