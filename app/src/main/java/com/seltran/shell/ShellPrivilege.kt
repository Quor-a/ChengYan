package com.seltran.shell

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Process
import com.seltran.net.PrivilegedShell

/**
 * SeltranShell 的**提权接线层**。
 *
 * ## 为什么需要它
 *
 * 移植进来的 [com.seltran.shell.kit.engine.Shell] 全部在**本 App 的进程里**直接调 Binder，
 * 身份就是应用自己的 uid。这带来两个天花板：
 *
 *  1. **signature / privileged 级权限拿不到**（DUMP、WRITE_SECURE_SETTINGS、READ_LOGS…），
 *     `dumpsys` / `settings put` / `logcat` 这类命令会返回 `SecurityException`；
 *  2. **需要 shell(2000) 或 root(0) 身份的操作做不了**（读别的应用私有目录、
 *     `pm grant`、`am force-stop` 别人的进程、`input` 注入也常被 uid 拦）。
 *
 * 工程里早就有四条现成的提权通道（[PrivilegedShell] 是它们的唯一收口）：
 * 常驻特权服务 / Shizuku / Root / 无线调试 ADB / USB ADB。
 * 这个类的职责只有一件：**把 SeltranShell 接到那四条通道上**，不新造授权体系。
 *
 * ## 三层权限，别混
 *
 * | 层 | 是什么 | 谁能给 |
 * |---|---|---|
 * | ① 自身 uid | 进程内直调（不需要任何通道） | 安装即得，部分 signature 权限必然被拒 |
 * | ② 宿主权限 | 宿主 App 声明了的 signature\|development 权限（DUMP / WRITE_SECURE_SETTINGS / READ_LOGS）+ appops（用量统计 / 全盘存储）| 通道里的 `pm grant` / `appops set` |
 * | ③ 通道身份 | 命令以 shell(2000) 或 root(0) 身份执行 | [PrivilegedShell] 的任一通道 |
 *
 * [grantHost] 解决 ②，[exec] 解决 ③。两者都不需要重启 App，也不改 Manifest
 * （Manifest 里已经声明好了，`pm grant` 只是把"有权用"变成"真的给了"）。
 *
 * 所有函数都是**阻塞**的（跨进程 IPC / su 探测 / 回环 connect），必须放工作线程。
 */
object ShellPrivilege {

    /** 一条提权通道的当前状态。 */
    data class Channel(
        val label: String,
        val short: String,
        val ready: Boolean,
        val detail: String,
    )

    /** 一次提权执行的结果。 */
    data class Exec(
        val ok: Boolean,
        /** 实际跑成这条命令的通道名（如「Shizuku」「Root」）；全失败为 null。 */
        val via: String,
        val output: String,
    )

    /** 宿主权限的一行状态。 */
    data class PermRow(
        /** 权限全名。 */
        val name: String,
        /** 短名（给 UI 用）。 */
        val short: String,
        val granted: Boolean,
        /** 补授方式：`pm grant` / `appops` / 交系统弹窗。 */
        val how: String,
        /** 人类可读的补充说明。 */
        val note: String = "",
    )

    /** 一次补授的结果。 */
    data class GrantResult(val name: String, val ok: Boolean, val detail: String)

    // ════════════════════════════════════════════════════════════════
    // 一、通道
    // ════════════════════════════════════════════════════════════════

    /** 五条通道的独立探测结果。任一条 ready 就够用（**不需要同时开**）。 */
    fun channels(): List<Channel> = runCatching {
        PrivilegedShell.statuses().map {
            Channel(it.kind.label, it.kind.short, it.ready, it.detail)
        }
    }.getOrElse { emptyList() }

    fun readyCount(): Int = channels().count { it.ready }

    fun hasAny(): Boolean = runCatching { PrivilegedShell.canExec() }.getOrDefault(false)

