package com.chengyan.app.net

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.chengyan.app.ChengYanApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 后台虚拟屏 —— 对齐 ZorvAI 的那一套，只有一条建屏路径。
 *
 * <h3>这块屏的用途（唯一用途）</h3>
 * 「AI 在用户看不见的独立屏上操作**真实应用**」，用户通过桌面浮窗或设置页预览看它在干什么。
 * 屏里跑的是微信 / 设置 / 浏览器这些第三方应用，**不是本 App 的任何界面**。
 *
 * <h3>三条硬规则（ZorvAI 设备实测结论，照抄不要自己发挥）</h3>
 *  1. **建屏零特权**：App 进程内 `DisplayManager.createVirtualDisplay`（API 34 起公开）。
 *  2. **拉应用要特权**：`am start --display N -n <component>` 必须经 shell 级通道
 *     （Shizuku / 无线调试 ADB / USB / Root 任一），并且**必须回读落点** ——
 *     `am` 退出码 0 不等于落在虚拟屏（目标应用在主屏已有 task 时会被带到前台并打印
 *     "Activity not started, intent has been delivered to currently running top-most instance"，
 *     退出码仍是 0）。不回读就会「假成功」。
 *  3. **输入只有一条路**：`input -d <displayId> tap/swipe/keyevent/text`，坐标基于**该屏自身像素**。
 *     虚拟屏上的按键与文本没有别的可达路径。
 *
 * <h3>已删除的东西（不要再加回来）</h3>
 *  - 往屏里拉本 App 的「探针页」证明有画面 —— 屏里应该出现真实应用，不是自己的界面；
 *  - Shizuku AIDL 服务内建屏、app_process 常驻进程建屏 —— 那是另一套玩法，与本功能无关，
 *    且必然与主路径打架（各自造帧、各自算尺寸）。
 */
object VirtualScreenManager {

    data class Info(val id: Int, val w: Int, val h: Int, val dpi: Int)

    /** 当前屏状态（UI 与工具共用）。 */
    data class UiState(
        val ready: Boolean = false,
        val displayId: Int = -1,
        /** 最上层 Activity 完整类名（判断 AI 走到哪一步）。 */
        val topActivity: String? = null,
        /** 最近一次失败原因，非空时界面应显示。 */
        val error: String? = null,
        /** 当前引擎：只可能是 APP（进程内建屏）或 NONE。 */
        val engine: Engine = Engine.NONE,
        /** 画面来源说明。 */
        val frameSource: String = "无",
    )

    enum class Engine(val label: String) {
        /** App 进程内建屏（ZorvAI 同款，API 34+）：建屏/取帧/挂预览全零特权。 */
        APP("应用内建屏"),
        NONE("未就绪"),
    }

    /** 空闲回收阈值：10 分钟没被任何操作碰过就释放（ZorvAI 的口径）。 */
    private const val IDLE_RECLAIM_MS = 10 * 60 * 1000L

    @Volatile private var engine: Engine = Engine.NONE
    @Volatile private var lastError: String? = null

    private val frameScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var reclaimJob: Job? = null

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** 屏画面缩略帧（预览兜底用；主路径是 SurfaceView 直接挂 Surface）。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    val lastErrorReason: String? get() = lastError
    val isReady: Boolean get() = engine != Engine.NONE
    val displayId: Int get() = AppVDisplay.displayId
    val currentEngine: Engine get() = engine

    /** 通道矩阵（给设置页显示"开一个就能拉应用"）。 */
    fun channels(): List<PrivilegedShell.Status> = PrivilegedShell.statuses()

    fun frameWidth(): Int = AppVDisplay.width
    fun frameHeight(): Int = AppVDisplay.height

    /** 帧目录（截图落点用）。 */
    private fun frameDir(ctx: Context): File =
        (ctx.getExternalFilesDir(null) ?: ctx.filesDir).apply { mkdirs() }

    // ═══════════════ 生命周期 ═══════════════

