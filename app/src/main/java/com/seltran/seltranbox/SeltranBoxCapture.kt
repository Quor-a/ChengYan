package com.seltran.seltranbox

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter

/**
 * SeltranBox 端侧抓包：本地 HTTP 代理 + HTTPS CONNECT 隧道 + 完整 HAR。
 *
 * 能做到什么（诚实边界）：
 *  - **HTTP**：完整转发，请求/响应头与正文**全部**写入 HAR（不脱敏、不截断）。
 *  - **HTTPS**：建立 CONNECT 隧道并双向转发，HAR 记录 CONNECT 元数据与字节数
 *    （客户端自己完成 TLS，代理看不到明文）。
 *  - **脚本自身的 HTTPS**：不需要 MITM —— 脚本走 [SeltranBoxNet.http]，响应在
 *    OkHttp 层就是明文，HAR 里直接是完整正文（这才是端侧最完整的抓包来源）。
 *  - **CA**：可生成/导出本地自签 CA（`capture.ca`），供外部工具或后续 TLS 终止使用；
 *    Android 端不会自动把它装进系统信任库（那是系统级用户操作）。
 */
object SeltranBoxCapture {

    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    @Volatile var port: Int = 0
        private set
    @Volatile var bindHost: String = "127.0.0.1"
        private set
    private val accepted = AtomicLong(0)

    fun isRunning(): Boolean = running

