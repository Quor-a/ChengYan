package com.seltran.kaleidobox.samples

import com.seltran.kaleidobox.core.model.KValue
import com.seltran.kaleidobox.core.util.Json
import kotlin.random.Random

/**
 * 世界书条目 —— 对齐 SillyTavern World Info / Lorebook 的语义。
 * 世界书不是"卡片仓库"，而是一套**按关键词把内容动态注入提示词**的引擎：
 * 扫描聊天文本 → 命中关键词 → 按顺序/权重把条目内容拼进发给 AI 的上下文。
 */
data class LoreEntry(
    val id: String,
    /** 备注/标题（不参与触发，仅供人看）。 */
    val comment: String = "",
    /** 主关键词：命中任意一个即"主触发"。 */
    val keys: List<String> = emptyList(),
    /** 次关键词：配合 [logic] 做叠加/排除。 */
    val secondaryKeys: List<String> = emptyList(),
    /** AND_ANY | AND_ALL | NOT_ANY | NOT_ALL。 */
    val logic: String = "AND_ANY",
    /** 命中后注入的正文。 */
    val content: String = "",
    /** 插入顺序：数值越大越靠后（对输出影响更大）。 */
    val order: Int = 100,
    /** 插入深度（0 = 提示词最底部）。 */
    val depth: Int = 4,
    /** BEFORE_CHAR | AFTER_CHAR | AT_DEPTH。 */
    val position: String = "BEFORE_CHAR",
    /** 同组竞争时的权重。 */
    val weight: Int = 100,
    /** 常驻：无需关键词，始终激活。 */
    val constant: Boolean = false,
    /** 触发概率（0-100），用于随机事件。 */
    val probability: Int = 100,
    /** 包含组：同组多条同时命中时只保留一条。 */
    val group: String = "",
    val enabled: Boolean = true,
    /** 关键词是否区分大小写。 */
    val caseSensitive: Boolean = false,
    /** 关键词是否按正则解释。 */
    val regex: Boolean = false,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "comment" to comment,
        "keys" to keys, "secondaryKeys" to secondaryKeys,
        "logic" to logic, "content" to content,
        "order" to order, "depth" to depth, "position" to position,
        "weight" to weight, "constant" to constant, "probability" to probability,
        "group" to group, "enabled" to enabled,
        "caseSensitive" to caseSensitive, "regex" to regex,
    )
}

/**
 * 世界书引擎：解析 / 序列化 / 扫描激活 / 拼装注入文本。
 * 纯 Kotlin、无宿主依赖，供"世界书"插件（编辑与测试）与"AI 助手"插件（实际注入）共用。
 */
object LorebookEngine {

    private val LOGICS = listOf("AND_ANY", "AND_ALL", "NOT_ANY", "NOT_ALL")

    // ---------------------------------------------------------------- 解析

