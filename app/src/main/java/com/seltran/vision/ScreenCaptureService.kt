package com.seltran.vision

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat

/**
 * 屏幕捕获（MediaProjection）前台服务。
 *
 * ## 为什么整条链路必须搬进服务
 *
 * Android 14（API 34）起两条硬红线，踩任意一条就抓不到图：
 * 1. 调 `MediaProjectionManager.getMediaProjection()` 之前，**必须**有一个
 *    `mediaProjection` 类型的前台服务正在运行，否则抛
 *    `SecurityException: Media projections require a foreground service of type
 *    FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`。
 * 2. 该前台服务**一停，投影立刻作废**。所以这里注入完成后**不** stopSelf
 *    （旧写法注入完就退出，在 Android 14 上表现为"授权了、通知一闪、然后截图永远失败"）。
 *    用户想看屏就一直挂着一个低优先级常驻通知 —— 这本身也是应该让用户看见的：
 *    屏幕正在被读取。
 *
 * 通知上带「停止」动作：点了就释放投影并停服务，用户随时能单方面收回。
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // 必须在任何 getMediaProjection 之前把自身置为 mediaProjection 前台服务，
        // 且要在 5 秒内完成，否则系统直接杀进程。
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
        }.onFailure { e ->
            toast("屏幕捕获服务启动失败：${e.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { ScreenCaptureController.shared(this).release() }
            stopSelf()
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            toast("已取消屏幕捕获授权")
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            // 此刻本服务已是 mediaProjection 前台服务，调用合规
            val mp = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("系统返回了空的 MediaProjection")
            val ok = ScreenCaptureController.shared(this).attachAndStart(mp)
            if (ok) toast("屏幕捕获已开启，AI 现在能看到屏幕画面")
            else {
                toast(
                    "屏幕捕获开启失败：" +
                        ScreenCaptureController.shared(this).lastError.ifBlank { "未知原因" }
                )
                stopSelf()
            }
        }.onFailure { e ->
            toast("屏幕捕获启动失败：${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // 服务被系统或因任何原因销毁 → 投影必然已作废，同步把控制器状态改对，
        // 免得下次工具调用还以为"在抓帧"（用户看到的就是"截图永远返回旧图/失败"）。
        runCatching {
            ScreenCaptureController.sharedOrNull()?.let {
                if (it.isRunning) it.stop()
            }
        }
        super.onDestroy()
    }

    private fun toast(msg: String) {
        mainHandler.post {
            runCatching { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun buildNotification(): android.app.Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "屏幕捕获", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "AI 读取屏幕画面时显示；点「停止」可随时收回"
                        setShowBadge(false)
                    }
                )
            }
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.seltran.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("屏幕捕获进行中")
            .setContentText("AI 可读取当前屏幕画面；点「停止」立刻关闭")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        /** 系统授权回调的 resultCode。 */
        const val EXTRA_RESULT_CODE = "extra_result_code"

        /** 系统授权回调的 data Intent（含投影 token）。 */
        const val EXTRA_DATA = "extra_data"

        const val ACTION_STOP = "com.seltran.vision.STOP"

        private const val NOTIF_ID = 8902
        private const val CHANNEL_ID = "seltran_screen_capture"

        /** 授权成功后由 [ScreenCaptureHost] 拉起本服务。 */
        fun start(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            runCatching { androidx.core.content.ContextCompat.startForegroundService(context, i) }
        }

        /** 释放投影并停服务（用户点通知「停止」或 App 主动关闭时）。 */
        fun stop(context: Context) {
            runCatching { ScreenCaptureController.shared(context).release() }
            runCatching {
                context.startService(
                    Intent(context, ScreenCaptureService::class.java).setAction(ACTION_STOP)
                )
            }
        }
    }
}
