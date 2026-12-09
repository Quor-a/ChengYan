package com.seltran.kaleidobox.samples

import com.seltran.kaleidobox.core.engine.InvokeContext
import com.seltran.kaleidobox.core.engine.KaleidoToolkit
import com.seltran.kaleidobox.core.engine.ToolkitHost
import com.seltran.kaleidobox.core.model.KValue
import com.seltran.kaleidobox.core.ui.*
import com.seltran.kaleidobox.core.util.Json

/**
 * 真能力插件：世界书（World Info / Lorebook，完整 app）。
 *
 * 世界书的本质是**按关键词把条目正文动态注入 AI 提示词**，不是"卡片仓库"：
 * 对话文本进来 → 命中关键词 → 按 position/order 排好 → 拼成一段 [世界书] 上下文。
 *
 * 本插件提供：
 *   - 条目列表（搜索、排序、启用开关、复制、删除）；
 *   - 完整条目编辑：主/次关键词、触发逻辑(AND_ANY/AND_ALL/NOT_ANY/NOT_ALL)、正文、
 *     插入顺序、插入深度、插入位置、权重、触发概率、包含组、常驻、区分大小写、正则关键词；
 *   - 「测试扫描」：输入一段文本，实时看到哪些条目被激活、以及最终注入的上下文；
 *   - 导入三条路：**从文件**（系统文件选择器，经运行器回灌）、**从链接**（https 下载）、剪贴板；
 *   - 导出：SillyTavern 世界书格式（别的工具能直接吃，我们也能原样导回来）。
 *
 * 解析认三套字段命名（本插件 / SillyTavern `entries.{uid}` / 角色卡 V2 `data.character_book`），
 * 见 [LorebookEngine.parse]。
 * 条目持久化在包私有 KV（[data.kv]）；AI 助手插件经宿主 [worldbook.entries] 读取后注入对话。
 */
class WorldBookToolkit : KaleidoToolkit {

    private var host: ToolkitHost? = null

    override fun attach(host: ToolkitHost) { this.host = host }

    private val kvKey = "worldbook_entries"
    private val logics = listOf("AND_ANY", "AND_ALL", "NOT_ANY", "NOT_ALL")

    override fun invoke(fn: String, args: KValue, ctx: InvokeContext): KValue = when (fn) {
        "about_worldbook" -> KValue.Str("世界书：按关键词把条目内容动态注入 AI 提示词（Lorebook），含测试扫描与注入预览。")
        "render" -> KValue.Str(Json.write(UiCodec.encode(buildUi(args))))
        "onAction" -> handleAction(args)
        else -> KValue.fail("E_NO_FN", "未知函数: $fn")
    }

    // ---------------------------------------------------------------- 持久化

    private fun loadFromKv(): List<LoreEntry> {
        val r = host?.call("data.kv", KValue.obj("op" to "get", "key" to kvKey)) ?: KValue.Null
        return LorebookEngine.parse((r as? KValue.Str)?.value)
    }

    private fun persist(list: List<LoreEntry>) {
        host?.call(
            "data.kv",
            KValue.obj("op" to "set", "key" to kvKey, "value" to LorebookEngine.serialize(list)),
        )
    }

    // ---------------------------------------------------------------- 状态工具

    private fun entriesOf(state: Map<String, Any?>): List<LoreEntry> {
        val raw = state["entries"] as? List<*> ?: return loadFromKv()
        return raw.mapNotNull { it as? Map<*, *> }.map { LorebookEngine.fromMap(it) }
    }

    private fun toState(list: List<LoreEntry>): List<Map<String, Any?>> = list.map { it.toMap() }

    private fun s(state: Map<String, Any?>, k: String) = (state[k] as? String) ?: ""

    /** 当前搜索过滤后可见的条目（"全部启用/停用"只作用于它们）。 */
    private fun visible(entries: List<LoreEntry>, query: String): List<LoreEntry> =
        if (query.isBlank()) entries else entries.filter {
            it.comment.contains(query, true) || it.content.contains(query, true) ||
                it.keys.any { k -> k.contains(query, true) }
        }

