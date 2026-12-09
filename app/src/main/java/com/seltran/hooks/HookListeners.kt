package com.seltran.hooks

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * 通知监听。
 *
 * ## 这不是"读所有通知内容"的偷窥
 * Android 的 [NotificationListenerService] 必须由用户**手动在系统设置里授权**
 * （设置 › 通知 › 通知使用权），授权文案是系统给的、不是 App 自己编的。
 * 没有授权就收不到任何回调。这里只把「应用名 + 标题 + 正文」交给规则匹配，
 * 不做持久化、不上传；原始通知不进任何日志文件。
 *
 * ## 过滤掉什么
 *  · `FLAG_ONGOING_EVENT`（常驻：音乐播放器、下载进度、前台服务）—— 这些每秒都可能更新，
 *    匹配到就会疯狂触发；
 *  · `FLAG_GROUP_SUMMARY`（分组摘要）—— 同一组会有一条摘要 + N 条明细，
 *    不去重的话一条微信消息能触发两次。
 */
class HookNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "SeltranHookNotify"

        /** 服务是否已连上（界面"通知监听"那一行的状态来源）。 */
        @Volatile
        var isConnected: Boolean = false
            private set
    }

    override fun onListenerConnected() {
        isConnected = true
        Log.i(TAG, "通知监听已连接")
    }

    override fun onListenerDisconnected() {
        isConnected = false
    }

    override fun onDestroy() {
        isConnected = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val extras = n.notification?.extras ?: return
        val flags = n.notification.flags
        if (flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.isOngoing) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val ctx = applicationContext
        val appName = runCatching {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString()
        }.getOrDefault(n.packageName)

        runCatching { HookEngine.onNotification(ctx, n.packageName, appName, title, text) }
            .onFailure { Log.w(TAG, "处理通知失败：${it.message}") }
    }
}

/**
 * 短信监听。
 *
 * `SMS_RECEIVED` 是**有序广播**，系统会按优先级依次投递，任何应用都无法真正"拦截"
 * （除非是默认短信应用）。这里只读不写、不 abort，不干扰系统短信应用。
 *
 * 需要 `RECEIVE_SMS` 运行时权限（清单已声明，这里在收到时判空降级）。
 */
class HookSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val ctx = context.applicationContext
        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }
            .getOrNull() ?: return
        if (messages.isEmpty()) return

        // 长短信会被拆成多条，这里按发件人合并（同一广播里的分段属于同一条）
        val from = messages.firstOrNull()?.originatingAddress.orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }.trim()
        if (body.isBlank()) return

        runCatching { HookEngine.onSms(ctx, from, body) }
            .onFailure { Log.w("SeltranHookSms", "处理短信失败：${it.message}") }
    }
}

/**
 * 设备状态广播（静态注册：开机、屏幕、解锁）。
 *
 * 电量没有放这里：`ACTION_BATTERY_CHANGED` **不能静态注册**（系统只允许
 * `registerReceiver` 动态收），放在 [HookRuntimeReceiver]。
 */
class HookDeviceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val ctx = context.applicationContext
        val action = intent?.action ?: return
        runCatching { HookEngine.ensure(ctx) }
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // 开机后把位置监听、网络监听、时间 ticker 全部重新挂上
                runCatching { HookEngine.init(ctx) }
            }
            Intent.ACTION_SCREEN_ON -> HookEngine.onScreen(ctx, true)
            Intent.ACTION_SCREEN_OFF -> HookEngine.onScreen(ctx, false)
            Intent.ACTION_USER_PRESENT -> HookEngine.onUnlock(ctx)
        }
    }
}

/**
 * 电量 / 充电状态（动态注册，由 [HookEngine.init] 挂上）。
 *
 * `ACTION_BATTERY_CHANGED` 每次电量变化 1% 就发一次广播，所以这里只把
 * "电量 + 是否充电"交给 [HookEngine.onBattery]，由规则里的阈值判断决定要不要触发。
 */
class HookRuntimeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val ctx = context.applicationContext
        when (intent?.action) {
            Intent.ACTION_BATTERY_CHANGED -> {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                if (level < 0) return
                val pct = (level * 100 / scale).coerceIn(0, 100)
                runCatching { HookEngine.onBattery(ctx, pct, charging) }
            }
            Intent.ACTION_POWER_CONNECTED -> HookEngine.onPower(ctx, true)
            Intent.ACTION_POWER_DISCONNECTED -> HookEngine.onPower(ctx, false)
        }
    }
}

/**
 * 动态注册屏幕 / 解锁广播。
 *
 * 🔴 为什么不能只靠清单里的静态注册：`ACTION_SCREEN_ON` / `ACTION_SCREEN_OFF` /
 *    `ACTION_USER_PRESENT` 在 Android 8+ 的隐式广播限制里，清单注册**收不到**。
 *    必须在进程内 registerReceiver 才有效。静态注册那一份保留给部分 ROM 的兼容，
 *    真正的通路是这里。
 */
internal fun registerScreenReceiver(ctx: Context) {
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_USER_PRESENT)
    }
    val receiver = HookDeviceReceiver()
    runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(receiver, filter)
        }
    }.onFailure { Log.w("SeltranHooks", "屏幕广播注册失败：${it.message}") }
}

/** 动态注册电量广播（幂等由调用方保证：HookEngine.init 只跑一次）。 */
internal fun registerBatteryReceiver(ctx: Context) {
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_BATTERY_CHANGED)
        addAction(Intent.ACTION_POWER_CONNECTED)
        addAction(Intent.ACTION_POWER_DISCONNECTED)
    }
    val receiver = HookRuntimeReceiver()
    runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(receiver, filter)
        }
    }.onFailure { Log.w("SeltranHooks", "电量广播注册失败：${it.message}") }
}
