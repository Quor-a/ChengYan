package com.chengyan.app.net

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 后台虚拟屏 **桌面悬浮窗**（对齐 ZorvAI `VdisplayFloat`，2026-11-29 用户定例）。
 *
 * ## 为什么要有这个东西
 * 上一个版本的虚拟屏只是「设置 › 后台虚拟屏」那一页里的一个 SurfaceView 控件 ——
 * 用户原话：「你这个是虚拟屏隐藏在他的设置界面里面，乱七八糟」。
 * ZorvAI 的做法是：应用退到后台时用 `TYPE_APPLICATION_OVERLAY` 把虚拟屏画面**浮在系统桌面上**，
 * 能拖、能缩放、能收起成贴边把手。这才是「后台虚拟屏」的本意 ——
 * AI 在后台操作那块屏时，用户随时能看见它在干什么。
 *
 * ## 语义（逐条对齐 ZorvAI，不要自己发明）
 * - **只读**：浮窗不做触控注入，只接自己的手势（拖动 / 右下角缩放 / 点按出 ✕ / 贴边内滑收起）。
 *   要在屏里点击走 AI 的 `virtual_screen(tap)`。
 * - **出现时机**：App 退到后台（onStop）出现；回前台（onStart）隐去并把 Surface 交回设置页查看器。
 *   用户手动「立即显示」时 pinned=true，回前台不自动隐藏。
 * - **收起 ≠ 销毁**：✕ 与贴边内滑只收起成把手，点把手恢复。绝不销毁虚拟屏（会打断模型操作）。
 * - **fail-closed**：无悬浮窗权限 / 开关关 / 没有虚拟屏 → 返回 false，不抛错、不假装显示。
 * - **画面双模式**：APP 引擎 → 真 SurfaceView（`display.setSurface`，零延迟）；
 *   其他引擎 → ImageView 吃 `VirtualScreenManager.frames`。两条都必须出画面。
 */
object VScreenFloat {

    private const val PREFS = "chengyan_vscreen_float"
    private const val KEY_ENABLED = "enabled"

    private const val MIN_RATIO = 0.30f
    private const val MAX_RATIO = 0.50f
    private const val CLOSE_SIZE_DP = 34
    private const val GRIP_SIZE_DP = 30
    private const val HANDLE_WIDTH_DP = 24
    private const val HANDLE_HEIGHT_DP = 68
    private const val COLLAPSE_SWIPE_DP = 28

    private val HANDLE_COLOR = 0xCC1B1E26.toInt()
    private const val GRIP_COLOR = 0x59FFFFFF
    private const val FRAME_BG = 0xF214171E.toInt()

