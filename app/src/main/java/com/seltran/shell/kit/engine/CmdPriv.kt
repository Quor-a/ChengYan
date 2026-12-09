package com.seltran.shell.kit.engine

import com.seltran.shell.ShellPermission
import com.seltran.shell.ShellPrivilege

/**
 * `exec` / `priv` —— 把 SeltranShell 接到 Shizuku / root / 无线调试 ADB 上。
 *
 * ## 为什么这两条命令单独成一个文件，而不是塞进 CmdsCore
 *
 * Cmds* 那几个文件是**从上游原样移植**的（字节级对齐，方便日后比对升级）。
 * 提权接线是本项目自己加的能力，跟上游无关 —— 混进去的话，下次同步上游就分不清
 * 哪几行是"移植的"、哪几行是"我们加的"。单独一个文件，边界干净。
 *
 * ## 与引擎内置命令的分工
 *
 *  - `settings` / `dumpsys` / `pm` / `cmd` 等：进程内直调 Binder，身份 = 本 App uid。
 *    好处是**看到的权限边界是真的**，坏处是 signature 级权限必然被拒。
 *  - `exec`：借通道以 shell(2000) / root(0) 身份跑真正的命令行。
 *    能做更多，但已经不是"普通 App 能做什么"的答案了。
 *  - `priv`：看通道状态、补授宿主权限、自检哪一项权限还缺。
 *
 * 所以模型/用户要看"系统到底给了 App 什么"，用进程内命令；
 * 要把事**做成**（改安全设置、logcat、动别的应用），用 `exec`。
 */
object CmdPriv {

    @JvmStatic
    fun register(sh: Shell) {
        sh.register(ExecCmd)
        sh.register(PrivCmd)
    }

    // ════════════════════════════════════════════════════════════════
    // exec
    // ════════════════════════════════════════════════════════════════

    private val ExecCmd = object : Shell.Command {
        override fun name(): String = "exec"

        override fun usage(): String =
            "exec <命令...>   例：exec ls -l /data/local/tmp ; exec id ; exec pm list users"

        override fun desc(): String =
            "借 Shizuku / root / 无线调试 ADB 通道，以 shell(2000) 或 root(0) 身份跑真正的 shell 命令"

        override fun exec(argv: Array<String>, sh: Shell): String {
            val cmd = joinArgs(argv)
            if (cmd.isBlank()) {
                return "✘ 用法：exec <命令>，如 exec id / exec ls -l /data/local/tmp"
            }
            val r = ShellPrivilege.exec(cmd)
            return if (r.ok) {
                "[${r.via}] $cmd\n" + r.output
            } else {
                "✘ exec 失败：$cmd\n" + r.output
            }
        }
    }

    // ════════════════════════════════════════════════════════════════
    // priv
    // ════════════════════════════════════════════════════════════════

    private val PrivCmd = object : Shell.Command {
        override fun name(): String = "priv"

        override fun usage(): String = buildString {
            append("priv [status|grant|perms|check|custom]")
            append("\n  status（默认）  五条提权通道各自是否可用")
            append("\n  grant           经通道补授宿主权限（pm grant / appops set）")
            append("\n  perms           宿主权限现状（哪些已给、哪些补不了）")
            append("\n  check           进程内自检：哪几项权限实际被 uid 拦住")
            append("\n  custom          SeltranShell 自己的自定义权限 + 对外入口现状")
        }

        override fun desc(): String = "提权通道状态 / 补授宿主权限 / 权限自检 / 自定义权限"

        override fun exec(argv: Array<String>, sh: Shell): String {
            val sub = argv.firstOrNull()?.lowercase().orEmpty().ifBlank { "status" }
            return when (sub) {
                "status", "channels" -> statusText()
                "grant" -> grantText(sh.context())
                "perms", "perm" -> permsText(sh.context())
                "check", "selfcheck" -> checkText()
                "custom", "own", "seltran" -> customText(sh.context())
                else -> "✘ 未知子命令：$sub\n" + usage()
            }
        }
    }

