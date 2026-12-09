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
        // 记忆桥：AI 主动写记忆库（memory 工具）需要 Context，工具层拿不到 →
        // 与 AskUserBridge 同套路，进程起来就注入。
        runCatching { com.seltran.data.MemoryBridge.init(this) }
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
        // 悬浮宠物语音服务：进程起来就把服务拉起（只挂通知，不自动挂宠物）。
        // 宠物显隐由服务读 VoicePetPrefs.shown 决定，避免没授权悬浮窗时在
        // Application.onCreate 里直接 addView 抛异常把整个进程带崩。
        runCatching {
            com.seltran.voicepet.service.VoicePetService.ensureChannels(this)
            com.seltran.voicepet.service.VoicePetService.start(this)
        }
        // 自动化（定时任务 + 工作流）：仓库/引擎初始化 + 重新排程所有闹钟。
        // 🔴 必须在 Application 里做，不能等界面组合：进程被闹钟/开机广播拉起时根本没有界面，
        //    那时 WorkflowRepository 的 lateinit file 还是空的，工具一调就抛未初始化。
        runCatching { com.seltran.auto.AutomationBoot.init(this) }
        // 主动发言：人格自己找你说话（心跳在进程内跑，靠下面的保活服务把进程拉住）。
        // 放在这里而不是 ViewModel：用户不开聊天界面时也要能主动开口，
        // 写会话走 ChatStore，界面开着时由 Flow 自动刷出来。
        runCatching { com.seltran.data.Proactive.start(this) }
        // 事件钩子：注册网络/电量/屏幕/位置/时间监听。规则是空的也要起 —— 用户随时可能在
        // 设置里新建一条，届时不必等下一次进程重启才生效。
        runCatching { com.seltran.hooks.HookEngine.init(this) }
        // 长任务自愈：上次"还在跑"但进程已经没了的任务，标成中断（不自动重放，避免重复副作用）。
        runCatching { com.seltran.data.Autonomous.resumeInterrupted(this) }
        // 历史数据自愈：旧版本"连接"过的 MCP/连接器 toolsJson 恒为 "[]"（当时只写存储
        // 不拉工具表），启动时后台补一次握手，否则用户升级后仍看到"连了但 0 个工具"。
        runCatching { com.seltran.net.McpAutoHeal.healAsync(this) }
        // 后台虚拟屏的 Binder 握手双保险：清单里的 Receiver 负责「进程没起也能被拉起」，
        // 这里再动态注册一份，保证 setPackage 型的隐式广播同样能落到本进程。
        runCatching { registerShowerHandoffReceiver() }
        // Shizuku：binder 生死监听必须在启动时就注册。
        // 只在用到时才 ping 的话，Shizuku 服务晚于本 App 启动（或中途重启）
        // 就永远拿不到 binder-received 事件，界面一直显示「未运行」，
        // 用户只能反复强杀 App —— 早期版本就是在 Application 里先挂监听的。
        runCatching { com.seltran.net.ShizukuBridge.ensureInit() }
        runCatching { com.seltran.net.ShizukuBridgeContext.attach(this) }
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
