package com.chengyan.app.net

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具分发路由回归测试。
 *
 * 背景（v1.9.39 真实事故）：ChatViewModel 的路由判据是 `name.startsWith("phone_")`，
 * 于是 PhoneTools 里那五个**不以 phone_ 开头**的工具——
 * `virtual_screen` / `adb_shell` / `root_shell` / `plugin` / `workspace`——
 * 全部落到内置工具分支，模型一调就收到「未知工具：virtual_screen」，
 * 表现为「工具没注册」，反复重试永远失败。
 *
 * 这个测试锁死两件事：
 *  1. [PhoneTools.owns] 必须覆盖全部五种前缀形态；
 *  2. [PhoneTools.OWNED_TOOLS] 必须与 [PhoneTools.definitionsJson] 实际声明的工具集完全一致，
 *     防止以后有人在 definitionsJson 里加了新工具却忘了登记（再次出现"定义了却调不动"）。
 */
class PhoneToolsRoutingTest {

    private fun declaredNames(): Set<String> {
        val arr: JsonArray = PhoneTools.definitionsJson()
        return arr.mapNotNull { el ->
            (el as? JsonObject)
                ?.get("function")?.jsonObject
                ?.get("name")?.jsonPrimitive?.let { (it as JsonPrimitive).content }
        }.toSet()
    }

    @Test fun nonPhonePrefixedToolsAreOwned() {
        // 这五个是事故当事人，必须全部认领
        listOf("virtual_screen", "adb_shell", "root_shell", "plugin", "workspace").forEach {
            assertTrue("PhoneTools 必须负责 $it，否则会掉进内置工具分支报「未知工具」", PhoneTools.owns(it))
        }
    }

    @Test fun phonePrefixedToolsAreOwned() {
        listOf("phone_info", "phone_sms", "phone_screen", "phone_sys", "phone_media").forEach {
            assertTrue(PhoneTools.owns(it))
        }
    }

    @Test fun builtinToolsAreNotOwned() {
        listOf("web_search", "linux", "ask_user", "calculator", "get_current_time", "mcp_x_y", "conn_github").forEach {
            assertFalse("$it 不属于 PhoneTools，不应被认领", PhoneTools.owns(it))
        }
    }

    @Test fun ownedSetMatchesDeclaredTools() {
        assertEquals(
            "OWNED_TOOLS 与 definitionsJson 声明的工具集不一致：新增工具时两处都要改",
            declaredNames(),
            PhoneTools.OWNED_TOOLS,
        )
    }
}
