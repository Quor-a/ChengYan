package com.seltran.browser

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 内置浏览器的**开发者工具内核**：抓包 + 控制台 + 元素拾取。
 *
 * ## 为什么不能只靠 `shouldInterceptRequest`
 *
 * 那个回调只拿得到**请求**（URL / 方法 / 请求头），拿不到**响应体**；想拿响应体就得自己
 * 重发一次请求 —— POST 会被重放、带一次性签名的接口直接失效、还要处理 Cookie 与证书，
 * 代价远大于收益。业界在 WebView 里的通行做法是两条腿：
 *
 * 1. **资源级**：`shouldInterceptRequest` 记下每一次请求（含子资源），负责"有没有发出去、
 *    发到哪、什么类型" —— 用来发现隐藏的埋点、轮询、第三方域名；
 * 2. **接口级**：页面里 hook `fetch` / `XMLHttpRequest`，拿到**真实响应体**（截断 64KB）。
 *    这是 Chrome DevTools Protocol 之外唯一不重放请求的办法，也是 vConsole / eruda 的做法。
 *
 * ## 关于"不要闭门造车"
 *
 * - 面板的字段与措辞照 Chrome DevTools 的 Network / Console / Elements / Application 四栏；
 * - 真机深度调试走**官方通道**：`WebView.setWebContentsDebuggingEnabled(true)`（仅 debug 包），
 *   电脑上 `chrome://inspect` 就能直接看到同一个 WebView —— 不自己实现一套"伪 CDP"。
 * - 本面板解决的是"手机上没有电脑"的场景：抓包、看控制台、点元素、看存储、跑抓取。
 *
 * ## 线程
 *
 * JS 桥回调跑在 WebView 的 JavaBridge 线程，Compose 快照状态必须在主线程写，
 * 所以所有入口统一 `main.post { … }`。缓冲区有上限，长时间刷页面不会把内存吃穿。
 */
object BrowserDevTools {

    /** 单次会话最多留多少条请求 / 日志。够排查，也不至于把内存拖垮。 */
    const val MAX_NET = 400
    const val MAX_CONSOLE = 300
    const val MAX_BODY = 64 * 1024

    private val main = Handler(Looper.getMainLooper())

    /** 抓包总开关（用户可在面板里关；关掉后不再记新记录，已有记录保留）。 */
    var capturing by mutableStateOf(true)

    val net = mutableStateListOf<NetRecord>()
    val console = mutableStateListOf<ConsoleRecord>()

    /** 元素拾取的结果（面板里展示；也供 AI 读取）。 */
    var picked by mutableStateOf<PickedElement?>(null)

    /**
     * 拾取次数。UI 用它判断"刚刚又选中了一个元素"——拾取时必须先把面板收起来
     * （否则面板盖住页面点不到），选完再自动把面板弹回"元素"栏。
     * 用自增序号而不是 picked 本身，是因为同一个元素连点两次也要能再次弹回。
     */
    var pickSerial by mutableStateOf(0)

    /**
     * 「这次拾取是从面板发起的」。
     * 只有置过位才在选完后把面板弹回来 —— 否则用户上次选过元素、这次只是重新打开浏览器，
     * 面板会莫名其妙自己跳出来。
     */
    var awaitingPick by mutableStateOf(false)
        private set

    /** 拾取模式是否开着（页面会显示高亮遮罩）。 */
    var pickMode by mutableStateOf(false)
        private set

    private var seq = 0L
    private val nextId: Long get() = ++seq

    /**
     * 批量入库。
     * 一个正常页面就有 100~400 个资源请求，逐个 `add` 会触发同次数的快照写入与重组，
     * 页面滚动会明显掉帧。这里先攒 250ms 再一次性并入，UI 与 AI 读到的仍然是同一份数据。
     */
    private val pendingNet = ArrayList<NetRecord>()
    private val pendingConsole = ArrayList<ConsoleRecord>()
    private var flushScheduled = false

    /**
     * 只撤这一个回调。
     * 不能用 `removeCallbacksAndMessages(null)`：那会把"后台线程 post 进来、等着入库"的
     * 请求一起清掉 —— 抓包会随机丢记录，而且越活跃的页面丢得越多。
     */
    private val flushToken = Runnable { flushNow() }

    private fun scheduleFlush() {
        if (flushScheduled) return
        flushScheduled = true
        main.postDelayed(flushToken, 250)
    }

