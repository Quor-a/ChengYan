package com.chengyan.app.net

import android.content.Context

/**
 * 启动自愈：给「已启用但工具表为空」的 MCP 服务器补一次握手。
 *
 * ## 为什么必须存在
 *
 * v1.9.39 及以前的 `ConnectorRegistry.register()` 只写存储、不发 `initialize` +
 * `tools/list`，所以用户在旧版本里"连接"过的每一个连接器 / MCP 服务器，落盘的
 * `toolsJson` **全都是 `"[]"`**。即使新版本把注册流程修好了，这些历史条目在用户
 * 重新点一次「连接」之前依然是 0 工具——AI 依旧不知道它们存在。用户不会知道要
 * 去点第二次，只会得出"还是没修好"。
 *
 * 所以升级后第一次启动时自动补齐：只处理 `enabled && toolsJson=="[]"`，
 * 最多 5 个、串行、带 3s 延迟，全部在后台线程，绝不影响首屏。
 * 失败只会写 `lastError`（设置页可见原因），不弹任何东西。
 */
object McpAutoHeal {

    @Volatile
    private var started = false

    fun healAsync(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        Thread {
            runCatching {
                // 首屏渲染完再干活，避免和 UI 初始化抢 CPU/网络
                Thread.sleep(3_000)
                val need = McpManager.loadAll(app)
                    .filter { it.enabled && (it.toolsJson == "[]" || it.toolsJson.isBlank()) }
                    .take(5)
                if (need.isEmpty()) return@Thread
                need.forEach { c ->
                    runCatching { McpManager.refresh(app, c) }
                }
                ToolCatalog.invalidate()
            }
        }.apply {
            name = "mcp-autoheal"
            isDaemon = true
        }.start()
    }
}
