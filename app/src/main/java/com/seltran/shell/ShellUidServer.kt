package com.seltran.shell

import android.content.Context

/**
 * shell 侧服务端（app_process）的**部署器**。
 *
 * ## 这个类解决什么
 *
 * 引擎里那 95 条命令全部跑在 App 进程内，身份是本 App 的 uid。`shelluid`
 * 这一族命令要的是 **shell(2000) 身份**，那就必须有一个跑在 zygote 之外的
 * 独立进程 —— 也就是 `com.seltran.server.ServerMain`。
 *
 * 服务端源码在 `app/src/main/java/com/seltran/server/`，编成 dex 后放在
 * `assets/seltran-server.dex`（构建脚本 `tools/build-shell-server.sh`）。
 * 但 **App 自己没权限把文件写进 /data/local/tmp**，也**不能自己启 app_process**
 * —— 那需要 shell/root 身份。所以真正的搬运与启动必须借助用户已授权的通道
 * （Shizuku / root / 无线调试 ADB），这正是本类做的事。
 *
 * ## 为什么不从外部私有目录拷
 *
 * 常见做法是先写 `getExternalFilesDir()` 再由 shell `cp`，但 Android 11+
 * 对 `/sdcard/Android/data/` 的访问限制在各家 ROM 上不一致，经常出现
 * 「App 写进去了、shell 读不了」。这里改用一条更稳的路：
 *
 *     unzip -p <本 App 的 base.apk> assets/seltran-server.dex > /data/local/tmp/...
 *
 * `/data/app/**/base.apk` 是 644 世界可读，shell 一定读得到；toybox 自带
 * `unzip`。dex 和 so 都在 APK 里，所以**不需要任何中转目录**，也不会出现
 * 「装完 App 但忘了 push dex」的半成品状态。
 *
 * ## 边界（如实说明，不夸大）
 *
 *  · 通道本身要有 shell/root 身份 —— 没有通道时这里什么也做不了，会直接返回指引；
 *  · 服务端跑起来后与 App 的通路是 Binder 回传（server 主动 call
 *    `ShellBridgeProvider`），App 进程被系统杀掉后需要重新 deploy；
 *  · 设备重启即失效，这是这套机制的固有性质，不是缺陷。
 */
object ShellUidServer {

    /** 服务端 dex 在设备上的落点。 */
    const val DEX_REMOTE = "/data/local/tmp/seltran-server.dex"

    /** PTY native 库的落点（服务端用绝对路径 System.load 它）。 */
    const val SO_REMOTE = "/data/local/tmp/libseltran_pty.so"

    /** 服务端 stdout 落点。服务端没用 android.util.Log（它不走 logcat），所以必须留文件。 */
    const val LOG_REMOTE = "/data/local/tmp/seltran-server.log"

    /** 服务端主类。 */
    const val MAIN_CLASS = "com.seltran.server.ServerMain"

    /** 进程名（`ps` 里能看到的），用于判活与停止。 */
    const val NICE_NAME = "seltran_server"

    private const val ASSET_DEX = "seltran-server.dex"
    private const val ASSET_SO = "lib/arm64-v8a/libseltran_pty.so"

    /** dex 合理下限：真实产物约 280KB，明显更小说明没打进包或写坏了。 */
    private const val DEX_MIN_BYTES = 100_000

    data class Step(val label: String, val ok: Boolean, val detail: String)

    data class Deploy(val ok: Boolean, val via: String, val steps: List<Step>) {
        /** 给命令台渲染的多行文本。 */
        fun render(): String = buildString {
            append(if (ok) "✔ 服务端已在设备上运行\n" else "✘ 部署未完成\n")
            if (via.isNotEmpty()) append("通道: ").append(via).append('\n')
            steps.forEach {
                append("  ").append(if (it.ok) "✔" else "✘").append(' ')
                append(it.label)
                if (it.detail.isNotEmpty()) append("  ").append(it.detail)
                append('\n')
            }
        }
    }

    // ════════════════════════════════════════════════════════════════
    // 部署
    // ════════════════════════════════════════════════════════════════

    /**
     * 把 dex / so 从当前 APK 解到 /data/local/tmp，然后以 shell 身份拉起服务端。
     *
     * 幂等：重复执行只会覆盖同一批文件、重启同一个进程。
     * 阻塞（通道 IPC + 解包 + 启动 + 判活），必须放工作线程。
     */
    @JvmStatic
    fun deploy(ctx: Context): Deploy {
        val steps = mutableListOf<Step>()

        // ① 先确认包内确实带了 dex —— 没有的话任何后续动作都没意义，
        //    而且要说清是「构建时没跑 tools/build-shell-server.sh」，
        //    不是设备问题。
        val assetBytes = runCatching {
            ctx.assets.open(ASSET_DEX).use { it.readBytes().size }
        }.getOrNull()
        val hasDex = assetBytes != null && assetBytes >= DEX_MIN_BYTES
        steps += Step(
            "包内 assets/$ASSET_DEX",
            hasDex,
            if (assetBytes == null) "缺这个资产：先跑 tools/build-shell-server.sh 再重新构建 APK"
            else "$assetBytes 字节" + if (!hasDex) "（小于下限，疑似没打进或写坏）" else "",
        )
        if (!hasDex) return Deploy(false, "", steps)

        // ② 通道
        if (!ShellPrivilege.hasAny()) {
            steps += Step("特权通道", false, "没有可用通道，无法写入 /data/local/tmp 也无法启 app_process")
            return Deploy(false, "", steps)
        }

        val apk = ctx.packageCodePath
        val q = ::quote

        // ③ 解出 dex 与 so（外加 chmod：app_process / System.load 都要读权限）
        //
        //    先探 unzip 是否存在：极少数精简 ROM 的 toybox 不带它。那种情况下
        //    命令会因为找不到可执行文件而静默产生 0 字节文件，看起来像"解包成功但
        //    dex 坏了"，排查方向会被带偏 —— 所以显式打一个哨兵出去。
        val extract = buildString {
            append("command -v unzip >/dev/null 2>&1 || echo __NO_UNZIP__; ")
            append("unzip -o -p ").append(q(apk)).append(' ').append(q("assets/$ASSET_DEX"))
            append(" > ").append(DEX_REMOTE).append(" 2>/dev/null; ")
            append("chmod 644 ").append(DEX_REMOTE).append(" 2>/dev/null; ")
            append("unzip -o -p ").append(q(apk)).append(' ').append(q(ASSET_SO))
            append(" > ").append(SO_REMOTE).append(" 2>/dev/null; ")
            append("chmod 644 ").append(SO_REMOTE).append(" 2>/dev/null; ")
            append("ls -l ").append(DEX_REMOTE).append(' ').append(SO_REMOTE).append(" 2>&1")
        }
        val ex = ShellPrivilege.exec(extract, 60_000)
        if (ex.output.contains("__NO_UNZIP__")) {
            steps += Step(
                "解包到 /data/local/tmp",
                false,
                "设备上找不到 unzip（精简 ROM 的 toybox 未带）。可用 root 通道直接 cp，或改用 USB ADB 手动 push。",
            )
            return Deploy(false, ex.via, steps)
        }
        val dexOk = ex.ok && Regex("""seltran-server\.dex""").containsMatchIn(ex.output) &&
            !ex.output.contains("No such file")
        steps += Step(
            "解包到 /data/local/tmp",
            dexOk,
            ex.output.lineSequence().firstOrNull { it.contains("seltran-server.dex") }
                ?.trim()?.take(120) ?: ex.output.take(160).replace('\n', ' '),
        )

        // so 缺失不算致命：服务端 Terminal 有 PIPE 降级路径，会在输出里
        // **显式标注**「PTY 不可用」。所以这里只如实记一行，不中断部署。
        val soOk = ex.output.contains("libseltran_pty.so")
        steps += Step(
            "PTY native 库",
            soOk,
            if (soOk) "已就位（交互式终端可用）"
            else "未解出（服务端会走 PIPE 降级，交互式程序退化为非交互，输出里会标注）",
        )

        // ④ 拉起。必须 setsid + 三重重定向：
        //    · setsid：通道是等命令返回的，前台阻塞会一直挂着；脱离会话才能后台常驻；
        //    · stdin 接 /dev/null：**这一条是保命的**。通道（尤其 Shizuku 的 newProcess）
        //      给的 stdin 是一条我们永不写入的管道，被拉起的 app_process 会继承它；
        //      只要服务端那边有任何一次读（终端回显、REPL），就会永久挂在这个管道上，
        //      而通道侧的读端也跟着不释放 —— 表现是「Shizuku 卡死 / 命令一直执行中」。
        //    · stdout 重定向到文件而不是 /dev/null —— 服务端的日志是 `System.out`
        //      （不是 logcat！它没走 android.util.Log，理由见 ServerMain.Log 注释），
        //      丢掉就再也没法查为什么起不来。留着 tail 一行就能定位。
        val launch = "CLASSPATH=" + DEX_REMOTE +
            " setsid app_process /system/bin --nice-name=" + NICE_NAME + " " + MAIN_CLASS +
            " </dev/null >" + LOG_REMOTE + " 2>&1 &"
        val lr = ShellPrivilege.exec(launch, 20_000)
        steps += Step("启动 app_process", lr.ok, if (lr.ok) "" else lr.output.take(160).replace('\n', ' '))

        // ⑤ 判活：sleep 给 dex2oat/类加载一点时间，再看进程在不在
        val check = ShellPrivilege.exec(
            "sleep 2; ps -A -o PID,NAME 2>/dev/null | grep " + NICE_NAME + " | head -3",
            20_000,
        )
        val alive = check.ok && check.output.contains(NICE_NAME)
        steps += Step(
            "进程存活",
            alive,
            if (alive) check.output.trim().lineSequence().first().take(80)
            else "没看到 $NICE_NAME 进程，服务端日志见 $LOG_REMOTE（可用 shelluid serverlog 直接看）",
        )

        return Deploy(alive, ex.via.ifEmpty { lr.via }, steps)
    }

    // ════════════════════════════════════════════════════════════════
    // 状态与停止
    // ════════════════════════════════════════════════════════════════

    /** 只读检查：文件在不在、进程在不在、Binder 有没有连上。 */
    @JvmStatic
    fun status(ctx: Context): List<Step> {
        val out = mutableListOf<Step>()

        val apkAsset = runCatching { ctx.assets.open(ASSET_DEX).use { it.readBytes().size } }.getOrNull()
        out += Step(
            "包内 dex",
            apkAsset != null && apkAsset >= DEX_MIN_BYTES,
            apkAsset?.let { "$it 字节" } ?: "缺 assets/$ASSET_DEX",
        )

        val bridged = runCatching { com.seltran.shell.kit.engine.ShellBridgeProvider.isConnected() }
            .getOrDefault(false)
        out += Step(
            "Binder 通道",
            bridged,
            if (bridged) "已连上服务端" else "未连上（服务端没启动，或 App 进程被重启过）",
        )

        if (!ShellPrivilege.hasAny()) {
            out += Step("特权通道", false, "无可用通道，无法查询设备侧文件与进程")
            return out
        }

        val r = ShellPrivilege.exec(
            "ls -l " + DEX_REMOTE + " 2>&1; " +
                "ps -A -o PID,NAME 2>/dev/null | grep " + NICE_NAME + " | head -3",
            20_000,
        )
        val text = r.output
        val fileOk = text.contains("seltran-server.dex")
        out += Step("设备侧 dex", fileOk, if (fileOk) "已就位" else "未就位（跑 shelluid deploy）")
        val alive = text.contains(NICE_NAME)
        out += Step("服务端进程", alive, if (alive) "运行中" else "未运行")
        return out
    }

    /** 服务端 stdout 的尾部若干行 —— 起不来时唯一的排查依据。 */
    @JvmStatic
    fun tailLog(lines: Int = 25): String {
        if (!ShellPrivilege.hasAny()) return "无可用通道，读不了 $LOG_REMOTE"
        val n = lines.coerceIn(5, 200)
        val r = ShellPrivilege.exec(
            "if [ -f " + LOG_REMOTE + " ]; then wc -l < " + LOG_REMOTE + "; " +
                "tail -n " + n + " " + LOG_REMOTE + "; else echo 0; echo '（还没有日志文件，说明服务端一次都没启动成功过）'; fi",
            20_000,
        )
        return r.output
    }

    /** 停掉服务端进程（下次 deploy 会重新拉起）。 */
    @JvmStatic
    fun stop(): Step {
        if (!ShellPrivilege.hasAny()) return Step("停止", false, "无可用通道")
        val r = ShellPrivilege.exec(
            "pkill -f " + MAIN_CLASS + " 2>/dev/null; sleep 1; " +
                "ps -A -o NAME 2>/dev/null | grep -c " + NICE_NAME,
            20_000,
        )
        val left = r.output.trim().lineSequence().lastOrNull()?.toIntOrNull() ?: -1
        return Step("停止", r.ok && left == 0, if (left == 0) "已结束" else "仍有 $left 个进程（可能权限不足）")
    }

    // ════════════════════════════════════════════════════════════════

    /** 单引号包裹并转义 —— 路径里可能有空格，裸拼会被 shell 拆开。 */
    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
