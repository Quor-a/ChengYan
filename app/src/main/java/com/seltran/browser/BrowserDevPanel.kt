@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.browser

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 内置浏览器的开发者工具面板（照 Chrome DevTools 的四栏组织，不另发明概念）：
 *
 * - **网络**：请求列表 + 详情（请求/响应头、请求体、响应体）+ 复制 cURL + 导出 HAR；
 * - **控制台**：页面 console 与运行时错误 + 一个可执行任意 JS 的 REPL；
 * - **元素**：点页面选元素（高亮 → 选择器 / 盒模型 / 属性 / 计算样式 / HTML）；
 * - **存储**：Cookie / localStorage / sessionStorage 的查看与清理；
 * - **抓取**：列表页抓取（选择器 + 翻页），结果可直接复制 JSON / CSV；
 * - **信息**：UA / 视口 / DPR / 内核版本 / 抓包状态，以及 `chrome://inspect` 的接法。
 *
 * 为什么不做成"AI 专属面板"：这些能力用户自己排查问题时也要用，
 * 面板和工具读的是同一份缓冲区（[BrowserDevTools]），不会出现"AI 说抓到了、人看不到"。
 */
@Composable
fun BrowserDevPanel(initialTab: String = "net", onDismiss: () -> Unit) {
    var tab by remember { mutableStateOf(initialTab) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper2,
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.94f)
                .padding(horizontal = 14.dp).padding(bottom = 8.dp),
        ) {
            // ── 标题栏 ──
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("开发者工具", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text("${BrowserDevTools.net.size} 请求 · ${BrowserDevTools.console.size} 日志",
                    fontSize = 10.sp, color = Ink4)
                Spacer(Modifier.weight(1f))
                DevChip(
                    text = if (BrowserDevTools.capturing) "抓包中" else "已暂停",
                    active = BrowserDevTools.capturing,
                ) { BrowserDevTools.capturing = !BrowserDevTools.capturing }
                Spacer(Modifier.width(6.dp))
                RoundIcon(Icons.Rounded.DeleteOutline, "清空") {
                    BrowserDevTools.clear()
                    toast(context, "已清空抓包与控制台")
                }
                RoundIcon(Icons.Rounded.Close, "关闭") { onDismiss() }
            }

            Spacer(Modifier.height(8.dp))
            // ── 分栏 ──
            val tabs = listOf(
                "net" to "网络", "console" to "控制台", "elements" to "元素",
                "storage" to "存储", "crawl" to "抓取", "info" to "信息",
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabs.forEach { (key, label) ->
                    val on = key == tab
                    Box(
                        Modifier.height(28.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (on) AccentSoft else Paper3)
                            .clickable { tab = key }.padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 11.5.sp, color = if (on) AccentInk else Ink3,
                            fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    "net" -> NetTab(clipboard, context)
                    "console" -> ConsoleTab(clipboard, context)
                    "elements" -> ElementsTab(clipboard, context, onLeaveForPick = onDismiss)
                    "storage" -> StorageTab(clipboard, context)
                    "crawl" -> CrawlTab(clipboard, context)
                    else -> InfoTab(clipboard, context)
                }
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════
// 网络
// ════════════════════════════════════════════════════════════════════

@Composable
private fun NetTab(clipboard: androidx.compose.ui.platform.ClipboardManager, context: Context) {
    var filter by remember { mutableStateOf("") }
    var onlyApi by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<BrowserDevTools.NetRecord?>(null) }
    val all = BrowserDevTools.net
    val rows = remember(all.size, filter, onlyApi) {
        all.asReversed().filter { r ->
            (!onlyApi || r.from == "fetch" || r.from == "xhr") &&
                (filter.isBlank() || r.url.contains(filter, true))
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevInput(
                value = filter, placeholder = "过滤 URL", modifier = Modifier.weight(1f),
                onChange = { filter = it },
            )
            Spacer(Modifier.width(6.dp))
            DevChip("只看接口", onlyApi) { onlyApi = !onlyApi }
            Spacer(Modifier.width(6.dp))
            DevChip("复制 HAR", false) {
                BrowserHub.scopeLaunch {
                    val har = BrowserDevTools.toHar(BrowserHub.activeEngine?.url.orEmpty(),
                        BrowserHub.activeEngine?.title.orEmpty())
                    clipboard.setText(AnnotatedString(har))
                    toast(context, "HAR 已复制（${BrowserDevTools.net.size} 条）")
                }
            }
        }
        Text(
            "显示 ${rows.size} / ${all.size} 条 · 蓝色为页面接口（有响应体），灰色为内核资源请求",
            fontSize = 8.5.sp, color = Ink4, modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(6.dp))
        if (rows.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text("还没有请求", fontSize = 12.sp, color = Ink3)
                Spacer(Modifier.height(4.dp))
                Text("打开页面或点一个接口，记录会出现在这里", fontSize = 10.5.sp, color = Ink4)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows, key = { it.id }) { r -> NetRow(r) { detail = r } }
            }
        }
    }

    detail?.let { r -> NetDetail(r, onDismiss = { detail = null }, clipboard = clipboard, context = context) }
}

