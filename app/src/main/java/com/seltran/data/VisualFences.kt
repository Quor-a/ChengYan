package com.seltran.data

import org.json.JSONObject

/**
 * 正文围栏里的三种可视化呈现。
 * ## 为什么走围栏而不是工具调用
 * 消息模型把工具调用画在独立卡片里，正文才是排版区。把呈现写在正文围栏里，保存、复制、
 * 导出、重放都天然成立，不依赖任何运行时状态。
 * ## 三种围栏，三种语义（别混）
 * ```
 * visual-card  — 小卡片：**嵌在气泡里**的只读仪表盘。统一卡壳 + 卡体 HTML。
 * visual-popup — 可视化弹窗：**一张能操作的表单**。自由内容 + 输入框 + 图片 + 按钮，
 *                用户填完/点完，结果（按钮值 + 各输入框的值）回传给 AI。
 * visual-ask   — 可视化询问：**一个问题**。问题 + 候选选项 + 允许自由作答，
 *                用户选/填一个答案回传给 AI。
 * ```
 * 弹窗与询问的区别不在"有没有按钮"，而在**要的东西不同**：
 *  - 弹窗要的是「一组结构化结果」：可能两个输入框 + 一个确认按钮，可能要上传/查看图片再操作；
 *  - 询问要的是「一个选择或一句回答」：二选一、多选一、或者让用户自己说一句。
 * 卡体都是模型自由写的 HTML（不引外部资源、不写脚本），宿主负责配色、防超屏、圆角与滚动。
 */
object VisualFences {

    /** 一张可视化小卡片。 */
    data class VisualCard(
        val title: String = "",
        val subtitle: String = "",
        val emoji: String = "",
        val accent: String = "",
        val heightDp: Int? = null,
        val html: String = "",
        val raw: String = "",
    )

    /**
     * 一个可视化弹窗 —— 可操作的表单浮层。
     * 返回给模型的是一组结构化结果，而不是一句话：
     * `点击了「<按钮文本>」（<按钮值>），输入：字段1=（值1）、字段2=（值2）`。
     */
    data class VisualPopup(
        val title: String = "",
        val subtitle: String = "",
        val emoji: String = "",
        /** 纯文本正文（Markdown 简写：换行即分段）。 */
        val body: String = "",
        /** 富卡体 HTML，与卡片同一套注入变量与防超屏规则。 */
        val html: String = "",
        /** 顶部配图（http(s) URL；渲染层做采样解码）。 */
        val imageUrl: String = "",
        val accent: String = "",
        val buttons: List<Btn> = emptyList(),
        val inputs: List<Input> = emptyList(),
        val dismissible: Boolean = true,
        /** 回车里的入口卡标题（默认用 [title]）。 */
        val cardTitle: String = "",
        /** 入口卡副标题（默认「填写后提交 / 点开查看」）。 */
        val cardDesc: String = "",
        /** 入口卡图标（emoji；模型常给图标名，见 [ICON_ALIASES]）。 */
        val icon: String = "",
        /** 入口卡标签（最多 3 个）。 */
        val tags: List<String> = emptyList(),
        /** 入口卡进度 0..1。 */
        val progress: Float? = null,
        /** 弹窗目标宽高（dp），0/空 = 自适应。 */
        val widthDp: Int? = null,
        val heightDp: Int? = null,
        /** 超时秒数：到点自动关（不回传，等于用户没表态）。0 = 不限。 */
        val timeoutSec: Int = 0,
        /** 稳定标识：同一进程内同 key 只自动弹一次。 */
        val key: String = "",
        val raw: String = "",
    ) {
        /** 按钮。style: primary / ghost / danger / success */
        data class Btn(val label: String, val value: String, val style: String = "primary")

        /** 输入框。type: text / number / password / email / multiline */
        data class Input(
            val id: String,
            val label: String,
            val placeholder: String = "",
            val defaultValue: String = "",
            val type: String = "text",
            val required: Boolean = false,
        )

        companion object {
            /**
             * 图标名 → emoji。
             * 模型是照「图标名」写的（check/info/warning…），直接当 emoji 显示会变成一串英文，
             * 所以常见的这批就地映射；不认识的留空，渲染层回落到竖条。
             */
            val ICON_ALIASES: Map<String, String> = mapOf(
                "check" to "\u2705", "success" to "\u2705", "ok" to "\u2705",
                "info" to "\u2139\uFE0F", "warning" to "\u26A0\uFE0F", "error" to "\u26D4",
                "star" to "\u2B50", "favorite" to "\u2764\uFE0F", "person" to "\uD83D\uDC64",
                "settings" to "\u2699\uFE0F", "shopping" to "\uD83D\uDED2", "location" to "\uD83D\uDCCD",
                "calendar" to "\uD83D\uDCC5", "bolt" to "\u26A1", "build" to "\uD83D\uDD27",
                "code" to "\uD83D\uDCBB", "email" to "\u2709\uFE0F", "phone" to "\uD83D\uDCF1",
                "search" to "\uD83D\uDD0D", "add" to "\u2795", "rocket" to "\uD83D\uDE80",
                "lightbulb" to "\uD83D\uDCA1", "link" to "\uD83D\uDD17", "image" to "\uD83D\uDDBC\uFE0F",
                "music" to "\uD83C\uDFB5", "video" to "\uD83C\uDFAC", "file" to "\uD83D\uDCC4",
                "cloud" to "\u2601\uFE0F", "bell" to "\uD83D\uDD14", "lock" to "\uD83D\uDD12",
                "download" to "\u2B07\uFE0F", "share" to "\uD83D\uDCE4", "edit" to "\u270F\uFE0F",
                "refresh" to "\uD83D\uDD04", "play" to "\u25B6\uFE0F", "home" to "\uD83C\uDFE0",
                "chat" to "\uD83D\uDCAC", "list" to "\uD83D\uDCCB", "folder" to "\uD83D\uDCC1",
                "tag" to "\uD83C\uDFF7\uFE0F", "clock" to "\u23F0", "money" to "\uD83D\uDCB0",
                "trending" to "\uD83D\uDCC8", "delete" to "\uD83D\uDDD1\uFE0F",
            )

            /** 图标名（或已经是 emoji）→ 要显示的 emoji。 */
            fun iconOf(raw: String): String {
                val k = raw.trim()
                if (k.isEmpty()) return ""
                ICON_ALIASES[k.lowercase()]?.let { return it }
                // 已经是 emoji（非纯 ASCII）就原样用
                return if (k.any { it.code > 0x2000 }) k else ""
            }
        }
    }

