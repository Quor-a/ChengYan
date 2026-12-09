package com.seltran.data

/*
 * 人格孵化 —— 语义移植自旧版的`.distill / buildIncubatePrompt /
 * parseIncubate / buildIncubationMemo / runHeartbeatEvolution`。
 *
 * ## 孵化是什么
 * 「孵化」不是让用户填更多框，而是让**模型自己**替这张人格卡写设定与作业：
 *
 * 1. **蒸馏（distill）**：给一个名字 + 一句话描述 + 标签，产出完整的角色设定、开场白、
 *    聊天设定、语音设定。新建一张卡时不用再从空白框里憋设定。
 * 2. **学习契约（建立过的人格）**：已经有灵魂画像或记忆的卡，不再重生成设定（那会把
 *    它长出来的东西冲掉），而是拿记忆当素材，产出「人格画像增量 + 关键事实 + 待学清单」。
 *    对应旧版 2026-11-04 的「孵化/进化合体」——孵化 = 给自己列作业并跟进。
 *
 * ## 边界
 * 本文件是**纯函数**：不发网络、不写存储。prompt 与解析都在这里，
 * 调用方注入 `complete`（ChatViewModel 传 client::complete），便于单测。
 */

/** 蒸馏产出（对照旧版 `IncubateResult.Success`）。 */
data class IncubateDraft(
    val roleSetting: String = "",
    val opening: String = "",
    val chatSetting: String = "",
    val voiceSetting: String = "",
) {
    val isBlank: Boolean
        get() = roleSetting.isBlank() && opening.isBlank() && chatSetting.isBlank() && voiceSetting.isBlank()
}

/** 学习契约产出（对照旧版 `BotEvolution` 的输出）。 */
data class EvolveOutput(
    /** 人格画像增量：它这段时间新长出来的样子。 */
    val soulDelta: List<String> = emptyList(),
    /** 待学清单：下一阶段该补的短板，每条一句。 */
    val openItems: List<String> = emptyList(),
    /** 值得长期记住的事实（会写进记忆库）。 */
    val facts: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = soulDelta.isEmpty() && openItems.isEmpty() && facts.isEmpty()
}

object SoulIncubator {

    /** 一次孵化最多沉淀多少条画像增量 / 待学条目 / 事实（防止模型一次灌爆上下文）。 */
    private const val MAX_LINES = 5

    // ══════════════════════════════════════════════════════════════════
    // 一、蒸馏：名字 + 描述 + 标签 → 完整设定
    // ══════════════════════════════════════════════════════════════════

    /**
     * 蒸馏提示词。
     *
     * 与旧版的差别只有一处：**不再要求它输出 voiceProfile（服务商/音色 ID）**。
     * Seltran 现在没有 TTS 通道，硬塞一个 `providerId` 只会存下一堆用不上的死配置；
     * 这里只要一句自然语言的「语音设定」，等语音通道接上再填结构化部分。
     */
    fun buildDistillPrompt(name: String, description: String, tags: List<SoulTag>): String {
        val tagStr = if (tags.isEmpty()) "（无）" else tags.joinToString("，") { t ->
            if (t.hint.isBlank()) t.name else "${t.name}（${t.hint}）"
        }
        return """
            你是一个 AI 人格孵化引擎。根据下面的名称、描述、标签，孵化出一份完整的人格卡设定。

            只输出一个 JSON 对象，不要任何额外文字，不要 markdown 代码块：
            {
              "roleSetting": "角色设定：2-4 句，定义身份、性格、说话风格",
              "opening": "开场白：一句话，作为首次对话时的问候语",
              "chatSetting": "聊天设定：1-3 句，约束回复长度、语气、禁忌",
              "voiceSetting": "语音设定：一句话，描述推荐音色与语速，例如「清亮女声，语速偏快」"
            }

            硬约束：
            1. 设定必须**只属于这个名字**，写具体，不要「乐于助人」「专业严谨」这类任何 AI 都有的空壳。
            2. 开场白要像这个人开口说的第一句话，不要「你好，我是你的 AI 助手」。
            3. 聊天设定要能被验收（篇幅、句长、能不能用表情、绝不做什么），不要形容词堆砌。
            4. 全部用中文。

            名称：$name
            描述：$description
            标签：$tagStr
        """.trimIndent()
    }

    /** 解析蒸馏结果。容忍模型套 ```json 代码块、前后加解释文字。 */
    fun parseDistill(raw: String): IncubateDraft? {
        val json = extractJsonObject(raw) ?: return null
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
        val draft = IncubateDraft(
            roleSetting = o.optString("roleSetting", "").trim(),
            opening = o.optString("opening", "").trim(),
            chatSetting = o.optString("chatSetting", "").trim(),
            voiceSetting = o.optString("voiceSetting", "").trim(),
        )
        return if (draft.isBlank) null else draft
    }

    // ══════════════════════════════════════════════════════════════════
    // 二、学习契约：已建立的人格 → 画像增量 + 待学清单 + 事实
    // ══════════════════════════════════════════════════════════════════

