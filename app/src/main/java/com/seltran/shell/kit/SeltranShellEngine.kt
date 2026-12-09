package com.seltran.shell.kit

import android.content.Context
import android.util.Log
import com.seltran.shell.kit.engine.Shell
import java.util.concurrent.TimeUnit

/**
 * SeltranShell —— 跑在 App 进程内的系统 shell。
 *
 * ## 它和内置 Linux 终端（`linux` 工具 / 终端页）不是一回事
 *
 * - 内置 Linux：proot 拉起一个 Alpine 用户态，命令是 **Linux 的**（ls/cat/apk…），
 *   碰不到 Android 系统服务。
 * - SeltranShell：不 fork 任何进程，命令**直接调 Android 的 Binder / AIDL**，
 *   看到的是设备真实的系统状态（sysprop / settings / dumpsys / service / binder），
 *   所以不需要 root、不需要 adb shell，也没有 `Runtime.exec`。
 *
 * 两条路互补：想在手机上跑脚本用 Linux；想读写系统设置、看服务、注入输入事件
 * 用 SeltranShell。系统提示词里已写明分工，避免模型混用。
 *
 * ## 为什么持有一份 applicationContext
 *
 * 工具分发入口 `Tools.execute(name, args)` 只有名字和参数、没有 Context，
 * 而引擎构造必须要 Context。这里沿用工程里 `LinuxBridge.init(appContext)` 的既有约定：
 * 启动时注入一次，之后各处直接调用。存的是 applicationContext，不会泄漏 Activity。
 *
 * ## 线程模型
 *
 * [Shell] 内部有可变状态（历史、别名、变量、SharedPreferences 写），**不是线程安全的**。
 * 所以这里用一把锁把所有命令串行化；且所有入口都不在主线程执行
 * （Settings / PackageManager 调用是跨进程 IPC，长命令能轻松超过 ANR 阈值）。
 *
 * ## AI 侧的额外约束
 *
 * [BLOCKED_FOR_AI] 里的命令是长驻/交互式的。对 AI 直接拒绝并说明该换什么命令 ——
 * 不用"超时后放弃"，因为超时之后那个线程还在跑，会把后续命令全堵在这把锁上。
 */
object SeltranShellEngine {

    private const val TAG = "SeltranShell"

    /** AI 侧单次回传上限。终端页不受限（人看得到滚动）。 */
    private const val MAX_AI_CHARS = 12_000

    /** 一次执行结果。 */
    data class RunResult(val ok: Boolean, val output: String)

    /**
     * 对 AI 拒绝的命令 → 该改用什么的建议。
     *
     * 判据不是"危险"而是"不会返回"：watch 在循环里自我刷新、death 挂 Binder 死亡回调、
     * sleep 直接把调用链堵住。这些在交互终端里合理，在工具调用里只会把会话拖死。
     */
    private val BLOCKED_FOR_AI = mapOf(
        "watch" to "watch 是长驻刷新（不返回），用于交互终端。要看即时状态请直接跑一次性命令，如 ps / dumpsys / sysinfo。",
        "propwatch" to "propwatch 是长驻轮询。要看当前值请用 sysprop get <键>。",
        "death" to "death 要等 Binder 死亡回调，可能永不返回。",
        "sleep" to "sleep 会阻塞整条工具调用链，直接连续调用下一条即可。",
        "clear" to "clear 只对终端界面有意义，对 AI 无输出。",
    )

    /**
     * 即使是人在终端前，也要拒绝的命令 —— 它们可能**永不返回**。
     *
     * watch / sleep 不在此列：watch 起后台线程后立刻返回，sleep 上限 60 秒，
     * 在交互终端里都合理。propwatch 是条件变量上死等，death 等 Binder 死亡回调，
     * 两者都可能一辈子不返回，一旦占住引擎锁，整页就废了。
     */
    private val HARD_BLOCK_FOR_UI = setOf("propwatch", "death")

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var shell: Shell? = null

    @Volatile
    private var initError: String? = null

