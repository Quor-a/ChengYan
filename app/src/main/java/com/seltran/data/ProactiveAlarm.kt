package com.seltran.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 主动发言的**兜底闹钟**。
 *
 * ## 为什么已经有心跳协程，还需要闹钟
 * [Proactive.start] 的心跳挂在进程内的一个 CoroutineScope 上。进程被系统回收
 * （国产 ROM 的清理、内存压力、用户一键清理）之后：
 *  · `START_STICKY` 只保证**服务**会被重建，不保证重建时机，也不保证 Application
 *    里的协程还在（进程是新的，`started` 会重置，但服务若是被 kill 后由系统
 *    "粘"回来，Application.onCreate 也会重跑 —— 这条路径通常没问题）；
 *  · 真正的问题是"服务没被粘回来"：部分 ROM 直接冻结应用，直到有广播/闹钟把它叫醒。
 *
 * 所以这里再加一条**系统级**的唤醒：每 15 分钟一次 `setAndAllowWhileIdle`。
 * 用非精确闹钟而不是 `setExactAndAllowWhileIdle`：后者要精确闹钟权限，
 * 且被系统限制为每 9 分钟一次、Doze 下每天有配额；主动发言不需要秒级精度。
 *
 * 15 分钟这个间隔也是 Android 对 `setAndAllowWhileIdle` 的事实下限（Doze 下
 * 同一应用两次唤醒至少间隔 9 分钟，取 15 分钟留余量）。
 */
object ProactiveAlarm {

    const val ACTION_TICK = "com.seltran.action.PROACTIVE_TICK"
    private const val REQ = 0x5E17
    private const val INTERVAL_MS = 15 * 60_000L

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(ctx)
        val at = System.currentTimeMillis() + INTERVAL_MS
        runCatching {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }.onFailure { Log.w("SeltranProactive", "闹钟排程失败：${it.message}") }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pending(ctx)) }
    }

    private fun pending(ctx: Context): PendingIntent {
        val i = Intent(ctx, ProactiveAlarmReceiver::class.java).setAction(ACTION_TICK)
        return PendingIntent.getBroadcast(
            ctx, REQ, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * 闹钟回调：把进程叫醒 → 跑一次判定 → 排下一班。
 *
 * 🔴 必须 `goAsync()`：`onReceive` 返回后系统随时可能回收进程，而 speak() 是一次
 *    网络请求（最长 75 秒）。不 goAsync 的话广播返回完进程就没了，请求发不出去。
 */
class ProactiveAlarmReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ProactiveAlarm.ACTION_TICK) return
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                // 闹钟是"最后的保险"：即使总开关是关的，也先把心跳重新挂起来，
                // 用户下次打开开关时不必等进程重启。
                Proactive.start(app)
                Proactive.tickFromAlarm(app)
            } catch (t: Throwable) {
                Log.w("SeltranProactive", "闹钟判定异常：${t.message}")
            } finally {
                ProactiveAlarm.schedule(app)
                runCatching { pending.finish() }
            }
        }
    }
}
