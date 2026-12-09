package com.seltran.ui.components

import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.seltran.ui.theme.*
import kotlinx.coroutines.withContext
import androidx.compose.foundation.gestures.detectTapGestures
import com.seltran.core.SeltranUa

/** 轻量 Markdown 解析结果节点。 */
sealed interface MdNode {
    data class Para(val spans: List<MdSpan>, val isHeading: Int = 0) : MdNode
    data class Quote(val lines: List<String>) : MdNode

    /**
     * 列表块。**v1.9.43 起带层级**。
     *
     * 旧实现 `items: List<List<MdSpan>>` 把缩进整段吃掉（正则 `^\s*` 丢弃缩进），
     * 于是「- B /  - B1」渲染成同级两个点，「1. A / 1. 嵌套 / 2. B」被拍平成
     * 1.2.3.4 连续编号 —— 用户测试台里一眼可见。
     */
    data class ListBlock(val items: List<ListItem>) : MdNode

    data class Code(val lang: String, val code: String) : MdNode

    /** 表格。aligns 来自分隔行里的 `:`（0=左 1=中 2=右）。 */
    data class Table(
        val header: List<List<MdSpan>>,
        val rows: List<List<List<MdSpan>>>,
        val aligns: List<Int> = emptyList(),
    ) : MdNode

    /** 块级公式 `$$ … $$`（KaTeX 渲染）。 */
    data class MathBlock(val tex: String) : MdNode

    data class Image(val url: String, val alt: String) : MdNode
    data object Rule : MdNode
}

/** 列表项：层级 + 是否有序 + 该层内的序号 + 任务态。 */
data class ListItem(
    val spans: List<MdSpan>,
    val level: Int = 0,
    val ordered: Boolean = false,
    val number: Int = 1,
    val task: Boolean? = null,
)

sealed interface MdSpan {
    data class Text(val text: String) : MdSpan
    data class Bold(val inner: String) : MdSpan
    data class Italic(val inner: String) : MdSpan
    data class BoldItalic(val inner: String) : MdSpan
    data class Strike(val inner: String) : MdSpan
    data class Underline(val inner: String) : MdSpan
    data class Sub(val inner: String) : MdSpan
    data class Sup(val inner: String) : MdSpan
    data class Mark(val inner: String) : MdSpan
    data class Code(val inner: String) : MdSpan

    /** 行内公式 `$…$`（渲染为 Unicode 数学排版，不换行）。 */
    data class Math(val tex: String) : MdSpan
    data class Link(val label: String, val url: String) : MdSpan
    data object LineBreak : MdSpan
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
            // 对齐：分隔行里的 `:` 位置（:-- 左 / :--: 中 / --: 右）
            val aligns = lines[i + 1].trim().trim('|').split('|').map { s ->
                val t = s.trim()
                when {
                    t.startsWith(":") && t.endsWith(":") -> 1
                    t.endsWith(":") -> 2
                    else -> 0
                }
            }
            var j = i + 2
            val rows = mutableListOf<List<List<MdSpan>>>()
            while (j < lines.size && lines[j].trimStart().startsWith("|")) { rows += cells(lines[j]); j++ }
            nodes += MdNode.Table(header, rows, aligns)
            i = j; continue
        }
        // 块级公式 $$ … $$（单行 `$$x$$` 或跨多行；跨行时逐行拼到收尾的 $$）
        if (line.trimStart().startsWith("$$")) {
            flush()
            val t = line.trim()
            if (t.length > 4 && t.endsWith("$$")) {
                nodes += MdNode.MathBlock(t.removePrefix("$$").removeSuffix("$$").trim())
                i++; continue
            }
            val sb = StringBuilder()
            t.removePrefix("$$").trim().takeIf { it.isNotEmpty() }?.let { sb.append(it).append('\n') }
            i++
            while (i < lines.size) {
                val l = lines[i].trim()
                if (l == "$$" || l.endsWith("$$")) {
                    l.removeSuffix("$$").takeIf { it.isNotEmpty() }?.let { sb.append(it) }
                    i++; break
                }
                sb.append(lines[i]).append('\n'); i++
            }
            nodes += MdNode.MathBlock(sb.toString().trim())
            continue
        }
        if (Regex("^\\s*>\\s?").containsMatchIn(line)) {
            flush()
            val q = mutableListOf<String>()
            while (i < lines.size && Regex("^\\s*>\\s?").containsMatchIn(lines[i])) {
                q += lines[i].replace(Regex("^\\s*>\\s?"), ""); i++
            }
            nodes += MdNode.Quote(q); continue
        }
        // 列表：**保留缩进层级**（旧正则 `^\s*` 把缩进吃掉 → 嵌套变同级、序号被拍平）
        val listItem = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)").find(line)
        if (listItem != null) {
            flush()
            val items = mutableListOf<ListItem>()
            val counters = HashMap<Int, Int>()   // level → 该层当前序号
            while (i < lines.size) {
                val m2 = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)").find(lines[i]) ?: break
                val indent = m2.groupValues[1].replace("\t", "    ").length
                val level = (indent / 2).coerceIn(0, 6)
                val marker = m2.groupValues[2]
                val ordered = marker.first().isDigit()
                var body = m2.groupValues[3]
                var task: Boolean? = null
                when {
                    body.startsWith("[ ] ") || body.startsWith("[ ]\t") ->
                        { task = false; body = body.substring(4).trim() }
                    body.startsWith("[x] ") || body.startsWith("[X] ") ||
                        body.startsWith("[x]\t") || body.startsWith("[X]\t") ->
                        { task = true; body = body.substring(4).trim() }
                }
                // 更深层级重新从 1 开始
                counters.keys.filter { it > level }.forEach { counters.remove(it) }
                val n = if (ordered) {
                    marker.dropLast(1).toIntOrNull() ?: ((counters[level] ?: 0) + 1)
                } else (counters[level] ?: 0) + 1
                counters[level] = n
                items += ListItem(joinSpans(listOf(body)), level, ordered, n, task)
                i++
            }
            nodes += MdNode.ListBlock(items); continue
        }
        if (line.isBlank()) { flush(); i++; continue }
        para += line; i++
    }
    flush()
    return nodes
}