    /**
     * 串行化所有命令：Shell 内部状态可变，且长命令不能并发抢锁。
     *
     * 用 ReentrantLock 而不是 `synchronized` —— 后者不可中断，
     * 一条卡死的命令会让这把锁永久不可用（见 [runLine] 的注释）。
     */
    private val lock = java.util.concurrent.locks.ReentrantLock()

    /** 初始化用的独立锁：避免初始化慢的时候把命令锁也占住。 */
    private val initLock = Any()

    /**
     * 等锁最多多久。
     *
     * 必须**大于**单条命令的最长超时（重型服务 90 秒，见 PipeTransact.timeoutFor），
     * 否则一条正常但慢的 `dumpsys activity` 还在跑时，用户手快点了第二条，
     * 会立刻收到「上一条还没结束」——那是误报。
     *
     * 这个上限存在的意义只是：万一某条命令绕过了 PipeTransact 的超时（比如第三方
     * 阻塞调用），也不至于让页面永久卡住。
     */
    private const val LOCK_WAIT_MS = 100_000L

    /** 初始化失败的原因（成功则为 null），UI 用来如实展示为什么不可用。 */
    val lastInitError: String? get() = initError

    /** 由 App 启动时注入（对齐 `LinuxBridge.init` 的约定）。可重复调用。 */
    fun init(context: Context) {
        appCtx = context.applicationContext
    }

    /**
     * 拿到引擎实例（首次调用会做 HiddenApi 解除 + 注册 80 余条命令）。
     *
     * 必须在后台线程调用：构造过程会读 SharedPreferences、反射 framework 类。
     * 失败不抛给调用方，而是记在 [lastInitError] 并返回 null —— 让上层决定怎么提示。
     */
    fun ensure(): Shell? {
        shell?.let { return it }
        val ctx = appCtx ?: run {
            initError = "未注入 Context（App 未完成启动初始化）"
            return null
        }
        return synchronized(initLock) {
            shell?.let { return it }
            try {
                val s = Shell(ctx)
                shell = s
                initError = null
                Log.i(TAG, "引擎就绪，已注册 ${s.commands().size} 条命令")
                s
            } catch (t: Throwable) {
                initError = "${t.javaClass.simpleName}: ${t.message}"
                Log.e(TAG, "引擎初始化失败", t)
                null
            }
        }
    }

    /**
     * 执行一行命令（可含 `;` 串联与 `|` 管道），返回是否成功 + 输出。
     *
     * `ok` 的判据：引擎抛异常 / 输出以 `✘` 开头 / 未知命令 → false。
     * 这个判据来自引擎自己的错误格式（`Shell.run` 里统一以 "✘ " 打头），不是猜的。
     *
     * 🔴 锁必须能超时（真机故障 2026-12-05）。
     *    原来是 `synchronized(lock)` —— 不可中断。只要有一条命令永不返回
     *    （例如服务端 dump 挂住），这把锁就被永久占住，之后**所有**命令
     *    （包括 UI 的 priv / 自检 / 通道刷新）全部排队卡死，界面永远显示
     *    「执行中」，只能杀进程重进。改 ReentrantLock + tryLock(超时)：
     *    等不到就直接返回「上一条还没结束」，界面能自己恢复，用户也能重试。
     */
    fun runLine(line: String): RunResult = runLineTimed(line, LOCK_WAIT_MS)

