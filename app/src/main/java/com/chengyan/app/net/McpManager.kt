package com.chengyan.app.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * MCP 连接器（对标 zorv AI「连接器」：授权后连接器的真实工具并入 AI 工具表）。
 *
 * 传输 = MCP Streamable HTTP（JSON-RPC 2.0 over POST）：
 *   initialize → notifications/initialized → tools/list →（调用期）tools/call
 * 响应可为 application/json 或 text/event-stream（data: 行），两者都解析。
 * 严格超时：连接 10s / 读取 30s，绝不挂 AI 工具链。
 *
 * ## v1.9.40 修复的三处「MCP 注册不成工具」
 *
 * 1. **Session 取错位置**：旧代码 `o.optString("mcp.sessionId")` 去**响应体**里找一个
 *    带点的键——这个键根本不存在。Streamable HTTP 的会话 id 在**响应头
 *    `Mcp-Session-Id`**。拿不到 session，Notion/Linear/Stripe 这类有状态服务在
 *    `tools/list` 时直接 400/404，工具自然一个都注册不上。
 * 2. **工具名前缀用了 display name**：`mcp_{sanitize(name)}_{tool}` 会撞名、会超长
 *    （OpenAI 规范 function.name ≤ 64 且只允许 [A-Za-z0-9_-]）。超长/非法名会让端点
 *    **整张 tools 表 400**，表现就是"连了 MCP 之后 AI 什么工具都没有"。现在改用稳定
 *    的 **server id** 做前缀，并对全名做 64 字符截断 + hash 后缀去重。
 * 3. **执行期靠正则反解析**：`^mcp_([A-Za-z0-9]+)_([A-Za-z0-9_]+)$` 一旦 id 含下划线
 *    （`my_server`）就把 id 切错，报「连接器不存在」。现在改为**按当前注册表反查**
 *    （名字 → serverId + 原始工具名），不存在解析歧义。
 */
object McpManager {

    data class Connector(
        val id: String,
        val name: String,
        val url: String,
        val headerName: String = "",   // 可选鉴权头（如 Authorization）
        val headerValue: String = "",
        val enabled: Boolean = true,
        val toolsJson: String = "[]",  // 上次 tools/list 缓存：[{name,description,schemaJson}]
        val lastError: String = "",
        val disabledTools: List<String> = emptyList(), // 用户勾掉、不暴露给 AI 的工具（含前缀全名）
        val avatarPath: String = "",  // 可选头像：应用私有目录绝对路径，空 = 首字母徽标
    )

    private const val PREF = "chengyan_mcp"
    private const val KEY = "connectors"
    private const val PROTOCOL = "2025-03-26"

    fun loadAll(ctx: Context): List<Connector> = runCatching {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(sp.getString(KEY, "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Connector(
                id = o.optString("id"), name = o.optString("name"), url = o.optString("url"),
                headerName = o.optString("headerName"), headerValue = o.optString("headerValue"),
                enabled = o.optBoolean("enabled", true),
                toolsJson = o.optString("toolsJson", "[]"), lastError = o.optString("lastError"),
                avatarPath = o.optString("avatarPath"),
                disabledTools = runCatching { o.optJSONArray("disabledTools")?.let { a -> (0 until a.length()).map { a.optString(it) } } }.getOrNull() ?: emptyList(),
            )
        }
    }.getOrDefault(emptyList())