    /**
     * 一个可视化询问 —— 一个问题 + 候选答案。
     * 返回给模型的是一句回答，语义上等价 ask_user 工具。
     */
    data class VisualAsk(
        val question: String = "",
        val options: List<String> = emptyList(),
        /** 是否允许自由输入（默认允许：模型给的选项常常不是用户真想说的那句）。 */
        val allowCustom: Boolean = true,
        val title: String = "",
        val emoji: String = "",
        /** 补充说明（放在问题下方）。 */
        val detail: String = "",
        val accent: String = "",
        /** 被跳过/取消时是否算"用户跳过了"，影响回传文案。 */
        val dismissible: Boolean = true,
        val key: String = "",
        val raw: String = "",
    )

    // 围栏后既允许换行也允许直接跟内容（模型常写 ```visual-card{...}）。
    // 长的分支排前面 + (?![\w-]) 边界，避免 card 被 visual-card 的前缀误吃。
    private val CARD_BLOCK =
        Regex("```(?:visual-card|visual_card|vcard)(?![\\w-])[^\\S\\n]*\\n?([\\s\\S]*?)```")
    private val POPUP_BLOCK =
        Regex("```(?:visual-popup|visual_popup|vpopup)(?![\\w-])[^\\S\\n]*\\n?([\\s\\S]*?)```")
    private val ASK_BLOCK =
        Regex("```(?:visual-ask|visual_ask|vask|visual-question|visual_question|vquestion)(?![\\w-])[^\\S\\n]*\\n?([\\s\\S]*?)```")

    /** 正文里只要有这些标签就按 HTML 渲染（协议允许 content 写 HTML）。 */
    private val HTML_TAG =
        Regex("(?i)<\\s*(p|div|br|span|b|strong|i|em|u|s|ul|ol|li|table|tr|td|th|h[1-6]|img|hr|a|code|pre|small|section)\\b")

