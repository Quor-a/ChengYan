/*
 * 提醒三权限：体检 + 用本应用自带的特权 shell 直接开好。
 *
 * ## 为什么需要这个文件（「系统弹窗提醒仍然不行」的真因）
 *
 * 提醒能不能看得见，由**三个互相独立**的系统开关决定，少一个就是「什么都没发生」：
 *
 * | 开关 | 卡住后的表现 | 系统给不给 |
 * |------|--------------|------------|
 * | POST_NOTIFICATIONS（Android 13+ 运行时权限） | notify 连通知都发不出去 | 首次启动弹框，拒了就永久静默 |
 * | SYSTEM_ALERT_WINDOW（显示在其他应用上层） | 悬浮窗卡片挂不上，弹不出来 | 特殊权限，必须用户去设置页手动点开 |
 * | USE_FULL_SCREEN_INTENT（Android 14+ 全屏提醒） | 息屏时不弹全屏页，只留通知栏 | 14 起默认拒绝，藏在「特殊权限 › 全屏通知」里 |
 *
 * 三个都是「用户不去设置里翻三层菜单就开不了」的东西。结果就是 AI 明明调了 notify、
 * 返回值也写着「已发出」，用户却什么都没看到 —— 这不是工具写错，是权限根本没给。
 *
 * 本应用手里有别的 App 没有的东西：**shell 通道**（Shizuku / 无线调试 / USB / root）。
 * 有它就能把这三枚权限用命令行直接开好，用户不用去设置里翻：
 *
 *   pm grant <pkg> android.permission.POST_NOTIFICATIONS
 *   appops set <pkg> POST_NOTIFICATION allow
 *   appops set <pkg> SYSTEM_ALERT_WINDOW allow
 *   appops set <pkg> USE_FULL_SCREEN_INTENT allow
 *
 * ## 顺带解决的一件事：后台启动 Activity
 *
 * Android 10 起禁止后台应用拉起 Activity，但**持有 SYSTEM_ALERT_WINDOW 的应用是豁免的**。
 * 所以把悬浮窗权限开好之后，息屏提醒还能再走一条「直接 startActivity 拉起全屏页」的兜底通道 ——
 * 不完全依赖 setFullScreenIntent（那条在国产 ROM 上经常被吞）。
 *
 * ## 诚实原则
 *
 * 每条命令执行完都**立刻用系统 API 复查**，复查不过就如实返回「没开成」，
 * 绝不因为命令 exit 0 就宣称已开启。有些 ROM 会拦 appops，命令不报错但也不生效。
 */
package com.seltran.net

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

object NotifyPermission {

    /** 三枚决定「提醒能不能被看见」的开关。 */
    enum class Key { NOTIFICATION, OVERLAY, FULLSCREEN }

    data class Item(
        val key: Key,
        val label: String,
        val ok: Boolean,
        /** 没开时给用户看的一句话（去哪儿开）。 */
        val how: String,
        /** 是否可以用特权 shell 自动开（通知/悬浮窗/全屏三者都能）。 */
        val grantable: Boolean = true,
    )

    /** 自动授予的整体结果。 */
    data class Result(
        val allOk: Boolean,
        val message: String,
        /** 逐条命令的执行记录，排查用。 */
        val log: String,
        val missing: List<Item>,
    )

    // ─────────────── 单项判定 ───────────────

    /**
     * 通知：运行时权限 + 应用级通知总开关，两个都过才算通。
     *
     * Android 13 之前没有 POST_NOTIFICATIONS，只有「通知总开关」；13 起两者都要。
     * 只查 checkSelfPermission 是不够的 —— 用户可以在系统里单独把本应用通知关掉。
     */
    fun hasNotification(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return true
        return runCatching { nm.areNotificationsEnabled() }.getOrDefault(true)
    }