    fun saveAll(ctx: Context, list: List<Connector>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id); put("name", c.name); put("url", c.url)
                put("headerName", c.headerName); put("headerValue", c.headerValue)
                put("enabled", c.enabled); put("toolsJson", c.toolsJson); put("lastError", c.lastError)
                put("disabledTools", JSONArray(c.disabledTools)); put("avatarPath", c.avatarPath)
            })
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        ToolCatalog.invalidate()
    }

    fun upsert(ctx: Context, c: Connector) {
        saveAll(ctx, loadAll(ctx).filterNot { it.id == c.id } + c)
    }

    fun delete(ctx: Context, id: String) {
        saveAll(ctx, loadAll(ctx).filterNot { it.id == id })
    }

    // ---------- JSON-RPC over Streamable HTTP ----------

    /** HTTP 结果：状态码 / 响应体 / 响应头（session 在头里）。 */
    private data class HttpResult(val code: Int, val body: String, val headers: Map<String, String>) {
        val sessionId: String get() = headers["mcp-session-id"] ?: headers["Mcp-Session-Id"] ?: ""
    }

    /**
     * 单次 JSON-RPC POST。
     *
     * 🔴 崩溃修复（v1.9.39）：旧实现把 `URL.openConnection()` / `outputStream` / `responseCode`
     * 全部裸着调，任何一个抛 IOException 都会沿着 `refresh()` → 设置页协程一路抛到顶，
     * 变成 `AndroidRuntime: FATAL EXCEPTION: main  java.net.ConnectException:
     * Failed to connect to /127.0.0.1:42421` —— 用户只是点开「MCP 服务」页就闪退。
     * 网络不可达是**正常工况**（服务没启动/端口变了/断网），必须转成错误字符串而不是异常。
     */
    private fun post(ctx: Context, c0: Connector, body: JSONObject, sessionId: String?): HttpResult {
        var conn: java.net.HttpURLConnection? = null
        return try {
            // OAuth 连接器：鉴权头里的 token 可能已过期，调用前按 alias 动态取有效 Bearer
            // （McpOAuth.bearerFor 内部过期时自动 refresh 并落盘）。仅在本次请求替换，
            // 避免每个 RPC 都读写 SharedPreferences。
            val c = if (c0.headerName.equals("Authorization", true) && c0.headerValue.startsWith("Bearer ")) {
                val live = runCatching {
                    com.chengyan.app.net.connector.McpOAuth.bearerFor(ctx, c0.id, c0.headerValue.removePrefix("Bearer "))
                }.getOrNull()
                if (!live.isNullOrBlank()) c0.copy(headerValue = "Bearer $live") else c0
            } else c0
            conn = (java.net.URL(c.url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json, text/event-stream")
                setRequestProperty("MCP-Protocol-Version", PROTOCOL)
                if (sessionId != null && sessionId.isNotBlank()) setRequestProperty("Mcp-Session-Id", sessionId)
                if (c.headerName.isNotBlank() && c.headerValue.isNotBlank()) setRequestProperty(c.headerName, c.headerValue)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val headers = runCatching {
                buildMap {
                    conn.headerFields.forEach { (k, v) ->
                        if (k != null && v.isNotEmpty()) put(k, v.first())
                    }
                }
            }.getOrDefault(emptyMap())
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            // 🔴 读取策略（v1.9.40）：Streamable HTTP 的 SSE 响应可能是**长连接**——
            //    服务器发完 `data: {…result…}` 后并不关流，readText() 会一直等到 readTimeout(30s)
            //    才返回，每个工具调用白等 30 秒，用户以为"卡死"。所以逐行读，一旦拿到
            //    带 result/error 的 data 行就收工；纯 JSON 或 202 空体则读到流结束。
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { br ->
                val sb = StringBuilder()
                while (true) {
                    val line = br.readLine() ?: break
                    sb.append(line).append('\n')
                    if (sb.length > 2_000_000) break          // 防御：异常巨型响应
                    if (line.startsWith("data:")) {
                        val payload = line.removePrefix("data:").trim()
                        if (payload.startsWith("{") &&
                            (payload.contains("\"result\"") || payload.contains("\"error\""))
                        ) break
                    }
                }
                sb.toString()
            } ?: ""
            HttpResult(code, text, headers)
        } catch (t: Throwable) {
            HttpResult(-1, humanizeNetError(c0.url, t), emptyMap())
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** 把网络异常翻译成用户能照做的中文（不暴露堆栈）。 */
    private fun humanizeNetError(url: String, t: Throwable): String {
        val hostPort = runCatching { java.net.URI(url).let { "${it.host}:${it.port}" } }.getOrDefault(url)
        return when (t) {
            is java.net.ConnectException ->
                "连不上 $hostPort（服务未启动 / 端口已变 / 不是本机地址）。本机服务请确认已在电脑上跑起来并监听该端口。"
            is java.net.UnknownHostException -> "域名解析失败：$hostPort（检查网络或改成本机 IP）"
            is java.net.SocketTimeoutException -> "连接超时：$hostPort（10s 内无响应，服务可能卡住）"
            is javax.net.ssl.SSLException -> "TLS 握手失败：$hostPort（服务端证书或 http/https 协议不匹配）"
            is java.io.IOException -> "网络 IO 错误：${t.message ?: t.javaClass.simpleName}"
            else -> "${t.javaClass.simpleName}: ${t.message ?: ""}"
        }.take(200)
    }

    /** SSE（data: {...} 行）或纯 JSON → JSONRPC 响应对象。 */
    private fun parseResponse(raw: String): JSONObject? = runCatching {
        if (raw.trimStart().startsWith("{")) return JSONObject(raw)
        val lines = raw.lineSequence().filter { it.startsWith("data:") }.toList()
        for (line in lines.reversed()) {
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") continue
            val o = JSONObject(payload)
            if (o.has("result") || o.has("error")) return o
        }
        null
    }.getOrNull()

    private data class RpcResult(val result: JSONObject?, val error: String, val sessionId: String = "")

    private fun rpc(ctx: Context, c: Connector, method: String, params: JSONObject?, sessionId: String?, id: Int): RpcResult {
        val body = JSONObject().apply {
            put("jsonrpc", "2.0"); put("id", id); put("method", method)
            if (params != null) put("params", params)
        }
        return runCatching {
            val r = post(ctx, c, body, sessionId)
            val sid = r.sessionId
            if (r.code !in 200..299) {
                val hint = when (r.code) {
                    401, 403 -> "需要授权（HTTP ${r.code}）：请重新连接该服务"
                    404 -> "端点不存在（HTTP 404）：MCP URL 可能已变更"
                    406 -> "端点不接受当前 Accept（HTTP 406）"
                    else -> "HTTP ${r.code}: ${r.body.take(120)}"
                }
                return@runCatching RpcResult(null, if (r.code == -1) r.body else hint, sid)
            }
            val resp = parseResponse(r.body)
                ?: return@runCatching RpcResult(null, "响应解析失败（既不是 JSON-RPC 也不是 SSE 事件流）", sid)
            if (resp.has("error")) {
                return@runCatching RpcResult(null, "RPC error: ${resp.optJSONObject("error")?.optString("message")?.take(120)}", sid)
            }
            RpcResult(resp.optJSONObject("result"), "", sid)
        }.getOrElse { RpcResult(null, "RPC 异常：${it.javaClass.simpleName}: ${it.message ?: ""}") }
    }

    /** 连接并刷新工具列表；返回错误信息（空串=成功）。**任何情况下都不抛异常。** */
    fun refresh(ctx: Context, c0: Connector): String {
        val err = runCatching { doRefresh(ctx, c0) }.getOrElse {
            "刷新失败：${it.javaClass.simpleName}: ${it.message ?: ""}".take(200)
        }
        if (err.isNotEmpty()) runCatching { upsert(ctx, c0.copy(lastError = err)) }
        ToolCatalog.invalidate()
        return err
    }

    private fun doRefresh(ctx: Context, c0: Connector): String {
        // (session, error)：error 非空即失败。用 Pair 显式区分，避免拿错误字符串当 session。
        val (sid, initErr) = runCatching {
            val r = post(ctx, c0, JSONObject().apply {
                put("jsonrpc", "2.0"); put("id", 1); put("method", "initialize")
                put("params", JSONObject().apply {
                    put("protocolVersion", PROTOCOL)
                    put("capabilities", JSONObject())
                    put("clientInfo", JSONObject().put("name", "chengyan").put("version", "1.9"))
                })
            }, null)
            when {
                r.code == -1 -> null to r.body
                r.code !in 200..299 -> null to when (r.code) {
                    401, 403 -> "需要授权（HTTP ${r.code}）：该服务要求先登录授权"
                    404 -> "端点不存在（HTTP 404）：MCP URL 可能已变更"
                    else -> "初始化失败 HTTP ${r.code}: ${r.body.take(120)}"
                }
                else -> r.sessionId.takeIf { it.isNotBlank() } to ""
            }
        }.getOrElse { null to "初始化异常：${it.message ?: ""}" }
        if (initErr.isNotEmpty()) return initErr

        // notifications/initialized（无响应体，失败不致命）
        runCatching {
            post(ctx, c0, JSONObject().apply { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }, sid)
        }
        val r = rpc(ctx, c0, "tools/list", JSONObject(), sid, 2)
        if (r.result == null) return r.error
        val arr = JSONArray()
        val tarr = r.result.optJSONArray("tools") ?: JSONArray()
        for (i in 0 until tarr.length()) {
            val t = tarr.optJSONObject(i) ?: continue
            val nm = t.optString("name")
            if (nm.isBlank()) continue
            arr.put(JSONObject().apply {
                put("name", nm)
                put("description", t.optString("description"))
                put("schemaJson", t.optJSONObject("inputSchema")?.toString() ?: "{}")
            })
        }
        if (arr.length() == 0) {
            upsert(ctx, c0.copy(toolsJson = "[]", lastError = "连接成功但该服务未暴露任何工具"))
            return "该服务未暴露任何工具（tools/list 为空）"
        }
        upsert(ctx, c0.copy(toolsJson = arr.toString(), lastError = ""))
        return ""
    }

    private fun parseTools(c: Connector): List<Triple<String, String, String>> = runCatching {
        val arr = JSONArray(c.toolsJson)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Triple(o.optString("name"), o.optString("description"), o.optString("schemaJson"))
        }
    }.getOrDefault(emptyList())

    private fun sanitize(s: String) = s.replace(Regex("[^A-Za-z0-9_]"), "_")

    /** UI 也需要同一套清洗规则。 */
    fun sanitizePublic(s: String) = sanitize(s)

    /**
     * 暴露给模型的工具全名：`mcp_{serverId}_{tool}`。
     *
     * OpenAI function.name 限制：`^[A-Za-z0-9_-]{1,64}$`。超长会**整张 tools 表 400**，
     * 所以超过 64 就截断并追加 6 位 hash 保唯一（hash 取自完整名，稳定可复现）。
     */
    fun toolName(serverId: String, toolName: String): String {
        val full = "mcp_" + sanitize(serverId) + "_" + sanitize(toolName)
        if (full.length <= 64) return full
        val h = Integer.toHexString(full.hashCode())
        return full.take(64 - h.length - 1) + "_" + h
    }

    /** 指定服务器的工具全名列表（含逐工具开关过滤；未启用返回空）。 */
    fun toolNamesFor(ctx: Context, id: String): List<String> {
        val c = loadAll(ctx).find { it.id == id } ?: return emptyList()
        if (!c.enabled) return emptyList()
        return parseTools(c).map { toolName(c.id, it.first) }.filter { it !in c.disabledTools }
    }

    /** 切换单个工具是否暴露给 AI。 */
    fun toggleTool(ctx: Context, connectorId: String, fullToolName: String, disabled: Boolean) {
        val c = loadAll(ctx).firstOrNull { it.id == connectorId } ?: return
        val set = c.disabledTools.toMutableSet()
        if (disabled) set.add(fullToolName) else set.remove(fullToolName)
        upsert(ctx, c.copy(disabledTools = set.toList()))
    }

    /** 并入 AI 工具表：工具名 mcp_{serverId}_{tool}，描述前缀标明连接器来源。 */
    fun definitionsJson(ctx: Context): List<kotlinx.serialization.json.JsonObject> {
        val defs = mutableListOf<kotlinx.serialization.json.JsonObject>()
        loadAll(ctx).filter { it.enabled && it.toolsJson != "[]" }.forEach { c ->
            parseTools(c).forEach { (name, desc, schemaJson) ->
                val full = toolName(c.id, name)
                if (full in c.disabledTools) return@forEach
                defs += kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("function"))
                    put("function", kotlinx.serialization.json.buildJsonObject {
                        put("name", kotlinx.serialization.json.JsonPrimitive(full))
                        put("description", kotlinx.serialization.json.JsonPrimitive("【连接器:${c.name}】" + desc.ifBlank { name }))
                        put("parameters", runCatching {
                            kotlinx.serialization.json.Json.parseToJsonElement(schemaJson.ifBlank { "{}" })
                        }.getOrDefault(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) }))
                    })
                }
            }
        }
        return defs
    }

    /** 工具全名 → (服务器, 原始工具名)。不解正则，直接按当前注册表反查，杜绝歧义。 */
    private fun resolveTool(ctx: Context, fullName: String): Triple<Connector, String, String>? {
        loadAll(ctx).filter { it.enabled }.forEach { c ->
            parseTools(c).forEach { (orig, desc, _) ->
                if (toolName(c.id, orig) == fullName) return Triple(c, orig, desc)
            }
        }
        return null
    }

    /** 执行连接器工具调用；返回给模型的文本结果。 */
    fun execute(ctx: Context, toolName: String, argumentsJson: String): String {
        val hit = resolveTool(ctx, toolName)
            ?: return "错误：未找到 MCP 工具 $toolName（可能在设置里被停用或工具表已变更，请刷新）"
        val (c, origName, _) = hit
        val sid0 = runCatching {
            val r = post(ctx, c, JSONObject().apply {
                put("jsonrpc", "2.0"); put("id", 1); put("method", "initialize")
                put("params", JSONObject().apply {
                    put("protocolVersion", PROTOCOL); put("capabilities", JSONObject())
                    put("clientInfo", JSONObject().put("name", "chengyan").put("version", "1.9"))
                })
            }, null)
            r.sessionId.takeIf { it.isNotBlank() }
        }.getOrNull()
        val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrElse { JSONObject() }
        val r = rpc(ctx, c, "tools/call", JSONObject().apply {
            put("name", origName); put("arguments", args)
        }, sid0, 3)
        val result = r.result ?: return "连接器调用失败：${r.error}"
        val content = result.optJSONArray("content")
        if (content != null && content.length() > 0) {
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val item = content.getJSONObject(i)
                when (item.optString("type")) {
                    "text" -> sb.append(item.optString("text"))
                    "image" -> sb.append("[图片内容]")
                    "resource" -> sb.append(item.optJSONObject("resource")?.optString("text").orEmpty())
                    else -> sb.append("[${item.optString("type")} 内容]")
                }
                if (i < content.length() - 1) sb.append("\n")
            }
            return sb.toString().ifBlank { "（连接器返回空内容）" }
        }
        return result.toString().take(2000)
    }
}
