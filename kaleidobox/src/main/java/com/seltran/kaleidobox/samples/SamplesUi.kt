package com.seltran.kaleidobox.samples

import com.seltran.kaleidobox.core.model.KValue
import com.seltran.kaleidobox.core.ui.*
import com.seltran.kaleidobox.core.util.Json

/**
 * 插件共享设计系统 —— **对齐宿主的「浅雾灰玻璃 + 深墨」**。
 *
 * 三条硬规则（都是踩过的坑，改之前先读完）：
 *
 * 1. **动作不能各占一整行**。以前每个动作都是一个 `width = Fill` 的大按钮，
 *    于是"刷新 / 排序 / 导出"三个动作在窄屏上竖排成三根大胶囊，页面彻底散架。
 *    现在：分段控件 [segments] 管 tab，工具条 [chipRow] 管批处理动作，
 *    列表行 [rowItem] 管导航，只有每屏唯一的主操作才用 [cta] 整行。
 * 2. **面只用两档**：卡片 [C.surface]（比页底亮一点）、下沉 [C.recess]
 *    （输入槽 / 代码块 / 分段槽）。宿主不用阴影表达层级，这里也一律不用。
 * 3. **彩色只留语义**（[C.ok] / [C.err]）。主色就是深墨 [C.accent]，
 *    不许再自己发明一套陶土色 —— 之前插件声明陶土、渲染器却吃宿主主题，
 *    结果界面上同时存在黑按钮、紫药丸、陶土字三种主色。
 *
 * 注意 [Mod] 的语义（v1.9.72 起）：`padding` = 内容内边距，`margin` = 外部留白。
 */
object SamplesUi {

    /** 配色 token —— 与宿主 `Theme.kt` 同一套值。 */
    object C {
        // 文字：深墨阶
        val ink = "#17191C"
        val ink2 = "#3C3F45"
        val ink3 = "#6E737B"
        val muted = "#9BA1A9"

        // 主按钮：深墨实心 + 浅字
        val accent = "#17191C"
        val onAccent = "#F7F8FA"
        /** 选中 / 次级填充（浅雾灰实体，不是半透明）。 */
        val soft = "#E2E4E8"

        // 面
        val surface = "#F2F3F5"
        val recess = "#E4E6E9"
        val paper = "#ECEDEF"
        val line = "#14000000"

        // 语义色：全界面唯一允许出现的彩色
        val ok = "#1F7A4D"
        val err = "#B0332A"

        // 代码 / 文本块：浅底深字（= 宿主 CodeBg / CodeFg）
        val codeBg = recess
        val codeFg = "#1B1E22"
        val codeMuted = ink3

        // —— 旧名字，保留别名（老插件代码还在引用）——
        val primary = accent
        val primaryPress = ink2
        val primarySoft = soft
        val inkSoft = ink2
        val line2 = line
        val onDark = ink
        val bubbleUserText = onAccent
    }

    /** 竖向节奏只有这两档，任何块都从这里取，避免"每块自己写 padding"导致疏密不匀。 */
    private const val GAP_BLOCK = 10
    private const val GAP_TIGHT = 6

    // ================= 动作 =================

    /**
     * 分段控件（= tab）。横排紧凑胶囊，选中深墨实心、未选中浅雾灰。
     * @param items actionId to label 的有序列表
     * @param selected 当前选中的 actionId
     */
    fun segments(id: String, items: List<Pair<String, String>>, selected: String): UiNode =
        UiNode.Scroll(
            id, vertical = false,
            modifier = Mod(width = Size.Fill, padding = Edges(0, 0, 0, GAP_BLOCK)),
            child = UiNode.Row(
                "${id}_r",
                children = items.mapIndexed { i, (act, label) ->
                    UiNode.Button(
                        "${id}_$act", Bound.Lit(label), Action.of(act),
                        variant = if (act == selected) UiNode.Button.Variant.FILLED else UiNode.Button.Variant.TONAL,
                        modifier = Mod(
                            minHeight = 36,
                            padding = Edges(0, 0, if (i == items.lastIndex) 0 else 6, 0),
                        ),
                    )
                },
            ),
        )

    /** 单个 chip。`on = true` 时用深墨实心表示"已开启 / 选中"。 */
    fun chip(
        id: String, label: String, action: Action = Action.of(id),
        on: Boolean = false, gap: Int = 6,
    ): UiNode = UiNode.Button(
        id, Bound.Lit(label), action,
        variant = if (on) UiNode.Button.Variant.FILLED else UiNode.Button.Variant.TONAL,
        modifier = Mod(minHeight = 34, padding = Edges(0, 0, gap, 0)),
    )

