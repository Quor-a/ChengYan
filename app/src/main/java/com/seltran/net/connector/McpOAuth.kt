package com.seltran.net.connector

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import com.seltran.core.SeltranUa

/**
 * MCP OAuth 2.0 + PKCE（完整移植自 上游 SeltranMcpOAuth，去品牌化）。
 *
 * 流程（MCP 授权规范 2025-03-26 版）：
 *  1. 无凭据请求 MCP 端点 → 401 + WWW-Authenticate（或探 /.well-known/oauth-protected-resource）
 *     → 拿到 resource_metadata → authorization_servers 列表；
 *  2. 探 <server>/.well-known/oauth-authorization-server → authorization_endpoint /
 *     token_endpoint / registration_endpoint；
 *  3. 动态客户端注册（RFC 7591，registration_endpoint）→ client_id（公开客户端，PKCE 免密）；
 *  4. 浏览器打开 authorization_url（redirect_uri=http://localhost:41893/callback）；
 *  5. 粘回的 code + verifier 换 access_token/refresh_token，按 alias 存储并自动续期。
 */
object McpOAuth {

    private const val PREFS = "seltran_mcp_oauth"
    private const val REDIRECT_URI = "http://localhost:41893/callback"
    private const val KEY_PENDING = "pending"       // alias → {verifier,state,client_id,token_endpoint}
    private const val KEY_TOKENS = "tokens"         // alias → {access_token,refresh_token,expires_at,token_endpoint,client_id}

    data class OAuthUrls(
        val authorizeUrl: String,
        val clientId: String,
        val tokenEndpoint: String,
        val verifier: String,
        val state: String,
    )

    /**
     * 落盘的 OAuth token。
     *
     * tokenEndpoint / clientId 必须跟 token 一起存：刷新不能去读已清掉的 pending，
     * 也不能读从未写入的独立键 —— 两条路都断，token 过期后 MCP 永远 401。
     */
    data class StoredToken(
        val accessToken: String,
        val refreshToken: String,
        val expiresAt: Long,
        val tokenEndpoint: String = "",
        val clientId: String = "",
    )

    // ── 第 1~2 步：发现 ─────────────────────────────────────────────

    /**
     * 发现结果：授权 / 令牌 / 动态注册 / 设备码四个端点（后两个可能为空）+ 可用作用域。
     *
     * 🔴 [scopes] 是「OAuth 授权没走通（设备码响应缺少 device_code）」的真正根因之一：
     * 旧实现把 `scope` 硬编码成 `openid profile email`（OIDC 的三个作用域），
     * 但 GitHub 的 OAuth 是**经典 OAuth App 作用域**（repo / read:user / …），
     * 收到 OIDC 作用域直接回 `{"error":"invalid_scope"}`——响应里当然没有 device_code，
     * 于是报成「缺少 device_code」，把「作用域不对」伪装成「服务器异常」。
     * 实测：
     *   POST github.com/login/device/code  scope=openid profile email
     *   → {"error":"invalid_scope","error_description":"The scopes requested are invalid: email, openid, and profile."}
     *   scope=repo read:org read:user notifications → 正常返回 device_code
     *
     * 所以作用域必须**由服务端声明**（RFC 9728 `scopes_supported`）或**连接器预置**，
     * 绝不能所有服务器共用一串 OIDC 常量。
     */
    data class ServerMeta(
        val authorize: String,
        val token: String,
        val registration: String,
        val deviceAuth: String,
        val scopes: List<String> = emptyList(),
    )

