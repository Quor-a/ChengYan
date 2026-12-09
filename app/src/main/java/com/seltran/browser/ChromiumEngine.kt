package com.seltran.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebResourceResponse
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * 系统渲染引擎：Android System WebView（Blink）。
 * 站点"打不开/被降级"的场景不打"换内核"这张牌，而由 [BrowserNet] 的 UA 切换
 * 与 [BrowserCerts] 的证书策略解决。
 * ## 关键实现要点（都是踩过的）
 * 1. **View 只创建一次**：切标签时 Compose 会把 AndroidView 拆掉再挂回来，
 *    若在 `onRelease` 里 `destroy()`，回来就是白屏。这里缓存 WebView 复用；
 *    真正释放只在标签关闭 / 浏览器退出时（[destroy]）。
 * 2. **JS 求值必须在主线程**：`evaluateJavascript` 只能在创建它的线程调用，
 *    工具分发跑在 Default，所以每次都 `withContext(Main)`。
 * 3. **等待导航用 CompletableDeferred**：`onPageFinished` 对 iframe / 重定向会
 *    多次触发，一次性 Deferred + 兜底超时最稳。
 * 4. **证书与认证是本层的一等公民**：SSL 错误、mTLS 请求、HTTP 认证、
 *    下载、新窗口都在这里接住 —— 缺任何一个，浏览器都会在真实站点上"卡住"。
 */
@SuppressLint("SetJavaScriptEnabled")
class ChromiumEngine(private val context: Context) : BrowserEngine {

    @Volatile override var url: String = ""
        private set
    @Volatile override var title: String = ""
        private set
    @Volatile override var canGoBack: Boolean = false
        private set
    @Volatile override var canGoForward: Boolean = false
        private set
    @Volatile override var loading: Boolean = false
        private set
    @Volatile override var lastError: String = ""

    private var webView: WebView? = null
    private var idleDeferred: CompletableDeferred<LoadResult>? = null

    /**
     * 视图代号：渲染进程崩溃（OOM / 站点把 Blink 搞挂）后必须换一个新 WebView。
     * Compose 的 AndroidView 只认 factory 第一次返回的实例，所以对外暴露这个代号，
     * UI 用它做 key 重新挂载；否则崩溃后界面是一块白板，用户以为"浏览器坏了"。
     */
    @Volatile private var generation = 0
    override val viewGeneration: Int get() = generation

    /** 引擎自身标识：抓包记录带上它，多标签时能分清是谁发的请求。 */
    private val engineTag: String = "engine-" + Integer.toHexString(System.identityHashCode(this))

    /**
     * 本次导航的「从哪来 / 要去哪」。
     * 只靠 `onPageFinished` 判定"加载完了"是不够的：它对重定向链、`about:blank`、
     * 同文档锚点都会提前触发，于是「跳转还没发生」会被误判成「新页面已就绪」，
     * 后续 read/js 拿到的就是**上一页**内容（用户实测到的就是这种假成功）。
     * 所以等待时必须还能回答"现在这一页是不是目标页" —— 靠这两个值比对。
     */
    @Volatile private var navFrom: String = ""
    @Volatile private var navTarget: String = ""

    /** 当前文档状态（JS 回传）。 */
    private data class DocProbe(val url: String, val ready: String, val title: String)

    /** 内核出厂默认 UA（切回移动版时要用它）。 */
    private var defaultUa: String = ""

    /** 最近一次 HTTP 认证的结果，供工具回报。 */
    @Volatile var lastHttpAuth: String = ""

    /** 网页全屏视频（`<video>` 点全屏）时挂在外层容器里的那个 View。 */
    private var videoView: View? = null
    private var videoContainer: android.widget.FrameLayout? = null
    private var videoHideCallback: WebChromeClient.CustomViewCallback? = null

    /** 进度回调 → 交给标签页展示（UI 用）。 */
    var onProgress: ((Int) -> Unit)? = null

    val hasView: Boolean get() = webView != null

    override fun view(): View {
        webView?.let { return it }
        val wv = WebView(context)
        webView = wv
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            // 混排内容用兼容模式：不少站点主文档 https、图片 http，全拦会半页空白
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            // 多窗口：target=_blank / window.open 要能开成新标签，否则点了没反应
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = true
            defaultUa = userAgentString
            userAgentString = BrowserNet.resolveUa(defaultUa)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, BrowserNet.thirdPartyCookies)
        // 开发者工具的页面内 hook 通道（只写缓冲区，不暴露系统能力，见 BrowserDevTools.Bridge）
        runCatching { wv.addJavascriptInterface(BrowserDevTools.Bridge(engineTag), "SeltranDev") }
        // 官方调试通道：debug 包允许 chrome://inspect 直接挂上来，不在 App 里造一套伪 CDP
        runCatching { WebView.setWebContentsDebuggingEnabled(com.seltran.BuildConfig.DEBUG) }