    /**
     * SeltranShell 自己的 Android 自定义权限（本项目新增，非 AOSP 权限面）。
     *
     * 与 `priv perms`（借来的宿主权限）和 `perm faces`（AOSP 权限面自检）分开列，
     * 因为这三者的「谁授权、怎么改」完全不同：宿主权限要 pm grant/appops，
     * AOSP 权限面多数 grant 不了，而这两枚是**本包自己声明的**、同签名自动授予。
     */
    private fun customText(ctx: android.content.Context): String = buildString {
        append("① Seltran 主应用本身的自定义权限（对齐 Shizuku 的 MANAGER / API_V23 结构）：\n")
        append(com.seltran.permission.SeltranApiPermission.describe(ctx)).append('\n')
        append("\n").append(com.seltran.permission.SeltranApiPermission.howToIntegrate(ctx)).append('\n')
        append("\n② SeltranShell 子系统入口权限（兼容旧调用方）：\n")
        append(ShellPermission.describe(ctx)).append('\n')
        append("\n对外入口：content://").append(ShellPermission.authority(ctx))
        append("\n  ").append(ShellPermission.METHOD_PING).append("      自检，返回版本/调用方（需 ")
        append(ShellPermission.SHELL).append("）")
        append("\n  ").append(ShellPermission.METHOD_STATUS).append("    通道与权限快照（需 ")
        append(ShellPermission.SHELL).append("）")
        append("\n  ").append(ShellPermission.METHOD_EXEC).append("      以 shell/root 身份执行命令（需 ")
        append(ShellPermission.SHELL_EXEC).append("）")
        append("\n\n").append(ShellPermission.howToGrant(ctx))
        append("\n\n验证（两条一起看才算数）：")
        append("\n  ① 上面是 ✔  → 签名自授成功，权限真的进了系统（不只是写在清单里）")
        append("\n  ② 拦人实测   → 下面这条以 shell(2000) 身份调 provider，**预期报 SecurityException**：")
        append("\n     exec content call --uri content://").append(ShellPermission.authority(ctx))
        append(" --method ").append(ShellPermission.METHOD_PING)
        append("\n     shell 既不持有主应用 API 权限、也不在 uid 白名单里，被拦才对。")
        append("     若这条反而正常返回 Bundle，说明 gate() 没生效（查合并后的清单与调用链）。")
    }

    private fun statusText(): String {
        val rows = ShellPrivilege.channels()
        if (rows.isEmpty()) return "✘ 通道探测失败（详见 logcat）"
        val sb = StringBuilder()
        sb.append("提权通道（任意一条可用即可，不需要同时开）：\n")
        rows.forEach { c ->
            sb.append(if (c.ready) "  ✔ " else "  · ").append(c.label)
            sb.append("：").append(if (c.ready) "可用" else "不可用")
            sb.append(" — ").append(c.detail).append('\n')
        }
        sb.append("\n当前：").append(ShellPrivilege.describe())
        if (!ShellPrivilege.hasAny()) {
            sb.append('\n').append(ShellPrivilege.hint())
        } else {
            sb.append("\n提示：需要 shell/root 身份的命令一律用 exec，例如 exec id、exec dumpsys battery。")
        }
        return sb.toString().trimEnd()
    }

    private fun grantText(ctx: android.content.Context): String {
        if (!ShellPrivilege.hasAny()) {
            return "✘ 没有任何提权通道，无法补授宿主权限。\n" + ShellPrivilege.hint()
        }
        val rows = ShellPrivilege.grantHost(ctx)
        if (rows.isEmpty()) return "（没有需要补授的权限）"
        val ok = rows.filter { it.ok }
        val bad = rows.filterNot { it.ok }
        return buildString {
            append("宿主权限补授：成功 ").append(ok.size).append(" 项")
            if (ok.isNotEmpty()) append("（").append(ok.joinToString { it.name }).append("）")
            if (bad.isNotEmpty()) {
                append("\n失败 ").append(bad.size).append(" 项：\n")
                bad.forEach { append("  · ").append(it.name).append(" — ").append(it.detail).append('\n') }
            }
            append("\n补授后进程内命令即刻生效，不用重启 App。")
        }
    }

    private fun permsText(ctx: android.content.Context): String {
        val rows = ShellPrivilege.hostPermissions(ctx)
        return buildString {
            append("宿主权限现状：\n")
            rows.forEach { r ->
                append(if (r.granted) "  ✔ " else "  ✘ ").append(r.short)
                append("  [").append(r.how).append("]")
                if (!r.granted && r.note.isNotBlank()) append(" — ").append(r.note)
                append('\n')
            }
            append("\n「不可补授」是纯 signature 级权限，任何通道都 grant 不了；")
            append("需要那种能力时改用 exec 以 shell 身份执行等效命令。")
        }.trimEnd()
    }

    private fun checkText(): String = buildString {
        append("进程内自检（身份 = 本 App uid）：\n")
        ShellPrivilege.selfCheck().forEach { p ->
            append(if (p.ok) "  ✔ " else "  ✘ ").append(p.what)
            if (p.detail.isNotBlank()) append(" — ").append(p.detail)
            append('\n')
        }
        append("\n✘ 的项若用 priv grant 能补，补完再跑一次应该变 ✔；仍是 ✘ 说明该 ROM 拒绝，")
        append("改用 exec 以 shell 身份做同一件事。")
    }.trimEnd()

    /**
     * `exec` 的参数要把引号**加回去**。
     *
     * 引擎的 tokenize 已经把引号剥掉、带空格的参数合并成一个 token；
     * 直接 `joinToString(" ")` 拼回去，`exec sh -c 'a b'` 会变成四个裸参数、
     * 语义完全不同。这里给含空格/特殊字符的 token 补上单引号（内部单引号转义）。
     */
    private fun joinArgs(argv: Array<String>): String = argv.joinToString(" ") { t ->
        if (t.isEmpty()) "''"
        else if (t.any { it.isWhitespace() || it in "'\"$`\\|&;<>()*?[]{}~!#" }) {
            "'" + t.replace("'", "'\\''") + "'"
        } else t
    }.trim()
}