@Composable
private fun NetRow(r: BrowserDevTools.NetRecord, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp)).background(Paper3)
            .clickable { onClick() }.padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            r.method, fontSize = 9.sp, color = Ink2, fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(38.dp), maxLines = 1,
        )
        Text(
            r.statusText(), fontSize = 10.sp, fontFamily = FontFamily.Monospace,
            color = statusColor(r.status), modifier = Modifier.width(40.dp), maxLines = 1,
        )
        Column(Modifier.weight(1f)) {
            Text(r.path, fontSize = 11.5.sp, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append(r.host)
                    if (r.mime.isNotBlank()) append(" · ").append(r.mime)
                    if (r.ms > 0) append(" · ").append(r.ms).append("ms")
                },
                fontSize = 9.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(r.sizeLabel, fontSize = 9.sp, color = Ink4, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun NetDetail(
    r: BrowserDevTools.NetRecord,
    onDismiss: () -> Unit,
    clipboard: androidx.compose.ui.platform.ClipboardManager,
    context: Context,
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            color = Paper2,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.88f),
        ) {
        Column(
            Modifier.fillMaxWidth().fillMaxSize()
                .padding(horizontal = 16.dp).padding(vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.method, fontSize = 11.sp, color = Ink2, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(6.dp))
                Text(r.statusText(), fontSize = 11.sp, color = statusColor(r.status),
                    fontFamily = FontFamily.Monospace)
                Spacer(Modifier.weight(1f))
                RoundIcon(Icons.Rounded.ContentCopy, "复制 cURL") {
                    clipboard.setText(AnnotatedString(BrowserDevTools.curlOf(r)))
                    toast(context, "cURL 已复制")
                }
                RoundIcon(Icons.Rounded.Close, "关闭") { onDismiss() }
            }
            Text(r.url, fontSize = 11.sp, color = Ink2, modifier = Modifier.padding(top = 4.dp))
            Text("来源 ${r.from} · ${r.mime.ifBlank { "未知类型" }} · ${r.ms}ms · ${r.sizeLabel}",
                fontSize = 9.5.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (r.reqHeaders.isNotEmpty()) {
                    SectionTitle("请求头")
                    KeyValueBlock(r.reqHeaders)
                }
                if (r.reqBody.isNotBlank()) {
                    SectionTitle("请求体")
                    CodeBlock(r.reqBody)
                }
                if (r.resHeaders.isNotEmpty()) {
                    SectionTitle("响应头")
                    KeyValueBlock(r.resHeaders)
                }
                if (r.resBody.isNotBlank()) {
                    SectionTitle("响应体（截断 ${BrowserDevTools.MAX_BODY / 1024}KB）")
                    CodeBlock(r.resBody)
                }
                if (r.from == "doc" || r.from == "res") {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "这是内核层的资源请求，只能看到请求侧信息；要拿响应体请抓页面的 fetch / XHR（" +
                            "本面板已自动 hook，接口调用会以 fetch / xhr 出现在列表里）。",
                        fontSize = 9.5.sp, color = Ink4,
                    )
                }
            }
        }
        }
    }
}

// ════════════════════════════════════════════════════════════════════
// 控制台
// ════════════════════════════════════════════════════════════════════

