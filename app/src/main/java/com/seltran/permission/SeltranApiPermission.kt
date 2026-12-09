/*
 * Seltran **主应用本身**的自定义权限（对齐 Shizuku manager 的结构）。
 *
 * ## 为什么和 SeltranShell 那两枚不是一回事
 *
 * `com.seltran.shell.ShellPermission` 里的 SHELL / SHELL_EXEC 是「SeltranShell 子系统」
 * 的入口权限：保护的是一个 ContentProvider，语义是「谁能用这个 shell」。
 *
 * Shizuku 不是这么做的。它在 manager（也就是主应用）里声明：
 *
 *   moe.shizuku.manager.permission.MANAGER     signature  → 主应用声明并自己持有
 *   moe.shizuku.manager.permission.API_V23     dangerous  → 给别的应用申请
 *                                                           主应用 tools:node=remove 不持有
 *
 * 权限前缀指向的是**主应用自己**，是「谁能接入 Shizuku」这个身份问题。
 * 本文件就是 Seltran 这一层的运行时部分：声明状态、系统授权框的结果、
 * 以及 Shizuku 式的按 uid 白名单（由 RequestPermissionActivity 落库）。
 *
 * ## 三层放行，任一命中即可
 *
 *  ① 本进程（uid == myUid）—— 自家调用免检；
 *  ② 系统级：外部应用用 requestPermissions 拿到 API_V23 / API（dangerous）；
 *  ③ 应用级：Seltran 自己弹确认页并记录的白名单（跨版本/跨 ROM 更可靠，
 *     Shizuku 走的也是这条路，因为 Binder 侧拿 uid 比拿权限状态可靠）。
 *
 * 高危执行（needExec=true）另要求 API_EXEC 或白名单里带 exec 标记。
 */
package com.seltran.permission

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Process

object SeltranApiPermission {

    const val GROUP = "com.seltran.permission-group.API"

    /** 主应用自身管理权：signature，同签名安装自动授予，不对外申请。 */
    const val MANAGER = "com.seltran.permission.MANAGER"

    /** 外部应用接入（旧版兼容）。dangerous，系统授权框可授。 */
    const val API = "com.seltran.permission.API"

    /** 外部应用接入（Android 6+ 运行时授权）。dangerous，系统授权框可授。 */
    const val API_V23 = "com.seltran.permission.API_V23"

    /** 高危：经 Seltran 执行特权命令。 */
    const val API_EXEC = "com.seltran.permission.API_EXEC"

    /** 外部应用发起授权确认的 action（对齐 Shizuku 的 REQUEST_PERMISSION）。 */
    const val ACTION_REQUEST = "com.seltran.intent.action.REQUEST_PERMISSION"
    const val EXTRA_PACKAGE = "com.seltran.extra.REQUESTER_PACKAGE"
    const val EXTRA_EXEC = "com.seltran.extra.REQUEST_EXEC"
    const val EXTRA_RESULT = "com.seltran.extra.GRANTED"

    // ── 接入许可（Shizuku 式：一次性回答「能不能接入」）──
    val ACCESS: List<String> = listOf(MANAGER, API, API_V23, API_EXEC)

    // ── 能力权限（ZorvAI 的 ACI 式：一张能力一枚，第三方 uses-permission 引用）──
    //
    // 为什么两组都留着：接入许可回答「这个应用能不能接进来」，能力权限回答
    // 「它能用哪一项能力」。ZorvAI 的注释原话是「主应用作为权限定义者，第三方受控端
    // 只需 uses-permission 引用」，它那一套全是这种按能力分的权限。
    // normal 级权限声明即自动授予 —— 它标注的是能力边界，不是安全边界；
    // 真正的准入仍由 SeltranShellGatewayProvider.gate() 按调用方 uid 判。
    const val CAP_CALL = "com.seltran.permission.CALL"
    const val CAP_DISCOVER = "com.seltran.permission.DISCOVER"
    const val CAP_DIRECTIVE = "com.seltran.permission.SEND_DIRECTIVE"
    const val CAP_NOTIFY = "com.seltran.permission.SEND_NOTIFICATION"
    const val CAP_SCREEN = "com.seltran.permission.READ_SCREEN"

    val CAPABILITIES: List<String> =
        listOf(CAP_CALL, CAP_DISCOVER, CAP_DIRECTIVE, CAP_NOTIFY, CAP_SCREEN)

    /** 全部声明（接入许可 + 能力权限），结构校验与逐项展示都用它。 */
    val ALL: List<String> = ACCESS + CAPABILITIES

    /** 对外、可由系统授权框授予的两枚（Seltran 自己不持有）。 */
    val EXTERNAL: List<String> = listOf(API, API_V23)

    private const val PREFS = "seltran_api_grants"
    private const val PREFIX = "grant:"

