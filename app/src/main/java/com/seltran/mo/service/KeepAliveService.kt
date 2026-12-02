package com.seltran.mo.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * 保活前台服务（息屏执行的基础）：
 * START_STICKY + 常驻通知 + PARTIAL_WAKE_LOCK——AI 长任务（Agent 多轮/虚拟屏操作）在
 * 息屏、切后台、省电策略下仍持续执行。通知通道 HIGH（弹窗+通知栏），息屏提醒走
 * FULL_SCREEN_INTENT 由 AskUser/任务完成触发。
 */
class KeepAliveService : Service() {

    companion object {
        const val CH_ID = "seltran_keepalive"
        const val CH_ALERT_ID = "seltran_alert"
        private const val NOTIF_ID = 1001
        private var wakeLock: PowerManager.WakeLock? = null
        private var running = false

        fun start(ctx: Context) {
            if (running) return
            running = true
            ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java))
        }

        fun stop(ctx: Context) {
            running = false
            ctx.stopService(Intent(ctx, KeepAliveService::class.java))
        }

        /** 通知渠道注册（应用启动即建）。 */
        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(
                CH_ID, "Seltran mo后台任务", NotificationManager.IMPORTANCE_LOW).apply {
                description = "AI 任务后台执行状态"
                setShowBadge(false)
            })
            nm.createNotificationChannel(NotificationChannel(
                CH_ALERT_ID, "Seltran mo任务提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "AI 需要你确认或任务完成时的提醒（弹窗/息屏亮屏）"
                setAllowBubbles(true)
            })
        }

        /** 息屏/后台提醒：优先 FULL_SCREEN_INTENT（亮屏+弹出），回落通知。 */
        fun alert(ctx: Context, title: String, text: String) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val pi = PendingIntent.getActivity(ctx, 11, launch ?: Intent(), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(ctx, CH_ALERT_ID)
                .setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(ctx.applicationInfo.icon)
                .setContentIntent(pi)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(true)
            if (Build.VERSION.SDK_INT >= 29) n.setFullScreenIntent(pi, true)
            runCatching { nm.notify(2001, n.build()) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        val n: Notification = Notification.Builder(this, CH_ID)
            .setContentTitle("Seltran mo · AI 后台执行中")
            .setContentText("息屏/后台时 AI 任务持续运行")
            .setSmallIcon(applicationInfo.icon)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, n)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "seltran:keepalive").apply {
            setReferenceCounted(false)
            acquire(8 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        wakeLock?.release(); wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
