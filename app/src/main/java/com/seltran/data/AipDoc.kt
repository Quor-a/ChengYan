package com.seltran.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * AIP（AI Presentation Protocol）v1 —— Seltran 的**文档排版**协议层。
 * 只共享"信封 + 块"这一层的**线上格式**（这样模型写出来的东西两端都认）
 * 排版与渲染全部按 Seltran 重做（见 `ui/components/AipDocView.kt`）：
 * 纸面、墨色、发丝线、无卡片阴影，标题层级用字号与留白区分，而不是靠色块。
 * 信封：
 * ```json
 * {"v":1,"kind":"doc","meta":{"title":"…","subtitle":"…","author":"…"},
 *  "theme":{"accent":"#4F6BFF"},"blocks":[{...}, {...}]}
 * ```
 * 块类型（一律容错；不认识的类型降级成一段原文，**绝不空白**）：
 *  heading{level,text} · paragraph{text} · list{ordered,items[]} · table{headers[],rows[][]}
 *  code{lang,code} · quote{text,cite} · callout{tone,title,text} · divider
 *  image{ref,caption,ratio} · chart{chartType,title,labels[],series[{name,values[]}]}
 *  steps{items[]} · timeline{items[{time,title,text}]} · section{level,title} · html{html}
 * 容错三层（缺一不可，模型输出经常不干净）：
 *  1. 字符串里的裸换行/制表符 → 先转义再解析（code 块几乎必踩）；
 *  2. 围栏里先写了一句"以下是文档" → 抽出第一个括号平衡的 JSON 段；
 *  3. 流式截断 → 找到 blocks 里最后一个完整块边界，补齐后缀再解析（部分内容也能排出来）。
 */
object AipDoc {

    sealed interface Block {
        data class Heading(val level: Int, val text: String) : Block
        data class Paragraph(val text: String) : Block
        data class ListB(val ordered: Boolean, val items: kotlin.collections.List<String>) : Block
        data class Table(val headers: kotlin.collections.List<String>, val rows: kotlin.collections.List<kotlin.collections.List<String>>) : Block
        data class Code(val lang: String, val code: String) : Block
        data class Quote(val text: String, val cite: String) : Block
        data class Callout(val tone: String, val title: String, val text: String) : Block
        data object Divider : Block
        data class Image(val ref: String, val caption: String, val ratio: String) : Block
        data class Chart(
            val chartType: String,
            val title: String,
            val labels: kotlin.collections.List<String>,
            val series: kotlin.collections.List<Serie>,
        ) : Block {
            data class Serie(val name: String, val values: kotlin.collections.List<Double>)
        }
        data class Steps(val items: kotlin.collections.List<String>) : Block
        data class Timeline(val items: kotlin.collections.List<Item>) : Block {
            data class Item(val time: String, val title: String, val text: String)
        }
        data class Section(val level: Int, val title: String) : Block
        data class Html(val html: String) : Block
        /** 未知/畸形块：按原文段落渲染，保住内容。 */
        data class Fallback(val type: String, val text: String) : Block
    }

    data class Doc(
        val version: Int,
        val kind: String,
        val title: String,
        val subtitle: String,
        val author: String,
        val accent: String,
        val blocks: kotlin.collections.List<Block>,
        val raw: String,
    ) {
        /** 有没有值得排一次版的内容（全是 Fallback 就按普通正文处理）。 */
        val rich: Boolean get() = blocks.any { it !is Block.Fallback }
    }

    private val BLOCK =
        Regex("```(?:aip|aip-doc|aip_doc)(?![\\w-])[^\\S\\n]*\\n?([\\s\\S]*?)```")

