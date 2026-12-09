package com.seltran.net

import android.content.Context
import com.seltran.SeltranApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 统一特权通道（shell/root 级命令执行的**唯一**入口）。
 *
 * 设计铁律：
 *  1. 复用应用已有的授权体系，绝不为某个功能另起一套 Shizuku 对接。
 *     Shizuku 只认两件事：`ShizukuBridge`（已授权 → newProcess）与
 *     `ShizukuUserService`（AIDL UserService，能建屏/注入）。二者是同一通道的两种实现。
 *  2. 通道**互不依赖**：Shizuku / 无线调试 ADB / USB 调试 / Root 各自独立探测，
 *     任意一个可用即可工作。绝不存在"必须同时开启"的前提。
 *  3. 执行按优先级逐个尝试，任一成功即返回；全失败才报错，且错误里要说清"开一个就行"。
 *
 * 后台虚拟屏、主屏截图、返回/主页/最近任务等全部走这里，因此无障碍服务不再是前置条件。
 */
object PrivilegedShell {

    enum class Kind(val label: String, val short: String) {
        /** 借一次 adb/root 拉起、之后独立于 adb 的常驻进程（uid 2000）——关网/断线都不掉 */
        STARTER("常驻特权服务（推荐）", "常驻"),
        SHIZUKU("Shizuku", "Shizuku"),
        ROOT("Root（su）", "Root"),
        WIRELESS_ADB("无线调试 ADB", "无线ADB"),
        USB_ADB("USB 调试", "USB"),
    }

    /** 单个通道的探测结果（UI 直接展示，让用户清楚"开一个就能用"）。 */
    data class Status(val kind: Kind, val ready: Boolean, val detail: String)

    /**
     * 逐通道独立探测。**每个 `ready` 只看自己**，不看别的通道——
     * 这是"必须同时开"这类设计错误的根因防线。
     *
     * ⚠️ 阻塞（含回环 connect 与 su 探测），只能在工作线程调用。
     */
    fun statuses(): List<Status> = listOf(
        runCatching {
            val ok = AdbBootstrap.alive()
            Status(
                Kind.STARTER,
                ok,
                if (ok) AdbBootstrap.describe(SeltranApp.instance)
                else "未启动：在「ADB 调试」里连上后会**自动固化**，之后关 Wi-Fi 也不掉",
            )
        }.getOrDefault(Status(Kind.STARTER, false, "探测失败")),
        runCatching {
            val ctx = SeltranApp.instance
            val installed = ShizukuBridge.installed(ctx)
            val avail = ShizukuBridge.available()
            val grant = avail && ShizukuBridge.granted()
            Status(
                Kind.SHIZUKU,
                grant && (ShizukuUserService.available || canUseShizukuExec()),
                when {
                    // 「没装」和「装了但服务没起」是两种修法，不能合成一句「未运行」。
                    !installed -> "未安装 Shizuku：装好管理器（v13+）后回来点「授权」"
                    !avail -> "已安装，服务未运行：打开 Shizuku 让服务启动（无线调试/root 方式）"
                    !grant -> "服务已运行，未授权：点「授权」"
                    ShizukuUserService.available -> "已授权 · 特权服务 AIDL 通道就绪"
                    else -> "已授权 · 命令通道就绪"
                },
            )
        }.getOrDefault(Status(Kind.SHIZUKU, false, "探测失败")),
        runCatching {
            val ok = RootBridge.available()
            Status(Kind.ROOT, ok, if (ok) "已获取 root" else "未 root（可忽略）")
        }.getOrDefault(Status(Kind.ROOT, false, "未 root（可忽略）")),
        runCatching {
            val ctx = SeltranApp.instance
            val st = AdbManager.state(ctx)
            val ok = AdbManager.connected()
            Status(
                Kind.WIRELESS_ADB,
                ok,
                when {
                    ok -> "已连接 ${st.host}:${st.port}"
                    st.paired -> "已配对未连接：在「ADB 调试」里点连接"
                    else -> "未配对：开发者选项 › 无线调试 › 使用配对码配对"
                },
            )
        }.getOrDefault(Status(Kind.WIRELESS_ADB, false, "未连接")),
        runCatching {
            val ok = UsbAdbManager.connected
            Status(Kind.USB_ADB, ok, if (ok) "USB 已连接" else "未连接 USB 设备（可忽略）")
        }.getOrDefault(Status(Kind.USB_ADB, false, "未连接（可忽略）")),
    )

    /** 当前就绪的通道（顺序即执行优先级）。 */
    fun readyKinds(): List<Kind> = statuses().filter { it.ready }.map { it.kind }

    fun canExec(): Boolean = readyKinds().isNotEmpty()

    /** 供 UI / 工具回显的一行摘要。 */
    fun describe(): String {
        val ready = readyKinds()
        return if (ready.isEmpty()) "无可用特权通道"
        else ready.joinToString(" + ") { it.short } + " 可用"
    }