    /**
     * 授权服务器元数据的 well-known 候选地址。
     *
     * 🔴 这里是「OAuth 授权没走通（授权服务器元数据缺少 endpoint）」的真正根因：
     * 旧实现只试 `<issuer>/.well-known/oauth-authorization-server` 一条。
     * 当 issuer **带路径**时（GitHub 的授权服务器是 `https://github.com/login/oauth`），
     * RFC 8414 §3.1 规定 well-known 必须插在 **host 与 path 之间**：
     *     https://github.com/.well-known/oauth-authorization-server/login/oauth
     * 旧代码拼成 `https://github.com/login/oauth/.well-known/oauth-authorization-server`
     * → 404 → 取不到 endpoint。实测两条 URL 的结果正是如此。
     *
     * 所以这里按「带路径（RFC 8414）→ 无路径 → 旧式（well-known 在 issuer 之后）」
     * 三种拼法都试，再各配一份 OpenID Connect discovery 兜底。
     */
    private fun wellKnownCandidates(asBase: String): List<String> {
        val base = trimSlash(asBase)
        val u = runCatching { URL(base) }.getOrNull()
            ?: return listOf("$base/.well-known/oauth-authorization-server", "$base/.well-known/openid-configuration")
        val origin = "${u.protocol}://${u.host}" + (if (u.port > 0) ":${u.port}" else "")
        val path = u.path.trimEnd('/')
        val out = ArrayList<String>()
        if (path.isNotEmpty() && path != "/") {
            out += "$origin/.well-known/oauth-authorization-server$path"
            out += "$origin/.well-known/openid-configuration$path"
        }
        out += "$origin/.well-known/oauth-authorization-server"
        out += "$origin/.well-known/openid-configuration"
        out += "$base/.well-known/oauth-authorization-server"
        out += "$base/.well-known/openid-configuration"
        return out.distinct()
    }

    private fun firstStr(o: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { k -> o.optString(k, "").trim().takeIf { it.isNotBlank() } } ?: ""

    /** 读一个字符串数组字段（`scopes_supported` 这类），缺省返回空表。 */
    private fun strList(o: JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optString(i).trim().takeIf { it.isNotBlank() }?.let { out += it }
        }
        return out
    }

    /** 取一个 URL 的 JSON；非 JSON / 网络失败一律返回 null（不抛，交给下一个候选）。 */
    private fun getJson(url: String): JSONObject? = runCatching {
        val raw = get(url)
        if (raw.isBlank() || !raw.trimStart().startsWith("{")) null else JSONObject(raw)
    }.getOrNull()

    /**
     * 从 MCP 端点发现授权元数据。
     *
     * 链路：401 的 `WWW-Authenticate: resource_metadata="…"`（或猜 `/.well-known/oauth-protected-resource`）
     *      → `authorization_servers[]` → 逐个候选试 well-known → 收齐四个端点。
     */
    fun discoverMeta(mcpUrl: String): ServerMeta {
        // ① 受保护资源元数据
        var resourceMetaUrl = ""
        runCatching {
            val c = open(mcpUrl)
            c.requestMethod = "GET"
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            if (c.responseCode == 401) {
                val www = c.getHeaderField("WWW-Authenticate") ?: ""
                Regex("resource_metadata=\"([^\"]+)\"").find(www)?.let { resourceMetaUrl = it.groupValues[1] }
            }
        }
        val resMeta = runCatching {
            val u = URL(mcpUrl)
            val origin = "${u.protocol}://${u.host}" + (if (u.port > 0) ":${u.port}" else "")
            val path = u.path.trimEnd('/')
            // 先用服务端声明的地址；拿不到就按 RFC 9728 的两种拼法各试一次
            val guesses = buildList {
                if (resourceMetaUrl.isNotBlank()) add(resourceMetaUrl)
                add("$origin/.well-known/oauth-protected-resource$path")
                add("$origin/.well-known/oauth-protected-resource")
                add(trimSlash(mcpUrl) + "/.well-known/oauth-protected-resource")
            }.distinct()
            guesses.firstNotNullOfOrNull { getJson(it) }
        }.getOrNull()

        // ② 授权服务器候选：声明的列表 + 端点自身 host 兜底
        val authServers = buildList {
            resMeta?.optJSONArray("authorization_servers")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
            }
            runCatching {
                val u = URL(mcpUrl)
                add("${u.protocol}://${u.host}" + (if (u.port > 0) ":${u.port}" else ""))
            }
        }.distinct()