    /** 悬浮窗：特殊权限（appop），只能用 Settings.canDrawOverlays 判。 */
    fun hasOverlay(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    /**
     * 全屏提醒。
     *
     * Android 14（API 34）起 `USE_FULL_SCREEN_INTENT` 对普通应用默认**不授予**，
     * 必须查 `NotificationManager.canUseFullScreenIntent()`；低版本只要清单声明了就等于有。
     */
    fun hasFullScreen(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { nm.canUseFullScreenIntent() }.getOrDefault(false)
    }

    fun status(ctx: Context): List<Item> = listOf(
        Item(
            Key.NOTIFICATION, "通知权限",
            hasNotification(ctx),
            "设置 › 应用 › Seltran › 通知",
        ),
        Item(
            Key.OVERLAY, "系统弹窗（显示在其他应用上层）",
            hasOverlay(ctx),
            "设置 › 应用 › Seltran › 显示在其他应用上层",
        ),
        Item(
            Key.FULLSCREEN, "全屏提醒（息屏盖锁屏）",
            hasFullScreen(ctx),
            if (Build.VERSION.SDK_INT >= 34)
                "设置 › 应用 › 特殊权限 › 全屏通知"
            else
                "系统版本无需单独开",
            grantable = true,
        ),
    )

    fun missing(ctx: Context): List<Item> = status(ctx).filter { !it.ok }

    /** 一行摘要，给权限页与工具回话直接用。 */
    fun summary(ctx: Context): String = status(ctx).joinToString("\n") { i ->
        (if (i.ok) "✔ " else "✘ ") + i.label + if (i.ok) "" else "  → " + i.how
    }

    // ─────────────── 自动授予 ───────────────

    /**
     * 缺什么补什么。**已经齐了就直接返回**，不跑 shell（避免每次提醒都白跑一次命令）。
     *
     * 阻塞执行（内部走 PrivilegedShell 的阻塞通道），调用方应在后台线程。
     */
    fun ensure(ctx: Context, timeoutMs: Long = 15_000): Result {
        val before = missing(ctx)
        if (before.isEmpty()) {
            return Result(true, "三枚权限都已就位", "", emptyList())
        }
        if (!PrivilegedShell.canExec()) {
            return Result(
                false,
                "缺 ${before.size} 枚权限，且当前没有可用的特权通道，无法自动开启。\n" +
                    summary(ctx),
                "",
                before,
            )
        }

        val pkg = ctx.packageName
        // 顺序有意义：先把通知开好，再开悬浮窗（悬浮窗那条也顺带豁免了后台启动 Activity）。
        val cmds = buildList {
            add("pm grant $pkg android.permission.POST_NOTIFICATIONS")
            add("appops set $pkg POST_NOTIFICATION allow")
            add("appops set $pkg SYSTEM_ALERT_WINDOW allow")
            if (Build.VERSION.SDK_INT >= 34) {
                add("appops set $pkg USE_FULL_SCREEN_INTENT allow")
                add("pm grant $pkg android.permission.USE_FULL_SCREEN_INTENT")
            }
        }

        val log = StringBuilder()
        for (c in cmds) {
            val out = runCatching { PrivilegedShell.execTagged(c, timeoutMs) }
                .getOrElse {
                    PrivilegedShell.ExecOut(
                        ok = false, via = null, text = "",
                        errors = listOf(it.message ?: "执行异常"),
                    )
                }
            log.append(if (out.ok) "✔ " else "✘ ").append(c)
            if (!out.ok) {
                out.errors.firstOrNull()?.let { log.append("  ← ").append(it) }
            } else if (out.text.isNotBlank()) {
                // pm grant / appops 正常时无输出；有输出通常是被 ROM 拒绝的原因说明
                log.append("  ← ").append(out.text.trim().take(160))
            }
            log.append('\n')
        }

        // 🔴 命令 exit 0 不等于生效：部分 ROM 会拦 appops。必须回头用系统 API 复查。
        val after = missing(ctx)
        val msg = if (after.isEmpty()) {
            "三枚权限已全部开好（经特权通道自动授予）"
        } else {
            "自动开启后仍缺：" + after.joinToString("、") { it.label } +
                "\n请手动开：" + after.joinToString("\n") { "· " + it.label + " → " + it.how }
        }
        return Result(after.isEmpty(), msg, log.toString().trimEnd(), after)
    }

    // ─────────────── 跳设置（拿不到 shell 时的兜底） ───────────────

    /** 悬浮窗设置页。 */
    fun openOverlaySettings(ctx: Context) {
        go(ctx, Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
    }

    /** 全屏通知（全屏提醒）设置页；Android 14 起才有独立页面。 */
    fun openFullScreenSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 34) {
            go(ctx, Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
        } else {
            openAppNotificationSettings(ctx)
        }
    }

    fun openAppNotificationSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            go(ctx, Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        } else {
            openAppDetail(ctx)
        }
    }

    fun openAppDetail(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", ctx.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 按 key 跳到对应的系统页面（权限页每一行「去开启」都走它）。 */
    fun openSettingsFor(ctx: Context, key: Key) {
        when (key) {
            Key.NOTIFICATION -> openAppNotificationSettings(ctx)
            Key.OVERLAY -> openOverlaySettings(ctx)
            Key.FULLSCREEN -> openFullScreenSettings(ctx)
        }
    }

    private fun go(ctx: Context, action: String) {
        runCatching {
            ctx.startActivity(
                Intent(action, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { openAppDetail(ctx) }
    }
}
