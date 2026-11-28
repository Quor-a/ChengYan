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
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import java.io.ByteArrayOutputStream

/**
 * 后台虚拟屏（按 ZorvAI `VdisplayController` 重写）。
 *
 * <h3>这块屏是什么</h3>
 * 一块**由 App 自己进程创建**的虚拟显示器，用途是「AI 在用户看不见的屏上操作真实应用」。
 * 屏里跑的是**第三方应用**（微信、设置、浏览器…），不是本 App 的任何界面。
 *
 * <h3>为什么不再有 AIDL / 常驻进程两条引擎</h3>
 * 旧实现把建屏拆成三条路（App 内建屏 / Shizuku AIDL 服务里建 / app_process 常驻进程里建），
 * 每条都在别的地方各自造帧、各自算尺寸 —— 这就是「乱七八糟」的来源，而且后两条把
 * app_process 那套 DSH 玩法搬了进来，跟 ZorvAI 的做法根本不是一回事。
 *
 * ZorvAI 只有一条路：**App 进程内 `DisplayManager.createVirtualDisplay`**（AOSP API 34 起公开）。
 * 建屏、取帧、挂预览全部零特权；Shizuku / 无线 ADB / Root **只**用于两件事：
 *  ① 把第三方应用拉进这块屏（`am start --display N`）；
 *  ② 往屏里注入输入（`input -d N`）。
 *
 * <h3>flags 是设备实测结论，不要改</h3>
 * `PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL | ROTATES_WITH_CONTENT`
 * 其中 [FLAG_OWN_CONTENT_ONLY] 是**非系统应用建屏的必备条件**：缺它系统按「屏幕镜像」处理，
 * 转而索要 ADD_MIRROR_DISPLAY / CAPTURE_VIDEO_OUTPUT / MediaProjection，普通应用直接
 * SecurityException。（`FLAG_PUBLIC` 在 Android 13+ 只对系统应用生效，这里保留无副作用。）
 *
 * <h3>画面怎么来</h3>
 * VirtualDisplay 只有一个输出面：
 *  - 默认输出 = [ImageReader]（[screenshotPng] 取帧给模型看，零特权）；
 *  - 有查看器时（设置页预览 / 桌面浮窗）把 SurfaceView 的 Surface 换上去（`setSurface`）。
 */
object AppVDisplay {

    private const val TAG = "chengyan-vd"

