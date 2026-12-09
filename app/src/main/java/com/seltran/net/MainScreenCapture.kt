package com.seltran.net

import android.util.Base64
import android.util.Log
import com.seltran.vision.ScreenCaptureController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 主屏截图 —— **两条通道，按能力顺序自动选择**。
 *
 * ## 通道 1：MediaProjection（媒体投影 / 系统授权）
 * 用户在「要开始使用 Seltran 录制或投放吗？」那个系统弹窗点过「立即开始」之后，
 * [ScreenCaptureController] 就持有一份活的投影，`ImageReader` 里随时有最新一帧。
 * **不需要 Shizuku / Root / 无线调试**，这是绝大多数用户唯一走得通的通道。
 *
 * ## 通道 2：特权 `screencap`（Shizuku / 无线调试 / USB / Root）
 * 不需要任何授权弹窗，快且可反复抓，但有特权前置条件。
 *
 * 为什么用 `screencap` + `base64` 两步（通道 2 内部细节）：
 *  - 直接把 PNG 二进制从 shell 通道读回来会被行长/编码破坏（终端按文本处理）；
 *  - `toybox base64 -w0` 输出是纯文本，App 侧再解码，全程无损。
 *  - 文件写在 `/data/local/tmp`（shell 可写、App 不需要存储权限），读完立刻删掉。
 *
 * 两条都不通时返回 null，调用方应把 [describeChannels] 的结果一起回给模型/用户 ——
 * 「截图失败」这四个字对排查毫无帮助。
 */
object MainScreenCapture {

    private const val TAG = "MainScreenCapture"

    /** 当前是否有可抓帧的 MediaProjection 投影。 */
    fun projectionReady(): Boolean =
        runCatching { ScreenCaptureController.sharedOrNull()?.isRunning == true }.getOrDefault(false)

    /** 当前可用通道的人话描述（失败时拼进返回值，便于定位）。 */
    fun describeChannels(): String {
        val p = if (projectionReady()) "屏幕捕获授权：已开启"
        else {
            val c = runCatching { ScreenCaptureController.sharedOrNull() }.getOrNull()
            when {
                c == null -> "屏幕捕获授权：未申请"
                c.needsReconsent -> "屏幕捕获授权：需重新授权（Android 14 起一次授权仅可录一次）"
                c.isAttached -> "屏幕捕获授权：已授权但未在抓帧（${c.lastError.ifBlank { "未启动" }}）"
                else -> "屏幕捕获授权：未授权"
            }
        }
        return "$p；特权通道：" + PrivilegedShell.describe()
    }

    /**
     * 抓一张 PNG。
     *
     * @return PNG 字节；两条通道都不可用时返回 null
     */
    suspend fun capturePng(): ByteArray? = withContext(Dispatchers.IO) {
        projectionPng()?.let { return@withContext it }
        privilegedPng()
    }

    /** 只走 MediaProjection（不看特权）。给需要"确认这就是投影画面"的场景用。 */
    fun projectionPng(): ByteArray? = runCatching {
        val c = ScreenCaptureController.sharedOrNull() ?: return null
        if (!c.isRunning) return null
        c.capturePng()
    }.onFailure { Log.w(TAG, "投影抓帧失败：${it.message}") }.getOrNull()

    /** 只走特权 `screencap`。 */
    suspend fun privilegedPng(): ByteArray? = withContext(Dispatchers.IO) {
        val path = "/data/local/tmp/cy_screen_${System.currentTimeMillis()}.png"
        try {
            PrivilegedShell.exec("screencap -p $path", 20_000)
            val b64 = PrivilegedShell.exec("base64 -w0 $path", 30_000).trim()
            PrivilegedShell.exec("rm -f $path", 5_000)
            if (b64.isEmpty()) return@withContext null
            Base64.decode(b64, Base64.DEFAULT)
        } catch (e: Exception) {
            Log.w(TAG, "capturePng failed: ${e.message}")
            runCatching { PrivilegedShell.exec("rm -f $path", 5_000) }
            null
        }
    }
}

/** PhoneTools 里的简写入口（保持原有 `screen(capture)` 行为不变）。 */
internal suspend fun screenshotMainScreen(): ByteArray? = MainScreenCapture.capturePng()