    // ── 开关（设置页写入） ───────────────────────────────────────────────
    fun enabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, on).apply()
        if (!on) hide(ignorePinned = true)
    }

    fun canDrawOverlays(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    /** 悬浮窗权限引导（设置页按钮）。 */
    fun requestOverlayPermission(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // ── 视图状态 ────────────────────────────────────────────────────────
    private var appCtx: Context? = null
    private var container: FrameLayout? = null
    private var surfaceView: SurfaceView? = null
    private var imageView: ImageView? = null
    private var grip: View? = null
    private var closeView: TextView? = null
    private var closeParams: WindowManager.LayoutParams? = null
    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    private var collapsed = false
    private var closeVisible = false
    private var pinned = false                 // 用户手动显示：回前台不自动隐藏
    private var aspect = 16.0 / 9.0
    private var restoredWidth = 0
    private var restoredHeight = 0
    private var edge = Gravity.RIGHT
    private var downRawX = 0f
    private var downRawY = 0f
    private var downX = 0
    private var downY = 0
    private var dragging = false
    private var frameJob: kotlinx.coroutines.Job? = null

    private val wm: WindowManager? get() = appCtx?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val density: Float get() = appCtx?.resources?.displayMetrics?.density ?: 3f
    private val touchSlop: Int get() = appCtx?.let { ViewConfiguration.get(it).scaledTouchSlop } ?: 8

    val visible: Boolean get() = container != null

    /** 有虚拟屏吗（引擎 != NONE 且拿到尺寸）。 */
    private fun hasDisplay(): Boolean =
        VirtualScreenManager.currentEngine != VirtualScreenManager.Engine.NONE &&
            VirtualScreenManager.displayId > 0 &&
            VirtualScreenManager.frameWidth() > 0

    /**
     * 显示浮窗（幂等）。
     * @param force true = 用户手动「立即显示」，pin 住（回前台也不隐藏）。
     * @return 是否真正可见（权限 / 开关 / 无虚拟屏任一不满足即 false）。
     */
    fun show(ctx: Context, force: Boolean = false): Boolean {
        val c = ctx.applicationContext
        appCtx = c
        if (!force && !enabled(c)) return false
        if (!canDrawOverlays(c)) return false
        if (!hasDisplay()) return false
        aspect = VirtualScreenManager.frameHeight().toDouble() /
            VirtualScreenManager.frameWidth().toDouble().coerceAtLeast(1.0)
        if (force) pinned = true
        container?.let {
            if (collapsed) expand() else attachSurface()
            return true
        }
        val metrics = displayMetrics()
        val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
        val width = (shortSide * MIN_RATIO).roundToInt().coerceAtLeast(dp(120))
        val height = (width * aspect).roundToInt().coerceAtLeast(dp(160))
        val built = buildViews(c)
        val p = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (metrics.widthPixels - width - dp(12)).coerceAtLeast(0)
            y = dp(96)
        }
        params = p
        if (runCatching { wm?.addView(built, p) }.isFailure) {
            params = null
            return false
        }
        container = built
        attachSurface()
        return true
    }

    /** 回前台 / 关开关：隐去浮窗并把 Surface 交回（幂等）。pinned 时保留，除非 ignorePinned。 */
    fun hide(ignorePinned: Boolean = false) {
        if (!ignorePinned && pinned) return
        pinned = false
        releaseAll()
    }

    /** 彻底销毁（Activity 销毁时）。 */
    fun destroy() {
        pinned = false
        releaseAll()
    }

    private fun releaseAll() {
        hideClose()
        frameJob?.cancel(); frameJob = null
        releaseSurface()
        container?.let { v -> runCatching { wm?.removeView(v) } }
        container = null
        surfaceView = null
        imageView = null
        grip = null
        params = null
        collapsed = false
        attached = false
    }

    // ── 视图构建 ────────────────────────────────────────────────────────

    private fun buildViews(c: Context): FrameLayout {
        val frame = FrameLayout(c).apply { background = roundRect(FRAME_BG, dp(14).toFloat()) }
        val surface = SurfaceView(c).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { attachSurface() }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (!attached) attachSurface()
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) { releaseSurface() }
            })
        }
        frame.addView(surface, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        val iv = ImageView(c).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        frame.addView(iv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        surfaceView = surface
        imageView = iv
        val gripView = View(c).apply { background = roundRect(GRIP_COLOR, dp(6).toFloat()) }
        frame.addView(gripView, FrameLayout.LayoutParams(
            dp(GRIP_SIZE_DP), dp(GRIP_SIZE_DP), Gravity.BOTTOM or Gravity.END,
        ).apply { rightMargin = dp(4); bottomMargin = dp(4) })
        grip = gripView
        frame.setOnTouchListener(::onFrameTouch)
        gripView.setOnTouchListener(::onGripTouch)
        if (VirtualScreenManager.currentEngine != VirtualScreenManager.Engine.APP) startFrameFeed()
        return frame
    }

    /** 非 APP 引擎：吃 frames 位图（Shizuku AIDL / 常驻进程都往这里发帧）。 */
    private fun startFrameFeed() {
        frameJob?.cancel()
        frameJob = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main
        ).launch {
            VirtualScreenManager.frames.collect { bmp ->
                if (bmp == null) return@collect
                if (VirtualScreenManager.currentEngine == VirtualScreenManager.Engine.APP) return@collect
                val iv = imageView ?: return@collect
                surfaceView?.visibility = View.GONE
                iv.visibility = View.VISIBLE
                iv.setImageBitmap(bmp)
            }
        }
    }

    private fun attachSurface() {
        val surface = surfaceView?.holder?.surface ?: return
        if (!surface.isValid) return
        attached = VirtualScreenManager.attachViewer(surface)
        if (attached) {
            surfaceView?.visibility = View.VISIBLE
            imageView?.visibility = View.GONE
        }
    }

    private fun releaseSurface() {
        if (!attached) return
        VirtualScreenManager.detachViewer()
        attached = false
    }

    // ── 手势 ────────────────────────────────────────────────────────────

    private fun onFrameTouch(view: View, event: MotionEvent): Boolean {
        if (collapsed) {
            if (event.actionMasked == MotionEvent.ACTION_UP) expand()
            return true
        }
        val p = params ?: return false
        val metrics = displayMetrics()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                downX = p.x; downY = p.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                if (!dragging) return true
                if (p.x <= 0 && dx < -dp(COLLAPSE_SWIPE_DP)) { collapse(); return true }
                if (p.x + p.width >= metrics.widthPixels && dx > dp(COLLAPSE_SWIPE_DP)) { collapse(); return true }
                p.x = (downX + dx).roundToInt().coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
                p.y = (downY + dy).roundToInt().coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
                runCatching { wm?.updateViewLayout(view, p) }
                if (closeVisible) positionClose()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) toggleClose()
                return true
            }
        }
        return false
    }

    private fun onGripTouch(view: View, event: MotionEvent): Boolean {
        val p = params ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                downX = p.width; downY = p.height
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dw = event.rawX - downRawX
                val dh = event.rawY - downRawY
                val metrics = displayMetrics()
                val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
                val minWidth = (shortSide * MIN_RATIO).roundToInt()
                val maxWidth = (shortSide * MAX_RATIO).roundToInt()
                val byWidth = downX + dw.roundToInt()
                val byHeight = ((downY + dh.roundToInt()) / aspect).toFloat()
                val target = if (abs(dw) >= abs(dh)) byWidth else byHeight.roundToInt()
                val width = target.coerceIn(minWidth, maxWidth.coerceAtLeast(minWidth))
                val height = (width * aspect).roundToInt().coerceAtLeast(dp(120))
                p.width = width
                p.height = height
                p.x = p.x.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
                p.y = p.y.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
                runCatching { container?.let { c -> wm?.updateViewLayout(c, p) } }
                if (closeVisible) positionClose()
                return true
            }
            MotionEvent.ACTION_UP -> return true
        }
        return false
    }

    // ── ✕ / 收起 / 恢复 ────────────────────────────────────────────────

    private fun toggleClose() { if (closeVisible) hideClose() else showClose() }

    private fun showClose() {
        val c = appCtx ?: return
        if (params == null) return
        val size = dp(CLOSE_SIZE_DP)
        val view = closeView ?: TextView(c).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            background = roundRect(HANDLE_COLOR, size / 2f)
            setOnClickListener { hideClose(); collapse() }
        }.also { closeView = it }
        val cp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        closeParams = cp
        closeVisible = true
        positionClose()
        if (view.parent == null) runCatching { wm?.addView(view, cp) }
    }

    private fun positionClose() {
        val p = params ?: return
        val cp = closeParams ?: return
        cp.x = (p.x + p.width / 2 - cp.width / 2).coerceAtLeast(0)
        cp.y = (p.y - cp.height - dp(6)).coerceAtLeast(0)
        closeView?.let { v -> if (v.parent != null) runCatching { wm?.updateViewLayout(v, cp) } }
    }

    private fun hideClose() {
        closeVisible = false
        closeView?.let { v -> if (v.parent != null) runCatching { wm?.removeView(v) } }
    }

    /** 收起：只留贴边把手；**不销毁虚拟屏**，Surface 交还避免小窗空转。 */
    private fun collapse() {
        val view = container ?: return
        val p = params ?: return
        if (collapsed) return
        hideClose()
        releaseSurface()
        collapsed = true
        restoredWidth = p.width
        restoredHeight = p.height
        val metrics = displayMetrics()
        edge = if (p.x + p.width / 2 < metrics.widthPixels / 2) Gravity.LEFT else Gravity.RIGHT
        p.width = dp(HANDLE_WIDTH_DP)
        p.height = dp(HANDLE_HEIGHT_DP)
        p.x = if (edge == Gravity.LEFT) 0 else metrics.widthPixels - p.width
        p.y = p.y.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        surfaceView?.visibility = View.GONE
        imageView?.visibility = View.GONE
        grip?.visibility = View.GONE
        view.background = roundRect(HANDLE_COLOR, dp(10).toFloat())
        runCatching { wm?.updateViewLayout(view, p) }
    }

    /** 恢复：还原尺寸/位置并重新接管 Surface。 */
    private fun expand() {
        val view = container ?: return
        val p = params ?: return
        if (!collapsed) return
        collapsed = false
        p.width = restoredWidth
        p.height = restoredHeight
        val metrics = displayMetrics()
        p.x = if (edge == Gravity.LEFT) 0 else metrics.widthPixels - p.width
        p.y = p.y.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        view.background = roundRect(FRAME_BG, dp(14).toFloat())
        surfaceView?.visibility = View.VISIBLE
        grip?.visibility = View.VISIBLE
        runCatching { wm?.updateViewLayout(view, p) }
        attachSurface()
    }

    // ── 环境 ────────────────────────────────────────────────────────────

    private fun dp(v: Int): Int = (v * density).roundToInt()

    private fun roundRect(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radius }

    @Suppress("DEPRECATION")
    private fun displayMetrics(): DisplayMetrics {
        val m = DisplayMetrics()
        runCatching {
            (appCtx?.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(m)
        }
        if (m.widthPixels == 0) {
            appCtx?.resources?.displayMetrics?.let {
                m.widthPixels = it.widthPixels; m.heightPixels = it.heightPixels; m.density = it.density
            }
        }
        return m
    }
}