    /** 一行摘要，给界面/工具回显。 */
    fun describe(): String = runCatching { PrivilegedShell.describe() }.getOrDefault("无可用特权通道")

    /** 没有任何通道时给用户的指引（强调任选其一）。 */
    fun hint(): String = runCatching { PrivilegedShell.hint() }.getOrDefault(
        "没有任何 shell 级通道。以下任选一个即可：Shizuku 授权 / 无线调试 ADB 配对 / 已 root 设备。"
    )

    // ════════════════════════════════════════════════════════════════
    // 二、以通道身份执行命令
    // ════════════════════════════════════════════════════════════════

    /**
     * 以 shell(2000) / root(0) 身份执行一条真正的 shell 命令。
     *
     * 与进程内的 `settings` / `dumpsys` 命令是互补关系：
     *  - 进程内命令返回的是**系统对普通 uid 的真实响应**（权限边界一清二楚）；
     *  - 这条走通道，拿到的是**对 shell/root 的响应**（能做更多，但也就绕过了那道边界）。
     *
     * 失败时 [Exec.output] 里放的是"为什么全都没成"，不是空串 —— 上层要如实转述给用户。
     */
    fun exec(cmd: String, timeoutMs: Long = 30_000): Exec {
        val c = cmd.trim()
        if (c.isEmpty()) return Exec(false, "", "命令为空")
        if (!hasAny()) return Exec(false, "", hint())
        return runCatching {
            val r = PrivilegedShell.execTagged(c, timeoutMs)
            if (r.ok) {
                Exec(true, r.via?.short ?: "通道", r.text.ifBlank { "(无输出)" })
            } else {
                val why = if (r.errors.isEmpty()) "所有通道都没成功"
                else r.errors.joinToString("\n").take(600)
                Exec(false, "", why + "\n\n" + hint())
            }
        }.getOrElse { Exec(false, "", "${it.javaClass.simpleName}: ${it.message}") }
    }

    // ════════════════════════════════════════════════════════════════
    // 三、宿主权限（②层）
    // ════════════════════════════════════════════════════════════════

    /**
     * 能通过 `pm grant` 补授的权限。
     *
     * 判据是 protectionLevel 里带 `development`：
     * `signature|privileged|development` 这类**可以从 shell uid 用 pm grant 直接给**
     * （这就是经典的 `adb shell pm grant ... WRITE_SECURE_SETTINGS`）。
     * 纯 `signature` 的（INJECT_EVENTS / DEVICE_POWER / STATUSBAR_SERVICE ……）
     * `pm grant` 一定会报 "not a changeable permission type"，所以**不进这个表**，
     * 免得点了按钮看起来"在修"其实永远修不好。
     */
    private val PM_GRANTABLE = listOf(
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.DUMP",
        "android.permission.READ_LOGS",
    )

    /** 只能通过 appops 打开的（`pm grant` 会明确拒绝）。 */
    private val APPOPS_GRANTABLE = listOf(
        "GET_USAGE_STATS" to "android.permission.PACKAGE_USAGE_STATS",
        "MANAGE_EXTERNAL_STORAGE" to "android.permission.MANAGE_EXTERNAL_STORAGE",
    )

    /** 纯 signature 级、通道也补不了的（如实展示"这条路走不通"，不假装能修）。 */
    private val NOT_GRANTABLE = listOf(
        "android.permission.INJECT_EVENTS" to "input 注入（用 exec \"input ...\" 以 shell 身份跑）",
        "android.permission.DEVICE_POWER" to "电源键/睡眠（用 exec \"input keyevent 26\"）",
        "android.permission.STATUS_BAR_SERVICE" to "状态栏内部（普通 App 无解）",
        "android.permission.CHANGE_COMPONENT_ENABLED_STATE" to "启停组件（用 exec pm disable）",
    )

