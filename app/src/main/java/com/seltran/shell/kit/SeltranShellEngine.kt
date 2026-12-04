package com.seltran.shell.kit

import android.content.Context
import android.util.Log
import com.seltran.shell.kit.engine.Shell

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

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var shell: Shell? = null

    @Volatile
    private var initError: String? = null

    /** 串行化所有命令：Shell 内部状态可变，且长命令不能并发抢锁。 */
    private val lock = Any()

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
        return synchronized(lock) {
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
     */
    fun runLine(line: String): RunResult {
        val s = ensure() ?: return RunResult(
            false,
            "SeltranShell 初始化失败：${initError ?: "未知原因"}\n" +
                "最常见原因是本 ROM 禁止解除隐藏 API 限制（可看 README 的「想真正拿到 signature 权限」一节）。",
        )
        return synchronized(lock) {
            try {
                val raw = s.exec(line)
                val text = raw?.trimEnd().orEmpty()
                val failed = text.startsWith("✘") || text.startsWith("未知命令")
                RunResult(!failed, text.ifBlank { "（无输出）" })
            } catch (t: Throwable) {
                Log.e(TAG, "执行失败: $line", t)
                RunResult(false, "✘ ${t.javaClass.simpleName}: ${t.message}")
            }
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
    fun runForAi(line: String): String {
        val cmd = line.trim()
        if (cmd.isEmpty()) return "错误：命令为空。"
        val head = cmd.split(Regex("\\s+")).firstOrNull()?.lowercase().orEmpty()
        BLOCKED_FOR_AI[head]?.let { why ->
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
        return "$status：`$cmd`\n$body"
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
            append("【SeltranShell 系统能力】工具名 seltranshell，动作 run / help / list。")
            append("它在 App 进程内直接调 Android Binder/AIDL，不 fork 进程、不需要 root 或 adb：")
            append("读写 sysprop、settings 三表、dumpsys 任意服务、直接 transact 任意 binder 方法、")
            append("反射调 framework、注入 input 事件、改分辨率/亮度/夜间模式、查权限与 AppOps、")
            append("强停/启停/授予权限，以及电池/温度/传感器/存储/网络/显示信息。")
            append("\n- 与 linux 工具的区别（别混用）：linux 是 proot 里的 Alpine，管文件与脚本；")
            append("seltranshell 管 Android 系统本身。问「现在什么设置 / 哪个服务 / 什么权限」用 seltranshell；")
            append("问「算一下 / 处理文件 / 跑脚本」用 linux。")
            append("\n- 参数拿不准先 seltranshell help <命令>；不确定有哪些命令用 list。")
            append("\n- 部分命令需要 signature 级权限，普通 App 声明了也拿不到，会如实返回因 UID 被拒 —— ")
            append("这时要告诉用户这条路走不通，不要换个说法假装成功。")
            append("\n- 不要用 seltranshell 跑 watch / propwatch / death：它们是长驻命令，会被拒绝。")
            if (names.isNotEmpty()) {
                append("\n- 已注册命令：").append(names.joinToString(" "))
            }
        }
    }
}