@Composable
private fun ConsoleTab(clipboard: androidx.compose.ui.platform.ClipboardManager, context: Context) {
    val engine = BrowserHub.activeEngine
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        val list = BrowserDevTools.console
        if (list.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("控制台是空的", fontSize = 12.sp, color = Ink3)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(list, key = { it.id }) { c ->
                    Text(
                        c.text,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = levelColor(c.level),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevInput(
                value = input,
                placeholder = "输入 JS 执行，例如 document.title",
                modifier = Modifier.weight(1f),
                onChange = { input = it },
            )
            Spacer(Modifier.width(6.dp))
            DevChip(if (busy) "执行中" else "运行", active = !busy) {
                if (busy || engine == null) return@DevChip
                val src = input.trim()
                if (src.isBlank()) return@DevChip
                busy = true
                scope.launch {
                    val raw = engine.eval(JsKit.wrapUserScript(src))
                    val body = JsKit.unquote(raw)
                    val o = runCatching { org.json.JSONObject(body) }.getOrNull()
                    val text = when {
                        o == null -> body.ifBlank { "（无返回值）" }
                        !o.optBoolean("ok") -> "错误：${o.optString("why")}"
                        else -> o.optString("v").ifBlank { "（undefined）" }
                    }
                    BrowserDevTools.addLocal("result", "> $src\n$text")
                    busy = false
                }
            }
            Spacer(Modifier.width(4.dp))
            RoundIcon(Icons.Rounded.ContentCopy, "复制全部") {
                clipboard.setText(AnnotatedString(BrowserDevTools.consoleText(200)))
                toast(context, "控制台内容已复制")
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "console.log / 未捕获异常 / Promise 拒绝都会自动进来；点右上角垃圾桶清空。",
            fontSize = 9.sp, color = Ink4,
        )
    }
}

// ════════════════════════════════════════════════════════════════════
// 元素
// ════════════════════════════════════════════════════════════════════

@Composable
private fun ElementsTab(
    clipboard: androidx.compose.ui.platform.ClipboardManager,
    context: Context,
    onLeaveForPick: () -> Unit,
) {
    val engine = BrowserHub.activeEngine
    val picked = BrowserDevTools.picked
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var queryResult by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevChip(
                if (BrowserDevTools.pickMode) "点页面上的元素…" else "选择页面元素",
                active = BrowserDevTools.pickMode,
            ) {
                if (engine == null) { toast(context, "没有活动页面"); return@DevChip }
                if (BrowserDevTools.pickMode) BrowserDevTools.stopPick(engine)
                else {
                    BrowserDevTools.startPick(engine)
                    toast(context, "点一下页面上要检查的元素，选完自动回到这里")
                    // 面板会盖住页面，必须先收起；选完由 BrowserScreen 监听 pickSerial 弹回
                    onLeaveForPick()
                }
            }
            Spacer(Modifier.width(6.dp))
            Text("高亮框会跟着手指移动", fontSize = 9.5.sp, color = Ink4)
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevInput(value = query, placeholder = "CSS 选择器查询，如 .price", modifier = Modifier.weight(1f)) {
                query = it
            }
            Spacer(Modifier.width(6.dp))
            DevChip("查询", active = true) {
                if (engine == null || query.isBlank()) return@DevChip
                scope.launch {
                    val sel = JsKit.q(query.trim())
                    val js = """
                        (function(){
                          try {
                            var list = document.querySelectorAll($sel);
                            var first = list.length ? list[0].outerHTML.slice(0, 4000) : '';
                            return JSON.stringify({n: list.length, html: first});
                          } catch(e) { return JSON.stringify({n: -1, html: String(e)}); }
                        })()
                    """.trimIndent()
                    val body = JsKit.unquote(engine.eval(js))
                    val o = runCatching { org.json.JSONObject(body) }.getOrNull()
                    val n = o?.optInt("n", 0) ?: 0
                    queryResult = if (n < 0) "选择器语法错误：${o?.optString("html")}"
                        else "命中 $n 个元素\n\n${o?.optString("html").orEmpty()}"
                }
            }
        }
        if (queryResult.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            CodeBlock(queryResult)
        }

        Spacer(Modifier.height(12.dp))
        if (picked == null) {
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
                Text("还没有选中元素", fontSize = 12.sp, color = Ink3)
            }
        } else {
            SectionTitle("选择器")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    picked.selector, fontSize = 11.sp, color = Ink,
                    fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f),
                )
                RoundIcon(Icons.Rounded.ContentCopy, "复制选择器") {
                    clipboard.setText(AnnotatedString(picked.selector))
                    toast(context, "选择器已复制")
                }
            }
            Text(
                "<${picked.tag}> · ${picked.box}" +
                    if (picked.text.isNotBlank()) " · ${picked.text.take(60)}" else "",
                fontSize = 10.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
            )
            if (picked.attrs.isNotEmpty()) {
                SectionTitle("属性")
                KeyValueBlock(picked.attrs)
                Spacer(Modifier.height(8.dp))
            }
            SectionTitle("计算样式")
            KeyValueBlock(picked.styles)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("HTML", modifier = Modifier.weight(1f))
                RoundIcon(Icons.Rounded.ContentCopy, "复制 HTML") {
                    clipboard.setText(AnnotatedString(picked.html))
                    toast(context, "HTML 已复制")
                }
            }
            CodeBlock(picked.html)
        }
        Spacer(Modifier.height(20.dp))
    }
}