    /**
     * 一段正文 → (剩下的正文, 小卡片列表)。
     * 解析失败**不摘除**围栏：留在正文里由 Markdown 当代码块显示，用户与模型都能看到原文，
     * 不会出现"卡片没画出来、内容也没了"的空白气泡。
     */
    fun parseCards(text: String): Pair<String, List<VisualCard>> {
        val cards = mutableListOf<VisualCard>()
        val kept = StringBuilder()
        var last = 0
        CARD_BLOCK.findAll(text).forEach { m ->
            val payload = m.groupValues[1].trim()
            val card = parseCard(payload)
            kept.append(text, last, m.range.first)
            if (card == null) kept.append(m.value) else cards.add(card)
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to cards
    }

    /** 可视化弹窗（可操作表单）。 */
    fun parsePopups(text: String): Pair<String, List<VisualPopup>> {
        val out = mutableListOf<VisualPopup>()
        val kept = StringBuilder()
        var last = 0
        POPUP_BLOCK.findAll(text).forEach { m ->
            val payload = m.groupValues[1].trim()
            val p = parsePopup(payload)
            kept.append(text, last, m.range.first)
            if (p == null) kept.append(m.value) else out.add(p)
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to out
    }

    /** 可视化询问（问题 + 选项）。 */
    fun parseAsks(text: String): Pair<String, List<VisualAsk>> {
        val out = mutableListOf<VisualAsk>()
        val kept = StringBuilder()
        var last = 0
        ASK_BLOCK.findAll(text).forEach { m ->
            val payload = m.groupValues[1].trim()
            val a = parseAsk(payload)
            kept.append(text, last, m.range.first)
            if (a == null) kept.append(m.value) else out.add(a)
            last = m.range.last + 1
        }
        kept.append(text, last, text.length)
        return kept.toString() to out
    }

    // ────────────────────────── 解析 ──────────────────────────

    private fun parseCard(payload: String): VisualCard? {
        if (payload.isBlank()) return null
        if (!payload.startsWith("{")) {
            // 裸 HTML：就是一张没有卡头的小卡（标题留空，渲染层不画卡头）
            return VisualCard(html = payload, raw = payload)
        }
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return null
        val html = o.optString("html").ifBlank { o.optString("body") }.ifBlank { o.optString("content") }
        if (html.isBlank()) return null
        return VisualCard(
            title = o.optString("title"),
            subtitle = o.optString("subtitle"),
            emoji = o.optString("emoji"),
            accent = o.optString("accent"),
            heightDp = o.optInt("height", 0).takeIf { it > 0 },
            html = html,
            raw = payload,
        )
    }

    private fun parsePopup(payload: String): VisualPopup? {
        if (payload.isBlank()) return null
        if (!payload.startsWith("{")) {
            // 裸文本：最朴素的"提示一下"，一个确认键收尾
            return VisualPopup(
                title = "提示", body = payload,
                buttons = listOf(VisualPopup.Btn("知道了", "ok")),
                key = payload.take(24),
                raw = payload,
            )
        }
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return null

        val buttons = mutableListOf<VisualPopup.Btn>()
        o.optJSONArray("buttons")?.let { arr ->
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i)
                if (b != null) {
                    val label = b.optString("label").ifBlank { b.optString("text") }
                    if (label.isNotBlank()) {
                        buttons.add(
                            VisualPopup.Btn(
                                label = label,
                                value = b.optString("value").ifBlank { b.optString("action") }.ifBlank { label },
                                style = b.optString("style").ifBlank { if (i == 0) "primary" else "ghost" },
                            ),
                        )
                    }
                } else {
                    val s = arr.optString(i)
                    if (s.isNotBlank()) buttons.add(VisualPopup.Btn(s, s, if (i == 0) "primary" else "ghost"))
                }
            }
        }

        val inputs = mutableListOf<VisualPopup.Input>()
        o.optJSONArray("inputs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                val id = x.optString("id").ifBlank { "f${i + 1}" }
                inputs.add(
                    VisualPopup.Input(
                        id = id,
                        label = x.optString("label").ifBlank { id },
                        placeholder = x.optString("placeholder"),
                        defaultValue = x.optString("default_value").ifBlank { x.optString("default") },
                        type = x.optString("type").ifBlank { "text" }.lowercase(),
                        required = x.optBoolean("required", false),
                    ),
                )
            }
        }

