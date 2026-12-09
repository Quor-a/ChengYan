package com.seltran.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/**
 * 屏幕捕获控制器：包装 [MediaProjection]（媒体投影 / 录屏投屏）的抓帧能力。
 *
 * 与「特权 screencap」通道（[com.seltran.net.MainScreenCapture]）的分工：
 * - 特权通道：Shizuku / 无线调试 / Root 之一，快、可重复、无需用户每次点授权；
 * - 本控制器：**不需要任何特权**，但要用户在系统弹窗里点一次「立即开始」。
 *   两者互补 —— 有特权先走特权，没特权就走这里。
 *
 * ## 三条必须做对的系统约束（少一条就是「授权了却抓不到图」）
 * 1. `MediaProjection.Callback` 必须在 `createVirtualDisplay` **之前**注册
 *    （Android 14 起是硬要求，注册晚了直接抛 IllegalStateException）。
 * 2. Android 14 起，一次授权拿到的 token **只能建一个 VirtualDisplay**。所以
 *    [stop] 之后不能直接 [start]，必须让用户重新授权 —— [needsReconsent] 就是给
 *    调用方判断这一点的。
 * 3. 抓帧线程必须在自己的 HandlerThread 上，主线程抓图会被 SurfaceFlinger 拖住。
 *
 * ⚠️ 屏幕内容包含其它 App 的敏感信息（密码 / 聊天记录 / 支付页），
 * 只在用户明确授权后抓帧，且只把画面交给用户已经配好的模型端点。
 */
class ScreenCaptureController(private val appContext: Context) {

    private val tag = "SeltranScreenCapture"

    enum class State { IDLE, ATTACHED, RUNNING, STOPPED, ERROR }

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var lastError: String = ""
        private set

    /** 是否已拿到（用户授权过的）MediaProjection。 */
    val isAttached: Boolean get() = projection != null

    /** 是否正在抓帧（VirtualDisplay 已就绪）。 */
    val isRunning: Boolean get() = state == State.RUNNING

    /**
     * 是否必须先重新授权才能再抓帧。
     *
     * Android 14+ 的 token 只能建一次 VirtualDisplay：停过一次之后再 start 会抛
     * `SecurityException: Reusing the token is not allowed`。这里显式建模，
     * 免得调用方反复重试一个注定失败的动作。
     */
    @Volatile
    var needsReconsent: Boolean = false
        private set

    private var projection: MediaProjection? = null
    private var virtualDisplay: android.hardware.display.VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0
    private var displayCreated = false

    // ── 授权注入 ────────────────────────────────────────────────

