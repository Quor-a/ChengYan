package com.chengyan.app.ui.components

import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import com.chengyan.app.ui.theme.*
import kotlinx.coroutines.withContext
import androidx.compose.foundation.gestures.detectTapGestures

/** 轻量 Markdown 解析结果节点。 */
sealed interface MdNode {
    data class Para(val spans: List<MdSpan>, val isHeading: Int = 0) : MdNode
    data class Quote(val lines: List<String>) : MdNode
    data class ListBlock(val ordered: Boolean, val items: List<List<MdSpan>>, val tasks: List<Boolean?> = emptyList()) : MdNode
    data class Code(val lang: String, val code: String) : MdNode
    data class Table(val header: List<List<MdSpan>>, val rows: List<List<List<MdSpan>>>) : MdNode
    data class Image(val url: String, val alt: String) : MdNode
    data object Rule : MdNode
}

sealed interface MdSpan {
    data class Text(val text: String) : MdSpan
    data class Bold(val inner: String) : MdSpan
    data class Italic(val inner: String) : MdSpan
    data class Strike(val inner: String) : MdSpan
    data class Code(val inner: String) : MdSpan
    data class Link(val label: String, val url: String) : MdSpan
}

/** 先按代码块切分，其余行按行级语法解析（输入均为纯文本，不解析 HTML，天然安全）。 */
fun parseMarkdown(src: String): List<MdNode> {
    val nodes = mutableListOf<MdNode>()
    val lines = src.replace("\r", "").split('\n')
    var i = 0
    var para = mutableListOf<String>()

    fun flush() {
        if (para.isNotEmpty()) {
            nodes += MdNode.Para(joinSpans(para))
            para.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        // 🔴 围栏识别（v1.9.39 修复「裸代码铺满正文」）：
        //   旧正则 `^```\s*(\w*)\s*$` 有三个硬伤，任一命中就整块围栏失效 → 代码原文裸铺：
        //     ① 要求行首顶格：模型在列表/缩进里写 `    ```json` 直接不认；
        //     ② 语言标签只允许 \w：`c++` / `c#` / `objective-c` / `sh-session` 全部不匹配；
        //     ③ 只认 ``` 不认 ~~~。
        //   现在：允许前导缩进、允许 ``` 与 ~~~、标签取到第一个空白为止、标签后可跟其它属性。
        val fence = Regex("^\\s*(`{3,}|~{3,})\\s*([^\\s`~]*)").find(line)
        if (fence != null) {
            flush()
            val mark = fence.groupValues[1]
            val markChar = mark[0]
            val lang = fence.groupValues[2].ifBlank { "text" }
            // 结束围栏：同种字符、长度不少于起始、除该字符外只允许空白
            fun isClose(l: String): Boolean {
                val t = l.trim()
                return t.length >= mark.length && t.all { it == markChar }
            }
            val code = StringBuilder(); i++
            while (i < lines.size && !isClose(lines[i])) {
                code.appendLine(lines[i]); i++
            }
            i++   // 跳过结束围栏（未闭合时即越过末尾，循环自然结束——流式半截代码也能正确渲染）
            nodes += MdNode.Code(lang, code.toString().trimEnd('\n'))
            continue
        }
        val heading = Regex("^(#{1,6})\\s+(.*)").find(line)
        if (heading != null) {
            flush()
            nodes += MdNode.Para(joinSpans(listOf(heading.groupValues[2])), heading.groupValues[1].length)
            i++; continue
        }
        if (Regex("^\\s*(?:[-*_]\\s*){3,}$").matches(line)) { flush(); nodes += MdNode.Rule; i++; continue }
        // 图片行：![alt](url)
        val img = Regex("^!\\[([^]]*)]\\((https?://[^)\\s]+)\\)\\s*$").find(line)
        if (img != null) { flush(); nodes += MdNode.Image(img.groupValues[2], img.groupValues[1]); i++; continue }
        // 表格：| a | b | 行 + |---|---| 分隔行
        if (line.trimStart().startsWith("|") && i + 1 < lines.size &&
            Regex("^\\s*\\|?[\\s:|-]+\\|?\\s*$").matches(lines[i + 1]) && lines[i + 1].contains('-')) {
            flush()
            fun cells(l: String) = l.trim().trim('|').split('|').map { joinSpans(listOf(it.trim())) }
            val header = cells(line)
            var j = i + 2
            val rows = mutableListOf<List<List<MdSpan>>>()
            while (j < lines.size && lines[j].trimStart().startsWith("|")) { rows += cells(lines[j]); j++ }
            nodes += MdNode.Table(header, rows)
            i = j; continue
        }
        if (Regex("^\\s*>\\s?").containsMatchIn(line)) {
            flush()
            val q = mutableListOf<String>()
            while (i < lines.size && Regex("^\\s*>\\s?").containsMatchIn(lines[i])) {
                q += lines[i].replace(Regex("^\\s*>\\s?"), ""); i++
            }
            nodes += MdNode.Quote(q); continue
        }
        val listItem = Regex("^\\s*([-*+]|\\d+[.)])\\s+(.*)").find(line)
        if (listItem != null) {
            flush()
            val ordered = listItem.groupValues[1].first().isDigit()
            val items = mutableListOf(listItem.groupValues[2])
            i++
            while (i < lines.size) {
                val m2 = Regex("^\\s*([-*+]|\\d+[.)])\\s+(.*)").find(lines[i]) ?: break
                items += m2.groupValues[2]; i++
            }
            // 任务列表：[ ] 未完成 / [x] 已完成（前缀摘除，渲染为状态徽标）
            val tasks = items.map {
                when {
                    it.startsWith("[ ] ") || it.startsWith("[ ]\t") -> false
                    it.startsWith("[x] ") || it.startsWith("[X] ") || it.startsWith("[x]\t") -> true
                    else -> null
                }
            }
            val cleaned = items.mapIndexed { k, it ->
                if (tasks[k] != null) it.substring(4).trim() else it
            }
            nodes += MdNode.ListBlock(ordered, cleaned.map { joinSpans(listOf(it)) }, tasks); continue
        }
        if (line.isBlank()) { flush(); i++; continue }
        para += line; i++
    }
    flush()
    return nodes
}

/** 行内解析：`code`、**bold**、*italic*、[text](url)。 */
fun joinSpans(lines: List<String>): List<MdSpan> {
    val text = lines.joinToString("\n")
    val spans = mutableListOf<MdSpan>()
    val regex = Regex("(`[^`]+`|\\*\\*[^*]+\\*\\*|~~[^~]+~~|\\*[^*\\n]+\\*|\\[[^]]+]\\(https?://[^)\\s]+\\))")
    var last = 0
    for (m in regex.findAll(text)) {
        if (m.range.first > last) spans += MdSpan.Text(text.substring(last, m.range.first))
        val t = m.value
        spans += when {
            t.startsWith("`") -> MdSpan.Code(t.trim('`'))
            t.startsWith("**") -> MdSpan.Bold(t.trim('*'))
            t.startsWith("~~") -> MdSpan.Strike(t.trim('~'))
            t.startsWith("*") -> MdSpan.Italic(t.trim('*'))
            else -> {
                // 🔴 防御性解析：极端畸形输入下 matchEntire 可能为 null，
                //    旧代码 !! 直接抛 NPE 会让整条消息 Markdown 渲染崩溃（"渲染不了"）。
                //    降级为纯文本 span，保证任何输入都能安全渲染。
                val mm = Regex("\\[([^]]+)]\\((https?://[^)\\s]+)\\)").matchEntire(t)
                if (mm != null) MdSpan.Link(mm.groupValues[1], mm.groupValues[2])
                else MdSpan.Text(t)
            }
        }
        last = m.range.last + 1
    }
    if (last < text.length) spans += MdSpan.Text(text.substring(last))
    return spans
}

@Composable
fun MarkdownText(content: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        // 🔴 remember：任何重组（兄弟节点状态变化/流式 tick）都不要再跑全文正则解析
        val nodes = remember(content) { parseMarkdown(content) }
        nodes.forEach { node -> MdNodeView(node) }
    }
}