// ════════════════════════════════════════════════════════════════════
// 存储
// ════════════════════════════════════════════════════════════════════

@Composable
private fun StorageTab(clipboard: androidx.compose.ui.platform.ClipboardManager, context: Context) {
    val engine = BrowserHub.activeEngine
    var cookies by remember { mutableStateOf("") }
    var local by remember { mutableStateOf("") }
    var session by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(tick) {
        val e = engine
        if (e == null) return@LaunchedEffect
        cookies = BrowserNet.cookies(e.url)
        val js = """
            (function(){
              function dump(s){
                try {
                  var o = {};
                  for (var i = 0; i < s.length && i < 200; i++){
                    var k = s.key(i); o[k] = String(s.getItem(k) == null ? '' : s.getItem(k)).slice(0, 4000);
                  }
                  return o;
                } catch(e){ return {}; }
              }
              return JSON.stringify({l: dump(localStorage), s: dump(sessionStorage), n: navigator.userAgent});
            })()
        """.trimIndent()
        val body = JsKit.unquote(e.eval(js))
        val o = runCatching { org.json.JSONObject(body) }.getOrNull()
        local = o?.optJSONObject("l")?.let { pretty(it) }.orEmpty()
        session = o?.optJSONObject("s")?.let { pretty(it) }.orEmpty()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevChip("刷新", active = true) { tick++ }
            Spacer(Modifier.width(6.dp))
            DevChip("复制全部", active = false) {
                clipboard.setText(
                    AnnotatedString("URL: ${engine?.url}\n\n[Cookies]\n$cookies\n\n[localStorage]\n$local\n\n[sessionStorage]\n$session"),
                )
                toast(context, "存储内容已复制")
            }
            Spacer(Modifier.width(6.dp))
            DevChip("清 localStorage", active = false) {
                BrowserHub.scopeLaunch {
                    engine?.eval("(function(){try{localStorage.clear();return 'ok'}catch(e){return String(e)}})()")
                    tick++
                }
                toast(context, "已请求清空 localStorage")
            }
        }
        Spacer(Modifier.height(10.dp))
        SectionTitle("Cookies（${engine?.url?.substringBefore('?').orEmpty()}）")
        CodeBlock(cookies.ifBlank { "（无）" })
        Spacer(Modifier.height(10.dp))
        SectionTitle("localStorage")
        CodeBlock(local.ifBlank { "（空）" })
        Spacer(Modifier.height(10.dp))
        SectionTitle("sessionStorage")
        CodeBlock(session.ifBlank { "（空）" })
        Spacer(Modifier.height(20.dp))
    }
}

// ════════════════════════════════════════════════════════════════════
// 抓取
// ════════════════════════════════════════════════════════════════════