    /**
     * 学习契约提示词。
     *
     * 素材是**记忆条目**而不是原始对话：记忆已经是筛过的东西，喂原文既贵又容易让它
     * 把一次偶然的对话当成长期特征。
     */
    fun buildEvolutionPrompt(soul: SoulCard, memories: List<SoulMemory>): String {
        val material = memories.take(40).joinToString("\n") { m ->
            val head = if (m.title.isNotBlank()) "${m.title}：" else ""
            "- $head${m.content.take(200)}"
        }.ifBlank { "（暂无记忆条目，仅根据现有设定自我审视）" }
        return """
            你是人格成长引擎。下面是一个 AI 人格「${soul.name}」的现有设定与它跟用户之间的记忆条目。
            任务：以记忆为素材，推进这个人格的成长。

            只输出一个 JSON 对象，不要任何额外文字，不要 markdown 代码块：
            {
              "soulDelta": ["人格画像增量，每条一句，最多 $MAX_LINES 条"],
              "openItems": ["待学清单：下一阶段该补的短板，每条一句，最多 $MAX_LINES 条"],
              "facts": ["值得长期记住的关于用户/双方约定的事实，每条一句，最多 $MAX_LINES 条"]
            }

            硬约束：
            1. 每条都必须能在下面的记忆里找到依据。没依据的一律不写。
            2. **禁止**写任何 AI 都有的通用特征（「乐于助人」「注重细节」「善于沟通」）。
            3. **禁止**重复现有画像里已有的内容。
            4. soulDelta 写「它已经长成了什么样」（说话习惯、脾气、踩过的坑、被纠正过什么），
               不是「它应该是什么样」。
            5. openItems 写成「待学 :: 领域 :: 为什么该学」，一条一句。
            6. 某一项确实没有可写的，就给空数组 []。全部没有就给三个空数组。

            【现有角色设定】
            ${soul.roleSetting.take(800).ifBlank { "（空）" }}

            【现有人格画像】
            ${soul.soul.take(1500).ifBlank { "（空，尚未沉淀）" }}

            【现有待学清单】
            ${soul.openItems.take(600).ifBlank { "（空）" }}

            【记忆条目】
            $material
        """.trimIndent()
    }

    /** 解析学习契约输出。JSON 优先，失败则按 `画像:` / `待学:` / `事实:` 前缀行宽松解析。 */
    fun parseEvolution(raw: String): EvolveOutput {
        val json = extractJsonObject(raw)
        if (json != null) {
            val o = runCatching { org.json.JSONObject(json) }.getOrNull()
            if (o != null) {
                return EvolveOutput(
                    soulDelta = readArray(o, "soulDelta"),
                    openItems = readArray(o, "openItems"),
                    facts = readArray(o, "facts"),
                )
            }
        }
        // 宽松兜底：模型没按 JSON 来，就按前缀归类；没前缀的一律当画像增量
        val soul = mutableListOf<String>()
        val open = mutableListOf<String>()
        val facts = mutableListOf<String>()
        raw.lineSequence().map { cleanLine(it) }.filter { it.isNotBlank() }.forEach { line ->
            when {
                line.startsWith("待学") -> open += cleanLine(line.substringAfter("待学").removePrefix("：").removePrefix(":"))
                line.startsWith("事实") -> facts += cleanLine(line.substringAfter("事实").removePrefix("：").removePrefix(":"))
                line.startsWith("画像") -> soul += cleanLine(line.substringAfter("画像").removePrefix("：").removePrefix(":"))
                else -> soul += line
            }
        }
        return EvolveOutput(
            soulDelta = soul.filter { it.length >= 4 }.distinct().take(MAX_LINES),
            openItems = open.filter { it.length >= 4 }.distinct().take(MAX_LINES),
            facts = facts.filter { it.length >= 4 }.distinct().take(MAX_LINES),
        )
    }

    // ══════════════════════════════════════════════════════════════════
    // 三、孵化备忘（写进 incubation 字段，不进提示词）
    // ══════════════════════════════════════════════════════════════════

    /** 把一次蒸馏结果整理成备忘。对照旧版 `buildIncubationMemo`。 */
    fun buildMemo(name: String, draft: IncubateDraft, at: Long = System.currentTimeMillis()): String {
        val ts = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))
        return buildString {
            append("【孵化 $ts · $name】")
            if (draft.roleSetting.isNotBlank()) append("\n角色设定：${draft.roleSetting}")
            if (draft.opening.isNotBlank()) append("\n开场白：${draft.opening}")
            if (draft.chatSetting.isNotBlank()) append("\n聊天设定：${draft.chatSetting}")
            if (draft.voiceSetting.isNotBlank()) append("\n语音设定：${draft.voiceSetting}")
        }
    }

    /** 学习契约产出的备忘（学习计划单列，方便用户在卡片上一眼看到）。 */
    fun buildLearnMemo(output: EvolveOutput, at: Long = System.currentTimeMillis()): String {
        if (output.openItems.isEmpty()) return ""
        val ts = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(at))
        return "📚 学习计划（$ts）\n" + output.openItems.joinToString("\n") { "- $it" }
    }

    /** 追加备忘：旧内容在前，新内容在后；整体超过 [maxChars] 就丢掉最旧的开头。 */
    fun appendMemo(old: String, memo: String, maxChars: Int = 4000): String {
        if (memo.isBlank()) return old
        val merged = if (old.isBlank()) memo else old.trimEnd() + "\n\n" + memo
        return if (merged.length <= maxChars) merged else merged.takeLast(maxChars)
    }

    // ══════════════════════════════════════════════════════════════════
    // 工具
    // ══════════════════════════════════════════════════════════════════

    /** 从模型输出里抠出第一个平衡的 JSON 对象（忽略 ``` 代码块与前后废话）。 */
    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until raw.length) {
            val c = raw[i]
            when {
                esc -> esc = false
                c == '\\' && inStr -> esc = true
                c == '"' -> inStr = !inStr
                inStr -> Unit
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun readArray(o: org.json.JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optString(i, "").trim().takeIf { it.isNotBlank() }
        }.distinct().take(MAX_LINES)
    }

    /** 去掉列表符号 / 编号 / 多余前缀，让沉淀出来的每条都是干净的句子。 */
    private fun cleanLine(line: String): String = line.trim()
        .removePrefix("-").removePrefix("*").removePrefix("·").removePrefix("•")
        .replace(Regex("^\\d+[.、)]\\s*"), "")
        .trim()
}
