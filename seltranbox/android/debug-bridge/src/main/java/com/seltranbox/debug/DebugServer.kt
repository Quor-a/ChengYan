package com.seltranbox.debug

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * PC 调试桥（开发模式）。只绑定 127.0.0.1 + 配对码，发布构建默认关闭。
 * 端点与原型 runtime/debug_server.py 一致；生产可换 Ktor/NanoHTTPD + WebSocket SSE。
 *
 *   GET  /status /runs /log?runId= /hierarchy /screenshot
 *   POST /push /run /stop
 *
 * 所有端点复用 ApiBridge.call() 的授权校验，调试口不能绕过能力授权。
 */
class DebugServer(
    private val port: Int = 9317,
    private val token: String = generateToken(),
    private val dispatch: (method: String, path: String, body: JSONObject) -> JSONObject,
) {
    private val pool = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null

    fun start() {
        server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        pool.execute {
            while (!Thread.currentThread().isInterrupted) {
                val sock = try { server?.accept() ?: break } catch (e: Exception) { break }
                pool.execute { handle(sock) }
            }
        }
    }

    fun stop() { server?.close(); pool.shutdownNow() }

    private fun handle(sock: java.net.Socket) {
        sock.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val (method, fullPath) = requestLine.split(" ").let { it[0] to it.getOrElse(1) { "/" } }
            val headers = mutableMapOf<String, String>()
            var length = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) {
                    val k = line.substring(0, i).trim().lowercase()
                    val v = line.substring(i + 1).trim()
                    headers[k] = v
                    if (k == "content-length") length = v.toIntOrNull() ?: 0
                }
            }
            val raw = if (length > 0) CharArray(length).also { reader.read(it) }.concatToString() else "{}"
            val body = try { JSONObject(raw) } catch (e: Exception) { JSONObject() }

            val query = fullPath.substringAfter('?', "")
            val supplied = headers["x-seltranbox-token"]
                ?: Regex("token=([^&]+)").find(query)?.groupValues?.get(1)
            val response = if (supplied == null || supplied != token) {
                JSONObject().put("ok", false).put("error", "E_UNAUTHORIZED")
            } else {
                try {
                    dispatch(method, fullPath.substringBefore('?'), body)
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", "E_INTERNAL").put("message", e.message)
                }
            }
            val bytes = response.toString().toByteArray(Charsets.UTF_8)
            val out: OutputStream = s.getOutputStream()
            val code = if (response.optBoolean("ok", false)) 200 else 401
            out.write(("HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                .toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    companion object {
        fun generateToken(): String {
            val b = ByteArray(3)
            SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