    suspend fun create(ctx: Context, w: Int = 0, h: Int = 0, dpi: Int = 0): Info = withContext(Dispatchers.IO) {
        val err = AppVDisplay.create(ctx, w, h, dpi)
        if (err != null) {
            lastError = err
            _state.value = UiState(error = err, engine = Engine.NONE)
            throw IllegalStateException(err)
        }
        engine = Engine.APP
        lastError = null
        val id = AppVDisplay.displayId
        _state.value = UiState(
            ready = true, displayId = id, engine = Engine.APP,
            frameSource = "应用内建屏（零特权）",
        )
        startIdleReclaim(ctx)
        Info(id, AppVDisplay.width, AppVDisplay.height, AppVDisplay.dpi)
    }

    suspend fun destroy(ctx: Context): String = withContext(Dispatchers.IO) {
        runCatching { AppVDisplay.release() }
        engine = Engine.NONE
        reclaimJob?.cancel(); reclaimJob = null
        val old = _frames.value
        _frames.value = null
        old?.recycle()
        _state.value = UiState()
        "虚拟屏已销毁（屏上应用的任务一并结束）"
    }

    suspend fun ensureDisplay(ctx: Context): Info? = withContext(Dispatchers.IO) {
        info(ctx) ?: runCatching { create(ctx) }.getOrNull()
    }

    suspend fun info(ctx: Context): Info? = withContext(Dispatchers.IO) {
        if (AppVDisplay.alive) {
            engine = Engine.APP
            return@withContext Info(AppVDisplay.displayId, AppVDisplay.width, AppVDisplay.height, AppVDisplay.dpi)
        }
        if (engine != Engine.NONE) engine = Engine.NONE
        null
    }

    /** 刷新使用时间（AI 每次操作都调，供空闲回收判定）。 */
    fun touch() = AppVDisplay.touch()

    /** 空闲回收：超过 10 分钟没被使用的屏自动释放，避免长期占系统资源。 */
    fun reclaimIdle(ctx: Context) {
        if (!AppVDisplay.alive) return
        val idle = AppVDisplay.idleMs()
        if (idle >= IDLE_RECLAIM_MS) {
            runCatching { AppVDisplay.release() }
            engine = Engine.NONE
            val mins = IDLE_RECLAIM_MS / 60000
            lastError = "已回收空闲虚拟屏（${mins} 分钟未使用）"
            _state.value = UiState(error = lastError, engine = Engine.NONE)
        }
    }

    private fun startIdleReclaim(ctx: Context) {
        if (reclaimJob?.isActive == true) return
        val app = ctx.applicationContext
        reclaimJob = frameScope.launch {
            while (true) {
                delay(60_000)
                runCatching { reclaimIdle(app) }
            }
        }
    }

    // ═══════════════ 查看器（设置页预览 / 桌面浮窗） ═══════════════

    fun attachViewer(surface: android.view.Surface?, viewerId: String = "settings"): Boolean {
        val ok = AppVDisplay.attachViewer(viewerId, surface)
        if (ok) touch()
        return ok
    }

    fun detachViewer(viewerId: String? = null) = AppVDisplay.detachViewer(viewerId)

    val viewerAttached: Boolean get() = AppVDisplay.viewerAttached

    // ═══════════════ 把真实应用拉进虚拟屏 ═══════════════

