package com.chengyan.app.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.chengyan.app.ChengYanApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 后台虚拟屏 —— 双引擎，通道互不依赖。
 *
 * 引擎 A（首选，能出实时帧）：Shizuku AIDL UserService 里 createVirtualDisplay，
 *   Surface 回到本进程 ImageReader。需要 Shizuku 已授权（应用本来就有这套授权）。
 * 引擎 B（兜底，Shizuku 未开也能跑）：以 shell/root uid 起**常驻** app_process 跑
 *   [com.chengyan.app.shell.VdHelper]，display 建在进程里，帧由它编码成 PNG 写文件，
 *   App 直接读文件。只要有 **无线调试 ADB / USB 调试 / Root / Shizuku** 任意一条通道即可。
 *
 * 🔴 设计铁律（本轮修复的核心）：
 *  1. 绝不为虚拟屏另起一套 Shizuku 对接——统一走 [PrivilegedShell]。
 *  2. 通道**任选其一**即可工作，绝不要求 Shizuku + 无障碍 + 无线调试同时开。
 *  3. 任何操作（启动/点击/滑动/按键/查顶层/截图）都不硬绑某个引擎：
 *     引擎 A 不可用就走 shell 命令，反之亦然。
 *  4. **不依赖无障碍服务**：截图走 ImageReader 或 `screencap`，注入走 InputManager 或 `input`。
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
        /** 当前引擎：AIDL / DAEMON / NONE。 */
        val engine: Engine = Engine.NONE,
        /** 画面来源说明（AIDL 实时帧 / 常驻进程帧文件 / 无画面）。 */
        val frameSource: String = "无",
    )

    enum class Engine(val label: String) {
        /**
         * ① 应用内建屏（ZorvAI 同款）：本进程 `DisplayManager.createVirtualDisplay`（API 34 公开 API）。
         * **不需要任何特权通道**，建屏、截图、挂预览全在 App 内完成；
         * Shizuku / ADB / Root 只在「把第三方 App 拉进这块屏」时才需要。
         */
        APP("应用内建屏"),
        /** ② Shizuku AIDL 特权服务 + 本进程 ImageReader（实时帧）。 */
        AIDL("Shizuku 特权服务"),
        /** ③ 常驻 app_process 建屏（任意 shell 通道）。 */
        DAEMON("常驻建屏进程"),
        NONE("未就绪"),
    }

    @Volatile private var display: AgentDisplay? = null          // 引擎 A
    @Volatile private var daemonInfo: Info? = null               // 引擎 B
    @Volatile private var engine: Engine = Engine.NONE
    @Volatile private var awakeThread: Thread? = null
    @Volatile private var lastError: String? = null
    @Volatile private var lastFrameAt = 0L

    private val frameScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Default
    )
    @Volatile private var frameJob: Job? = null

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** 后台屏实时画面（宽 ≤360 的缩略帧），供管理页显示。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    val lastErrorReason: String? get() = lastError
    val isReady: Boolean get() = engine != Engine.NONE
    val displayId: Int get() = when (engine) {
        Engine.APP -> AppVDisplay.displayId
        else -> display?.displayId ?: daemonInfo?.id ?: -1
    }
    val currentEngine: Engine get() = engine

    /** 通道矩阵（给设置页显示"开一个就能用"）。 */
    fun channels(): List<PrivilegedShell.Status> = PrivilegedShell.statuses()

    fun frameWidth(): Int = when (engine) {
        Engine.APP -> AppVDisplay.width
        else -> _frames.value?.width ?: display?.width ?: daemonInfo?.w ?: 0
    }

    fun frameHeight(): Int = when (engine) {
        Engine.APP -> AppVDisplay.height
        else -> _frames.value?.height ?: display?.height ?: daemonInfo?.h ?: 0
    }

    // ═══════════════ 画面文件（引擎 B） ═══════════════

    /** App 可读的帧目录：external files（shell 可写）→ 私有 files 兜底。 */
    private fun frameDir(ctx: Context): File =
        (ctx.getExternalFilesDir(null) ?: ctx.filesDir).apply { mkdirs() }

    private fun frameFile(ctx: Context): File = File(frameDir(ctx), "chengyan_vs_frame.png")

    // ═══════════════ 生命周期 ═══════════════

    suspend fun create(ctx: Context, w: Int = 0, h: Int = 0, dpi: Int = 0): Info = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()

        // ── 引擎 ①：应用内建屏（**不需要任何特权通道**，这才是主路径） ──
        //
        // 用户原话：「后台虚拟屏根本没有屏怎么创建」。旧实现只有 AIDL / 常驻进程两条路，
        // 两条都要求先有 Shizuku / ADB / Root —— 什么都没连时只能报「没有任何 shell 级通道」。
        // 而 AOSP API 34 起 `DisplayManager.createVirtualDisplay` 是公开 API，应用可以自建
        // 「自有内容」的私有虚拟屏（必须带 OWN_CONTENT_ONLY，否则被当成镜像而索要投屏权限）。
        runCatching { AppVDisplay.create(ctx) }.getOrElse { AppVDisplay.lastError.ifBlank { it.message ?: "未知" } }
            .let { err ->
                if (err == null) {
                    display = null
                    daemonInfo = null
                    engine = Engine.APP
                    lastError = null
                    val id = AppVDisplay.displayId
                    _state.value = UiState(
                        ready = true, displayId = id, engine = Engine.APP,
                        frameSource = "应用内建屏（无需特权，直接读帧）",
                    )
                    if (id > 0) {
                        startAwakeMain(id)
                        // 🔴 建了屏但屏里是空的 —— 用户看到一块黑，结论就是「根本没有屏」。
                        //    把自己的探针页用 ActivityOptions.setLaunchDisplayId 拉进去（零特权，
                        //    公开 API 26+），屏立刻有画面、截图有内容、悬浮窗有内容。
                        runCatching { launchProbe(ctx, id) }
                    }
                    refreshTopActivity()
                    return@withContext Info(id, AppVDisplay.width, AppVDisplay.height, AppVDisplay.dpi)
                }
                errors += "应用内建屏失败：$err"
            }

        val metrics = ctx.resources.displayMetrics
        val ww = if (w > 0) w else metrics.widthPixels.coerceAtLeast(320)
        val hh = if (h > 0) h else metrics.heightPixels.coerceAtLeast(320)
        val dd = if (dpi > 0) dpi else metrics.densityDpi.coerceAtLeast(120)

        // ── 引擎 ②：Shizuku AIDL（能出实时帧，不需要常驻进程） ──
        if (ShizukuUserService.available || ShizukuBridge.granted()) {
            val shell = ShizukuUserService.await(4000)
            if (shell != null) {
                runCatching {
                    val d = AgentDisplay(shell, ww, hh, dd)
                    display = d
                    daemonInfo = null
                    engine = Engine.AIDL
                    lastError = null
                    startAwake(shell, d.displayId)
                    frameJob?.cancel()
                    frameJob = frameScope.launch { d.frames.collect { bmp -> _frames.value = bmp } }
                    _state.value = UiState(
                        ready = true, displayId = d.displayId,
                        engine = Engine.AIDL, frameSource = "Shizuku 实时帧",
                    )
                    refreshTopActivity()
                    return@withContext Info(d.displayId, ww, hh, dd)
                }.onFailure { errors += "Shizuku 特权服务建屏失败：${it.message}" }
            } else {
                errors += "Shizuku 已授权但 AIDL 特权服务 4s 未就绪"
            }
        }

        // ── 引擎 ③：常驻 app_process（任意 shell 通道，一条即可） ──
        val ready = PrivilegedShell.readyKinds()
        if (ready.isEmpty()) {
            errors += "也没有 Shizuku / 无线调试 / USB / Root，无法把应用拉进虚拟屏。\n" + PrivilegedShell.hint()
            lastError = errors.joinToString("\n")
            _state.value = UiState(error = lastError, engine = Engine.NONE)
            throw IllegalStateException(lastError)
        }
        runCatching { startDaemon(ctx, ww, hh, dd) }
            .onSuccess { info ->
                lastError = null
                startFramePolling(ctx)
                _state.value = UiState(
                    ready = true, displayId = info.id, engine = Engine.DAEMON,
                    frameSource = "常驻进程帧文件（${ready.joinToString("+") { it.short }}）",
                )
                refreshTopActivity()
                return@withContext info
            }
            .onFailure { errors += "常驻建屏失败：${it.message}" }

        lastError = errors.joinToString("\n")
        _state.value = UiState(error = lastError, engine = Engine.NONE)
        throw IllegalStateException(lastError)
    }

    /** 应用内建屏也要定期报用户活动，否则会在系统闲置后自己息屏（画面冻结）。 */
    private fun startAwakeMain(id: Int) {
        stopAwake()
        awakeThread = Thread {
            while (!Thread.currentThread().isInterrupted) {
                // PrivilegedShell.exec 是 suspend：这里在普通线程里，必须丢进协程作用域
                runCatching { kotlinx.coroutines.runBlocking { PrivilegedShell.exec("input -d $id keyevent 0", 6_000) } }
                runCatching { Thread.sleep(45_000) }
            }
        }.apply { isDaemon = true; start() }
    }

    /** 界面挂预览面：SurfaceView 一创建就调用它，画面就真的显示出来了。 */
    fun attachViewer(surface: android.view.Surface?): Boolean {
        if (engine != Engine.APP) return false
        return AppVDisplay.attachViewer(surface)
    }

    /** 交回帧读取（关预览 / 截图前调用）。 */
    fun detachViewer() {
        if (engine == Engine.APP) AppVDisplay.detachViewer()
    }

    val viewerAttached: Boolean get() = engine == Engine.APP && AppVDisplay.viewerAttached

    /** 起常驻 VdHelper：`(cmd >log 2>&1 </dev/null &)` 后台化，避免 exec 被常驻进程挂住。 */
    private suspend fun startDaemon(ctx: Context, w: Int, h: Int, dpi: Int): Info {
        // 前一实例先停掉，避免残留
        runCatching { PrivilegedShell.exec("touch /data/local/tmp/chengyan_vscreen.destroy", 8_000) }
        runCatching { Thread.sleep(900) }

        val dir = frameDir(ctx).absolutePath
        val log = "/data/local/tmp/chengyan_vscreen.log"
        // 🔴 app_process 的参数顺序铁律（对齐 Shizuku starter 的 USER_SERVICE_CMD_FORMAT）：
        //     app_process [vm 选项] <parent-dir> --nice-name=<名字> <主类> <参数>
        //   `--nice-name` 必须在 `/system/bin` **之后**、主类**之前**。
        //   旧代码把它放在 `/system/bin` 之前 → app_process 当成无法识别的 VM 选项 → 进程
        //   立刻退出、一句日志都没有，于是「虚拟屏根本没有屏」。这是本轮最关键的一处修正。
        //   classpath 用环境变量 CLASSPATH 传（与 Shizuku 一致），不用 -Djava.class.path。
        val apk = ctx.packageCodePath
        val cli = "CLASSPATH='$apk' app_process /system/bin --nice-name='chengyan-vscreen' " +
            "com.chengyan.app.shell.VdHelper create $w $h $dpi $dir"
        val cmd = "rm -f $log /data/local/tmp/chengyan_vscreen.destroy; " +
            "( $cli > $log 2>&1 < /dev/null & ) ; " +
            // 轮询等 daemon 打印 OK（dex 首次加载可能 3~5s，固定 sleep 2 会误报失败）
            "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do grep -q '^OK' $log 2>/dev/null && break; sleep 0.6; done; cat $log"
        val out = PrivilegedShell.exec(cmd, 25_000)
        val m = Regex("OK (\\d+) (\\d+)").find(out)
            ?: throw IllegalStateException(
                "app_process 没能建屏：" + out.lines().filter { it.isNotBlank() }.take(4).joinToString(" / ")
                    .ifBlank { "无输出（检查 $log）" }
            )
        val info = Info(m.groupValues[1].toInt(), w, h, dpi)
        daemonInfo = info
        display = null
        engine = Engine.DAEMON
        return info
    }

    /** 引擎 B 的预览帧：轮询读常驻进程写的 PNG（文件没变就跳过，几乎零成本）。 */
    private fun startFramePolling(ctx: Context) {
        frameJob?.cancel()
        frameJob = frameScope.launch {
            var lastModified = -1L
            while (true) {
                val f = frameFile(ctx)
                val m = runCatching { f.lastModified() }.getOrDefault(0L)
                if (m > 0 && m != lastModified) {
                    lastModified = m
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeFile(f.absolutePath, opts)
                    }.getOrNull()?.let {
                        // 不 recycle 旧帧：Compose 可能仍在绘制引用，交给 GC（预览帧很小）
                        _frames.value = it
                        lastFrameAt = SystemClock.uptimeMillis()
                    }
                }
                kotlinx.coroutines.delay(700)
            }
        }
    }

    suspend fun ensureDisplay(ctx: Context): Info? = withContext(Dispatchers.IO) {
        display?.let { return@withContext Info(it.displayId, it.width, it.height, 0) }
        daemonInfo?.let { return@withContext it }
        val existing = info(ctx)
        existing ?: runCatching { create(ctx) }.getOrNull()
    }

    suspend fun info(ctx: Context): Info? = withContext(Dispatchers.IO) {
        if (engine == Engine.APP && AppVDisplay.alive) {
            return@withContext Info(AppVDisplay.displayId, AppVDisplay.width, AppVDisplay.height, AppVDisplay.dpi)
        }
        display?.let { return@withContext Info(it.displayId, it.width, it.height, 0) }
        daemonInfo?.let { return@withContext it }
        // 冷启动对账：上次进程被杀但虚拟屏还在（displayId 仍在系统里）
        if (AppVDisplay.alive) {
            engine = Engine.APP
            return@withContext Info(AppVDisplay.displayId, AppVDisplay.width, AppVDisplay.height, AppVDisplay.dpi)
        }
        runCatching {
            val line = PrivilegedShell.exec("cat /data/local/tmp/chengyan_vscreen 2>/dev/null", 8_000).trim()
            if (line.isBlank()) return@withContext null
            val p = line.split(" ").filter { it.isNotBlank() }
            val id = p.getOrNull(0)?.toIntOrNull() ?: return@withContext null
            Info(
                id,
                p.getOrNull(1)?.toIntOrNull() ?: 720,
                p.getOrNull(2)?.toIntOrNull() ?: 1600,
                p.getOrNull(3)?.toIntOrNull() ?: 320,
            ).also { daemonInfo = it; if (engine == Engine.NONE) engine = Engine.DAEMON }
        }.getOrNull()
    }

    suspend fun destroy(ctx: Context): String = withContext(Dispatchers.IO) {
        val wasApp = engine == Engine.APP
        runCatching { AppVDisplay.release() }
        runCatching { display?.release() }
        display = null
        stopAwake()
        frameJob?.cancel(); frameJob = null
        val old = _frames.value
        _frames.value = null
        old?.recycle()
        daemonInfo = null
        engine = Engine.NONE
        _state.value = UiState()
        runCatching { frameFile(ctx).delete() }
        if (wasApp) return@withContext "虚拟屏已销毁"
        val r = runCatching {
            PrivilegedShell.exec(
                "touch /data/local/tmp/chengyan_vscreen.destroy ; sleep 1.4 ; rm -f /data/local/tmp/chengyan_vscreen /data/local/tmp/chengyan_vscreen.destroy",
                15_000,
            )
        }
        if (r.isFailure) "虚拟屏已销毁（本地清理完成；远端未响应可忽略）" else "虚拟屏已销毁"
    }

    /** 主通道 A 需定期报用户活动，否则自成显示组的屏会自己息屏（画面冻结）。 */
    private fun startAwake(shell: com.chengyan.app.IChengyanShellService, id: Int) {
        stopAwake()
        awakeThread = Thread {
            while (!Thread.currentThread().isInterrupted) {
                runCatching { shell.pokeUserActivity(id) }
                runCatching { Thread.sleep(30_000) }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopAwake() { awakeThread?.interrupt(); awakeThread = null }

    // ═══════════════ 屏上操作（引擎无关） ═══════════════

    /** 查顶层 Activity：AIDL 直读，否则走 dumpsys（任意通道）。不依赖无障碍。 */
    suspend fun topActivityNow(ctx: Context): String? = withContext(Dispatchers.IO) {
        display?.let { d ->
            ShizukuUserService.service()?.let { svc ->
                runCatching { svc.topActivity(d.displayId) }.getOrNull()?.let { return@withContext it }
            }
        }
        val id = display?.displayId ?: daemonInfo?.id ?: info(ctx)?.id ?: return@withContext null
        runCatching {
            val out = PrivilegedShell.exec("dumpsys activity activities --display $id 2>/dev/null", 15_000)
            val cmp = Regex("""(?:mResumedActivity|topResumedActivity|ResumedActivity)[^\n]*?\s([\w.]+/[\w.$]+)""")
                .find(out)?.groupValues?.get(1)
            cmp
        }.getOrNull()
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
     * AIDL 引擎取真实帧；DAEMON 引擎取帧文件字节长度 + 修改时间。
     */
    fun frameSignature(): Long {
        if (engine == Engine.APP) {
            val s = runCatching { AppVDisplay.frameSignature() }.getOrDefault(0L)
            if (s != 0L) return s
        }
        display?.let { d ->
            val bmp = runCatching { d.latestFrameBitmap() }.getOrNull() ?: return 0L
            return try {
                var h = 0L
                val stepX = maxOf(1, bmp.width / 32)
                val stepY = maxOf(1, bmp.height / 32)
                for (y in 0 until bmp.height step stepY) {
                    for (x in 0 until bmp.width step stepX) {
                        h = h * 31 + (bmp.getPixel(x, y).toLong() and 0xFFFFFF)
                    }
                }
                h
            } finally { bmp.recycle() }
        }
        val f = frameFile(ChengYanApp.instance)
        if (!f.isFile) return 0L
        return f.length() * 31 + f.lastModified()
    }

    /**
     * 往虚拟屏里启动本 App 的探针页（**不需要任何特权通道**）。
     *
     * 为什么这条路可行而「拉微信进屏」不行：私有虚拟屏只允许 owner 自己的窗口，
     * 第三方 App 要 `am start --display N`（uid=2000/0）。但**拉起自己的 Activity**
     * 用 `ActivityOptions.setLaunchDisplayId`（API 26 公开 API）就够，App 自己就能做。
     *
     * 用途：建屏后立刻让屏里**有画面**。否则一块纯黑的 VirtualDisplay 在用户眼里
     * 就等于「根本没有屏」。
     */
    fun launchProbe(ctx: Context, target: Int = -1): String {
        val id = if (target > 0) target else displayId
        if (id <= 0) return "启动探针失败：还没有虚拟屏（先 create）"
        return runCatching {
            val intent = android.content.Intent(ctx, com.chengyan.app.VScreenProbeActivity::class.java)
                .addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                )
            val opts = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle()
            ctx.startActivity(intent, opts)
            "已在虚拟屏 displayId=$id 上启动探针页（屏里现在有画面了）"
        }.getOrElse { "启动探针失败：${it.message ?: it.javaClass.simpleName}" }
    }

    suspend fun launchApp(ctx: Context, pkg: String, activity: String? = null): String {
        val d = display
        if (d != null) {
            ShizukuUserService.service()?.let { svc ->
                val code = runCatching { svc.startApp(d.displayId, pkg) }.getOrElse { -1 }
                when (code) {
                    0 -> return "已在虚拟屏打开 $pkg"
                    10 -> return "已在虚拟屏回到前台 $pkg"
                    11 -> return "已把 $pkg 从主屏挪到虚拟屏（任务保留）"
                    12 -> return "已在虚拟屏另起独立实例 $pkg（主屏不受影响）"
                    13 -> return "已接管主屏的 $pkg 到虚拟屏"
                    2 -> return "未找到 $pkg 的启动入口（检查包名）"
                    1 -> return "$pkg 正在被用户使用且无法接管"
                    else -> {} // 其它码 → 掉到 shell 兜底
                }
            }
        }
        val info = info(ctx) ?: throw IllegalStateException("虚拟屏未创建，先 create")
        val comp = if (activity.isNullOrBlank()) {
            "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $pkg"
        } else "-n $pkg/${activity.removePrefix("$pkg/")}"
        if (PrivilegedShell.readyKinds().isEmpty()) {
            return "虚拟屏本身已经建好了（引擎=${engine.label}），但把「$pkg」拉进这块屏需要一条特权通道 ——\n" +
                PrivilegedShell.hint()
        }
        val out = runCatching { PrivilegedShell.exec("am start -W --display ${info.id} $comp", 25_000) }
            .getOrElse {
                return "启动失败（通道异常）：${it.message ?: it.javaClass.simpleName}\n" + PrivilegedShell.hint()
            }.trim()
        return when {
            out.contains("Error", true) || out.contains("Exception") -> "启动失败：${out.lines().take(3).joinToString(" / ")}"
            else -> "已在虚拟屏打开 $pkg"
        }
    }

    suspend fun tap(ctx: Context, x: Int, y: Int): String {
        display?.let { d ->
            ShizukuUserService.service()?.let { svc ->
                if (runCatching { svc.injectTap(d.displayId, x, y) }.getOrDefault(false)) return "已点击 ($x,$y)"
            }
        }
        val id = display?.displayId ?: info(ctx)?.id ?: throw IllegalStateException("虚拟屏未创建")
        // `input -d <id>` 才是官方写法；老 ROM 不认则退全屏注入
        val out = runCatching { PrivilegedShell.exec("input -d $id tap $x $y", 15_000) }
            .recoverCatching { PrivilegedShell.exec("input tap $x $y", 15_000) }
            .getOrElse { return "点击失败：${it.message}" }
        return if (out.contains("Error", true) || out.contains("Exception")) "点击失败：$out" else "已点击 ($x,$y)"
    }

    suspend fun swipe(ctx: Context, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 300): String {
        display?.let { d ->
            ShizukuUserService.service()?.let { svc ->
                val n = 8
                val xs = IntArray(n) { i -> x1 + (x2 - x1) * i / (n - 1) }
                val ys = IntArray(n) { i -> y1 + (y2 - y1) * i / (n - 1) }
                val ts = LongArray(n) { i -> ms.toLong() * i / (n - 1) }
                if (runCatching { svc.injectStroke(d.displayId, xs, ys, ts) }.getOrDefault(false)) return "已滑动"
            }
        }
        val id = display?.displayId ?: info(ctx)?.id ?: throw IllegalStateException("虚拟屏未创建")
        val out = runCatching { PrivilegedShell.exec("input -d $id swipe $x1 $y1 $x2 $y2 $ms", 20_000) }
            .recoverCatching { PrivilegedShell.exec("input swipe $x1 $y1 $x2 $y2 $ms", 20_000) }
            .getOrElse { return "滑动失败：${it.message}" }
        return if (out.contains("Error", true) || out.contains("Exception")) "滑动失败：$out" else "已滑动"
    }

    suspend fun type(ctx: Context, text: String): String {
        val id = display?.displayId ?: info(ctx)?.id ?: throw IllegalStateException("虚拟屏未创建")
        // input text 只吃 ASCII 安全集；空格用 %s，其余特殊字符转义
        val safe = text.replace("\\", "\\\\")
            .replace(" ", "%s")
            .replace("\"", "\\\"")
            .replace("'", "\\'")
            .replace("(", "\\(").replace(")", "\\)")
            .replace("&", "\\&").replace("<", "\\<").replace(">", "\\>")
            .replace("|", "\\|").replace(";", "\\;").replace("$", "\\$")
        return runCatching { PrivilegedShell.exec("input -d $id text \"$safe\"", 20_000) }
            .map { "已输入文本" }
            .getOrElse { "输入失败：${it.message}（中文建议改用 ADB 的 `input text` 或 App 内粘贴）" }
    }

    suspend fun key(ctx: Context, keycode: String): String {
        val code = keyCodeOf(keycode) ?: return "未知按键 $keycode"
        display?.let { d ->
            ShizukuUserService.service()?.let { svc ->
                if (runCatching { svc.injectKey(d.displayId, code) }.getOrDefault(false)) return "已发送按键 $keycode"
            }
        }
        val id = display?.displayId ?: info(ctx)?.id ?: throw IllegalStateException("虚拟屏未创建")
        val out = runCatching { PrivilegedShell.exec("input -d $id keyevent $code", 15_000) }
            .recoverCatching { PrivilegedShell.exec("input keyevent $code", 15_000) }
            .getOrElse { return "按键失败：${it.message}" }
        return if (out.contains("Error", true) || out.contains("Exception")) "按键失败：$out" else "已发送按键 $keycode"
    }

    private fun keyCodeOf(name: String): Int? = when (name.trim().uppercase()) {
        "BACK" -> 4; "DEL" -> 67; "ENTER" -> 66; "ESCAPE" -> 111; "TAB" -> 61
        "SPACE" -> 62; "UP" -> 19; "DOWN" -> 20; "LEFT" -> 21; "RIGHT" -> 22
        "HOME" -> 3; "RECENT", "APP_SWITCH" -> 187; "MENU" -> 82
        else -> name.trim().toIntOrNull()
    }

    // ═══════════════ 截图（工具直接给模型看） ═══════════════

    /**
     * 后台屏画面 PNG 字节。三级来源，任一成功即返回：
     *  ① AIDL ImageReader 最新帧（最准，含安全窗口内容之外的正常渲染）
     *  ② 常驻进程写的帧文件（引擎 B）
     *  ③ `screencap -d <id>`（Android 14+ 支持；任一条 shell 通道）
     * 全程**不碰无障碍服务**。
     */
    suspend fun screenshotBytes(ctx: Context): ByteArray? = withContext(Dispatchers.IO) {
        // ① 应用内建屏：直接读 ImageReader，**不需要任何特权**（正是用户要的「截图给模型看」）
        if (engine == Engine.APP) {
            runCatching { AppVDisplay.screenshotPng() }.getOrNull()?.let { return@withContext it }
        }

        display?.latestFramePng()?.let { return@withContext it }

        val f = frameFile(ctx)
        if (f.isFile && f.length() > 0 && SystemClock.uptimeMillis() - f.lastModified() < 60_000) {
            runCatching { return@withContext f.readBytes() }
        }

        val id = display?.displayId ?: daemonInfo?.id ?: info(ctx)?.id ?: return@withContext null
        val tmp = File(frameDir(ctx), "chengyan_vs_shot.png")
        runCatching {
            PrivilegedShell.exec("screencap -d $id -p ${tmp.absolutePath} 2>&1", 25_000)
        }.onFailure { return@withContext null }
        if (tmp.isFile && tmp.length() > 0) {
            val bytes = runCatching { tmp.readBytes() }.getOrNull()
            runCatching { tmp.delete() }
            if (bytes != null && bytes.isNotEmpty()) return@withContext bytes
        }
        // 退一次全屏截图（有些 ROM 不认 -d，但至少给模型看到点东西并说明）
        runCatching { PrivilegedShell.exec("screencap -p ${tmp.absolutePath} 2>&1", 25_000) }
        if (tmp.isFile && tmp.length() > 0) {
            val bytes = runCatching { tmp.readBytes() }.getOrNull()
            runCatching { tmp.delete() }
            return@withContext bytes
        }
        null
    }

    /** 兼容旧调用：落盘到工作区并返回说明文本（工具层现在优先用 [screenshotBytes]）。 */
    suspend fun screenshot(ctx: Context): String {
        val bytes = screenshotBytes(ctx) ?: return "截图失败：没有画面也没有可用的截图通道（确认虚拟屏已创建）"
        val name = "chengyan_vs_${System.currentTimeMillis()}.png"
        val path = com.chengyan.app.data.WorkspaceManager.writeBytes(ctx, name, bytes)
        return "已截图 → $path（${bytes.size / 1024} KB）"
    }

    /** 主屏当前画面（不创建虚拟屏），同样不依赖无障碍。 */
    suspend fun screenshotMainScreen(ctx: Context): ByteArray? = withContext(Dispatchers.IO) {
        val tmp = File(frameDir(ctx), "chengyan_main_shot.png")
        runCatching { PrivilegedShell.exec("screencap -p ${tmp.absolutePath} 2>&1", 25_000) }
            .onFailure { return@withContext null }
        if (!tmp.isFile || tmp.length() == 0L) return@withContext null
        val bytes = runCatching { tmp.readBytes() }.getOrNull()
        runCatching { tmp.delete() }
        bytes
    }
}