@Composable
private fun MdNodeView(node: MdNode) {
    when (node) {
        is MdNode.Para -> {
            val style = when (node.isHeading) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                3 -> MaterialTheme.typography.titleSmall
                4, 5, 6 -> MaterialTheme.typography.bodyMedium
                else -> MaterialTheme.typography.bodyMedium
            }
            // 链接命中检测：偏移累计出 Link span 的字符区间
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
            val links = remember(node.spans) {
                var off = 0; node.spans.flatMap { s ->
                    when (s) {
                        is MdSpan.Link -> { val r = off..(off + s.label.length); off += s.label.length; listOf(r to s.url) }
                        is MdSpan.Text -> { off += s.text.length; emptyList() }
                        is MdSpan.Bold -> { off += s.inner.length; emptyList() }
                        is MdSpan.Italic -> { off += s.inner.length; emptyList() }
                        is MdSpan.Strike -> { off += s.inner.length; emptyList() }
                        is MdSpan.Code -> { off += s.inner.length; emptyList() }
                    }
                }
            }
            val annotated = buildAnnotated(node.spans)
            Text(
                annotated,
                style = style,
                fontWeight = if (node.isHeading > 0) FontWeight.SemiBold else null,
                onTextLayout = { layout = it },
                modifier = Modifier.padding(vertical = 3.dp)
                    .then(if (links.isNotEmpty()) Modifier.pointerInput(annotated) {
                        detectTapGestures { pos ->
                            val off = layout?.getOffsetForPosition(pos) ?: return@detectTapGestures
                            val url = links.firstOrNull { off >= it.first.first && off <= it.first.last }?.second
                            if (url != null) runCatching {
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                            }
                        }
                    } else Modifier)
            )
        }
        is MdNode.Quote -> Row {
            Box(Modifier.width(3.dp).height(IntrinsicSize.Min).background(Accent2, RoundedCornerShape(2.dp)))
            Text(buildAnnotated(joinSpans(node.lines)), style = MaterialTheme.typography.bodyMedium,
                color = Ink2, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        is MdNode.ListBlock -> Column(Modifier.padding(vertical = 3.dp)) {
            node.items.forEachIndexed { idx, item ->
                Row(Modifier.padding(vertical = 1.dp)) {
                    val task = node.tasks.getOrNull(idx)
                    if (task != null) {
                        Text(if (task) "☑ " else "☐ ", fontSize = 15.sp, color = if (task) Ok else Ink4)
                    } else {
                        Text(if (node.ordered) "${idx + 1}. " else "•  ",
                            style = MaterialTheme.typography.bodyMedium, color = Accent)
                    }
                    Text(buildAnnotated(item), style = MaterialTheme.typography.bodyMedium,
                        color = if (task == true) Ink4 else Color.Unspecified)
                }
            }
        }
        is MdNode.Table -> TableView(node)
        is MdNode.Image -> MdImage(node)
        is MdNode.Code -> CodeBlock(node.lang, node.code)
        MdNode.Rule -> Box(
            Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
    }
}

/** 表格：横向可滚动的网格 + 头行强调底色。 */
@Composable
private fun TableView(t: MdNode.Table) {
    Column(Modifier.padding(vertical = 6.dp).horizontalScroll(rememberScrollState())) {
        Row {
            t.header.forEach { cell ->
                Text(buildAnnotated(cell), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    modifier = Modifier.weight(1f, false).widthIn(min = 100.dp).background(Paper2).padding(8.dp))
            }
        }
        androidx.compose.material3.HorizontalDivider(color = Line)
        t.rows.forEachIndexed { rIdx, row ->
            Row {
                row.forEach { cell ->
                    Text(buildAnnotated(cell), fontSize = 12.sp, color = Ink2,
                        modifier = Modifier.weight(1f, false).widthIn(min = 100.dp).padding(8.dp))
                }
            }
            if (rIdx < t.rows.size - 1) androidx.compose.material3.HorizontalDivider(color = Line.copy(alpha = 0.4f))
        }
    }
}

/** Markdown 图片：http(s) 位图下载（降采样，缓存按 url）。 */
@Composable
private fun MdImage(img: MdNode.Image) {
    var bmp by remember(img.url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(img.url) { mutableStateOf(false) }
    LaunchedEffect(img.url) {
        runCatching {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val conn = java.net.URL(img.url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", "ChengYan/1.9")
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (opts.outWidth / sample > 1024) sample *= 2
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.onSuccess { bmp = it }.onFailure { failed = true }
    }
    val b = bmp
    if (b != null) {
        androidx.compose.foundation.Image(b.asImageBitmap(), img.alt.ifBlank { "图片" },
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).padding(vertical = 4.dp),
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
    } else if (failed) {
        Text("[图片加载失败：${img.alt}]", fontSize = 11.sp, color = Ink4)
    } else {
        Box(Modifier.fillMaxWidth().height(120.dp).background(Paper3, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) { Text("图片加载中…", fontSize = 11.sp, color = Ink4) }
    }
}

/** 删除线渲染在 buildAnnotated 中。 */

@Composable
private fun CodeBlock(lang: String, code: String) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    // 🔴 长代码默认折叠，点开显示全部；html 块：默认源码，「预览」内嵌渲染 /「全屏」弹出整屏渲染
    var expanded by remember(code) { mutableStateOf(false) }
    var fullscreen by remember(code) { mutableStateOf(false) }
    val isHtml = lang.equals("html", true) || lang.equals("htm", true) || lang.equals("svg", true)
    val isCss = lang.equals("css", true)
    val isMermaid = lang.equals("mermaid", true)
    // mermaid 默认只显示图；点"源码"才铺代码（用户报：图上还压着一大坨源码）
    var mermaidAsCode by remember(code) { mutableStateOf(false) }
    var inlinePreview by remember(code) { mutableStateOf(isHtml) } // 内联网页：默认直接可交互预览
    var runState by remember(code) { mutableStateOf<RunResult?>(null) }
    val isJs = lang in setOf("js", "javascript", "node", "nodejs", "ts", "typescript")
    val isSql = lang.equals("sql", true)
    val isLong = code.count { it == '\n' } + 1 > 12
    // 协议数据块：解析失败时以原文显示，单行超长 JSON 要**自动换行**而不是横向滚动，
    // 否则用户在屏幕上只看到被裁掉的前半截（截图里 {"createSurface":... 就是这样）
    val isDataBlob = lang.lowercase() in setOf("a2ui", "ui-card", "ui_card", "card", "cards")

    Column(
        Modifier.padding(vertical = 6.dp).background(CodeBg, RoundedCornerShape(12.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().background(CodeHead, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(lang.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF8A8069))
            Spacer(Modifier.weight(1f))
            if (isMermaid) {
                Text(
                    if (mermaidAsCode) "图表" else "源码",
                    fontSize = 11.sp, color = Ok,
                    modifier = Modifier.chip().clickable { mermaidAsCode = !mermaidAsCode }
                )
            }
            if (isHtml || isCss) {
                Text(
                    if (inlinePreview) "源码" else "预览",
                    fontSize = 11.sp, color = Ok,
                    modifier = Modifier.chip().clickable { inlinePreview = !inlinePreview }
                )
                Text(
                    "全屏",
                    fontSize = 11.sp, color = Ok,
                    modifier = Modifier.chip().clickable { fullscreen = true }
                )
            }
            if (isJs || isSql) {
                Text(
                    if (runState != null && runState?.running == true) "运行中…" else "▶ 运行",
                    fontSize = 11.sp, color = Ok,
                    modifier = Modifier.chip().clickable {
                        runState = RunResult("运行中…", false, running = true)
                        if (isSql) runSql(code) { runState = it } else runJs(code, lang) { runState = it }
                    }
                )
            }
            Text(
                if (copied) "已复制" else "复制",
                fontSize = 11.sp,
                color = if (copied) Ok else Color(0xFF8A8069),
                modifier = Modifier.chip().clickable {
                    clipboard.setText(AnnotatedString(code))
                    copied = true
                    scope.launch {
                        kotlinx.coroutines.delay(1500)
                        copied = false
                    }
                }
            )
        }
        if (isMermaid && !mermaidAsCode) {
            MermaidView(code, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp))
            Spacer(Modifier.height(2.dp))
        }
        if (inlinePreview && (isHtml || isCss)) {
            val html = if (isCss) cssHarness(code) else code
            HtmlPreview(html, Modifier.fillMaxWidth().height(260.dp))
            Spacer(Modifier.height(4.dp))
        }
        if (!isMermaid || mermaidAsCode) {
            Text(
                code,
                fontFamily = monoSafe(code),
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = CodeFg,
                modifier = (
                    Modifier
                        // heightIn 必须在 verticalScroll 之前：先收住高度，滚动组件才不会拿到无限约束（否则必崩）
                        .heightIn(max = if (expanded || !isLong) 4000.dp else 170.dp)
                        .verticalScroll(rememberScrollState())
                        .fillMaxWidth()
                        .then(
                            if (isDataBlob) Modifier
                            else Modifier.horizontalScroll(rememberScrollState())
                        )
                    ).padding(14.dp)
            )
            if (isDataBlob) {
                Text(
                    "（上面是未解析成功的界面协议原文：JSON 不完整时按原文显示，不会丢内容）",
                    fontSize = 10.sp, color = Color(0xFF8A8069),
                    modifier = Modifier.padding(start = 14.dp, bottom = 10.dp, end = 14.dp),
                )
            }
            if (isLong) {
                Box(Modifier.fillMaxWidth().background(CodeHead, RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)).clickable { expanded = !expanded }.padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center) {
                    Text(if (expanded) "收起 ▲" else "展开全部 ▼", fontSize = 11.sp, color = Color(0xFF8A8069))
                }
            }
        }
        // JS/TS/Node/SQL 运行结果面板
        runState?.let { r ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp).background(Color(0xFF26221B), RoundedCornerShape(8.dp))) {
                Text(
                    if (r.output.isBlank()) "(无输出)" else r.output,
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp,
                    color = if (r.isError) Color(0xFFE08A73) else Color(0xFFB8C9A0),
                    modifier = Modifier.padding(10.dp).heightIn(max = 220.dp).verticalScroll(rememberScrollState()).fillMaxWidth()
                )
            }
        }
    }
    // 全屏渲染预览（Dialog 整屏 WebView）
    if (fullscreen) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { fullscreen = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                Modifier.fillMaxSize().background(Color(0xCC141210)),
                contentAlignment = Alignment.Center
            ) {
                Column(Modifier.fillMaxSize().padding(vertical = 40.dp, horizontal = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("HTML 预览", color = Color(0xFFD8D2C4), fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "关闭 ✕",
                            fontSize = 12.sp, color = Color(0xFFD8D2C4),
                            modifier = Modifier.chip().clickable { fullscreen = false }
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))) {
                        HtmlPreview(code, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** HTML 渲染预览：WebView 加载。源码落缓存文件按 file:// 打开——外部 CDN/SDK 等网络资源可正常解析加载。 */
@Composable
private fun HtmlPreview(code: String, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 稳定缓存文件名（内容哈希），避免每次重组重复写盘。
    // 🔴 写盘移出组合（remember 计算块是主线程同步 IO），改为 LaunchedEffect + 就绪标志。
    val file = remember(code) {
        java.io.File(ctx.cacheDir, "html_preview_" + Integer.toHexString(code.hashCode()) + ".html")
    }
    var htmlReady by remember(code) { mutableStateOf(false) }
    LaunchedEffect(code) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { file.writeText(code) }
        htmlReady = true
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = {
            android.webkit.WebView(it).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true          // localStorage/sessionStorage（SDK 常用）
                settings.allowFileAccess = true            // file:// 页面自身
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW // https 页面允许 http 资源
                settings.mediaPlaybackRequiresUserGesture = false
                setBackgroundColor(android.graphics.Color.WHITE)
            }
        },
        update = { wv ->
            val url = "file://" + file.absolutePath
            // 🔴 等 LaunchedEffect 写完盘再 loadUrl，避免加载到旧缓存/不存在文件
            if (htmlReady && wv.url != url) wv.loadUrl(url)
        },
        modifier = modifier
    )
}

/* ==================== 代码运行沙箱：JS/TS/Node（WebView JS 引擎）与 SQL（内存 SQLite） ==================== */

data class RunResult(val output: String, val isError: Boolean, val running: Boolean = false)

/** CSS 块 → 套一个演示 DOM 的 HTML，让样式可见。 */
private fun cssHarness(css: String): String = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font-family:sans-serif;padding:12px;margin:0}$css</style></head><body>
<h1>标题 Heading</h1><p>这是一段正文文本，用于展示段落样式与行高。</p>
<button>按钮</button> <a href="#">链接</a>
<div class="box container card" style="margin-top:10px">div.box 示例块</div>
<ul><li>列表项一</li><li>列表项二</li></ul>
<table border="1"><tr><th>列A</th><th>列B</th></tr><tr><td>1</td><td>2</td></tr></table>
<input placeholder="输入框示例" style="margin-top:8px">
</body></html>"""

/** TS → JS 近似转译（浏览器引擎无 TS 类型层）：剥 interface/type/注解/断言。 */
private fun tsToJs(src: String): String {
    var s = src
    s = Regex("(?s)interface\\s+\\w+\\s*\\{[^{}]*(\\{[^{}]*\\})*[^{}]*\\}").replace(s, "")
    s = Regex("(?m)^\\s*type\\s+\\w+\\s*=.*$").replace(s, "")
    s = Regex("(?m)^\\s*export\\s+").replace(s, "")
    s = Regex("(?m)^\\s*import\\s+.*from\\s+['\"][^'\"]+['\"]\\s*;?\\s*$").replace(s, "// import（浏览器沙箱不支持模块导入）")
    s = Regex("<\\s*[A-Z]\\w*(\\s*,\\s*\\w+)*\\s*>").replace(s, "")          // 泛型参数
    s = Regex("\\)\\s*:\\s*[A-Za-z_\\[\\]<>|\\.\\{\\},\\s]+\\s*(\\{|=>)").replace(s, ") $1") // 函数返回注解
    s = Regex("(?<![:\\w])(:\\s*[A-Za-z_\\[\\]<>|\\.\\{\\},\\s\"']+(?=\\s*[=),]))").replace(s, "") // 参数/变量注解
    s = Regex("\\s+as\\s+[A-Za-z_\\[\\]<>|\\.]+").replace(s, "")             // as 断言
    s = Regex("(\\w)!(?=[.)\\s,;])").replace(s, "$1")                        // 非空断言
    return s
}

/** JS/TS/Node 块 → WebView JS 引擎运行，捕获 console/异常/返回值。node 内置模块不可用会明确提示。 */
private fun runJs(code: String, lang: String, onDone: (RunResult) -> Unit) {
    val ctx = com.chengyan.app.ChengYanApp.instance
    val js = if (lang in setOf("ts", "typescript")) tsToJs(code) else code
    val script = buildString {
        append("try{(function(){var __out=[];var console={log:function(){__out.push('[log] '+Array.prototype.map.call(arguments,function(a){try{return typeof a==='object'?JSON.stringify(a):String(a)}catch(e){return String(a)}}).join(' '))},error:function(){__out.push('[error] '+Array.prototype.join.call(arguments,' '))},warn:function(){__out.push('[warn] '+Array.prototype.join.call(arguments,' '))},info:function(){__out.push('[info] '+Array.prototype.join.call(arguments,' '))}};")
        append("var require=function(m){throw new Error('沙箱不支持 require(\\\"'+m+'\\\")——Node 内置模块/文件系统不可用，请用浏览器 API 或纯 JS');};")
        append(js)
        append("})();return __out.join('\\n');}catch(e){return '异常: '+e.name+': '+e.message;}")
    }
    // WebView 需在主线程创建
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        var wv: android.webkit.WebView? = null
        val collected = StringBuilder()
        var finished = false
        val finish = {
            if (!finished) {
                finished = true
                val toKill = wv; toKill?.post { toKill.destroy() }
                onDone(RunResult(collected.toString().trim(), false))
            }
        }
        try {
            wv = android.webkit.WebView(ctx).apply {
                settings.javaScriptEnabled = true
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                        m?.let { collected.appendLine("[console] " + it.message()) }
                        return true
                    }
                }
            }
            wv.evaluateJavascript(script) { result ->
                val r = result?.trim()?.removeSurrounding("\"") ?: ""
                if (r.isNotBlank() && r != "null" && r != "\"\"") collected.appendLine("[返回值] " + r)
                finish()
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ finish() }, 4000)
        } catch (t: Throwable) {
            onDone(RunResult("运行失败：" + t.message, true))
        }
    }
}

/** SQL 块 → 内存 SQLite 真执行：按语句顺序跑，SELECT 出表，其余报影响行数。 */
private fun runSql(code: String, onDone: (RunResult) -> Unit) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        val out = StringBuilder()
        var isError = false
        runCatching {
            val db = android.database.sqlite.SQLiteDatabase.create(null)
            val stmts = code.split(";").map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("--") }
            for (st in stmts) {
                val sql = st.lines().filter { !it.trim().startsWith("--") }.joinToString(" ").trim()
                if (sql.isBlank()) continue
                if (sql.startsWith("select", true) || sql.startsWith("with", true) || sql.startsWith("pragma", true)) {
                    out.appendLine("» ${sql.take(80)}")
                    db.rawQuery(sql, null).use { c ->
                        val cols = (0 until c.columnCount).map { c.getColumnName(it) }
                        out.appendLine("  | " + cols.joinToString(" | "))
                        out.appendLine("  |" + cols.joinToString("|") { "---" } + "|")
                        var rows = 0
                        while (c.moveToNext() && rows < 50) {
                            out.appendLine("  | " + (0 until c.columnCount).joinToString(" | ") { i ->
                                c.getString(i) ?: "NULL"
                            } + " |")
                            rows++
                        }
                        if (c.count > rows) out.appendLine("  …（共 ${c.count} 行，仅显示 $rows）")
                        out.appendLine("  （${c.count} 行）")
                    }
                } else {
                    out.appendLine("» ${sql.take(80)}")
                    db.execSQL(sql)
                    out.appendLine("  已执行")
                }
            }
            db.close()
        }.onFailure {
            isError = true
            out.appendLine("SQL 错误：${it.message}")
        }
        onDone(RunResult(out.toString().trim(), isError))
    }
}

private fun Modifier.chip() = this.then(
    Modifier.background(Color(0xFF3A3428), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
)

@Composable
fun buildAnnotated(spans: List<MdSpan>): AnnotatedString {
    return androidx.compose.ui.text.buildAnnotatedString {
        spans.forEach { s ->
            when (s) {
                is MdSpan.Text -> append(s.text)
                is MdSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.inner) }
                is MdSpan.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.inner) }
                is MdSpan.Strike -> withStyle(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
                    color = Ink4)) { append(s.inner) }
                is MdSpan.Code -> withStyle(androidx.compose.ui.text.SpanStyle(
                    fontFamily = monoSafe(s.inner),
                    fontSize = 13.sp,
                    background = Paper3,
                    color = AccentInk
                )) { append(s.inner) }
                is MdSpan.Link -> withStyle(androidx.compose.ui.text.SpanStyle(
                    color = AccentInk,
                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                )) { append(s.label) }
            }
        }
    }
}


/** Android 等宽字体不含 CJK 字形；文本含 CJK 时用内置 CJK 字体（FontCJK），
 *  纯 ASCII 才用 Monospace。 */
fun monoSafe(text: String) =
    if (text.any { it.code in 0x2E80..0x9FFF || it.code in 0xF900..0xFAFF || it.code in 0xFF00..0xFFEF })
        com.chengyan.app.ui.theme.FontCJK else FontFamily.Monospace


/* ==================== Mermaid 图表渲染（WebView + mermaid.js CDN） ==================== */

@Composable
private fun MermaidView(code: String, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val failed = remember(code) { mutableStateOf(false) }
    val reload = remember(code) { mutableStateOf(0) }
    if (failed.value) {
        Column(modifier.padding(8.dp)) {
            Text("图表渲染失败（CDN 不可达）", fontSize = 11.sp, color = Color(0xFFE08A73))
            Spacer(Modifier.height(4.dp))
            Text("重试", fontSize = 12.sp, color = Ok, modifier = Modifier.clickable { failed.value = false; reload.value++ })
        }
        Text(code, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = CodeFg, modifier = Modifier.padding(8.dp))
        return
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            android.webkit.WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun onReceivedError(view: android.webkit.WebView?, req: android.webkit.WebResourceRequest?, e: android.webkit.WebResourceError?) {
                        if (req?.isForMainFrame == true) failed.value = true
                    }
                    override fun onReceivedHttpError(view: android.webkit.WebView?, req: android.webkit.WebResourceRequest?, resp: android.webkit.WebResourceResponse?) {
                        if (req?.isForMainFrame == true) failed.value = true
                    }
                }
                loadDataWithBaseURL(null, mermaidHtml(code), "text/html", "utf-8", null)
            }
        },
        update = { wv -> if (reload.value > 0) wv.loadDataWithBaseURL(null, mermaidHtml(code), "text/html", "utf-8", null) },
        modifier = modifier,
    )
}

private fun mermaidHtml(code: String): String {
    val esc = org.json.JSONObject.quote(code)
    // 🔴 用户实测「每张图都是炸弹 + Syntax error in text」的根因：
    //   旧代码 `<div class="mermaid" id="m">` **不带内容**，却又 `mermaid.initialize({startOnLoad:true})`。
    //   mermaid 的自动扫描会把所有 `.mermaid` 元素当图表去解析 —— 空内容必然报
    //   "Syntax error in text"，先画一个炸弹出来；等我们 `mermaid.render()` 拿到真 SVG 写进
    //   innerHTML 之后，那次异步 run 又把它覆盖掉，于是永远只剩炸弹。
    //   修法：① div 不带 `class="mermaid"`；② `startOnLoad:false`，只走显式 render。
    return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;padding:0;background:transparent}
#m{display:flex;justify-content:center;align-items:flex-start;padding:6px 0;overflow-x:auto}
#m svg{max-width:100%;height:auto}
#err{color:#d9534f;font:12px -apple-system,sans-serif;padding:10px;line-height:1.5;white-space:pre-wrap}</style>
<script src="https://cdn.jsdelivr.net/npm/mermaid@10.9.1/dist/mermaid.min.js"></script>
</head><body><div id="m"></div>
<script>
var src = $esc;
var tries = 0;
function go(){
  try {
    mermaid.initialize({ startOnLoad:false, theme:'neutral', securityLevel:'loose',
      flowchart:{ htmlLabels:false, useMaxWidth:true }, sequence:{ useMaxWidth:true } });
    mermaid.render('cy' + Date.now(), src).then(function(r){
      document.getElementById('m').innerHTML = r.svg;
    }).catch(function(e){
      document.getElementById('m').innerHTML = '<div id="err">图表语法错误：' +
        ((e && e.message) || String(e)).replace(/&/g,'&amp;').replace(/</g,'&lt;') + '</div>';
    });
  } catch (e) {
    document.getElementById('m').innerHTML = '<div id="err">渲染异常：' + ((e && e.message) || String(e)) + '</div>';
  }
}
if (window.mermaid) { go(); }
else {
  var iv = setInterval(function(){
    if (window.mermaid) { clearInterval(iv); go(); }
    else if (++tries > 40) { clearInterval(iv); document.getElementById('m').innerHTML =
      '<div id="err">mermaid.js 加载失败（CDN 不可达）</div>'; }
  }, 250);
}
</script></body></html>"""
}
