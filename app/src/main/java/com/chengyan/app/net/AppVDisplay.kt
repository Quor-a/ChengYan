package com.chengyan.app.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/**
 * App 自有虚拟屏（ZorvAI 同款架构）—— **不需要任何特权通道**。
 *
 * <h3>为什么整个重写</h3>
 * 之前 ChengYan 的建屏只有两条路，都必须先有「特权」：
 *  - AIDL（Shizuku UserService）里 createVirtualDisplay；
 *  - 常驻 app_process（VdHelper）里 createVirtualDisplay。
 *
 * 于是用户什么都没连时点「创建虚拟屏」，只能得到「没有任何 shell 级通道」——
 * 也就是他说的「根本没有屏怎么创建」。而且 VdHelper 那条路的启动命令把
 * `--nice-name` 放在 `/system/bin` **之前**（app_process 会把它当 VM option 直接退出），
 * 所以即使连了 adb 也起不来。
 *
 * <h3>正确事实（AOSP API 34 起）</h3>
 * `DisplayManager.createVirtualDisplay(String,int,int,int,Surface,int)` 自 **API 34** 起是
 * **公开 API**，应用可以创建「自己的内容」的私有虚拟屏 —— 唯一前提是必须带
 * [FLAG_OWN_CONTENT_ONLY]；不带它系统会把它当「屏幕镜像」，转而索要
 * CAPTURE_VIDEO_OUTPUT / MediaProjection 权限（普通应用拿不到，直接 SecurityException）。
 *
 * 所以：**App 自己的进程就能建屏**，Shizuku / 无线 ADB / Root 只用于「把第三方 App
 * 拉进这块屏并注入点击」（`am start --display N` / `input -d N`）。
 *
 * <h3>画面怎么来</h3>
 * VirtualDisplay 只有一个输出面：
 *  - 默认输出 = [ImageReader]（[screenshotPng] 直接取帧给模型看，不需要特权）；
 *  - 界面要显示时 [attachViewer] 把 SurfaceView 的 Surface 换上（`setSurface`），
 *    [detachViewer] 再换回 ImageReader。
 */
object AppVDisplay {

    private const val TAG = "chengyan-vd"

    // VirtualDisplay flags（数值与 android.hardware.display.DisplayManager 常量一致）
    private const val FLAG_PUBLIC = 1 shl 0
    private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
    private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8

    private const val MIN_EDGE = 240
    private const val MAX_EDGE = 4096

    /** API 34 起 createVirtualDisplay 对应用公开。 */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 34

    private class Rec(
        val display: VirtualDisplay,
        val reader: ImageReader,
        val thread: HandlerThread,
        val width: Int,
        val height: Int,
        val dpi: Int,
    ) {
        @Volatile var viewerAttached = false
    }

    private val lock = Any()
    @Volatile private var rec: Rec? = null
    @Volatile var lastError: String = ""
        private set

    val displayId: Int get() = rec?.display?.display?.displayId ?: -1
    val width: Int get() = rec?.width ?: 0
    val height: Int get() = rec?.height ?: 0
    val dpi: Int get() = rec?.dpi ?: 0
    val alive: Boolean get() = rec != null

