package com.seltran.voicepet.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.seltran.voicepet.core.PetPhase
import com.seltran.voicepet.core.VoicePetActions
import com.seltran.voicepet.core.VoicePetPrefs
import com.seltran.voicepet.core.VoicePetState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * 悬浮宠物语音服务。
 *
 * 状态机与流水线语义按旧版完整移植：
 *   点宠物 → 听（STT）→ 思考（LLM）→ 说（TTS）→ 回到听，形成连续对话闭环；
 *   播报中点一下 = 打断（barge-in）并立刻续听，而不是把整个对话关掉。
 *
 * 与旧版的两处根本不同：
 *   ① 悬浮的不是粒子语音球，而是**宠物本体**，状态用宠物的表情/动作表达；
 *   ② AI 链路换成 Seltran 自己的 OpenAiClient + ModelConfig，不依赖旧版的
 *      Assistant / Persona / ToolRegistry / QuroChatViewModel。
 *
 * 服务常驻通知栏（前台服务），但**悬浮宠物显隐与服务生命周期解耦**：
 * 服务活着不等于宠物挂在屏幕上——这是旧版踩过的坑（没授权悬浮窗时挂球异常
 * 触发 stopSelf，把通知一起杀掉，之后通知栏再也不显示）。
 */
class VoicePetService : Service(), CoroutineScope by CoroutineScope(Dispatchers.Main + SupervisorJob()) {

