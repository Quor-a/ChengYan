package com.seltran.mo.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * UI 组件卡片协议（Seltran mo原创，v2 对齐主流 GenUI/结构化卡规范）——
 * 模型在回复里输出围栏块，客户端解析成富卡片渲染，JSON 不再裸露。
 *
 * 支持围栏（等价）：```ui-card / ```card / ```cards
 * 载体：单个 JSON 对象 或 JSON 数组（cards 数组逐张渲染）。
 *
 * 类型：
 *  note/list/kv/stat/action/code/quote/timeline           —— 基础卡
 *  metric  {type,title,value,unit}                        —— 大数字指标卡
 *  status  {type,title,items:[{label,state}]}             —— 状态徽章卡
 *  button_group {type,buttons:[{label,action}]}           —— 按钮组（点击回传 AI）
 *  skeleton {type,title,rows}                             —— 加载占位卡
 *  chart   {type,title,series:[{label,value}]}            —— 简易条形图卡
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
    enum class Kind { NOTE, LIST, KV, ACTION, CODE, STAT, QUOTE, TIMELINE, METRIC, STATUS, BUTTON_GROUP, SKELETON, CHART, UNKNOWN }

    /** 列表/时间线条目：支持对象形式 {title, desc}。 */
    data class Item(val title: String, val desc: String = "")

    data class Btn(val label: String, val action: String)
    data class StatusItem(val label: String, val state: String)
    data class SeriesItem(val label: String, val value: Double)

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
        val statusItems: List<StatusItem> = emptyList(),
        val buttons: List<Btn> = emptyList(),
        val rows: Int = 3,
        val series: List<SeriesItem> = emptyList(),
        val raw: String = "",
    )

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
                // 解析失败：原样保留（含围栏），交给 Markdown 当代码块显示
                kept.append(m.value)
            } else {
                cards.addAll(parsed)
            }
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to cards
    }

    /** 载体解析：数组 → 多卡；对象 → 单卡；坏 JSON 返回空（正文仍显示围栏内文本? 不，丢弃防裸 JSON）。 */
    private fun parsePayload(json: String): List<Card> = runCatching {
        val t = json.trim()
        if (t.startsWith("[")) {
            val arr = JSONArray(t)
            (0 until arr.length()).mapNotNull { i -> parseOne(arr.optJSONObject(i) ?: return@mapNotNull null) }
        } else {
            listOfNotNull(parseOne(JSONObject(t)))
        }
    }.getOrDefault(emptyList())

    private fun parseOne(el: JSONObject): Card? = runCatching {
        fun s(key: String) = el.optString(key, "")
        fun arr(key: String): JSONArray = el.optJSONArray(key) ?: JSONArray()
        fun strList(key: String): List<String> = (0 until arr(key).length()).mapNotNull { arr(key).optString(it).takeIf { v -> v.isNotBlank() } }
        fun objList(key: String): List<Item> = (0 until arr(key).length()).mapNotNull { i ->
            arr(key).optJSONObject(i)?.let { Item(it.optString("title", it.optString("text", "")), it.optString("desc", it.optString("content", ""))) }
        }
        fun kvMap(key: String): Map<String, String> {
            val o = el.optJSONObject(key) ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            o.keys().forEach { k -> out[k] = o.optString(k) }
            return out
        }
        when (s("type").lowercase()) {
            "note" -> Card(Kind.NOTE, s("title"), s("body"), tone = s("tone"), raw = el.toString())
            "list" -> {
                val detailed = objList("items")
                Card(Kind.LIST, s("title"), items = if (detailed.isEmpty()) strList("items") else emptyList(),
                    itemsDetailed = detailed, tone = s("tone"), raw = el.toString())
            }
            "kv", "table" -> Card(Kind.KV, s("title"), kv = kvMap("data").ifEmpty { kvMap("kv") }, tone = s("tone"), raw = el.toString())
            "stat", "stats" -> Card(Kind.STAT, s("title"), kv = kvMap("data").ifEmpty { kvMap("stats") }, tone = s("tone"), raw = el.toString())
            "action" -> Card(Kind.ACTION, s("title"), s("body"), actions = strList("actions"), tone = s("tone"), raw = el.toString())
            "code" -> Card(Kind.CODE, s("title"), s("body"), tone = s("lang"), raw = el.toString())
            "quote" -> Card(Kind.QUOTE, s("title"), s("body"), author = s("author"), tone = s("tone"), raw = el.toString())
            "timeline" -> Card(Kind.TIMELINE, s("title"), itemsDetailed = objList("steps").ifEmpty { objList("items") }, tone = s("tone"), raw = el.toString())
            "metric" -> Card(Kind.METRIC, s("title"), value = s("value"), unit = s("unit"), tone = s("tone"), raw = el.toString())
            "status" -> Card(Kind.STATUS, s("title"), statusItems = (0 until arr("items").length()).mapNotNull { i ->
                arr("items").optJSONObject(i)?.let { StatusItem(it.optString("label", it.optString("name", "")), it.optString("state", it.optString("status", ""))) }
            }, tone = s("tone"), raw = el.toString())
            "button_group", "buttons" -> Card(Kind.BUTTON_GROUP, s("title"), buttons = (0 until arr("buttons").length()).mapNotNull { i ->
                arr("buttons").optJSONObject(i)?.let { Btn(it.optString("label"), it.optString("action", it.optString("label"))) }
            }.ifEmpty { strList("buttons").map { Btn(it, it) } }, raw = el.toString())
            "skeleton" -> Card(Kind.SKELETON, s("title"), rows = if (el.optInt("rows", 3) in 1..12) el.optInt("rows", 3) else 3, raw = el.toString())
            "chart", "bar" -> Card(Kind.CHART, s("title"), series = (0 until arr("series").length()).mapNotNull { i ->
                arr("series").optJSONObject(i)?.let { SeriesItem(it.optString("label"), it.optDouble("value", 0.0)) }
            }, tone = s("tone"), raw = el.toString())
            else -> Card(Kind.UNKNOWN, s("title"), s("body"), raw = el.toString())
        }
    }.getOrNull()
}