        wv.webViewClient = object : WebViewClient() {

            override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                loading = true
                val next = u ?: url
                // 点链接跳转不经过 load()，这里补记"从哪来"：
                // 没有它就无法区分「新页面已就绪」和「旧页面原地站着没动」。
                if (next != url && !sameDoc(next, navTarget)) navFrom = url
                url = next
                lastError = ""
                if (idleDeferred == null) idleDeferred = CompletableDeferred()
            }

            override fun onPageFinished(view: WebView?, u: String?) {
                loading = false
                if (!u.isNullOrBlank()) url = u
                title = view?.title.orEmpty()
                canGoBack = view?.canGoBack() ?: false
                canGoForward = view?.canGoForward() ?: false
                // 兜底再注一次：部分站点在 commit 阶段还没有 document，hook 会静默失败
                view?.evaluateJavascript(BrowserDevTools.injectScript(), null)
                idleDeferred?.complete(LoadResult(true, url, title))
                idleDeferred = null
            }

            /**
             * 文档可见即注入。
             * 放在 onPageFinished 太晚：SPA 的首屏 XHR 早就发完了，抓包会缺最关键的那几条。
             * onPageCommitVisible 是文档已经挂上、脚本可能还没跑的时间点，最接近 DevTools 的
             * "Page.addScriptToEvaluateOnNewDocument"。
             */
            override fun onPageCommitVisible(view: WebView?, u: String?) {
                view?.evaluateJavascript(BrowserDevTools.injectScript(), null)
            }