        val rawBody = o.optString("body").ifBlank { o.optString("text") }.ifBlank { o.optString("content") }
        var html = o.optString("html")
        var body = rawBody
        // content 按协议是「Markdown / HTML / 纯文本」混着写的：带标签就走 HTML 渲染，
        // 否则按 Markdown 排。以前一律当纯文本铺，模型写的 **加粗**、- 列表全成了原文。
        if (html.isBlank() && rawBody.contains(HTML_TAG)) {
            html = rawBody
            body = ""
        }
        if (body.isBlank() && html.isBlank() && inputs.isEmpty()) {
            // 只有一个标题的空弹窗没有意义，退化成空卡会让用户以为卡死了
            return null
        }
        if (buttons.isEmpty()) {
            buttons.add(VisualPopup.Btn(if (inputs.isNotEmpty()) "提交" else "知道了", "ok", "primary"))
        }
        val tags = mutableListOf<String>()
        o.optJSONArray("tags")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { tags.add(it) }
        }
        return VisualPopup(
            title = o.optString("title").ifBlank { "提示" },
            subtitle = o.optString("subtitle"),
            emoji = o.optString("emoji"),
            body = body,
            html = html,
            imageUrl = o.optString("image_url").ifBlank { o.optString("image") },
            accent = o.optString("accent"),
            buttons = buttons.take(4),
            inputs = inputs.take(6),
            dismissible = o.optBoolean("cancelable", o.optBoolean("dismissible", true)),
            cardTitle = o.optString("card_title").ifBlank { o.optString("cardTitle") },
            cardDesc = o.optString("card_description").ifBlank { o.optString("cardDescription") },
            icon = VisualPopup.iconOf(o.optString("icon")),
            tags = tags.take(3),
            progress = o.optDouble("progress", -1.0).takeIf { it in 0.0..1.0 }?.toFloat(),
            widthDp = o.optInt("width", 0).takeIf { it > 0 },
            heightDp = o.optInt("height", 0).takeIf { it > 0 },
            timeoutSec = o.optInt("timeout", 0).coerceIn(0, 3600),
            key = o.optString("id").ifBlank {
                (o.optString("title") + rawBody + html + inputs.joinToString { it.id }).take(28)
            },
            raw = payload,
        )
    }

    private fun parseAsk(payload: String): VisualAsk? {
        if (payload.isBlank()) return null
        if (!payload.startsWith("{")) {
            return VisualAsk(
                question = payload, title = "请回答", allowCustom = true,
                key = payload.take(28), raw = payload,
            )
        }
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return null
        val question = o.optString("question").ifBlank { o.optString("q") }
            .ifBlank { o.optString("text") }.ifBlank { o.optString("content") }
        if (question.isBlank()) return null

        val options = mutableListOf<String>()
        o.optJSONArray("options")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i)
                val s = if (x != null) {
                    x.optString("label").ifBlank { x.optString("text") }.ifBlank { x.optString("value") }
                } else {
                    arr.optString(i)
                }
                if (s.isNotBlank()) options.add(s)
            }
        }
        return VisualAsk(
            question = question,
            options = options.take(8),
            allowCustom = o.optBoolean("allow_custom", o.optBoolean("allowCustom", true)),
            title = o.optString("title").ifBlank { "请回答" },
            emoji = o.optString("emoji"),
            detail = o.optString("detail").ifBlank { o.optString("subtitle") },
            accent = o.optString("accent"),
            dismissible = o.optBoolean("cancelable", true),
            key = o.optString("id").ifBlank { (question + options.joinToString()).take(28) },
            raw = payload,
        )
    }

    /** "#RRGGBB" → 0xFFRRGGBB；非法返回 null（调用方回落到主题色）。 */
    fun parseColor(hex: String): Int? {
        val t = hex.trim().removePrefix("#")
        if (t.length != 6 && t.length != 8) return null
        return runCatching {
            val v = t.toLong(16)
            if (t.length == 6) (0xFF000000L or v).toInt() else v.toInt()
        }.getOrNull()
    }
}
