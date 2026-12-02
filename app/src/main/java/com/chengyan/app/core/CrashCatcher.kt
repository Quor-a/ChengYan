package com.chengyan.app.core

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃落盘。
 *
 * 为什么需要它：冷启动闪退时 logcat 拿不到（用户不会 adb），
 * 「分享诊断包」入口又在启动失败页之后才可能被看到——
 * 于是每一轮都只能靠猜，猜错一次就浪费用户一次安装。
 *
 * 这里把未捕获异常写成文件，位置两处（都要）：
 *  - `Android/data/com.chengyan.app/files/last_crash.txt`（文件管理器/USB 可直接取）
 *  - `filesDir/crash/last_crash.txt`（内部，供 App 自己下次启动时读出来展示）
 *
 * 同时照常交给系统默认 handler，所以「应用已停止」的行为不变。
 */
object CrashCatcher {

    const val FILE_NAME = "last_crash.txt"
    private const val TAG = "CHENGYAN_CRASH"

    /** 安装在最前：必须在任何业务代码之前，否则业务初始化崩了就抓不到。 */
    fun install(context: Context) {
        val app = context.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            prev?.uncaughtException(thread, error)
        }
    }

    private fun dirs(ctx: Context): List<File> = listOfNotNull(
        ctx.getExternalFilesDir(null),
        File(ctx.filesDir, "crash"),
    )

    private fun write(ctx: Context, thread: Thread, error: Throwable) {
        val sw = StringWriter()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        sw.appendLine("time   : $stamp")
        sw.appendLine("thread : ${thread.name}")
        sw.appendLine("device : ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / API ${android.os.Build.VERSION.SDK_INT}")
        sw.appendLine("abi    : ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
        sw.appendLine("app    : ${appVersion(ctx)}")
        sw.appendLine("────────────")
        error.printStackTrace(PrintWriter(sw))
        // 异常链里的 cause 有时被吃掉，单独再打一遍
        var c: Throwable? = error.cause
        var depth = 0
        while (c != null && depth < 5) {
            sw.appendLine("──────────── cause ${depth + 1}")
            c.printStackTrace(PrintWriter(sw))
            c = c.cause
            depth++
        }
        val text = sw.toString()
        android.util.Log.e(TAG, text)
        dirs(ctx).forEach { dir ->
            runCatching {
                dir.mkdirs()
                File(dir, FILE_NAME).writeText(text)
            }
        }
    }

    /** 上次启动是否崩过；崩过就把内容返回给界面展示。 */
    fun readLast(ctx: Context): String? {
        for (dir in dirs(ctx)) {
            val f = File(dir, FILE_NAME)
            if (f.exists() && f.length() > 0) {
                return runCatching { f.readText() }.getOrNull()
            }
        }
        return null
    }

    fun clear(ctx: Context) {
        dirs(ctx).forEach { runCatching { File(it, FILE_NAME).delete() } }
    }

    /** 给用户看的路径，方便他自己去取文件。 */
    fun hintPath(ctx: Context): String =
        (ctx.getExternalFilesDir(null) ?: ctx.filesDir).absolutePath + "/" + FILE_NAME

    private fun appVersion(ctx: Context): String = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${pi.versionName} (${pi.longVersionCode})"
    }.getOrDefault("unknown")
}
