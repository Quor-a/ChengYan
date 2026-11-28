package com.chengyan.app.net.connector

import android.content.Context
import com.chengyan.app.net.McpManager

/**
 * 连接器注册表：把商店目录里的连接器注册为 ChengYan 的真实 MCP 服务器。
 *
 * 完整移植 ZorvAI registerConnector/unregisterConnector 语义（去品牌化），
 * 存储层替换为 ChengYan 的 [McpManager]（与「设置 → MCP 服务」共用同一份），
 * 这样连接后 AI 经 mcp_ 前缀工具即可直接调用，与手动 MCP 配置合流。
 */
object ConnectorRegistry {

    /**
     * 注册连接器为真实 MCP 服务器。
     * - OAuth 型：token 由 [McpOAuth] 管理（含自动续期），此处仅占位；
     * - API Key / 免登录型：token 作为 Authorization Bearer 写入。
     * 已存在同 id 时覆盖（断开重连 / 换 Key 场景）。
     */
    fun register(ctx: Context, c: OfficialConnector, token: String) {
        val headerValue = when (c.signIn) {
            SignInType.OAUTH -> {
                // OAuth token 走 McpOAuth，每次调用前 bearerFor 动态取（含刷新）
                val live = McpOAuth.bearerFor(ctx, c.id, token)
                if (!live.isNullOrBlank()) "Bearer $live" else ""
            }
            SignInType.API_KEY -> if (token.isNotBlank()) "Bearer $token" else ""
            SignInType.NONE -> ""
        }
        val next = McpManager.loadAll(ctx)
            .filterNot { it.id == c.id } + McpManager.Connector(
                id = c.id,
                name = c.name,
                url = c.mcpUrl,
                headerName = if (headerValue.isNotBlank()) "Authorization" else "",
                headerValue = headerValue,
                enabled = true,
            )
        McpManager.saveAll(ctx, next)
    }

    /** 断开连接器：移除 MCP 注册 + 清 OAuth token（不动其他来源的手动配置）。 */
    fun unregister(ctx: Context, connectorId: String) {
        McpManager.saveAll(ctx, McpManager.loadAll(ctx).filterNot { it.id == connectorId })
        McpOAuth.clearToken(ctx, connectorId)
    }

    /**
     * 刷新已注册连接器的鉴权头：OAuth token 可能是异步兑换/刷新的，
     * 每次进入连接器页或调用前刷新一次，保证 McpManager 的 headerValue 是当前有效 token。
     */
    fun refreshBearer(ctx: Context, connectorId: String): Boolean {
        val all = McpManager.loadAll(ctx)
        val c = all.firstOrNull { it.id == connectorId } ?: return false
        val live = McpOAuth.bearerFor(ctx, connectorId, c.headerValue.removePrefix("Bearer "))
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