    /**
     * 正文 → (剩下的正文, AIP 文档列表)。
     * 解析不出来的围栏**原样留在正文**（由 Markdown 当代码块显示），不会吞内容。
     */
    fun parseFences(text: String): Pair<String, kotlin.collections.List<Doc>> {
        val docs = mutableListOf<Doc>()
        val kept = StringBuilder()
        var last = 0
        BLOCK.findAll(text).forEach { m ->
            val payload = m.groupValues[1].trim()
            val doc = parse(payload)
            kept.append(text, last, m.range.first)
            if (doc == null) kept.append(m.value) else docs.add(doc)
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to docs
    }

    fun parse(source: String): Doc? {
        val text = source.trim().trimStart('\uFEFF', '\u00A0')
        if (text.isEmpty()) return null
        envelope(text)?.let { return it }
        val clean = sanitizeJson(text)
        if (clean != text) envelope(clean)?.let { return it }
        extractBalanced(clean)?.let { if (it != clean) envelope(it)?.let { d -> return d } }
        lastSafeCut(clean)?.let { cut ->
            envelope(clean.substring(0, cut.first) + cut.second)?.let { return it }
        }
        return null
    }

    private fun envelope(json: String): Doc? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val blocksArr = o.optJSONArray("blocks") ?: return null
        val meta = o.optJSONObject("meta") ?: JSONObject()
        val theme = o.optJSONObject("theme") ?: JSONObject()
        val blocks = mutableListOf<Block>()
        for (i in 0 until blocksArr.length()) {
            val b = blocksArr.optJSONObject(i)
            if (b == null) {
                val s = blocksArr.optString(i)
                if (s.isNotBlank()) blocks.add(Block.Fallback("text", s))
                continue
            }
            blocks.add(parseBlock(b))
        }
        if (blocks.isEmpty()) return null
        return Doc(
            version = o.optInt("v", 1),
            kind = o.optString("kind").ifBlank { "doc" },
            title = o.optString("title").ifBlank { meta.optString("title") },
            subtitle = o.optString("subtitle").ifBlank { meta.optString("subtitle") },
            author = o.optString("author").ifBlank { meta.optString("author") },
            accent = o.optString("accent").ifBlank { theme.optString("accent") },
            blocks = blocks,
            raw = json,
        )
    }