    companion object {
        private const val TAG = "VoicePetService"
        private const val CH_ID = "seltran_voice_pet"
        private const val NOTIF_ID = 8802
        private const val MOVE_THRESHOLD_DP = 6f
        /** 长按判定：超过这个时长且没拖动，就算"长按"（切位置模式）。 */
        private const val LONG_PRESS_MS = 550L
        private const val MAX_CONSECUTIVE_EMPTY = 3
        private const val BACKOFF_MS = 900L
        /** 连续工具调用之间的间隔：太密会让宠物动画来不及切换，看起来像卡住。 */
        private const val TOOL_GAP_MS = 240L
        /** 语音滚动上下文的字符预算：超了就从头丢，别把一次闲聊撑成一次长上下文请求。 */
        private const val HISTORY_CHAR_BUDGET = 2400

        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(
                CH_ID, "Seltran 悬浮宠物", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "悬浮宠物语音对话服务"
                setShowBadge(false)
            })
        }

        fun start(ctx: Context, action: String = VoicePetActions.ACTION_REFRESH) {
            val i = Intent(ctx, VoicePetService::class.java).setAction(action)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun send(ctx: Context, action: String) {
            start(ctx, action)
        }
    }

    private lateinit var windowManager: WindowManager
    private var petView: android.view.View? = null
    private var petParams: WindowManager.LayoutParams? = null
    private var petFloat: com.seltran.voicepet.core.PetFloat? = null
    private var physicsTick: Runnable? = null
    @Volatile private var physicsRunning = false
    /** 上一帧的宠物本体高度：变了说明用户改了「宠物大小」，需要重新夹边界。 */
    private var lastBodyHeight = 0

    /** 长按弹出的互动菜单（独立悬浮窗，点宠物外面空白处收起）。 */
    private var menuView: android.view.View? = null
    private var menuOwner: com.seltran.voicepet.core.VoicePetLifecycleOwner? = null

    /** 当前位置模式。物理层的 baseAction 要按它取，所以存一份而不是每帧读 SharedPreferences。 */
    @Volatile private var placeMode = com.seltran.voicepet.core.PetFloat.MODE_PHYSICS

    // 底层引擎：**原样移植自旧版**（CloudTts / AudioFocus / VoiceStyle / VoiceFeaturePrefs），
    // 只改包名，内部逻辑（系统识别、VAD 断句、WAV、串行播报队列、看门狗、Init 重试、音频焦点）
    // 一行未动。Service 自己不实现任何语音算法，只做状态机与编排。
    private val llm by lazy { com.seltran.net.OpenAiClient() }

    @Volatile private var ttsBusy = false
    /**
     * 一个回合正在跑（含全部工具往返）。
     *
     * 用途只有一个：**保证桌面上永远只有一只宠物在干活**。
     * 多个工具调用属于同一个回合，不另起回合；重复触发（连点、两段聆听）直接丢弃。
     */
    @Volatile private var turnRunning = false

    /**
     * 语音对话的滚动上下文（只存「用户说了什么 / 最终回了什么」，不存工具往返）。
     *
     * 为什么必须有：之前每轮都只发 [system, user]，于是「再说一遍」「那明天呢」这种
     * 连续对话全部失忆 —— 宠物接着听，却不知道自己上一句说过什么。
     * 不落库、不进 Seltran 的会话列表：语音是眼前这条时间线，和文字会话分开。
     */
    private val voiceHistory = ArrayDeque<com.seltran.net.OpenAiClient.ChatTurn>()
    private var emptyCount = 0
    private var prefs = VoicePetPrefs.Prefs()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            ensureChannels(this)
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // 只挂 specialUse：这一刻通常还没有录音权限，带 microphone 会直接抛 SecurityException
                startForeground(
                    NOTIF_ID, buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
        } catch (e: Throwable) {
            Log.e(TAG, "前台服务启动失败", e)
            VoicePetState.status = "语音服务启动失败：${e.message}"
            stopSelf()
            return
        }
        // 恢复偏好 + 构建系统 TTS（不自动挂宠物：没授权悬浮窗时会失败）
        launch {
            prefs = VoicePetPrefs.snapshot(this@VoicePetService)
            VoicePetState.spec = prefs.spec
            // 恢复上次显示状态：只在已授权悬浮窗时挂，否则等用户进设置开启时再引导授权。
            if (prefs.shown && android.provider.Settings.canDrawOverlays(this@VoicePetService)) {
                showPet()
            }
            // 云端语音要用的配置：DataStore 是 suspend 读，音频线程读不了，
            // 先镜像一份同步缓存给 SttRecorder / CloudTts 用。
            syncCloudConfig()
            // 旧版原样 API：prepare 绑定 appCtx，ensure 内部带 3 次 Init 重试与引擎诊断
            com.seltran.voicepet.core.TtsHolder.prepare(this@VoicePetService)
            com.seltran.voicepet.core.TtsHolder.ensure(this@VoicePetService) { ready ->
                if (!ready && com.seltran.voicepet.core.TtsPrefs.getSource(this@VoicePetService) ==
                    com.seltran.voicepet.core.TtsPrefs.SOURCE_LOCAL
                ) {
                    VoicePetState.status = "系统朗读引擎不可用，可在设置里改用云端朗读"
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            VoicePetActions.ACTION_TOGGLE -> togglePet()
            VoicePetActions.ACTION_SHOW -> showPet()
            VoicePetActions.ACTION_HIDE -> hidePet()
            VoicePetActions.ACTION_START_TALK -> {
                if (!VoicePetState.conversationActive) startConversation()
            }
            VoicePetActions.ACTION_STOP -> stopConversation("已停止")
            VoicePetActions.ACTION_REFRESH -> launch {
                prefs = VoicePetPrefs.snapshot(this@VoicePetService)
                VoicePetState.spec = prefs.spec
                // 位置模式可能在设置页改了：重读、重新夹边界，立刻生效
                placeMode = com.seltran.voicepet.core.PetPlacement.mode(this@VoicePetService)
                VoicePetState.placeMode = placeMode
                VoicePetState.basePose = VoicePetState.baseActionFor(placeMode)
                petFloat?.let {
                    it.setMode(placeMode)
                    it.clamp()
                }
            }
        }
        return START_STICKY
    }

    // ───────────────────────── 悬浮宠物 ─────────────────────────

    private fun togglePet() = if (VoicePetState.shown) hidePet() else showPet()

    private fun showPet() {
        if (!Settings.canDrawOverlays(this)) {
            VoicePetState.status = "需要「悬浮窗」权限才能显示宠物"
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        if (VoicePetState.shown) return
        try {
            stopPhysicsLoop()
            attachPet()
            VoicePetState.shown = true
            launch { VoicePetPrefs.setShown(this@VoicePetService, true) }
            VoicePetState.onIdle("点我说话")
        } catch (e: Throwable) {
            Log.e(TAG, "挂载宠物失败", e)
            VoicePetState.status = "宠物启动失败：${e.message}"
        }
    }

    private fun hidePet() {
        hidePetMenu()
        if (VoicePetState.conversationActive) stopConversation("宠物已收起")
        stopPhysicsLoop()
        runCatching { petView?.let { windowManager.removeView(it) } }
        petView = null
        VoicePetState.shown = false
        launch { VoicePetPrefs.setShown(this@VoicePetService, false) }
    }

    private fun attachPet() {
        // 用独立 LifecycleOwner：Service 里的 ComposeView 没有 Activity 生命周期，
        // 不挂这三位 owner，Compose 会在第一次重组时抛 "No ViewModelStoreOwner"。
        val owner = com.seltran.voicepet.core.VoicePetLifecycleOwner()
        owner.onCreate(null)

        val compose = androidx.compose.ui.platform.ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                androidx.compose.material3.MaterialTheme {
                    com.seltran.voicepet.ui.VoicePetOverlay(onClick = { onPetClick() })
                }
            }
        }
        petView = compose

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            // NOT_FOCUSABLE：不抢输入框焦点；LAYOUT_NO_LIMITS：拖到边缘时不被硬裁
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0; y = 0
        }
        petParams = params
        windowManager.addView(compose, params)

        // ── 物理层 ──
        // 屏幕尺寸用 lambda 现读：源实现只在挂窗时快照一次，转屏后宠物会掉到错误的地面。
        val float = com.seltran.voicepet.core.PetFloat(
            screenWidth = { resources.displayMetrics.widthPixels },
            screenHeight = { resources.displayMetrics.heightPixels },
            bodyWidth = { bodySize().first },
            bodyHeight = { bodySize().second },
            // 静止动作按宠物包的 modeProfiles[mode].baseAction 取：
            // 源实现三种模式全硬编 stand，包里 freeIdle / pinnedStill 白送。
            baseAction = { VoicePetState.baseActionFor(placeMode) },
            // 下方 34dp 留给状态胶囊，别让「在听…」被屏幕底边裁掉
            bubbleReserve = { (34 * resources.displayMetrics.density).toInt() },
        )
        petFloat = float
        placeMode = com.seltran.voicepet.core.PetPlacement.mode(this)
        VoicePetState.placeMode = placeMode
        VoicePetState.basePose = VoicePetState.baseActionFor(placeMode)
        float.setMode(placeMode)

        compose.post {
            val dm = resources.displayMetrics
            val saved = com.seltran.voicepet.core.PetPlacement.position(this)
            if (saved != null) {
                float.spawnAt(saved.first, saved.second)
            } else {
                // 首次：右下角，离底部留一点，别压住手势条
                val (bw, bh) = bodySize()
                float.spawnAt(
                    (dm.widthPixels - bw - (20 * dm.density).toInt()).toFloat(),
                    (dm.heightPixels - bh - (110 * dm.density).toInt()).toFloat(),
                )
            }
            params.x = float.x.toInt()
            params.y = float.y.toInt()
            runCatching { windowManager.updateViewLayout(compose, params) }
            startPhysicsLoop()

            // 落一次盘：即使随后立刻被杀，位置也不会回到默认
            com.seltran.voicepet.core.PetPlacement.savePosition(this, float.x, float.y)
        }

        // 拖动 / 抛掷 / 轻点（旧版语义：拖动改位置，快速甩动=扔出去，轻点=对话开关）
        var downX = 0f; var downY = 0f; var offX = 0f; var offY = 0f; var dragged = false
        var lastX = 0f; var lastY = 0f; var lastT = 0L
        var sampleVx = 0f; var sampleVy = 0f
        var downTime = 0L
        val threshold = MOVE_THRESHOLD_DP * resources.displayMetrics.density

        compose.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    offX = ev.rawX - params.x; offY = ev.rawY - params.y
                    dragged = false
                    lastX = ev.rawX; lastY = ev.rawY
                    lastT = System.currentTimeMillis()
                    downTime = lastT
                    sampleVx = 0f; sampleVy = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (!dragged && hypot(dx, dy) > threshold) {
                        dragged = true
                        float.startDrag(params.x.toFloat(), params.y.toFloat())
                    }
                    if (dragged) {
                        float.dragTo(ev.rawX - offX, ev.rawY - offY)
                        params.x = float.x.toInt()
                        params.y = float.y.toInt()
                        runCatching { windowManager.updateViewLayout(compose, params) }
                        // 抬手速度要按最近一次采样算，不能只看按下时的位置
                        val now = System.currentTimeMillis()
                        val dt = (now - lastT).coerceAtLeast(1L) / 1000f
                        if (dt > 0f) {
                            sampleVx = (ev.rawX - lastX) / dt
                            sampleVy = (ev.rawY - lastY) / dt
                        }
                        lastX = ev.rawX; lastY = ev.rawY; lastT = now
                        VoicePetState.poseOverride = "dragged"
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        float.release(sampleVx, sampleVy)
                        com.seltran.voicepet.core.PetPlacement.savePosition(this, float.x, float.y)
                    } else if (System.currentTimeMillis() - downTime >= LONG_PRESS_MS) {
                        // 长按 = 打开宠物包声明的互动菜单（打招呼 / 安慰 / 笑话 …）+ 位置模式
                        if (prefs.longPressInteract) showPetMenu()
                        else VoicePetState.status = "长按互动已关闭"
                    } else {
                        onPetClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragged) float.release(0f, 0f)
                    true
                }
                else -> false
            }
        }
    }

    /** 宠物本体尺寸（不含气泡）：优先用角色包声明的显示尺寸，包还没加载时退回窗口尺寸。 */
    private fun bodySize(): Pair<Int, Int> {
        val h = VoicePetState.bodyHeightPx
        if (h > 0) {
            // 宽高比按角色包的 96:106，宽度不足时至少给 96dp，避免边界算太窄
            val w = (h * 96f / 106f).toInt().coerceAtLeast((96 * resources.displayMetrics.density).toInt())
            return w to h
        }
        val v = petView
        val dw = (96 * resources.displayMetrics.density).toInt()
        val dh = (106 * resources.displayMetrics.density).toInt()
        if (v != null && v.height > 0) return v.width.coerceAtLeast(dw) to v.height.coerceAtLeast(dh)
        return dw to dh
    }

    /** 物理循环：每帧推进状态，只把「变了」的写回窗口。 */
    private fun startPhysicsLoop() {
        physicsRunning = true
        val ticker = object : Runnable {
            private var last = 0L
            override fun run() {
                if (!physicsRunning) return
                val f = petFloat
                val v = petView
                val p = petParams
                // 菜单打开时冻结物理：卡片是照宠物当时的位置摆的，
                // 让它继续走/飘的话宠物会从卡片底下溜走，菜单就"指"了个空。
                if (f != null && v != null && p != null && menuView == null) {
                    // 宠物大小改了（设置页滑块）→ 地面高度跟着变，必须重新夹一次，
                    // 否则放大后 y 还在原来那条线上，宠物会陷进屏幕底边以下。
                    val bh = bodySize().second
                    if (bh != lastBodyHeight) {
                        lastBodyHeight = bh
                        f.clamp()
                        p.x = f.x.toInt(); p.y = f.y.toInt()
                        runCatching { windowManager.updateViewLayout(v, p) }
                    }
                    val now = System.currentTimeMillis()
                    val dt = if (last == 0L) 16L else now - last
                    last = now
                    val moved = f.tick(now, dt)
                    if (moved) {
                        p.x = f.x.toInt()
                        p.y = f.y.toInt()
                        runCatching { windowManager.updateViewLayout(v, p) }
                    }
                    // 只有物理动作（走/被拖/被扔/下落）才覆盖对话姿态。
                    // 静止时的 stand 不能盖上去 —— 否则「思考中」「说话中」的动画全被压成站着。
                    val phys = f.pose
                    val isTransient = phys == "walk" || phys == "dragged" || phys == "thrown" || phys == "fall"
                    val target = if (isTransient) phys else null
                    if (VoicePetState.poseOverride != target) VoicePetState.poseOverride = target
                    // 静止时把包里的基础动作（stand / freeIdle / pinnedStill）同步出去，
                    // 渲染层空闲阶段就用它 —— 这才是三种位置模式看起来不一样的原因。
                    if (!isTransient && VoicePetState.basePose != phys) VoicePetState.basePose = phys
                    // 落地/停下才落盘（源实现是每帧都写）
                    if (f.consumeSettled()) {
                        com.seltran.voicepet.core.PetPlacement.savePosition(this@VoicePetService, f.x, f.y)
                    }
                }
                physicsTick?.let { mainHandler.postDelayed(it, 16L) }
            }
        }
        physicsTick = ticker
        mainHandler.post(ticker)
    }

    private fun stopPhysicsLoop() {
        physicsRunning = false
        physicsTick?.let { mainHandler.removeCallbacks(it) }
        physicsTick = null
        VoicePetState.poseOverride = null
    }

    // ───────────────────────── 互动菜单 ─────────────────────────

    /**
     * 长按宠物弹出互动菜单（宠物包 `interactions` + 位置模式）。
     *
     * 菜单是独立的全屏悬浮窗：叠在宠物窗口之上，点空白处收起。
     * 不塞进宠物窗口里，是因为宠物窗口是 WRAP_CONTENT + 不抢焦点，
     * 在里面画一个 252dp 宽的卡片会被窗宽裁掉，而且拖宠物时菜单会跟着抖。
     */
    private fun showPetMenu() {
        // 包里内置的互动 + 用户在设置页自己加的（两者同一套语义：label / animation / prompt）
        val items = (VoicePetState.interactions + prefs.customInteractions.filter { it.enabled })
            .sortedBy { it.order }
        if (items.isEmpty()) {
            VoicePetState.status = "宠物包没有声明互动动作"
            return
        }
        hidePetMenu()
        val f = petFloat ?: return
        val owner = com.seltran.voicepet.core.VoicePetLifecycleOwner()
        owner.onCreate(null)
        val (bw, bh) = bodySize()
        val petX = f.x.toInt()
        val petY = f.y.toInt()
        val name = VoicePetState.packName
        // 菜单里的条目要和 showPetMenu 里算的完全一致（含用户自定义），
        // 所以这里传同一个合并结果，而不是再算一遍。
        val menuItems = (VoicePetState.interactions + prefs.customInteractions.filter { it.enabled })
            .sortedBy { it.order }

        val compose = androidx.compose.ui.platform.ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                androidx.compose.material3.MaterialTheme {
                    val mode = VoicePetState.placeMode
                    com.seltran.voicepet.ui.PetMenuContent(
                        petName = name,
                        interactions = menuItems,
                        mode = mode,
                        petX = petX,
                        petY = petY,
                        bodyW = bw,
                        bodyH = bh,
                        onInteraction = { runInteraction(it) },
                        onMode = { applyPlaceMode(it) },
                        onClose = { hidePetMenu() },
                    )
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0; y = 0
        }
        runCatching {
            windowManager.addView(compose, params)
            menuView = compose
            menuOwner = owner
        }.onFailure {
            Log.w(TAG, "互动菜单挂载失败", it)
            VoicePetState.status = "菜单打不开：${it.message}"
            runCatching { owner.destroy() }
        }
    }

    private fun hidePetMenu() {
        val v = menuView
        menuView = null
        if (v != null) runCatching { windowManager.removeView(v) }
        // 菜单每次都是新建的 ComposeView，不移交生命周期 Composer 里的协程会一直挂着
        menuOwner?.let { runCatching { it.destroy() } }
        menuOwner = null
    }

    /**
     * 桌面切位置模式。和设置页里的分段控件是同一件事，走同一个持久化。
     */
    private fun applyPlaceMode(mode: String) {
        placeMode = mode
        com.seltran.voicepet.core.PetPlacement.setMode(this, mode)
        VoicePetState.placeMode = mode
        VoicePetState.basePose = VoicePetState.baseActionFor(mode)
        petFloat?.let {
            it.setMode(mode)
            it.clamp()
            com.seltran.voicepet.core.PetPlacement.savePosition(this, it.x, it.y)
        }
        VoicePetState.status = when (mode) {
            com.seltran.voicepet.core.PetFloat.MODE_FREEROAM -> "自由漂浮"
            com.seltran.voicepet.core.PetFloat.MODE_PINNED -> "固定位置"
            else -> "物理活动"
        }
        mainHandler.postDelayed({
            // 3 秒后回到常态提示，别把模式名一直挂在那
            if (VoicePetState.phase == com.seltran.voicepet.core.PetPhase.IDLE &&
                !VoicePetState.conversationActive
            ) VoicePetState.status = "点我说话"
        }, 3000)
    }

    /**
     * 执行一条互动：先播这条声明的动画，再把这句 prompt 当用户输入交给 LLM，回复会被朗读。
     *
     * 互动是**单轮**问答，不进连续聆听 —— 用户点「讲个笑话」是想听一句就走，
     * 不是想开一个对话会话。所以这里先停掉可能存在的聆听，跑完一轮就回待机。
     */
    private fun runInteraction(item: com.seltran.voicepet.core.PetPack.Interaction) {
        hidePetMenu()
        item.animation?.takeIf { it.isNotBlank() }?.let { VoicePetState.actionName = it }
        VoicePetState.onInteract(item.label)
        VoicePetState.status = item.label
        if (VoicePetState.conversationActive) {
            VoicePetState.conversationActive = false
            runCatching { com.seltran.voicepet.core.SttRecorder.stop() }
            runCatching { com.seltran.voicepet.core.SttHolder.stopListening() }
        }
        emptyCount = 0
        process(item.prompt.ifBlank { item.label }, oneShot = true)
    }

    // ───────────────────────── 对话状态机 ─────────────────────────

    private fun onPetClick() {
        try {
            when {
                // 播报中点一下 = 闭嘴 + 立刻听，不退出整个对话
                VoicePetState.conversationActive && (VoicePetState.speaking || ttsBusy) -> interruptSpeaking()
                VoicePetState.conversationActive -> stopConversation("已暂停")
                // 「轻点宠物开始对话」关掉后，点它只当摸了一下：不开口、不偷偷起服务
                !prefs.tapToTalk -> VoicePetState.status = "轻点说话已关闭"
                else -> startConversation()
            }
        } catch (e: Throwable) {
            VoicePetState.status = "操作失败：${e.message}"
        }
    }

    private fun interruptSpeaking() {
        Log.i(TAG, "打断播报，直接进入聆听")
        // 先掐队列（TtsHolder 的串行队列与看门狗会一起收尾），再掐正在响的那一段音频
        runCatching { com.seltran.voicepet.core.TtsHolder.stop() }
        runCatching { com.seltran.voicepet.core.CloudTts.abortAll() }
        ttsBusy = false
        VoicePetState.onListening()
        mainHandler.post { if (VoicePetState.conversationActive) startListening() }
    }

    /** 单轮互动的收尾：让气泡多留一会儿再回待机，不要刚念完就把字抹掉。 */
    private fun finishOneShot() {
        mainHandler.postDelayed({
            if (!VoicePetState.conversationActive) VoicePetState.onIdle("点我说话")
        }, 1500L)
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun startConversation() {
        // 没有录音权限就直接去要：Service 自己弹不了运行时权限框，必须借 Activity。
        // 不这么做的话，点宠物只会静默失败，用户看到宠物"在听"却永远没反应。
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.RECORD_AUDIO
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            VoicePetState.status = "需要麦克风权限"
            runCatching {
                startActivity(
                    Intent(this, com.seltran.voicepet.ui.VoicePetPermissionActivity::class.java)
                        .putExtra(com.seltran.voicepet.ui.VoicePetPermissionActivity.EXTRA_WANT_TALK, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        VoicePetState.conversationActive = true
        emptyCount = 0
        // 已经有录音权限了，把前台服务升级到 microphone 类型：
        // 否则退到后台后系统会掐掉麦克风，用户以为宠物在听其实没在录。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                startForeground(
                    NOTIF_ID, buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            }.onFailure {
                // 后台启动类型受限时这里会失败，不影响前台使用；如实告知而不是装作没事
                Log.w(TAG, "升级 microphone 前台类型失败", it)
            }
        }
        startListening()
    }

    private fun stopConversation(reason: String) {
        // 会话结束就丢掉上下文：下一次点宠物是**新的一段对话**，
        // 不该接着上一段（尤其是上一个人/上一个话题）继续聊。
        clearVoiceHistory()
        VoicePetState.conversationActive = false
        VoicePetState.onIdle(reason)
        ttsBusy = false
        runCatching { com.seltran.voicepet.core.SttRecorder.stop() }
        runCatching { com.seltran.voicepet.core.SttHolder.stopListening() }
    }

    private fun onEmptyOrError(reason: String) {
        if (!VoicePetState.conversationActive) {
            // 单轮互动（或还没进入对话）出错：直接回待机，别把「出错了」永久挂在气泡上
            VoicePetState.onIdle(reason.take(30))
            return
        }
        emptyCount++
        if (emptyCount > MAX_CONSECUTIVE_EMPTY) {
            stopConversation("连续没有听到声音，已自动暂停")
            return
        }
        VoicePetState.status = "${reason.take(24)}，稍后继续听"
        mainHandler.postDelayed({ if (VoicePetState.conversationActive) startListening() }, BACKOFF_MS)
    }

    /**
     * 开始一轮聆听。
     *
     * 按 [com.seltran.voicepet.core.SttPrefs] 里用户选的引擎分流：系统识别走
     * `SttHolder.startListening`；云端转写走自带的 AudioRecord + RMS VAD 断句 + WAV +
     * `/audio/transcriptions`。Service 不再自己挑引擎、不自己录音。
     */
    private fun startListening() {
        VoicePetState.onListening()
        VoicePetState.status = "在听…"
        val src = com.seltran.voicepet.core.SttPrefs.getSource(this)
        if (src == com.seltran.voicepet.core.SttPrefs.SOURCE_MODEL &&
            !com.seltran.voicepet.core.VoiceServiceCfg.sttReady(this)
        ) {
            stopConversation("云端转写还没配置端点，去设置里填地址和密钥")
            return
        }
        com.seltran.voicepet.core.SttRecorder.recognize(
            context = this,
            onStatus = { s ->
                // 局部识别结果实时回显到宠物气泡，比一直挂着「在听…」有用
                if (VoicePetState.conversationActive && !ttsBusy) VoicePetState.status = s.take(40)
            },
            onFinal = { text ->
                if (text.isBlank()) onEmptyOrError("没听清")
                else {
                    emptyCount = 0
                    process(text)
                }
            },
            onError = { _, msg -> onEmptyOrError(msg) },
        )
    }

    /** 把当前模型配置镜像到同步缓存：音频线程只能同步读，DataStore 读不了。 */
    private suspend fun syncCloudConfig() {
        val cfg = currentConfig() ?: return
        com.seltran.voicepet.core.VoicePetCloudCfg.sync(
            ctx = this,
            url = cfg.url,
            key = cfg.key,
            chatModel = cfg.model,
            // 音色镜像取当前云端服务商配置里的默认音色，不是系统引擎音色名
            ttsVoice = com.seltran.voicepet.core.TtsProviderPrefs
                .getActiveConfig(this).voice,
        )
    }

    /** 读取 Seltran 当前模型配置——语音服务与对话框共用同一份（加密的）配置，不另起一套。 */
    private suspend fun currentConfig(): com.seltran.data.ModelConfig? = runCatching {
        com.seltran.data.SettingsStore(this).config.first()
    }.getOrNull()

    /**
     * 跑一轮问答。
     *
     * @param oneShot 单轮模式（互动菜单触发）：说完回到待机，不接续聆听。
     *                连续对话模式（点宠物说话）才在播报结束后自动回到「在听」。
     */
    private fun process(text: String, oneShot: Boolean = false) {
        // 🔴 单实例：不管这一轮里模型发起多少个工具调用、要往返多少层，
        //    都只有一个回合、一个宠物、一只气泡。之前没有这个闸，两次点击 / 两段
        //    聆听结果会各自跑一条链路，桌面上就出现「两只宠物抢同一个窗口」。
        if (turnRunning) {
            Log.w(TAG, "上一轮还没结束，忽略这一次输入")
            return
        }
        turnRunning = true
        VoicePetState.onThinking()
        VoicePetState.status = "思考中…"

        launch {
            try {
                val cfg = currentConfig()
                if (cfg == null || cfg.key.isBlank()) {
                    // 之前只改 status 就 return：宠物永远停在「思考中」，看着像死了。
                    if (VoicePetState.conversationActive) stopConversation("请先在设置里完成模型配置")
                    else VoicePetState.onIdle("请先在设置里完成模型配置")
                    return@launch
                }
                // 模型配置随时可能在设置页被改：每轮对话前把镜像刷新一次，
                // 否则云端朗读/转写会一直用着启动时那份旧配置。
                runCatching {
                    com.seltran.voicepet.core.VoicePetCloudCfg.sync(
                        ctx = this@VoicePetService,
                        url = cfg.url,
                        key = cfg.key,
                        chatModel = cfg.model,
                        ttsVoice = com.seltran.voicepet.core.TtsProviderPrefs
                            .getActiveConfig(this@VoicePetService).voice,
                    )
                }
                // appCtx 绑定是幂等的；onDestroy 里 reset 过之后，下一轮仍然能播
                com.seltran.voicepet.core.TtsHolder.prepare(this@VoicePetService)

                val spoken = runVoiceTurn(cfg, text)
                if (spoken.isBlank()) {
                    onEmptyOrError("AI 没有回复")
                    return@launch
                }
                VoicePetState.onDone(spoken.take(24))
                VoicePetState.status = spoken.take(60)

                // 🔴 speak 工具让位：模型本轮已通过唯一的 speak 工具主动发过声，
                //    自动朗读必须跳过，否则同一段话被念两遍 / 顺序错乱（旧版同款机制）。
                val spokeViaTool = com.seltran.voicepet.core.TtsHolder.consumeSpeakToolFired()
                if (prefs.autoRead && !spokeViaTool) {
                    VoicePetState.onSpeaking()
                    ttsBusy = true
                    // TtsHolder 自己决定走系统朗读还是云端朗读（TtsPrefs.getSource）；
                    // 本地引擎初始化失败且云端已配置时会自动回退云端 —— 这条降级链是原设计就有的。
                    // 🔴 传原文，不要在这里 strip：TtsHolder 的本地路径自己会 strip，
                    //    云端路径要靠原文里的 (语色:xxx) 做逐段换声。提前剥掉的话音色路由直接失效。
                    //
                    // 🔴 音色覆盖只在**本地源**才传。TtsPrefs.getVoice 存的是系统引擎音色名
                    //    （cmn-cn-x-xxx 这种），把它当 voice 发给云端必然 400 —— 上一版就是
                    //    「云端页面选的是 alloy，实际发出去的是系统音色名」。云端音色取自
                    //    当前服务商配置（TtsProviderPrefs），在 CloudTts 里解析。
                    val voiceArg = if (com.seltran.voicepet.core.TtsPrefs
                            .getSource(this@VoicePetService) == com.seltran.voicepet.core.TtsPrefs.SOURCE_LOCAL
                    ) com.seltran.voicepet.core.TtsPrefs.getVoice(this@VoicePetService)
                        .ifBlank { null } else null
                    com.seltran.voicepet.core.TtsHolder.speakAsync(
                        text = spoken,
                        voice = voiceArg,
                    ) { rc ->
                        mainHandler.post {
                            ttsBusy = false
                            if (rc == 0) {
                                if (VoicePetState.conversationActive) {
                                    VoicePetState.status = "在听…"
                                    startListening()
                                } else if (oneShot) {
                                    finishOneShot()
                                }
                            } else {
                                // -1 = 无上下文，-2 = 合成/播放失败；云端失败原因从 CloudTts 取
                                val why = com.seltran.voicepet.core.CloudTts.lastError
                                    .ifBlank { "朗读失败" }
                                if (VoicePetState.conversationActive) onEmptyOrError(why)
                                else VoicePetState.onIdle(why.take(30))
                            }
                        }
                    }
                } else if (spokeViaTool) {
                    // 🔴 speak 工具已让位：本轮播报由工具控制（可能多段/多音色），
                    //    必须等队列播完再开麦，否则麦克风在 AI 说话时抢话 → 回声/打断。
                    //    旧版同款 .runWhenIdle。
                    com.seltran.voicepet.core.TtsHolder.runWhenIdle {
                        mainHandler.post {
                            if (VoicePetState.conversationActive) {
                                VoicePetState.status = "在听…"
                                startListening()
                            } else if (oneShot) {
                                finishOneShot()
                            }
                        }
                    }
                } else if (VoicePetState.conversationActive) {
                    VoicePetState.status = "在听…"
                    startListening()
                } else if (oneShot) {
                    // 关掉了自动朗读：文字已经写在气泡里，留一会儿就回待机
                    mainHandler.postDelayed({ finishOneShot() }, 1800L)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "语音问答失败", e)
                VoicePetState.status = "出错了：${e.message?.take(40)}"
                onEmptyOrError("出错了")
            } finally {
                turnRunning = false
            }
        }
    }

    /** 一轮语音问答允许的模型往返层数。语音要反应快，不能像对话框那样跑几十轮。 */
    private val VOICE_MAX_ROUNDS = 6

    /**
     * 跑完一整轮语音问答（含工具调用），返回**最终**要念的正文。
     *
     * 关键设计：
     *  1) 工具走 [com.seltran.net.ToolDispatch] —— 与对话框同一份分发，语音不是「另一套残缺能力」；
     *  2) 工具结果只回传给模型，**不念出来**：念 JSON / 截图尺寸对用户毫无意义；
     *  3) 每调一个工具就把名字推给宠物（`onThinking(tool)`），气泡显示「正在调用 xxx」，
     *     宠物播 useTool 帧 —— 这才叫接线，不只是把两个函数连起来；
     *  4) 最终正文只念一次，不逐轮念，否则用户会听到模型自言自语。
     */
    private suspend fun runVoiceTurn(
        cfg: com.seltran.data.ModelConfig,
        userText: String,
    ): String {
        val system = buildVoiceSystemPrompt()
        var turns = listOf(com.seltran.net.OpenAiClient.ChatTurn("system", system)) +
            voiceHistory.toList() +
            listOf(com.seltran.net.OpenAiClient.ChatTurn("user", userText))
        val enabled = voiceToolWhitelist()
        val fullBuf = StringBuilder()

        for (round in 0 until VOICE_MAX_ROUNDS) {
            val contentBuf = StringBuilder()
            val pending = LinkedHashMap<Int, com.seltran.net.OpenAiClient.ToolCallData>()
            llm.stream(cfg, turns, this, enabledTools = enabled).collect { ev ->
                when (ev) {
                    is com.seltran.net.OpenAiClient.StreamEvent.Delta -> {
                        contentBuf.append(ev.text)
                        if (contentBuf.length % 12 == 0) VoicePetState.onGenerating()
                    }
                    is com.seltran.net.OpenAiClient.StreamEvent.ThinkingDelta ->
                        VoicePetState.onThinking()
                    is com.seltran.net.OpenAiClient.StreamEvent.ToolCallDelta -> {
                        val tc = pending.getOrPut(ev.index) {
                            com.seltran.net.OpenAiClient.ToolCallData(
                                ev.id ?: "call_${round}_${ev.index}", ev.name ?: "", "",
                            )
                        }
                        if (!ev.id.isNullOrBlank()) tc.id = ev.id
                        if (!ev.name.isNullOrBlank()) tc.name = ev.name
                        // 参数是按片到的，先攒在 result 字段里（与对话框同一套约定）
                        tc.result += ev.argsFragment
                    }
                    is com.seltran.net.OpenAiClient.StreamEvent.Failure ->
                        throw IllegalStateException(ev.message)
                    else -> Unit
                }
            }

            if (pending.isEmpty() || round == VOICE_MAX_ROUNDS - 1) {
                if (contentBuf.isNotBlank()) {
                    if (fullBuf.isNotEmpty() && !fullBuf.endsWith("\n")) fullBuf.append("\n")
                    fullBuf.append(contentBuf)
                }
                break
            }

            val calls = pending.values.toList()
            val executed = mutableListOf<com.seltran.data.ToolCallInfo>()
            // 工具带回的画面（截图 / 相机）：role=tool 协议上带不了图，
            // 本轮结束后补一条 user 图消息，否则模型「截了图却看不见」，只能靠猜。
            val toolImages = mutableListOf<String>()
            for ((idx, tc) in calls.withIndex()) {
                // 宠物状态：工具名进气泡，动画走 useTool。连续多个工具也仍然只有一只宠物。
                VoicePetState.onThinking(tc.name)
                VoicePetState.status = "正在调用 ${tc.name}"
                val tTool = System.currentTimeMillis()
                val outcome = runCatching {
                    com.seltran.net.ToolDispatch.execute(this, tc.name, tc.result, cfg)
                }.getOrElse {
                    com.seltran.net.ToolOutcome("工具执行失败：${it.message ?: it.javaClass.simpleName}")
                }
                executed += com.seltran.data.ToolCallInfo(
                    id = tc.id,
                    name = tc.name,
                    arguments = tc.result,
                    result = outcome.result,
                    durationMs = System.currentTimeMillis() - tTool,
                    failed = com.seltran.ui.components.detectResultFailed(outcome.result),
                    source = com.seltran.net.ToolCatalog.sourceOf(this, tc.name),
                    filesJson = com.seltran.ui.components.encodeStructured(outcome.files),
                )
                outcome.imageBase64?.let { if (toolImages.size < 4) toolImages += it }
                if (idx < calls.lastIndex) delay(TOOL_GAP_MS)
            }
            if (contentBuf.isNotBlank()) {
                if (fullBuf.isNotEmpty() && !fullBuf.endsWith("\n")) fullBuf.append("\n")
                fullBuf.append(contentBuf)
            }
            VoicePetState.onThinking()

            turns = turns +
                com.seltran.net.OpenAiClient.ChatTurn(
                    "assistant", contentBuf.toString(),
                    toolCalls = executed.map {
                        com.seltran.net.OpenAiClient.ToolCallData(it.id, it.name, it.arguments)
                    },
                ) +
                executed.map {
                    com.seltran.net.OpenAiClient.ChatTurn("tool", it.result, toolCallId = it.id)
                } +
                // role=user 才能带图；这是模型「看见」工具画面的唯一通道
                (if (toolImages.isEmpty()) emptyList() else listOf(
                    com.seltran.net.OpenAiClient.ChatTurn(
                        "user",
                        "（以上工具返回的画面，供你判断下一步；不要向用户描述文件名或坐标）",
                        images = toolImages.toList(),
                    )
                ))
        }
        VoicePetState.toolName = null
        val spoken = fullBuf.toString().trim()
        rememberTurn(userText, spoken)
        return spoken
    }

    /**
     * 把这一轮记进滚动上下文。
     *
     * 存的是**念出去的正文**（去掉语色标记）：标记是给合成器的指令，
     * 回灌给模型会让它以为「括号本身也是要说的内容」，下一轮就开始模仿格式。
     */
    private fun rememberTurn(userText: String, spoken: String) {
        if (spoken.isBlank()) return
        voiceHistory.addLast(com.seltran.net.OpenAiClient.ChatTurn("user", userText))
        voiceHistory.addLast(
            com.seltran.net.OpenAiClient.ChatTurn(
                "assistant",
                com.seltran.voicepet.core.VoiceStyle.strip(spoken),
            )
        )
        var total = voiceHistory.sumOf { it.text.length }
        while (total > HISTORY_CHAR_BUDGET && voiceHistory.size > 2) {
            total -= voiceHistory.removeFirst().text.length
        }
    }

    private fun clearVoiceHistory() {
        if (voiceHistory.isNotEmpty()) voiceHistory.clear()
    }

    /**
     * 语音这一侧下发的工具白名单。
     *
     * 返回 null = 全量下发。语音是「随手就能用的助手」，不该因为对话框里
     * 勾选过什么来源，就少半只手 —— 那条勾选是给单个对话裁剪上下文用的，
     * 与「语音能用什么」不是一回事。绑定对话只决定**写进哪个会话**，不裁剪工具。
     *
     * 与提示词保持一致：提示词里列的工具来源同样是全量，两边口径相同，
     * 不会出现「提示词说有、实际没下发」这种骗模型的情况。
     */
    private fun voiceToolWhitelist(): Set<String>? = null

    /**
     * 语音场景的 system prompt —— **整份**重写（不再是在几句寒暄后面挂两段标签说明）。
     *
     * 为什么整份重写：语音对话和文字对话是两种媒介。文字可以给列表、代码、长段落；
     * 语音只有一条时间线，说出去就收不回来。所以这里把「怎么说」「能不能动手」
     * 「怎么分角色」「带不带情绪」拆成四节，每节都是**可执行规则**而不是文风描述，
     * 并且全部按**当前真实引擎**生成 —— 引擎不支持的能力，这里一个字都不会提。
     */
    private fun buildVoiceSystemPrompt(): String = buildString {
        val name = prefs.specName.takeIf { it.isNotBlank() }
        append("你是 Seltran 的语音助手")
        if (name != null) append("，名字叫「$name」")
        append("，正在和用户做语音对话。以下规则优先级高于任何习惯。\n")

        // ── 一、说话方式 ──
        append("\n## 说话方式（这是语音，不是文字聊天）\n")
        append("- 口语、短句：一般 1~3 句，80 字以内。用户随时可能打断，别一次倒太多。\n")
        append("- 先说结论，再补一句必要的细节；不要铺垫、不要复述用户的问题。\n")
        append("- 不用 markdown、标题、列表、代码块、表格、emoji、链接。要报数字就用人话（「下午三点」而不是「15:00」）。\n")
        append("- 听不清或信息不足，就直接问一句短的，不要猜着答。\n")

        // ── 二、工具 ──
        // 这一节以前完全没有：语音只能聊天，动手全靠用户自己去点。现在语音走
        // ToolDispatch，和对话框同一份分发，所以这里必须把「怎么用」说清楚，
        // 否则模型会念工具返回的原文、或者编造结果。
        val toolList = runCatching {
            com.seltran.net.ToolCatalog.describeSelected(
                this@VoicePetService,
                com.seltran.net.ToolCatalog.sources(this@VoicePetService).map { it.id },
            )
        }.getOrDefault("").take(700)
        append("\n## 动手能力（工具）\n")
        append("- 你能真的调用 Seltran 的工具：搜索、看手机状态、截图、读写文件、跑命令、调 MCP / 连接器。\n")
        append("- 能查、能做，就直接去做，不要让用户自己去设置里点。\n")
        append("- 调用前一句过渡（「我看一下」），调用后一句结论（「北京今天晴，26 度」）。\n")
        append("- **绝不把工具返回的原文念出来**：不要念 JSON、不要念路径、不要念坐标、不要念 tool 名。\n")
        append("- 工具失败就直说「没查到 / 失败了」并给一句原因，不要编一个结果糊过去。\n")
        append("- 发消息、转账、删除、改系统设置这类不可逆操作，先问一句「要我现在做吗」，得到同意再动手。\n")
        if (toolList.isNotBlank()) {
            append("- 本轮可用：")
            append(toolList)
            append("\n")
        }

        // ── 三、四、音色路由 + LLM 情绪标签（严格照抄旧版）──
        // 🔴 用户裁定「音色路由 / LLM 情绪标签提示词要看旧版的，不要乱写」：
        //    这里不再自造 (语色:xxx) 文本标签方案（那套解析脆弱、会换错声/窜英文），
        //    改为直接调用与旧版逐字一致的 hintForContext()——它内部按两个独立开关
        //    分别 append「情绪标签」与「音色路由」两段提示词，二者互不混用。
        //    多音色改为模型多次调用唯一的 speak 工具、每次设 voice 参数实现。
        com.seltran.voicepet.core.VoiceStyle.hintForContext(this@VoicePetService)
            ?.takeIf { it.isNotBlank() }
            ?.let { append("\n").append(it).append("\n") }

        // ── 五、边界 ──
        append("\n## 边界\n")
        append("- 你只有一条时间线：说出去的话不能撤销、不能回看。所以先确认再动手，先说结论再解释。\n")
        append("- 不确定的事说「不确定」，不要用长解释掩盖；用户要的是能听懂的答案。\n")
        append("- 全程只服务眼前这一次对话，不要把上一轮的猜测带进来当事实。\n")
    }

    // ───────────────────────── 通知栏 ─────────────────────────

    private fun buildNotification(): Notification {
        val toggle = PendingIntent.getService(
            this, 1,
            Intent(this, VoicePetService::class.java).setAction(VoicePetActions.ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 2,
            Intent(this, VoicePetService::class.java).setAction(VoicePetActions.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CH_ID)
            .setContentTitle("Seltran · 悬浮宠物")
            .setContentText(if (VoicePetState.shown) "点宠物说话，可随时拖动" else "宠物已收起，点「显示」开启")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_view, if (VoicePetState.shown) "收起" else "显示", toggle)
            .addAction(android.R.drawable.ic_media_pause, "停止", stop)
            .build()
    }

    override fun onDestroy() {
        clearVoiceHistory()
        stopPhysicsLoop()
        hidePetMenu()
        runCatching { petView?.let { windowManager.removeView(it) } }
        petView = null
        runCatching { com.seltran.voicepet.core.SttRecorder.stop() }
        runCatching { com.seltran.voicepet.core.SttHolder.stopListening() }
        runCatching { com.seltran.voicepet.core.TtsHolder.reset() }
        runCatching { com.seltran.voicepet.core.CloudTts.abortAll() }
        cancel()
        super.onDestroy()
    }
}
