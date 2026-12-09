package com.seltran.data

/*
 * 人格自动进化 —— 语义移植自 开源上游 的人格进化（SeltranPersona 的 soul + openItems 沉淀）。
 *
 * ## 为什么需要它
 * 只有静态设定的「人格」永远停在第一天：用户纠正过它什么、它踩过什么坑、两人约定了什么
 * 称呼——这些都不在 roleSetting 里，也不该由用户手动维护。人格要"活着"，就得自己回头看。
 *
 * ## 三条安全铁律（这是自动改写用户数据的代码，必须保守）
 * 1. **绝不覆盖用户手写的内容**。自动生成的部分用 BEGIN/END 标记圈起来，
 *    每次进化只替换标记内的段；标记外一个字都不动。
 * 2. **只写有证据的**。提示词明令禁止写"乐于助人""专业严谨"这类任何 AI 都有的空壳，
 *    也禁止写对话里没发生过的推测。宁可输出"无"也不许编。
 * 3. **节流到不可能失控**。轮数达标 + 距上次够久才跑；条数上限 30，超出丢最旧。
 *
 * 与 UI 完全解耦：调用方注入 complete 函数（ChatViewModel 传 client::complete），
 * 便于单测，也避免本文件依赖网络层。
 */

/** 自动沉淀段的起止标记（用户可在编辑器里直接看到并手动改）。 */
private const val AUTO_BEGIN = "<!-- 自动沉淀开始（进化引擎写入，可手动编辑） -->"
private const val AUTO_END = "<!-- 自动沉淀结束 -->"

/** 自动段最多保留多少条，超出丢最旧的（防人格画像无限膨胀吃掉上下文）。 */
private const val MAX_AUTO_LINES = 30

/** 一次进化最多新增多少条。 */
private const val MAX_NEW_LINES = 6

object SoulEvolution {

    /**
     * 是否该跑一次进化。
     *
     * @param now 当前时间（测试可注入）。
     */
    fun shouldEvolve(soul: SoulCard, now: Long = System.currentTimeMillis()): Boolean {
        if (!soul.evolutionEnabled) return false
        if (soul.evolutionTurnCount < soul.evolutionTurnsPerCheck.coerceAtLeast(2)) return false
        val minGapMs = soul.evolutionMinIntervalHours.coerceAtLeast(1) * 3600_000L
        // 从未进化过（evolutionAt=0）→ 立刻可以跑；否则按间隔节流
        return soul.evolutionAt <= 0L || now - soul.evolutionAt >= minGapMs
    }

    /** 取出人格画像里自动沉淀段的内容（不含标记）。没有标记时返回空串。 */
    fun extractAuto(soulText: String): String {
        val b = soulText.indexOf(AUTO_BEGIN)
        if (b < 0) return ""
        val e = soulText.indexOf(AUTO_END, b)
        if (e < 0) return ""
        return soulText.substring(b + AUTO_BEGIN.length, e).trim()
    }

    /** 去掉自动沉淀段，只留用户手写的部分。 */
    fun stripAuto(soulText: String): String {
        val b = soulText.indexOf(AUTO_BEGIN)
        if (b < 0) return soulText
        val e = soulText.indexOf(AUTO_END, b)
        if (e < 0) return soulText.substring(0, b)
        return (soulText.substring(0, b) + soulText.substring(e + AUTO_END.length)).trim()
    }

    /** 把自动段拼回人格画像（替换旧的自动段，保留用户手写部分）。 */
    fun composeSoul(soulText: String, autoLines: List<String>): String {
        val manual = stripAuto(soulText).trim()
        if (autoLines.isEmpty()) return manual
        val block = buildString {
            appendLine(AUTO_BEGIN)
            autoLines.forEach { appendLine(it.trim()) }
            append(AUTO_END)
        }
        return if (manual.isBlank()) block else manual + "\n\n" + block
    }

