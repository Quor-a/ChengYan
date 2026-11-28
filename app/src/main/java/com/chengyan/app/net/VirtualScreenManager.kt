package com.chengyan.app.net

import android.content.Context
import com.chengyan.app.ChengYanApp
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * 后台虚拟屏 —— 真实机制（对齐 zorv AI / Mika）：
 * Shizuku AIDL UserService（shell uid 特权进程）里 createVirtualDisplay，
 * 画面经 Surface 回到本进程 ImageReader —— 截图不走无障碍/screencap，注入走 InputManager。
 * 特权服务不可用时回退旧的 app_process VdHelper + input/screencap --display 通道（ADB/root/shizuku exec）。
 */
object VirtualScreenManager {

    data class Info(val id: Int, val w: Int, val h: Int, val dpi: Int)

    /**
     * 管理界面需要的屏状态快照（移植自 ZorvAI QuroVirtualScreen.UiState，去品牌化）。
     * UI 通过 [state] / [frames] 两个流观察后台屏，画中画/管理页据此显示。
     */
    data class UiState(
        val ready: Boolean = false,
        val displayId: Int = -1,
        /** 当前最上层 Activity 完整类名（判断 AI 走到哪一步）。 */
        val topActivity: String? = null,
        /** 最近一次失败原因，非空时界面应显示。 */
        val error: String? = null,
    )

