package com.seltranbox.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LifecycleService
import com.seltranbox.core.model.RunState
import com.seltranbox.runtime.ScriptRuntime
import java.util.concurrent.ConcurrentHashMap

/**
 * 前台服务：持有 Execution 表、总超时看门狗、日志与调度入口。
 * 通知常驻且带「停止」动作，符合 Android 对长时间运行服务的要求。
 */
class ScriptHostService : LifecycleService() {

    data class Execution(
        val runId: String,
        val runtime: ScriptRuntime,
        val thread: Thread,
        val startedAt: Long = System.currentTimeMillis(),
        var state: RunState = RunState.RUNNING,
    )

    private val executions = ConcurrentHashMap<String, Execution>()
    private val handler = Handler(Looper.getMainLooper())
    private val watchdogs = ConcurrentHashMap<String, Runnable>()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("空闲"))
    }

    fun start(runtime: ScriptRuntime, body: () -> Unit): String {
        val runId = runtime.executionId
        val t = Thread({
            try {
                runtime.init()
                body()
                mark(runId, if (runtime.isInterrupted()) RunState.STOPPED else RunState.EXITED)
            } catch (e: ScriptRuntime.ScriptInterruptedException) {
                mark(runId, RunState.STOPPED)
            } catch (e: Throwable) {
                mark(runId, RunState.FAILED)
            } finally {
                runtime.onExit()
            }
        }, "seltran-$runId")
        executions[runId] = Execution(runId, runtime, t)
        runtime.limits.let { l ->
            val wd = Runnable { stop(runId, reason = "timeout") }
            watchdogs[runId] = wd
            handler.postDelayed(wd, l.timeoutMs)
        }
        t.start()
        updateNotification("正在运行 ${executions.size} 个脚本")
        return runId
    }

    /** 统一停止契约：中断 → 清定时器 → 关浮窗 → 释放通道 → onStop 钩子（限时）→ 写终态。 */
    fun stop(runId: String, reason: String = "user"): Boolean {
        val e = executions[runId] ?: return false
        watchdogs.remove(runId)?.let { handler.removeCallbacks(it) }
        e.state = RunState.STOPPING
        e.runtime.interrupt()
        // onStop 钩子在 ScriptThread 内限时执行，超时由看门狗强杀线程
        handler.postDelayed({
            if (e.thread.isAlive) e.thread.interrupt()
            e.runtime.onExit()
            mark(runId, RunState.STOPPED, reason)
        }, 3000)
        return true
    }

    private fun mark(runId: String, state: RunState, reason: String = "") {
        executions[runId]?.state = state
        executions.remove(runId)
        watchdogs.remove(runId)?.let { handler.removeCallbacks(it) }
        updateNotification("正在运行 ${executions.size} 个脚本")
        // TODO: 写 lifecycle 审计日志（runId / state / duration / apiCalls / reason）
    }

    fun list() = executions.values.map { it.runId to it.state.name }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "脚本运行", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, ScriptHostService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SeltranBox 脚本匣")
            .setContentText(text)
            .addAction(Notification.Action.Builder(null, "全部停止", stop).build())
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALL) executions.keys.toList().forEach { stop(it) }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        executions.keys.toList().forEach { stop(it) }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "seltranbox_runtime"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP_ALL = "com.seltranbox.action.STOP_ALL"
    }
}
