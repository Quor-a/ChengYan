package com.seltran.auto

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.seltran.SeltranApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 端侧 JS 沙箱（工作流 `EXEC{mode:"js"}` 节点的执行后端）。
 * 为什么用 WebView 而不是引一个 QuickJS/rhino：
 * - 这个 App 没有 JS 引擎依赖，新增 5MB 级 native 依赖只为一个「算个数、拼个串」的节点不值；
 * - WebView 系统自带、已经因为内置浏览器存在，用无界面实例跑一段脚本零新增体积；
 * - 沙箱天然隔离：`allowFileAccess=false` + `about:blank` 源，拿不到 App 私有文件。
 * 🔴 三个必须注意的点：
 * 1. **必须在主线程创建 WebView**（`withContext(Dispatchers.Main)`），子线程 new WebView 直接崩；
 * 2. 用完立刻 `destroy()` —— WebView 是重资源，工作流可能一次跑几十个节点；
 * 3. 不能靠 `evaluateJavascript` 的返回值回调（它只回 JSON 字面量，对象/异常都不好处理），
 *    改注入一个 `SeltranBridge.post(String)` 把 `String(结果)` 回传，异常也走同一条路
 *    —— 否则脚本抛错时协程会一直等到超时，日志里只能看到「超时」看不到原因。
 */
object JsSandbox {

    private const val TIMEOUT_MS = 8_000L

    /**
     * 执行一段 JS，返回脚本的字符串结果。
     * `code` 会被包进一层函数体，所以里面可以直接写 `return 1 + 1;`，
     * 也可以写多条语句 —— 这是工作流里最自然的写法。
     */
    suspend fun eval(code: String): String = withContext(Dispatchers.Main) {
        val app = runCatching { SeltranApp.instance }.getOrNull()
            ?: return@withContext "JS 沙箱不可用：App 未初始化"
        val out = CompletableDeferred<String>()
        var wv: WebView? = null
        try {
            val wrapped = buildString {
                append("(function(){try{")
                append("var __v=(function(){")
                append(code)
                append("\n})();")
                append("SeltranBridge.post(__v===undefined?'':String(__v));")
                append("}catch(e){SeltranBridge.post('JS 错误: '+(e&&e.message?e.message:String(e)));}})();")
            }
            wv = createWebView(app, wrapped, out)
            withTimeoutOrNull(TIMEOUT_MS) { out.await() } ?: "JS 执行超时（>${TIMEOUT_MS}ms）"
        } catch (e: Throwable) {
            "JS 沙箱异常：${e.message ?: e::class.simpleName}"
        } finally {
            // 主动销毁：不销毁的 WebView 会一直持有渲染进程与 JNI 引用，
            // 工作流连跑几次就会看到内存往上爬。
            runCatching { wv?.destroy() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        app: SeltranApp,
        wrapped: String,
        out: CompletableDeferred<String>,
    ): WebView {
        val wv = WebView(app)
        wv.settings.apply {
            javaScriptEnabled = true
            // 沙箱纪律：不许读本地文件/内容提供者，脚本只能算数据
            allowFileAccess = false
            allowContentAccess = false
            databaseEnabled = false
            domStorageEnabled = false
        }
        wv.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun post(s: String) {
                    if (!out.isCompleted) out.complete(s)
                }
            },
            "SeltranBridge",
        )
        // 🔴 必须等 onPageFinished 再注入：loadDataWithBaseURL 是异步的，
        //    立刻 evaluateJavascript 会在页面还没就绪时被部分 ROM 静默丢弃，
        //    表现为「JS 执行超时」而脚本本身没问题。
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript(wrapped, null)
            }
        }
        // about:blank 源：脚本碰不到网络与文件
        wv.loadDataWithBaseURL(null, "<html><body></body></html>", "text/html", "utf-8", null)
        return wv
    }
}
