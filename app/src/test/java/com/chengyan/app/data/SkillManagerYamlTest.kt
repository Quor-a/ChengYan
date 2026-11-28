package com.chengyan.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SkillManager frontmatter YAML 转义往返单测（纯 JVM）。
 *
 * 反射调用两个私有纯函数 escYaml/splitFront，避开 Android Context 依赖：
 * save() 用 escYaml 写盘，list() 用 splitFront 读回，两者必须严格互逆，
 * 否则用户名称/描述里的引号、反斜杠会在 UI 与 system prompt 注入里被污染。
 */
class SkillManagerYamlTest {

    private fun escYaml(v: String): String = invoke("escYaml", v) as String

    @Suppress("UNCHECKED_CAST")
    private fun splitFront(text: String): Pair<Map<String, String>, String> =
        invoke("splitFront", text) as Pair<Map<String, String>, String>

    private fun invoke(name: String, vararg args: Any): Any? {
        val m = SkillManager::class.java.declaredMethods.first { it.name == name }
        m.isAccessible = true
        return m.invoke(SkillManager, *args)
    }

    @Test
    fun roundTrip_quotes_and_backslashes() {
        val original = "审查\"代码\" A\\B"
        val saved = escYaml(original)
        val md = "---\nname: $saved\ndescription: $saved\n---\n\n正文"
        val (front, body) = splitFront(md)
        assertEquals(original, front["name"])
        assertEquals(original, front["description"])
        assertEquals("\n正文", body)
    }

    @Test
    fun roundTrip_lookalike_escape_sequence() {
        // 原值本身含 反斜杠+引号：编码后是 \" 的转义串，解码必须还原成原始两字符，不多不少
        val original = "路径\\\"带引号"
        val saved = escYaml(original)
        val md = "---\nname: $saved\n---\nbody"
        val (front, _) = splitFront(md)
        assertEquals(original, front["name"])
    }

    @Test
    fun singleQuoted_keeps_backslash_literal() {
        // YAML 单引号语义：反斜杠是字面量，不做反转义
        val md = "---\nname: 'A\\B'\n---\nbody"
        val (front, _) = splitFront(md)
        assertEquals("A\\B", front["name"])
    }

    @Test
    fun bareValue_unchanged() {
        val md = "---\nname: 代码审查\n---\nbody"
        val (front, _) = splitFront(md)
        assertEquals("代码审查", front["name"])
    }
}
