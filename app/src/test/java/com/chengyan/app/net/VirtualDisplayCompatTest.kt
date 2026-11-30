package com.chengyan.app.net

import org.junit.Assert.*
import org.junit.Test

/** 后台虚拟屏落点/尺寸兼容层的纯逻辑回归测试。 */
class VirtualDisplayCompatTest {

    @Test
    fun launcherComponentTakesLastQualifiedLine() {
        val out = """
            priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false
            com.tencent.mm/.ui.LauncherUI
        """.trimIndent()
        assertEquals("com.tencent.mm/.ui.LauncherUI", VirtualDisplayCompat.parseLauncherComponent(out, "com.tencent.mm"))
    }

    @Test
    fun launcherComponentRejectsOtherPackage() {
        val out = "com.other.app/.MainActivity\n"
        assertNull(VirtualDisplayCompat.parseLauncherComponent(out, "com.tencent.mm"))
    }

    @Test
    fun launchFailureDetected() {
        assertTrue(VirtualDisplayCompat.isLaunchFailure("Error type 3: Unknown option --window-mode"))
        assertTrue(VirtualDisplayCompat.isLaunchFailure("java.lang.SecurityException: Permission denied"))
        assertFalse(VirtualDisplayCompat.isLaunchFailure("Starting: Intent { cmp=com.x/.Main }"))
    }

    @Test
    fun topActivityIsTakenFromTargetDisplayOnly() {
        val dump = """
            Display #0 (Active)
              ResumedActivity: ActivityRecord{0 u0 com.mm/.Main t1}
            Display #2 (Active)
              ActivityRecord{1 u0 com.tencent.mm/.ui.LauncherUI t7}
              ActivityRecord{2 u0 com.android.launcher3/.Launcher t2}
            Display #3 (Active)
              ActivityRecord{3 u0 com.zz/.Act t9}
        """.trimIndent()
        val top = VirtualDisplayCompat.parseTopActivity(dump, 2)
        assertNotNull(top)
        assertTrue(top!!.contains("com.tencent.mm"))
        // 必须取栈顶第一条，不能取同段里的桌面
        assertFalse(top.contains("launcher3"))
    }

    @Test
    fun topActivityAbsentWhenDisplayMissing() {
        val dump = "Display #0 (Active)\n  ActivityRecord{1 u0 com.a/.A t1}\n"
        assertNull(VirtualDisplayCompat.parseTopActivity(dump, 9))
    }

    @Test
    fun landedOnlyForTargetPackage() {
        assertTrue(VirtualDisplayCompat.isLanded("com.tencent.mm/.ui.LauncherUI", "com.tencent.mm"))
        assertFalse(VirtualDisplayCompat.isLanded("com.android.launcher3/.Launcher", "com.tencent.mm"))
        assertFalse(VirtualDisplayCompat.isLanded(null, "com.tencent.mm"))
    }

    @Test
    fun pngValidationRejectsShellErrorText() {
        assertFalse(VirtualDisplayCompat.isPng("screencap: unknown option -d".toByteArray()))
        assertNull(VirtualDisplayCompat.pngSize(null))
    }

    @Test
    fun pngSizeReadsIhdr() {
        val b = ByteArray(33)
        b[0] = 0x89.toByte(); b[1] = 0x50.toByte(); b[2] = 0x4E.toByte(); b[3] = 0x47.toByte()
        b[16] = 0; b[17] = 0; b[18] = 4; b[19] = 0x40  // 1088
        b[20] = 0; b[21] = 0; b[22] = 8; b[23] = 0xC0.toByte()  // 2240
        assertEquals(1088 to 2240, VirtualDisplayCompat.pngSize(b))
    }
}