    /** 全部宿主权限的当前状态（含补不了的，让用户看到边界）。 */
    fun hostPermissions(ctx: Context): List<PermRow> {
        val rows = mutableListOf<PermRow>()

        PM_GRANTABLE.forEach { p ->
            rows += PermRow(
                name = p,
                short = p.substringAfterLast('.'),
                granted = granted(ctx, p),
                how = "pm grant",
                note = "signature|development，可由通道补授",
            )
        }
        APPOPS_GRANTABLE.forEach { (op, p) ->
            rows += PermRow(
                name = p,
                short = p.substringAfterLast('.'),
                granted = appopAllowed(ctx, op, p),
                how = "appops",
                note = "只能用 appops set $op allow 打开",
            )
        }
        NOT_GRANTABLE.forEach { (p, why) ->
            rows += PermRow(
                name = p,
                short = p.substringAfterLast('.'),
                granted = granted(ctx, p),
                how = "不可补授",
                note = why,
            )
        }
        return rows
    }

    /** 还没拿到的、**能补**的权限短名（UI 用来显示"还有 N 项可补"）。 */
    fun missingGrantable(ctx: Context): List<PermRow> =
        hostPermissions(ctx).filter { !it.granted && it.how != "不可补授" }

    /**
     * 一键补授宿主权限（经特权通道的 `pm grant` / `appops set`）。
     *
     * 每一条的结果都**逐条回传**，绝不"全部成功"糊过去：`pm grant` 对某些 ROM 上的
     * DUMP 会返回 SecurityException，那种情况必须让用户看到是哪一条没成。
     */
    fun grantHost(ctx: Context, only: List<String> = emptyList()): List<GrantResult> {
        val pkg = ctx.packageName
        if (!hasAny()) {
            val all = (PM_GRANTABLE + APPOPS_GRANTABLE.map { it.second }).filter {
                only.isEmpty() || it in only
            }
            return all.map { GrantResult(it.substringAfterLast('.'), false, "无可用特权通道：" + describe()) }
        }

        val out = mutableListOf<GrantResult>()

        PM_GRANTABLE.forEach { p ->
            if (only.isNotEmpty() && p !in only) return@forEach
            if (granted(ctx, p)) {
                out += GrantResult(p.substringAfterLast('.'), true, "此前已授予")
                return@forEach
            }
            val r = exec("pm grant $pkg $p", 15_000)
            val bad = !r.ok || looksError(r.output)
            out += GrantResult(
                p.substringAfterLast('.'),
                !bad,
                if (bad) r.output.take(200).ifBlank { "通道无输出但未生效" }
                else "已授予（经 ${r.via}）",
            )
        }

        APPOPS_GRANTABLE.forEach { (op, p) ->
            if (only.isNotEmpty() && p !in only) return@forEach
            if (appopAllowed(ctx, op, p)) {
                out += GrantResult(p.substringAfterLast('.'), true, "此前已开启")
                return@forEach
            }
            val r = exec("appops set $pkg $op allow", 15_000)
            val bad = !r.ok || looksError(r.output)
            out += GrantResult(
                p.substringAfterLast('.'),
                !bad,
                if (bad) r.output.take(200).ifBlank { "通道无输出但未生效" }
                else "已开启（经 ${r.via}）",
            )
        }
        return out
    }

    // ════════════════════════════════════════════════════════════════
    // 四、自身权限自检（①层）
    // ════════════════════════════════════════════════════════════════

    /** 自检的一行结果。 */
    data class Probe(val what: String, val ok: Boolean, val detail: String)

