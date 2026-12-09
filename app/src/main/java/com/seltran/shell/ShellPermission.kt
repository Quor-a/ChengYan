/*
 * SeltranShell 的 Android 自定义权限面。
 *
 * ## 为什么需要一枚自己的权限
 *
 * 在此之前，SeltranShell 的身份全是「借来的」：manifest 里躺着 30 多条 AOSP 权限
 * （大多 signature 级、本 App 根本拿不到），真正跑特权命令靠 Shizuku / root / ADB
 * 的**通道身份**（shell 2000 或 root 0）。结果是：**没有任何一个系统级开关能回答
 * 「别的应用能不能用 SeltranShell」** —— 谁来敲门都敲得到。
 *
 * 现在这个开关就是这两枚：
 *
 *   com.seltran.permission.SHELL        查询通道与状态（低危）
 *   com.seltran.permission.SHELL_EXEC   经 SeltranShell 执行特权命令（高危）
 *
 * protectionLevel 取 `signature|development`：
 *   · signature   —— 同签名的自家应用安装时自动授予；别人签不出我们的名，拿不到；
 *   · development —— 给 adb `pm grant` 留口子（**纯 signature 是 grant 不了的**，
 *                    这一点必须写进提示里，否则用户按老经验 grant 会静默失败）。
 *
 * ## 与「Seltran 主应用本身的权限」区分
 *
 * 这两枚是 **SeltranShell 子系统入口**权限；主应用对外的身份是
 * [com.seltran.permission.SeltranApiPermission] 的 MANAGER / API / API_V23 / API_EXEC
 * （对齐 Shizuku manager 的结构）。两者不互相替代。
 *
 * ## 保护对象
 *
 * [SeltranShellGatewayProvider]（authorities = `${applicationId}.shell.gateway`）。
 * 组件不再挂 `android:permission`（挂死单一权限会把持有 API_V23 的应用挡在门外），
 * 改由 provider 的 gate() 在 Binder 侧按调用方 uid 统一校验：主应用 API 权限、
 * uid 白名单、或这两枚子系统权限，任一命中即放行；`exec` 额外要求 SHELL_EXEC。
 *
 * ## 哪些组件**不能**挂权限（踩过就知道会断链）
 *
 *   · MainActivity        —— launcher 要 startActivity，挂了连桌面都点不开；
 *   · ShowerBinderReceiver —— 广播发送方是 shower-server.jar 里的 app_process 进程
 *                            （uid shell/root），它不持有签名权限，挂了 manifest
 *                            android:permission 就等于把虚拟屏握手的唯一入口掐死。
 *                            那一侧的防护只能放在代码里判发送方 uid。
 */
package com.seltran.shell

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Process

object ShellPermission {

    /** 查询 SeltranShell 状态（低危）。 */
    const val SHELL = "com.seltran.permission.SHELL"

    /** 经 SeltranShell 执行特权命令（高危）。 */
    const val SHELL_EXEC = "com.seltran.permission.SHELL_EXEC"

    /** 权限分组（设置页里会把两枚归到一组显示）。 */
    const val GROUP = "com.seltran.permission-group.SHELL"

    /** provider 的 authorities 后缀（前缀是 applicationId）。 */
    const val AUTHORITY_SUFFIX = ".shell.gateway"

    /** 握手/自检：确认权限与入口都活着，不碰特权通道。 */
    const val METHOD_PING = "ping"

    /** 通道与权限快照。需要 [SHELL]。 */
    const val METHOD_STATUS = "status"

    /** 执行一条特权命令。需要 [SHELL_EXEC]。 */
    const val METHOD_EXEC = "exec"

    /** gateway 协议版本：改方法名/返回键就 +1，调用方据此判断兼容。 */
    const val GATEWAY_VERSION = 1

    val ALL: List<String> = listOf(SHELL, SHELL_EXEC)

    fun authority(ctx: Context): String = ctx.packageName + AUTHORITY_SUFFIX

    /**
     * 一行权限现状。
     *
     * [declared] 与 [granted] 必须分开看：`<permission>` 写了不等于系统认得
     * （清单合并失败、被别的包抢先声明成别级别，都会让 getPermissionInfo 拿不到）；
     * 声明成功也不等于本进程拿到（signature 自授正常是拿到，但被 ROM 改写会掉）。
     */
    data class Row(
        val name: String,
        val declared: Boolean,
        val level: String,
        val granted: Boolean,
        val by: String,
        val note: String = "",
    )

    fun rows(ctx: Context): List<Row> = ALL.map { name ->
        val pi = runCatching { ctx.packageManager.getPermissionInfo(name, 0) }.getOrNull()
        val granted = ctx.checkPermission(name, Process.myPid(), Process.myUid()) ==
            PackageManager.PERMISSION_GRANTED
        Row(
            name = name,
            declared = pi != null,
            level = pi?.let { levelText(it) } ?: "未声明",
            granted = granted,
            by = when {
                granted && pi?.packageName == ctx.packageName -> "本包签名自授"
                granted -> "已授予（来源 ${pi?.packageName ?: "?"}）"
                else -> "未授予"
            },
            note = when {
                pi == null -> "系统里查不到这枚权限：清单没并进来，或被别的包抢先声明"
                !granted -> "本包没拿到，组件级 android:permission 会把自家调用也拦掉"
                else -> ""
            },
        )
    }

    /** `pm grant` / `appops` 之外能不能靠安装自动授予（给提示用）。 */
    fun autoGrantedOnInstall(ctx: Context): Boolean =
        rows(ctx).all { it.declared && it.granted && it.by.startsWith("本包") }

    fun describe(ctx: Context): String = buildString {
        rows(ctx).forEach { r ->
            append(if (r.granted) "  ✔ " else "  ✘ ").append(r.name)
            append("  [").append(r.level).append("]  ").append(r.by)
            if (r.note.isNotBlank()) append(" — ").append(r.note)
            append('\n')
        }
    }.trimEnd()

    /** 外部应用怎么才拿得到（文案要能直接照抄，别让人猜）。 */
    fun howToGrant(ctx: Context): String = buildString {
        append("外部应用要用 SeltranShell，二选一：\n")
        append("  ① 与本包同签名（CN=Seltran）→ 安装时自动授予，不弹窗、不用 adb；\n")
        append("  ② 跨签名联调 → 对方清单声明 uses-permission 后由 adb 显式授予：\n")
        append("     adb shell pm grant <对方包名> ").append(SHELL).append('\n')
        append("     adb shell pm grant <对方包名> ").append(SHELL_EXEC).append('\n')
        append("该权限带 development 位，pm grant 才有效；纯 signature 级 grant 会报 ")
        append("「not a changeable permission type」。\n")
        append("入口：content://").append(authority(ctx))
        append(" → call(\"").append(METHOD_STATUS).append("\") / call(\"").append(METHOD_EXEC).append("\")")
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
        if (f and PermissionInfo.PROTECTION_FLAG_PRE23 != 0) append("|pre23")
        if (f and PermissionInfo.PROTECTION_FLAG_INSTANT != 0) append("|instant")
    }
}