    private fun parseBlock(b: JSONObject): Block {
        val type = b.optString("type").ifBlank { b.optString("t") }.lowercase()
        return when (type) {
            "heading", "title", "h" -> Block.Heading(
                b.optInt("level", b.optInt("l", 1)).coerceIn(1, 4),
                b.str("text", "content", "title"),
            )
            "section", "chapter" -> Block.Section(
                b.optInt("level", 1).coerceIn(1, 3),
                b.str("title", "text"),
            )
            "paragraph", "p", "text" -> Block.Paragraph(b.str("text", "content", "body"))
            "list", "ul", "ol", "bullet" -> Block.ListB(
                ordered = b.optBoolean("ordered", type == "ol"),
                items = b.strList("items", "list", "content"),
            )
            "table" -> {
                val headers = b.strList("headers", "head", "columns")
                val rows = mutableListOf<kotlin.collections.List<String>>()
                b.optJSONArray("rows")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val row = arr.optJSONArray(i)
                        if (row != null) {
                            rows.add((0 until row.length()).map { row.optString(it) })
                        } else {
                            rows.add(listOf(arr.optString(i)))
                        }
                    }
                }
                if (headers.isEmpty() && rows.isEmpty()) Block.Fallback(type, b.toString())
                else Block.Table(headers, rows)
            }
            "code", "pre", "snippet" -> Block.Code(
                b.optString("lang").ifBlank { b.optString("language") },
                b.str("code", "text", "content"),
            )
            "quote", "blockquote" -> Block.Quote(b.str("text", "content"), b.optString("cite").ifBlank { b.optString("author") })
            "callout", "note", "tip", "warning", "warn" -> Block.Callout(
                tone = b.optString("tone").ifBlank { if (type == "warning" || type == "warn") "warn" else "info" },
                title = b.optString("title"),
                text = b.str("text", "content", "body"),
            )
            "divider", "hr", "line" -> Block.Divider
            "image", "img", "figure" -> Block.Image(
                ref = b.str("ref", "url", "src"),
                caption = b.str("caption", "alt"),
                ratio = b.optString("ratio"),
            )
            "chart", "graph" -> {
                val labels = b.strList("labels")
                val series = mutableListOf<Block.Chart.Serie>()
                b.optJSONArray("series")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        val vals = mutableListOf<Double>()
                        s.optJSONArray("values")?.let { v ->
                            for (j in 0 until v.length()) vals.add(v.optDouble(j))
                        }
                        s.optJSONArray("data")?.let { v ->
                            if (vals.isEmpty()) for (j in 0 until v.length()) vals.add(v.optDouble(j))
                        }
                        series.add(Block.Chart.Serie(s.optString("name").ifBlank { "系列${i + 1}" }, vals))
                    }
                }
                if (series.isEmpty()) Block.Fallback(type, b.toString())
                else Block.Chart(
                    chartType = b.optString("chartType").ifBlank { b.optString("chart_type") }.ifBlank { "bar" },
                    title = b.optString("title"),
                    labels = labels,
                    series = series,
                )
            }
            "steps", "stepper" -> Block.Steps(b.strList("items", "steps"))
            "timeline" -> {
                val items = mutableListOf<Block.Timeline.Item>()
                b.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val it0 = arr.optJSONObject(i)
                        if (it0 != null) {
                            items.add(
                                Block.Timeline.Item(
                                    it0.str("time", "date", "at"),
                                    it0.str("title", "name"),
                                    it0.str("text", "desc", "content"),
                                ),
                            )
                        } else {
                            val s = arr.optString(i)
                            if (s.isNotBlank()) items.add(Block.Timeline.Item("", s, ""))
                        }
                    }
                }
                if (items.isEmpty()) Block.Fallback(type, b.toString()) else Block.Timeline(items)
            }
            "html", "web", "embed" -> {
                val html = b.str("html", "code", "content").ifBlank {
                    b.optJSONObject("data")?.str("html", "code") ?: ""
                }
                if (html.isBlank()) Block.Fallback(type, b.toString()) else Block.Html(html)
            }
            else -> {
                // 未知类型：把能看的文字挑出来，实在没有就原文
                val txt = b.str("text", "content", "title", "body")
                Block.Fallback(type.ifBlank { "unknown" }, txt.ifBlank { b.toString() })
            }
        }
    }

    private fun JSONObject.str(vararg keys: String): String {
        keys.forEach { k -> optString(k).takeIf { it.isNotBlank() }?.let { return it } }
        return ""
    }

    private fun JSONObject.strList(vararg keys: String): kotlin.collections.List<String> {
        keys.forEach { k ->
            val arr = optJSONArray(k) ?: return@forEach
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                if (o != null) {
                    out.add(o.str("text", "label", "title", "content", "value"))
                } else {
                    val s = arr.optString(i)
                    if (s.isNotBlank()) out.add(s)
                }
            }
            if (out.isNotEmpty()) return out
        }
        // 也接受以换行分隔的字符串
        keys.forEach { k ->
            val s = optString(k)
            if (s.isNotBlank()) return s.lines().map { it.trim() }.filter { it.isNotBlank() }
        }
        return emptyList()
    }

    /** 转义字符串字面量内的裸控制字符（code / 多行 paragraph 必踩）。 */
    internal fun sanitizeJson(json: String): String {
        val sb = StringBuilder(json.length + 32)
        var inStr = false
        var esc = false
        for (c in json) {
            if (inStr) {
                if (esc) {
                    sb.append(c); esc = false
                } else when (c) {
                    '\\' -> { sb.append(c); esc = true }
                    '"' -> { sb.append(c); inStr = false }
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
            } else {
                if (c == '"') { sb.append(c); inStr = true } else sb.append(c)
            }
        }
        return sb.toString()
    }

    /** 抽出文本里第一个括号平衡的 JSON 段。 */
    internal fun extractBalanced(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    /** 流式截断修复：找 blocks 里最后一个完整块的结尾，补 `]}`。 */
    internal fun lastSafeCut(text: String): Pair<Int, String>? {
        val bStart = text.indexOf("\"blocks\"")
        if (bStart < 0) return null
        val arrStart = text.indexOf('[', bStart)
        if (arrStart < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        var lastEnd = -1
        for (i in arrStart until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> depth++
                '}' -> {
                    depth--
                    if (depth == 1) lastEnd = i
                }
                ']' -> {
                    if (depth == 1) return i to "}"
                    depth--
                }
            }
        }
        return if (lastEnd > 0) lastEnd + 1 to "]}" else null
    }
}