    /**
     * 注入系统授权回调里拿到的 [MediaProjection]，并立刻开始抓帧。
     *
     * 由 [ScreenCaptureService] 调用（Android 14+ 必须在前台服务运行期调
     * `getMediaProjection`，不能在 Activity 里直接调）。
     *
     * @return 是否成功进入 RUNNING
     */
    @Synchronized
    fun attachAndStart(mp: MediaProjection): Boolean {
        // 🔴 顺序绝对不能反：先清旧状态（stopInternal 会把 handlerThread quit 并置空），
        //   再建线程。反过来的话 registerCallback 拿到的是 null handler ——
        //   AOSP 对 null handler 直接抛 IllegalArgumentException("handler must not be null")，
        //   于是"授权成功但一帧都抓不到"。
        stopInternal(keepProjection = false)
        projection = mp
        // 新 token = 新的"一次性额度"：必须把上一次的 display 记账清零，
        // 否则 start() 会因为 displayCreated=true 直接判"token 已用过"而拒绝启动 ——
        // 表现就是「第二次授权完了还是抓不到图」。
        displayCreated = false
        needsReconsent = false
        state = State.ATTACHED
        ensureWorker()
        // 约束 1：Callback 必须早于 createVirtualDisplay
        runCatching {
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.w(tag, "MediaProjection.onStop：用户或系统撤销了屏幕捕获授权")
                    stopInternal(keepProjection = false)
                    needsReconsent = true
                    state = State.STOPPED
                }
            }, handler)
        }.onFailure { Log.w(tag, "registerCallback 失败：${it.message}") }
        return start()
    }

    /** 抓帧线程（一次性建好；[stopInternal] 会把它清掉）。 */
    private fun ensureWorker() {
        if (handlerThread == null) {
            handlerThread = HandlerThread("SeltranScreenCapture").also { it.start() }
            handler = Handler(handlerThread!!.looper)
        }
    }

    /** 启动抓帧（在 [attachAndStart] 之后；或 stop 后重新授权再调）。 */
    @Synchronized
    fun start(): Boolean {
        val mp = projection
        if (mp == null) {
            fail("屏幕捕获未授权（还没拿到 MediaProjection）")
            return false
        }
        if (state == State.RUNNING) return true
        if (displayCreated) {
            // 约束 2
            needsReconsent = true
            fail("Android 14 起一次授权只能录一次屏：请重新点「开启屏幕捕获」授权")
            return false
        }
        return try {
            ensureMetrics()
            if (handler == null) {
                handlerThread = HandlerThread("SeltranScreenCapture").also { it.start() }
                handler = Handler(handlerThread!!.looper)
            }
            imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 3)
            virtualDisplay = mp.createVirtualDisplay(
                "SeltranScreenCapture",
                screenWidth, screenHeight, screenDensity,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface,
                null, handler,
            )
            displayCreated = true
            state = State.RUNNING
            lastError = ""
            Log.i(tag, "屏幕捕获已启动 ${screenWidth}x$screenHeight @${screenDensity}dpi")
            true
        } catch (e: Throwable) {
            Log.e(tag, "createVirtualDisplay 失败", e)
            // SecurityException 基本都是 token 复用；标记出来，别让上层反复重试
            if (e is SecurityException) needsReconsent = true
            fail(e.message ?: "屏幕捕获启动失败")
            false
        }
    }

    // ── 抓帧 ────────────────────────────────────────────────────

    /** 抓最近一帧并编码成 PNG。没有可用画面时返回 null。 */
    fun capturePng(): ByteArray? {
        val bmp = captureBitmap() ?: return null
        return try {
            ByteArrayOutputStream(1 shl 20).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.w(tag, "PNG 编码失败：${e.message}")
            null
        } finally {
            bmp.recycle()
        }
    }

    /** 抓最近一帧 Bitmap（调用方负责 recycle）。 */
    fun captureBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        if (state != State.RUNNING) return null
        return try {
            val image = reader.acquireLatestImage() ?: return null
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * screenWidth
                // 行对齐补齐：宽先按 padded 建，再裁掉右侧脏列
                val padded = Bitmap.createBitmap(
                    screenWidth + (if (pixelStride > 0) rowPadding / pixelStride else 0),
                    screenHeight,
                    Bitmap.Config.ARGB_8888,
                )
                padded.copyPixelsFromBuffer(buffer)
                if (rowPadding > 0) {
                    val cropped = Bitmap.createBitmap(padded, 0, 0, screenWidth, screenHeight)
                    padded.recycle()
                    cropped
                } else padded
            } finally {
                runCatching { image.close() }
            }
        } catch (e: Exception) {
            Log.w(tag, "acquireLatestImage 失败：${e.message}")
            null
        }
    }

    // ── 停止 / 释放 ─────────────────────────────────────────────

    /** 停止抓帧（保留 projection 实例，但 token 已不可复用 → [needsReconsent])。 */
    @Synchronized
    fun stop() {
        stopInternal(keepProjection = true)
        state = State.STOPPED
    }

    /** 完全释放（下一次要用必须重新授权）。 */
    @Synchronized
    fun release() {
        runCatching { projection?.stop() }
        stopInternal(keepProjection = false)
        state = State.IDLE
        needsReconsent = true
    }

    private fun stopInternal(keepProjection: Boolean) {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        handler = null
        if (displayCreated) needsReconsent = true
        if (!keepProjection) projection = null
        if (state == State.RUNNING) state = State.STOPPED
    }

    private fun ensureMetrics() {
        if (screenWidth > 0 && screenHeight > 0) return
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi
    }

    private fun fail(msg: String) {
        lastError = msg
        state = State.ERROR
        Log.w(tag, msg)
    }

    companion object {

        /**
         * 全局共享单例：AI 工具（[com.seltran.net.MediaTools]）与任何其它入口共用
         * **同一份**投影 —— 用户授权一次，之后所有截图都走它。
         */
        @Volatile
        private var sharedRef: ScreenCaptureController? = null

        @JvmStatic
        fun shared(context: Context): ScreenCaptureController =
            sharedRef ?: synchronized(this) {
                sharedRef ?: ScreenCaptureController(context.applicationContext).also { sharedRef = it }
            }

        /** 已有可用上下文时免传 Context 的入口（工具层用）。 */
        @JvmStatic
        fun sharedOrNull(): ScreenCaptureController? = sharedRef

        /** 构造系统授权 Intent（由 [ScreenCaptureHost] 的 launcher 发起）。 */
        @JvmStatic
        fun createConsentIntent(context: Context): Intent {
            val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            return mpm.createScreenCaptureIntent()
        }

        /** 当前系统是否支持屏幕捕获（几乎总是 true，留着给老 ROM 兜底判断）。 */
        @JvmStatic
        fun supported(context: Context): Boolean =
            context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
    }
}
