package com.chengyan.app.net.connector

import android.content.Context
import com.chengyan.app.net.McpManager
import com.chengyan.app.net.ToolCatalog

/**
 * 连接器注册表：把商店目录里的连接器注册为 ChengYan 的真实 MCP 服务器。
 *
 * ## v1.9.40 关键修复：「连接了但用不了」
 *
 * 旧实现只做一件事——把连接器写进 [McpManager] 存储就返回成功。**从不发起
 * `initialize` + `tools/list`**，于是 `toolsJson` 恒为 `"[]"`，
 * `McpManager.definitionsJson()` 的 `toolsJson != "[]"` 过滤把这个服务器整个跳过，
 * 一个工具都不注册。UI 上"已连接"、功能选择器里 0 个工具、AI 完全不知道它存在。
 *
 * 现在 register 是**真连接**：写存储 → 立刻 handshake 拉工具表 →
 * 把（工具数 / 失败原因）如实返回给 UI。失败会保留 lastError，
 * 用户在「MCP 服务」页能看到具体原因并重试。
 *
 * ⚠️ 本函数会做网络 IO（最长约 40s）。**必须在 IO 线程调用**
 * （`withContext(Dispatchers.IO)`），不要在主线程直接调。
 */
object ConnectorRegistry {

    /** 注册结果：ok=握手成功且拉到工具；toolCount=可用工具数；error=人话原因。 */
    data class Result(val ok: Boolean, val toolCount: Int, val error: String = "") {
        fun message(displayName: String): String = when {
            ok && toolCount > 0 -> "$displayName 已连接，注册 $toolCount 个工具"
            ok -> "$displayName 已连接，但该服务未暴露工具"
            else -> "$displayName 连接失败：$error"
        }
    }

    /**
     * 注册连接器为真实 MCP 服务器并立即拉取工具表。
     * - OAuth 型：token 由 [McpOAuth] 管理（含自动续期），此处仅占位；
     * - API Key 型：token 作为 Authorization Bearer 写入；
     * - 免登录型：无鉴权头。
     * 已存在同 id 时覆盖（断开重连 / 换 Key 场景）。
     */
    fun register(ctx: Context, c: OfficialConnector, token: String): Result {
        val headerValue = when (c.signIn) {
            SignInType.OAUTH -> {
                // OAuth token 走 McpOAuth，每次调用前 bearerFor 动态取（含刷新）
                val live = runCatching { McpOAuth.bearerFor(ctx, c.id, token) }.getOrNull()
                if (!live.isNullOrBlank()) "Bearer $live" else ""
            }
            SignInType.API_KEY -> if (token.isNotBlank()) "Bearer $token" else ""
            SignInType.NONE -> ""
        }
        val entry = McpManager.Connector(
            id = c.id,
            name = c.name,
            url = c.mcpUrl,
            headerName = if (headerValue.isNotBlank()) "Authorization" else "",
            headerValue = headerValue,
            enabled = true,
        )
        McpManager.saveAll(ctx, McpManager.loadAll(ctx).filterNot { it.id == c.id } + entry)
        ToolCatalog.invalidate()

        // 真连接：握手 + tools/list（失败不抛，转成 lastError）
        val err = McpManager.refresh(ctx, entry)
        val count = McpManager.toolNamesFor(ctx, c.id).size
        ToolCatalog.invalidate()
        return if (err.isEmpty() && count > 0) Result(true, count)
        else if (err.isEmpty()) Result(true, 0)
        else Result(false, count, err)
    }

    /** 断开连接器：移除 MCP 注册 + 清 OAuth token（不动其他来源的手动配置）。 */
    fun unregister(ctx: Context, connectorId: String) {
        McpManager.saveAll(ctx, McpManager.loadAll(ctx).filterNot { it.id == connectorId })
        runCatching { McpOAuth.clearToken(ctx, connectorId) }
        ToolCatalog.invalidate()
    }

    /**
     * 刷新已注册连接器的鉴权头：OAuth token 可能是异步兑换/刷新的，
     * 每次进入连接器页或调用前刷新一次，保证 McpManager 的 headerValue 是当前有效 token。
     */
    fun refreshBearer(ctx: Context, connectorId: String): Boolean {
        val all = McpManager.loadAll(ctx)
        val c = all.firstOrNull { it.id == connectorId } ?: return false
        val live = runCatching { McpOAuth.bearerFor(ctx, connectorId, c.headerValue.removePrefix("Bearer ")) }.getOrNull()
        val newValue = if (live.isNullOrBlank()) "" else "Bearer $live"
        if (newValue == c.headerValue) return false
        McpManager.saveAll(ctx, all.map {
            if (it.id == connectorId) it.copy(
                headerName = if (newValue.isNotBlank()) "Authorization" else "",
                headerValue = newValue,
            ) else it
        })
        return true
    }
}