    data class Grant(
        val pkg: String,
        val uid: Int,
        val time: Long,
        val exec: Boolean,
    )

    data class Decl(
        val name: String,
        val declared: Boolean,
        val level: String,
        val selfHeld: Boolean,
    )

    // ── 声明状态 ────────────────────────────────────────────────

    fun declarations(ctx: Context): List<Decl> = ALL.map { name ->
        val pi = runCatching { ctx.packageManager.getPermissionInfo(name, 0) }.getOrNull()
        // 🔴 用 PackageManager.checkPermission(name, packageName) 而不是 checkSelfPermission：
        //    checkSelfPermission 走的是进程自身的 uid，某些 ROM 上对刚安装的自定义权限
        //    会有一次缓存延迟，读出来是 DENIED → 权限页显示「不符」，用户以为声明没生效。
        //    checkPermission 直接按包名查系统记录，结果更准。
        val held = runCatching {
            ctx.packageManager.checkPermission(name, ctx.packageName) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrElse {
            runCatching { ctx.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)
        }
        Decl(
            name = name,
            declared = pi != null,
            level = pi?.let { levelText(it) } ?: "未声明",
            selfHeld = held,
        )
    }

    /**
     * 结构校验没过的**具体原因**（逐条可读）。
     *
     * 以前只有一个 `structureOk` 的布尔值，权限页上就一行「✘ 声明或自授状态不符」——
     * 用户和排查的人都没法知道到底哪一枚不对。这里把每一项的期望和实测都摆出来。
     */
    fun structureIssues(ctx: Context): List<String> {
        val d = declarations(ctx).associateBy { it.name }
        val out = mutableListOf<String>()
        ALL.forEach { n ->
            val x = d[n]
            if (x == null || !x.declared) {
                out += "$n 未声明（系统查不到这枚权限，检查清单是否被合并掉）"
            }
        }
        d[MANAGER]?.let { m ->
            if (m.declared && !m.selfHeld) {
                out += "$MANAGER 应由本包签名自授，实测未持有（level=${m.level}）"
            }
        }
        EXTERNAL.forEach { n ->
            d[n]?.let { x ->
                if (x.selfHeld) {
                    out += "$n 本包不该持有（它是发给外部应用申请的），实测却已授予"
                }
            }
        }
        return out
    }

    /** Shizuku 结构是否真的落地：四枚都声明了，且 MANAGER 由本包自授、对外两枚本包不持有。 */
    fun structureOk(ctx: Context): Boolean = structureIssues(ctx).isEmpty()

    // ── Shizuku 式按 uid 白名单 ──────────────────────────────────

    fun list(ctx: Context): List<Grant> {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return sp.all.filterKeys { it.startsWith(PREFIX) }.mapNotNull { (k, v) ->
            val parts = (v as? String).orEmpty().split("|")
            if (parts.size < 3) return@mapNotNull null
            Grant(
                pkg = k.removePrefix(PREFIX),
                uid = parts[0].toIntOrNull() ?: return@mapNotNull null,
                time = parts[1].toLongOrNull() ?: return@mapNotNull null,
                exec = parts[2] == "1",
            )
        }.sortedByDescending { it.time }
    }

    /**
     * 落一条授权。uid 由本函数按包名反查，**不信任调用方传进来的 uid** ——
     * RequestPermissionActivity 是 exported 的，任何应用都能发 Intent，
     * 让对方自己报 uid 等于随便伪造。
     */
    fun grant(ctx: Context, pkg: String, exec: Boolean): Boolean {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0).uid }
            .getOrNull() ?: return false
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(PREFIX + pkg, "$uid|${System.currentTimeMillis()}|${if (exec) 1 else 0}")
            .apply()
        return true
    }

    fun revoke(ctx: Context, pkg: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(PREFIX + pkg).apply()
    }

    fun revokeAll(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith(PREFIX) }.forEach { e.remove(it) }
        e.apply()
    }

    fun isRecorded(ctx: Context, pkg: String, needExec: Boolean): Boolean {
        val g = list(ctx).firstOrNull { it.pkg == pkg } ?: return false
        return !needExec || g.exec
    }

    // ── 放行判定（gateway / 任何 Binder 入口都调这里）──────────────

    fun allowed(ctx: Context, uid: Int, needExec: Boolean): Boolean {
        if (uid == Process.myUid()) return true

        // ② 系统授权框授予的 dangerous 权限（必须在 Binder 调用线程上判，
        //    checkCallingPermission 才会拿到真正的 caller uid）
        val bySystem = runCatching {
            if (needExec) {
                ctx.checkCallingPermission(API_EXEC) == PackageManager.PERMISSION_GRANTED
            } else {
                ctx.checkCallingPermission(API_V23) == PackageManager.PERMISSION_GRANTED ||
                    ctx.checkCallingPermission(API) == PackageManager.PERMISSION_GRANTED ||
                    ctx.checkCallingPermission(MANAGER) == PackageManager.PERMISSION_GRANTED
            }
        }.getOrDefault(false)
        if (bySystem) return true

        // ③ 本应用确认页记录的 uid 白名单
        val pkgs = runCatching { ctx.packageManager.getPackagesForUid(uid) }.getOrNull()
            .orEmpty()
        return pkgs.any { isRecorded(ctx, it, needExec) }
    }

    // ── 文案 ────────────────────────────────────────────────────

    fun describe(ctx: Context): String = buildString {
        append("Seltran 本身的自定义权限（主应用声明，两组并存）：")
        val decls = declarations(ctx).associateBy { it.name }

        fun line(d: Decl) {
            append(if (d.declared) "  ✔ " else "  ✘ ").append(d.name)
            append("  [").append(d.level).append("]  ")
            append(
                when {
                    d.name == MANAGER && d.selfHeld -> "本包签名自授"
                    d.name in EXTERNAL && !d.selfHeld -> "已声明 · 本包不持有（供外部申请）"
                    d.name in CAPABILITIES ->
                        if (d.selfHeld) "本包已持有" else "供外部应用引用（本包不持有）"
                    d.selfHeld -> "本包已持有"
                    else -> "本包未持有"
                }
            )
            if (!d.declared) append("  — 系统查不到，检查清单合并")
            append('\n')
        }

        append("\n\n【接入许可 · Shizuku 式】回答「能不能接入 Seltran」\n")
        ACCESS.forEach { decls[it]?.let { d -> line(d) } }
        append("\n【能力权限 · ZorvAI ACI 式】回答「能用 Seltran 的哪一项」\n")
        CAPABILITIES.forEach { decls[it]?.let { d -> line(d) } }
        val issues = structureIssues(ctx)
        append("\n结构校验：")
            .append(if (issues.isEmpty()) "✔ 与 Shizuku 一致" else "✘ 有 ${issues.size} 项不符")
        issues.forEach { append("\n  · ").append(it) }
        val granted = list(ctx)
        append("\n\n已授权应用（").append(granted.size).append("）：\n")
        if (granted.isEmpty()) append("  （无）\n")
        else granted.forEach {
            append("  · ").append(it.pkg).append("  uid=").append(it.uid)
            append(if (it.exec) "  [可执行]" else "  [只读]").append('\n')
        }
    }.trimEnd()

    /** 外部应用接入步骤，要求能直接照抄。 */
    fun howToIntegrate(ctx: Context): String = buildString {
        append("外部应用接入 Seltran（二选一）：\n")
        append("  ① 系统授权框：清单写\n")
        append("     <uses-permission android:name=\"").append(API_V23).append("\" />\n")
        append("     运行时 requestPermissions(new String[]{").append(API_V23).append("}, code)\n")
        append("  ② 应用确认页（Shizuku 式，跨 ROM 更可靠）：\n")
        append("     Intent i = new Intent(\"").append(ACTION_REQUEST).append("\");\n")
        append("     i.setPackage(\"").append(ctx.packageName).append("\");\n")
        append("     i.putExtra(\"").append(EXTRA_PACKAGE).append("\", getPackageName());\n")
        append("     startActivityForResult(i, code);\n")
        append("  ③ 声明要用的能力（ZorvAI ACI 式，一张能力一枚）：\n")
        CAPABILITIES.forEach {
            append("     <uses-permission android:name=\"").append(it).append("\" />\n")
        }
        append("     normal 级声明即授予；READ_SCREEN 是 dangerous，需运行时 requestPermissions。\n")
        append("  调用入口：content://").append(ctx.packageName).append(".shell.gateway\n")
        append("  权限自检：adb shell dumpsys package ").append(ctx.packageName)
        append(" | 查 com.seltran.permission\n")
    }.trimEnd()

    /** 给外部应用/设置页构造确认页 Intent。 */
    fun requestIntent(ctx: Context, pkg: String, needExec: Boolean = false): Intent =
        Intent(ACTION_REQUEST).apply {
            setPackage(ctx.packageName)
            putExtra(EXTRA_PACKAGE, pkg)
            putExtra(EXTRA_EXEC, needExec)
        }

    private fun levelText(pi: PermissionInfo): String = buildString {
        append(
            when (pi.protection) {
                PermissionInfo.PROTECTION_NORMAL -> "normal"
                PermissionInfo.PROTECTION_DANGEROUS -> "dangerous"
                PermissionInfo.PROTECTION_SIGNATURE -> "signature"
                else -> "0x" + Integer.toHexString(pi.protection)
            }
        )
        val f = pi.protectionFlags
        if (f and PermissionInfo.PROTECTION_FLAG_PRIVILEGED != 0) append("|privileged")
        if (f and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0) append("|development")
    }
}