/**
 * 行内解析：手写扫描器（v1.9.43 重写）。
 *
 * 旧实现是一条大正则 `(`code`|\*\*[^*]+\*\*|~~[^~]+~~|\*[^*\n]+\*|\[..](url))`，
 * 天生只能覆盖 5 种语法。用户测试台里失效的 **删除线以外的全部**：
 *   `<ins>下划线</ins>`、`H<sub>2</sub>O`、`x<sup>2</sup>`、`==高亮==`、`$E=mc^2$`
 * 正则一条都不认，于是原样铺在正文里。
 *
 * 现在改成逐字符扫描，支持：
 *  · `` `code` ``（支持多反引号围栏）
 *  · `***粗斜体***` / `**粗体**` / `*斜体*`
 *  · `~~删除线~~`
 *  · `==高亮==`
 *  · HTML 内联子集：`<ins> <u> <b> <i> <del> <s> <sub> <sup> <mark> <code> <br>`
 *  · `$行内公式$`（渲染为 Unicode 数学排版）
 *  · `[label](http…)`
 */
fun joinSpans(lines: List<String>): List<MdSpan> {
    val text = lines.joinToString("\n")
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<MdSpan>()
    val sb = StringBuilder()
    fun flush() {
        if (sb.isNotEmpty()) {
            out += MdSpan.Text(sb.toString())
            sb.setLength(0)
        }
    }

    fun unclosed(): Nothing? = null

    var i = 0
    while (i < text.length) {
        val c = text[i]

        // ── 行内代码（支持 `` 包裹含反引号的内容）──
        if (c == '`') {
            var n = 0
            while (i + n < text.length && text[i + n] == '`') n++
            val fence = "`".repeat(n)
            val end = text.indexOf(fence, i + n)
            if (end > i) {
                flush(); out += MdSpan.Code(text.substring(i + n, end)); i = end + n; continue
            }
        }

        // ── 行内公式 $…$（前面是反斜杠则按字面处理；不跨行）──
        if (c == '$' && (i == 0 || text[i - 1] != '\\')) {
            val nxt = text.getOrNull(i + 1)
            if (nxt != null && nxt != '$' && !nxt.isWhitespace()) {
                val end = text.indexOf('$', i + 1)
                if (end > i + 1) {
                    val body = text.substring(i + 1, end)
                    if (!body.contains('\n') && body.isNotBlank()) {
                        flush(); out += MdSpan.Math(body); i = end + 1; continue
                    }
                }
            }
        }

        // ── HTML 内联标签子集（只认白名单，其余按字面输出）──
        if (c == '<') {
            val close = text.indexOf('>', i + 1)
            if (close > i && close - i <= 12) {
                val tag = text.substring(i + 1, close).trim()
                val lower = tag.lowercase()
                val name = lower.removePrefix("/").substringBefore(' ').trim()
                if (lower == "br" || lower == "br/" || lower == "br /") {
                    flush(); out += MdSpan.LineBreak; i = close + 1; continue
                }
                val known = setOf("ins", "u", "sub", "sup", "mark", "b", "i", "del", "s", "code")
                if (!lower.startsWith("/") && name in known) {
                    val endTag = "</$name>"
                    val endIdx = text.indexOf(endTag, close + 1, ignoreCase = true)
                    if (endIdx > close) {
                        val inner = text.substring(close + 1, endIdx)
                        flush()
                        out += when (name) {
                            "ins", "u" -> MdSpan.Underline(inner)
                            "sub" -> MdSpan.Sub(inner)
                            "sup" -> MdSpan.Sup(inner)
                            "mark" -> MdSpan.Mark(inner)
                            "b" -> MdSpan.Bold(inner)
                            "i" -> MdSpan.Italic(inner)
                            "del", "s" -> MdSpan.Strike(inner)
                            else -> MdSpan.Code(inner)
                        }
                        i = endIdx + endTag.length; continue
                    }
                }
            }
        }

        // ── *** 粗斜体 / ** 粗体 / * 斜体 ──
        if (c == '*') {
            if (text.startsWith("***", i)) {
                val end = text.indexOf("***", i + 3)
                if (end > i + 3) {
                    flush(); out += MdSpan.BoldItalic(text.substring(i + 3, end)); i = end + 3; continue
                }
            }
            if (text.startsWith("**", i)) {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    flush(); out += MdSpan.Bold(text.substring(i + 2, end)); i = end + 2; continue
                }
            }
            val end = text.indexOf('*', i + 1)
            if (end > i + 1) {
                val inner = text.substring(i + 1, end)
                if (!inner.contains('\n') && inner.isNotBlank()) {
                    flush(); out += MdSpan.Italic(inner); i = end + 1; continue
                }
            }
        }

        // ── ~~删除线~~ ──
        if (c == '~' && text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                flush(); out += MdSpan.Strike(text.substring(i + 2, end)); i = end + 2; continue
            }
        }

        // ── ==高亮== ──
        if (c == '=' && text.startsWith("==", i)) {
            val end = text.indexOf("==", i + 2)
            if (end > i + 2) {
                flush(); out += MdSpan.Mark(text.substring(i + 2, end)); i = end + 2; continue
            }
        }

        // ── [label](http…) 链接 ──
        if (c == '[') {
            val rb = text.indexOf(']', i + 1)
            if (rb > i && rb + 1 < text.length && text[rb + 1] == '(') {
                val rp = text.indexOf(')', rb + 2)
                if (rp > rb) {
                    val url = text.substring(rb + 2, rp).trim()
                    if (url.startsWith("http")) {
                        flush(); out += MdSpan.Link(text.substring(i + 1, rb), url); i = rp + 1; continue
                    }
                }
            }
        }

        sb.append(c); i++
    }
    flush()
    return out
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
            // 链接命中检测：偏移累计出 Link span 的字符区间。
            // ⚠️ 必须用**渲染后**的长度：公式 span 的原文 `\frac{a}{b}` 会变成 `(a)/(b)`，
            //    长度不同 → 用 inner.length 会让后面的链接命中区间整体错位。
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
            val links = remember(node.spans) {
                var off = 0
                node.spans.flatMap { s ->
                    when (s) {
                        is MdSpan.Link -> {
                            val r = off..(off + s.label.length)
                            off += s.label.length
                            listOf(r to s.url)
                        }
                        is MdSpan.Text -> { off += s.text.length; emptyList() }
                        is MdSpan.Bold -> { off += s.inner.length; emptyList() }
                        is MdSpan.Italic -> { off += s.inner.length; emptyList() }
                        is MdSpan.BoldItalic -> { off += s.inner.length; emptyList() }
                        is MdSpan.Strike -> { off += s.inner.length; emptyList() }
                        is MdSpan.Underline -> { off += s.inner.length; emptyList() }
                        is MdSpan.Sub -> { off += s.inner.length; emptyList() }
                        is MdSpan.Sup -> { off += s.inner.length; emptyList() }
                        is MdSpan.Mark -> { off += s.inner.length; emptyList() }
                        is MdSpan.Code -> { off += s.inner.length; emptyList() }
                        is MdSpan.Math -> {
                            off += MathUnicode.inline(s.tex).length; emptyList()
                        }
                        MdSpan.LineBreak -> { off += 1; emptyList() }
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
        // 列表：按 item.level 缩进；有序号按**本层**计数（旧版用全局 idx+1，嵌套项把序号顶乱）
        is MdNode.ListBlock -> Column(Modifier.padding(vertical = 3.dp)) {
            node.items.forEach { item ->
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = (item.level * 18).dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.widthIn(min = 22.dp)) {
                        when {
                            item.task != null -> Text(
                                if (item.task) "☑" else "☐", fontSize = 14.sp,
                                color = if (item.task) Ok else Ink4,
                            )
                            item.ordered -> Text(
                                "${item.number}.", fontSize = 13.sp, color = Accent,
                                fontFamily = FontFamily.Monospace,
                            )
                            item.level == 0 -> Text("•", fontSize = 14.sp, color = Accent)
                            else -> Text("◦", fontSize = 14.sp, color = Accent.copy(alpha = 0.65f))
                        }
                    }
                    Text(
                        buildAnnotated(item.spans),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.task == true) Ink4 else Color.Unspecified,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        is MdNode.Table -> TableView(node)
        is MdNode.MathBlock -> MathView(node.tex)
        is MdNode.Image -> MdImage(node)
        is MdNode.Code -> CodeBlock(node.lang, node.code)
        MdNode.Rule -> Box(
            Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
    }
}

/**
 * 表格：横向可滚动的网格 + 头行强调 + 对齐 + 斑马纹。
 *
 * 🔴 旧实现**整张表渲染成 0 宽、完全看不见**（用户测试台「四、表格（含对齐）」下面是空白）：
 *   `Row { Text(Modifier.weight(1f, false).widthIn(min = 100.dp)) }` 外层套了
 *   `horizontalScroll` —— 滚动容器给子项的约束是 `maxWidth = Infinity`，
 *   Compose 的 `weight` 在无界主轴下算出来的份额是 **0**，`widthIn(min=100)` 又被
 *   外层 weight 的 `Constraints.fixedWidth(0)` 吃住，最终每个单元格宽度 = 0 → 全表不可见。
 *   修法：不用 weight，按列内容长度预算固定列宽（clamp 84~200dp），再用横向滚动兜住宽表。
 */
@Composable
private fun TableView(t: MdNode.Table) {
    val cols = t.header.size
    if (cols == 0) return
    fun spanLen(cell: List<MdSpan>): Int = cell.sumOf { plainText(it).length }
    val widths = remember(t) {
        (0 until cols).map { c ->
            var maxLen = 0
            t.header.getOrNull(c)?.let { maxLen = maxOf(maxLen, spanLen(it)) }
            t.rows.forEach { r -> r.getOrNull(c)?.let { maxLen = maxOf(maxLen, spanLen(it)) } }
            (maxLen * 13).coerceIn(84, 200).dp
        }
    }
    fun alignOf(c: Int): Alignment = when (t.aligns.getOrNull(c) ?: 0) {
        1 -> Alignment.TopCenter
        2 -> Alignment.TopEnd
        else -> Alignment.TopStart
    }
    Column(
        Modifier.padding(vertical = 8.dp)
            .border(0.4.dp, Line, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .horizontalScroll(rememberScrollState())
    ) {
        Row(Modifier.background(Color(0xFFE4E6E9))) {
            t.header.forEachIndexed { c, cell ->
                Box(
                    Modifier.width(widths.getOrElse(c) { 100.dp })
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = alignOf(c),
                ) {
                    Text(
                        buildAnnotated(cell), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, color = Ink,
                    )
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(color = Line)
        t.rows.forEachIndexed { rIdx, row ->
            Row(
                Modifier.background(if (rIdx % 2 == 1) Paper2 else Color.Transparent)
            ) {
                row.forEachIndexed { c, cell ->
                    Box(
                        Modifier.width(widths.getOrElse(c) { 100.dp })
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        contentAlignment = alignOf(c),
                    ) {
                        Text(buildAnnotated(cell), fontSize = 12.sp, color = Ink2)
                    }
                }
            }
            if (rIdx < t.rows.size - 1) {
                androidx.compose.material3.HorizontalDivider(color = Line.copy(alpha = 0.35f))
            }
        }
    }
}

/** 取 span 的纯文本（表格列宽估算 / 标题兜底用）。 */
private fun plainText(s: MdSpan): String = when (s) {
    is MdSpan.Text -> s.text
    is MdSpan.Bold -> s.inner
    is MdSpan.Italic -> s.inner
    is MdSpan.BoldItalic -> s.inner
    is MdSpan.Strike -> s.inner
    is MdSpan.Underline -> s.inner
    is MdSpan.Sub -> s.inner
    is MdSpan.Sup -> s.inner
    is MdSpan.Mark -> s.inner
    is MdSpan.Code -> s.inner
    is MdSpan.Math -> s.tex
    is MdSpan.Link -> s.label
    MdSpan.LineBreak -> " "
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
                conn.setRequestProperty("User-Agent", SeltranUa.value)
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
    val isDataBlob = lang.lowercase() in setOf(
        "a2ui", "ui-card", "ui_card", "card", "cards",
        "aip", "aip-doc", "aip_doc", "visual-card", "visual_card", "vcard",
        "visual-ask", "visual_ask", "vask",
        "visual-popup", "visual_popup", "vpopup",
    )

    Column(
        Modifier.padding(vertical = 6.dp).background(CodeBg, RoundedCornerShape(12.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().background(CodeHead, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(lang.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Ink3)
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
                color = if (copied) Ok else Ink3,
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
            HtmlPreview(html, Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
        }
        if (!isMermaid || mermaidAsCode) {
            // 🔴 崩溃根治（与 ActivityStream.MonoBlock 同源，见 TextSafety.kt）：
            //   非 dataBlob 分支带 `horizontalScroll` → 子项 maxWidth = Infinity，而单行超长
            //   代码（minified / base64 / 压缩 JSON）会让 Text 固有宽度冲到几十万像素，
            //   超过 Compose Constraints 的 16383px 上限 → IllegalArgumentException。
            //   修法：超长行按安全字符数硬切分段、每段 softWrap=false 单独排版；
            //   dataBlob 分支本来就自动换行 + 有界宽度，保持原样。
            val codeSegments = if (isDataBlob) null else rememberSafeTextSegments(code, fontSizeSp = 12f)
            Box(
                Modifier
                    // heightIn 必须在 verticalScroll 之前：先收住高度，滚动组件才不会拿到无限约束（否则必崩）
                    .heightIn(
                        max = when {
                            expanded -> 4000.dp
                            // a2ui / ui-card / cards 的 JSON 常常是**一整行**：自动换行后
                            // 会撑出七八百 dp 的深色墙（用户截图里那块"空白"就是它）。
                            isDataBlob -> 200.dp
                            isLong -> 170.dp
                            else -> 4000.dp
                        }
                    )
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth()
                    .then(
                        if (isDataBlob) Modifier
                        else Modifier.horizontalScroll(rememberScrollState())
                    )
            ) {
                if (codeSegments == null) {
                    Text(
                        code,
                        fontFamily = monoSafe(code),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = CodeFg,
                        modifier = Modifier.padding(14.dp),
                    )
                } else {
                    Column(Modifier.padding(14.dp)) {
                        codeSegments.forEach { seg ->
                            Text(
                                seg,
                                fontFamily = monoSafe(code),
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                color = CodeFg,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
            if (isDataBlob) {
                Text(
                    "（上面是未解析成功的界面协议原文：JSON 不完整时按原文显示，不会丢内容）",
                    fontSize = 10.sp, color = Ink3,
                    modifier = Modifier.padding(start = 14.dp, bottom = 10.dp, end = 14.dp),
                )
            }
            if (isLong) {
                Box(Modifier.fillMaxWidth().background(CodeHead, RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)).clickable { expanded = !expanded }.padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center) {
                    Text(if (expanded) "收起 ▲" else "展开全部 ▼", fontSize = 11.sp, color = Ink3)
                }
            }
        }
        // JS/TS/Node/SQL 运行结果面板
        runState?.let { r ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp).background(CodeHead, RoundedCornerShape(8.dp))) {
                Text(
                    if (r.output.isBlank()) "(无输出)" else r.output,
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp,
                    color = if (r.isError) Err else Ok,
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
            com.seltran.ui.theme.DialogWindowTheme()
            Box(
                Modifier.fillMaxSize().background(Paper).frostGrain(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(Modifier.fillMaxSize().padding(vertical = 40.dp, horizontal = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("HTML 预览", color = Ink2, fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "关闭 ✕",
                            fontSize = 12.sp, color = Ink2,
                            modifier = Modifier.chip().clickable { fullscreen = false }
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))) {
                        HtmlPreview(code, Modifier.fillMaxSize(), autoHeight = false)
                    }
                }
            }
        }
    }
}

/**
 * HTML 渲染预览。
 *
 * 🔴 用户截图里 HTML 围栏是**一整块纯白**（15 张图里第 12 张），两个原因叠在一起：
 *  ① 旧实现写缓存文件再 `loadUrl("file://…")` —— targetSdk 30+ 起 WebView 对
 *     file:// 主文档有严格限制，很多 ROM 直接给空白页；
 *  ② `setBackgroundColor(WHITE)` 把 WebView 刷成白底，所以"加载失败"看起来就是一块白。
 * 修法：`loadDataWithBaseURL` 直接喂字符串（等于 https 源，相对路径与 CDN 都正常）、
 * 透明背景、并把片段的 `<div>` 自动包成完整文档。高度由页面回报，卡片不会留白。
 */
@Composable
private fun HtmlPreview(code: String, modifier: Modifier = Modifier, autoHeight: Boolean = true) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    var hPx by remember(code) { mutableIntStateOf(220) }
    val doc = remember(code) { wrapHtmlDoc(code) }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            android.webkit.WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true          // localStorage/sessionStorage（SDK 常用）
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                settings.mediaPlaybackRequiresUserGesture = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onReceivedTitle(view: android.webkit.WebView?, title: String?) {
                        val t = title?.trim().orEmpty().removePrefix("H")
                        t.toIntOrNull()?.let { px -> view?.post { if (px > hPx) hPx = px } }
                    }
                }
                tag = doc.hashCode()
                loadDataWithBaseURL("https://cy.local/", doc, "text/html", "utf-8", null)
            }
        },
        update = { wv ->
            if (wv.tag != doc.hashCode()) {
                wv.tag = doc.hashCode()
                wv.loadDataWithBaseURL("https://cy.local/", doc, "text/html", "utf-8", null)
            }
        },
        modifier = if (autoHeight) {
            modifier.height(with(density) { hPx.coerceIn(72, 640).toDp() })
        } else modifier,
    )
}

/** 把 HTML 片段补成完整文档，并在末尾插高度回报脚本。 */
private fun wrapHtmlDoc(code: String): String {
    val body = if (code.contains("<html", ignoreCase = true) || code.trimStart().startsWith("<!doctype", ignoreCase = true)) {
        code
    } else {
        """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;padding:8px;background:transparent;
font-family:-apple-system,"PingFang SC",sans-serif;color:#2E2A22;word-wrap:break-word}</style>
</head><body>$code</body></html>"""
    }
    val probe = """
<script>
(function(){
  function report(){
    try {
      var h = Math.max(document.body ? document.body.scrollHeight : 0,
                       document.documentElement ? document.documentElement.scrollHeight : 0);
      if (h > 0) document.title = 'H' + Math.ceil(h + 6);
    } catch(e) {}
  }
  window.addEventListener('load', report);
  setTimeout(report, 250); setTimeout(report, 700); setTimeout(report, 1500); setTimeout(report, 2600);
})();
</script>"""
    return if (body.contains("</body>", ignoreCase = true)) {
        body.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), probe + "</body>")
    } else body + probe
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
    val ctx = com.seltran.SeltranApp.instance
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
    Modifier.background(Color(0xFFF2F3F5), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
)

@Composable
fun buildAnnotated(spans: List<MdSpan>): AnnotatedString {
    return androidx.compose.ui.text.buildAnnotatedString {
        spans.forEach { s ->
            when (s) {
                is MdSpan.Text -> append(s.text)
                is MdSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.inner) }
                is MdSpan.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.inner) }
                is MdSpan.BoldItalic -> withStyle(
                    SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                ) { append(s.inner) }
                is MdSpan.Strike -> withStyle(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
                    color = Ink4)) { append(s.inner) }
                // <ins> / <u>
                is MdSpan.Underline -> withStyle(
                    SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                ) { append(s.inner) }
                // H<sub>2</sub>O —— Compose 的 BaselineShift 不自动缩字号，手动 0.72 倍
                is MdSpan.Sub -> withStyle(
                    SpanStyle(
                        baselineShift = androidx.compose.ui.text.style.BaselineShift.Subscript,
                        fontSize = 10.sp,
                    )
                ) { append(s.inner) }
                is MdSpan.Sup -> withStyle(
                    SpanStyle(
                        baselineShift = androidx.compose.ui.text.style.BaselineShift.Superscript,
                        fontSize = 10.sp,
                    )
                ) { append(s.inner) }
                // ==高亮== / <mark>
                is MdSpan.Mark -> withStyle(
                    SpanStyle(background = Paper2)
                ) { append(s.inner) }
                is MdSpan.Code -> withStyle(androidx.compose.ui.text.SpanStyle(
                    fontFamily = monoSafe(s.inner),
                    fontSize = 13.sp,
                    background = Paper3,
                    color = AccentInk
                )) { append(s.inner) }
                // $行内公式$：LaTeX 子集 → Unicode，斜体衬线呈现，永不换行
                is MdSpan.Math -> withStyle(
                    SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)
                ) { append(com.seltran.ui.components.MathUnicode.inline(s.tex)) }
                is MdSpan.Link -> withStyle(androidx.compose.ui.text.SpanStyle(
                    color = AccentInk,
                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                )) { append(s.label) }
                MdSpan.LineBreak -> append("\n")
            }
        }
    }
}


/** Android 等宽字体不含 CJK 字形；文本含 CJK 时用内置 CJK 字体（FontCJK），
/**
 *  纯 ASCII 才用 Monospace。 */
 */
fun monoSafe(text: String) =
    if (text.any { it.code in 0x2E80..0x9FFF || it.code in 0xF900..0xFAFF || it.code in 0xFF00..0xFFEF })
        com.seltran.ui.theme.FontCJK else FontFamily.Monospace


/* ==================== Mermaid 图表渲染（WebView + mermaid.js CDN） ==================== */

/** HTML 文本转义（把源码塞进 `<script type="text/plain">` 时必须做）。 */
private fun htmlEscape(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * Mermaid 图表：WebView + mermaid.js（CDN）。
 *
 * ## 为什么之前「每张图都是炸弹」（用户 15 张截图里两张都是 Syntax error）
 *
 * v1.9.41 修掉了 `startOnLoad:true` 造成的空 div 扫描，但用户实测**仍然是炸弹**，
 * 说明问题不在初始化，而在**源码本身传到 JS 时已经被破坏**：
 * 旧做法 `var src = ${JSONObject.quote(code)};` 依赖一条很脆的链子：
 * Kotlin 字符串 → JSON 转义（\n、引号、中文）→ 塞进 HTML 的 <script> → JS 再解转义。
 * 任何一层不一致（反斜杠被多加一层、换行被折成空格），mermaid 拿到的就是被压平的
 * 单行源码，于是报 `Parse error on line N ... got '1'` 这种鬼话。
 *
 * 现在彻底不拼 JS 字符串字面量：源码放进 `<script type="text/plain" id="src">`
 * （只做 HTML 实体转义），JS 侧用 `textContent` 读原文。零转义链，字节原样。
 *
 * 另外加两道保险：
 *  ① mermaid 升到 11.x（对中文标签、`-->|标签|` 更宽容）；
 *  ② 首次 parse 失败时对裸标签自动加引号（`A[输入]` → `A["输入"]`、
 *     `-->|真|` → `-->|"真"|`）再试一次 —— 这是中文标签最常见的失败原因。
 */
@Composable
private fun MermaidView(code: String, modifier: Modifier = Modifier) {
    val failed = remember(code) { mutableStateOf(false) }
    val reload = remember(code) { mutableStateOf(0) }
    if (failed.value) {
        Column(modifier.padding(8.dp)) {
            Text("图表没渲染出来（mermaid.js CDN 不可达或被墙）", fontSize = 11.sp, color = Err)
            Spacer(Modifier.height(4.dp))
            Text(
                "重试", fontSize = 12.sp, color = Ok,
                modifier = Modifier.clickable { failed.value = false; reload.value++ },
            )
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
                    override fun onReceivedError(
                        view: android.webkit.WebView?,
                        req: android.webkit.WebResourceRequest?,
                        e: android.webkit.WebResourceError?,
                    ) {
                        if (req?.isForMainFrame == true) failed.value = true
                    }
                }
                loadDataWithBaseURL(null, mermaidHtml(code), "text/html", "utf-8", null)
            }
        },
        update = { wv ->
            if (reload.value > 0) wv.loadDataWithBaseURL(null, mermaidHtml(code), "text/html", "utf-8", null)
        },
        modifier = modifier,
    )
}

private fun mermaidHtml(code: String): String =
    """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;padding:0;background:transparent}
#m{display:flex;justify-content:center;align-items:flex-start;padding:6px 2px;overflow-x:auto}
#m svg{max-width:100%;height:auto}
#err{color:#c0553f;font:12px -apple-system,sans-serif;padding:10px;line-height:1.55;white-space:pre-wrap;word-break:break-all}</style>
<script src="https://cdn.jsdelivr.net/npm/mermaid@11.4.1/dist/mermaid.min.js"></script>
</head><body><div id="m"></div>
<script type="text/plain" id="src">${htmlEscape(code)}</script>
<script>
var out = document.getElementById('m');
function esc(s){ return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;'); }
function showErr(msg, src){
  out.innerHTML = '<div id="err">图表语法错误：' + esc(msg).slice(0,400) +
    '</div><pre id="err" style="max-height:120px;overflow:auto">' + esc(src) + '</pre>';
}
// 裸标签自动加引号：A[输入] -> A["输入"]；-->|真| -> -->|"真"|
function autoFix(s){
  var t = s;
  t = t.replace(/([A-Za-z0-9_]+)\[([^"\]\n]+)\]/g, function(m,a,b){ return a + '["' + b + '"]'; });
  t = t.replace(/([A-Za-z0-9_]+)\{([^"\}\n]+)\}/g, function(m,a,b){ return a + '{"' + b + '"}'; });
  t = t.replace(/\|([^|"\n]+)\|/g, function(m,a){ return '|"' + a.replace(/"/g,'') + '"|'; });
  return t;
}
var raw = (document.getElementById('src') || {}).textContent || '';
raw = raw.trim();
function once(src){
  out.innerHTML = '';
  return mermaid.render('cy' + Math.floor(Math.random()*1e9), src);
}
function go(){
  try {
    mermaid.initialize({ startOnLoad:false, theme:'neutral', securityLevel:'loose',
      fontFamily:'-apple-system,"PingFang SC",sans-serif',
      flowchart:{ htmlLabels:false, useMaxWidth:true, curve:'basis' },
      sequence:{ useMaxWidth:true } });
    once(raw).then(function(r){
      out.innerHTML = r.svg;
    }).catch(function(e1){
      var fixed = autoFix(raw);
      if (fixed !== raw) {
        once(fixed).then(function(r){ out.innerHTML = r.svg; })
          .catch(function(e2){ showErr((e2 && e2.message) || String(e2), fixed); });
      } else {
        showErr((e1 && e1.message) || String(e1), raw);
      }
    });
  } catch (e) {
    showErr((e && e.message) || String(e), raw);
  }
}
if (window.mermaid) { go(); }
else {
  var tries = 0;
  var iv = setInterval(function(){
    if (window.mermaid) { clearInterval(iv); go(); }
    else if (++tries > 60) { clearInterval(iv); showErr('mermaid.js 加载失败（CDN 不可达）', raw); }
  }, 250);
}
</script></body></html>"""

/**
 * 块级公式：KaTeX（CDN）+ WebView，高度由页面回报。
 *
 * 行内公式不走这里（见 [MathUnicode]）：一条消息十几个行内公式，每个都建 WebView
 * 会让列表滚动卡死。块级公式需要真正的分式/矩阵排版，KaTeX 是唯一能打的方案。
 *
 * 高度回传用 `document.title = 像素高` + `WebChromeClient.onReceivedTitle`：
 * 不使用 `addJavascriptInterface`（release 混淆会改掉方法名，导致回调静默失效）。
 */
@Composable
private fun MathView(tex: String) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    var hPx by remember(tex) { mutableIntStateOf(96) }
    var katexDead by remember(tex) { mutableStateOf(false) }
    if (katexDead) {
        // KaTeX 拉不到 → Unicode 压平（至少看得懂结构，不留空白）
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).padding(10.dp)
        ) {
            Text(
                MathUnicode.blockFallback(tex),
                fontFamily = FontFamily.Serif, fontSize = 13.sp, color = Ink2,
                lineHeight = 20.sp,
            )
            Text(
                "（KaTeX 不可达，上面是 Unicode 近似排版）",
                fontSize = 9.sp, color = Ink4, modifier = Modifier.padding(top = 4.dp),
            )
        }
        return
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            android.webkit.WebView(c).apply {
                settings.javaScriptEnabled = true
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onReceivedTitle(view: android.webkit.WebView?, title: String?) {
                        val t = title?.trim().orEmpty()
                        if (t == "DEAD") { katexDead = true; return }
                        t.toIntOrNull()?.let { px ->
                            view?.post { if (px > hPx) hPx = px }
                        }
                    }
                }
                loadDataWithBaseURL(null, mathHtml(tex), "text/html", "utf-8", null)
            }
        },
        modifier = Modifier.fillMaxWidth()
            .height(with(density) { hPx.coerceIn(56, 640).toDp() }),
    )
}

