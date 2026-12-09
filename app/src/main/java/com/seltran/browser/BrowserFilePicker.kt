package com.seltran.browser

import android.net.Uri
import android.webkit.ValueCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * `<input type=file>` 的取值通道。
 *
 * WebView 在 [BrowserOverlay] 里被 Compose 托管，`WebChromeClient` 拿不到 Activity，
 * 所以这里做一次"请求 → 界面拉起系统选择器 → 回填"的转交：
 *
 * 1. `onShowFileChooser` 调 [request]，把 `ValueCallback` 存下来；
 * 2. 界面侧（BrowserOverlay）注册了 `ActivityResultLauncher`，看到 [ticket] 变化就启动选择器；
 * 3. 选择结果回到 [deliver]，回调交给 WebView，页面继续上传。
 *
 * 两个坑：
 * - 回调**必须**被消费一次（包括用户取消时回 `null`），否则这个 `<input>` 会永久卡住；
 * - 同一时刻只能有一个待处理请求，新的请求会先把旧的以 `null` 收尾。
 */
object BrowserFilePicker {

    /** 自增票据：界面用 LaunchedEffect(ticket) 触发选择器。 */
    var ticket by mutableStateOf(0)
        private set

    /** 本次允许的 MIME（来自 accept 属性；空 = 不限）。 */
    var acceptTypes: List<String> = emptyList()
        private set

    var allowMultiple by mutableStateOf(false)
        private set

    private var callback: ValueCallback<Array<Uri>>? = null

    fun request(cb: ValueCallback<Array<Uri>>, accept: List<String>, multiple: Boolean) {
        // 旧请求先收尾，避免页面以为还在等
        callback?.let { runCatching { it.onReceiveValue(null) } }
        callback = cb
        acceptTypes = accept
        allowMultiple = multiple
        ticket++
    }

    /** 界面把选择结果交回来；[uris] 为空表示用户取消。 */
    fun deliver(uris: Array<Uri>?) {
        val cb = callback ?: return
        callback = null
        runCatching { cb.onReceiveValue(if (uris.isNullOrEmpty()) null else uris) }
    }

    /** 页面导航/关闭时收尾，防止回调泄漏。 */
    fun cancelPending() {
        val cb = callback ?: return
        callback = null
        runCatching { cb.onReceiveValue(null) }
    }
}
