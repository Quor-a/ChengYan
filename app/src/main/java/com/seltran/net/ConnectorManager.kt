package com.seltran.net

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import com.seltran.core.SeltranUa

/**
 * 连接器框架（对标 Dify builtin_tool provider 模型重做）：
 * 目录 = assets/connectors 目录下的 JSON 声明式清单（身份 + 凭据 schema + 工具清单），
 * 执行 = 通用 REST 引擎（路径/查询/体参数插值 + 鉴权 bearer/header/query/none）。
 * 新增连接器 = 放一个 JSON 清单，零代码。与 MCP（协议级）分家。
 */
object ConnectorManager {

    /** 清单（assets 声明）。 */
    data class Provider(
        val id: String,
        val name: String,
        val category: String,
        val desc: String,
        val auth: JSONObject,
        val oauth: JSONObject?,
        val credentials: List<CredField>,
        val headers: Map<String, String>,
        val tools: List<ToolSpec>,
    )

    data class CredField(val key: String, val label: String, val placeholder: String, val required: Boolean, val def: String)

    data class ToolSpec(
        val name: String,
        val desc: String,
        val method: String,
        val endpoint: String,          // /path/{p1}?x={q1} 模板
        val params: List<Param>,       // in: path|query|body
        val arrayPath: String,         // 可选：结果取此数组逐条格式化
        val fields: List<String>,      // 数组每条取这些字段成行
        /**
         * 单工具级请求头（覆盖 provider 级同名头）。
         *
         * 为什么需要：同一个 provider 里不同工具要的 `Accept` 可以完全不一样 ——
         * GitHub 读文件时 `application/vnd.github.raw` 才返回纯文本，否则返回
         * base64 包在 JSON 里（模型拿到一串乱码根本读不了代码）。
         */
        val headers: Map<String, String> = emptyMap(),
    )

    data class Param(val name: String, val `in`: String, val required: Boolean, val type: String, val desc: String, val def: String)

    /** 已保存的连接器实例（凭据 + 启用 + 逐工具开关）。 */
    data class Connector(
        val id: String,
        val creds: Map<String, String> = emptyMap(),
        val enabled: Boolean = false,
        val disabledTools: List<String> = emptyList(),
    )

    private const val PREF = "seltran_connectors"

    // ---------- 目录加载（assets/connectors/*.json） ----------

