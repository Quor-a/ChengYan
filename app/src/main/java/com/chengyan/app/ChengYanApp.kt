package com.chengyan.app

import android.app.Application
import com.chengyan.app.data.LinuxBridge

/**
 * 进程初始化。
 *
 * `LinuxBridge.init(context)` 以前是写在 `setContent { }` 里的——只有界面真正组合时
 * 才会执行。任何「界面还没画出来就要跑命令」的路径（进程被系统回收后由工具/服务
 * 拉起、通知动作、深链）都会拿到 `ctx == null`，`ensure()` 直接抛
 * `IllegalStateException: LinuxBridge.init 未调用`，表现为 `linux` 工具回
 * 「启动失败（task=-10）」而终端里只有一句看不懂的错。
 *
 * 放到 Application.onCreate 里，进程起来就一定有 Context，和界面是否组合无关。
 */
class ChengYanApp : Application() {
    companion object {
        /** 全局实例：adb 等无 Context 工具类取 filesDir 用。 */
        @JvmStatic lateinit var instance: ChengYanApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        LinuxBridge.init(this)
        // 保活/自启动：渠道注册 + 前台常驻服务（息屏/后台任务持续执行）
        runCatching { com.chengyan.app.service.KeepAliveService.ensureChannels(this) }
        runCatching { com.chengyan.app.service.KeepAliveService.start(this) }
        // 历史数据自愈：旧版本"连接"过的 MCP/连接器 toolsJson 恒为 "[]"（当时只写存储
        // 不拉工具表），启动时后台补一次握手，否则用户升级后仍看到"连了但 0 个工具"。
        runCatching { com.chengyan.app.net.McpAutoHeal.healAsync(this) }
    }
}