    /** 工具条：**一行** 横滚 chips。绝对不要把工具动作竖排成整行按钮。 */
    fun chipRow(id: String, chips: List<UiNode>, bottom: Int = GAP_BLOCK): UiNode =
        UiNode.Scroll(
            id, vertical = false,
            modifier = Mod(width = Size.Fill, padding = Edges(0, 0, 0, bottom)),
            child = UiNode.Row("${id}_r", children = chips),
        )

    /** 主操作 —— 每屏最多一个，整行深墨实心。 */
    fun cta(id: String, label: String): UiNode = UiNode.Button(
        id, Bound.Lit(label), Action.of(id),
        variant = UiNode.Button.Variant.FILLED,
        modifier = Mod(width = Size.Fill, minHeight = 44, padding = Edges(0, 0, 0, GAP_BLOCK)),
    )

    /** 次级整行操作（与 [cta] 成对出现的"取消"之类）。 */
    fun secondary(id: String, label: String): UiNode = UiNode.Button(
        id, Bound.Lit(label), Action.of(id),
        variant = UiNode.Button.Variant.TONAL,
        modifier = Mod(width = Size.Fill, minHeight = 42, padding = Edges(0, 0, 0, GAP_BLOCK)),
    )

    /** 行内文字按钮（返回 / 收起 / 跳过这类低权重动作）。 */
    fun link(id: String, label: String, action: Action = Action.of(id)): UiNode = UiNode.Button(
        id, Bound.Lit(label), action,
        variant = UiNode.Button.Variant.TEXT,
        modifier = Mod(minHeight = 34, padding = Edges(0, 0, 0, GAP_TIGHT)),
    )

    /** 一行并排两个动作（各占一半）——"取消 / 保存"用这个，不要叠两根整行胶囊。 */
    fun actionPair(id: String, left: UiNode, right: UiNode): UiNode = UiNode.Row(
        id,
        modifier = Mod(width = Size.Fill, padding = Edges(0, 0, 0, GAP_BLOCK)),
        children = listOf(
            UiNode.Box("${id}_l", modifier = Mod(weight = 1f, padding = Edges(0, 0, 4, 0)), children = listOf(left)),
            UiNode.Box("${id}_r", modifier = Mod(weight = 1f, padding = Edges(4, 0, 0, 0)), children = listOf(right)),
        ),
    )

    // ================= 结构 =================

    /** 页内主标题（弱化，因为宿主顶栏已经有标题了）。 */
    fun section(id: String, text: String): UiNode = UiNode.Text(
        id, Bound.Lit(text), TypeStyle.LABEL, color = C.ink,
        modifier = Mod(padding = Edges(0, 0, 0, 8)),
    )

    /** 小分区标题。 */
    fun caption(id: String, text: String, top: Int = 0): UiNode = UiNode.Text(
        id, Bound.Lit(text), TypeStyle.CAPTION, color = C.ink3,
        modifier = Mod(padding = Edges(0, top, 0, GAP_TIGHT)),
    )

    /** 占位 / 弱提示。 */
    fun hint(id: String, text: String): UiNode = UiNode.Text(
        id, Bound.Lit(text), TypeStyle.CAPTION, color = C.muted,
        modifier = Mod(padding = Edges(0, 2, 0, GAP_BLOCK)),
    )

    fun divider(id: String, bottom: Int = GAP_TIGHT): UiNode =
        UiNode.Divider(id, Mod(width = Size.Fill, padding = Edges(0, 2, 0, bottom)))