    @Volatile private var display: AgentDisplay? = null
    @Volatile private var awakeThread: Thread? = null
    @Volatile private var lastError: String? = null
    // 帧收集用独立长期作用域：不能继承 withContext(IO) 的 Job（返回后即被取消，帧流收不到）
    private val frameScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Default
    )
    @Volatile private var frameJob: kotlinx.coroutines.Job? = null

    private val _state = MutableStateFlow(UiState())
    /** 屏状态（是否就绪、屏号、当前 Activity、错误），供 UI 观察。 */
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** 后台屏实时画面（宽 ≤360 的缩略帧），供管理页/画中画显示。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    val lastErrorReason: String? get() = lastError
    val isReady: Boolean get() = display != null
    val displayId: Int get() = display?.displayId ?: -1

    /** 真实渲染出来的帧尺寸（触摸坐标换算用）；无帧时退回屏记录值，都没有返回 0。 */
    fun frameWidth(): Int = _frames.value?.width ?: display?.width ?: 0
    fun frameHeight(): Int = _frames.value?.height ?: display?.height ?: 0

    fun frameBitmap(): Bitmap? = display?.latestFrameBitmap()

    // ---------- 通道 ----------

    private suspend fun shellExec(cmd: String): String = when {
        ShizukuUserService.available -> ShizukuUserService.exec(cmd) ?: ""
        RootBridge.available() -> RootBridge.exec(cmd) ?: ""
        AdbManager.connected() -> AdbManager.shell(ChengYanApp.instance, cmd)
        UsbAdbManager.connected -> UsbAdbManager.shell(cmd)
        ShizukuBridge.available() -> ShizukuBridge.exec(cmd) ?: ""
        else -> throw IllegalStateException("需要 Shizuku 授权或无线/USB 调试（设置 › 系统能力）")
    }

    // ---------- 生命周期 ----------

    suspend fun create(ctx: Context, w: Int = 0, h: Int = 0, dpi: Int = 0): Info = withContext(Dispatchers.IO) {
        val metrics = ctx.resources.displayMetrics
        val ww = if (w > 0) w else metrics.widthPixels.coerceAtLeast(320)
        val hh = if (h > 0) h else metrics.heightPixels.coerceAtLeast(320)
        val dd = if (dpi > 0) dpi else metrics.densityDpi.coerceAtLeast(120)
        // 主通道：Shizuku 特权 UserService（与 zorv 相同机制）
        val shell = ShizukuUserService.await(5000)
        if (shell != null) {
            try {
                val d = AgentDisplay(shell, ww, hh, dd)
                display = d
                startAwake(shell, d.displayId)
                lastError = null
                // 帧流转发到 _frames（管理页/画中画只依赖本对象）；状态置就绪
                frameJob?.cancel()
                frameJob = frameScope.launch {
                    d.frames.collect { bmp -> _frames.value = bmp }
                }
                _state.value = UiState(ready = true, displayId = d.displayId, error = null)
                refreshTopActivity()
                return@withContext Info(d.displayId, ww, hh, dd)
            } catch (t: Throwable) {
                lastError = "特权建屏失败：${t.message}，尝试回退通道"
            }
        } else {
            lastError = "Shizuku 特权服务未就绪（5s 超时）：请确认 Shizuku 已安装、已授权并正在运行"
        }
        // 回退通道：app_process VdHelper
        val out = shellExec("app_process -Djava.class.path=${ctx.packageCodePath} /system/bin --nice-name=chengyan-vscreen com.chengyan.app.shell.VdHelper create $ww $hh $dd").trim()
        val ok = Regex("^OK (\\d+)").find(out).also {
            if (it == null) _state.value = UiState(error = lastError ?: out)
        } ?: throw IllegalStateException("创建虚拟屏失败：${lastError ?: out}")
        val info = Info(id = ok.groupValues[1].toInt(), w = ww, h = hh, dpi = dd)
        _state.value = UiState(ready = true, displayId = info.id)
        info
    }

    /** 取（必要时创建）后台屏的幂等入口（对齐 ZorvAI ensureDisplay 语义）。 */
    suspend fun ensureDisplay(ctx: Context): Info? = withContext(Dispatchers.IO) {
        display?.let { return@withContext Info(it.displayId, it.width, it.height, 0) }
        val existing = info(ctx)
        existing ?: runCatching { create(ctx) }.getOrNull()
    }

    /** 刷新「当前最上层 Activity」（管理界面用，也用于判断 AI 走到哪一步）。 */
    fun refreshTopActivity() {
        val d = display ?: return
        val shell = ShizukuUserService.service() ?: return
        val top = runCatching { shell.topActivity(d.displayId) }.getOrNull()
        _state.value = _state.value.copy(topActivity = top)
    }

    /** 后台屏当前最上层 Activity；无任务返回 null。 */
    fun topActivity(ctx: Context): String? {
        refreshTopActivity()
        return _state.value.topActivity
    }

    /**
     * 当前画面的粗签名（0=还没画面）。动作前后各取一次即可判断界面是否变化
     * （移植自 ZorvAI frameSignature 语义）。
     */
    fun frameSignature(): Long {
        val bmp = frameBitmap() ?: return 0L
        return try {
            var h = 0L
            val step = maxOf(1, bmp.width / 32)
            for (y in 0 until bmp.height step maxOf(1, bmp.height / 32)) {
                for (x in 0 until bmp.width step step) {
                    h = h * 31 + (bmp.getPixel(x, y).toLong() and 0xFFFFFF)
                }
            }
            h
        } finally { bmp.recycle() }
    }

    /** 主通道下这块屏自成显示组，不报用户活动会自己息屏（画面不再变化）。 */
    private fun startAwake(shell: com.chengyan.app.IChengyanShellService, id: Int) {
        stopAwake()
        awakeThread = Thread {
            while (!Thread.currentThread().isInterrupted) {
                runCatching { shell.pokeUserActivity(id) }
                runCatching { Thread.sleep(30_000) } ?: break
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopAwake() { awakeThread?.interrupt(); awakeThread = null }

    suspend fun info(ctx: Context): Info? = withContext(Dispatchers.IO) {
        display?.let { return@withContext Info(it.displayId, it.width, it.height, 0) }
        runCatching {
            val line = shellExec("cat /data/local/tmp/chengyan_vscreen 2>/dev/null").trim()
            if (line.isBlank()) return@withContext null
            val p = line.split(" ")
            val id = p.getOrNull(0)?.toIntOrNull() ?: return@withContext null
            Info(id, p.getOrNull(1)?.toIntOrNull() ?: 720, p.getOrNull(2)?.toIntOrNull() ?: 1600, p.getOrNull(3)?.toIntOrNull() ?: 320)
        }.getOrNull()
    }

    suspend fun destroy(ctx: Context): String = withContext(Dispatchers.IO) {
        display?.release(); display = null; stopAwake()
        frameJob?.cancel(); frameJob = null
        _frames.value = null
        _state.value = UiState()
        runCatching { shellExec("app_process -Djava.class.path=${ctx.packageCodePath} /system/bin com.chengyan.app.shell.VdHelper destroy") }
        "虚拟屏已销毁"
    }

    /**
     * 后台屏最新画面 PNG（字节）：优先 Shizuku ImageReader，失败退回 shell 的
     * `screencap -d <displayId>`（Shizuku 特权进程或无线/USB ADB 均可，任一通道出图）。
     * 移植自 ZorvAI captureDisplay 语义，去品牌化。
     */
    suspend fun screenshotBytes(ctx: Context): ByteArray? = withContext(Dispatchers.IO) {
        display?.latestFramePng()?.let { return@withContext it }
        val id = display?.displayId ?: info(ctx)?.id ?: return@withContext null
        val path = "/sdcard/chengyan_vd_capture.png"
        val ran = runCatching { shellExec("screencap -d $id -p $path") }.isSuccess
        if (!ran) return@withContext null
        val f = File(path)
        if (!f.isFile || f.length() == 0L) return@withContext null
        runCatching { f.readBytes().also { f.delete() } }.getOrNull()
    }

    // ---------- 虚拟屏上的操作 ----------

    suspend fun launchApp(ctx: Context, pkg: String, activity: String? = null): String {
        val d = display
        if (d != null) {
            val shell = ShizukuUserService.service() ?: return "特权服务未就绪"
            val code = runCatching { shell.startApp(d.displayId, pkg) }.getOrElse { return "启动失败：${it.message}" }
            return when (code) {
                0 -> "已在虚拟屏打开 $pkg"
                10 -> "已在虚拟屏回到前台 $pkg"
                11 -> "已把 $pkg 从主屏挪到虚拟屏（任务保留）"
                12 -> "已在虚拟屏另起独立实例 $pkg（主屏不受影响）"
                13 -> "已接管主屏的 $pkg 到虚拟屏"
                2 -> "未找到 $pkg 的启动入口（检查包名）"
                1 -> "$pkg 正在被用户使用且无法接管"
                else -> "启动失败（code=$code）"
            }
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建，先 create")
        val comp = if (activity.isNullOrBlank()) " $pkg" else " -n $pkg/${activity.removePrefix("$pkg/")}"
        return shellExec("am start --display ${info.id}$comp").trim().lines().firstOrNull() ?: "已发送启动"
    }

    suspend fun tap(ctx: Context, x: Int, y: Int): String {
        display?.let {
            val shell = ShizukuUserService.service() ?: return "特权服务未就绪"
            return if (shell.injectTap(it.displayId, x, y)) "已点击 ($x,$y)" else "注入失败"
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建")
        return runCatching { shellExec("input --display ${info.id} tap $x $y") }
            .recover { shellExec("input tap $x $y") }
            .getOrDefault("").trim().ifBlank { "已点击 ($x,$y)" }
    }

    suspend fun swipe(ctx: Context, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 300): String {
        display?.let {
            val shell = ShizukuUserService.service() ?: return "特权服务未就绪"
            val n = 8
            val xs = IntArray(n) { i -> x1 + (x2 - x1) * i / (n - 1) }
            val ys = IntArray(n) { i -> y1 + (y2 - y1) * i / (n - 1) }
            val ts = LongArray(n) { i -> ms.toLong() * i / (n - 1) }
            return if (shell.injectStroke(it.displayId, xs, ys, ts)) "已滑动" else "注入失败"
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建")
        return runCatching { shellExec("input --display ${info.id} swipe $x1 $y1 $x2 $y2 $ms") }
            .recover { shellExec("input swipe $x1 $y1 $x2 $y2 $ms") }
            .getOrDefault("").trim().ifBlank { "已滑动" }
    }

    suspend fun type(ctx: Context, text: String): String {
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建")
        val safe = text.replace("\\", "\\\\").replace(" ", "%s").replace("\"", "\\\"")
        return shellExec("input text \"$safe\"").trim().ifBlank { "已输入文本" }
    }

    suspend fun key(ctx: Context, keycode: String): String {
        display?.let {
            val shell = ShizukuUserService.service() ?: return "特权服务未就绪"
            val code = when (keycode.trim().uppercase()) {
                "BACK" -> 4; "DEL" -> 67; "ENTER" -> 66; "ESCAPE" -> 111; "TAB" -> 61;
                "SPACE" -> 62; "UP" -> 19; "DOWN" -> 20; "LEFT" -> 21; "RIGHT" -> 22;
                "HOME" -> 3; "RECENT" -> 187; "MENU" -> 82
                else -> keycode.trim().toIntOrNull() ?: return "未知按键 $keycode"
            }
            return if (shell.injectKey(it.displayId, code)) "已发送按键 $keycode" else "按键被白名单拒绝或注入失败"
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建")
        return runCatching { shellExec("input --display ${info.id} keyevent $keycode") }
            .recover { shellExec("input keyevent $keycode") }
            .getOrDefault("").trim().ifBlank { "已发送按键 $keycode" }
    }

    /** 主通道：ImageReader 最新帧 → PNG 存应用私有目录（无需任何存储权限）。 */
    suspend fun screenshot(ctx: Context): String {
        val path = "${ctx.filesDir.absolutePath}/chengyan_vs.png"
        display?.let {
            val png = it.latestFramePng() ?: return "还没有画面（屏刚建好或 App 未渲染），稍等再试"
            File(path).writeBytes(png)
            return "已截图 → 应用工作区 /chengyan_vs.png（可用 workspace read 或让 AI 直接引用）"
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建")
        val tmp = "/data/local/tmp/chengyan_vs.png"
        val out = runCatching { shellExec("screencap -d ${info.id} -p $tmp").trim() }.getOrElse { "" }
        return if (out.contains("invalid") || out.contains("unknown") || out.contains("Error", true))
            "截图失败：本 ROM screencap 不支持 -d 参数（Android 14+ 才支持）；请用 Shizuku 通道（主通道）"
        else {
            runCatching { shellExec("cat $tmp > /sdcard/Download/chengyan_vs.png 2>/dev/null") }
            "已截图 → Download/chengyan_vs.png"
        }
    }
}

private fun parseArrivals(b: android.os.Bundle): List<Arrival> {
        val tasks = b.getIntArray("taskId") ?: return emptyList()
        val pkgs = b.getStringArray("packageName")
        return tasks.indices.map { i -> Arrival(tasks[i], pkgs?.getOrNull(i)) }
    }

const val RESCUE_WAIT_MS = 900L

private data class Arrival(val taskId: Int, val packageName: String?)

fun rescueIfOnMainScreen(
        shell: com.chengyan.app.IChengyanShellService,
        displayId: Int,
        since: Long,
        topBefore: Int,
        packageName: String,
        context: Context,
    ): String? = runCatching {
        val first = shell.mainArrivals(since) ?: return@runCatching null
        val arrivals = parseArrivals(first)
        if (arrivals.isEmpty()) return@runCatching null
        val b = shell.mainArrivals(since) ?: return@runCatching null
        val verdicts = parseArrivals(b)
        if (verdicts.isEmpty()) return@runCatching null
        val moved = mutableListOf<String>(); val failed = mutableListOf<String>()
        for ((taskId, name) in verdicts) {
            if (name == context.packageName) continue // 自己的界面不算外溢
            if (shell.moveTaskTo(taskId, displayId)) moved += name ?: packageName
            else failed += name ?: packageName
        }
        when {
            moved.isNotEmpty() -> "⚠️ ${moved.joinToString()} 被系统放到了你的主屏上，已自动挪回虚拟屏"
            failed.isNotEmpty() -> "${failed.joinToString()} 跑到了主屏且挪回失败（可能被系统锁定了任务）"
            else -> null
        }
    }.getOrNull()