    private fun runLineTimed(line: String, lockWaitMs: Long): RunResult {
        val s = ensure() ?: return RunResult(
            false,
            "SeltranShell 初始化失败：${initError ?: "未知原因"}\n" +
                "最常见原因是本 ROM 禁止解除隐藏 API 限制（可看 README 的「想真正拿到 signature 权限」一节）。",
        )
        val acquired = try {
            lock.tryLock(lockWaitMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquired) {
            return RunResult(
                false,
                "✘ 上一条命令还没结束（已等 ${lockWaitMs / 1000} 秒）\n" +
                    "  · 多半是那条命令卡在某个系统服务里没返回\n" +
                    "  · 可以直接再点一次重试；如果一直这样，杀掉 App 重进即可\n" +
                    "  · 想避开这类命令：不要 dump 那些不回数据的服务，用 exec 走 shell 通道更稳",
            )
        }
        return try {
            val raw = s.exec(line)
            val text = raw?.trimEnd().orEmpty()
            val failed = text.startsWith("✘") || text.startsWith("未知命令")
            RunResult(!failed, text.ifBlank { "（无输出）" })
        } catch (t: Throwable) {
            Log.e(TAG, "执行失败: $line", t)
            RunResult(false, "✘ ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            lock.unlock()
        }
    }

    /**
     * AI 工具入口：在 [runLine] 之上加三道闸。
     *
     * 1. 长驻命令拒绝（见 [BLOCKED_FOR_AI]）；
     * 2. 输出截断到 [MAX_AI_CHARS]，头尾各留一半 —— 系统命令输出常是
     *    "一大段头部 + 关键结论在尾部"，只留头会丢掉最后的状态行；
     * 3. 无论成败都带上命令原文，便于模型回看自己是不是参数写错了。
     */
    /**
     * 这条命令是不是长驻/阻塞型（不该在交互路径上跑）。
     *
     * 对 AI 由 [runForAi] 直接拒绝；对**页面**同样要挡 ——
     * 页面原先直接调 [runLine] 绕过了这张表，于是在输入框敲 `watch`
     * 会真的进循环、`sleep 60` 会真的卡 60 秒，界面就一直「执行中」。
     *
     * @return 拒绝理由；可以执行则返回 null
     */
    fun blockedReason(cmd: String): String? {
        val head = cmd.trim().split(Regex("\\s+")).firstOrNull()?.lowercase().orEmpty()
        if (head.isEmpty()) return null
        // watch stop 是合法的一次性调用，要放行
        if (head == "watch" && cmd.trim().split(Regex("\\s+")).getOrNull(1) == "stop") return null
        return BLOCKED_FOR_AI[head]
    }

    /**
     * 这条命令是不是长驻/阻塞型。
     *
     * 两档语义，别混：
     *   - 对 **AI**：整张 [BLOCKED_FOR_AI] 都拒绝 —— 工具调用链等不起，一个 sleep 60
     *     就能把整轮对话拖住，而且事后没有任何输出价值。
     *   - 对**交互页面**：只拒绝真会**永不返回**的（propwatch 轮询、death 等 Binder
     *     死亡回调）。watch 虽然叫"循环"但它是起后台线程后立刻返回，
     *     sleep 被限制在 1~60 秒，两者在终端里都是合理的，不该拦。
     *
     * 页面原先直接调 [runLine]，完全没有这道检查，于是 propwatch 一点
     * 就把引擎锁永久占住、界面永远「执行中」。
     *
     * @param interactive true = 人坐在终端前，false = AI 工具调用
     * @return 拒绝理由；可以执行则返回 null
     */
    fun blockedReason(cmd: String, interactive: Boolean): String? {
        val parts = cmd.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val head = parts.firstOrNull()?.lowercase().orEmpty()
        if (head.isEmpty()) return null
        // watch stop 是合法的一次性调用，放行
        if (head == "watch" && parts.getOrNull(1) == "stop") return null
        if (interactive && head !in HARD_BLOCK_FOR_UI) return null
        return BLOCKED_FOR_AI[head]
    }

    fun runForAi(line: String): String {
        val cmd = line.trim()
        if (cmd.isEmpty()) return "错误：命令为空。"
        blockedReason(cmd, interactive = false)?.let { why ->
            return "已拒绝执行 `$cmd`：$why"
        }
        val r = runLine(cmd)
        val body = if (r.output.length <= MAX_AI_CHARS) r.output else {
            val half = MAX_AI_CHARS / 2
            r.output.take(half) +
                "\n\n…[中间省略 ${r.output.length - MAX_AI_CHARS} 字符]…\n\n" +
                r.output.takeLast(half)
        }
        val status = if (r.ok) "成功" else "失败"
        // 权限被 uid 拒是**最容易误判**的一种失败：模型常把它当成"命令写错了"反复改参数。
        // 这里直接把它翻译成下一步该做什么（要么 exec 走通道，要么 priv grant 补权限）。
        val hint = if (!r.ok && looksLikeUidDenial(r.output)) {
            "\n\n[提示] 这是被本 App 的 uid 拒绝的（不是参数写错）。两条出路：\n" +
                "  1) 用 `exec <同一件事的 shell 命令>` 借 Shizuku / root / 无线调试 ADB 以 shell 身份执行；\n" +
                "  2) 用 `priv grant` 补授宿主权限（DUMP / WRITE_SECURE_SETTINGS / READ_LOGS 等），补完再跑一次。\n" +
                "  当前通道：" + com.seltran.shell.ShellPrivilege.describe()
        } else ""
        return "$status：`$cmd`\n$body$hint"
    }

    /** 输出像不像「权限不够」。只认那几种真会出现的字样，不做宽泛的 contains。 */
    private fun looksLikeUidDenial(out: String): Boolean {
        val s = out.lowercase()
        return s.contains("securityexception") ||
            s.contains("permission denied") ||
            s.contains("requires android.permission") ||
            (s.contains("neither user") && s.contains("nor current process has"))
    }

    /** 命令清单（名称 + 一句话说明）。首次调用会初始化引擎，请放在后台线程。 */
    fun commandList(): List<Pair<String, String>> {
        val s = ensure() ?: return emptyList()
        return s.commands().values.map { it.name() to it.desc() }
    }

    /** 单条命令的完整用法。 */
    fun helpFor(name: String): String {
        val s = ensure() ?: return "SeltranShell 不可用：${initError ?: "未知原因"}"
        return try {
            s.helpFor(name)
        } catch (t: Throwable) {
            "取用法失败：${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** 全部命令的速查表。 */
    fun helpText(): String {
        val s = ensure() ?: return "SeltranShell 不可用：${initError ?: "未知原因"}"
        return try {
            s.helpText()
        } catch (t: Throwable) {
            "取帮助失败：${t.javaClass.simpleName}: ${t.message}"
        }
    }

    // ════════════════════════════════════════════════════════════════
    // 提权接线（Shizuku / root / 无线调试 ADB / 常驻服务）
    // ════════════════════════════════════════════════════════════════

    /**
     * 五条提权通道的现状。**阻塞**（含回环 connect 与 su 探测），只能在工作线程调用。
     */
    fun privilegeChannels(): List<com.seltran.shell.ShellPrivilege.Channel> =
        com.seltran.shell.ShellPrivilege.channels()

    /** 一行摘要：`Shizuku + 无线ADB 可用` / `无可用特权通道`。 */
    fun privilegeSummary(): String = com.seltran.shell.ShellPrivilege.describe()

    /** 宿主权限现状（一条一条，含补不了的那些）。 */
    fun hostPermissions(): List<com.seltran.shell.ShellPrivilege.PermRow> {
        val ctx = appCtx ?: return emptyList()
        return com.seltran.shell.ShellPrivilege.hostPermissions(ctx)
    }

    /** 经通道补授宿主权限；逐条回传成败。阻塞（跨进程 IPC），工作线程调用。 */
    fun grantHostPermissions(): List<com.seltran.shell.ShellPrivilege.GrantResult> {
        val ctx = appCtx ?: return emptyList()
        return com.seltran.shell.ShellPrivilege.grantHost(ctx)
    }

    /** 进程内自检：哪几项权限实际被 uid 拦住。阻塞，工作线程调用。 */
    fun selfCheck(): List<com.seltran.shell.ShellPrivilege.Probe> =
        com.seltran.shell.ShellPrivilege.selfCheck()

    /**
     * AI 侧：以通道身份执行一条 shell 命令。
     *
     * 与 [runForAi] 的区别只在**身份**：这里是 shell(2000)/root(0)，那边是本 App uid。
     * 输出里必须带上实际跑成的通道名 —— 同一个 `rm` 在 uid 2000 与 uid 0 下结论不同，
     * 谎报身份会让人误判权限边界。
     */
    fun execPrivilegedForAi(cmd: String): String {
        val c = cmd.trim()
        if (c.isEmpty()) return "错误：命令为空。"
        val r = com.seltran.shell.ShellPrivilege.exec(c)
        return if (r.ok) {
            val body = if (r.output.length <= MAX_AI_CHARS) r.output else {
                val half = MAX_AI_CHARS / 2
                r.output.take(half) + "\n\n…[中间省略 ${r.output.length - MAX_AI_CHARS} 字符]…\n\n" + r.output.takeLast(half)
            }
            "成功：`$c`（通道：${r.via}）\n$body"
        } else {
            "失败：`$c`（没有任何特权通道能执行）\n" + r.output
        }
    }

    /** AI 侧：通道状态文本。 */
    fun privilegeStatusForAi(): String {
        val rows = privilegeChannels()
        if (rows.isEmpty()) return "通道探测失败（可能是 su 探测或 Shizuku 未安装导致的异常，详见 logcat）"
        return buildString {
            append("提权通道（任意一条可用即可，不需要同时开）：\n")
            rows.forEach { c ->
                append(if (c.ready) "✔ " else "· ").append(c.label)
                append("：").append(if (c.ready) "可用" else "不可用")
                append(" — ").append(c.detail).append('\n')
            }
            append("\n当前：").append(privilegeSummary())
        }.trimEnd()
    }

    /** AI 侧：补授宿主权限。 */
    fun grantHostForAi(): String {
        if (!com.seltran.shell.ShellPrivilege.hasAny()) {
            return "没有任何提权通道，无法补授。\n" + com.seltran.shell.ShellPrivilege.hint()
        }
        val rows = grantHostPermissions()
        if (rows.isEmpty()) return "未注入 Context 或没有可补权限"
        val ok = rows.filter { it.ok }
        val bad = rows.filterNot { it.ok }
        return buildString {
            append("宿主权限补授：成功 ").append(ok.size).append(" 项")
            if (ok.isNotEmpty()) append("（").append(ok.joinToString { it.name }).append("）")
            if (bad.isNotEmpty()) {
                append("；失败 ").append(bad.size).append(" 项：")
                bad.forEach { append("\n  · ").append(it.name).append(" — ").append(it.detail) }
            }
        }
    }

    /** 历史（最近 200 条，持久化在 prefs）。 */
    fun history(): List<String> {
        val s = ensure() ?: return emptyList()
        return try {
            s.history().toList()
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /**
     * 系统提示词里的能力段。
     *
     * 只写"是什么 + 什么时候用 + 怎么调"，不罗列参数细节 —— 模型需要细节时
     * 用 `seltranshell help <命令>` 自查（工具已支持）。
     *
     * 🔴 这里**绝不调用 ensure()**：提示词是在主线程拼的（ChatViewModel.historyUpTo），
     * 而构造 Shell 要反射 framework、读 SharedPreferences，放主线程会卡住发送。
     * 引擎已就绪就顺带列出命令名；还没初始化就只给能力描述，不影响可用性。
     */
    fun promptSection(): String {
        val names = shell?.commands()?.values?.map { it.name() }.orEmpty()
        return buildString {
            append("【SeltranShell 系统能力】工具名 seltranshell，动作 run / help / list / exec / priv。")
            append("它在 App 进程内直接调 Android Binder/AIDL，不 fork 进程、不需要 root 或 adb：")
            append("读写 sysprop、settings 三表、dumpsys 任意服务、直接 transact 任意 binder 方法、")
            append("反射调 framework、注入 input 事件、改分辨率/亮度/夜间模式、查权限与 AppOps、")
            append("强停/启停/授予权限，以及电池/温度/传感器/存储/网络/显示信息。")
            append("\n- 与 linux 工具的区别（别混用）：linux 是 proot 里的 Alpine，管文件与脚本；")
            append("seltranshell 管 Android 系统本身。问「现在什么设置 / 哪个服务 / 什么权限」用 seltranshell；")
            append("问「算一下 / 处理文件 / 跑脚本」用 linux。")
            append("\n- 参数拿不准先 seltranshell help <命令>；不确定有哪些命令用 list。")
            append("\n- 三条通道，按需选，别乱用：")
            append("\n  ① action=run（默认）：进程内直调，身份 = 本 App。**看到的权限边界是真的**，")
            append("但 signature 级权限（DUMP / WRITE_SECURE_SETTINGS / READ_LOGS）必然被拒。")
            append("\n  ② action=exec：借 Shizuku / root / 无线调试 ADB，以 shell(2000) 或 root(0) 身份")
            append("跑真正的 shell 命令。要把事**做成**（改安全设置、logcat、动别的应用、读别人私有目录）用它；")
            append("返回里会写明实际是哪条通道跑成的，转述时不要省略。")
            append("\n  ③ action=priv：子命令 channels（看通道状态）/ grant（补授宿主权限）/ perms（权限现状）/ check（自检）。")
            append("\n- 遇到「SecurityException / permission denied / neither user … nor current process has …」，")
            append("**不要反复改参数重试**。先 action=priv name=channels 看有没有通道：有 → 改用 exec；")
            append("没有 → 直接告诉用户需要打开哪一条（Shizuku 授权 / 无线调试配对 / root），")
            append("并说明这是他设备侧要开的东西，不是 App 的问题。")
            append("\n- 不要用 seltranshell 跑 watch / propwatch / death：它们是长驻命令，会被拒绝。")
            append("\n- 几个易踩的口径，照这些说就不会错：")
            append("\n  · dumpsys 的服务名**大小写敏感**，但命令已自动容错（忽略大小写 → 别名 → 唯一模糊匹配），")
            append("并在输出首行注明替换了哪个名字。拿不到时它给的是判定报告（是名字错还是取句柄失败），")
            append("把这句判定直接转述给用户，不要说成「权限不足」。")
            append("\n  · 「设置表能不能写」只有 `diag write` 的实测结果可信（真写临时键→读回→删除）。")
            append("diag quick/full 也会带上这段实测。**不许**用权限位/权限数量推断可写性 —— ")
            append("实测过半机器上权限位是 GRANTED 但 SettingsProvider 仍拒写。")
            append("\n  · 刷新率分三个数：当前此刻（会随画面变化）、当前模式、峰值能力（固定值）。")
            append("用户问「多少赫兹」先反问他要比哪个；两次跑出不同数字不是 bug。")
            append("\n  · find 的多个关键字是 AND，域可写可不写；provider call 的方法名不分大小写；")
            append("`provider query` 的第 3 个位置是列、第 4 个是过滤条件（`name=xxx` 会自动转占位符）。")
            append("\n  · reflect 在 Android 14+ 可能只列出字段名读不出值（ReflectionGuard）；")
            append("reflect call 只调**静态**方法，实例方法要用 reflect new + reflect inst。")
            append("\n  · 取值返回 0 要先区分「真是 0」和「读失败的默认值」：audio vol 会明确标注，别自己猜。")
            append("\n  · 谈「某能力有没有权限」先看是哪一个口径，三者不可混：")
            append("\n      ① `perm faces` —— 按能力面列出「声明/未声明 / 自检结果 / AppOps 操作码」，")
            append("这才是「相机、麦克风、悬浮窗」这类面的正确入口。")
            append("\n      ② `perm self` —— 只列 **manifest 已声明**的权限，每行标了真实 protectionLevel。")
            append("\n      ③ 未声明 ≠ 被拒绝：没申请过的权限 checkSelfPermission 必然 DENIED。")
            append("不要说成「系统不给」。appop 类（WRITE_SETTINGS / PACKAGE_USAGE_STATS）")
            append("必须用 `appops check <OPSTR>`，checkSelfPermission 对它不作数。")
            append("\n  · `save` 只接受**单层文件名**（不能含 / \\ 或 ..），想存子目录用 shelluid exec 或 linux 工具。")
            append("\n  · `intent` 打开网页/文件必须带 `d:<uri>`，要指定类型再加 `t:<mime>`，")
            append("加 flag 用 `F:0x…`。d: 与 t: 会合并成 setDataAndType —— 单独 setData/setType 会互相清掉。")
            if (names.isNotEmpty()) {
                append("\n- 已注册命令：").append(names.joinToString(" "))
            }
        }
    }
}
