package com.chengyan.app.qa

import com.chengyan.app.data.SkillManager
import com.chengyan.app.net.connector.ConnectorCatalog
import com.chengyan.app.ui.components.joinSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA 独立回归验证（纯 JVM，不依赖 Android 运行时）。
 *
 * 覆盖本次六模块修复中可离线证明的关键点：
 * 1. Markdown 畸形链接降级为纯文本，不再抛 NPE；
 * 2. SkillManager frontmatter 对 BOM / desc+description / 冒号值 / CRLF / 未闭合分隔符健壮；
 * 3. 连接器目录 id 唯一、分类引用完整（目录是 OAuth  flows 的入口数据）。
 */
class RegressionGuardTest {

    // ---------- 1. Markdown 防御性解析 ----------

    @Test
    fun malformedMarkdownLinksNeverThrow() {
        val inputs = listOf(
            "[未闭合](https://example.com",
            "[空链接]()",
            "[带空格](https://example.com/a b)",
            "[协议错误](ftp://example.com/a)",
            "[]()",
            "[嵌套[括号]](https://example.com)",
            "**未闭合*粗体",
            "~~单波浪~",
            "普通文本 https://example.com",
            "[正确](https://example.com/ok)",
        )
        inputs.forEach { raw ->
            val spans = runCatching { joinSpans(listOf(raw)) }
                .getOrElse { throw AssertionError("畸形 Markdown 导致崩溃: [$raw] -> ${it.javaClass.simpleName}: ${it.message}") }
            assertNotNull("无 span 返回: [$raw]", spans)
            assertTrue("span 列表为空却未保留文本: [$raw]", spans.isNotEmpty())
        }
    }

    @Test
    fun validMarkdownLinkStillParsedAsLink() {
        val spans = joinSpans(listOf("[文档](https://example.com/docs)"))
        assertTrue("合法链接应解析为 MdSpan.Link，实际 $spans",
            spans.any { it.javaClass.simpleName == "Link" })
    }

    // ---------- 2. SkillManager frontmatter 边界 ----------

    private fun splitFront(text: String): Pair<Map<String, String>, String> {
        val m = SkillManager::class.java.getDeclaredMethod("splitFront", String::class.java)
        m.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return m.invoke(SkillManager, text) as Pair<Map<String, String>, String>
    }

    @Test
    fun frontmatter_handlesBomDescriptionAndColonInValue() {
        val raw = "\uFEFF---\r\nname: 代码审查\r\ndescription: 按规范：审查代码，含 JSON: {...}\r\n---\r\n# 正文\r\nstep 1"
        val (front, body) = splitFront(raw)
        assertEquals("代码审查", front["name"])
        assertEquals("按规范：审查代码，含 JSON: {...}", front["description"])
        assertTrue("正文丢失: $body", body.contains("# 正文"))
        assertTrue("正文丢失步骤: $body", body.contains("step 1"))
    }

    @Test
    fun frontmatter_descShortKeyIsAccepted() {
        val (front, body) = splitFront("---\nname: X\ndesc: 旧格式说明\n---\nBODY")
        assertEquals("X", front["name"])
        assertEquals("旧格式说明", front["desc"])
        assertEquals("BODY", body.trim())
    }

    @Test
    fun frontmatter_unterminatedOrMalformedFallsBackToPlainText() {
        val noEnd = "---\nname: X\n正文没有结束分隔符"
        val (front, body) = splitFront(noEnd)
        assertTrue("未闭合 frontmatter 不应产生字段: $front", front.isEmpty())
        assertEquals(noEnd, body)

        val notFirstLine = "标题\n---\nname: X\n---\nBODY"
        val (f2, b2) = splitFront(notFirstLine)
        assertTrue(f2.isEmpty())
        assertEquals(notFirstLine, b2)
    }

    @Test
    fun frontmatter_quotedValuesAndEmptyBody() {
        val (front, body) = splitFront("---\nname: \"带引号\"\ndesc: '单引号'\n---\n")
        assertEquals("带引号", front["name"])
        assertEquals("单引号", front["desc"])
        assertEquals("", body)
    }

    // ---------- 3. 连接器目录数据完整性 ----------

    @Test
    fun connectorCatalog_isConsistent() {
        val categories = ConnectorCatalog.categories.map { it.id }
        val connectors = ConnectorCatalog.connectors
        assertEquals("分类 id 重复", categories.size, categories.toSet().size)
        assertTrue("连接器目录为空", connectors.isNotEmpty())
        assertEquals("连接器 id 重复", connectors.size, connectors.map { it.id }.toSet().size)
        connectors.forEach { c ->
            assertTrue("未知分类 ${c.category}", c.category in categories)
            assertTrue("MCP 端点为空: ${c.id}", c.mcpUrl.startsWith("https://"))
            assertTrue("说明为空: ${c.id}", c.desc.isNotBlank())
        }
        assertFalse("目录里出现品牌字样",
            connectors.any { listOf(it.name, it.desc, it.aiNote).any { s -> s.contains("Zorv", true) || s.contains("Quro", true) } })
    }
}