    /**
     * 在虚拟屏里启动一个应用（ZorvAI `launchApp` 三步，一步都不能省）。
     *
     * 1. `cmd package resolve-activity --brief -c android.intent.category.LAUNCHER <pkg>`
     *    —— 解析出真实 launcher 组件（`am start` 需要 `-n` 组件名，光给包名在部分 ROM 上落不准）；
     * 2. `am start --display <id> -n <component>` —— 经特权通道跨屏拉起；
     * 3. `dumpsys activity activities` 过滤后**回读落点**，如实三态回报。
     *
     * 为什么不 `monkey -p`：monkey 没有屏幕维度，永远落在真实屏。
     */
    suspend fun launchApp(ctx: Context, pkg: String, activity: String? = null): String =
        withContext(Dispatchers.IO) {
            val clean = pkg.trim()
            if (!Regex("^[a-zA-Z][\\w.]*$").matches(clean)) {
                return@withContext "包名不合法：$pkg（须如 com.android.settings）"
            }
            val info = info(ctx) ?: return@withContext "虚拟屏还没创建：先 create"
            touch()
            if (PrivilegedShell.readyKinds().isEmpty()) {
                return@withContext "虚拟屏已建好（displayId=${info.id}，零特权），但**把应用拉进这块屏**需要一条 shell 级通道。\n" +
                    PrivilegedShell.hint()
            }
            val id = info.id
            // ① 解析 launcher 组件
            val component = when {
                !activity.isNullOrBlank() -> "$clean/${activity.removePrefix("$clean/")}"
                else -> {
                    val resolved = execSafe(
                        "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $clean",
                        15_000,
                    )
                    resolved.lineSequence().map { it.trim() }.lastOrNull { it.contains("/") } ?: ""
                }
            }
            if (component.isBlank() || !component.startsWith("$clean/")) {
                return@withContext "无法解析 $clean 的启动组件（可能未安装，或没有 launcher 入口）。\n" +
                    "解析输出：${component.ifBlank { "（空）" }}"
            }
            // ② 跨屏拉起
            val started = runCatching {
                PrivilegedShell.exec("am start --display $id -n $component", 30_000)
            }.getOrElse {
                return@withContext "拉起失败（通道异常）：${it.message ?: it.javaClass.simpleName}\n" + PrivilegedShell.hint()
            }.trim()
            val tail = started.takeLast(300)
            // ③ 落点回读（退出码 0 ≠ 落在虚拟屏）
            val dump = execSafe(
                "dumpsys activity activities | grep -E '^ *Display #|ActivityRecord'",
                20_000,
            )
            val landed = displaysRunning(clean, dump)
            when {
                landed.isEmpty() -> "已请求把 $clean 拉起到虚拟屏（displayId=$id），但回读里找不到它的任何 ActivityRecord" +
                    "（可能已崩溃/退出，或 dumpsys 读不到）——**本次不构成落点证明**，请用 screenshot 复核屏内画面。\n$tail"
                landed.contains(id) -> "已把 $clean 拉进虚拟屏（displayId=$id，组件 $component），落点已回读确认；主屏不受影响。\n" +
                    "接着用 screenshot 看清界面，再用 tap/swipe/type/key 操作。"
                else -> "拉起**没有**落在虚拟屏：$clean 实际出现在 displayId=${landed.joinToString(",")}（目标是 $id）。\n" +
                    "常见原因：该应用在主屏已有任务，被系统带到前台（am 仍返回 0）。\n" +
                    "可先回主屏桌面（key HOME）再重试，或换一个屏上没有实例的应用。\n$tail"
            }
        }

    /**
     * 解析「某包当前出现在哪些 display」。
     *
     * 输出形态（`dumpsys activity activities`，按屏分组、`Display #<n>` 是分组锚点）：
     * ```
     * Display #0 (activities from top to bottom):
     *     topResumedActivity=ActivityRecord{... u0 com.x/.MainActivity t123}
     * Display #2 (activities from top to bottom):
     *     topResumedActivity=ActivityRecord{... u0 com.y/.MainActivity t494}
     * ```
     * 判据刻意收窄到 `ActivityRecord{` 行 + `包名/` 精确前缀：Task 行里的 `A=10051:com.x`
     * 是 affinity 不是落点。解析不出分组时返回空集 —— 调用方据此报「回读不可用」，绝不据此判成功。
     */
    internal fun displaysRunning(pkg: String, activitiesDump: String): Set<Int> {
        val out = LinkedHashSet<Int>()
        if (pkg.isBlank()) return out
        val header = Regex("""^\s*Display #([0-9]+)""")
        val member = Regex("""(^|[\s:])""" + Regex.escape(pkg) + """/""")
        var current = -1
        for (line in activitiesDump.lineSequence()) {
            val hit = header.find(line)
            if (hit != null) {
                current = hit.groupValues[1].toIntOrNull() ?: -1
                continue
            }
            if (current < 0 || !line.contains("ActivityRecord{")) continue
            if (member.containsMatchIn(line)) out += current
        }
        return out
    }