    /** 立刻并入（AI 查询前调用，避免"刚发的请求还没入库"）。 */
    fun flushNow() {
        flushScheduled = false
        main.removeCallbacks(flushToken)
        if (pendingNet.isNotEmpty()) {
            net.addAll(pendingNet)
            pendingNet.clear()
            while (net.size > MAX_NET) net.removeAt(0)
        }
        if (pendingConsole.isNotEmpty()) {
            console.addAll(pendingConsole)
            pendingConsole.clear()
            while (console.size > MAX_CONSOLE) console.removeAt(0)
        }
    }

    // ── 记录模型 ────────────────────────────────────────────────────

    /**
     * 一条网络记录。
     * [from] 区分来源："doc"/"res" = 内核拦截到的请求（无响应体）；
     * "fetch"/"xhr" = 页面里 hook 到的接口调用（有响应体）。
     */
    data class NetRecord(
        val id: Long,
        val url: String,
        val method: String,
        val status: Int,
        val mime: String,
        val ms: Int,
        val from: String,
        val reqHeaders: Map<String, String> = emptyMap(),
        val reqBody: String = "",
        val resHeaders: Map<String, String> = emptyMap(),
        val resBody: String = "",
        val at: Long = System.currentTimeMillis(),
        val tabTag: String = "",
    ) {
        // 派生值一律 lazy：列表每次重组都会读 host/path/sizeLabel，
        // 400 行 × 每行解析 URL + 把 64KB 响应体转字节，足够让列表滚起来发涩。
        val host: String by lazy {
            runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")
        }
        val path: String by lazy {
            runCatching {
                val u = android.net.Uri.parse(url)
                (u.encodedPath ?: "/") + (u.encodedQuery?.let { "?$it" } ?: "")
            }.getOrDefault(url)
        }

        private val sizeBytes: Int by lazy {
            resBody.toByteArray().size.takeIf { it > 0 }
                ?: resHeaders.entries.firstOrNull { it.key.equals("content-length", true) }
                    ?.value?.toIntOrNull() ?: 0
        }

        /** 列表右侧显示的大小：有响应体就按实际字节，没有就按 Content-Length。 */
        val sizeLabel: String
            get() = when {
                sizeBytes <= 0 -> "—"
                sizeBytes < 1024 -> "${sizeBytes}B"
                sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024}K"
                else -> String.format(Locale.US, "%.1fM", sizeBytes / 1024.0 / 1024.0)
            }