@Composable
private fun CrawlTab(clipboard: androidx.compose.ui.platform.ClipboardManager, context: Context) {
    val engine = BrowserHub.activeEngine
    val scope = rememberCoroutineScope()
    var item by remember { mutableStateOf("") }
    var fields by remember { mutableStateOf("title=h1\ntext=p\nlink=a@href") }
    var next by remember { mutableStateOf("") }
    var pages by remember { mutableStateOf("5") }
    var limit by remember { mutableStateOf("100") }
    var waitSel by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<BrowserCrawler.Result?>(null) }
    var preview by remember { mutableStateOf(true) }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("在**当前标签**里抓取：会真的翻页，用户看得见。", fontSize = 10.sp, color = Ink4)
            Spacer(Modifier.height(8.dp))
            LabeledInput("条目选择器（每条记录一个元素）", item, "例如 .result, li.item") { item = it }
            Spacer(Modifier.height(8.dp))
            LabeledInput("字段（每行 名称=选择器@属性）", fields, "title=h3 / link=a@href / cover=img@src", minLines = 3) { fields = it }
            Spacer(Modifier.height(8.dp))
            LabeledInput("下一页按钮选择器（留空 = 只抓当前页）", next, "例如 a.next, .pager .next") { next = it }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledInput("页数", pages, "5", Modifier.weight(1f)) { pages = it }
                LabeledInput("条数上限", limit, "100", Modifier.weight(1f)) { limit = it }
            }
            Spacer(Modifier.height(8.dp))
            LabeledInput("等待元素（可选，翻页后等它出现）", waitSel, "例如 .result") { waitSel = it }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                DevChip(if (job?.isActive == true) "抓取中…" else "开始抓取", active = job?.isActive != true) {
                    if (job?.isActive == true || engine == null) return@DevChip
                    val recipe = BrowserCrawler.Recipe(
                        itemSelector = item.trim(),
                        fields = BrowserCrawler.parseFields(fields),
                        nextSelector = next.trim(),
                        maxPages = pages.toIntOrNull() ?: 5,
                        maxItems = limit.toIntOrNull() ?: 100,
                        waitSelector = waitSel.trim(),
                    )
                    recipe.validate()?.let { msg -> toast(context, msg); return@DevChip }
                    result = null
                    progress = "准备中…"
                    job = scope.launch {
                        val r = BrowserCrawler.run(engine, recipe) { progress = it }
                        result = r
                        progress = "完成：${r.rows.size} 条 / ${r.pages} 页（${r.stopReason}）"
                    }
                }
                if (job?.isActive == true) {
                    Spacer(Modifier.width(6.dp))
                    DevChip("停止", active = false) { job?.cancel(); progress = "已停止" }
                }
                Spacer(Modifier.weight(1f))
                if (result != null) {
                    DevChip("复制 JSON", active = false) {
                        clipboard.setText(AnnotatedString(result!!.toJson()))
                        toast(context, "JSON 已复制")
                    }
                    Spacer(Modifier.width(6.dp))
                    DevChip("复制 CSV", active = false) {
                        clipboard.setText(AnnotatedString(result!!.toCsv()))
                        toast(context, "CSV 已复制")
                    }
                }
            }
            if (progress.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(progress, fontSize = 10.5.sp, color = Ink3)
            }
            Spacer(Modifier.height(10.dp))
            result?.let { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("结果（${r.rows.size} 条 / ${r.pages} 页）", modifier = Modifier.weight(1f))
                    DevChip(if (preview) "看表格" else "看 JSON", active = false) { preview = !preview }
                }
                Spacer(Modifier.height(4.dp))
                CodeBlock(if (preview) r.table(20) else r.toJson().take(20_000))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ════════════════════════════════════════════════════════════════════
// 信息
// ════════════════════════════════════════════════════════════════════

@Composable
private fun InfoTab(clipboard: androidx.compose.ui.platform.ClipboardManager, context: Context) {
    val engine = BrowserHub.activeEngine
    var info by remember { mutableStateOf("读取中…") }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(tick) {
        val e = engine
        if (e == null) { info = "没有活动页面"; return@LaunchedEffect }
        val js = """
            (function(){
              try {
                return JSON.stringify({
                  ua: navigator.userAgent,
                  url: location.href,
                  title: document.title,
                  viewport: window.innerWidth + '×' + window.innerHeight,
                  screen: screen.width + '×' + screen.height,
                  dpr: window.devicePixelRatio,
                  lang: navigator.language,
                  online: navigator.onLine,
                  cookies: navigator.cookieEnabled,
                  scripts: document.scripts.length,
                  images: document.images.length,
                  nodes: document.getElementsByTagName('*').length,
                  ready: document.readyState
                });
              } catch(e) { return JSON.stringify({error:String(e)}); }
            })()
        """.trimIndent()
        val body = JsKit.unquote(e.eval(js))
        val o = runCatching { org.json.JSONObject(body) }.getOrNull()
        info = buildString {
            append("内核：系统 WebView（Blink）· ")
            append("渲染进程代号 ${e.viewGeneration}\n")
            if (o != null) {
                append("UA：").append(o.optString("ua")).append('\n')
                append("视口：").append(o.optString("viewport"))
                append("｜屏幕 ").append(o.optString("screen"))
                append("｜DPR ").append(o.optString("dpr")).append('\n')
                append("语言：").append(o.optString("lang"))
                append("｜在线 ").append(o.optBoolean("online"))
                append("｜Cookie 可用 ").append(o.optBoolean("cookies")).append('\n')
                append("DOM 节点 ").append(o.optInt("nodes"))
                append("｜脚本 ").append(o.optInt("scripts"))
                append("｜图片 ").append(o.optInt("images"))
                append("｜readyState ").append(o.optString("ready")).append('\n')
            } else append("页面信息读取失败：").append(body).append('\n')
            append("UA 模式：").append(BrowserNet.uaMode.label)
            append("｜TLS ").append(BrowserCerts.policy.label).append('\n')
            append("抓包：").append(if (BrowserDevTools.capturing) "开" else "暂停")
            append("｜请求 ").append(BrowserDevTools.net.size)
            append("｜日志 ").append(BrowserDevTools.console.size)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DevChip("刷新", active = true) { tick++ }
            Spacer(Modifier.width(6.dp))
            DevChip("复制", active = false) {
                clipboard.setText(AnnotatedString(info)); toast(context, "已复制")
            }
        }
        Spacer(Modifier.height(10.dp))
        CodeBlock(info)
        Spacer(Modifier.height(14.dp))
        SectionTitle("用电脑做深度调试（官方通道）")
        Text(
            "debug 包已自动开启 WebView 调试。手机连电脑后，在 Chrome 打开 chrome://inspect，" +
                "就能看到这个 WebView：断点、Performance、Coverage、Memory 都是浏览器原生能力，" +
                "比在手机上手搓一套迷你 DevTools 完整得多。\n" +
                "release 包默认关闭该开关（避免任何人接上 adb 就能调试用户页面）。",
            fontSize = 10.sp, color = Ink3, lineHeight = 15.sp,
        )
        Spacer(Modifier.height(20.dp))
    }
}