    /** 单屏别名，与 ZorvAI 的 `virtual-N` 命名保持一致（本版上限 1 块）。 */
    const val ALIAS = "virtual-1"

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
        val scale: Double,
    ) {
        /** 当前挂着的查看器身份（同一 Surface 不允许被两个查看器同时占用）。 */
        @Volatile var viewerId: String? = null
        @Volatile var viewerAttached = false
        /** 最后一次被使用（建屏/截图/输入/拉起都刷新），供空闲回收判定。 */
        @Volatile var lastUsedAt: Long = SystemClock.elapsedRealtime()
    }

    private val lock = Any()
    @Volatile private var rec: Rec? = null
    @Volatile var lastError: String = ""
        private set

    val displayId: Int get() = rec?.display?.display?.displayId ?: -1
    val width: Int get() = rec?.width ?: 0
    val height: Int get() = rec?.height ?: 0
    val dpi: Int get() = rec?.dpi ?: 0
    val scale: Double get() = rec?.scale ?: 0.0
    val alive: Boolean get() = rec != null

    /** 内容尺寸（虚拟屏自身像素宽高），浮窗/预览按它保持宽高比。 */
    fun contentSize(): Pair<Int, Int>? = rec?.let { it.width to it.height }

    /** 刷新使用时间（任何「用到这块屏」的操作都应调它）。 */
    fun touch() {
        rec?.lastUsedAt = SystemClock.elapsedRealtime()
    }

    /** 距上次使用的毫秒数；无屏返回 0。 */
    fun idleMs(): Long = rec?.let { SystemClock.elapsedRealtime() - it.lastUsedAt } ?: 0L

    /**
     * 建屏。幂等：已存在直接返回 null（复用，不重建）。
     *
     * @param w/h/dpi 显式尺寸，0 = 按 [VScreenPrefs.scale] 从真机等比缩放。
     * @param scaleOverride 调用方指定缩放（0 = 读设置）。
     * @return null=成功；否则失败原因。
     */
    fun create(ctx: Context, w: Int = 0, h: Int = 0, dpi: Int = 0, scaleOverride: Double = 0.0): String? {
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

            val sc = if (scaleOverride > 0) scaleOverride.coerceIn(0.4, 1.0) else VScreenPrefs.scale(appContext)
            // 尺寸按真机等比缩放（ZorvAI 默认 0.75）：太小控件挤、太大 ImageReader 帧过重
            val ww = (if (w > 0) w else Math.round(real.widthPixels * sc).toInt()).coerceIn(MIN_EDGE, MAX_EDGE)
            val hh = (if (h > 0) h else Math.round(real.heightPixels * sc).toInt()).coerceIn(MIN_EDGE, MAX_EDGE)
            val dd = (if (dpi > 0) dpi else Math.round(real.densityDpi * sc).toInt()).coerceIn(120, 640)

            var reader: ImageReader? = null
            var thread: HandlerThread? = null
            try {
                thread = HandlerThread("chengyan-vd-reader").also { it.start() }
                reader = ImageReader.newInstance(ww, hh, PixelFormat.RGBA_8888, 3)
                // 取帧即丢：只做「最新帧缓存」，真正读像素在 screenshotPng 里现取
                reader.setOnImageAvailableListener({ src ->
                    runCatching { src.acquireLatestImage()?.close() }
                }, Handler(thread.looper))

                val flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
                    FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_ROTATES_WITH_CONTENT
                val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                val vd = dm.createVirtualDisplay(
                    "ChengYan $ALIAS",
                    ww, hh, dd,
                    reader.surface,
                    flags,
                ) ?: throw IllegalStateException("DisplayManager 返回 null VirtualDisplay")

                rec = Rec(vd, reader, thread, ww, hh, dd, sc)
                lastError = ""
                Log.i(TAG, "created alias=$ALIAS displayId=${vd.display.displayId} ${ww}x$hh@$dd scale=$sc")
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

    /**
     * 把查看器的 Surface 挂成输出面（设置页预览 / 桌面浮窗）。
     *
     * 仲裁：一块屏的输出面同时只能被一个查看器占用。别的查看器来挂 → 返回 false（不抢）；
     * 同一查看器重复挂 → 幂等成功。
     */
    fun attachViewer(viewerId: String, surface: Surface?): Boolean {
        val r = rec ?: return false
        if (surface == null || !surface.isValid) return false
        val id = viewerId.ifBlank { "settings" }
        synchronized(lock) {
            val owner = r.viewerId
            if (owner != null && owner != id && r.viewerAttached) {
                lastError = "查看器 $owner 正占用这块屏"
                return false
            }
            return runCatching {
                r.display.surface = surface
                r.viewerId = id
                r.viewerAttached = true
                lastUsedAtNow(r)
                true
            }.getOrElse {
                lastError = "挂载预览面失败：${it.message}"
                false
            }
        }
    }

    /** 交回 ImageReader 作为输出面（截图 / 关预览时用）。 */
    fun detachViewer(viewerId: String? = null) {
        val r = rec ?: return
        synchronized(lock) {
            // 指定了 viewer 但不是当前占用者 → 不动（避免 A 关闭时把 B 的面摘掉）
            if (viewerId != null && r.viewerId != null && r.viewerId != viewerId) return
            runCatching { r.display.surface = r.reader.surface }
            r.viewerAttached = false
            r.viewerId = null
        }
    }

    val viewerAttached: Boolean get() = rec?.viewerAttached == true

    private fun lastUsedAtNow(r: Rec) {
        r.lastUsedAt = SystemClock.elapsedRealtime()
    }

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
        val viewerSurface = if (wasViewer) runCatching { r.display.surface }.getOrNull() else null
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
            lastUsedAtNow(r)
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
                    out, (out.width / sample).coerceAtLeast(1), (out.height / sample).coerceAtLeast(1), true,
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
            if (wasViewer && viewerSurface != null) {
                runCatching { r.display.surface = viewerSurface }
                r.viewerAttached = true
            }
        }
    }

    /** 画面签名（判断点击/滑动后界面是否变化），0=无画面。 */
    fun frameSignature(): Long {
        val r = rec ?: return 0L
        val wasViewer = r.viewerAttached
        val viewerSurface = if (wasViewer) runCatching { r.display.surface }.getOrNull() else null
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
            if (wasViewer && viewerSurface != null) {
                runCatching { r.display.surface = viewerSurface }
                r.viewerAttached = true
            }
        }
    }
}

/**
 * 虚拟屏偏好（对齐 ZorvAI `VdisplayPrefs`）：分辨率档位 0.5 / 0.75 / 1.0，默认 0.75。
 * densityDpi 同比例缩放，否则屏里控件会挤成一团或大得离谱。
 */
object VScreenPrefs {
    private const val PREFS = "chengyan-vscreen"
    private const val KEY_SCALE = "resolutionScale"

    /** 可选档位（设置页直接铺这三个按钮）。 */
    val SCALES: List<Double> = listOf(0.5, 0.75, 1.0)

    fun scale(context: Context): Double {
        val stored = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_SCALE, 0.75f)
        return stored.toDouble().coerceIn(0.4, 1.0)
    }

    fun setScale(context: Context, value: Double) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_SCALE, value.coerceIn(0.4, 1.0).toFloat()).apply()
    }
}