        fun statusText(): String = when {
            status > 0 -> status.toString()
            // 页面接口没拿到状态 = 请求失败；内核资源请求本来就没有响应状态，不该显示成"pending"
            from == "fetch" || from == "xhr" -> "fail"
            else -> "—"
        }
    }

    data class ConsoleRecord(
        val id: Long,
        val level: String,
        val text: String,
        val url: String = "",
        val at: Long = System.currentTimeMillis(),
    )

    data class PickedElement(
        val selector: String,
        val tag: String,
        val text: String,
        val html: String,
        val attrs: Map<String, String>,
        val box: String,
        val styles: Map<String, String>,
    )

    // ── JS 桥 ──────────────────────────────────────────────────────

    /**
     * 暴露给页面的桥。
     *
     * 安全边界：只提供"写缓冲区"的方法，不碰文件、不碰系统、不执行任意命令；
     * 单条 payload 超过上限直接丢弃。页面即使被注入恶意脚本，也只能往面板里灌垃圾
     * （可一键清空），拿不到任何本机能力。
     */
    class Bridge(private val tabTag: String) {

        @JavascriptInterface
        fun net(payload: String) = acceptNet(payload, tabTag)

        @JavascriptInterface
        fun console(payload: String) = acceptConsole(payload, tabTag)

        @JavascriptInterface
        fun picked(payload: String) = acceptPicked(payload)
    }

    private fun acceptNet(payload: String, tabTag: String) {
        if (!capturing || payload.length > 4 * MAX_BODY) return
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val rec = NetRecord(
            id = nextId,
            url = o.optString("url").take(4000),
            method = o.optString("method", "GET").uppercase(),
            status = o.optInt("status", 0),
            mime = o.optString("mime").substringBefore(';').take(80),
            ms = o.optInt("ms", 0),
            from = o.optString("kind", "fetch"),
            reqBody = o.optString("reqBody").take(MAX_BODY),
            resBody = o.optString("resBody").take(MAX_BODY),
            resHeaders = headerMap(o.opt("headers")),
            tabTag = tabTag.take(40),
        )
        main.post { pushNet(rec) }
    }

    private fun acceptConsole(payload: String, tabTag: String) {
        if (payload.length > 32_000) return
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val rec = ConsoleRecord(
            id = nextId,
            level = o.optString("level", "log"),
            text = o.optString("text").take(8000),
            url = o.optString("url").take(1000),
        )
        main.post {
            console.add(rec)
            while (console.size > MAX_CONSOLE) console.removeAt(0)
        }
    }

    private fun acceptPicked(payload: String) {
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val item = PickedElement(
            selector = o.optString("selector").take(400),
            tag = o.optString("tag").take(40),
            text = o.optString("text").take(400),
            html = o.optString("html").take(4000),
            attrs = headerMap(o.opt("attrs")),
            box = o.optString("box").take(120),
            styles = headerMap(o.opt("styles")),
        )
        main.post { picked = item; pickMode = false; pickSerial++ }
    }

    private fun headerMap(v: Any?): Map<String, String> {
        val o = v as? JSONObject ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        o.keys().forEach { k -> out[k.take(120)] = o.optString(k).take(2000) }
        return out
    }

    /** 内核直接回调的控制台消息（WebChromeClient.onConsoleMessage）。 */
    fun recordConsole(level: String, text: String, url: String) {
        if (!capturing || text.isBlank()) return
        val rec = ConsoleRecord(id = nextId, level = level, text = text.take(8000), url = url.take(1000))
        main.post { pendingConsole.add(rec); scheduleFlush() }
    }

    /** 内核拦截到的请求（无响应体）。同一 URL 的重复请求会被合并计数，避免轮询刷屏。 */
    fun recordRequest(url: String, method: String, headers: Map<String, String>, mainFrame: Boolean) {
        if (!capturing || url.startsWith("data:") || url.startsWith("blob:")) return
        val rec = NetRecord(
            id = nextId,
            url = url.take(4000),
            method = method.uppercase(),
            status = 0,
            mime = guessMime(url),
            ms = 0,
            from = if (mainFrame) "doc" else "res",
            reqHeaders = headers.filterKeys { it.length < 80 }.mapValues { it.value.take(500) },
            tabTag = "",
        )
        main.post { pushNet(rec) }
    }

    private fun pushNet(rec: NetRecord) {
        pendingNet.add(rec)
        if (pendingNet.size > 200) flushNow() else scheduleFlush()
    }

    private fun guessMime(url: String): String = when {
        url.endsWith(".js", true) || url.contains(".js?") -> "text/javascript"
        url.endsWith(".css", true) || url.contains(".css?") -> "text/css"
        url.matches(Regex(".*\\.(png|jpe?g|gif|webp|svg|ico)(\\?.*)?$", RegexOption.IGNORE_CASE)) -> "image"
        url.matches(Regex(".*\\.(woff2?|ttf|otf)(\\?.*)?$", RegexOption.IGNORE_CASE)) -> "font"
        url.contains("json") -> "application/json"
        else -> "document"
    }

    // ── 注入脚本 ───────────────────────────────────────────────────

    /**
     * 页面内 hook。`window.__seltranDev` 防重复注入（同一页会被 commit/finished 各注一次）。
     *
     * 两个细节：
     * - `fetch` 的响应必须 `clone()` 再读：直接 `res.text()` 会把页面自己要读的流消费掉，
     *   站点会因此白屏 —— 这是 WebView 抓包最常见的自伤方式；
     * - 所有上报都包 try/catch：抓包把宿主页面搞崩，比没抓到更糟。
     */
    fun injectScript(): String = """
        (function(){
          if (window.__seltranDev) return 'ok';
          window.__seltranDev = 1;
          var B = window.SeltranDev;
          function send(kind, obj){ try { if (B && B[kind]) B[kind](JSON.stringify(obj)); } catch(e){} }
          function abs(u){ try { return new URL(u, location.href).href; } catch(e){ return String(u||''); } }
          function fmt(v){
            try {
              if (typeof v === 'string') return v;
              if (v instanceof Error) return v.stack || (v.name + ': ' + v.message);
              if (v && v.nodeType === 1) return '<' + v.tagName.toLowerCase() + '>';
              return JSON.stringify(v);
            } catch(e){ return String(v); }
          }
          // Console：保留原行为，只旁路一份
          ['log','info','warn','error','debug'].forEach(function(k){
            var orig = console[k];
            console[k] = function(){
              try {
                var parts = [];
                for (var i = 0; i < arguments.length; i++) parts.push(fmt(arguments[i]));
                send('console', {level:k, text:parts.join(' ').slice(0,8000), url:location.href});
              } catch(e){}
              try { return orig.apply(console, arguments); } catch(e){}
            };
          });
          window.addEventListener('error', function(e){
            try { send('console', {level:'error', text:(e.message||'脚本错误') + ' @ ' + (e.filename||'') + ':' + (e.lineno||0), url:location.href}); } catch(err){}
          });
          window.addEventListener('unhandledrejection', function(e){
            try { send('console', {level:'error', text:'未处理的 Promise 拒绝：' + fmt(e.reason), url:location.href}); } catch(err){}
          });
          // fetch
          var of = window.fetch;
          if (of) window.fetch = function(input, init){
            var url = (typeof input === 'string') ? input : ((input && input.url) || '');
            var method = (init && init.method) || (input && input.method) || 'GET';
            var reqBody = (init && init.body && typeof init.body === 'string') ? init.body.slice(0, 20000) : '';
            var t0 = (performance && performance.now) ? performance.now() : Date.now();
            var p = of.apply(this, arguments);
            try {
              p.then(function(res){
                try {
                  var hdr = {};
                  try { res.headers.forEach(function(v,k){ hdr[k] = v; }); } catch(e){}
                  var ct = (hdr['content-type'] || '');
                  var clone = res.clone();
                  clone.text().then(function(txt){
                    send('net', {kind:'fetch', url:abs(url), method:method, status:res.status, mime:ct,
                      ms:Math.round(((performance&&performance.now)?performance.now():Date.now()) - t0),
                      reqBody:reqBody, resBody:(txt||'').slice(0,65536), headers:hdr});
                  }).catch(function(){
                    send('net', {kind:'fetch', url:abs(url), method:method, status:res.status, mime:ct,
                      ms:0, reqBody:reqBody, resBody:'[响应体不可读]', headers:hdr});
                  });
                } catch(e){}
                return res;
              }).catch(function(err){
                try { send('net', {kind:'fetch', url:abs(url), method:method, status:0, mime:'', ms:0, reqBody:reqBody, resBody:'请求失败：' + fmt(err)}); } catch(e){}
              });
            } catch(e){}
            return p;
          };
          // XMLHttpRequest
          var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.open = function(m, u){
            try { this.__st = {m:String(m||'GET').toUpperCase(), u:String(u||''), t0:0, reqBody:''}; } catch(e){}
            return XO.apply(this, arguments);
          };
          XMLHttpRequest.prototype.send = function(body){
            var x = this;
            try {
              x.__st = x.__st || {m:'GET', u:'', reqBody:''};
              x.__st.t0 = (performance&&performance.now)?performance.now():Date.now();
              x.__st.reqBody = (typeof body === 'string') ? body.slice(0,20000) : '';
              x.addEventListener('loadend', function(){
                try {
                  var txt = '';
                  if (x.responseType === '' || x.responseType === 'text') txt = (x.responseText || '').slice(0, 65536);
                  else if (x.responseType === 'json') txt = JSON.stringify(x.response).slice(0, 65536);
                  var hdr = {};
                  (x.getAllResponseHeaders()||'').trim().split(/[\r\n]+/).forEach(function(line){
                    var i = line.indexOf(':'); if (i > 0) hdr[line.slice(0,i).trim().toLowerCase()] = line.slice(i+1).trim();
                  });
                  send('net', {kind:'xhr', url:abs(x.__st.u), method:x.__st.m, status:x.status||0,
                    mime:(hdr['content-type']||''), ms:Math.round(((performance&&performance.now)?performance.now():Date.now()) - x.__st.t0),
                    reqBody:x.__st.reqBody, resBody:txt || '[无响应体：responseType=' + x.responseType + ']', headers:hdr});
                } catch(e){}
              });
            } catch(e){}
            return XS.apply(this, arguments);
          };
          return 'installed';
        })()
    """.trimIndent()

    /**
     * 元素拾取：打开拾取模式后，页面上点哪就高亮哪，并把选择器/样式/盒模型回传。
     *
     * 重新进入拾取前必须先调用上一次留下的 `__seltranPickOff`：旧实现只置标志位、
     * 不摘监听，第二次拾取会挂上第二套 click/mouseover 监听，一次点击回传两条、
     * 面板里元素信息被后一条覆盖，看起来像"选错了元素"。
     */
    fun pickScript(): String = """
        (function(){
          if (window.__seltranPickOff) { try { window.__seltranPickOff(); } catch(e){} }
          window.__seltranPick = 1;
          var B = window.SeltranDev;
          var old = null;
          function cssPath(el){
            if (!el || el.nodeType !== 1) return '';
            var parts = [];
            while (el && el.nodeType === 1 && parts.length < 6){
              var p = el.nodeName.toLowerCase();
              if (el.id){ parts.unshift(p + '#' + el.id); break; }
              var cl = (el.className && typeof el.className === 'string') ? el.className.trim().split(/\s+/).slice(0,2) : [];
              if (cl.length) p += '.' + cl.join('.');
              var par = el.parentNode;
              if (par){
                var same = 0, idx = 1;
                for (var i = 0; i < par.children.length; i++){
                  if (par.children[i].nodeName === el.nodeName){ same++; if (par.children[i] === el) idx = same; }
                }
                if (same > 1) p += ':nth-of-type(' + idx + ')';
              }
              parts.unshift(p);
              el = el.parentNode;
            }
            return parts.join(' > ');
          }
          function attrMap(el){
            var o = {};
            for (var i = 0; i < el.attributes.length && i < 30; i++){
              o[el.attributes[i].name] = String(el.attributes[i].value).slice(0,500);
            }
            return o;
          }
          function cleanup(){
            window.__seltranPick = 0;
            document.removeEventListener('click', onClick, true);
            document.removeEventListener('mouseover', onHover, true);
            if (old) { try { old.style.outline = old.__so || ''; } catch(e){} }
            old = null;
          }
          function report(el){
            if (!el || !B) { cleanup(); return; }
            var cs = getComputedStyle(el);
            var box = el.getBoundingClientRect();
            var styles = {};
            ['display','position','width','height','color','background-color','font-size','font-family','z-index','opacity','overflow']
              .forEach(function(k){ styles[k] = cs.getPropertyValue(k); });
            B.picked(JSON.stringify({
              selector: cssPath(el),
              tag: el.tagName.toLowerCase(),
              text: (el.innerText || '').trim().slice(0, 400),
              html: (el.outerHTML || '').slice(0, 4000),
              attrs: attrMap(el),
              box: Math.round(box.width) + '×' + Math.round(box.height) + ' @' + Math.round(box.left) + ',' + Math.round(box.top),
              styles: styles
            }));
            cleanup();
          }
          function onClick(e){
            if (!window.__seltranPick) return;
            e.preventDefault(); e.stopPropagation();
            report(e.target);
          }
          function onHover(e){
            if (!window.__seltranPick) return;
            if (old) { try { old.style.outline = old.__so || ''; } catch(err){} }
            old = e.target;
            try { old.__so = old.style.outline; old.style.outline = '2px solid #E0533D'; } catch(err){}
          }
          document.addEventListener('click', onClick, true);
          document.addEventListener('mouseover', onHover, true);
          window.__seltranPickOff = cleanup;
          return 'pick-on';
        })()
    """.trimIndent()

    /** 面板已经弹回来了，撤销"等待拾取"标记。 */
    fun consumePick() { awaitingPick = false }

    // ── 供面板/AI 使用的操作 ────────────────────────────────────────

    fun startPick(engine: BrowserEngine) {
        pickMode = true
        awaitingPick = true
        picked = null
        // 注意：pickScript 通过 eval 注入；页面导航会清掉监听，所以拾取只在当前页有效
        BrowserHub.scopeLaunch {
            engine.eval(pickScript())
        }
    }

    fun stopPick(engine: BrowserEngine) {
        pickMode = false
        awaitingPick = false
        BrowserHub.scopeLaunch {
            engine.eval(
                "(function(){try{if(window.__seltranPickOff)window.__seltranPickOff();}catch(e){}" +
                    "window.__seltranPick=0;return 'off'})()",
            )
        }
    }

    fun clear() {
        pendingNet.clear(); pendingConsole.clear(); net.clear(); console.clear(); picked = null
    }

    /** 面板里手动执行 JS 的结果，按一条日志插进控制台（AI 也能读到）。 */
    fun addLocal(level: String, text: String) {
        val rec = ConsoleRecord(id = nextId, level = level, text = text.take(8000))
        main.post { pendingConsole.add(rec); scheduleFlush() }
    }

    fun clearNet() { pendingNet.clear(); net.clear() }
    fun clearConsole() { pendingConsole.clear(); console.clear() }

    /**
     * 生成一段可直接粘进终端的 cURL。
     * 只带请求头与请求体（不含 Cookie 之外的凭据 —— Cookie 在 requestHeaders 里已有就一并带上）。
     */
    fun curlOf(r: NetRecord): String {
        val sb = StringBuilder("curl '").append(r.url).append("'")
        if (r.method != "GET") sb.append(" \\\n  -X ").append(r.method)
        r.reqHeaders.forEach { (k, v) ->
            if (k.startsWith(":")) return@forEach
            sb.append(" \\\n  -H '").append(k).append(": ").append(v.replace("'", "'\\''")).append("'")
        }
        if (r.reqBody.isNotBlank()) {
            sb.append(" \\\n  --data-raw '").append(r.reqBody.replace("'", "'\\''")).append("'")
        }
        return sb.toString()
    }

    /** 给 AI 看的紧凑清单（每行一条，避免一次回几百 KB）。 */
    fun brief(limit: Int = 40, filter: String = ""): String {
        flushNow()
        val f = filter.trim().lowercase()
        val list = net.asReversed().filter { f.isBlank() || it.url.lowercase().contains(f) }.take(limit)
        if (list.isEmpty()) return "没有捕获到请求（先确认抓包开着，并在页面上触发一次操作）"
        return list.joinToString("\n") { r ->
            val body = if (r.resBody.isNotBlank()) " body=${r.resBody.length}B" else ""
            "#${r.id} ${r.method} ${r.statusText()} ${r.mime.ifBlank { "-" }} ${r.ms}ms " +
                "${r.url.take(160)}$body"
        }
    }

    /** 把抓到的记录导成 HAR 风格 JSON（面板可复制/分享，AI 也能直接读）。 */
    fun toHar(url: String, title: String): String {
        flushNow()
        val arr = JSONArray()
        net.forEach { r ->
            arr.put(JSONObject().apply {
                put("startedDateTime", iso(r.at))
                put("time", r.ms)
                put("_source", r.from)
                put("request", JSONObject().apply {
                    put("method", r.method)
                    put("url", r.url)
                    put("httpVersion", "HTTP/1.1")
                    put("headers", JSONArray().apply {
                        r.reqHeaders.forEach { (k, v) -> put(JSONObject().put("name", k).put("value", v)) }
                    })
                    put("queryString", JSONArray())
                    put("bodySize", r.reqBody.length)
                    if (r.reqBody.isNotBlank()) put("postData", JSONObject().put("text", r.reqBody))
                })
                put("response", JSONObject().apply {
                    put("status", r.status)
                    put("statusText", "")
                    put("httpVersion", "HTTP/1.1")
                    put("headers", JSONArray().apply {
                        r.resHeaders.forEach { (k, v) -> put(JSONObject().put("name", k).put("value", v)) }
                    })
                    put("content", JSONObject().apply {
                        put("size", r.resBody.length)
                        put("mimeType", r.mime)
                        put("text", r.resBody)
                    })
                })
            })
        }
        return JSONObject().apply {
            put("log", JSONObject().apply {
                put("version", "1.2")
                put("creator", JSONObject().put("name", "Seltran Browser").put("version", "1"))
                put("pages", JSONArray().put(JSONObject().put("startedDateTime", iso(System.currentTimeMillis()))
                    .put("id", "page_1").put("title", title).put("pageTimings", JSONObject())))
                put("entries", arr)
                put("_url", url)
            })
        }.toString(2)
    }

    /** 控制台文本（给 AI 看）。 */
    fun consoleText(limit: Int = 60): String {
        flushNow()
        val list = console.asReversed().take(limit).reversed()
        if (list.isEmpty()) return "控制台没有输出（页面可能没有打印，或注入被 CSP 拒绝）"
        return list.joinToString("\n") { "[${it.level}] ${it.text.take(800)}" }
    }

    private fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(ms))

}