    private fun allEnabled(list: List<LoreEntry>): Boolean = list.isNotEmpty() && list.all { it.enabled }
    private fun b(state: Map<String, Any?>, k: String) = state[k] == true

    private fun splitKeys(v: String): List<String> =
        v.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * 三条导入路径（剪贴板 / 文件 / 链接）共用的合并规则。
     * @return (合并后的完整列表, 本次新导入条数)；解析不出任何条目时返回 null。
     */
    private fun importOf(raw: String?, existing: List<LoreEntry>): Pair<List<LoreEntry>, Int>? {
        val incoming = LorebookEngine.parse(raw)
        if (incoming.isEmpty()) return null
        val ids = existing.map { it.id }.toHashSet()
        val out = existing.toMutableList()
        incoming.forEachIndexed { i, e ->
            out.add(if (e.id in ids) e.copy(id = "wb_" + System.currentTimeMillis() + "_" + i) else e)
        }
        return out to incoming.size
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(args: KValue): UiNode {
        val state = SamplesUi.readState(args)
        val tab = s(state, "tab").ifBlank { "list" }
        val query = s(state, "query")
        val entries = entriesOf(state)
        val sort = s(state, "sort").ifBlank { "order" }
        val filtered = visible(entries, query)
        // 排序只在显示层做，不动落盘顺序：顺序(order) 是世界书的语义字段，改了会影响注入优先级
        val shown = when (sort) {
            "name" -> filtered.sortedBy { it.comment.ifBlank { it.keys.firstOrNull() ?: "" } }
            "enabled" -> filtered.sortedWith(compareByDescending<LoreEntry> { it.enabled }.thenBy { it.order })
            "weight" -> filtered.sortedWith(compareByDescending<LoreEntry> { it.weight }.thenBy { it.order })
            else -> filtered.sortedBy { it.order }
        }
        val enabledCount = entries.count { it.enabled }

        val content = buildList<UiNode> {
            add(
                SamplesUi.segments(
                    "tab",
                    listOf("tab_list" to "条目列表", "tab_edit" to "编辑", "tab_test" to "测试扫描"),
                    "tab_$tab",
                )
            )
            when (tab) {
                "edit" -> addAll(editTab(state))
                "test" -> addAll(testTab(state, entries))
                else -> addAll(listTab(state, entries, shown, enabledCount, query, sort))
            }
        }
        return SamplesUi.scrollPage("root", content = content)
    }

    // ---- 列表 ----

    private fun listTab(
        state: Map<String, Any?>,
        all: List<LoreEntry>,
        shown: List<LoreEntry>,
        enabledCount: Int,
        query: String,
        sort: String,
    ): List<UiNode> = buildList {
        add(
            SamplesUi.field(
                "query", "搜索备注 / 关键词 / 正文", Bound.Ref("query"), Action.of("query"),
                singleLine = true, minH = 52, gap = 8,
            )
        )
        val sortLabel = when (sort) {
            "name" -> "名称"; "enabled" -> "启用"; "weight" -> "权重"; else -> "顺序"
        }
        add(
            SamplesUi.chipRow(
                "tools",
                listOf(
                    // 主操作（新建）也放进工具条、用深墨实心表达优先级 ——
                    // 不再单独占一整行大按钮，页面竖向节奏才不会被一根黑条打断
                    SamplesUi.chip("new", "＋ 新建", on = true),
                    SamplesUi.chip("pickFile", "从文件导入"),
                    SamplesUi.chip("toggleUrl", "从链接导入", on = b(state, "showUrl")),
                    SamplesUi.chip("export", "导出"),
                    SamplesUi.chip("importClip", "剪贴板"),
                    SamplesUi.chip("sort", "排序 · $sortLabel"),
                    SamplesUi.chip(
                        "allToggle",
                        if (allEnabled(shown)) "全部停用" else "全部启用",
                        gap = 0,
                    ),
                ),
            )
        )
        // 「从链接导入」展开后就是一行地址 + 一个下载键：链接必须 https（宿主只放行 https）
        if (b(state, "showUrl")) {
            add(
                SamplesUi.field(
                    "importUrl", "世界书 JSON 的 https 链接", Bound.Ref("importUrl"),
                    Action.of("importUrl"), singleLine = true, minH = 52, gap = 6,
                )
            )
            add(
                SamplesUi.chipRow(
                    "url_act",
                    listOf(
                        SamplesUi.chip("fetchUrl", "下载并导入", on = true),
                        SamplesUi.chip("toggleUrl", "收起", gap = 0),
                    ),
                )
            )
        }
        add(
            SamplesUi.caption(
                "count",
                "共 ${all.size} 条 · 启用 $enabledCount · 显示 ${shown.size}" +
                    if (query.isBlank()) "" else " · 关键字「$query」",
            )
        )
        val msg = s(state, "importMsg")
        if (msg.isNotBlank()) add(SamplesUi.hint("imsg", msg))
        if (shown.isEmpty()) {
            add(SamplesUi.hint("empty", "还没有条目。点上面「＋ 新建」写第一条；关键词命中时它的正文会被注入 AI 上下文。"))
        }
        shown.forEach { e -> add(entryCard(e)) }
    }

    /** 条目卡：标题 / 元信息 / 正文预览 / 四个动作各占四分之一。 */
    private fun entryCard(e: LoreEntry): UiNode {
        val title = if (e.constant) "常驻 · " + e.comment.ifBlank { "(无备注)" }
        else e.keys.joinToString(" / ").ifBlank { "(无关键词)" }
        val meta = buildString {
            append("逻辑 ${e.logic} · 顺序 ${e.order} · 权重 ${e.weight} · 概率 ${e.probability}%")
            if (e.group.isNotBlank()) append(" · 组 ${e.group}")
            if (e.regex) append(" · 正则")
            if (e.caseSensitive) append(" · 区分大小写")
        }
        return UiNode.Box(
            "e_${e.id}",
            modifier = Mod(
                width = Size.Fill, background = SamplesUi.C.surface, cornerRadius = 12,
                padding = Edges.all(12), margin = Edges(0, 0, 0, 8),
            ),
            children = listOf(
                UiNode.Column(
                    "ec_${e.id}",
                    children = listOf(
                        UiNode.Row(
                            "eh_${e.id}",
                            modifier = Mod(width = Size.Fill),
                            children = listOf(
                                UiNode.Text(
                                    "et_${e.id}", Bound.Lit(title), TypeStyle.BODY,
                                    color = SamplesUi.C.ink, maxLines = 1,
                                    modifier = Mod(weight = 1f),
                                ),
                                UiNode.Text(
                                    "es_${e.id}",
                                    Bound.Lit(if (e.enabled) "已启用" else "已停用"),
                                    TypeStyle.CAPTION,
                                    color = if (e.enabled) SamplesUi.C.ok else SamplesUi.C.muted,
                                ),
                            ),
                        ),
                        UiNode.Text(
                            "em_${e.id}", Bound.Lit(meta), TypeStyle.CAPTION, color = SamplesUi.C.ink3,
                            maxLines = 2, modifier = Mod(padding = Edges(0, 2, 0, 0)),
                        ),
                        UiNode.Text(
                            "eb_${e.id}",
                            Bound.Lit(e.content.ifBlank { "（正文为空，命中后不会注入任何内容）" }),
                            TypeStyle.CAPTION, color = SamplesUi.C.ink2, maxLines = 3,
                            modifier = Mod(padding = Edges(0, 6, 0, 0)),
                        ),
                        entryActions(e),
                    ),
                )
            ),
        )
    }

    private fun entryActions(e: LoreEntry): UiNode = UiNode.Row(
        "ar_${e.id}",
        modifier = Mod(width = Size.Fill, padding = Edges(0, 10, 0, 0)),
        children = listOf(
            cell("ed_${e.id}", "编辑", Action.of("edit", "id" to e.id), Edges(0, 0, 3, 0)),
            cell("dup_${e.id}", "复制", Action.of("dup", "id" to e.id), Edges(3, 0, 3, 0)),
            cell("tg_${e.id}", if (e.enabled) "停用" else "启用", Action.of("toggle", "id" to e.id), Edges(3, 0, 3, 0)),
            cell("dl_${e.id}", "删除", Action.of("del", "id" to e.id), Edges(3, 0, 0, 0)),
        ),
    )

    /** 四宫格里的一个动作：等分槽位 + 撑满按钮。 */
    private fun cell(id: String, label: String, action: Action, pad: Edges): UiNode = UiNode.Box(
        "bx_$id",
        modifier = Mod(weight = 1f, padding = pad),
        children = listOf(
            UiNode.Button(
                id, Bound.Lit(label), action,
                variant = UiNode.Button.Variant.TONAL,
                modifier = Mod(width = Size.Fill, minHeight = 34),
            )
        ),
    )

    // ---- 编辑 ----

    private fun editTab(state: Map<String, Any?>): List<UiNode> = buildList {
        val editing = s(state, "editingId")
        add(
            SamplesUi.section(
                "eh",
                if (editing.isBlank()) "新建条目" else "编辑条目",
            )
        )
        add(SamplesUi.field("dComment", "备注 / 标题（不参与触发）", Bound.Ref("dComment"), Action.of("dComment"), minH = 48, gap = 8))
        add(SamplesUi.field("dKeys", "主关键词（逗号分隔，命中任一即触发）", Bound.Ref("dKeys"), Action.of("dKeys"), minH = 48, gap = 8))
        add(SamplesUi.field("dSec", "次关键词（配合逻辑，可留空）", Bound.Ref("dSec"), Action.of("dSec"), minH = 48, gap = 8))

        add(SamplesUi.caption("lg", "触发逻辑", top = 2))
        add(
            SamplesUi.chipRow(
                "logic",
                logics.mapIndexed { i, lg ->
                    SamplesUi.chip(
                        "lg_$lg", lg, Action.of("setLogic", "value" to lg),
                        on = lg == (s(state, "dLogic").ifBlank { "AND_ANY" }),
                        gap = if (i == logics.lastIndex) 0 else 6,
                    )
                },
            )
        )

        add(SamplesUi.field("dContent", "正文（命中后注入的内容）", Bound.Ref("dContent"), Action.of("dContent"), singleLine = false, minH = 96, gap = 8))

        add(SamplesUi.caption("num_sec", "数值", top = 2))
        add(
            UiNode.Row(
                "nums1",
                modifier = Mod(width = Size.Fill),
                children = listOf(
                    numCell("dOrder", "顺序", Bound.Ref("dOrder"), Action.of("dOrder"), Edges(0, 0, 3, 0)),
                    numCell("dWeight", "权重", Bound.Ref("dWeight"), Action.of("dWeight"), Edges(3, 0, 0, 0)),
                ),
            )
        )
        add(
            UiNode.Row(
                "nums2",
                modifier = Mod(width = Size.Fill, padding = Edges(0, 6, 0, 0)),
                children = listOf(
                    numCell("dDepth", "深度", Bound.Ref("dDepth"), Action.of("dDepth"), Edges(0, 0, 3, 0)),
                    numCell("dProb", "概率 %", Bound.Ref("dProb"), Action.of("dProb"), Edges(3, 0, 0, 0)),
                ),
            )
        )
        add(SamplesUi.field("dGroup", "包含组（同组互斥，可留空）", Bound.Ref("dGroup"), Action.of("dGroup"), minH = 48, gap = 10))

        add(SamplesUi.caption("tg_sec", "开关", top = 2))
        add(SamplesUi.toggle("dConstant", "常驻（无条件注入）", b(state, "dConstant")))
        add(SamplesUi.toggle("dRegex", "正则关键词", b(state, "dRegex")))
        add(SamplesUi.toggle("dCase", "区分大小写", b(state, "dCase")))
        add(SamplesUi.toggle("dEnabled", "启用", b(state, "dEnabled"), bottom = 10))

        add(SamplesUi.cta("save", if (editing.isBlank()) "创建条目" else "保存修改"))
        if (editing.isNotBlank()) add(SamplesUi.link("cancel", "← 取消编辑，回列表"))
    }

    private fun numCell(id: String, label: String, value: Bound<String>, action: Action, pad: Edges): UiNode =
        UiNode.Box(
            "nbx_$id",
            modifier = Mod(weight = 1f, padding = pad),
            children = listOf(
                UiNode.TextField(
                    id, value, action, label = label, singleLine = true,
                    keyboard = UiNode.TextField.Keyboard.NUMBER,
                    modifier = Mod(width = Size.Fill),
                )
            ),
        )

    // ---- 测试 ----

    private fun testTab(state: Map<String, Any?>, entries: List<LoreEntry>): List<UiNode> = buildList {
        val hits = (state["hits"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        val injection = s(state, "injection")
        add(SamplesUi.hint("th", "粘一段对话或场景文本，看哪些条目会被关键词激活、最终注入什么内容。"))
        add(SamplesUi.field("testText", "测试文本", Bound.Ref("testText"), Action.of("testText"), singleLine = false, minH = 90, gap = 8))
        add(SamplesUi.cta("test", "扫描"))
        add(SamplesUi.caption("c", "启用条目 ${entries.count { it.enabled }} / ${entries.size}", top = 2))
        if (hits.isEmpty()) {
            add(SamplesUi.hint("nh", "还没有扫描结果。上面填文本后点「扫描」。"))
        } else {
            add(SamplesUi.codeBlock("hits", hits, "", label = "激活条目（按顺序）", minH = 120))
            add(
                SamplesUi.codeBlock(
                    "inj", injection.split("\n"), "（没有内容被注入）",
                    label = "注入到 AI 的上下文预览", minH = 200,
                )
            )
        }
    }

    // ---------------------------------------------------------------- 行为

    private fun handleAction(args: KValue): KValue {
        val obj = (args as? KValue.Obj)?.value ?: emptyMap()
        val state = SamplesUi.readState(args)
        val actionId = obj["actionId"]?.asString() ?: ""
        val payload = (obj["payload"] as? KValue.Obj)?.value ?: emptyMap()
        var tab = s(state, "tab").ifBlank { "list" }
        var query = s(state, "query")
        var sort = s(state, "sort").ifBlank { "order" }
        var entries = entriesOf(state).toMutableList()
        var editingId = s(state, "editingId")
        var hits = (state["hits"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList<String>()
        var injection = s(state, "injection")
        // 导入相关：needFile 交给运行器去开系统文件选择器（插件自己开不了）
        var needFile = ""
        var showUrl = b(state, "showUrl")
        var importUrl = s(state, "importUrl")
        var importMsg = s(state, "importMsg")

        // 草稿字段
        fun draft(k: String) = s(state, k)
        var dComment = draft("dComment")
        var dKeys = draft("dKeys")
        var dSec = draft("dSec")
        var dLogic = draft("dLogic").ifBlank { "AND_ANY" }
        var dContent = draft("dContent")
        var dOrder = draft("dOrder").ifBlank { "100" }
        var dDepth = draft("dDepth").ifBlank { "4" }
        var dWeight = draft("dWeight").ifBlank { "100" }
        var dProb = draft("dProb").ifBlank { "100" }
        var dGroup = draft("dGroup")
        var dConstant = b(state, "dConstant")
        var dRegex = b(state, "dRegex")
        var dCase = b(state, "dCase")
        var dEnabled = if (state.containsKey("dEnabled")) b(state, "dEnabled") else true
        var testText = draft("testText")

        fun clearDraft() {
            editingId = ""; dComment = ""; dKeys = ""; dSec = ""; dLogic = "AND_ANY"
            dContent = ""; dOrder = "100"; dDepth = "4"; dWeight = "100"; dProb = "100"
            dGroup = ""; dConstant = false; dRegex = false; dCase = false; dEnabled = true
        }

        when (actionId) {
            "tab_list" -> tab = "list"
            "tab_edit" -> tab = "edit"
            "tab_test" -> tab = "test"
            "query" -> query = payload["value"]?.asString() ?: ""
            "testText" -> testText = payload["value"]?.asString() ?: ""

            "dComment" -> dComment = payload["value"]?.asString() ?: ""
            "dKeys" -> dKeys = payload["value"]?.asString() ?: ""
            "dSec" -> dSec = payload["value"]?.asString() ?: ""
            "dContent" -> dContent = payload["value"]?.asString() ?: ""
            "dOrder" -> dOrder = payload["value"]?.asString() ?: ""
            "dDepth" -> dDepth = payload["value"]?.asString() ?: ""
            "dWeight" -> dWeight = payload["value"]?.asString() ?: ""
            "dProb" -> dProb = payload["value"]?.asString() ?: ""
            "dGroup" -> dGroup = payload["value"]?.asString() ?: ""
            "setLogic" -> dLogic = payload["value"]?.asString() ?: "AND_ANY"
            "dConstant" -> dConstant = !dConstant
            "dRegex" -> dRegex = !dRegex
            "dCase" -> dCase = !dCase
            "dEnabled" -> dEnabled = !dEnabled

            "new" -> { clearDraft(); tab = "edit" }
            "edit" -> {
                val id = payload["id"]?.asString() ?: ""
                entries.firstOrNull { it.id == id }?.let { e ->
                    editingId = e.id; dComment = e.comment; dKeys = e.keys.joinToString(", ")
                    dSec = e.secondaryKeys.joinToString(", "); dLogic = e.logic; dContent = e.content
                    dOrder = e.order.toString(); dDepth = e.depth.toString(); dWeight = e.weight.toString()
                    dProb = e.probability.toString(); dGroup = e.group
                    dConstant = e.constant; dRegex = e.regex; dCase = e.caseSensitive; dEnabled = e.enabled
                    tab = "edit"
                }
            }
            "cancel" -> { clearDraft(); tab = "list" }
            "save" -> {
                val entry = LoreEntry(
                    id = editingId.ifBlank { "wb_${System.currentTimeMillis()}" },
                    comment = dComment, keys = splitKeys(dKeys), secondaryKeys = splitKeys(dSec),
                    logic = dLogic, content = dContent,
                    order = dOrder.toIntOrNull() ?: 100, depth = dDepth.toIntOrNull() ?: 4,
                    weight = dWeight.toIntOrNull() ?: 100,
                    probability = (dProb.toIntOrNull() ?: 100).coerceIn(0, 100),
                    group = dGroup, constant = dConstant, regex = dRegex,
                    caseSensitive = dCase, enabled = dEnabled,
                )
                val idx = entries.indexOfFirst { it.id == entry.id }
                if (idx >= 0) entries[idx] = entry else entries.add(0, entry)
                persist(entries)
                host?.call("ui.toast", KValue.obj("text" to "已保存"))
                clearDraft(); tab = "list"
            }
            "sort" -> sort = when (sort) {
                "order" -> "name"; "name" -> "enabled"; "enabled" -> "weight"; else -> "order"
            }
            "allToggle" -> {
                // 列表里的"全部"只作用于**当前可见**的条目，避免误伤搜索过滤之外的数据
                val on = !allEnabled(visible(entries, query))
                entries = entries.map { e ->
                    if (query.isBlank() || e.comment.contains(query, true) ||
                        e.content.contains(query, true) || e.keys.any { k -> k.contains(query, true) }
                    ) e.copy(enabled = on) else e
                }.toMutableList()
                persist(entries)
            }
            "dup" -> {
                val id = payload["id"]?.asString() ?: ""
                entries.firstOrNull { it.id == id }?.let { e ->
                    entries.add(e.copy(id = "wb_" + System.currentTimeMillis(), comment = e.comment + "（副本）"))
                    persist(entries)
                }
            }
            "toggle" -> {
                val id = payload["id"]?.asString() ?: ""
                val idx = entries.indexOfFirst { it.id == id }
                if (idx >= 0) entries[idx] = entries[idx].copy(enabled = !entries[idx].enabled)
                persist(entries)
            }
            "del" -> {
                val id = payload["id"]?.asString() ?: ""
                entries.removeAll { it.id == id }
                persist(entries)
                if (editingId == id) clearDraft()
            }
            "test" -> {
                val sc = LorebookEngine.scan(entries, testText, recursion = true)
                hits = sc.map { h ->
                    val label = h.entry.comment.ifBlank { h.entry.keys.joinToString("/") }
                    "顺序 ${h.entry.order} · ${h.entry.logic} · $label　命中: ${h.matched.joinToString(", ")}"
                }
                injection = LorebookEngine.buildInjection(sc)
            }
            "export" -> {
                // 导出用 SillyTavern 世界书格式：别的工具能直接吃，我们也还能原样导回来
                host?.call(
                    "ui.clipboard",
                    KValue.obj("text" to LorebookEngine.serializeForSillyTavern(entries)),
                )
                importMsg = "已导出 ${entries.size} 条（SillyTavern 世界书格式）到剪贴板"
                host?.call("ui.toast", KValue.obj("text" to "已导出 ${entries.size} 条"))
            }
            "importClip" -> {
                val r = host?.call("ui.clipboard", KValue.obj()) ?: KValue.Null
                val raw = when (r) {
                    is KValue.Str -> r.value
                    is KValue.Obj -> r.value["text"]?.asString() ?: ""
                    else -> ""
                }
                val got = importOf(raw, entries)
                if (got == null) {
                    importMsg = "剪贴板里没有可解析的世界书 JSON"
                } else {
                    entries = got.first.toMutableList()
                    persist(entries)
                    importMsg = "已从剪贴板导入 ${got.second} 条"
                }
            }
            // 从文件导入：插件自己不弹选择器（没有 Activity），只把请求交给运行器
            "pickFile" -> needFile = "json@" + System.currentTimeMillis()
            "filePicked" -> {
                val text = payload["value"]?.asString() ?: ""
                val name = payload["name"]?.asString().orEmpty().ifBlank { "所选文件" }
                val got = importOf(text, entries)
                if (got == null) {
                    importMsg = "「$name」里没解析出世界书条目（支持 SillyTavern 世界书 / 角色卡 V2 / 插件导出格式）"
                } else {
                    entries = got.first.toMutableList()
                    persist(entries)
                    importMsg = "已从「$name」导入 ${got.second} 条"
                }
            }
            // 从链接导入：宿主只放行 https，下载后按同一套解析规则吃进去
            "toggleUrl" -> showUrl = !showUrl
            "importUrl" -> importUrl = payload["value"]?.asString() ?: ""
            "fetchUrl" -> {
                val url = importUrl.trim()
                if (!url.startsWith("https://")) {
                    importMsg = "只支持 https 链接"
                } else {
                    val r = host?.call("net.http", KValue.obj("url" to url)) ?: KValue.Null
                    val o = (r as? KValue.Obj)?.value
                    val status = o?.get("status")?.asLongOr(0L) ?: 0L
                    val body = o?.get("body")?.asString().orEmpty()
                    val got = if (status in 200L..299L) importOf(body, entries) else null
                    if (got == null) {
                        importMsg = if (status in 200L..299L) {
                            "链接返回的不是世界书（HTTP $status，${body.length} 字符）"
                        } else {
                            "下载失败：HTTP $status"
                        }
                    } else {
                        entries = got.first.toMutableList()
                        persist(entries)
                        importMsg = "已从链接导入 ${got.second} 条"
                    }
                }
            }
        }

        return KValue.obj(
            "tab" to tab, "query" to query, "sort" to sort,
            "entries" to toState(entries),
            "editingId" to editingId,
            "dComment" to dComment, "dKeys" to dKeys, "dSec" to dSec, "dLogic" to dLogic,
            "dContent" to dContent, "dOrder" to dOrder, "dDepth" to dDepth,
            "dWeight" to dWeight, "dProb" to dProb, "dGroup" to dGroup,
            "dConstant" to dConstant, "dRegex" to dRegex, "dCase" to dCase, "dEnabled" to dEnabled,
            "testText" to testText, "hits" to hits, "injection" to injection,
            "needFile" to needFile, "showUrl" to showUrl,
            "importUrl" to importUrl, "importMsg" to importMsg,
        )
    }
}