    /**
     * 建屏。幂等：已存在直接返回。
     * @return null=成功；否则失败原因。
     */
    fun create(ctx: Context, w: Int = 0, h: Int = 0, dpi: Int = 0): String? {
        if (!supported) {
            lastError = "系统版本过低（API ${Build.VERSION.SDK_INT}）：应用自建虚拟屏需要 Android 14（API 34）以上"
            return lastError
        }
        synchronized(lock) {
            if (rec != null) return null
            val appContext = ctx.applicationContext
            val real = DisplayMetrics()
            @Suppress("DEPRECATION")
            (appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(real)

            // 尺寸取真机 0.62 比例缩小（太小则 dpi 缩放后控件挤，太大则 ImageReader 帧过重）
            val ww = (if (w > 0) w else Math.round(real.widthPixels * 0.62f)).coerceIn(MIN_EDGE, MAX_EDGE)
            val hh = (if (h > 0) h else Math.round(real.heightPixels * 0.62f)).coerceIn(MIN_EDGE, MAX_EDGE)
            val dd = (if (dpi > 0) dpi else Math.round(real.densityDpi * 0.62f)).coerceIn(120, 640)

            var reader: ImageReader? = null
            var thread: HandlerThread? = null
            try {
                thread = HandlerThread("chengyan-vd-reader").also { it.start() }
                reader = ImageReader.newInstance(ww, hh, PixelFormat.RGBA_8888, 3)
                // 取帧即丢：这里只做「最新帧缓存」，真正读像素在 screenshotPng 里现取
                reader.setOnImageAvailableListener({ src ->
                    runCatching { src.acquireLatestImage()?.close() }
                }, Handler(thread.looper))

                val flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
                    FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_ROTATES_WITH_CONTENT
                val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                val vd = dm.createVirtualDisplay(
                    "ChengYan VD",
                    ww, hh, dd,
                    reader.surface,
                    flags,
                ) ?: throw IllegalStateException("DisplayManager 返回 null VirtualDisplay")

                rec = Rec(vd, reader, thread, ww, hh, dd)
                lastError = ""
                Log.i(TAG, "created displayId=${vd.display.displayId} ${ww}x$hh@$dd")
                return null
            } catch (t: Throwable) {
                runCatching { reader?.close() }
                runCatching { thread?.quitSafely() }
                lastError = when (t) {
                    is SecurityException ->
                        "建屏被系统拒绝（${t.javaClass.simpleName}: ${t.message}）——本机型需要 OWN_CONTENT_ONLY 支持"
                    else -> "建屏失败：${t.javaClass.simpleName}: ${t.message ?: ""}"
                }
                Log.w(TAG, "create failed: $lastError")
                return lastError
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val r = rec ?: return
            rec = null
            runCatching { r.display.release() }
            runCatching { r.reader.close() }
            runCatching { r.thread.quitSafely() }
            Log.i(TAG, "released")
        }
    }

    /** 把界面上的 SurfaceView 挂成这块屏的输出面（用户就能真正「看到屏」）。 */
    fun attachViewer(surface: Surface?): Boolean {
        val r = rec ?: return false
        if (surface == null || !surface.isValid) return false
        return runCatching {
            r.display.surface = surface
            r.viewerAttached = true
            true
        }.getOrElse {
            lastError = "挂载预览面失败：${it.message}"
            false
        }
    }

    /** 交回 ImageReader 作为输出面（截图 / 关预览时用）。 */
    fun detachViewer() {
        val r = rec ?: return
        runCatching { r.display.surface = r.reader.surface }
        r.viewerAttached = false
    }

    val viewerAttached: Boolean get() = rec?.viewerAttached == true

    /**
     * 当前画面的 PNG。**不需要任何特权**（直接读 ImageReader）。
     *
     * 若界面正挂着 viewer（输出面被 SurfaceView 占用），ImageReader 收不到新帧，
     * 此时临时把输出面切回 reader、抓一帧、再切回 viewer —— 有一次极短的闪动，
     * 但保证模型永远看得到画面（这比「截图失败」有用得多）。
     */
    fun screenshotPng(sample: Int = 1): ByteArray? {
        val r = rec ?: return null
        val wasViewer = r.viewerAttached
        if (wasViewer) {
            runCatching { r.display.surface = r.reader.surface }
            Thread.sleep(180)
        }
        try {
            var img: android.media.Image? = null
            var waited = 0
            while (img == null && waited < 1200) {
                img = runCatching { r.reader.acquireLatestImage() }.getOrNull()
                if (img == null) {
                    Thread.sleep(60)
                    waited += 60
                }
            }
            val image = img ?: return null
            try {
                val plane = image.planes[0]
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadded = if (pixelStride > 0) (rowStride - pixelStride * image.width) / pixelStride else 0
                val buffer = plane.buffer.also { it.rewind() }
                val bmp = Bitmap.createBitmap(
                    image.width + rowPadded, image.height,
                    Bitmap.Config.ARGB_8888,
                )
                // 去掉行尾 padding（部分设备 rowStride 比 width*pixelStride 大，会花屏）
                bmp.copyPixelsFromBuffer(buffer)
                val out = if (rowPadded == 0) bmp else Bitmap.createBitmap(
                    bmp, 0, 0, image.width, image.height,
                )
                val scaled = if (sample > 1) Bitmap.createScaledBitmap(
                    out, out.width / sample, out.height / sample, true,
                ) else out
                val bos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.PNG, 90, bos)
                if (scaled !== out) scaled.recycle()
                if (out !== bmp) out.recycle()
                bmp.recycle()
                return bos.toByteArray()
            } finally {
                runCatching { image.close() }
            }
        } catch (t: Throwable) {
            lastError = "读帧失败：${t.message}"
            return null
        } finally {
            if (wasViewer) runCatching { r.display.surface = r.reader.surface }
            if (wasViewer) r.viewerAttached = true
        }
    }

    /** 画面签名（判断点击/滑动后界面是否变化），0=无画面。 */
    fun frameSignature(): Long {
        val r = rec ?: return 0L
        val wasViewer = r.viewerAttached
        if (wasViewer) {
            runCatching { r.display.surface = r.reader.surface }
            Thread.sleep(150)
        }
        try {
            val img = runCatching { r.reader.acquireLatestImage() }.getOrNull() ?: return 0L
            return try {
                val buf = img.planes[0].buffer
                var h = 0L
                val step = maxOf(1, buf.remaining() / 4096)
                var i = 0
                while (i < buf.remaining()) {
                    h = h * 31 + (buf.get(i).toInt() and 0xFF)
                    i += step
                }
                h
            } finally {
                runCatching { img.close() }
            }
        } catch (t: Throwable) {
            return 0L
        } finally {
            if (wasViewer) runCatching { r.display.surface = r.reader.surface }
            if (wasViewer) r.viewerAttached = true
        }
    }
}
