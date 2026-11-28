package com.chengyan.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁死「功能选择器 → 工具白名单」的语义（v1.9.40 架构收口）。
 *
 * 背景：这里曾连续错三轮——
 *   1. `n in allowed` 拿工具名比来源 id → 勾任何一项整表清空；
 *   2. `sourceAllows(n, allowed)` 与调用方「已展开成工具名」打架 → 同上；
 *   3. 展开结果为空时 `ifEmpty { null }` 兜底成全量 → 选了没连上的来源反而变成"全都可用"。
 *
 * 这组用例只在**不依赖 Context** 的内置/手机两来源上验证（ToolCatalog.defs(null) 不读
 * SharedPreferences），MCP/连接器分支由 Instrumented 或人工真机覆盖。
 */
class ToolCatalogTest {

    @Test
    fun emptySelectionMeansAll() {
        // 不选 = 全部可用 → 返回 null（而不是空集），调用方据此下发全量
        assertNull(ToolCatalog.allowedNames(null, emptyList()))
    }

    @Test
    fun builtinSelectionKeepsBuiltinAndAlwaysAllowed() {
        val names = ToolCatalog.allowedNames(null, listOf("builtin"))!!
        assertTrue("内置来源应包含 web_search", names.contains("web_search"))
        assertTrue("ask_user 必须常驻", names.contains("ask_user"))
        assertFalse("内置来源不应带出手机工具", names.contains("phone_sms"))
        assertFalse("内置来源不应带出手机工具", names.contains("phone_contacts"))
    }

    @Test
    fun phoneSelectionKeepsPhoneToolsOnly() {
        val names = ToolCatalog.allowedNames(null, listOf("phone"))!!
        assertTrue(names.contains("phone_sms"))
        assertFalse("手机来源不应带出联网搜索", names.contains("web_search"))
        assertTrue("ask_user 必须常驻", names.contains("ask_user"))
    }

    @Test
    fun unknownSourceYieldsNoToolsExceptAlwaysAllowed() {
        // 关键回归：选了没连上的 MCP/连接器 → **空集**（只剩 ask_user），
        // 绝不退回"全量下发"，否则用户永远发现不了连接没生效。
        val names = ToolCatalog.allowedNames(null, listOf("mcp_not_connected"))!!
        assertEquals(setOf("ask_user"), names)
    }

    @Test
    fun builtinAndPhoneUnion() {
        val names = ToolCatalog.allowedNames(null, listOf("builtin", "phone"))!!
        assertTrue(names.contains("web_search"))
        assertTrue(names.contains("phone_sms"))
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