    /**
     * 列表行：整行可点，右侧放结果值。
     * 用行（而不是按钮）承载"列表项"，是让长列表读起来像 App 而不是一屏胶囊的关键。
     */
    fun rowItem(
        id: String, title: String, sub: String = "", right: String = "",
        action: Action = Action.of(id),
    ): UiNode = UiNode.Row(
        "${id}_row",
        modifier = Mod(
            width = Size.Fill, background = C.surface, cornerRadius = 12,
            margin = Edges(0, 0, 0, GAP_TIGHT), padding = Edges(12, 9, 12, 9),
            clickable = action,
        ),
        children = buildList {
            add(
                UiNode.Column(
                    "${id}_col", modifier = Mod(weight = 1f),
                    children = buildList {
                        add(
                            UiNode.Text(
                                "${id}_t", Bound.Lit(title), TypeStyle.BODY, color = C.ink,
                                maxLines = 1,
                            )
                        )
                        if (sub.isNotBlank()) add(
                            UiNode.Text(
                                "${id}_s", Bound.Lit(sub), TypeStyle.CAPTION, color = C.ink3,
                                modifier = Mod(padding = Edges(0, 2, 0, 0)), maxLines = 1,
                            )
                        )
                    },
                )
            )
            if (right.isNotBlank()) add(
                UiNode.Text(
                    "${id}_r", Bound.Lit(right), TypeStyle.CAPTION, color = C.ink3,
                    modifier = Mod(padding = Edges(10, 0, 0, 0)), maxLines = 1,
                )
            )
        },
    )

    /** 键值卡：应用信息 / 设备信息这类"字段表"。 */
    fun infoCard(id: String, rows: List<Pair<String, String>>): UiNode {
        val body = buildList<UiNode> {
            rows.forEachIndexed { i, (k, v) ->
                add(
                    UiNode.Row(
                        "${id}_r$i",
                        modifier = Mod(width = Size.Fill, padding = Edges(0, if (i == 0) 0 else 6, 0, 0)),
                        children = listOf(
                            UiNode.Text(
                                "${id}_k$i", Bound.Lit(k), TypeStyle.CAPTION, color = C.ink3,
                                modifier = Mod(width = Size.Dp(76)),
                            ),
                            UiNode.Text(
                                "${id}_v$i", Bound.Lit(v), TypeStyle.CAPTION, color = C.ink,
                                modifier = Mod(weight = 1f),
                            ),
                        ),
                    )
                )
            }
        }
        return UiNode.Box(
            id,
            modifier = Mod(
                width = Size.Fill, background = C.surface, cornerRadius = 12,
                padding = Edges.all(12), margin = Edges(0, 0, 0, GAP_BLOCK),
            ),
            children = listOf(UiNode.Column("${id}_c", children = body)),
        )
    }

    /**
     * 文本块（日志 / 组件清单 / 注入预览）：浅底下沉面 + 内部竖向滚动。
     *
     * 关键约束（以前被踩过：整页白屏 / Compose 直接抛异常）：
     * 外层必须给**确定高度**，否则内层 `verticalScroll` 会拿到无限高度约束。
     * @param minH 固定高度
     * @param weight 非空时改为"占满剩余高度"（放在竖向 Column 里用）
     */
    fun codeBlock(
        id: String,
        lines: List<String>,
        emptyHint: String,
        label: String? = null,
        fill: Boolean = false,
        minH: Int? = null,
        weight: Float? = null,
    ): UiNode {
        val fixedH = minH ?: (if (fill) 300 else 132)
        val linesCol: UiNode = if (lines.isEmpty())
            UiNode.Text("${id}_e", Bound.Lit(emptyHint), TypeStyle.CAPTION, color = C.codeMuted)
        else UiNode.Column(
            "${id}_lc",
            children = lines.mapIndexed { i, l ->
                UiNode.Text(
                    "${id}_l$i", Bound.Lit(l), TypeStyle.CAPTION, color = C.codeFg,
                    modifier = Mod(padding = Edges(0, 2, 0, 2)),
                )
            },
        )
        val body = buildList<UiNode> {
            if (label != null) add(
                UiNode.Text(
                    "${id}_lbl", Bound.Lit(label), TypeStyle.CAPTION, color = C.codeMuted,
                    modifier = Mod(padding = Edges(0, 0, 0, 6)),
                )
            )
            add(UiNode.Scroll("${id}_s", vertical = true, modifier = Mod(width = Size.Fill), child = linesCol))
        }
        return UiNode.Box(
            id,
            modifier = Mod(
                width = Size.Fill,
                height = if (weight != null) Size.Fill else Size.Dp(fixedH),
                weight = weight,
                background = C.codeBg, cornerRadius = 10, padding = Edges.all(12),
                margin = Edges(0, 0, 0, GAP_BLOCK),
            ),
            children = listOf(UiNode.Column("${id}_c", children = body)),
        )
    }

    // ================= 输入 =================

