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

        /** 进程启动时刻（毫秒）：AppLogger 用它给日志文件命名，与 ZorvAI 同名同语义。 */
        @JvmStatic
        val appStartupTimeMs: Long = System.currentTimeMillis()
    }

    override fun onCreate() {
        super.onCreate()
        // 🔴 必须最先装：冷启闪退时这是唯一能拿到堆栈的途径（用户不会 adb logcat）。
        runCatching { com.chengyan.app.core.CrashCatcher.install(this) }
        instance = this
        LinuxBridge.init(this)
        // 后台虚拟屏（ZorvAI Shower）：客户端要 shell 通道来起 app_process 服务，
        // 必须在这里就把 runner 挂上，否则 ShowerServerManager 直接返回 false（虚拟屏起不来）。
        runCatching {
            com.ai.assistance.showerclient.ShowerEnvironment.shellRunner =
                com.chengyan.app.shower.ChengYanShowerShellRunner
            com.ai.assistance.showerclient.ShowerEnvironment.logSink =
                com.ai.assistance.showerclient.ShowerLogSink { priority, tag, message, throwable ->
                    if (throwable != null) android.util.Log.println(priority, tag, message + " | " + throwable)
                    else android.util.Log.println(priority, tag, message)
                }
            com.ai.assistance.showerclient.ShowerEnvironment.emitToSystemLog = false
        }
        // 保活/自启动：渠道注册 + 前台常驻服务（息屏/后台任务持续执行）
        runCatching { com.chengyan.app.service.KeepAliveService.ensureChannels(this) }
        runCatching { com.chengyan.app.service.KeepAliveService.start(this) }
        // 历史数据自愈：旧版本"连接"过的 MCP/连接器 toolsJson 恒为 "[]"（当时只写存储
        // 不拉工具表），启动时后台补一次握手，否则用户升级后仍看到"连了但 0 个工具"。
        runCatching { com.chengyan.app.net.McpAutoHeal.healAsync(this) }
    }
}
