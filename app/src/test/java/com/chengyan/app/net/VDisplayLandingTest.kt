package com.chengyan.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨屏拉起落点回读的解析规则（`VirtualScreenManager.displaysRunning`）。
 *
 * 为什么值得单测：`am start --display N` **退出码 0 不等于落在目标屏**。目标应用在主屏已有
 * task 时，系统会把它带到前台并打印 "Activity not started, intent has been delivered to
 * currently running top-most instance"，退出码仍是 0。不回读就会「假成功」，用户看到的表现是
 * 「说在虚拟屏打开了，结果跳到我手机上」。
 *
 * 样本取自 ZorvAI 设备实测（API 35，`dumpsys activity activities | grep -E '^ *Display #|ActivityRecord'`）。
 */
class VDisplayLandingTest {

    private val dump = """
        Display #0 (activities from top to bottom):
          * Task{9c1f2a3 #123 type=standard A=10051:com.tencent.mm}
            mResumedActivity=ActivityRecord{111 aaa u0 com.tencent.mm/.ui.LauncherUI t123}
          * Task{8b2c4d5 #124 type=standard A=10052:com.android.settings}
            ActivityRecord{222 bbb u0 com.android.settings/.Settings t124}
        Display #2 (activities from top to bottom):
          * Task{7a3b5c6 #494 type=standard A=10053:com.example.app}
            topResumedActivity=ActivityRecord{333 ccc u0 com.example.app/.MainActivity t494}
    """.trimIndent()

    @Test
    fun `包只出现在真实屏时返回 display 0`() {
        assertEquals(setOf(0), VirtualScreenManager.displaysRunning("com.tencent.mm", dump))
    }

    @Test
    fun `包出现在虚拟屏时返回对应 displayId`() {
        assertEquals(setOf(2), VirtualScreenManager.displaysRunning("com.example.app", dump))
    }

    @Test
    fun `同一个包出现在两块屏时两个都返回`() {
        val mixed = dump.replace(
            "Display #2 (activities from top to bottom):",
            "Display #2 (activities from top to bottom):\n    topResumedActivity=ActivityRecord{444 ddd u0 com.tencent.mm/.ui.LauncherUI t500}",
        )
        assertEquals(setOf(0, 2), VirtualScreenManager.displaysRunning("com.tencent.mm", mixed))
    }

    @Test
    fun `Task 行的 affinity 不算落点`() {
        // Task 行里只有 A=10053:com.example.app（affinity），没有 ActivityRecord 行
        val onlyAffinity = """
            Display #1 (activities from top to bottom):
              * Task{5e6f7a8 #200 type=standard A=10053:com.example.app}
        """.trimIndent()
        assertTrue(VirtualScreenManager.displaysRunning("com.example.app", onlyAffinity).isEmpty())
    }

    @Test
    fun `包名必须精确匹配不吞前缀相同的别的包`() {
        val similar = """
            Display #3 (activities from top to bottom):
                ActivityRecord{555 eee u0 com.example.appbeta/.Main t1}
        """.trimIndent()
        assertTrue(VirtualScreenManager.displaysRunning("com.example.app", similar).isEmpty())
    }

    @Test
    fun `解析不出分组时返回空集而不是瞎猜`() {
        assertTrue(VirtualScreenManager.displaysRunning("com.any.app", "no display here").isEmpty())
        assertTrue(VirtualScreenManager.displaysRunning("", dump).isEmpty())
    }
}
