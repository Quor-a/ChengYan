package com.seltran

import android.app.Application
import com.seltran.data.LinuxBridge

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
class SeltranApp : Application() {
    companion object {
        /** 全局实例：adb 等无 Context 工具类取 filesDir 用。 */
        @JvmStatic lateinit var instance: SeltranApp
            private set

        /** 进程启动时刻（毫秒）：AppLogger 用它给日志文件命名，与 上游 同名同语义。 */
        @JvmStatic
        val appStartupTimeMs: Long = System.currentTimeMillis()
    }

    override fun onCreate() {
        super.onCreate()
        // 🔴 必须最先装：冷启闪退时这是唯一能拿到堆栈的途径（用户不会 adb logcat）。
        runCatching { com.seltran.core.CrashCatcher.install(this) }
        instance = this
        LinuxBridge.init(this)
        // 后台虚拟屏（上游 Shower）：客户端要 shell 通道来起 app_process 服务，
        // 必须在这里就把 runner 挂上，否则 ShowerServerManager 直接返回 false（虚拟屏起不来）。
        runCatching {
            com.ai.assistance.showerclient.ShowerEnvironment.shellRunner =
                com.seltran.shower.SeltranShowerShellRunner
            com.ai.assistance.showerclient.ShowerEnvironment.logSink =
                com.ai.assistance.showerclient.ShowerLogSink { priority, tag, message, throwable ->
                    if (throwable != null) android.util.Log.println(priority, tag, message + " | " + throwable)
                    else android.util.Log.println(priority, tag, message)
                }
            com.ai.assistance.showerclient.ShowerEnvironment.emitToSystemLog = false
        }
        // 保活/自启动：渠道注册 + 前台常驻服务（息屏/后台任务持续执行）
        runCatching { com.seltran.service.KeepAliveService.ensureChannels(this) }
        runCatching { com.seltran.service.KeepAliveService.start(this) }
        // 历史数据自愈：旧版本"连接"过的 MCP/连接器 toolsJson 恒为 "[]"（当时只写存储
        // 不拉工具表），启动时后台补一次握手，否则用户升级后仍看到"连了但 0 个工具"。
        runCatching { com.seltran.net.McpAutoHeal.healAsync(this) }
        // 后台虚拟屏的 Binder 握手双保险：清单里的 Receiver 负责「进程没起也能被拉起」，
        // 这里再动态注册一份，保证 setPackage 型的隐式广播同样能落到本进程。
        runCatching { registerShowerHandoffReceiver() }
    }

    private fun registerShowerHandoffReceiver() {
        val filter = android.content.IntentFilter().apply {
            addAction(com.seltran.shower.ShowerBinderReceiver.ACTION_FROM_JAR)
            addAction(com.seltran.shower.ShowerBinderReceiver.ACTION_SHOWER_BINDER_READY)
        }
        val receiver = com.seltran.shower.ShowerBinderReceiver()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            // 广播来自 shell uid 的独立进程（app_process），必须声明为 EXPORTED，
            // 否则系统按「未导出接收器」直接丢弃。
            registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
        showerHandoffReceiver = receiver
    }

    /** 动态注册的 Receiver 需要静态强引用，避免被回收后广播丢失。 */
    private var showerHandoffReceiver: android.content.BroadcastReceiver? = null
}
