package com.chengyan.app.net

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 主屏截图（走特权通道的 `screencap`，不需要 MediaProjection 授权、不需要无障碍）。
 *
 * 为什么用 `screencap` + `base64` 两步：
 *  - 直接把 PNG 二进制从 shell 通道读回来会被行长/编码破坏（终端按文本处理）；
 *  - `toybox base64 -w0` 输出是纯文本，App 侧再解码，全程无损。
 *
 * 文件写在 `/data/local/tmp`（shell 可写、App 不需要存储权限），读完立刻删掉。
 */
object MainScreenCapture {

    private const val TAG = "MainScreenCapture"

    suspend fun capturePng(): ByteArray? = withContext(Dispatchers.IO) {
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
