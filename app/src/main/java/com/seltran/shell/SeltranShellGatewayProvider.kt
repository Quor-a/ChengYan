/*
 * SeltranShell 的对外入口 —— 由自定义权限 `com.seltran.permission.SHELL` /
 * `SHELL_EXEC` 守护（protectionLevel = signature|development）。
 *
 * ## 为什么用 ContentProvider 而不是 Service
 *
 * 对外服务只需要「一问一答」，不需要长连接/回调：
 *
 *   · Service 要 bind，调用方得持有 IBinder、处理连接生命周期与死亡重连；
 *   · ContentProvider 的 `call()` 本身就是一次同步 IPC，AMS 侧只看得到
 *     `android:permission` 与 caller uid，**权限检查发生在 IPC 入口**，
 *     连 provider 实例都拿不到就已被拒 —— 正好是我们要的语义；
 *   · 同一份代码还能被 adb 直接验：
 *       adb shell content call --uri content://com.seltran.shell.gateway --method ping
 *     没权限时系统会当场抛 SecurityException，一眼能看出「权限生效了」。
 *
 * ## 两道闸
 *
 * 第一道（AMS）：manifest `<provider android:permission="com.seltran.permission.SHELL">`。
 * 第二道（这里）：按方法再 checkCallingPermission —— 组件级只挂了 SHELL 一枚，
 * 而 `exec` 是高危的，必须额外要求 `SHELL_EXEC`。
 *
 * 本包自己调用时两道闸都免检（同 uid），所以 App 内部不需要绕路。
 */
package com.seltran.shell

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import com.seltran.net.PrivilegedShell

class SeltranShellGatewayProvider : ContentProvider() {

    companion object {
        private const val TAG = "SeltranShellGateway"

        /** 单条命令上限：够长（一行 appops/grant 也就几十字节），又不至于被当文件头灌进来。 */
        private const val MAX_CMD_BYTES = 8 * 1024

        private const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val MIN_TIMEOUT_MS = 1_000L

        /** 与引擎的最重档（90s）对齐，留 30s 余量：调用方不会比引擎先放弃。 */
        private const val MAX_TIMEOUT_MS = 120_000L
    }

    /**
     * 只做 attach，**绝不在这里做初始化**。
     *
     * ContentProvider 的 onCreate 早于 Application.onCreate，此时
     * `SeltranApp.instance` 还没赋值；任何碰 PrivilegedShell 的代码都会
     * `lateinit property instance has not been initialized` 冷启崩溃。
     */
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: throw IllegalStateException("provider 未 attach")
        val uid = Binder.getCallingUid()
        val caller = callerLabel(ctx, uid)
        Log.i(TAG, "call method=$method caller=$caller uid=$uid")

        return when (method) {
            ShellPermission.METHOD_PING -> {
                gate(ctx, ShellPermission.SHELL)
                Bundle().apply {
                    putInt("version", ShellPermission.GATEWAY_VERSION)
                    putString("package", ctx.packageName)
                    putString("authority", ShellPermission.authority(ctx))
                    putString("caller", caller)
                    putInt("callerUid", uid)
                }
            }

            ShellPermission.METHOD_STATUS -> {
                gate(ctx, ShellPermission.SHELL)
                status(ctx, uid, caller)
            }

            ShellPermission.METHOD_EXEC -> {
                gate(ctx, ShellPermission.SHELL_EXEC)
                exec(arg, extras, caller, uid)
            }

            else -> throw SecurityException(
                "未知方法 $method。可用：${ShellPermission.METHOD_PING} / " +
                    "${ShellPermission.METHOD_STATUS} / ${ShellPermission.METHOD_EXEC}"
            )
        }
    }

    // ═══════════════════ 实现 ═══════════════════

    private fun status(ctx: Context, uid: Int, caller: String): Bundle = Bundle().apply {
        putInt("version", ShellPermission.GATEWAY_VERSION)
        putString("package", ctx.packageName)
        putString("authority", ShellPermission.authority(ctx))
        putInt("callerUid", uid)
        putString("caller", caller)
        putString("channels", runCatching { PrivilegedShell.describe() }.getOrDefault("探测失败"))
        putBoolean("canExec", runCatching { PrivilegedShell.canExec() }.getOrDefault(false))
        putString("permissions", ShellPermission.describe(ctx))
    }

    private fun exec(arg: String?, extras: Bundle?, caller: String, uid: Int): Bundle {
        val raw = (arg ?: extras?.getString("cmd")).orEmpty().trim()
        if (raw.isEmpty()) {
            throw IllegalArgumentException("缺少命令：call(\"exec\", \"id\", null) 或 extras.putString(\"cmd\", \"id\")")
        }
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_CMD_BYTES) {
            throw IllegalArgumentException("命令过长（上限 $MAX_CMD_BYTES 字节）")
        }
        val timeout = (extras?.getLong("timeoutMs") ?: DEFAULT_TIMEOUT_MS)
            .coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)

        Log.i(TAG, "exec caller=$caller uid=$uid timeout=$timeout cmd=${raw.take(200)}")
        val r = PrivilegedShell.execTagged(raw, timeout)
        return Bundle().apply {
            putBoolean("ok", r.ok)
            // 空字符串 = 所有通道都没跑成，错误明细在 errors 里。
            putString("via", r.via?.short ?: "")
            putString("output", r.text)
            putStringArray("errors", r.errors.toTypedArray())
            putLong("timeoutMs", timeout)
        }
    }

    /** 第二道闸：与 manifest 的组件级权限互补，细化到具体能力。 */
    private fun gate(ctx: Context, perm: String) {
        if (ctx.checkCallingPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException(
                "调用方缺少自定义权限 $perm（protectionLevel=signature|development）。" +
                    "同签名安装即自动授予，否则需 adb shell pm grant <包名> $perm"
            )
        }
    }

    private fun callerLabel(ctx: Context, uid: Int): String = runCatching {
        val pkgs = ctx.packageManager.getPackagesForUid(uid)
        if (pkgs.isNullOrEmpty()) "uid=$uid"
        else "uid=$uid/" + pkgs.joinToString(",")
    }.getOrDefault("uid=$uid")

    // ═══════════════════ 数据面一律不提供 ═══════════════════
    // provider 只是把 call() 当 IPC 用；一旦让它承载表数据，将来任何一次
    // 「顺手 query 一下」都会绕过 grantUriPermissions 的审查。这里全部显式拒绝。

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw SecurityException("SeltranShell gateway 不提供 query，请用 call()")

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw SecurityException("SeltranShell gateway 不提供 insert")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("SeltranShell gateway 不提供 delete")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw SecurityException("SeltranShell gateway 不提供 update")
}