        // 资源元数据里声明的 scopes_supported 才是「这个 MCP 端点接受什么权限」的权威答案
        // （GitHub：repo / read:org / read:user / notifications …）。授权服务器那份
        // （github 只写了 offline_access）通常只覆盖它自己签发的特殊作用域，不能直接用。
        val resourceScopes = resMeta?.let { strList(it, "scopes_supported") }.orEmpty()

        if (authServers.isEmpty()) throw IllegalStateException("该 MCP 端点未声明授权服务器（可能不支持 OAuth）")

        // ③ 逐个候选、逐个 well-known，取第一个能给全 authorize + token 的
        val tried = mutableListOf<String>()
        for (asBase in authServers) {
            for (metaUrl in wellKnownCandidates(asBase)) {
                tried += metaUrl
                val m = getJson(metaUrl) ?: continue
                val authorize = firstStr(m, "authorization_endpoint", "authorizationEndpoint", "authorization_url")
                val token = firstStr(m, "token_endpoint", "tokenEndpoint", "token_url")
                if (authorize.isBlank() || token.isBlank()) continue
                return ServerMeta(
                    authorize = authorize,
                    token = token,
                    registration = firstStr(m, "registration_endpoint", "registrationEndpoint", "registration_url"),
                    deviceAuth = firstStr(m, "device_authorization_endpoint", "deviceAuthorizationEndpoint", "device_authorization_url"),
                    scopes = resourceScopes.ifEmpty { strList(m, "scopes_supported") },
                )
            }
        }
        throw IllegalStateException(
            "授权服务器元数据缺少 endpoint（试过 ${tried.size} 个地址：${tried.joinToString("、")}）"
        )
    }

    /** 兼容旧签名：只要 (authorize, token, registration) 三元组的调用方。 */
    fun discover(mcpUrl: String): Triple<String, String, String> =
        discoverMeta(mcpUrl).let { Triple(it.authorize, it.token, it.registration) }

    // ── 第 3 步：动态注册 + 第 4 步：授权 URL ────────────────────────

    /** 设备码授权的启动结果（RFC 8628）。 */
    data class DeviceAuth(
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val deviceCode: String,
        val intervalSec: Int,
        val expiresAt: Long,
    )

    /** 一次「开始授权」的结果：走浏览器授权码，还是走设备码。 */
    sealed class BeginResult {
        data class AuthCode(val urls: OAuthUrls) : BeginResult()
        data class Device(val auth: DeviceAuth) : BeginResult()
    }

    /**
     * 开始授权，自动选路：
     *   · 有 `registration_endpoint` → 动态注册 + 授权码 + PKCE（浏览器）；
     *   · 没有动态注册，但有预置 `clientId` + 服务器支持设备码 → **设备码授权**；
     *   · 两条都不通 → 抛出可读原因，UI 据此引导用户改用令牌。
     *
     * GitHub 就是第二种：`api.githubcopilot.com/mcp` 的授权服务器 `https://github.com/login/oauth`
     * 实测**没有** `registration_endpoint`，却有 `device_authorization_endpoint`
     * （`https://github.com/login/device/code`）—— 走设备码即可，不需要注册。
     *
     * @param scope 连接器预置的作用域（空格分隔，如 GitHub 的 `repo read:org read:user`）。
     *              留空则用服务端 `scopes_supported` 声明值 —— 绝不回落到 OIDC 常量。
     */
    fun begin(ctx: Context, alias: String, mcpUrl: String, clientId: String = "", scope: String = ""): BeginResult {
        val meta = discoverMeta(mcpUrl)
        val known = clientId.trim()
        if (meta.registration.isBlank() && meta.deviceAuth.isNotBlank() && known.isNotBlank()) {
            return BeginResult.Device(startDeviceFlow(ctx, alias, meta, known, scope))
        }
        return BeginResult.AuthCode(startOAuth(ctx, alias, mcpUrl, known, meta, scope))
    }

    /**
     * 作用域解析顺序：连接器预置 → 服务端 `scopes_supported` → 空（不加 scope 参数，由服务端取默认）。
     *
     * 空字符串是有意义的：很多 MCP 服务器只接受**动宾三元组以外**的默认作用域，
     * 硬塞一个 `openid` 反而会被拒（GitHub 的 invalid_scope 就是这么来的）。
     */
    private fun resolveScope(explicit: String, meta: ServerMeta?): String {
        explicit.trim().takeIf { it.isNotBlank() }?.let { return it }
        meta?.scopes?.takeIf { it.isNotEmpty() }?.let { return it.joinToString(" ") }
        return ""
    }

    /** 设备码授权：拿 user_code 让用户去浏览器输，随后轮询 [pollDeviceToken]。 */
    fun startDeviceFlow(
        ctx: Context, alias: String, meta: ServerMeta, clientId: String, scope: String = "",
    ): DeviceAuth {
        if (meta.deviceAuth.isBlank()) throw IllegalStateException("该授权服务器不支持设备码授权")
        if (clientId.isBlank()) throw IllegalStateException("设备码授权需要预置 client_id")
        val scopeStr = resolveScope(scope, meta)
        val body = buildString {
            append("client_id=").append(enc(clientId))
            // scope 为空就不带这个参数：GitHub 对空 scope 的响应仍正常，但有些服务器会 400。
            if (scopeStr.isNotBlank()) append("&scope=").append(enc(scopeStr))
        }
        val resp = parseOrThrow(post(meta.deviceAuth, body, form = true), "设备码")
        val deviceCode = resp.optString("device_code", "")
            .ifBlank { throw IllegalStateException("设备码响应缺少 device_code（scope=$scopeStr，响应：${resp.toString().take(160)}）") }
        val userCode = resp.optString("user_code", "")
            .ifBlank { throw IllegalStateException("设备码响应缺少 user_code") }
        val verify = resp.optString("verification_uri", "").ifBlank { resp.optString("verification_url", "") }
            .ifBlank { throw IllegalStateException("设备码响应缺少 verification_uri") }
        val interval = resp.optInt("interval", 5).coerceAtLeast(1)
        val expiresAt = System.currentTimeMillis() + resp.optLong("expires_in", 900) * 1000
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_PENDING, JSONObject()
                .put("alias", alias)
                .put("mode", "device")
                .put("device_code", deviceCode)
                .put("client_id", clientId)
                .put("token_endpoint", meta.token)
                .put("interval", interval).toString())
        }
        return DeviceAuth(
            userCode = userCode,
            verificationUri = verify,
            verificationUriComplete = resp.optString("verification_uri_complete", ""),
            deviceCode = deviceCode,
            intervalSec = interval,
            expiresAt = expiresAt,
        )
    }

    /**
     * 轮询设备码授权是否完成。
     *
     * 返回**状态字符串**而不是 Boolean：`false` 把「还在等用户输码」和
     * 「被拒 / 过期 / 服务器报错」混成同一个值，于是 UI 只能一直转到超时，
     * 用户看到的就是「授权没反应」。
     *
     * @return `ok` 已存储 token ｜ `pending` 用户还没确认（继续轮询）
     *         ｜ `slow_down` 轮询过快（调用方应拉长间隔）｜ `expired` 设备码过期
     *         ｜ `denied` 用户拒绝 ｜ `error:<人话>` 其他失败
     */
    fun pollDeviceToken(ctx: Context): String {
        val pending = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return "ok"
        if (pending.optString("mode") != "device") return "ok"
        val tokenEndpoint = pending.optString("token_endpoint")
        if (tokenEndpoint.isBlank()) return "ok"
        val form = mapOf(
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "device_code" to pending.optString("device_code"),
            "client_id" to pending.optString("client_id"),
        )
        val body = form.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
        val resp = runCatching { parseAny(post(tokenEndpoint, body, form = true)) }.getOrNull()
            ?: return "pending"                  // 网络抖动：当作还没好，下一轮再试
        val err = resp.optString("error", "")
        if (err.isNotBlank()) {
            return when (err) {
                "authorization_pending" -> "pending"
                "slow_down" -> "slow_down"
                "expired_token" -> "expired"
                "access_denied" -> "denied"
                else -> "error:" + oauthErrorText(resp)
            }
        }
        val access = resp.optString("access_token", "")
        if (access.isBlank()) return "pending"
        val refresh = resp.optString("refresh_token", "")
        val expiresIn = resp.optLong("expires_in", 3600)
        store(
            ctx, pending.optString("alias"), access, refresh,
            System.currentTimeMillis() + expiresIn * 1000,
            tokenEndpoint, pending.optString("client_id"),
        )
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { remove(KEY_PENDING) }
        return "ok"
    }

    /** 动态注册公开客户端并生成授权 URL（PKCE S256）。pending 存 prefs 供粘回后兑换。 */
    fun startOAuth(
        ctx: Context, alias: String, mcpUrl: String, knownClientId: String = "",
        meta: ServerMeta? = null, scope: String = "",
    ): OAuthUrls {
        val (authorize, tokenEndpoint, registration) = meta?.let {
            Triple(it.authorize, it.token, it.registration)
        } ?: discover(mcpUrl)
        var clientId = knownClientId.trim()
        if (clientId.isBlank() && registration.isNotBlank()) {
            runCatching {
                val body = JSONObject()
                    .put("client_name", "Seltran")
                    .put("redirect_uris", JSONArray().put(REDIRECT_URI))
                    .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
                    .put("response_types", JSONArray().put("code"))
                    .put("token_endpoint_auth_method", "none")
                val resp = JSONObject(post(registration, body.toString()))
                clientId = resp.optString("client_id", "")
            }
        }
        if (clientId.isBlank()) {
            // 既没动态注册、也没预置 client_id —— 别再抛一句没人看得懂的「动态客户端注册失败」
            throw IllegalStateException(
                "该服务器不支持动态客户端注册，也没有配置 client_id；请改用 Personal Access Token 连接"
            )
        }
        val verifier = randomB64(48)
        val state = randomB64(16)
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        // 授权码流程同样不能硬编码 OIDC 作用域：GitHub 走到这里会 invalid_scope。
        val scopeStr = resolveScope(scope, meta)
        val authorizeUrl = authorize + (if (authorize.contains('?')) "&" else "?") +
            "response_type=code" +
            "&client_id=" + enc(clientId) +
            "&redirect_uri=" + enc(REDIRECT_URI) +
            (if (scopeStr.isNotBlank()) "&scope=" + enc(scopeStr) else "") +
            "&state=" + enc(state) +
            "&code_challenge=" + enc(challenge) +
            "&code_challenge_method=S256"
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_PENDING, JSONObject()
                .put("alias", alias)
                .put("verifier", verifier)
                .put("state", state)
                .put("client_id", clientId)
                .put("token_endpoint", tokenEndpoint).toString())
        }
        return OAuthUrls(authorizeUrl, clientId, tokenEndpoint, verifier, state)
    }

    /** 用户粘回回调 URL → 提取 code（校验 state）→ 兑换 token → 按 alias 存储。 */
    fun completeOAuth(ctx: Context, callbackUrl: String): String {
        val pending = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: throw IllegalStateException("没有进行中的授权")
        val u = URL(callbackUrl.trim())
        val params = u.query.split("&").mapNotNull {
            val i = it.indexOf('='); if (i <= 0) null
            else it.substring(0, i) to urlDecode(it.substring(i + 1))
        }.toMap()
        val code = params["code"] ?: throw IllegalStateException("回调 URL 里没有 code")
        if (params["state"] != pending.optString("state")) throw IllegalStateException("state 校验失败（回调 URL 不是这次授权的）")
        val form = mapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "client_id" to pending.optString("client_id"),
            "code_verifier" to pending.optString("verifier"),
        )
        val body = form.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
        val resp = parseOrThrow(post(pending.optString("token_endpoint"), body, form = true), "换取 token")
        val access = resp.optString("access_token", "").ifBlank { throw IllegalStateException("token 响应缺少 access_token") }
        val refresh = resp.optString("refresh_token", "")
        val expiresIn = resp.optLong("expires_in", 3600)
        store(
            ctx, pending.optString("alias"), access, refresh,
            System.currentTimeMillis() + expiresIn * 1000,
            pending.optString("token_endpoint"), pending.optString("client_id"),
        )
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { remove(KEY_PENDING) }
        return access
    }

    // ── token 存取 ──────────────────────────────────────────────────

    fun tokenOf(ctx: Context, alias: String): StoredToken? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TOKENS, null)?.let { raw ->
                runCatching {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        if (o.optString("alias") == alias) return StoredToken(
                            o.optString("access_token"), o.optString("refresh_token"), o.optLong("expires_at", 0),
                            o.optString("token_endpoint"), o.optString("client_id"),
                        )
                    }
                }.getOrNull()
                null
            }

    /**
     * 取该 MCP 服务器的可用 Bearer：OAuth token 优先（过期自动刷新），否则回落静态 Key。
     *
     * @param alias 连接器 id（= McpServerConfig.alias）
     * @param staticToken 静态 API Key（API Key 型连接器注册时写入），无 OAuth token 时回落
     */
    fun bearerFor(ctx: Context, alias: String, staticToken: String = ""): String? {
        tokenOf(ctx, alias)?.let { t ->
            if (t.expiresAt > System.currentTimeMillis() + 60_000) return t.accessToken
            if (t.refreshToken.isNotBlank() && t.tokenEndpoint.isNotBlank()) {
                runCatching {
                    val body = mapOf(
                        "grant_type" to "refresh_token",
                        "refresh_token" to t.refreshToken,
                        "client_id" to t.clientId,
                    ).entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
                    val resp = JSONObject(post(t.tokenEndpoint, body, form = true))
                    val access = resp.optString("access_token", "")
                    if (access.isNotBlank()) {
                        store(
                            ctx, alias, access, resp.optString("refresh_token", t.refreshToken),
                            System.currentTimeMillis() + resp.optLong("expires_in", 3600) * 1000,
                        )
                        return access
                    }
                }.onFailure { Log.w("SeltranMcpOAuth", "token 刷新失败，回落到旧 token：${it.message}") }
            }
            return t.accessToken.ifBlank { staticToken.ifBlank { null } }
        }
        return staticToken.ifBlank { null }
    }

    /** 断开连接器时清除其 OAuth token。 */
    fun clearToken(ctx: Context, alias: String) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = prefs.getString(KEY_TOKENS, null)?.let { JSONArray(it) } ?: JSONArray()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("alias") != alias) out.put(o)
        }
        prefs.edit { putString(KEY_TOKENS, out.toString()) }
    }

    private fun store(
        ctx: Context, alias: String, access: String, refresh: String, expiresAt: Long,
        tokenEndpoint: String = "", clientId: String = "",
    ) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = prefs.getString(KEY_TOKENS, null)?.let { JSONArray(it) } ?: JSONArray()
        val out = JSONArray()
        var oldEndpoint = ""
        var oldClientId = ""
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("alias") == alias) {
                oldEndpoint = o.optString("token_endpoint")
                oldClientId = o.optString("client_id")
            } else out.put(o)
        }
        out.put(JSONObject().put("alias", alias).put("access_token", access)
            .put("refresh_token", refresh).put("expires_at", expiresAt)
            .put("token_endpoint", tokenEndpoint.ifBlank { oldEndpoint })
            .put("client_id", clientId.ifBlank { oldClientId }))
        prefs.edit { putString(KEY_TOKENS, out.toString()) }
    }

    // ── HTTP 小工具 ─────────────────────────────────────────────────

    /**
     * 把响应体解析成 JSON。
     *
     * OAuth 端点有两种回法，取决于 `Accept` 有没有被尊重：
     *   · `{"device_code":"…","user_code":"…"}`            —— Accept: application/json
     *   · `device_code=…&user_code=…&expires_in=899`       —— 老式 / 反代改写（GitHub 实测会这样）
     * 只按 JSON 解的话，第二种直接抛异常，用户看到的就是「引擎/网络错误」，
     * 和真实原因（作用域、client_id）完全无关。
     */
    private fun parseAny(raw: String): JSONObject {
        val s = raw.trim()
        if (s.startsWith("{")) return JSONObject(s)
        val o = JSONObject()
        s.split('&').forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0) {
                val k = urlDecode(kv.substring(0, i))
                val v = urlDecode(kv.substring(i + 1))
                if (k.isNotBlank()) o.put(k, v)
            }
        }
        return o
    }

    /** OAuth 错误的「可读一句话」：错误码 + 服务端原话（有就带上）。 */
    private fun oauthErrorText(resp: JSONObject): String {
        val code = resp.optString("error", "unknown_error")
        val desc = resp.optString("error_description", "").trim()
        val human = when (code) {
            "invalid_scope" -> "该服务不接受请求的权限范围"
            "unauthorized_client", "incorrect_client_credentials" ->
                "client_id 不被该授权服务器接受（需要为这个服务注册的 OAuth App）"
            "unsupported_grant_type" -> "该服务不支持这种授权方式"
            "invalid_client" -> "client_id 无效"
            "invalid_request" -> "请求参数有误"
            "access_denied" -> "你在授权页拒绝了"
            "expired_token" -> "设备码已过期"
            "slow_down" -> "轮询太快"
            "authorization_pending" -> "还没在浏览器里确认"
            else -> code
        }
        return if (desc.isBlank()) "$human（$code）" else "$human：$desc"
    }

    /** 解析响应；带 `error` 就按 OAuth 规范抛成人话，而不是让上层报「缺少某字段」。 */
    private fun parseOrThrow(raw: String, stage: String): JSONObject {
        val o = runCatching { parseAny(raw) }.getOrElse {
            throw IllegalStateException("$stage：响应无法解析（${raw.take(120)}）")
        }
        if (o.length() == 0) {
            // 空体 / HTML 错误页 / 反代包装：把原文前 120 字直接给出来，
            // 比抛一句「缺少 device_code」有用得多。
            throw IllegalStateException("$stage：服务器返回了空或非 OAuth 格式的内容（${raw.take(120).ifBlank { "空响应" }}）")
        }
        if (o.optString("error", "").isNotBlank()) {
            throw IllegalStateException("$stage 被拒绝 —— ${oauthErrorText(o)}")
        }
        return o
    }

    private fun trimSlash(s: String) = s.trimEnd('/')
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun urlDecode(s: String) = java.net.URLDecoder.decode(s, "UTF-8")
    private fun randomB64(len: Int): String {
        val b = ByteArray(len)
        SecureRandom().nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b).take(len)
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            // OAuth 端点（GitHub 尤其）按 Accept 决定回 JSON 还是 form 编码；
            // 同时带上 UA，少数反代/风控会拒绝空或默认的 Dalvik UA。
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", SeltranUa.value)
        }

    private fun get(url: String): String = open(url).let { c ->
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
    }

    private fun post(url: String, body: String, form: Boolean = false): String {
        val c = open(url).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
            if (!form) setRequestProperty("Accept", "application/json")
        }
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
    }
}
