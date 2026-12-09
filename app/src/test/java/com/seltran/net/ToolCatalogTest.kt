package com.seltran.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁死「功能选择器 → 工具白名单」的语义（v1.9.47 再次收口）。
 *
 * ## 这一版为什么又改
 *
 * v1.9.40 把「内置工具 / 手机能力」两组列进了选择器（当时为了解决"选了 MCP 就整表清空"），
 * 但用户早已明确删掉这两项 —— 它们是 App 的基础能力，不是可选插件。用户截图反馈：
 * 「明确删除的部分又被你恢复」「明明没勾，29 个工具全在」。
 *
 * 现在的语义：
 *  - [ToolCatalog.BASE_SOURCES]（builtin / phone / media）**恒下发**，不进选择器、不可取消；
 *  - `selected` 只影响 MCP 服务器与连接器；
 *  - 返回值**永不为 null**：空选 = 只有基础能力（旧实现是"空选=全量"，那正是用户看到的 bug）。
 *
 * 这组用例只覆盖不依赖 Context 的内置/手机/媒体三来源（`defs(null)` 不读 SharedPreferences）。
 */
class ToolCatalogTest {

    @Test
    fun emptySelectionStillHasBaseCapabilities() {
        val names = ToolCatalog.allowedNames(null, emptyList())
        assertTrue("空选也要有内置工具", names.contains("web_search"))
        assertTrue("空选也要有手机工具", names.contains("phone_sms"))
        assertTrue("空选也要有多模态工具", names.contains("vision"))
        assertTrue("ask_user 必须常驻", names.contains("ask_user"))
    }

    @Test
    fun baseSourcesAreNotSelectable() {
        // 基础能力不进选择器（用户明确删除后又被恢复过，这里用单测锁死）
        val ids = ToolCatalog.BASE_SOURCES
        assertTrue(ids.contains("builtin"))
        assertTrue(ids.contains("phone"))
        assertTrue(ids.contains("media"))
        // sources() 只返回可选来源；无 Context 时没有 MCP/连接器 → 不该出现基础来源
        assertEquals(emptyList<ToolCatalog.SourceInfo>(), ToolCatalog.sources(null).filter { it.id in ids })
    }

    @Test
    fun unknownSourceYieldsOnlyBaseTools() {
        // 选了没连上的 MCP/连接器：不会退回"全量"，也不会把基础能力裁掉
        val names = ToolCatalog.allowedNames(null, listOf("mcp_not_connected"))
        assertTrue(names.contains("web_search"))
        assertFalse("不该凭空冒出 MCP 工具", names.any { it.startsWith("mcp_") })
    }

    @Test
    fun mediaToolsExistAndAreLegal() {
        val media = ToolCatalog.defs(null).filter { it.source == "media" }.map { it.name }.toSet()
        // 只断言「必备四项在 + 名字合法」。这里原本是全等断言，后来补了看屏与
        // 文档工具（enable_screen_capture / screen_capture_status / write_document），
        // 全等会把新增工具判成失败 —— 本测试要验的是「媒体能力齐不齐」，不是清单快照。
        assertTrue("媒体工具缺必备项：$media",
            media.containsAll(setOf("screenshot", "vision", "image_gen", "video_gen")))
        assertTrue("媒体工具名不合法：$media", media.all { it.matches(Regex("[a-z][a-z0-9_]*")) })
    }

    @Test
    fun defsHaveNoDuplicateNames() {
        // 同名工具会让端点整张 tools 表 400（OpenAI 要求 function.name 唯一）
        val names = ToolCatalog.defs(null).map { it.name }
        assertEquals(names.size, names.distinct().size)
    }

    @Test
    fun everyDefNameIsEndpointLegal() {
        // OpenAI: ^[a-zA-Z0-9_-]{1,64}$
        val re = Regex("^[A-Za-z0-9_-]{1,64}$")
        ToolCatalog.defs(null).forEach {
            assertTrue("非法工具名：${it.name}", re.matches(it.name))
        }
    }
}