    fun catalog(ctx: Context): List<Provider> = runCatching {
        val list = mutableListOf<Provider>()
        // 内置清单
        val am = ctx.assets
        for (f in am.list("connectors") ?: emptyArray()) {
            if (!f.endsWith(".json")) continue
            runCatching {
                val o = JSONObject(am.open("connectors/$f").bufferedReader(Charsets.UTF_8).use { it.readText() })
                list += parseProvider(o)
            }
        }
        // 用户添加的清单（设置页粘贴/导入 JSON，存 filesDir/connectors）
        val dir = java.io.File(ctx.filesDir, "connectors")
        if (dir.isDirectory) dir.listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
            runCatching { list += parseProvider(JSONObject(f.readText(Charsets.UTF_8))) }
        }
        list.sortedBy { it.category }
    }.getOrDefault(emptyList())

    /** 添加自定义连接器：校验 JSON 并写入 filesDir/connectors/<id>.json。返回错误信息，null=成功。 */
    fun addCustom(ctx: Context, jsonText: String): String? {
        val o = runCatching { JSONObject(jsonText) }.getOrElse { return "JSON 解析失败：${it.message}" }
        val id = o.optString("id")
        if (id.isBlank()) return "缺少 id 字段"
        if (o.optJSONArray("tools") == null || o.optJSONArray("tools").length() == 0) return "缺少 tools 工具清单"
        val dir = java.io.File(ctx.filesDir, "connectors").apply { mkdirs() }
        java.io.File(dir, "$id.json").writeText(o.toString(2), Charsets.UTF_8)
        return null
    }

    /** 删除自定义连接器（仅 filesDir 内的）。 */
    fun removeCustom(ctx: Context, id: String) {
        java.io.File(ctx.filesDir, "connectors/$id.json").delete()
    }

    fun isCustom(ctx: Context, id: String): Boolean = java.io.File(ctx.filesDir, "connectors/$id.json").exists()

    private fun parseProvider(o: JSONObject): Provider = Provider(
        id = o.getString("id"), name = o.getString("name"),
        category = o.optString("category", "服务"), desc = o.optString("desc", ""),
        auth = o.optJSONObject("auth") ?: JSONObject().put("type", "none"),
        oauth = o.optJSONObject("oauth"),
        credentials = o.optJSONArray("credentials")?.let { a ->
            (0 until a.length()).map { i ->
                val c = a.getJSONObject(i)
                CredField(c.getString("key"), c.optString("label", c.getString("key")),
                    c.optString("placeholder", ""), c.optBoolean("required", false), c.optString("default", ""))
            }
        } ?: emptyList(),
        headers = o.optJSONObject("headers")?.let { h ->
            val m = mutableMapOf<String, String>(); h.keys().forEach { k -> m[k] = h.optString(k) }; m
        } ?: emptyMap(),
        tools = o.optJSONArray("tools")?.let { a ->
            (0 until a.length()).map { i ->
                val t = a.getJSONObject(i)
                ToolSpec(
                    name = t.getString("name"), desc = t.optString("desc", ""),
                    method = t.optString("method", "GET").uppercase(),
                    endpoint = t.getString("endpoint"),
                    params = t.optJSONArray("params")?.let { pa ->
                        (0 until pa.length()).map { j ->
                            val p = pa.getJSONObject(j)
                            Param(p.getString("name"), p.optString("in", "query"),
                                p.optBoolean("required", false), p.optString("type", "string"),
                                p.optString("desc", ""), p.optString("default", ""))
                        }
                    } ?: emptyList(),
                    arrayPath = t.optString("array_path", ""),
                    fields = t.optJSONArray("fields")?.let { fa -> (0 until fa.length()).map { fa.optString(it) } } ?: emptyList(),
                    headers = t.optJSONObject("headers")?.let { h ->
                        val m = mutableMapOf<String, String>()
                        h.keys().forEach { k -> m[k] = h.optString(k) }
                        m
                    } ?: emptyMap(),
                )
            }
        } ?: emptyList(),
    )

    // ---------- 实例存储 ----------

    fun loadAll(ctx: Context): Map<String, Connector> = runCatching {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val arr = JSONArray(sp.getString("items", "[]") ?: "[]")
        (0 until arr.length()).associate { i ->
            val o = arr.getJSONObject(i)
            val creds = runCatching {
                o.optJSONObject("creds")?.let { c ->
                    val m = mutableMapOf<String, String>(); c.keys().forEach { k -> m[k] = c.optString(k) }; m
                }
            }.getOrNull() ?: emptyMap()
            // 旧版单 key 迁移
            val finalCreds = if (creds.isEmpty() && o.optString("keyValue").isNotBlank()) mapOf("token" to o.optString("keyValue")) else creds
            o.optString("id") to Connector(o.optString("id"), finalCreds, o.optBoolean("enabled", false),
                disabledTools = runCatching { o.optJSONArray("disabledTools")?.let { a -> (0 until a.length()).map { a.optString(it) } } }.getOrNull() ?: emptyList())
        }
    }.getOrDefault(emptyMap())

    private fun saveAll(ctx: Context, map: Map<String, Connector>) {
        val arr = JSONArray()
        map.values.forEach { c ->
            val cj = JSONObject(); c.creds.forEach { (k, v) -> cj.put(k, v) }
            arr.put(JSONObject().apply {
                put("id", c.id); put("creds", cj); put("enabled", c.enabled)
                put("disabledTools", JSONArray(c.disabledTools))
            })
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("items", arr.toString()).apply()
        // 工具表变了 → 注册中心缓存必须失效，否则选择器/下发用的是旧表（"连上了 AI 还是不知道"）
        ToolCatalog.invalidate()
    }

    fun upsert(ctx: Context, c: Connector) = saveAll(ctx, loadAll(ctx) + (c.id to c))

    fun toggleTool(ctx: Context, connectorId: String, fullToolName: String, disabled: Boolean) {
        val c = loadAll(ctx)[connectorId] ?: return
        val set = c.disabledTools.toMutableSet()
        if (disabled) set.add(fullToolName) else set.remove(fullToolName)
        upsert(ctx, c.copy(disabledTools = set.toList()))
    }

    fun isReady(p: Provider, c: Connector?): Boolean =
        c != null && c.enabled && p.credentials.filter { it.required }.all { c.creds[it.key]?.isNotBlank() == true }

    /**
     * 工具全名：`conn_{providerId}_{tool}`。
     *
     * 统一在这里生成（definitionsJson / toolNamesFor / execute 三处共用），
     * 不再让每个调用点各拼一次 —— 旧代码三处各写一遍模板，一旦某一处改成用 name
     * 而不是 id，就出现「表里有、执行时找不到」。同时做 64 字符截断，
     * 避免 OpenAI function.name 超限导致整张工具表 400。
     */
    fun toolName(providerId: String, toolName: String): String {
        val full = "conn_" + providerId.replace(Regex("[^A-Za-z0-9_]"), "_") +
            "_" + toolName.replace(Regex("[^A-Za-z0-9_]"), "_")
        if (full.length <= 64) return full
        val h = Integer.toHexString(full.hashCode())
        return full.take(64 - h.length - 1) + "_" + h
    }

    /** 指定连接器的工具全名列表（含逐工具开关过滤；未连接返回空）。 */
    fun toolNamesFor(ctx: Context, id: String): List<String> {
        val p = catalog(ctx).find { it.id == id } ?: return emptyList()
        val c = loadAll(ctx)[id] ?: return emptyList()
        if (!isReady(p, c)) return emptyList()
        return p.tools.map { toolName(p.id, it.name) }.filter { it !in c.disabledTools }
    }

    // ---------- OAuth 设备授权流程（RFC 8628，无 secret，授权登录即用） ----------

    data class DeviceFlow(val deviceCode: String, val userCode: String, val verificationUri: String, val intervalSec: Int)

    private fun oauthPost(url: String, form: Map<String, String>): JSONObject {
        val body = form.entries.joinToString("&") {
            java.net.URLEncoder.encode(it.key, "UTF-8") + "=" + java.net.URLEncoder.encode(it.value, "UTF-8")
        }
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true
        conn.connectTimeout = 10_000; conn.readTimeout = 30_000
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.setRequestProperty("User-Agent", SeltranUa.value)
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()
        return JSONObject(text)
    }

    /** 第一步：取设备码+用户码。 */
    fun startDeviceFlow(p: Provider): DeviceFlow {
        val o = p.oauth ?: throw RuntimeException("该连接器不支持授权登录")
        val resp = oauthPost(o.getString("device_url"), mapOf(
            "client_id" to o.getString("client_id"),
            "scope" to o.optString("scope", ""),
        ))
        return DeviceFlow(
            deviceCode = resp.optString("device_code"),
            userCode = resp.optString("user_code"),
            verificationUri = resp.optString("verification_uri"),
            intervalSec = resp.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    /** 第二步轮询一次：返回 "ok"（token 已存）/ "pending" / "expired" / "denied"。 */
    fun pollDeviceFlow(ctx: Context, p: Provider, df: DeviceFlow): String {
        val o = p.oauth ?: return "expired"
        val resp = oauthPost(o.getString("token_url"), mapOf(
            "client_id" to o.getString("client_id"),
            "device_code" to df.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
        ))
        val err = resp.optString("error")
        return when {
            resp.optString("access_token").isNotBlank() -> {
                upsert(ctx, (loadAll(ctx)[p.id] ?: Connector(id = p.id)).copy(
                    creds = mapOf((o.optString("cred", "token")) to resp.getString("access_token")),
                    enabled = true,
                ))
                "ok"
            }
            err == "authorization_pending" || err == "slow_down" -> "pending"
            err == "expired_token" -> "expired"
            err == "access_denied" -> "denied"
            else -> "expired"
        }
    }

    // ---------- 并入 AI 工具表（仅已连接的 provider） ----------

    fun definitionsJson(ctx: Context): List<kotlinx.serialization.json.JsonObject> {
        val saved = loadAll(ctx)
        val defs = mutableListOf<kotlinx.serialization.json.JsonObject>()
        catalog(ctx).forEach { p ->
            if (!isReady(p, saved[p.id])) return@forEach
            val c = saved[p.id]!!
            p.tools.forEach { t ->
                val full = toolName(p.id, t.name)
                if (full in c.disabledTools) return@forEach
                defs += toolDef(full, t.desc, t.params)
            }
        }
        return defs
    }

    private fun toolDef(name: String, desc: String, params: List<Param>): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("function"))
            put("function", kotlinx.serialization.json.buildJsonObject {
                put("name", kotlinx.serialization.json.JsonPrimitive(name))
                put("description", kotlinx.serialization.json.JsonPrimitive(desc))
                put("parameters", kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                    put("properties", kotlinx.serialization.json.buildJsonObject {
                        params.forEach { p ->
                            put(p.name, kotlinx.serialization.json.buildJsonObject {
                                put("type", kotlinx.serialization.json.JsonPrimitive(p.type))
                                if (p.desc.isNotBlank()) put("description", kotlinx.serialization.json.JsonPrimitive(p.desc))
                            })
                        }
                    })
                    val req = params.filter { it.required }.map { kotlinx.serialization.json.JsonPrimitive(it.name) }
                    if (req.isNotEmpty()) put("required", kotlinx.serialization.json.JsonArray(req))
                })
            })
        }

    // ---------- 通用执行引擎 ----------

    /**
     * 本工具名是否属于声明式连接器。
     *
     * 前缀判据（`conn_`）而不是「查一遍目录再比对」：这个函数在**每次**工具调用前被问一次，
     * 而目录读取要解析 assets 里的全部 JSON。前缀是 [toolName] 的构造约定，不会误判；
     * 真出错（名字拼错/连接器已删）由 [execute] 给出人话原因。
     */
    fun owns(toolName: String): Boolean = toolName.startsWith("conn_")

    fun execute(ctx: Context, toolName: String, argumentsJson: String): String {
        // 精确反查（不再用正则切 id/tool：id 含 - 或工具名含大写就会切错，
        // 报「非法连接器工具名」——用户看到的就是"连接了但用不了"）。
        val saved = loadAll(ctx)
        val providers = catalog(ctx)
        var hitP: Provider? = null
        var hitT: ToolSpec? = null
        for (p in providers) {
            if (!isReady(p, saved[p.id])) continue
            val t = p.tools.firstOrNull { toolName(p.id, it.name) == toolName } ?: continue
            hitP = p; hitT = t
            break
        }
        val p = hitP ?: return "错误：未找到连接器工具 $toolName（未连接/已停用/工具名已变化）"
        val tool = hitT ?: return "错误：未找到连接器工具 $toolName"
        val c = saved[p.id] ?: return "错误：连接器「${p.name}」未连接"
        val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrElse { JSONObject() }
        return runCatching { call(p, c, tool, args) }.getOrElse { "连接器调用失败：${it.message}" }
    }

    private fun call(p: Provider, c: Connector, t: ToolSpec, args: JSONObject): String {
        var url = (p.auth.optString("base", "").ifBlank { c.creds["api_base"]?.takeIf { it.isNotBlank() } ?: "" } + t.endpoint)

        // 1) 模板插值：endpoint 里出现的 **任何** `{name}` 都要替换掉。
        //
        // 🔴 旧实现只处理 `in == "path"` 的参数，于是像
        //      "/search/repositories?q={query}&per_page={limit}&sort=stars"
        //    这种「占位符写在 query 里」的清单，花括号会原样留在 URL 里发给服务端：
        //      GET /search/repositories?q={query}&per_page={limit}&sort=stars&q=xxx&per_page=5
        //    服务端取的是第一个（字面量 `{query}`）→ GitHub 返回空结果 / 422。
        //    用户看到的正是「GitHub 连接器搜不出东西」。
        //    现在按 `{name}` 一律替换，已替换过的 token 自然不会再被追加成 query。
        for (pm in t.params) {
            val token = "{${pm.name}}"
            if (!url.contains(token)) continue
            val raw = args.optString(pm.name).ifBlank { pm.def }
            url = url.replace(token, encodeTemplateValue(raw, pm.`in`))
        }

        // 2) query 拼接：**模板里没有出现的** query 参数才追加（避免同一个参数发两遍）
        val qs = StringBuilder()
        t.params.filter { it.`in` == "query" && !t.endpoint.contains("{${it.name}}") }.forEach { pm ->
            val v = args.optString(pm.name).ifBlank { pm.def }
            if (v.isNotBlank()) {
                if (qs.isNotEmpty()) qs.append('&')
                qs.append(java.net.URLEncoder.encode(pm.name, "UTF-8")).append('=')
                    .append(java.net.URLEncoder.encode(v, "UTF-8"))
            }
        }
        // 鉴权 query 型（如高德 key=…）
        if (p.auth.optString("type") == "query") {
            val kv = p.auth.optString("param", "key")
            val secret = c.creds[p.auth.optString("cred", "token")] ?: ""
            if (secret.isNotBlank()) {
                if (qs.isNotEmpty()) qs.append('&')
                qs.append(kv).append('=').append(java.net.URLEncoder.encode(secret, "UTF-8"))
            }
        }
        if (qs.isNotEmpty()) url += (if (url.contains('?')) "&" else "?") + qs
        if (url.startsWith("http://").not() && !url.startsWith("https://")) url = "https://" + url.removePrefix("/")
        url = url.replace("https://https://", "https://")

        // 3) 头
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 10_000; conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", SeltranUa.value)
        p.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        // 工具级头覆盖 provider 级同名头（例如 GitHub 读文件要 raw、其它工具要 +json）
        t.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        when (p.auth.optString("type")) {
            "bearer" -> conn.setRequestProperty(
                p.auth.optString("header", "Authorization"),
                (p.auth.optString("prefix") ) + (c.creds[p.auth.optString("cred", "token")] ?: ""))
            "header" -> conn.setRequestProperty(
                p.auth.optString("header", "X-Api-Key"),
                (p.auth.optString("prefix")) + (c.creds[p.auth.optString("cred", "token")] ?: ""))
        }
        // 3) 方法：java.net.HttpURLConnection 的 setRequestMethod 白名单里**没有 PATCH**，
        //    直接调会抛 ProtocolException: Invalid HTTP method: PATCH。
        //    而 GitHub 改 Issue 状态 / 改 PR、Notion 之类全走 PATCH —— 所以以前
        //    「改 Issue」这类工具必然失败。这里用反射写底层 method 字段绕过白名单
        //    （Android 的 HttpURLConnectionImpl 底层是 OkHttp，支持任意 method）。
        if (t.method == "PATCH") {
            val ok = runCatching {
                val f = java.net.HttpURLConnection::class.java.getDeclaredField("method")
                f.isAccessible = true
                f.set(conn, "PATCH")
                true
            }.getOrDefault(false)
            if (!ok) return "该连接器的 ${t.name} 需要 PATCH 请求，但当前系统不允许（已放弃执行，避免误发成 GET）"
        } else {
            conn.requestMethod = t.method
        }
        // 4) body
        val bodyParams = t.params.filter { it.`in` == "body" }
        if (t.method != "GET" && bodyParams.isNotEmpty()) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject()
            bodyParams.forEach { bp ->
                val v = args.optString(bp.name).ifBlank { bp.def }
                if (v.isNotBlank()) body.put(bp.name, v)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) return "HTTP $code: ${text.take(300)}"

        return format(t, text)
    }

    /**
     * 把参数值编成能安全放进 URL 模板的片段。
     *
     * 三种情况：
     * 1. 完整 URL（jina 那种 `{url}` 直接塞目标网址）→ 原样保留，编码了反而打不开；
     * 2. `in == "path"` 的路径参数 → **按段编码保留斜杠**。
     *    旧实现整体 `URLEncoder.encode`，把 `src/main/a.kt` 编成 `src%2Fmain%2Fa.kt`，
     *    GitHub 的 `contents/{path}` 会当成一个不存在的文件名直接 404 —— 用户看到
     *    「读文件功能是坏的」；
     * 3. 其余（query / body 嵌在模板里）→ 常规 URL 编码。
     */
    private fun encodeTemplateValue(raw: String, where: String): String {
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (where == "path") {
            return raw.split('/').joinToString("/") {
                java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }
        }
        return java.net.URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
    }

    /** 结果格式化：array_path+fields → 每行一条关键字段；否则原文截断。 */
    private fun format(t: ToolSpec, text: String): String {
        // 204 No Content（star / merge / 删除 类写操作）返回空体：直接给模型空字符串
        // 等于"什么都没发生"，它会以为失败然后反复重试。给一句确定的话。
        if (text.isBlank()) return "成功（服务端返回 204 空响应，无内容可展示）"
        return runCatching {
            val trimmed = text.trimStart()
            var node: Any = if (trimmed.startsWith('[')) JSONArray(text) else JSONObject(text)
            if (t.arrayPath.isNotBlank()) {
                for (seg in t.arrayPath.split('.')) {
                    node = if (node is JSONObject) (node as JSONObject).opt(seg) ?: break else break
                }
            }
            if (t.fields.isNotEmpty() && node is JSONArray) {
                val arr = node as JSONArray
                val sb = StringBuilder("共 ${arr.length()} 条：\n")
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val line = t.fields.joinToString("  ") { f -> "$f=${dotted(o, f)}" }
                    sb.append("${i + 1}. $line\n")
                }
                sb.toString().trimEnd()
            } else if (t.fields.isNotEmpty() && node is JSONObject) {
                t.fields.joinToString("\n") { f -> "$f=${dotted(node as JSONObject, f)}" }
            } else {
                text.take(6000)
            }
        }.getOrElse { text.take(6000) }    }

    // 点路径取值：main.temp / commit.message / weather.0.description
    private fun dotted(o: JSONObject, path: String): String {
        var node: Any = o
        for (seg in path.split('.')) {
            if (seg.toIntOrNull() != null) node = (node as? JSONArray)?.opt(seg.toInt()) ?: return ""
            else node = (node as? JSONObject)?.opt(seg) ?: return ""
        }
        return node?.toString()?.take(120) ?: ""
    }
}