    /** 无通道时的用户指引（强调"任选其一"）。 */
    fun hint(): String =
        "当前没有任何 shell 级通道。以下任选**一个**即可（不需要同时开）：\n" +
            "· 设置 › ADB 调试 › 无线调试：配对（自动扫端口）→ 连上后会自动固化常驻权限，" +
            "之后关 Wi-Fi / 关无线调试也一直有效，直到手机重启\n" +
            "· 或 打开 Shizuku 并授权 Seltran（设置 › 系统能力 › Shizuku）\n" +
            "· 或 数据线接 USB 调试设备后连接\n" +
            "· 或 设备已 root（打开 App 会自动固化，连配对都不用）"

    private fun canUseShizukuExec(): Boolean = ShizukuBridge.available() && ShizukuBridge.granted()

    // ---------- 执行 ----------

    /**
     * 一次特权执行的完整结果（含**是哪条通道跑成的**）。
     *
     * 为什么需要回传通道：SeltranShell 的 `exec` 命令要把「这条命令是以 shell 还是 root
     * 身份跑的」如实告诉用户/模型 —— 同一个 `rm` 在 uid 2000 和 uid 0 下结果可能不一样，
     * 谎报身份会让人误判权限边界。
     */
    data class ExecOut(
        val ok: Boolean,
        val via: Kind?,
        val text: String,
        val errors: List<String>,
    )

    /**
     * 任一通道执行 shell 命令（阻塞，需后台线程），并记录服务本次的通道。
     *
     * 逐个尝试；**空输出也算成功**（很多命令本就无输出），只看是否抛异常。
     */
    fun execTagged(cmd: String, timeoutMs: Long = 30_000): ExecOut {
        val errors = mutableListOf<String>()
        val ctx: Context = SeltranApp.instance

        // ⓪ 常驻特权服务（Starter）：唯一「与 adb 无关」的通道，
        //    关 Wi-Fi / 关无线调试 / 拔线之后仍然可用，优先级最高。
        if (runCatching { AdbBootstrap.alive() }.getOrDefault(false)) {
            val raw = runCatching { AdbBootstrap.exec(cmd, timeoutMs) }.getOrNull()
            if (raw != null) {
                val rc = AdbBootstrap.exitCodeOf(raw)
                if (rc == 0 || !raw.startsWith("ERR ")) {
                    return ExecOut(true, Kind.STARTER, AdbBootstrap.stripExit(raw), errors)
                }
                errors += "常驻服务(rc=$rc): " + AdbBootstrap.stripExit(raw).take(120)
            } else {
                errors += "常驻服务调用失败（可能已被系统回收）"
            }
        }

        // ① Shizuku：AIDL 特权服务优先（能跑长命令），退 newProcess
        if (canUseShizukuExec()) {
            ShizukuUserService.service()?.let { svc ->
                val out = runCatching { svc.execTimed(cmd, timeoutMs) }.getOrNull()
                if (out != null) {
                    if (!out.startsWith("ERR ")) return ExecOut(true, Kind.SHIZUKU, out, errors)
                    errors += "Shizuku(AIDL): $out"
                }
            }
            val out = runCatching { ShizukuBridge.exec(cmd, timeoutMs) }.getOrNull()
            if (out != null) return ExecOut(true, Kind.SHIZUKU, out, errors)
            errors += "Shizuku(newProcess) 调用失败"
        }

        // ② Root
        runCatching { RootBridge.exec(cmd, timeoutMs) }.getOrNull()
            ?.let { return ExecOut(true, Kind.ROOT, it, errors) }

        // ③ 无线 ADB
        if (runCatching { AdbManager.connected() }.getOrDefault(false)) {
            val out = runCatching { kotlinx.coroutines.runBlocking { AdbManager.shell(ctx, cmd) } }
                .getOrNull()
            if (out != null) return ExecOut(true, Kind.WIRELESS_ADB, out, errors)
            errors += "无线ADB: 调用失败"
        }

        // ④ USB ADB
        if (runCatching { UsbAdbManager.connected }.getOrDefault(false)) {
            val out = runCatching { UsbAdbManager.shell(cmd, timeoutMs) }.getOrNull()
            if (out != null) return ExecOut(true, Kind.USB_ADB, out, errors)
            errors += "USB: 调用失败"
        }

        return ExecOut(false, null, "", errors)
    }

    /**
     * 任一通道执行 shell 命令（阻塞，需后台线程）。
     *
     * 逐个尝试；**空输出也算成功**（很多命令本就无输出），只看是否抛异常。
     */
    fun execBlocking(cmd: String, timeoutMs: Long = 30_000): String {
        val r = execTagged(cmd, timeoutMs)
        if (r.ok) return r.text
        throw IllegalStateException(
            if (r.errors.isEmpty()) hint()
            else "命令执行失败（所有已开通道都没成功）：\n" + r.errors.joinToString("\n") + "\n\n" + hint()
        )
    }

    /** 协程版：切 IO 再走阻塞实现。 */
    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): String =
        withContext(Dispatchers.IO) { execBlocking(cmd, timeoutMs) }

    /** 命令结果里是否像出错（很多 shell 工具出错只打到 stdout）。 */
    private fun looksFailed(out: String): Boolean =
        out.contains("Error", true) || out.contains("Exception") ||
            out.contains("Permission denied") || out.contains("not found") ||
            out.startsWith("ERR ")
}