private fun mathHtml(tex: String): String =
    """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="https://cdn.jsdelivr.net/npm/katex@0.16.9/dist/katex.min.css">
<script src="https://cdn.jsdelivr.net/npm/katex@0.16.9/dist/katex.min.js"></script>
<style>html,body{margin:0;padding:0;background:transparent;overflow:hidden}
#m{padding:6px 2px;overflow-x:auto;overflow-y:hidden;color:#2E2A22;-webkit-overflow-scrolling:touch}
.katex{font-size:1.04em}
#err{color:#c0553f;font:11px sans-serif;padding:8px;white-space:pre-wrap}</style>
</head><body><div id="m"></div>
<script type="text/plain" id="tex">${htmlEscape(tex)}</script>
<script>
var el = document.getElementById('m');
function report(){
  try {
    var h = Math.ceil(el.getBoundingClientRect().height) + 14;
    document.title = String(h);
  } catch(e) { document.title = '96'; }
}
var src = ((document.getElementById('tex') || {}).textContent || '').trim();
function go(){
  try {
    katex.render(src, el, { displayMode:true, throwOnError:false, strict:false, output:'html' });
  } catch(e) {
    el.innerHTML = '<div id="err">公式语法错误：' + ((e && e.message) || String(e)) + '</div>';
  }
  report(); setTimeout(report, 120); setTimeout(report, 450); setTimeout(report, 1200);
}
if (window.katex) { go(); }
else {
  var t = 0;
  var iv = setInterval(function(){
    if (window.katex) { clearInterval(iv); go(); }
    else if (++t > 40) { clearInterval(iv); document.title = 'DEAD'; }
  }, 250);
}
</script></body></html>"""