    /** 输入框。放在 Row 里并排时传 [weight]。 */
    fun field(
        id: String, label: String, value: Bound<String>, action: Action,
        singleLine: Boolean = true, minH: Int = 52, weight: Float? = null, gap: Int = GAP_BLOCK,
    ): UiNode = UiNode.TextField(
        id, value, action, label = label, singleLine = singleLine,
        modifier = Mod(width = Size.Fill, weight = weight, minHeight = minH, padding = Edges(0, 0, 0, gap)),
    )

    /** 数值输入框（窄）。 */
    fun numField(id: String, label: String, value: Bound<String>, action: Action, gap: Int = GAP_TIGHT): UiNode =
        UiNode.TextField(
            id, value, action, label = label, singleLine = true,
            keyboard = UiNode.TextField.Keyboard.NUMBER,
            modifier = Mod(width = Size.Fill, padding = Edges(0, 0, 0, gap)),
        )

    /** 布尔开关（左侧文字、右侧 Switch）。 */
    fun toggle(
        id: String, label: String, on: Boolean, action: Action = Action.of(id),
        bottom: Int = GAP_TIGHT,
    ): UiNode = UiNode.Row(
        "${id}_row",
        modifier = Mod(
            width = Size.Fill, background = C.surface, cornerRadius = 10,
            padding = Edges(12, 2, 8, 2), margin = Edges(0, 0, 0, bottom),
        ),
        children = listOf(
            UiNode.Text(
                "${id}_l", Bound.Lit(label), TypeStyle.BODY, color = C.ink,
                modifier = Mod(weight = 1f),
            ),
            UiNode.Switch(id, Bound.Lit(on), action),
        ),
    )

    // ================= 页面骨架 =================

    /**
     * 标准插件页：内容区内部滚动（weight=1f），操作区固定底部。
     * 用此骨架后，外壳不必再包全局滚动，长内容也能正确内部滚动、底部操作常驻。
     */
    fun scrollPage(id: String, content: List<UiNode>, actions: List<UiNode> = emptyList()): UiNode =
        UiNode.Column(
            id,
            modifier = Mod(width = Size.Fill, height = Size.Fill),
            children = buildList {
                add(
                    UiNode.Scroll(
                        "${id}_scroll", vertical = true,
                        modifier = Mod(width = Size.Fill, weight = 1f),
                        child = UiNode.Column("${id}_content", children = content),
                    )
                )
                if (actions.isNotEmpty()) add(
                    UiNode.Column(
                        "${id}_actions",
                        modifier = Mod(padding = Edges(0, 8, 0, 0)),
                        children = actions,
                    )
                )
            },
        )

    // ================= 旧 helper（兼容保留） =================

    fun card(id: String, content: List<UiNode>, radius: Int = 12, pad: Int = 12): UiNode =
        UiNode.Box(
            id,
            modifier = Mod(
                width = Size.Fill, background = C.surface, cornerRadius = radius,
                padding = Edges.all(pad), margin = Edges(0, 0, 0, GAP_BLOCK),
            ),
            children = listOf(UiNode.Column("${id}_c", children = content)),
        )

    fun title(text: String, sub: String? = null): UiNode = UiNode.Column(
        "title_${text.hashCode()}",
        children = buildList {
            add(UiNode.Text("t0", Bound.Lit(text), TypeStyle.TITLE, color = C.ink))
            if (sub != null) add(
                UiNode.Text(
                    "t1", Bound.Lit(sub), TypeStyle.CAPTION, color = C.ink3,
                    modifier = Mod(padding = Edges(0, 4, 0, 0)),
                )
            )
        },
    )

    fun label(text: String, id: String): UiNode = UiNode.Text(
        id, Bound.Lit(text), TypeStyle.CAPTION, color = C.ink3,
        modifier = Mod(padding = Edges(0, 0, 0, GAP_TIGHT)),
    )

    fun button(
        id: String, label: String,
        variant: UiNode.Button.Variant = UiNode.Button.Variant.TONAL,
        enabled: Boolean = true, modifier: Mod = Mod(),
    ): UiNode = UiNode.Button(
        id, Bound.Lit(label), Action.of(id), enabled = Bound.Lit(enabled), variant = variant,
        modifier = modifier.copy(minHeight = modifier.minHeight ?: 34),
    )

    fun primaryAction(id: String, label: String, extra: Mod = Mod()): UiNode =
        UiNode.Button(
            id, Bound.Lit(label), Action.of(id),
            variant = UiNode.Button.Variant.FILLED,
            modifier = extra.copy(width = Size.Fill, minHeight = 44, padding = Edges(0, 0, 0, GAP_BLOCK)),
        )

