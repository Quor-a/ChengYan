package com.seltran.qa

import com.seltran.data.UiCardParser
import com.seltran.ui.components.MathUnicode
import com.seltran.ui.components.MdNode
import com.seltran.ui.components.MdSpan
import com.seltran.ui.components.joinSpans
import com.seltran.ui.components.parseMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渲染回归测试（v1.9.43）—— 对应用户「全通道渲染测试台·第二版」里逐项失败的那些通道。
 *
 * 这里锁死的是**解析层**：解析对了渲染才有意义。任何一条挂了，说明那个通道又回到
 * 「原文铺正文 / 空白卡 / 炸弹图」的老状态。
 */
class MarkdownRenderTest {

    // ── 八、cards 数组多卡 ──────────────────────────────────────────────

    @Test
    fun cardsFenceIsNotSwallowedByCardPrefix() {
        // 🔴 曾经的 bug：正则 alternation `ui-card|card|cards` 里 `card` 排在 `cards` 前面，
        //    ```` ```cards ```` 的 `card` 被吃掉后残留 `s` 进了捕获组 → JSONArray 必抛。
        val md = """
            ```cards
            [{"type":"note","title":"卡片 A","body":"数组内第一张"},
             {"type":"metric","title":"卡片 B","value":"9","unit":"分"}]
            ```
        """.trimIndent()
        val (body, cards) = UiCardParser.parse(md)
        assertEquals("cards 数组应解析出 2 张卡", 2, cards.size)
        assertTrue("围栏应被摘除，正文不留 JSON：$body", body.isBlank())
    }

    @Test
    fun uiCardFenceStillWorksAfterRegexChange() {
        val (_, cards) = UiCardParser.parse(
            """```ui-card
{"type":"status","title":"徽章","items":[{"label":"ADB","state":"ok"}]}
```"""
        )
        assertEquals(1, cards.size)
        // 围栏解析出的卡片要带得上元信息（这里 type=status 不是已识别类型，落到通用卡，
        // 模型 Item 只有 title/desc/value，没有 statusItems/state 字段）
        assertEquals("徽章", cards.first().title)
    }

    @Test
    fun brokenJsonKeepsOriginalText() {
        // 解析失败必须保留原文（否则气泡里出现空白洞）
        val md = "```ui-card\n{\"type\":\"note\",\"body\":\n```"
        val (body, cards) = UiCardParser.parse(md)
        assertTrue(cards.isEmpty())
        assertTrue("坏 JSON 的围栏应原样保留", body.contains("ui-card"))
    }

    // ── 四、表格（含对齐）──────────────────────────────────────────────

    @Test
    fun tableParsesAlignsAndRows() {
        val nodes = parseMarkdown(
            """
            | 名称 | 数值 | 说明 |
            |:---|:---:|---:|
            | 内存 | 11.63 GB | 剩余 2.26 GB |
            | 电量 | 73% | 未充电 |
            """.trimIndent()
        )
        val t = nodes.filterIsInstance<MdNode.Table>().firstOrNull()
        assertTrue("表格必须解析成 Table 节点，而不是段落原文", t != null)
        assertEquals(3, t!!.header.size)
        assertEquals("对齐应解析为 左/中/右", listOf(0, 1, 2), t.aligns)
        assertEquals(2, t.rows.size)
        assertEquals(3, t.rows[0].size)
    }

    // ── 三、列表全家（嵌套 + 编号）─────────────────────────────────────

    @Test
    fun unorderedNestingKeepsLevel() {
        val lb = parseMarkdown("- 无序 A\n- 无序 B\n  - 嵌套 B1\n- 无序 C")
            .filterIsInstance<MdNode.ListBlock>().first()
        assertEquals(4, lb.items.size)
        assertEquals("嵌套项必须是 level=1（旧版被拍平成同级）", 1, lb.items[2].level)
        assertEquals(0, lb.items[3].level)
    }

    @Test
    fun orderedNestedRenumbersPerLevel() {
        val lb = parseMarkdown("1. 有序 A\n2. 有序 B\n   1. 嵌套 B1\n3. 有序 C")
            .filterIsInstance<MdNode.ListBlock>().first()
        // 旧版用全局 idx+1 → 1,2,3,4（嵌套项把 3 占掉）
        assertEquals(listOf(1, 2, 1, 3), lb.items.map { it.number })
        assertEquals(listOf(0, 0, 1, 0), lb.items.map { it.level })
    }

