package com.chengyan.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.chengyan.app.ChengYanApp
import com.chengyan.app.net.DomainManager
import com.chengyan.app.net.MediaTools
import com.chengyan.app.net.McpManager
import com.chengyan.app.net.PhoneTools
import com.chengyan.app.net.ToolCatalog
import com.chengyan.app.net.Tools
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * 对外可连的 MCP HTTP 服务端（Streamable HTTP / JSON-RPC 2025-03-26）。
 *
 * 把澄言自身的工具表以标准 MCP tools/list + tools/call 暴露出去，
 * 外部客户端（其它 App / 电脑 / 服务器）连 http://<域名>:<端口>/mcp 即可调用。
 * 只监听用户配置的端口；allowExternal=false 时绑定 127.0.0.1，绝不误暴露到公网。
 */
class McpHttpServerService : Service() {

    companion object {
        const val ACTION_START = "com.chengyan.app.mcp.START"
        const val ACTION_STOP = "com.chengyan.app.mcp.STOP"
        private const val CHANNEL = "chengyan_mcp_server"
        @Volatile var running: Boolean = false
        @Volatile var lastError: String = ""
    }

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_STICKY
        startForeground(8712, notification())
        val cfg = DomainManager.load(this)
        pool.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(
                    InetSocketAddress(
                        if (cfg.allowExternal) "0.0.0.0" else "127.0.0.1",
                        cfg.port,
                    ),
                )
                server = ss
                running = true
                lastError = ""
                while (!stopped && !ss.isClosed) {
                    val socket = runCatching { ss.accept() }.getOrNull() ?: break
                    pool.execute { runCatching { handle(socket) } }
                }
            } catch (e: Exception) {
                lastError = "MCP 服务启动失败：${e.message}"
                running = false
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun handle(socket: java.net.Socket) {
        socket.soTimeout = 15_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine() ?: return
        var length = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", true)) {
                length = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        val body = if (length > 0) CharArray(length).let { buf ->
            var n = 0
            while (n < length) {
                val r = reader.read(buf, n, length - n)
                if (r <= 0) break
                n += r
            }
            String(buf, 0, n)
        } else ""

        val path = requestLine.split(' ').getOrNull(1) ?: ""
        val response = when {
            requestLine.startsWith("GET") && path == "/health" ->
                jsonResponse("""{"status":"ok","tools":${ToolCatalog.defs(this).size}}""")
            requestLine.startsWith("POST") && path == "/mcp" -> {
                val reply = dispatch(body)
                jsonResponse(reply)
            }
            else -> "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        }
        socket.getOutputStream().use { out ->
            out.write(response.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        socket.close()
    }

    private fun jsonResponse(body: String): String =
        "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Mcp-Session-Id: chengyan-${java.util.UUID.randomUUID()}\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n" +
            "Connection: close\r\n\r\n$body"

    /** JSON-RPC 分发。一次只处理一条请求（批量请求逐条回数组）。 */
    private fun dispatch(body: String): String {
        val req = runCatching { JSONObject(body) }.getOrNull()
            ?: return rpcError(null, -32700, "JSON 解析失败")
        val id = req.opt("id")
        return when (req.optString("method")) {
            "initialize" -> result(id, JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                put("serverInfo", JSONObject().put("name", "chengyan-mcp").put("version", "1.0"))
            })
            "notifications/initialized" -> result(id, JSONObject())
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", toolsList()))
            "tools/call" -> {
                val params = req.optJSONObject("params")
                val name = params?.optString("name").orEmpty()
                val args = params?.optJSONObject("arguments")?.toString() ?: "{}"
                val text = runCatching { callTool(name, args) }
                    .getOrElse { "工具执行失败：${it.message}" }
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
                result(id, JSONObject().put("content", content).put("isError", text.startsWith("工具执行失败")))
            }
            else -> rpcError(id, -32601, "未知方法：${req.optString("method")}")
        }
    }

    /** OpenAI function 定义 → MCP tools/list 条目。 */
    private fun toolsList(): JSONArray {
        val out = JSONArray()
        ToolCatalog.defs(ChengYanApp.instance).forEach { def ->
            val fn = runCatching { JSONObject(def.json.toString()).getJSONObject("function") }.getOrNull() ?: return@forEach
            val item = JSONObject().apply {
                put("name", fn.optString("name"))
                put("description", fn.optString("description"))
                put("inputSchema", fn.optJSONObject("parameters") ?: JSONObject().put("type", "object"))
            }
            out.put(item)
        }
        return out
    }

    private fun callTool(name: String, args: String): String {
        val ctx: Context = ChengYanApp.instance
        return when {
            MediaTools.owns(name) -> runBlocking { MediaTools.execute(ctx, name, args, null) }.result
            PhoneTools.owns(name) -> PhoneTools.execute(ctx, name, args).result
            name.startsWith("mcp_") -> McpManager.execute(ctx, name, args)
            // APK 插件工具（v1.9.50）：外部程序走本机 MCP 端点时同样能调用插件能力
            com.chengyan.app.data.PluginManager.owns(name) ->
                com.chengyan.app.data.PluginManager.execute(ctx, name, args)
            else -> Tools.execute(name, args)
        }
    }

    private fun result(id: Any?, value: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", value).toString()

    private fun rpcError(id: Any?, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message)).toString()

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "MCP 服务", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("澄言 MCP 服务运行中")
            .setContentText("对外工具接口已就绪")
            .setOngoing(true).build()
    }

    override fun onDestroy() {
        stopped = true
        runCatching { server?.close() }
        pool.shutdownNow()
        running = false
        super.onDestroy()
    }
}