    /**
     * 从模型输出里解析出可沉淀的条目。
     *
     * 容错：模型常会自作多情加前言、加编号、加 `·`；这里统一剥成纯文本行，
     * 丢掉空行与明显是前言/结语的行。全部丢弃时返回空 list（= 这次没有值得沉淀的）。
     */
    fun parseItems(raw: String): List<String> {
        val junkMarkers = listOf("无", "没有", "暂无", "无需", "以上", "以下是", "总结", "说明")
        return raw.lineSequence()
            .map { it.trim() }
            .map { line ->
                line.removePrefix("-").removePrefix("*").removePrefix("·").removePrefix("•")
                    .trim()
                    .replace(Regex("^\\d+[.、)]\\s*"), "")
                    .trim()
            }
            .filter { it.length >= 6 }
            // 模型只输出"无"表示这次没东西可沉淀
            .filterNot { it == "无" || it == "没有" }
            .filterNot { line -> junkMarkers.any { m -> line.length <= 12 && line.startsWith(m) } }
            .distinct()
            .take(MAX_NEW_LINES)
            .toList()
    }

    /** 进化用的提示词。刻意短，且把「不许写空壳」写成硬约束。 */
    fun buildPrompt(soul: SoulCard, digest: String): String = buildString {
        appendLine("你是人格沉淀引擎。下面是一个 AI 人格「${soul.name}」的现有画像，以及它最近与用户的真实对话摘录。")
        appendLine("任务：从对话里提炼「这个人格身上**新长出来的**东西」。")
        appendLine()
        appendLine("硬约束：")
        appendLine("1. 只写对话里**真实发生过**的：用户纠正过它什么、它踩过什么坑、两人的默契/称呼/约定、它表现出的脾气。")
        appendLine("2. 每条都必须能对应到具体对话证据。没有证据的一律不写。")
        appendLine("3. **禁止**写通用助手特征（\"乐于助人\"\"专业严谨\"\"注重细节\"）——任何 AI 都有，不是这个人格长出来的。")
        appendLine("4. **禁止**重复现有画像里已有的内容。")
        appendLine("5. 每条一句话，以 `· ` 开头。最多 $MAX_NEW_LINES 条。")
        appendLine("6. 如果这次对话没有任何值得沉淀的东西，**只输出一行**：无")
        appendLine("7. 只输出条目本身，不要前言、不要标题、不要结语、不要解释你在做什么。")
        appendLine()
        val manual = stripAuto(soul.soul).trim()
        if (manual.isNotBlank()) {
            appendLine("【现有画像（用户手写部分，不要重复它）】")
            appendLine(manual.take(1200))
            appendLine()
        }
        val auto = extractAuto(soul.soul).trim()
        if (auto.isNotBlank()) {
            appendLine("【已自动沉淀过的（不要再重复）】")
            appendLine(auto.take(1200))
            appendLine()
        }
        appendLine("【最近的对话摘录】")
        appendLine(digest.take(4000))
    }

    /**
     * 执行一次进化。
     *
     * @param digest 最近对话的压缩摘录（调用方负责裁剪与脱敏）。
     * @param complete LLM 单轮补全（由调用方注入网络实现）。
     * @return 进化后的 SoulCard；条件不满足 / 模型认为无可沉淀 / 调用失败时返回 null。
     */
    suspend fun evolve(
        soul: SoulCard,
        digest: String,
        complete: suspend (String) -> String?,
        now: Long = System.currentTimeMillis(),
    ): SoulCard? {
        if (!shouldEvolve(soul, now)) return null
        if (digest.isBlank()) return null
        val raw = runCatching { complete(buildPrompt(soul, digest)) }.getOrNull() ?: return null
        val fresh = parseItems(raw)
        // 模型认为没东西可沉淀 → 只更新计数与时间戳，画像不动。
        // 这一步必须做，否则轮数永远不归零 → 每轮都去问一次模型，白烧 token。
        if (fresh.isEmpty()) {
            return soul.copy(evolutionAt = now, evolutionTurnCount = 0)
        }
        val oldAuto = extractAuto(soul.soul).lineSequence()
            .map { it.trim() }.filter { it.isNotBlank() }.toList()
        // 旧条目在前、新条目在后：超上限时丢最旧的（人格也该淡忘）
        val merged = (oldAuto + fresh).distinct().takeLast(MAX_AUTO_LINES)
        return soul.copy(
            soul = composeSoul(soul.soul, merged),
            soulUpdatedAt = now,
            evolutionAt = now,
            evolutionTurnCount = 0,
        )
    }
}
