package com.seltran.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * UI 组件卡片协议 —— 模型在回复里输出围栏块，客户端解析成富卡片渲染，JSON 不再裸露。
 *
 * 支持围栏（等价）：
 * ```ui-card / ```card / ```cards
 * 载体：单个 JSON 对象 或 JSON 数组（数组逐张渲染）。
 *
 * ## 设计原则（v1.9.73 重写）
 * 名册里有 102 种组件名，逐种手写一套原生 Compose 布局不现实，但**丢内容、留空白卡**更不可接受。
 * 所以这里做三件事：
 *  1. **字段词表优先**：每种组件真正携带数据的字段名（`options` / `checked` / `remaining` /
 *     `points` / `links` / `quadrants` …）都在 [parseOne] 里显式认领，不靠猜；
 *  2. **有画面的给原生相**：开关、滑块、评分、分段、仪表盘、热力图、标签页、看板、公式、
 *     HTML 预览、色板、二维码等都有专属 [Kind] 与专属渲染；
 *  3. **没画面的走通用卡**：结构上通用的部分（表格 / 数值 / 条目 / 键值 / 柱图 / 按钮）
 *     由 [genericCard] 统一抽出，保证「有什么画什么」，并且**绝不会渲染出一张空卡**。
 */
object UiCardParser {

    // 围栏后既允许换行也允许直接跟 JSON（模型常写 ```ui-card{"type"...}），
    // 旧正则强制要求 \n，同行写法会让整块 JSON 裸在正文里。
    //
    // 🔴 v1.9.43 关键修复：原 alternation 是 `ui-card|card|cards` —— **`card` 排在前**，
    //    于是 ```` ```cards ```` 先被 `card` 吃掉，残留的 `s` 落进捕获组，
    //    payload 变成 `"s\n[{...}]"` → `JSONArray(...)` 必然抛异常 → 返回空 →
    //    整块原样保留成代码块。用户测试台「八、cards · 数组多卡」显示原文就是这个。
    //    修法：长的分支排前面 + 加 `(?![\w-])` 边界，杜绝前缀误匹配。
    private val BLOCK = Regex("```(?:ui-card|ui_card|cards|card)(?![\\w-])[^\\S\\n]*\\n?([\\s\\S]*?)```")

    /** 卡片类型。 */
    enum class Kind {
        // ── 基础文本类 ──
        NOTE, LIST, KV, QUOTE, CODE, STAT, ACTION, TIMELINE, METRIC,
        // ── 图表 / 数据类 ──
        CHART, TABLE, PROGRESS, GAUGE, HEATMAP,
        // ── 图组 / 步骤 ──
        IMAGES, STEPS,
        // ── 交互控件（开关 / 滑块 / 评分 / 分段 / 搜索 / 计数 / 秒表 / 表单）──
        WIDGET,
        // ── 分区（标签页 / 折叠 / 分组列表）与看板 ──
        SECTIONS, KANBAN,
        // ── 富内容（HTML 预览 / 公式 / 二维码 / 色板）──
        HTML, MATH, QR, COLORS,
        // ── 无内容但有形体 ──
        DIVIDER, SPACER,
        BUTTON_GROUP, SKELETON,
        /** 名册里认得出、但没有原生长相的组件：按通用卡兜底渲染，不丢内容、不裸 JSON。 */
        GENERIC,
    }

    /** 列表 / 时间线 / 通用卡条目。 */
    data class Item(val title: String, val desc: String = "", val value: String = "")

    data class Btn(val label: String, val action: String)

    data class SeriesItem(val label: String, val value: Double)

    /** 分区（标签页 / 折叠面板 / 分组列表 / 看板列）通用结构。 */
    data class Section(
        val title: String = "",
        val content: String = "",
        val items: List<Item> = emptyList(),
    )

    data class Card(
        val kind: Kind,
        val title: String = "",
        val body: String = "",
        val items: List<String> = emptyList(),
        val itemsDetailed: List<Item> = emptyList(),
        val kv: Map<String, String> = emptyMap(),
        val tone: String = "",
        val actions: List<String> = emptyList(),
        val author: String = "",
        val value: String = "",
        val unit: String = "",
        /** 说明文字（progress / widget / metric 的左侧小字）。 */
        val label: String = "",
        val buttons: List<Btn> = emptyList(),
        val rows: Int = 3,
        val series: List<SeriesItem> = emptyList(),
        /** 真表格（与 kv 的区别：kv 是两列，table 是任意列）。 */
        val headers: List<String> = emptyList(),
        val tableRows: List<List<String>> = emptyList(),
        /** progress：当前值 / 上限。 */
        val progress: Double = 0.0,
        val progressMax: Double = 100.0,
        /** chart：bar | line | pie | donut。 */
        val chartType: String = "bar",
        /** 多系列（{name, values:[…]}）：折线用。 */
        val multiSeries: List<Pair<String, List<Double>>> = emptyList(),

        // ── WIDGET ──
        /** button / toggle / slider / counter / rating / segmented / chips / searchbox / stopwatch / form / checklist */
        val widget: String = "",
        val widgetOptions: List<String> = emptyList(),
        val widgetSelected: List<String> = emptyList(),
        val widgetValue: String = "",
        val widgetMin: Double = 0.0,
        val widgetMax: Double = 100.0,
        val widgetStep: Double = 1.0,
        val widgetOn: Boolean = false,
        val widgetPlaceholder: String = "",
        /** checklist / todo：与 [widgetOptions] 等长的勾选状态。 */
        val doneFlags: List<Boolean> = emptyList(),
        /** form：字段占位提示（与 itemsDetailed 等长）。 */
        val fieldPlaceholders: List<String> = emptyList(),

        // ── SECTIONS / KANBAN ──
        val sections: List<Section> = emptyList(),
        /** tabs | accordion | grid | kanban */
        val mode: String = "",

        // ── HEATMAP ──
        val gridRows: List<GridRow> = emptyList(),

        // ── COLORS ──
        val colors: List<Pair<String, String>> = emptyList(),

        // ── HTML / MATH / QR ──
        val html: String = "",
        val latex: String = "",

        /** GENERIC 卡记录原始 type，界面上标一行小字说明它被降级了。 */
        val genericType: String = "",
        val raw: String = "",
    )

    /** 热力图行数据。 */
    data class GridRow(val cells: List<Double>)

    /**
     * 一段文本 → (纯文本, 卡片列表)：卡片围栏从文本里摘除，避免重复显示 JSON。
     *
     * 🔴 空白洞修复（v1.9.39）：旧实现无论围栏里的 JSON 解析成功与否都 `replace(text, "")`
     * 整块删掉。模型一旦给出畸形 JSON（截断 / 尾逗号 / 单引号 / 流式未写完），
     * 结果就是「卡片没渲染 + 原文也没了」—— 用户看到的就是气泡里一片空白。
     * 现在逐块判断：解析出卡片才摘除；解析不出来就把围栏原样留在正文里
     * （随后 Markdown 会把它当普通代码块渲染，用户与模型都能看到真实内容）。
     */
    fun parse(text: String): Pair<String, List<Card>> {
        val cards = mutableListOf<Card>()
        val kept = StringBuilder()
        var last = 0
        BLOCK.findAll(text).forEach { m ->
            val payload = m.groupValues[1].trim()
            val parsed = parsePayload(payload)
            kept.append(text, last, m.range.first)
            if (parsed.isEmpty()) {
                kept.append(m.value)
            } else {
                cards.addAll(parsed)
            }
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to cards
    }

    /** 载体解析：数组 → 多卡；对象 → 单卡；坏 JSON 返回空（围栏原文保留给 Markdown）。 */
    private fun parsePayload(json: String): List<Card> = runCatching {
        val t = json.trim()
        if (t.startsWith("[")) {
            val arr = JSONArray(t)
            (0 until arr.length()).mapNotNull { i -> parseOne(arr.optJSONObject(i) ?: return@mapNotNull null) }
        } else {
            listOfNotNull(parseOne(JSONObject(t)))
        }
    }.getOrDefault(emptyList())

    // ══════════════════════════════════════════════════════════════════════
    // 字段读取小工具
    // ══════════════════════════════════════════════════════════════════════

    /** 首个非空字段：模型同义字段实在太多，逐个试比 if-else 清爽。 */
    private fun JSONObject.str(vararg keys: String): String {
        for (k in keys) {
            val v = optString(k, "")
            if (v.isNotBlank() && v != "null" && v != "{}" && v != "[]") return v
        }
        return ""
    }

    private fun JSONObject.dbl(key: String, def: Double): Double {
        val d = optDouble(key, Double.NaN)
        return if (d.isNaN()) def else d
    }

    private fun JSONObject.dblOf(vararg keys: String): Double? {
        for (k in keys) {
            val d = optDouble(k, Double.NaN)
            if (!d.isNaN()) return d
            // 有些模型把数值写成字符串 "86%"
            val s = optString(k, "")
            if (s.isNotBlank()) s.filter { it.isDigit() || it == '.' || it == '-' }.toDoubleOrNull()?.let { return it }
        }
        return null
    }

    private fun JSONObject.arr(key: String): JSONArray = optJSONArray(key) ?: JSONArray()

    private fun JSONObject.strings(vararg keys: String): List<String> {
        for (k in keys) {
            val a = optJSONArray(k) ?: continue
            val out = (0 until a.length()).mapNotNull { i ->
                when (val v = a.opt(i)) {
                    is String -> v.takeIf { it.isNotBlank() }
                    is JSONObject -> v.str("title", "label", "text", "name").takeIf { it.isNotBlank() }
                    else -> null
                }
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    private fun JSONObject.objects(vararg keys: String): List<JSONObject> {
        for (k in keys) {
            val a = optJSONArray(k) ?: continue
            val out = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    /** 对象数组 → 条目（title/label/text/name + desc/content/subtitle + value/count）。 */
    private fun itemsOf(list: List<JSONObject>): List<Item> = list.map { o ->
        Item(
            title = o.str("title", "label", "text", "name", "task", "word", "question"),
            desc = o.str("desc", "description", "content", "subtitle", "caption", "meaning", "note", "time", "date"),
            value = o.str("value", "count", "amount", "total", "score", "price"),
        )
    }

    /** 数值是否「有值」：0 也可能是真值，但拿不到就返回 null。 */
    private fun JSONObject.anyValue(): Double? = dblOf("value", "count", "amount", "total", "score", "percent")

    // ══════════════════════════════════════════════════════════════════════
    // 单卡解析
    // ══════════════════════════════════════════════════════════════════════

    private fun parseOne(el: JSONObject): Card? = runCatching {
        val norm = UiComponentCatalog.normalize(el.optString("type", ""))
        val tone = el.str("tone", "variant", "color")
        val dTitle = el.str("title", "label", "name", "header", "city", "word")
        val dBody = el.str("body", "text", "desc", "description", "content", "message", "caption", "source")
        val raw = el.toString()

        fun card(
            kind: Kind,
            title: String = dTitle,
            body: String = dBody,
            items: List<String> = emptyList(),
            itemsDetailed: List<Item> = emptyList(),
            kv: Map<String, String> = emptyMap(),
            value: String = "",
            unit: String = "",
            label: String = "",
            series: List<SeriesItem> = emptyList(),
            chartType: String = "bar",
            buttons: List<Btn> = emptyList(),
            headers: List<String> = emptyList(),
            tableRows: List<List<String>> = emptyList(),
            progress: Double = 0.0,
            progressMax: Double = 100.0,
            widget: String = "",
            widgetOptions: List<String> = emptyList(),
            widgetSelected: List<String> = emptyList(),
            widgetValue: String = "",
            widgetMin: Double = 0.0,
            widgetMax: Double = 100.0,
            widgetStep: Double = 1.0,
            widgetOn: Boolean = false,
            widgetPlaceholder: String = "",
            doneFlags: List<Boolean> = emptyList(),
            fieldPlaceholders: List<String> = emptyList(),
            sections: List<Section> = emptyList(),
            mode: String = "",
            gridRows: List<GridRow> = emptyList(),
            colors: List<Pair<String, String>> = emptyList(),
            html: String = "",
            latex: String = "",
            genericType: String = "",
            rows: Int = 3,
            tone: String = el.str("tone", "variant", "color"),
            author: String = "",
        ) = Card(
            kind = kind, title = title, body = body, items = items, itemsDetailed = itemsDetailed,
            kv = kv, tone = tone, value = value, unit = unit, label = label, series = series,
            author = author,
            chartType = chartType, buttons = buttons, headers = headers, tableRows = tableRows,
            progress = progress, progressMax = progressMax, widget = widget,
            widgetOptions = widgetOptions, widgetSelected = widgetSelected, widgetValue = widgetValue,
            widgetMin = widgetMin, widgetMax = widgetMax, widgetStep = widgetStep, widgetOn = widgetOn,
            widgetPlaceholder = widgetPlaceholder, doneFlags = doneFlags,
            fieldPlaceholders = fieldPlaceholders, sections = sections, mode = mode,
            gridRows = gridRows, colors = colors, html = html, latex = latex,
            genericType = genericType, rows = rows, raw = raw,
        )

        // 曲线/柱状的 series 归一：对象 {label|name, value}、纯数字、{points:[[x,y]]}、
        // K 线的 {close}、箱线的 {med}、以及 {items:[{label,value}]} 都收进来。
        fun seriesOf(): List<SeriesItem> {
            val out = mutableListOf<SeriesItem>()
            val a = el.optJSONArray("series") ?: el.optJSONArray("values") ?: el.optJSONArray("data")
            if (a != null) {
                for (i in 0 until a.length()) {
                    when (val v = a.opt(i)) {
                        is Number -> out.add(SeriesItem("#${i + 1}", v.toDouble()))
                        is JSONObject -> {
                            val lb = v.str("label", "name", "x", "task", "title")
                            val val0 = v.dblOf("value", "close", "med", "median", "count", "y", "total")
                                ?: v.optJSONArray("points")?.let { p ->
                                    (0 until p.length()).sumOf { j ->
                                        p.optJSONArray(j)?.optDouble(1, 0.0) ?: 0.0
                                    }
                                }
                            val pts = v.optJSONArray("points")
                            if (pts != null && pts.length() > 0) {
                                // 散点：每个点一根（x → y），别把整组求和成一根柱
                                for (j in 0 until pts.length()) {
                                    val pr = pts.optJSONArray(j) ?: continue
                                    out.add(
                                        SeriesItem(
                                            pr.optDouble(0, 0.0).let { x ->
                                                if (x == x.toLong().toDouble()) x.toLong().toString() else String.format("%.0f", x)
                                            },
                                            pr.optDouble(1, 0.0),
                                        ),
                                    )
                                }
                            } else if (val0 != null) out.add(SeriesItem(lb, val0))
                        }
                    }
                }
            }
            if (out.isEmpty()) {
                // {items:[{label,value}]} 形式（funnel / waterfall / poll / invoice / invoice）
                el.objects("items").forEach { o ->
                    o.anyValue()?.let { out.add(SeriesItem(o.str("label", "title", "name", "text"), it)) }
                }
            }
            if (out.isEmpty()) {
                // {labels:[…], series:[{values:[…]}]} 形式（radar / heatmap 单行）
                val labels = el.strings("labels", "categories")
                val vals = el.optJSONArray("values")
                    ?: el.objects("series").firstOrNull()?.optJSONArray("values")
                if (labels.isNotEmpty() && vals != null) {
                    for (i in 0 until minOf(labels.size, vals.length())) {
                        out.add(SeriesItem(labels[i], vals.optDouble(i, 0.0)))
                    }
                }
            }
            return out
        }

        fun kvOf(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            listOf("data", "fields", "kv", "meta", "info").forEach { k ->
                el.optJSONObject(k)?.let { o -> o.keys().forEach { kk -> out[kk] = o.optString(kk) } }
            }
            return out
        }

        fun tableOf(): Pair<List<String>, List<List<String>>> {
            val heads = el.strings("headers", "columns")
            val rows = mutableListOf<List<String>>()
            val rowArr = el.arr("rows")
            for (i in 0 until rowArr.length()) {
                rowArr.optJSONArray(i)?.let { r ->
                    rows.add((0 until r.length()).map { r.optString(it) })
                }
            }
            return heads to rows
        }

        fun buttonsOf(): List<Btn> {
            // 🔴 原来 forEach 里 `return` 直接返回第一个对象 → actions 给两个按钮只画出第一个。
            val objs = el.objects("buttons", "actions")
            if (objs.isNotEmpty()) {
                return objs.mapNotNull { o ->
                    val lb = o.str("label", "text", "title")
                    if (lb.isBlank()) null
                    else Btn(lb, o.str("command", "action", "onclick", "value").ifBlank { lb })
                }
            }
            return el.strings("actions", "options", "buttons", "items").map { Btn(it, it) }
        }

        when (norm) {

            // ═══ ① 输入交互 ═══════════════════════════════════════════════
            "button" -> {
                val lb = el.str("label", "title", "text").ifBlank { "按钮" }
                val cmd = el.str("command", "action", "onclick").ifBlank { lb }
                card(Kind.BUTTON_GROUP, title = el.str("title").ifBlank { "" }, buttons = listOf(Btn(lb, cmd)))
            }
            "toggle" -> card(
                Kind.WIDGET, widget = "toggle",
                label = el.str("label", "title", "name"),
                widgetOn = el.optBoolean("checked", el.optBoolean("value", el.optBoolean("enabled", false))),
                widgetValue = el.str("command", "action"),
            )
            "slider" -> card(
                Kind.WIDGET, widget = "slider",
                label = el.str("label", "title", "name"),
                widgetValue = el.dblOf("value")?.let { fmt(it) } ?: "0",
                widgetMin = el.dbl("min", 0.0), widgetMax = el.dbl("max", 100.0),
                widgetStep = el.dbl("step", 1.0), unit = el.str("unit"),
            )
            "counter" -> card(
                Kind.WIDGET, widget = "counter",
                label = el.str("label", "title", "name"),
                widgetValue = el.dblOf("value")?.let { fmt(it) } ?: "0",
                widgetMin = el.dbl("min", 0.0), widgetMax = el.dbl("max", 999.0),
                widgetStep = el.dbl("step", 1.0), unit = el.str("unit"),
            )
            "rating" -> card(
                Kind.WIDGET, widget = "rating",
                label = el.str("label", "title", "question"),
                widgetValue = el.dblOf("value")?.let { fmt(it) } ?: "0",
                widgetMax = el.dbl("max", 5.0),
            )
            "segmented" -> card(
                Kind.WIDGET, widget = "segmented",
                label = el.str("label", "title"),
                widgetOptions = el.strings("options", "items", "choices", "values"),
                widgetSelected = listOf(el.str("value", "selected", "default")),
            )
            "chips" -> card(
                Kind.WIDGET, widget = "chips",
                label = el.str("label", "title"),
                widgetOptions = el.strings("options", "items", "tags", "chips"),
                widgetSelected = el.strings("value", "selected", "active"),
            )
            "searchbox" -> card(
                Kind.WIDGET, widget = "search",
                widgetPlaceholder = el.str("placeholder", "hint", "prompt").ifBlank { el.str("label", "title") },
                widgetValue = el.str("value"),
            )
            "stopwatch" -> card(
                Kind.WIDGET, widget = "stopwatch",
                label = el.str("label", "title"),
                widgetValue = el.str("elapsed", "remaining", "time", "value"),
                mode = el.str("state", "status"),
            )
            "form" -> {
                val fields = el.objects("fields", "items")
                card(
                    Kind.WIDGET, widget = "form",
                    itemsDetailed = itemsOf(fields),
                    fieldPlaceholders = fields.map { it.str("placeholder", "hint", "value") },
                    label = el.str("label", "title"),
                )
            }
            "checklist", "todo", "tracker" -> {
                val objs = el.objects("items")
                card(
                    Kind.WIDGET, widget = "checklist",
                    itemsDetailed = itemsOf(objs),
                    doneFlags = objs.map { it.optBoolean("done", it.optBoolean("checked", it.optBoolean("completed", false))) },
                    items = if (objs.isEmpty()) el.strings("items") else emptyList(),
                )
            }
            "poll" -> card(
                Kind.CHART, series = seriesOf(), chartType = "bar",
                label = el.str("total").let { if (it.isBlank()) "" else "共 $it 票" },
            )
            "list" -> {
                val detailed = itemsOf(el.objects("items"))
                card(
                    Kind.LIST,
                    items = if (detailed.isEmpty()) el.strings("items") else emptyList(),
                    itemsDetailed = detailed,
                )
            }

            // ═══ ② 数据 ═══════════════════════════════════════════════════
            "stat" -> card(Kind.STAT, kv = kvOf().ifEmpty {
                // {value, label} 形式的单指标
                val v = el.str("value")
                if (v.isBlank()) emptyMap() else mapOf(el.str("label", "title").ifBlank { "值" } to v)
            })
            "progress" -> card(
                Kind.PROGRESS,
                value = el.str("value"), unit = el.str("unit"),
                label = el.str("label").ifBlank { dBody },
                progress = el.dblOf("value") ?: 0.0,
                progressMax = el.dbl("max", 100.0).takeIf { it > 0.0 } ?: 100.0,
            )
            "gauge", "ring", "speedometer" -> card(
                Kind.GAUGE, value = el.str("value"), unit = el.str("unit"),
                label = el.str("label", "title"),
                progress = el.dblOf("value") ?: 0.0,
                progressMax = el.dbl("max", 100.0).takeIf { it > 0.0 } ?: 100.0,
            )
            "heatmap" -> {
                val rows = mutableListOf<GridRow>()
                val d = el.optJSONArray("data")
                if (d != null) {
                    for (i in 0 until d.length()) {
                        val r = d.optJSONArray(i) ?: continue
                        rows.add(GridRow((0 until r.length()).map { r.optDouble(it, 0.0) }))
                    }
                } else {
                    // {values:[[…]]} / {series:[{values:[…]}]}
                    val s = el.objects("series").firstOrNull()?.optJSONArray("values") ?: el.optJSONArray("values")
                    if (s != null) rows.add(GridRow((0 until s.length()).map { s.optDouble(it, 0.0) }))
                }
                card(Kind.HEATMAP, items = el.strings("labels", "categories"), gridRows = rows)
            }
            "table" -> {
                val (h, r) = tableOf()
                if (r.isNotEmpty()) card(Kind.TABLE, headers = h, tableRows = r)
                else card(Kind.KV, kv = kvOf())
            }
            "chart" -> card(Kind.CHART, series = seriesOf(), chartType = mapChartType(el, "bar"))
            "pie" -> card(Kind.CHART, series = seriesOf(), chartType = "pie")
            "sparkline" -> card(Kind.CHART, series = seriesOf(), chartType = "line")
            "stackedbar" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "waterfall" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "funnel" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "radar" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "scatter" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "candlestick" -> card(Kind.CHART, series = seriesOf(), chartType = "line")
            "boxplot" -> card(Kind.CHART, series = seriesOf(), chartType = "bar")
            "compare" -> {
                val l = el.optJSONObject("left"); val r = el.optJSONObject("right")
                card(Kind.STAT, kv = if (l != null && r != null) linkedMapOf(
                    l.str("name", "label").ifBlank { "左" } to l.str("value"),
                    r.str("name", "label").ifBlank { "右" } to r.str("value"),
                ) else kvOf())
            }
            "countdown", "timer", "clock" -> card(
                Kind.METRIC,
                value = el.str("remaining", "value", "time", "elapsed", "now"),
                unit = el.str("unit"),
                label = el.str("label", "title"),
            )
            "currency" -> {
                val amt = el.dblOf("amount") ?: 0.0
                val rate = el.dblOf("rate") ?: 0.0
                card(
                    Kind.METRIC,
                    value = fmt(if (rate != 0.0) amt * rate else amt),
                    unit = el.str("to").ifBlank { "CNY" },
                    label = fmt(amt) + " " + el.str("from").ifBlank { "USD" } +
                        (if (rate != 0.0) " × " + fmt(rate) else ""),
                )
            }
            // "kv" 是最常见的写法（模型爱用短别名），与 "keyvalue" 等价
            "keyvalue", "kv" -> card(Kind.KV, kv = kvOf())
            "gantt" -> {
                val rows = el.objects("rows")
                card(
                    Kind.TIMELINE,
                    itemsDetailed = itemsOf(rows).mapIndexed { i, it ->
                        Item(it.title, listOfNotNull(it.desc, rows.getOrNull(i)?.str("start"), rows.getOrNull(i)?.str("end"))
                            .filter { s -> s.isNotBlank() }.joinToString(" → "))
                    }.ifEmpty { itemsOf(el.objects("items")) },
                )
            }
            "invoice" -> {
                val kv = LinkedHashMap<String, String>()
                el.objects("items", "lines").forEach { o ->
                    kv[o.str("label", "title", "name", "text")] = o.str("value", "amount", "price")
                }
                if (kv.isEmpty()) {
                    card(Kind.CHART, series = seriesOf())
                } else {
                    el.str("total", "amount").takeIf { it.isNotBlank() }?.let { kv["合计"] = it }
                    card(Kind.KV, kv = kv)
                }
            }
            "scoreboard" -> {
                val h = el.optJSONObject("home"); val a = el.optJSONObject("away")
                card(Kind.STAT, kv = if (h != null && a != null) linkedMapOf(
                    h.str("name", "label").ifBlank { "主队" } to h.str("score", "value"),
                    a.str("name", "label").ifBlank { "客队" } to a.str("score", "value"),
                ) else kvOf())
            }
            "sankey", "graph" -> {
                val links = el.objects("links")
                val rows = links.map {
                    Item(
                        it.str("from", "source").ifBlank { it.str("label") } + " → " + it.str("to", "target"),
                        it.str("value", "weight"),
                    )
                }.ifEmpty {
                    // links 也可能是二元数组：["Sela","手机"]
                    val arrLinks = el.arr("links")
                    (0 until arrLinks.length()).mapNotNull { i ->
                        val pair = arrLinks.optJSONArray(i) ?: return@mapNotNull null
                        Item(pair.optString(0) + " — " + pair.optString(1))
                    }
                }.ifEmpty { itemsOf(el.objects("items")) }
                card(
                    Kind.LIST,
                    itemsDetailed = rows.ifEmpty {
                        // 只有 nodes 没 links：至少把节点列出来
                        el.strings("nodes", "items").map { Item(it) }
                    },
                )
            }
            "quadrant" -> card(
                Kind.LIST,
                itemsDetailed = el.objects("items", "points").map {
                    Item(it.str("label", "title", "name"), "x=" + it.str("x") + " · y=" + it.str("y"))
                },
            )
            "matrix" -> {
                val labels = el.strings("quadrants", "labels")
                val items = el.strings("items")
                card(
                    Kind.SECTIONS, mode = "grid",
                    sections = labels.mapIndexed { i, lb ->
                        Section(lb, items = items.getOrNull(i)?.let { listOf(Item(it)) } ?: emptyList())
                    },
                )
            }
            "feed" -> card(Kind.LIST, itemsDetailed = itemsOf(el.objects("items")))
            "alert", "info", "badge" -> card(
                Kind.NOTE,
                body = dBody.ifBlank { el.str("message") },
                label = el.str("state", "status"),
            )
            "section", "card", "composite" -> {
                val blocks = el.objects("blocks", "items")
                if (blocks.isNotEmpty() && norm == "composite") {
                    card(
                        Kind.SECTIONS, mode = "grid",
                        sections = blocks.map {
                            Section(it.str("title", "type"), it.str("body", "text", "content"))
                        },
                    )
                } else card(Kind.NOTE)
            }

            // ═══ ③ 媒体 ════════════════════════════════════════════════════
            "media", "mediaplay", "gallery", "carousel", "stream" -> card(
                Kind.IMAGES,
                items = el.strings("items", "urls", "images").ifEmpty {
                    listOf(el.str("url", "src")).filter { it.isNotBlank() }
                },
                label = el.str("duration", "caption", "status"),
            )
            "qrcode", "barcode" -> card(Kind.QR, value = el.str("value", "data", "content", "url"))
            "terminal" -> card(
                Kind.CODE,
                body = el.strings("lines", "output").joinToString("\n").ifBlank {
                    el.str("body", "code", "output")
                },
                tone = "shell",
            )
            "toolcall" -> card(
                Kind.CODE,
                title = el.str("name", "tool", "title"),
                body = el.optJSONObject("args")?.toString(2) ?: el.str("args", "body", "input"),
                label = el.str("status"),
            )
            "diff" -> card(Kind.CODE, tone = el.str("lang").ifBlank { "diff" })

            // ═══ ④ 布局 ════════════════════════════════════════════════════
            "tabs" -> card(
                Kind.SECTIONS, mode = "tabs",
                sections = el.objects("tabs").map {
                    Section(it.str("title", "label", "name"), it.str("content", "body", "text"))
                }.ifEmpty {
                    el.strings("items", "tabs").map { Section(it) }
                },
            )
            "accordion" -> card(
                Kind.SECTIONS, mode = "accordion",
                sections = el.objects("items", "accordion").map {
                    Section(it.str("title", "label", "name"), it.str("content", "body", "text"))
                },
            )
            "expandable" -> card(
                Kind.SECTIONS, mode = "accordion",
                sections = listOf(Section(dTitle, el.str("body", "content", "text"))),
            )
            "groupedlist" -> card(
                Kind.SECTIONS, mode = "grid",
                sections = el.objects("groups").map { g ->
                    Section(g.str("title", "label"), items = itemsOf(g.objects("items")))
                },
            )
            "kanban" -> card(
                Kind.KANBAN, mode = "kanban",
                sections = el.objects("columns", "lists").map { c ->
                    Section(c.str("title", "label", "name"), items = itemsOf(c.objects("items")))
                },
            )
            "tree", "hierarchy" -> {
                val root = el.optJSONObject("root") ?: el.optJSONObject("tree")
                val secs = mutableListOf<Section>()
                fun walk(o: JSONObject, depth: Int) {
                    val lb = o.str("label", "title", "name", "text")
                    if (lb.isNotBlank()) {
                        secs.add(Section(if (depth == 0) lb else "· ".repeat(depth) + lb))
                    }
                    o.optJSONArray("children")?.let { ch ->
                        for (i in 0 until ch.length()) ch.optJSONObject(i)?.let { walk(it, depth + 1) }
                    }
                }
                if (root != null) walk(root, 0) else el.objects("items").forEach { walk(it, 0) }
                card(Kind.SECTIONS, mode = "grid", sections = secs)
            }
            "steps" -> card(
                Kind.STEPS,
                items = el.strings("items", "steps"),
                itemsDetailed = itemsOf(el.objects("items", "steps")),
                value = el.str("current", "active"),
            )
            "timeline" -> card(
                Kind.TIMELINE,
                itemsDetailed = itemsOf(el.objects("steps", "items", "events")),
            )
            "note" -> card(Kind.NOTE)
            "quote" -> card(Kind.QUOTE, author = el.str("author", "by", "from"))
            "flow" -> card(
                Kind.STEPS,
                items = el.strings("items", "steps", "nodes"),
                value = el.str("current", "active"),
            )

            // ═══ ⑤ 动作 ════════════════════════════════════════════════════
            "actions", "quickreply", "quickaction", "decision", "confirm" -> {
                val bs = buttonsOf().ifEmpty {
                    el.strings("options", "items", "choices").map { Btn(it, it) }
                }
                if (norm == "confirm") {
                    card(
                        Kind.BUTTON_GROUP,
                                buttons = bs.ifEmpty {
                            listOf(
                                Btn(el.str("ok").ifBlank { "确定" }, el.str("ok").ifBlank { "确定" }),
                                Btn(el.str("cancel").ifBlank { "取消" }, el.str("cancel").ifBlank { "取消" }),
                            )
                        },
                    )
                } else card(Kind.BUTTON_GROUP, buttons = bs)
            }
            "contact" -> card(
                Kind.KV,
                kv = linkedMapOf(
                    "联系人" to el.str("name", "title"),
                    "电话" to el.str("phone", "tel", "mobile"),
                ).filterValues { it.isNotBlank() },
            )
            "product" -> card(
                Kind.METRIC,
                value = el.str("price", "amount", "value"),
                unit = el.str("currency").ifBlank { "元" },
                label = el.str("title", "name"),
            )
            "schedule" -> card(
                Kind.KV,
                kv = linkedMapOf(
                    "时间" to el.str("time", "date", "start"),
                    "说明" to el.str("desc", "title", "body"),
                ).filterValues { it.isNotBlank() },
            )
            "filecard" -> card(
                Kind.KV,
                kv = linkedMapOf(
                    "文件" to el.str("name", "title"),
                    "大小" to el.str("size"),
                    "类型" to el.str("ext", "type_name"),
                ).filterValues { it.isNotBlank() },
            )
            "achievement" -> card(Kind.NOTE)
            "weather" -> card(
                Kind.METRIC,
                value = el.str("temp", "temperature", "value"),
                unit = el.str("unit").ifBlank { "°C" },
                label = el.str("city", "title"),
            )
            "map" -> card(
                Kind.KV,
                kv = linkedMapOf(
                    "地点" to el.str("label", "name", "title", "address"),
                    "坐标" to (el.str("lat") + ", " + el.str("lng")).trim().trim(','),
                ).filterValues { it.isNotBlank() },
            )
            "yuanbao", "miniapp" -> card(
                Kind.NOTE,
                body = dBody.ifBlank { el.str("desc", "description") },
            )

            // ═══ ⑥ 导航 / 装饰 / AI 生成 ══════════════════════════════════
            "breadcrumb" -> card(
                Kind.LIST, mode = "inline",
                items = el.strings("items", "path", "crumbs"),
            )
            "linklist" -> card(Kind.LIST, itemsDetailed = el.objects("items", "links").map { o ->
                Item(o.str("title", "label", "text", "name"), o.str("url", "href", "desc"))
            })
            "pagination" -> card(
                Kind.NOTE,
                body = "第 " + el.str("current").ifBlank { "1" } + " / " + el.str("total").ifBlank { "?" } + " 页",
            )
            "tagcloud", "avatargroup" -> card(
                Kind.LIST, mode = "chips",
                items = el.strings("items", "tags", "names"),
            )
            "color", "palette" -> {
                val list = mutableListOf<Pair<String, String>>()
                el.strings("colors", "items", "palette").forEach { list.add("" to it) }
                el.str("value", "hex").takeIf { it.isNotBlank() }?.let { list.add(el.str("name", "title") to it) }
                if (list.isEmpty()) el.objects("colors").forEach { list.add(it.str("name", "label") to it.str("value", "hex")) }
                card(Kind.COLORS, colors = list)
            }
            "divider" -> card(Kind.DIVIDER)
            "spacer" -> card(Kind.SPACER, progress = el.dbl("height", 16.0))
            "htmlpreview" -> card(Kind.HTML, html = el.str("html", "content", "body", "code"))
            "formula" -> card(Kind.MATH, latex = el.str("latex", "tex", "formula", "value", "body"))
            "mermaid" -> card(Kind.CODE, tone = "mermaid", body = el.str("code", "body", "chart", "graph"))
            "vocab" -> card(
                Kind.NOTE,
                title = el.str("word", "title"),
                body = listOf(el.str("phonetic", "ipa"), el.str("meaning", "meaning_cn", "desc", "definition"))
                    .filter { it.isNotBlank() }.joinToString("  "),
            )
            "translate" -> card(
                Kind.NOTE,
                body = el.str("source", "from_text").ifBlank { dBody } +
                    (el.str("target", "to_text").takeIf { it.isNotBlank() }?.let { "\n→ " + it } ?: ""),
                label = el.str("from", "from_lang") + " → " + el.str("to", "to_lang"),
            )

            else -> genericCard(el, norm)
        }
    }.getOrNull()

    // ══════════════════════════════════════════════════════════════════════
    // 通用兜底
    // ══════════════════════════════════════════════════════════════════════

    /**
     * 通用兜底卡。
     * 名册里 102 种组件不可能每一种都做一套原生 Compose 布局，
     * 但**丢内容、留空卡**是不可接受的：模型写了 `invoice` / `gantt` / `schedule`，
     * 用户至少该看到它的标题、说明、条目、表格与按钮，而不是一段裸 JSON 或一张空白框。
     * 这里把结构上通用的部分都抽出来，交给已有渲染分支去画。
     */
    private fun genericCard(el: JSONObject, type: String): Card {
        val heads = el.strings("headers", "columns")
        val rows = mutableListOf<List<String>>()
        val rowArr = el.arr("rows")
        for (i in 0 until rowArr.length()) {
            val r = rowArr.optJSONArray(i)
            if (r != null) rows.add((0 until r.length()).map { r.optString(it) })
        }
        val objects = el.objects("items", "series", "links", "nodes", "blocks", "fields")
        val series = objects.mapNotNull { o ->
            o.anyValue()?.let { SeriesItem(o.str("label", "name", "title", "text"), it) }
        }
        val items = el.strings("items").ifEmpty {
            objects.map { it.str("title", "label", "text", "name") }
        }
        val kv = LinkedHashMap<String, String>()
        listOf("data", "fields", "kv", "meta").forEach { k ->
            el.optJSONObject(k)?.let { o -> o.keys().forEach { kk -> kv[kk] = o.optString(kk) } }
        }
        val buttons = el.objects("buttons", "actions").mapNotNull { o ->
            val lb = o.str("label", "text", "title")
            if (lb.isBlank()) null else Btn(lb, o.str("command", "action").ifBlank { lb })
        }
        val title = el.str("title", "label", "name", "header")
        val body = el.str("body", "text", "desc", "description", "content", "caption", "source", "message")
        return Card(
            kind = Kind.GENERIC,
            title = title,
            body = body,
            items = items,
            itemsDetailed = itemsOf(objects),
            headers = heads,
            tableRows = rows,
            series = series,
            kv = kv,
            buttons = buttons,
            value = el.str("value"),
            unit = el.str("unit"),
            label = el.str("label"),
            genericType = type,
            tone = el.str("tone", "variant", "color"),
            raw = el.toString(),
        )
    }

    private fun mapChartType(el: JSONObject, def: String): String {
        val ct = el.str("chartType", "chart_type", "mode").lowercase()
        return when {
            ct.contains("line") || ct.contains("area") || ct.contains("spark") -> "line"
            ct.contains("pie") -> "pie"
            ct.contains("donut") || ct.contains("ring") -> "donut"
            else -> def
        }
    }

    /** 数值去掉多余小数位：86.0 → "86"，7.12 → "7.12"。 */
    private fun fmt(d: Double): String =
        if (d == d.toLong().toDouble()) d.toLong().toString() else String.format("%.2f", d)
}
