package com.seltran.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话协议单测 —— 验证哨兵退出码方案的正确性。
 * 无 Android 依赖，纯 JVM 运行。
 */
class SessionProtocolTest {

    @Test
    fun wrap_contains_marker_with_id() {
        val line = SessionProtocol.wrap("echo hi", 7L, "s1")
        assertTrue(line.contains("__CY_DONE_7_"))
        assertTrue(line.startsWith("echo hi"))
        assertTrue(line.contains("__cy_rc"))
    }

    @Test
    fun wrap_multiline_keeps_shell_syntax_valid() {
        // 多行命令（如 heredoc）不能在末尾拼 ';'，否则 bash 报
        // syntax error near unexpected token ';' 且哨兵不执行 → busy 永不结束
        val line = SessionProtocol.wrap("cat > /tmp/a <<'EOF'\nhi\nEOF", 9L, "s")
        assertTrue(line.startsWith("cat > /tmp/a <<'EOF'"))
        assertTrue(line.indexOf("__CY_DONE_9_") > line.indexOf("\nEOF\n"))
        // 哨兵独占一行
        assertTrue(line.lines().any { it.startsWith("__cy_rc=") })
    }

    @Test
    fun exitCode_success() {
        val out = "hello\n__CY_DONE_1_0_0__\n"
        assertEquals(0, SessionProtocol.exitCodeOf(out, 1L, "0"))
    }

    @Test
    fun exitCode_failure() {
        val out = "busybox: not found\n__CY_DONE_2_0_127__\n"
        assertEquals(127, SessionProtocol.exitCodeOf(out, 2L, "0"))
    }

    @Test
    fun exitCode_negative() {
        val out = "\n__CY_DONE_3_0_-1__\n"
        assertEquals(-1, SessionProtocol.exitCodeOf(out, 3L, "0"))
    }

    @Test
    fun exitCode_ignores_old_markers() {
        // 历史命令的标记不能误匹配当前序号
        val out = "__CY_DONE_1_0_0__\nreal output\n__CY_DONE_2_0_1__\n"
        assertEquals(1, SessionProtocol.exitCodeOf(out, 2L, "0"))
        assertNull(SessionProtocol.exitCodeOf(out, 99L, "0"))
    }

    @Test
    fun exitCode_split_across_reads() {
        // 标记被 PTY 拆到两块：累积输出里仍能扫到
        val chunk1 = "some output\n__CY_DO"
        val chunk2 = "NE_4_0_0__\n"
        val acc = chunk1 + chunk2
        assertEquals(0, SessionProtocol.exitCodeOf(acc, 4L, "0"))
    }

    @Test
    fun stripMarkers_removes_echo_only() {
        val raw = listOf(
            "real line 1",
            "$ echo hi ; __cy_rc=\$? ; printf '\\n__CY_DONE_5_%d__\\n' \"\$__cy_rc\"",
            "__CY_DONE_5_0_0__",
            "real line 2",
        ).joinToString("\n")
        val clean = SessionProtocol.stripMarkers(raw)
        assertTrue(clean.contains("real line 1"))
        assertTrue(clean.contains("real line 2"))
        assertFalse(clean.contains("__CY_DONE_"))
        assertFalse(clean.contains("__cy_rc="))
    }

    @Test
    fun stripMarkers_noop_without_markers() {
        val raw = "plain output\nwith lines\n"
        assertEquals(raw, SessionProtocol.stripMarkers(raw))
    }
}