    /**
     * 用**进程内**通道跑几条典型的命令，如实报告哪一项被 uid 拦住。
     *
     * 这是「他本身权限」的直接答案：不看声明，只看系统实际给不给。
     * 三条分别对应三种典型结果，补授权限前后会明显变化，也就成了一个可验证的闭环：
     *  - `service list`   —— 不需要权限，用来证明**引擎本身是通的**（排除把"引擎坏了"误判成"权限不够"）；
     *  - `settings get`   —— 普通权限可读；读不到说明连基础 binder 通道都不通；
     *  - `dumpsys battery` —— 需要 `DUMP`（signature|development），`priv grant` 前必失败、之后应通过。
     *
     * 不拿 `settings put` 做探针：那会真的写进用户的 secure 设置表，为了自检污染系统状态不值。
     */
    fun selfCheck(): List<Probe> {
        val out = mutableListOf<Probe>()

        out += runCatching {
            val s = com.seltran.shell.kit.SeltranShellEngine.ensure()
                ?: return@runCatching Probe("引擎", false, com.seltran.shell.kit.SeltranShellEngine.lastInitError ?: "未知原因")
            val n = s.commands().size
            Probe("引擎", n > 0, "已注册 $n 条命令")
        }.getOrElse { Probe("引擎", false, "${it.javaClass.simpleName}: ${it.message}") }

        fun probe(what: String, cmd: String) {
            val r = com.seltran.shell.kit.SeltranShellEngine.runLine(cmd)
            val denied = r.output.contains("SecurityException", true) ||
                r.output.contains("permission denied", true) ||
                r.output.contains("neither user", true)
            // 🔴 「拿不到服务」不是权限问题，别混进 DUMP 判定里。
            //    实测：这条自检原本探的是 `dumpsys battery`，而该机没注册 battery
            //    服务（真名是 batteryproperties），于是自检报 ✘ —— 看起来像 DUMP
            //    权限没给到，实际是服务名不对。探针本身必须先可靠，否则自检结论
            //    会把人往错方向带。
            val badName = r.output.contains("拿不到服务", true) ||
                r.output.contains("服务名不对", true)
            val line = r.output.lineSequence()
                .firstOrNull { it.isNotBlank() }
                .orEmpty().take(160)
            val detail = if (badName) "$line  ← 服务名问题，不是权限" else line
            out += Probe(what, r.ok && !denied && !badName, detail)
        }

        probe("基础通道（service list，无需权限）", "service list")
        probe("settings 读（普通权限）", "settings get global adb_enabled")
        // 探针要求：① 服务在所有 Android 上都存在 ② dump 输出极小 ③ 走 dump() 校验。
        // - 不用 activity：输出几百 KB、部分 ROM 要跑十几秒，自检会变慢。
        // - 不用 battery：名字在各版本上不一致（旧版 battery / 新版 batteryproperties），
        //   之前就是这里踩坑，自检报 ✘ 让人误以为 DUMP 没给到。
        //   batteryproperties 在 11+ 是标准名，更旧的机器由 SvcNames 别名回落，
        //   真回落不了时 probe() 会把「服务名问题」单独标出来，不会算成权限问题。
        probe("dumpsys（需要 DUMP）", "dumpsys batteryproperties")
        return out
    }

    // ════════════════════════════════════════════════════════════════
    // 内部
    // ════════════════════════════════════════════════════════════════

    private fun granted(ctx: Context, perm: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 23) {
            ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        } else {
            ctx.packageManager.checkPermission(perm, ctx.packageName) == PackageManager.PERMISSION_GRANTED
        }
    }.getOrDefault(false)

    private fun appopAllowed(ctx: Context, op: String, perm: String): Boolean = runCatching {
        if (perm == "android.permission.MANAGE_EXTERNAL_STORAGE" && Build.VERSION.SDK_INT >= 30) {
            return@runCatching Environment.isExternalStorageManager()
        }
        val am = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            am.unsafeCheckOpNoThrow(op, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            am.checkOpNoThrow(op, Process.myUid(), ctx.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** `pm grant` / `appops` 的失败大多只打到输出里而不是返回码。 */
    private fun looksError(out: String): Boolean {
        val s = out.lowercase()
        return s.contains("exception") || s.contains("error") || s.contains("denied") ||
            s.contains("not a changeable permission") || s.contains("unknown operation")
    }
}