    /**
     * 解析世界书。真实世界里至少有四种落盘格式，全都得认，否则「导入」形同虚设：
     *  1. 本插件自己的格式：顶层数组 `[{...}, {...}]`；
     *  2. SillyTavern 世界书导出：`{"entries": {"0": {...}, "1": {...}}}`（键是序号字符串）；
     *  3. 角色卡 V2 内嵌书：`{"spec":"chara_card_v2","data":{"character_book":{"entries":[...]}}}`；
     *  4. 单条对象 / 任意含对象数组的包装（第三方工具导出）。
     */
    fun parse(raw: String?): List<LoreEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parse(raw) }.getOrNull() ?: return emptyList()
        return collect(root)
    }

    private fun collect(root: Any?): List<LoreEntry> {
        if (root is List<*>) {
            return root.mapNotNull { m -> (m as? Map<*, *>)?.let { fromMap(it) } }
        }
        val obj = root as? Map<*, *> ?: return emptyList()
        fun fromAny(v: Any?): List<LoreEntry> = when (v) {
            is List<*> -> v.mapNotNull { m -> (m as? Map<*, *>)?.let { fromMap(it) } }
            is Map<*, *> -> v.values.mapNotNull { m -> (m as? Map<*, *>)?.let { fromMap(it) } }
            else -> emptyList()
        }
        // SillyTavern：entries 是「序号 → 条目」的对象
        fromAny(obj["entries"]).let { if (it.isNotEmpty()) return it }
        // 角色卡 V2：data.character_book.entries
        val data = obj["data"] as? Map<*, *>
        val book = (data?.get("character_book") ?: obj["character_book"]) as? Map<*, *>
        if (book != null) {
            fromAny(book["entries"]).let { if (it.isNotEmpty()) return it }
        }
        // 单条
        if (obj.containsKey("keys") || obj.containsKey("key") || obj.containsKey("content")) {
            return listOf(fromMap(obj))
        }
        // 兜底：包里第一个「对象数组」
        obj.values.forEach { v ->
            if (v is List<*> && v.any { it is Map<*, *> }) {
                fromAny(v).let { if (it.isNotEmpty()) return it }
            }
        }
        return emptyList()
    }

    /**
     * 导出成 SillyTavern 世界书格式 —— 别人能直接吃这份文件，我们也还能原样导回来。
     * 字段名与取值都按 ST（World Info）原样：key / keysecondary / selectiveLogic / disable …
     */
    fun serializeForSillyTavern(list: List<LoreEntry>): String {
        val entries = list.withIndex().associate { (i, e) ->
            i.toString() to mapOf(
                "uid" to i,
                "key" to e.keys,
                "keysecondary" to e.secondaryKeys,
                "comment" to e.comment,
                "content" to e.content,
                "constant" to e.constant,
                "vectorized" to false,
                "selective" to e.secondaryKeys.isNotEmpty(),
                "selectiveLogic" to when (e.logic) {
                    "NOT_ALL" -> 1; "NOT_ANY" -> 2; "AND_ALL" -> 3; else -> 0
                },
                "addMemo" to true,
                "order" to e.order,
                "position" to when (e.position) { "AFTER_CHAR" -> 1; "AT_DEPTH" -> 4; else -> 0 },
                "disable" to !e.enabled,
                "excludeRecursion" to false,
                "preventRecursion" to false,
                "delayUntilRecursion" to 0,
                "probability" to e.probability,
                "useProbability" to (e.probability < 100),
                "depth" to e.depth,
                "group" to e.group,
                "groupOverride" to false,
                "groupWeight" to e.weight,
                "scanDepth" to null,
                "caseSensitive" to e.caseSensitive,
                "matchWholeWords" to false,
                "useGroupScoring" to null,
                "automationId" to "",
                "role" to null,
                "sticky" to 0,
                "cooldown" to 0,
                "delay" to 0,
                "displayIndex" to i,
            )
        }
        return Json.write(mapOf("entries" to entries))
    }

    /**
     * 把一条（来自 JSON / 状态的）Map 还原成 [LoreEntry]。
     *
     * 字段名同时认三套写法，因为真实文件来自不同工具：
     *  - 本插件：`keys / secondaryKeys / logic / position(BEFORE_CHAR…)`；
     *  - SillyTavern：`key / keysecondary / selectiveLogic(0..3) / position(0..4) / disable`；
     *  - 角色卡 V2：`keys / secondary_keys / enabled / insertion_order`。
     * 缺字段一律用默认值兜底，绝不让一条脏数据把整次导入炸掉。
     */
    fun fromMap(m: Map<*, *>): LoreEntry {
        fun str(vararg keys: String, d: String): String {
            keys.forEach { k -> m[k]?.toString()?.takeIf { it != "null" }?.let { return it } }
            return d
        }
        fun int(vararg keys: String, d: Int): Int {
            keys.forEach { k ->
                m[k]?.toString()?.takeIf { it != "null" }?.toDoubleOrNull()?.let { return it.toInt() }
            }
            return d
        }
        fun bool(vararg keys: String, d: Boolean): Boolean {
            keys.forEach { k ->
                val v = m[k] ?: return@forEach
                return when (v) {
                    is Boolean -> v
                    is Number -> v.toInt() != 0
                    else -> v.toString().equals("true", true) || v.toString() == "1"
                }
            }
            return d
        }
        fun strsOf(vararg names: String): List<String> {
            names.forEach { k ->
                val v = m[k] ?: return@forEach
                val list = if (v is List<*>) v.mapNotNull { it?.toString() }
                else v.toString().split(",", "，")
                val cleaned = list.map { it.trim() }.filter { it.isNotEmpty() }
                if (cleaned.isNotEmpty()) return cleaned
            }
            return emptyList()
        }

        val extRegex = ((m["extensions"] as? Map<*, *>)?.get("regex") as? String)?.isNotBlank() == true
        val logicRaw = str("logic", d = "")
        val logic = if (logicRaw in LOGICS) logicRaw else when (int("selectiveLogic", d = 0)) {
            1 -> "NOT_ALL"
            2 -> "NOT_ANY"
            3 -> "AND_ALL"
            else -> "AND_ANY"
        }
        val posRaw = str("position", d = "")
        val position = if (posRaw.any { it.isLetter() }) posRaw.uppercase() else when (int("position", d = 0)) {
            1 -> "AFTER_CHAR"
            2, 3, 4 -> "AT_DEPTH"
            else -> "BEFORE_CHAR"
        }
        val prob = int("probability", d = 100)
        val uid = str("uid", d = "")

        return LoreEntry(
            id = str("id", d = "").ifBlank {
                if (uid.isNotBlank()) "wb_st_$uid" else "wb_${System.currentTimeMillis()}_${(0..9999).random()}"
            },
            comment = str("comment", "name", "title", "memo", d = ""),
            keys = strsOf("keys", "key", "keywords"),
            secondaryKeys = strsOf("secondaryKeys", "keysecondary", "secondary_keys", "secondary"),
            logic = logic,
            content = str("content", "text", "body", d = ""),
            order = int("order", "insertion_order", "insertionOrder", d = 100),
            depth = int("depth", d = 4),
            position = position,
            weight = int("weight", "groupWeight", d = 100),
            constant = bool("constant", "always", d = false),
            probability = if (bool("useProbability", d = true)) prob.coerceIn(0, 100) else 100,
            group = str("group", d = ""),
            enabled = if (m.containsKey("disable")) !bool("disable", d = false) else bool("enabled", d = true),
            caseSensitive = bool("caseSensitive", "case_sensitive", d = false),
            regex = extRegex || bool("regex", "useRegex", d = false),
        )
    }

    fun serialize(list: List<LoreEntry>): String =
        Json.write(KValue.of(list.map { it.toMap() }))

    // ---------------------------------------------------------------- 扫描

    /** 一次激活判定的结果。 */
    data class Hit(val entry: LoreEntry, val matched: List<String>)

    /**
     * 扫描 [text]，返回被激活的条目（已做包含组互斥与排序）。
     * @param recursion 是否开启递归激活（被激活条目的正文再次参与扫描）。
     */
    fun scan(entries: List<LoreEntry>, text: String, recursion: Boolean = true): List<Hit> {
        val active = LinkedHashMap<String, Hit>()
        var buffer = text
        var pass = 0
        val maxPass = if (recursion) 3 else 1

        while (pass < maxPass) {
            var added = false
            entries.filter { it.enabled && it.id !in active }.forEach { e ->
                val hit = match(e, buffer)
                if (hit != null) {
                    active[e.id] = hit
                    added = true
                    if (recursion) buffer = buffer + "\n" + e.content
                }
            }
            if (!added) break
            pass++
        }
        return resolveGroups(active.values.toList())
    }

    /** 单条匹配：常驻直接命中；否则主关键词 + 次关键词逻辑 + 概率。 */
    private fun match(e: LoreEntry, text: String): Hit? {
        if (e.probability <= 0) return null
        if (e.probability < 100 && Random.nextInt(100) >= e.probability) return null

        if (e.constant) return Hit(e, listOf("(常驻)"))

        val matched = e.keys.filter { contains(text, it, e) }
        if (matched.isEmpty()) return null

        val sec = e.secondaryKeys
        val secMatched = sec.filter { contains(text, it, e) }
        val ok = when (e.logic) {
            "AND_ALL" -> sec.all { contains(text, it, e) }
            "NOT_ANY" -> secMatched.isEmpty()
            "NOT_ALL" -> secMatched.size < sec.size
            else -> sec.isEmpty() || secMatched.isNotEmpty() // AND_ANY
        }
        return if (ok) Hit(e, matched) else null
    }

    private fun contains(text: String, key: String, e: LoreEntry): Boolean {
        if (key.isBlank()) return false
        return if (e.regex) {
            runCatching {
                val opts = if (e.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
                Regex(key, opts).containsMatchIn(text)
            }.getOrDefault(false)
        } else {
            text.contains(key, ignoreCase = !e.caseSensitive)
        }
    }

    /**
     * 包含组互斥：同一组内只保留权重最高的一条（权重相同取 order 更大者）。
     */
    private fun resolveGroups(hits: List<Hit>): List<Hit> {
        val byGroup = LinkedHashMap<String, Hit>()
        val out = mutableListOf<Hit>()
        hits.forEach { h ->
            val g = h.entry.group
            if (g.isBlank()) {
                out += h
            } else {
                val cur = byGroup[g]
                val better = cur == null ||
                    h.entry.weight > cur.entry.weight ||
                    (h.entry.weight == cur.entry.weight && h.entry.order > cur.entry.order)
                if (better) byGroup[g] = h
            }
        }
        return (out + byGroup.values).sortedBy { it.entry.order }
    }

    // ---------------------------------------------------------------- 注入

    /**
     * 把激活条目拼成注入文本。
     * @param budget 字符预算上限（超出则按 order 从后往前丢弃低优先级条目）。
     */
    fun buildInjection(hits: List<Hit>, budget: Int = 4000): String {
        var used = 0
        val kept = mutableListOf<LoreEntry>()
        // order 大的影响更大，优先保留
        hits.sortedByDescending { it.entry.order }.forEach { h ->
            val len = h.entry.content.length
            if (used + len <= budget) { kept += h.entry; used += len }
        }
        if (kept.isEmpty()) return ""
        // 拼接顺序按 lorebook 的语义：BEFORE_CHAR → AT_DEPTH → AFTER_CHAR，同层再按 order。
        // 以前只管 order，把「插在角色设定之后」的条目排到了最前面，模型读到的语境是反的。
        val rank = mapOf("BEFORE_CHAR" to 0, "AT_DEPTH" to 1, "AFTER_CHAR" to 2)
        return buildString {
            appendLine("[世界书]")
            kept.sortedWith(
                compareBy({ rank[it.position] ?: 1 }, { it.order }),
            ).forEach { e ->
                if (e.comment.isNotBlank()) appendLine("· ${e.comment}")
                appendLine(e.content)
            }
        }.trim()
    }
}
