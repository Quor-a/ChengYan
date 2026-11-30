package com.chengyan.app.net

/**
 * 后台虚拟屏的「尺寸 / 启动 / 落点」兼容层（纯 JVM 逻辑，无 Android 依赖，可单测）。
 *
 * 为什么需要它：Shower 服务端的 launchApp 用 `ActivityOptions.setLaunchDisplayId()`
 * 拉应用，但**不保证全屏、也不回读落点**。于是会出现：
 *  - 虚拟屏里只有桌面（目标没真正拉进去）；
 *  - 应用起来了但以自由窗口小窗显示，不是全屏；
 *  - AIDL 返回成功，AI 就以为应用已经打开，截屏却不对。
 *
 * 这里把三件事收口：从 resolve-activity 结果里取真实组件、识别 am start 的失败输出、
 * 从 dumpsys 里判定某个 displayId 上真正的顶层 Activity。
 */
object VirtualDisplayCompat {

    /**
     * `cmd package resolve-activity --brief -c android.intent.category.LAUNCHER <pkg>`
     * 的输出最后一行形如 `com.tencent.mm/.ui.LauncherUI`。取倒数第一个含 `/` 且包名匹配的行。
     */
    fun parseLauncherComponent(output: String, pkg: String): String? =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.contains('/') && !it.startsWith("priority=") }
            .map { it.substringBefore(' ').substringBefore('\t') }
            .lastOrNull { component ->
                val p = component.substringBefore('/')
                p.equals(pkg, ignoreCase = true) || p.startsWith("$pkg.")
            }

    /** am start 的错误关键字。成功输出通常只有 "Starting: Intent { ... }"。 */
    fun isLaunchFailure(output: String): Boolean {
        val o = output.lowercase()
        return listOf(
            "error type", "unknown option", "exception", "permission denied",
            "does not exist", "not found", "has no activity", "security exception",
            "activity not started", "bad component",
        ).any { o.contains(it) }
    }

    /**
     * 从 `dumpsys activity activities` 里取指定 display 的顶层 Activity。
     *
     * dumpsys 按 `Display #<id>` 分段，段内每条 `ActivityRecord{...}` 是一个栈里的 Activity；
     * 取**第一条**（栈顶）而不是最后一条（栈底）。绝不能只看全局第一个 ActivityRecord，
     * 否则永远拿到主屏的应用。
     */
    fun parseTopActivity(dumpsys: String, displayId: Int): String? {
        val header = "Display #$displayId"
        var inTarget = false
        for (raw in dumpsys.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("Display #")) {
                inTarget = line.startsWith(header) &&
                    (line.removePrefix(header).firstOrNull()?.isWhitespace() == true ||
                        line.length == header.length)
                continue
            }
            if (!inTarget) continue
            val i = line.indexOf("ActivityRecord{")
            if (i >= 0) {
                val body = line.substring(i + "ActivityRecord{".length)
                // 形如 "0 u0 com.xx/.Activity t123}" → 取到包名/组件为止
                val token = body.split(Regex("[\\s}]")).firstOrNull { seg ->
                    seg.contains('/') || seg.contains('.')
                }
                if (!token.isNullOrBlank()) return token.take(160)
            }
        }
        return null
    }

    /** 落点是否确实是目标应用。顶层是桌面/别的包都算没落进去。 */
    fun isLanded(topActivity: String?, pkg: String): Boolean {
        if (topActivity.isNullOrBlank()) return false
        val p = topActivity.substringBefore('/').substringBefore(' ')
        return p.equals(pkg, ignoreCase = true) || p.startsWith("$pkg.")
    }

    /** 必须是真 PNG，绝不能把 shell 的错误文本当图片回给模型。 */
    fun isPng(bytes: ByteArray?): Boolean =
        bytes != null && bytes.size > 24 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()

    /** PNG IHDR 宽高（大端，偏移 16/20）。非 PNG 返回 null。 */
    fun pngSize(bytes: ByteArray?): Pair<Int, Int>? {
        if (!isPng(bytes)) return null
        fun be(i: Int) = ((bytes!![i].toInt() and 0xFF) shl 24) or
            ((bytes[i + 1].toInt() and 0xFF) shl 16) or
            ((bytes[i + 2].toInt() and 0xFF) shl 8) or
            (bytes[i + 3].toInt() and 0xFF)
        return be(16) to be(20)
    }
}