    fun start(ctx: Context, a: JSONObject): JSONObject {
        if (running) return status(ctx).put("alreadyRunning", true)
        val host = a.optString("host", "127.0.0.1").ifBlank { "127.0.0.1" }
        val want = a.optInt("port", 8899)
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(host, want))   // want=0 → 系统选空闲端口
            }
        } catch (e: Throwable) {
            return SeltranBoxNet.err("E_BIND", "端口 ${want} 绑定失败：${e.message}")
        }
        server = ss
        port = ss.localPort
        bindHost = host
        running = true
        accepted.set(0)
        Thread({ acceptLoop(ctx, ss) }, "seltranbox-capture").apply {
            isDaemon = true
            start()
        }
        return JSONObject().put("ok", true)
            .put("host", host).put("port", port)
            .put("har", SeltranBoxNet.Har.file(ctx).absolutePath)
            .put("mode", if (a.optBoolean("mitm", false)) "proxy+mitm-requested" else "proxy")
            .put("mitm", false)
            .put("mitmReason", "HTTPS 明文来自脚本自身流量（已在 HAR 完整记录）；"
                + "外部客户端 HTTPS 走 CONNECT 隧道只记元数据，"
                + "要做 TLS 终止需先把 capture.ca 导出的 CA 装进系统信任库")
            .put("https", "CONNECT 隧道（记录元数据）+ 脚本自身 HTTPS 完整明文")
            .put("usage", "把客户端 HTTP 代理指向 $host:$port，然后照常请求")
    }

    private fun acceptLoop(ctx: Context, ss: ServerSocket) {
        while (running) {
            val s = try {
                ss.accept()
            } catch (e: Throwable) {
                break
            }
            accepted.incrementAndGet()
            Thread({ runCatching { handle(ctx, s) }; runCatching { s.close() } },
                "seltranbox-cap-${s.port}").apply { isDaemon = true; start() }
        }
    }

    fun stop(ctx: Context): JSONObject {
        running = false
        runCatching { server?.close() }
        server = null
        SeltranBoxNet.Har.save(ctx)
        return JSONObject().put("ok", true).put("stopped", true)
            .put("har", SeltranBoxNet.Har.file(ctx).absolutePath)
            .put("entries", SeltranBoxNet.Har.merged(ctx).length())
    }

    fun status(ctx: Context): JSONObject = JSONObject()
        .put("ok", true)
        .put("running", running)
        .put("host", bindHost)
        .put("port", port)
        .put("connections", accepted.get())
        .put("unrestricted", true)
        .put("har", SeltranBoxNet.Har.file(ctx).absolutePath)
        .put("entries", SeltranBoxNet.Har.merged(ctx).length())

    // ------------------------------------------------------------------ //
    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (prev == '\r'.code && c == '\n'.code) {
                sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(c.toChar())
            prev = c
            if (sb.length > 65536) return sb.toString()
        }
    }

    private fun handle(ctx: Context, sock: Socket) {
        sock.soTimeout = 60_000
        val input = BufferedInputStream(sock.getInputStream())
        val out: OutputStream = sock.getOutputStream()

        val first = readLine(input) ?: return
        val parts = first.split(' ')
        if (parts.size < 3) return
        val method = parts[0]
        val target = parts[1]

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }

        // ---- HTTPS CONNECT 隧道 ----
        if (method.equals("CONNECT", true)) {
            val hp = target.split(':')
            val host = hp.getOrElse(0) { "" }
            val port = hp.getOrElse(1) { "443" }.toIntOrNull() ?: 443
            val up = try {
                Socket().apply { connect(InetSocketAddress(host, port), 15_000) }
            } catch (e: Throwable) {
                runCatching {
                    out.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                    out.flush()
                }
                return
            }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            val t0 = System.currentTimeMillis()
            val bytes = pipe(sock, up)
            SeltranBoxNet.Har.add(ctx, "CONNECT", "https://$host:$port/", 0, "",
                headers, emptyMap(), "", "",
                (System.currentTimeMillis() - t0).toInt(),
                "tunnel ${bytes}B", tunnel = true)
            SeltranBoxNet.Har.save(ctx)
            return
        }

        // ---- 普通 HTTP 代理请求（target 是绝对 URL）----
        val url = if (target.startsWith("http")) target else "http://${headers["Host"] ?: ""}$target"
        if (bindHost.isNotEmpty() && url.contains(":$port") && url.contains(bindHost)) {
            runCatching {
                out.write("HTTP/1.1 508 Loop Detected\r\n\r\n".toByteArray())
                out.flush()
            }
            return
        }
        val len = headers.entries.firstOrNull { it.key.equals("Content-Length", true) }
            ?.value?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(bodyBytes, read, len - read)
            if (n <= 0) break
            read += n
        }
        val bodyText = String(bodyBytes, 0, read, Charsets.UTF_8)

        val forward = JSONObject()
            .put("method", method).put("url", url).put("body", bodyText)
        val hs = JSONObject()
        headers.forEach { (k, v) ->
            if (!k.equals("Proxy-Connection", true) && !k.equals("Host", true) &&
                !k.equals("Content-Length", true)) hs.put(k, v)
        }
        forward.put("headers", hs)

        val r = SeltranBoxNet.http(ctx, forward)   // 内部已完整落 HAR（note=self→proxy）
        val raw = if (r.optBoolean("ok")) {
            android.util.Base64.decode(r.optString("bodyBase64"), android.util.Base64.DEFAULT)
        } else ByteArray(0)
        val status = if (r.optBoolean("ok")) r.optInt("status", 200) else 502
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status ${if (status == 200) "OK" else "Status"}\r\n")
        if (r.optBoolean("ok")) {
            val rh = r.optJSONObject("headers")
            rh?.keys()?.forEach { k ->
                if (!k.equals("Transfer-Encoding", true) && !k.equals("Content-Length", true)) {
                    sb.append(k).append(": ").append(rh.optString(k)).append("\r\n")
                }
            }
        }
        sb.append("Content-Length: ").append(raw.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        runCatching {
            out.write(sb.toString().toByteArray())
            out.write(raw)
            out.flush()
        }
    }

    private fun pipe(a: Socket, b: Socket): Long {
        val total = AtomicLong(0)
        val t1 = Thread {
            copy(a.getInputStream(), b.getOutputStream(), total)
            runCatching { b.shutdownOutput() }
        }
        val t2 = Thread {
            copy(b.getInputStream(), a.getOutputStream(), total)
            runCatching { a.shutdownOutput() }
        }
        t1.isDaemon = true; t2.isDaemon = true
        t1.start(); t2.start()
        runCatching { t1.join() }
        runCatching { t2.join() }
        runCatching { b.close() }
        return total.get()
    }

    private fun copy(src: InputStream, dst: OutputStream, total: AtomicLong) {
        try {
            val buf = ByteArray(65536)
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
                total.addAndGet(n.toLong())
            }
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------ //
    // 本地 CA（供外部信任 / 后续 TLS 终止）
    // ------------------------------------------------------------------ //
    fun ca(ctx: Context): JSONObject {
        val dir = File(File(ctx.filesDir, "seltranbox"), "ca").apply { mkdirs() }
        val pem = File(dir, "ca.pem")
        val key = File(dir, "ca.key")
        if (!pem.isFile || !key.isFile) {
            runCatching {
                val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
                    .generateKeyPair()
                val name = X500Name("CN=SeltranBox Local CA, O=SeltranBox")
                val now = System.currentTimeMillis()
                val builder = JcaX509v3CertificateBuilder(
                    name, java.math.BigInteger.valueOf(now), Date(now - 86_400_000L),
                    Date(now + 3650L * 86_400_000L), name, kp.public)
                val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
                val cert: X509Certificate = JcaX509CertificateConverter()
                    .getCertificate(builder.build(signer))
                pem.writeText(
                    "-----BEGIN CERTIFICATE-----\n" +
                        android.util.Base64.encodeToString(cert.encoded, android.util.Base64.NO_WRAP)
                            .chunked(64).joinToString("\n") +
                        "\n-----END CERTIFICATE-----\n")
                val ks = KeyStore.getInstance("PKCS12")
                ks.load(null, null)
                ks.setKeyEntry("ca", kp.private, CharArray(0), arrayOf(cert))
                key.outputStream().use { ks.store(it, CharArray(0)) }
            }
        }
        return JSONObject().put("ok", true)
            .put("caPem", pem.absolutePath)
            .put("caKeyStore", key.absolutePath)
            .put("exists", pem.isFile)
            .put("pem", if (pem.isFile) pem.readText() else "")
            .put("install", org.json.JSONArray(listOf(
                "Android：设置 › 安全 › 加密与凭据 › 安装证书 › CA 证书（用户级）",
                "Windows：certutil -addstore -f ROOT ca.pem",
                "macOS：sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain ca.pem",
                "脚本自身的 HTTPS 无需装 CA —— 响应已在 HAR 中完整明文记录",
            )))
            .put("note", "端侧不做 TLS 终止；此 CA 供外部客户端信任或后续用途")
    }
}