            /**
             * 资源级抓包。
             * 不返回自定义响应（返回 null = 照常走网络），只旁路记录；**绝不在这里重发请求**，
             * 否则 POST、一次性签名、文件上传全会被破坏。
             */
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val r = request ?: return null
                runCatching {
                    BrowserDevTools.recordRequest(
                        url = r.url.toString(),
                        method = r.method,
                        headers = r.requestHeaders.orEmpty(),
                        mainFrame = r.isForMainFrame,
                    )
                }
                return null
            }

            /**
             * 渲染进程崩溃：不接管的话系统会直接把整个 App 杀掉。
             * 这里换一个新 WebView 并重新加载当前地址 —— 用户看到的是一次自动恢复，
             * 而不是"浏览器点两下就闪退"。
             */
            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?,
            ): Boolean {
                val crashed = detail?.didCrash() ?: true
                lastError = if (crashed) "页面渲染进程崩溃（多为内存不足），已自动重建"
                            else "渲染进程被系统回收，已自动重建"
                recoverView()
                return true
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?,
            ) {
                // 只认主文档的错误：子资源（图片/统计脚本）失败不该让整页判定为失败。
                if (request?.isForMainFrame != true) return
                loading = false
                lastError = error?.description?.toString().orEmpty().ifBlank { "加载失败" }
                idleDeferred?.complete(LoadResult(false, url, title, lastError))
                idleDeferred = null
            }

            /**
             * 页面内导航。
             *
             * http/https 一律交给内核（这是应用内浏览器）；但 `tel:` / `mailto:` / `weixin://` /
             * `intent://` 这类**外部协议**必须转给系统，否则点了完全没反应 —— 用户会以为
             * "内置浏览器连打电话都不行"。旧实现无条件 return false，就是这个毛病。
             */
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val u = request?.url ?: return false
                val scheme = u.scheme?.lowercase().orEmpty()
                if (scheme in setOf("http", "https", "file", "about", "data", "javascript", "blob", "content")) {
                    return false
                }
                val act = BrowserHost.activity()
                runCatching {
                    val intent = if (scheme == "intent") {
                        android.content.Intent.parseUri(u.toString(), android.content.Intent.URI_INTENT_SCHEME)
                    } else {
                        android.content.Intent(android.content.Intent.ACTION_VIEW, u)
                    }
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    (act ?: context).startActivity(intent)
                }.onFailure { lastError = "没有应用能打开这个 $scheme 链接" }
                return true
            }

            /**
             * 证书不受信任时的决策。
             * 交给 [BrowserCerts]：它按「主机白名单 > 全局放行 > 严格拒绝 > 询问」定序，
             * 询问态会把 handler 排进队列，用户点、或 AI 发 `tls allow/deny` 都能收尾。
             * 注意 handler **只能被消费一次**，所以闸门在 TlsChallenge 里。
             */
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                if (handler == null) return
                val err = error ?: return
                val u = err.url ?: url
                val host = runCatching { Uri.parse(u).host.orEmpty() }.getOrDefault("")
                BrowserCerts.onSslError(
                    url = u,
                    host = host,
                    code = err.primaryError,
                    description = err.toString(),
                    onProceed = { runCatching { handler.proceed() } },
                    onCancel = {
                        runCatching { handler.cancel() }
                        loading = false
                        lastError = "证书不受信任，已拦截：$host"
                        idleDeferred?.complete(LoadResult(false, u, title, lastError))
                        idleDeferred = null
                    },
                    onPending = {
                        loading = false
                        lastError = "证书待确认（$host）：" +
                            BrowserCerts.describeSslCode(err.primaryError, err.toString())
                        idleDeferred?.complete(LoadResult(false, u, title, lastError))
                        idleDeferred = null
                    },
                )
            }

            /** 站点要客户端证书（mTLS）：用当前选中的那张回，没有就如实取消。 */
            override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest?) {
                val r = request ?: return
                if (!BrowserCerts.handleClientCertRequest(r)) runCatching { r.cancel() }
            }

            /** HTTP Basic / Digest 认证：按主机取已存凭据，没有就取消（并把原因记下来）。 */
            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?,
            ) {
                val h = handler ?: return
                val auth = BrowserNet.findAuth(host.orEmpty())
                if (auth != null) {
                    lastHttpAuth = "${host} 用账号 ${auth.user} 认证通过"
                    runCatching { h.proceed(auth.user, auth.password) }
                } else {
                    lastHttpAuth = "${host} 要求认证（realm=${realm.orEmpty()}），当前没有可用凭据"
                    runCatching { h.cancel() }
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView?, newProgress: Int) {
                onProgress?.invoke(newProgress)
            }

            /** 控制台：面板能看到页面自己的报错，AI 也能据此定位"为什么点了没反应"。 */
            override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                val m = msg ?: return false
                BrowserDevTools.recordConsole(m.messageLevel().name.lowercase(), m.message(), m.sourceId().orEmpty())
                return true
            }

            /**
             * `<input type=file>`：不实现的话点了完全没反应（浏览器"上传坏了"的经典原因）。
             * 真正的选择器由 Compose 侧注册的 ActivityResultLauncher 打开，
             * 这里只把回调交出去（WebView 在悬浮层里，拿不到 Activity）。
             */
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                val cb = filePathCallback ?: return false
                val accept = fileChooserParams?.acceptTypes?.filter { it.isNotBlank() }.orEmpty()
                val multiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                BrowserFilePicker.request(cb, accept, multiple)
                return true
            }

            override fun onReceivedTitle(v: WebView?, t: String?) {
                if (!t.isNullOrBlank()) title = t
            }

            /**
             * `target=_blank` / `window.open` 开新窗口。
             * 必须现在就把新标签的引擎建好并把它的 WebView 交回给系统 ——
             * 否则浏览器点了链接什么都不会发生（等于功能缺失）。
             */
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tab = BrowserHub.newTab()
                val eng = ChromiumEngine(context)
                tab.engine = eng
                val newWv = runCatching { eng.view() as? WebView }.getOrNull() ?: return false
                transport.webView = newWv
                resultMsg.sendToTarget()
                return true
            }

            /** 摄像头/麦克风（WebRTC）：只有应用本身已授权才放行，否则如实拒绝。 */
            override fun onPermissionRequest(request: PermissionRequest?) {
                val r = request ?: return
                val granted = r.resources.all { res ->
                    when (res) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                            context.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        else -> true
                    }
                }
                if (granted) {
                    runCatching { r.grant(r.resources) }
                } else {
                    runCatching { r.deny() }
                    lastError = "页面请求摄像头/麦克风，应用尚未授权"
                }
            }

            /**
             * 网页视频全屏。
             * 不接这个回调，B 站/YouTube 点全屏就是"闪一下没反应"。
             * 做法与系统浏览器一致：把自定义 View 铺到 Activity 的内容区顶层，退出时移除。
             */
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                val v = view ?: return
                val act = BrowserHost.activity() ?: return
                if (videoContainer != null) return
                val root = act.findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
                val box = android.widget.FrameLayout(act).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    addView(v, android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                }
                root.addView(box, android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                videoView = v
                videoContainer = box
                // 记住回调，退出时由 onHideCustomView 收尾（WebView 需要它把状态还原）
                videoHideCallback = callback
            }

            override fun onHideCustomView() {
                hideVideoFullscreen()
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?,
            ) {
                callback?.invoke(origin, true, false)
            }
        }

        wv.setDownloadListener(DownloadListener { u, ua, disposition, mime, length ->
            val item = BrowserNet.startDownload(u, ua, disposition, mime, length)
            if (item == null) lastError = "下载没能启动：$u"
        })

        return wv
    }

    /** UA / 第三方 Cookie 之类改了之后，让内核重新读一遍。 */
    override fun applyNetSettings() {
        val wv = webView ?: return
        runCatching {
            if (defaultUa.isBlank()) defaultUa = wv.settings.userAgentString
            wv.settings.userAgentString = BrowserNet.resolveUa(defaultUa)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, BrowserNet.thirdPartyCookies)
        }
    }

    override fun load(u: String) {
        val target = u.trim()
        if (target.isBlank()) return
        val from = webView?.url.orEmpty().ifBlank { url }
        navFrom = if (sameDoc(from, target)) "" else from
        navTarget = target
        url = target
        lastError = ""
        idleDeferred = CompletableDeferred()
        val wv = view() as? WebView ?: run { lastError = "浏览器视图未就绪"; return }
        wv.post { wv.loadUrl(target) }
    }

    override fun goBack(): Boolean {
        val wv = webView ?: return false
        if (!wv.canGoBack()) return false
        navFrom = wv.url.orEmpty()
        navTarget = ""
        idleDeferred = CompletableDeferred()
        wv.post { wv.goBack() }
        return true
    }

    override fun goForward(): Boolean {
        val wv = webView ?: return false
        if (!wv.canGoForward()) return false
        navFrom = wv.url.orEmpty()
        navTarget = ""
        idleDeferred = CompletableDeferred()
        wv.post { wv.goForward() }
        return true
    }

    override fun reload() {
        val wv = webView ?: return
        navFrom = ""
        navTarget = wv.url.orEmpty()
        idleDeferred = CompletableDeferred()
        wv.post { wv.reload() }
    }

    override fun stopLoading() {
        webView?.post { webView?.stopLoading() }
        loading = false
        idleDeferred?.complete(LoadResult(false, url, title, "手动停止加载"))
        idleDeferred = null
    }

    /**
     * 等待"目标页面真的就绪"。
     * 判定标准不是 `onPageFinished` 被调过，而是**连续两次**读到同一个文档、且
     * `readyState === 'complete'`、且这一页已经不是出发页（或就是目标页）。
     * 超时后如实回报"当前还停在哪个页面" —— 让模型知道读到的是旧页，
     * 而不是拿旧页内容当新页假装成功（这是用户实测到的假成功）。
     */
    override suspend fun awaitIdle(timeoutMs: Long): LoadResult {
        val from = navFrom.ifBlank { webView?.url.orEmpty() }
        val target = navTarget
        navTarget = ""
        navFrom = ""
        return waitStable(from, target, timeoutMs)
    }

    /**
     * 等页面"静下来"，不要求发生跳转。
     * 点击/回车之后用它：既接住慢站的跳转，也能区分「点了但页面没动」。
     */
    override suspend fun settle(timeoutMs: Long): LoadResult {
        val from = webView?.url.orEmpty()
        // 点击触发的导航是**异步提交**的：点完立刻探一次，很可能还在旧文档上、
        // 而且是 complete —— 那样就会当场判"稳定"，下一步又读到旧页面。
        // 所以先给一小段"可能开始跳转"的观察窗，再进入稳定性判断。
        val graceEnd = System.currentTimeMillis() + 900
        while (System.currentTimeMillis() < graceEnd) {
            val cur = webView?.url.orEmpty()
            if (loading || (cur.isNotBlank() && !sameDoc(cur, from))) break
            kotlinx.coroutines.delay(90)
        }
        return waitStable(from, "", timeoutMs)
    }

    /**
     * 轮询真实文档状态。
     * @param from 出发页（用于判断"是不是还在原地"）
     * @param target 目标页；非空时要求**真的到达**它（或至少不再停在 from）
     */
    private suspend fun waitStable(from: String, target: String, timeoutMs: Long): LoadResult {
        val requireArrival = target.isNotBlank() && !sameDoc(target, from)
        val deadline = System.currentTimeMillis() + timeoutMs
        var stableUrl = ""
        var stableCount = 0
        var last: DocProbe? = null
        while (System.currentTimeMillis() < deadline) {
            // 主文档级错误（DNS 失败 / 证书拒绝 / 证书待确认）不必干等：立刻如实回报
            val err = lastError
            if (err.isNotBlank()) {
                lastError = ""
                idleDeferred = null
                return LoadResult(false, last?.url ?: (webView?.url ?: url), title, err)
            }
            val d = probe()
            if (d != null) last = d
            if (d != null && d.ready == "complete" && !loading) {
                val arrived = !requireArrival || sameDoc(d.url, target) || !sameDoc(d.url, from)
                if (arrived) {
                    if (d.url == stableUrl) stableCount++ else { stableUrl = d.url; stableCount = 1 }
                    if (stableCount >= 2) {
                        idleDeferred = null
                        return LoadResult(true, d.url, d.title.ifBlank { title })
                    }
                } else {
                    stableCount = 0
                    stableUrl = ""
                }
            }
            kotlinx.coroutines.delay(140)
        }
        val cur = last?.url ?: (webView?.url ?: url)
        val why = when {
            last == null -> "页面没有回传状态（渲染进程忙，或仍在首次加载）"
            requireArrival && sameDoc(cur, from) && !sameDoc(cur, target) ->
                "跳转没有发生，页面仍停在 $cur"
            last.ready != "complete" -> "页面还没就绪（readyState=${last.ready}）"
            else -> "页面在 ${timeoutMs}ms 内没有稳定下来（当前 $cur）"
        }
        idleDeferred = null
        return LoadResult(false, cur, last?.title ?: title, "等待 ${timeoutMs}ms 后：$why")
    }

    /** 用 JS 读当前文档的 url / readyState / title；读不到（导航中）返回 null。 */
    private suspend fun probe(): DocProbe? {
        val raw = eval(
            "(function(){try{return JSON.stringify({u:location.href,r:document.readyState,t:document.title})}catch(e){return ''}})()",
        ) ?: return null
        val s = JsKit.unquote(raw)
        if (s.isBlank()) return null
        return runCatching {
            val o = JSONObject(s)
            DocProbe(o.optString("u"), o.optString("r"), o.optString("t"))
        }.getOrNull()
    }

    /** 两个地址是否指向同一份文档（容忍尾部斜杠、锚点与站点内重定向）。 */
    private fun sameDoc(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        val x = a.substringBefore('#').trimEnd('/')
        val y = b.substringBefore('#').trimEnd('/')
        if (x.equals(y, ignoreCase = true)) return true
        return runCatching {
            val ux = Uri.parse(x)
            val uy = Uri.parse(y)
            // 重定向：主机相同就认为"这一跳已经到达"（example.com → www.example.com/path?x=1）
            ux.host?.isNotBlank() == true && ux.host.equals(uy.host, ignoreCase = true)
        }.getOrDefault(false)
    }

    override suspend fun eval(script: String): String? = withContext(Dispatchers.Main) {
        val wv = webView ?: run { lastError = "浏览器视图未创建"; return@withContext null }
        suspendCancellableCoroutine { cont ->
            runCatching {
                wv.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(value)
                }
            }.onFailure {
                lastError = it.message ?: "JS 执行失败"
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    /**
     * 崩溃恢复：丢掉旧 WebView，代号 +1，按原地址重建。
     * 必须延迟一帧：在 onRenderProcessGone 回调里立刻 new WebView 有概率再崩。
     */
    /** 退出全屏视频：移除容器并把状态交回 WebView。 */
    fun hideVideoFullscreen() {
        val box = videoContainer ?: return
        videoContainer = null
        videoView = null
        runCatching {
            (box.parent as? android.view.ViewGroup)?.removeView(box)
            videoHideCallback?.onCustomViewHidden()
        }
        videoHideCallback = null
    }

    private fun recoverView() {
        val old = webView
        webView = null
        generation++
        idleDeferred?.complete(LoadResult(false, url, title, lastError))
        idleDeferred = null
        runCatching {
            (old?.parent as? android.view.ViewGroup)?.removeView(old)
            old?.destroy()
        }
        val target = url
        Handler(Looper.getMainLooper()).post {
            val v = runCatching { view() as? WebView }.getOrNull() ?: return@post
            if (target.isNotBlank() && !target.startsWith("data:")) runCatching { v.loadUrl(target) }
        }
    }

    override suspend fun snapshot(maxChars: Int): PageSnapshot {
        val raw = eval(JsKit.snapshot(maxChars)) ?: return PageSnapshot(
            url = url, title = title, ready = "unknown", text = "", links = emptyList(),
            inputs = emptyList(), error = lastError.ifBlank { "无法读取页面（视图未就绪）" },
        )
        return JsKit.parseSnapshot(raw, url, title)
    }

    override fun destroy() {
        hideVideoFullscreen()
        val wv = webView ?: return
        webView = null
        idleDeferred = null
        runCatching {
            wv.removeJavascriptInterface("SeltranDev")
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.destroy()
        }
    }
}

/**
 * JS 片段与结果解析。
 * 所有脚本都是**自包含表达式**：最后一句是表达式本身（WebView 的 evaluateJavascript
 * 会把最后一个表达式的值回传），不用 IIFE 包裹返回值以外的东西，避免语法坑。
 */
internal object JsKit {

    /** 页面快照：标题/网址/正文/前 N 个链接/表单控件。 */
    fun snapshot(maxChars: Int): String = """
        (function(){
          var t = (document.body && document.body.innerText) || '';
          if (t.length > $maxChars) t = t.slice(0, $maxChars);
          var links = [];
          var as = document.querySelectorAll('a[href]');
          for (var i = 0; i < as.length && links.length < 40; i++) {
            var a = as[i];
            var txt = (a.innerText || a.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ');
            if (!txt) continue;
            links.push({text: txt.slice(0, 80), href: a.href});
          }
          var inputs = [];
          var fs = document.querySelectorAll('input,textarea,select,button');
          for (var j = 0; j < fs.length && inputs.length < 40; j++) {
            var f = fs[j];
            var st = (f.getAttribute('type') || '').toLowerCase();
            if (st === 'hidden') continue;
            inputs.push({
              tag: f.tagName.toLowerCase(),
              type: st || (f.tagName === 'BUTTON' ? 'button' : ''),
              name: f.getAttribute('name') || f.id || '',
              placeholder: f.getAttribute('placeholder') || '',
              value: (f.value === undefined ? (f.innerText || '') : f.value).slice(0, 60)
            });
          }
          return JSON.stringify({
            url: location.href, title: document.title,
            ready: document.readyState, text: t, links: links, inputs: inputs
          });
        })()
    """.trimIndent()

    /**
     * 只要"正文"。
     * 直接 `body.innerText` 会把导航、侧栏、页脚、评论区全带进来 —— 模型读 4000 字，
     * 真正的正文可能只有 600 字。这里按 Readability 的经典策略：在候选容器里挑
     * 文字最多、且不是整页的那个；候选都太短就退回 body（单页应用经常没有语义标签）。
     */
    fun mainText(maxChars: Int): String = """
        (function(){
          var cands = ['article','main','[role=main]','#content','.content','.article','.post','.entry-content','#main'];
          var best = null, bestLen = 0, bodyLen = (document.body ? document.body.innerText.length : 0);
          for (var i = 0; i < cands.length; i++){
            var els = document.querySelectorAll(cands[i]);
            for (var j = 0; j < els.length; j++){
              var t = els[j].innerText || '';
              if (t.length > bestLen && t.length < bodyLen * 0.95) { best = els[j]; bestLen = t.length; }
            }
          }
          var el = (best && bestLen > 200) ? best : document.body;
          if (!el) return '';
          var clone = el.cloneNode(true);
          ['script','style','noscript','nav','aside','footer','iframe','svg'].forEach(function(tag){
            var xs = clone.querySelectorAll(tag);
            for (var k = 0; k < xs.length; k++) xs[k].parentNode && xs[k].parentNode.removeChild(xs[k]);
          });
          var txt = (clone.innerText || '').replace(/\n{3,}/g, '\n\n').trim();
          if (txt.length > $maxChars) txt = txt.slice(0, $maxChars) + '\n…（已截断）';
          return txt;
        })()
    """.trimIndent()

    /** 在页面文本里找一段字，回传命中片段与最近的元素选择器（AI 定位"这个词在哪"用）。 */
    fun findText(want: String, limit: Int): String = """
        (function(){
          var needle = ${q(want)}.toLowerCase();
          if (!needle) return JSON.stringify({n:0, hits:[]});
          function cssPath(el){
            if (!el || el.nodeType !== 1) return '';
            var parts = [];
            while (el && el.nodeType === 1 && parts.length < 5){
              var p = el.nodeName.toLowerCase();
              if (el.id){ parts.unshift(p + '#' + el.id); break; }
              var cl = (el.className && typeof el.className === 'string') ? el.className.trim().split(/\s+/).slice(0,2) : [];
              if (cl.length) p += '.' + cl.join('.');
              parts.unshift(p);
              el = el.parentNode;
            }
            return parts.join(' > ');
          }
          var hits = [], walker = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_TEXT, null);
          var node;
          while ((node = walker.nextNode()) && hits.length < $limit){
            var raw = node.nodeValue || '';
            var idx = raw.toLowerCase().indexOf(needle);
            if (idx < 0) continue;
            var el = node.parentElement;
            if (!el) continue;
            var start = Math.max(0, idx - 60);
            hits.push({
              selector: cssPath(el),
              tag: el.tagName.toLowerCase(),
              snippet: raw.slice(start, idx + needle.length + 80).replace(/\s+/g, ' ').trim()
            });
          }
          return JSON.stringify({n: hits.length, hits: hits});
        })()
    """.trimIndent()

    /** 按 CSS 选择器点击：命中第一个可见元素。 */
    fun clickSelector(sel: String): String = """
        (function(){
          var el = document.querySelector(${q(sel)});
          if (!el) return JSON.stringify({ok:false, why:'未找到元素 ${'$'}{sel}'});
          el.scrollIntoView({block:'center'});
          el.click();
          return JSON.stringify({ok:true, tag: el.tagName.toLowerCase(), text:(el.innerText||'').slice(0,60)});
        })()
    """.trimIndent()

    /** 按可见文字点击（找不到精确匹配就退回包含匹配）。 */
    fun clickText(text: String): String = """
        (function(){
          var want = ${q(text)}.trim();
          var all = document.querySelectorAll('a,button,[role=button],input[type=submit],div,span,li');
          var best = null;
          for (var i = 0; i < all.length; i++) {
            var t = (all[i].innerText || all[i].value || '').trim();
            if (!t) continue;
            if (t === want) { best = all[i]; break; }
            if (!best && t.indexOf(want) >= 0) best = all[i];
          }
          if (!best) return JSON.stringify({ok:false, why:'没有文字为「' + want + '」的可点元素'});
          best.scrollIntoView({block:'center'});
          best.click();
          return JSON.stringify({ok:true, tag: best.tagName.toLowerCase(), text:(best.innerText||'').slice(0,60)});
        })()
    """.trimIndent()

    /**
     * 输入框写入。
     * 必须走**原生的 value setter** 再派发 input/change：React / Vue 这类受控组件
     * 直接 `el.value = x` 会被框架的 value tracker 判定为"没变"，状态不更新。
     */
    fun typeInto(sel: String, value: String, enter: Boolean): String = """
        (function(){
          var el = document.querySelector(${q(sel)});
          if (!el) return JSON.stringify({ok:false, why:'未找到输入框 ${'$'}{sel}'});
          el.scrollIntoView({block:'center'});
          el.focus();
          var proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
          var setter = Object.getOwnPropertyDescriptor(proto, 'value');
          if (setter && setter.set) setter.set.call(el, ${q(value)}); else el.value = ${q(value)};
          el.dispatchEvent(new Event('input', {bubbles:true}));
          el.dispatchEvent(new Event('change', {bubbles:true}));
          ${if (enter) """
          el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
          if (el.form && el.form.requestSubmit) el.form.requestSubmit();
          """ else ""}
          return JSON.stringify({ok:true, value: el.value});
        })()
    """.trimIndent()

    fun scrollBy(dy: Int): String = """
        (function(){ window.scrollBy({top: $dy, behavior:'smooth'});
          return JSON.stringify({ok:true, y: Math.round(window.scrollY), h: document.body.scrollHeight}); })()
    """.trimIndent()

    fun scrollTo(sel: String): String = """
        (function(){
          var el = document.querySelector(${q(sel)});
          if (!el) return JSON.stringify({ok:false, why:'未找到 ${'$'}{sel}'});
          el.scrollIntoView({block:'center', behavior:'smooth'});
          return JSON.stringify({ok:true});
        })()
    """.trimIndent()

    /** 等待某个选择器出现（配合工具里的 wait 动作）。 */
    fun existsSelector(sel: String): String = """
        (function(){ return JSON.stringify({ok: !!document.querySelector(${q(sel)})}); })()
    """.trimIndent()

    /**
     * 把模型写的任意 JS 包成「一定会回传值或回传错误」的形式。
     * 三种写法都得能跑：
     *  · 表达式：`document.title` / `document.querySelectorAll('.b_algo').length`
     *  · 函数体：`return document.title` / `var n = …; return n`
     *  · 语句块：`var n = …`（确实没有返回值 → 如实回报 undefined，而不是当成"不支持"）
     * 之前是把模型给的字符串直接丢给 evaluateJavascript：写成 `return …` 直接 SyntaxError、
     * 写成语句块只会得到 undefined，两种情况内核都只回一个 null —— 模型看到的就是
     * 「（无返回值）」，于是它断定"浏览器不支持 JS 取值"，只能退回 read 读全文。
     * 这里依次试「函数体 → 表达式 → 包一层 return」，并统一序列化成 {ok,v,kind,why}。
     */
    fun wrapUserScript(src: String): String = """
        (function(){
          var src = ${q(src)};
          function ser(v){
            try {
              if (v === undefined) return {ok:true, v:'', kind:'undefined'};
              if (v === null) return {ok:true, v:'null', kind:'null'};
              var t = typeof v;
              if (t === 'string') return {ok:true, v:v.slice(0,8000), kind:'string'};
              if (t === 'number' || t === 'boolean') return {ok:true, v:String(v), kind:t};
              if (t === 'function') return {ok:true, v:'[function]', kind:'function'};
              if (v instanceof Element) return {ok:true, v:((v.innerText || v.value || v.outerHTML || '')+'').slice(0,8000), kind:'element'};
              if (v instanceof NodeList || v instanceof HTMLCollection) return {ok:true, v:'length=' + v.length, kind:'list'};
              var s = JSON.stringify(v);
              return {ok:true, v:(s === undefined ? String(v) : s).slice(0,8000), kind:'object'};
            } catch(e) { return {ok:true, v:String(v).slice(0,8000), kind:'object'}; }
          }
          var errs = [], r, undef = 0;
          try { r = (new Function(src))(); if (r !== undefined) return JSON.stringify(ser(r)); undef++; }
          catch(e1) { errs.push('函数体: ' + String((e1 && e1.message) || e1)); }
          try { r = (0, eval)(src); if (r !== undefined) return JSON.stringify(ser(r)); undef++; }
          catch(e2) { errs.push('表达式: ' + String((e2 && e2.message) || e2)); }
          try { r = (new Function('return (' + src + ')'))(); return JSON.stringify(ser(r)); }
          catch(e3) { errs.push('括号: ' + String((e3 && e3.message) || e3)); }
          if (undef > 0) return JSON.stringify({ok:true, v:'', kind:'undefined'});
          return JSON.stringify({ok:false, why:errs.join(' | '), v:'', kind:'error'});
        })()
    """.trimIndent()

    /** JS 字符串字面量。 */
    fun q(s: String): String = buildString {
        append('"')
        s.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    /**
     * 把 `evaluateJavascript` 的返回值还原成真正的字符串。
     * WebView 回传的是 **JSON 编码后的结果**：`"hello"` 会拿到 `"\"hello\""`。
     * snapshot 里我们 return 的是 `JSON.stringify(...)`，所以回传值是
     * `"\"{\\\"url\\\":...}\""` —— 先解一层引号，再交给 JSONObject 解第二层。
     */
    fun unquote(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val r = raw.trim()
        if (r == "null" || r == "undefined") return ""
        return runCatching {
            if (r.startsWith("\"")) JSONObject("{\"v\":$r}").optString("v") else r
        }.getOrDefault(r)
    }

    fun parseSnapshot(raw: String, fallbackUrl: String, fallbackTitle: String): PageSnapshot {
        val s = unquote(raw)
        return runCatching {
            val o = JSONObject(s)
            PageSnapshot(
                url = o.optString("url", fallbackUrl),
                title = o.optString("title", fallbackTitle),
                ready = o.optString("ready", ""),
                text = o.optString("text", ""),
                links = runCatching {
                    val a = o.optJSONArray("links") ?: return@runCatching emptyList()
                    (0 until a.length()).map { i ->
                        val e = a.optJSONObject(i) ?: return@map PageSnapshot.LinkInfo("", "")
                        PageSnapshot.LinkInfo(e.optString("text"), e.optString("href"))
                    }
                }.getOrDefault(emptyList()),
                inputs = runCatching {
                    val a = o.optJSONArray("inputs") ?: return@runCatching emptyList()
                    (0 until a.length()).map { i ->
                        val e = a.optJSONObject(i) ?: return@map PageSnapshot.InputInfo("", "", "", "", "")
                        PageSnapshot.InputInfo(
                            e.optString("tag"), e.optString("type"),
                            e.optString("name"), e.optString("placeholder"), e.optString("value"),
                        )
                    }
                }.getOrDefault(emptyList()),
            )
        }.getOrElse {
            PageSnapshot(
                url = fallbackUrl, title = fallbackTitle, ready = "", text = s,
                links = emptyList(), inputs = emptyList(), error = it.message.orEmpty(),
            )
        }
    }
}