    fun secondaryAction(id: String, label: String, extra: Mod = Mod()): UiNode = secondary(id, label)

    /** HTTP 方法选择器：横向滚动 chips。 */
    fun methodPicker(id: String, methods: List<String>, selected: String): UiNode =
        chipRow(
            id,
            methods.map { m ->
                chip("${id}_$m", m, Action.of("method", "value" to m), on = m == selected)
            },
        )

    /** 对话气泡：用户 = 深墨底浅字 / AI = 卡片面深字。 */
    fun bubble(id: String, role: String, text: String): UiNode {
        val isUser = role == "user"
        return UiNode.Row(
            "${id}_r",
            arrangement = if (isUser) Arrangement.END else Arrangement.START,
            modifier = Mod(width = Size.Fill, margin = Edges(0, 0, 0, GAP_TIGHT)),
            children = listOf(
                UiNode.Box(
                    "${id}_b",
                    modifier = Mod(
                        width = Size.Fraction(0.82f),
                        background = if (isUser) C.accent else C.surface,
                        cornerRadius = 12, padding = Edges.all(11),
                    ),
                    children = listOf(
                        UiNode.Text(
                            "${id}_t", Bound.Lit(text), TypeStyle.BODY,
                            color = if (isUser) C.onAccent else C.ink,
                        ),
                    ),
                ),
            ),
        )
    }

    fun logLines(entries: List<String>, emptyHint: String): UiNode = codeBlock("log", entries, emptyHint)

    val ACCENT = C.accent
    val BUBBLE_AI = C.surface
    val ON_ACCENT = C.onAccent
    val ON_BUBBLE_AI = C.ink
    val MUTED = C.muted

    // ================= 状态工具 =================

    /**
     * 从宿主回灌的 [args] 里取出 UI 状态。
     * 关键坑（曾导致"插件只有界面、点了没反应"）：宿主在
     * [com.seltran.kaleidobox.core.KaleidoRuntime.renderSurface] /
     * [com.seltran.kaleidobox.core.KaleidoRuntime.dispatchUiAction] 里都会把状态
     * 用 `KValue.obj("state" to state)` 二次包装成嵌套的 [KValue.Obj]，其内层值是
     * [KValue.Str]/[KValue.Arr] 等 KValue 子类型，而不是裸的 `Map` / `String`。
     * 因此这里必须两步：① 解开外层 Obj 拿到内层 state；② 用 [Json.fromK] 把 KValue
     * 递归还原成原生 `String` / `List` / `Map`。只做 `(raw as? Map<*,*>)` 会恒为 null。
     */
    fun readState(args: KValue): Map<String, Any?> {
        val raw = (args as? KValue.Obj)?.value?.get("state")
        val stateK = when (raw) {
            is KValue.Obj -> raw
            is Map<*, *> -> KValue.of(raw.mapKeys { it.key.toString() })
            else -> return emptyMap()
        }
        @Suppress("UNCHECKED_CAST")
        return (Json.fromK(stateK) as? Map<String, Any?>) ?: emptyMap()
    }

    fun strList(state: Map<String, Any?>, key: String): List<String> {
        val v = state[key]
        return (v as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
    }

    /**
     * 布尔取值。
     * 坑：状态经过 JSON 往返后，数字是 [Long]/[Double] 而不是 Int，
     * 布尔是 [Boolean]；直接 `as Int` 会抛 ClassCastException。
     */
    fun boolOf(state: Map<String, Any?>, key: String, default: Boolean = false): Boolean =
        when (val v = state[key]) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v.equals("true", true) || v == "1"
            else -> default
        }

    fun intOf(state: Map<String, Any?>, key: String, default: Int = 0): Int =
        when (val v = state[key]) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: default
            is Boolean -> if (v) 1 else 0
            else -> default
        }

    fun strOf(state: Map<String, Any?>, key: String, default: String = ""): String =
        state[key]?.toString() ?: default

    fun mapList(state: Map<String, Any?>, key: String): MutableList<MutableMap<String, Any?>> {
        val v = state[key] as? List<*> ?: return mutableListOf()
        return v.mapNotNull { it as? Map<*, *> }
            .map { row -> row.entries.associate { e -> e.key.toString() to e.value }.toMutableMap() }
            .toMutableList()
    }
}