    /** 可启动应用清单（AI 决定「拉哪个进屏」用）。零特权：本地 PackageManager 查询。 */
    suspend fun launchableApps(ctx: Context, limit: Int = 40): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pm = ctx.packageManager
                val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                        label to pkg
                    }
                    .distinctBy { it.second }
                    .sortedBy { it.first }
                    .take(limit)
            }.getOrDefault(emptyList())
        }

    // ═══════════════ 屏内输入（固定 `input -d`） ═══════════════

    /** 统一入口：所有注入都在 `input -d <displayId>` 上执行，绝不落到主屏。 */
    private suspend fun inject(ctx: Context, vararg argv: String): String {
        val id = info(ctx)?.id ?: return "虚拟屏还没创建：先 create"
        touch()
        if (PrivilegedShell.readyKinds().isEmpty()) {
            return "虚拟屏已建好（displayId=$id），但**往屏里注入输入**需要一条 shell 级通道。\n" + PrivilegedShell.hint()
        }
        val cmd = (listOf("input", "-d", id.toString()) + argv).joinToString(" ")
        val out = runCatching { PrivilegedShell.exec(cmd, 20_000) }.getOrElse {
            return "注入失败（通道异常）：${it.message ?: it.javaClass.simpleName}"
        }.trim()
        return if (out.contains("Error", true) || out.contains("Exception") ||
            out.contains("Unknown", true) || out.contains("not found", true)
        ) "注入失败：${out.lines().take(2).joinToString(" / ")}" else ""
    }

    suspend fun tap(ctx: Context, x: Int, y: Int): String =
        inject(ctx, "tap", x.toString(), y.toString()).ifBlank { "已在虚拟屏点击 ($x,$y)" }

    suspend fun swipe(ctx: Context, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 300): String {
        val d = ms.coerceIn(1, 20_000)
        return inject(
            ctx, "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), d.toString(),
        ).ifBlank { "已在虚拟屏滑动 ($x1,$y1)→($x2,$y2)" }
    }

    suspend fun type(ctx: Context, text: String): String {
        if (text.isEmpty() || text.length > 500) return "text 长度需为 1-500"
        // 单引号包裹 + 内部单引号转义：中文、空格、$&|;()<> 全部安全，不需要逐个 replace
        val quoted = "'" + text.replace("'", "'\\''") + "'"
        return inject(ctx, "text", quoted).ifBlank { "已在虚拟屏输入文本（${text.length} 字）" }
    }

    suspend fun key(ctx: Context, keycode: String): String {
        val code = keyCodeOf(keycode) ?: return "未知按键 $keycode"
        return inject(ctx, "keyevent", code.toString()).ifBlank { "已在虚拟屏发送按键 $keycode" }
    }

    private fun keyCodeOf(name: String): Int? = when (name.trim().uppercase()) {
        "BACK" -> 4; "DEL" -> 67; "ENTER" -> 66; "ESCAPE" -> 111; "TAB" -> 61
        "SPACE" -> 62; "UP" -> 19; "DOWN" -> 20; "LEFT" -> 21; "RIGHT" -> 22
        "HOME" -> 3; "RECENT", "APP_SWITCH" -> 187; "MENU" -> 82
        else -> name.trim().toIntOrNull()
    }

    // ═══════════════ 屏内状态 ═══════════════

    /** 查顶层 Activity：同样过滤后按 displayId 分组解析（dumpsys 原样 40KB+，会截断）。 */
    suspend fun topActivityNow(ctx: Context): String? = withContext(Dispatchers.IO) {
        val id = info(ctx)?.id ?: return@withContext null
        val out = execSafe(
            "dumpsys activity activities | grep -E '^ *Display #|ActivityRecord'",
            20_000,
        )
        var current = -1
        for (line in out.lineSequence()) {
            val hit = Regex("""^\s*Display #([0-9]+)""").find(line)
            if (hit != null) {
                current = hit.groupValues[1].toIntOrNull() ?: -1
                continue
            }
            if (current != id) continue
            val cmp = Regex("""([\w.]+/[\w.$]+)""").find(line)?.groupValues?.get(1) ?: continue
            if (line.contains("ActivityRecord{")) return@withContext cmp
        }
        null
    }

    fun refreshTopActivity() {
        if (!isReady) return
        frameScope.launch {
            val top = runCatching { topActivityNow(ChengYanApp.instance) }.getOrNull()
            _state.value = _state.value.copy(topActivity = top)
        }
    }

    suspend fun topActivity(ctx: Context): String? {
        topActivityNow(ctx)?.let { _state.value = _state.value.copy(topActivity = it) }
        return _state.value.topActivity
    }

    /**
     * 当前画面的粗签名（0=还没画面）。动作前后各取一次即可判断界面是否变化。
     */
    fun frameSignature(): Long = runCatching { AppVDisplay.frameSignature() }.getOrDefault(0L)

    // ═══════════════ 截图 ═══════════════

    /**
     * 后台屏画面 PNG 字节。零特权：直接读 App 自己的 ImageReader；
     * ImageReader 取不到时退 `screencap -d <id>`（任一条 shell 通道）。
     */
    suspend fun screenshotBytes(ctx: Context): ByteArray? = withContext(Dispatchers.IO) {
        AppVDisplay.touch()
        runCatching { AppVDisplay.screenshotPng() }.getOrNull()?.let { return@withContext it }

        val id = info(ctx)?.id ?: return@withContext null
        val tmp = File(frameDir(ctx), "chengyan_vs_shot.png")
        runCatching { PrivilegedShell.exec("screencap -d $id -p ${tmp.absolutePath} 2>&1", 25_000) }
        if (tmp.isFile && tmp.length() > 0) {
            val bytes = runCatching { tmp.readBytes() }.getOrNull()
            runCatching { tmp.delete() }
            if (bytes != null && bytes.isNotEmpty()) return@withContext bytes
        }
        null
    }

    /** 兼容旧调用：落盘到工作区并返回说明文本。 */
    suspend fun screenshot(ctx: Context): String {
        val bytes = screenshotBytes(ctx) ?: return "截图失败：没有画面（确认虚拟屏已创建）"
        val name = "chengyan_vs_${System.currentTimeMillis()}.png"
        val path = com.chengyan.app.data.WorkspaceManager.writeBytes(ctx, name, bytes)
        return "已截图 → $path（${bytes.size / 1024} KB）"
    }

    /** 主屏当前画面（不创建虚拟屏）。 */
    suspend fun screenshotMainScreen(ctx: Context): ByteArray? = withContext(Dispatchers.IO) {
        if (PrivilegedShell.readyKinds().isEmpty()) return@withContext null
        val tmp = File(frameDir(ctx), "chengyan_main_shot.png")
        runCatching { PrivilegedShell.exec("screencap -p ${tmp.absolutePath} 2>&1", 25_000) }
        if (!tmp.isFile || tmp.length() == 0L) return@withContext null
        val bytes = runCatching { tmp.readBytes() }.getOrNull()
        runCatching { tmp.delete() }
        bytes
    }

    /** 特权命令，任何异常都转成空串/错误文本，绝不抛给 UI。 */
    private suspend fun execSafe(cmd: String, timeoutMs: Long): String =
        runCatching { PrivilegedShell.exec(cmd, timeoutMs) }.getOrElse { "" }
}