    @Test
    fun taskListKeepsCheckboxState() {
        val lb = parseMarkdown("- [x] 任务已完成\n- [ ] 任务待办")
            .filterIsInstance<MdNode.ListBlock>().first()
        assertEquals(listOf(true, false), lb.items.map { it.task })
    }

    // ── 五、数学公式 ────────────────────────────────────────────────────

    @Test
    fun inlineMathConvertsToUnicode() {
        assertEquals("E=mc²", MathUnicode.inline("E=mc^2"))
        assertEquals("a²+b²=c²", MathUnicode.inline("a^2+b^2=c^2"))
        val sum = MathUnicode.inline("\\sum_{i=1}^{n}i=\\frac{n(n+1)}{2}")
        assertTrue("求和号应转成 ∑：$sum", sum.contains("∑"))
        // 分式展开成 (分子)/(分母)，不是 LaTeX 原文
        assertTrue("分式应结构化：$sum", sum.contains("n(n+1)") && sum.contains("/"))
        assertTrue("不应残留 LaTeX 命令：$sum", !sum.contains("\\frac"))
    }

    @Test
    fun inlineMathBecomesMathSpan() {
        val spans = joinSpans(listOf("能量 \$E=mc^2\$ 守恒"))
        assertTrue("行内公式必须是 MdSpan.Math", spans.any { it is MdSpan.Math })
    }

    @Test
    fun blockMathBecomesMathBlock() {
        val nodes = parseMarkdown("\$\$\nf(x)=\\int_0^1 x\\,dx\n\$\$")
        val mb = nodes.filterIsInstance<MdNode.MathBlock>().firstOrNull()
        assertTrue("块级公式必须解析成 MathBlock（旧版原样铺 \$\$ 文本）", mb != null)
        assertTrue(mb!!.tex.contains("\\int"))
    }

    @Test
    fun blockMathSingleLine() {
        val nodes = parseMarkdown("\$\$a=b\$\$")
        assertEquals("a=b", nodes.filterIsInstance<MdNode.MathBlock>().first().tex)
    }

    // ── 一、文本基础（旧行内正则只认 5 种语法）───────────────────────

    @Test
    fun inlineHtmlAndExtendedStyles() {
        val spans = joinSpans(
            listOf("<ins>下划线</ins> H<sub>2</sub>O x<sup>2</sup> ==高亮== ~~删除~~ ***粗斜***")
        )
        assertTrue("明确的下划线", spans.any { it is MdSpan.Underline })
        assertTrue("下标", spans.any { it is MdSpan.Sub && it.inner == "2" })
        assertTrue("上标", spans.any { it is MdSpan.Sup && it.inner == "2" })
        assertTrue("高亮", spans.any { it is MdSpan.Mark })
        assertTrue("删除线", spans.any { it is MdSpan.Strike })
        assertTrue("粗斜体", spans.any { it is MdSpan.BoldItalic })
    }

    @Test
    fun boldItalicIsNotParsedAsBoldPlusItalic() {
        val spans = joinSpans(listOf("***粗斜体***"))
        assertEquals(1, spans.count { it is MdSpan.BoldItalic })
        assertTrue(spans.none { it is MdSpan.Bold || it is MdSpan.Italic })
    }

    // ── 六、代码块围栏（缩进 / 特殊语言名 / ~~~）───────────────────────

    @Test
    fun fencedCodeWithIndentAndOddLang() {
        val nodes = parseMarkdown("  ```c++\n  int a = 1;\n  ```")
        val c = nodes.filterIsInstance<MdNode.Code>().firstOrNull()
        assertTrue("缩进围栏 + c++ 语言名必须被识别", c != null)
        assertEquals("c++", c!!.lang)
        assertTrue(c.code.contains("int a = 1;"))
    }

    @Test
    fun tildeFenceSupported() {
        val c = parseMarkdown("~~~python\nprint(1)\n~~~").filterIsInstance<MdNode.Code>().first()
        assertEquals("python", c.lang)
    }
}