// ════════════════════════════════════════════════════════════════════
// 小组件
// ════════════════════════════════════════════════════════════════════

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 10.5.sp, color = Ink3, fontWeight = FontWeight.Medium, modifier = modifier)
}

@Composable
private fun DevChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(27.dp).clip(RoundedCornerShape(8.dp))
            .background(if (active) AccentSoft else Paper3)
            .border(0.5.dp, Line, RoundedCornerShape(8.dp))
            .clickable { onClick() }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 10.5.sp, color = if (active) AccentInk else Ink2,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).clickable { onClick() },
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(15.dp), tint = Ink3)
    }
}

@Composable
private fun DevInput(
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    Box(
        modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).background(Paper3)
            .border(0.5.dp, Line, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 11.sp, color = Ink, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(Accent),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, fontSize = 10.5.sp, color = Ink4, maxLines = 1)
                inner()
            },
        )
    }
}

@Composable
private fun LabeledInput(
    label: String,
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    onChange: (String) -> Unit,
) {
    Column(modifier) {
        Text(label, fontSize = 9.5.sp, color = Ink4)
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier.fillMaxWidth().heightIn(min = (minLines * 20 + 16).dp)
                .clip(RoundedCornerShape(8.dp)).background(Paper3)
                .border(0.5.dp, Line, RoundedCornerShape(8.dp))
                .padding(horizontal = 9.dp, vertical = 7.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = TextStyle(fontSize = 11.sp, color = Ink, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(Accent),
                minLines = minLines,
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (value.isEmpty()) Text(placeholder, fontSize = 10.5.sp, color = Ink4)
                    inner()
                },
            )
        }
    }
}

@Composable
private fun KeyValueBlock(map: Map<String, String>) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Paper3)
            .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        map.forEach { (k, v) ->
            Row {
                Text(k, fontSize = 10.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(112.dp))
                Text(v, fontSize = 10.sp, color = Ink, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CodeBlock(text: String) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Paper3)
            .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        Text(text, fontSize = 10.sp, color = Ink2, fontFamily = FontFamily.Monospace, lineHeight = 14.sp)
    }
}

private fun pretty(o: org.json.JSONObject): String = runCatching { o.toString(2) }.getOrDefault(o.toString())

private fun statusColor(status: Int): Color = when {
    status <= 0 -> Ink4
    status < 300 -> Color(0xFF2F6F4A)
    status < 400 -> Color(0xFF8A6A1F)
    status < 500 -> Color(0xFF9C4A2A)
    else -> Color(0xFF8A2F2F)
}

private fun levelColor(level: String): Color = when (level.lowercase()) {
    "error" -> Color(0xFF8A2F2F)
    "warn", "warning" -> Color(0xFF8A6A1F)
    "result" -> Color(0xFF2F4F7A)
    else -> Ink2
}

private fun toast(context: Context, msg: String) {
    runCatching { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
}
