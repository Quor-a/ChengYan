package com.seltran.ui.components

/*
 * 超长单行文本的排版安全网。
 *
 * 🔴 事故现场（2026-12-08 用户真机崩溃，点工具调用必崩）：
 *   java.lang.IllegalArgumentException: Can't represent a size of 988769 in Constraints
 *       at androidx.compose.ui.unit.Constraints$Companion.bitsNeedForSize(Constraints.kt:403)
 *       at ...finalConstraints-tfFHcEY(LayoutUtils.kt:31)
 *       at ...ParagraphLayoutCache.layoutText-K40F9xA(ParagraphLayoutCache.kt:277)
 *       at ...TextStringSimpleNode.measure-3p2s80s(TextStringSimpleNode.kt:326)
 *
 *   触发条件是**两个东西同时成立**：
 *     ① Text 被放进 `horizontalScroll`（滚动容器给子项的 maxWidth = Constraints.Infinity）
 *     ② Text 不换行（`softWrap = false`，或内容是「一整行」超长串，如 base64 / 压缩 JSON /
 *        长路径 / 单行 minified 代码）
 *
 *   无界宽度下 ParagraphLayoutCache 不换行，直接按「整段文本的固有宽度」去建 Constraints，
 *   而 Compose 的 Constraints 每个维度只有 13 bit、上限 16383px。固有宽度一旦超过这个数
 *   （988769px ≈ 十几万字符的单行）就抛 IllegalArgumentException —— 整个 App 崩掉。
 *
 *   注意：**换行（softWrap = true）救不了**。无界宽度下「换行宽度」也是无限，
 *   文本照样不折行，照样算出超宽固有宽度。所以唯一根治办法是**别让单行文本的
 *   固有宽度超过 16383px** —— 把超长行切成若干段、每段单独排版。
 *
 *   分段的取舍：
 *     · 普通长度的行完全不切，仍然是「一段 = 一个 Text」，视觉与性能零变化；
 *     · 只有超过 safeChars 的行才被切成多段（每段换行显示），内容一个字符不丢；
 *     · 每段宽度 ≤ safeChars × 最坏单字符宽，留足余量后必定 < 16383px。
 */

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity

/** Compose Constraints 的单维上限（`Constraints.MAX_DIMENSION`），超过就抛异常。 */
const val CONSTRAINTS_MAX_PX = 16383

/**
 * 保守估算「一个字符最坏占多少像素」。
 *
 * 按最宽的全角字符 1em 估，再乘 1.15 的字距/字形余量；fontScale 取系统无障碍缩放
 * （最大可到 2.0 以上），density 取 xxxhdpi 的 4.0 —— 两个都按最坏情况算。
 */
private fun worstCharPx(density: Float, fontScale: Float, fontSizeSp: Float = 13f): Float =
    fontSizeSp * density * fontScale * 1.15f

/**
 * 把文本切成「可安全单行排版」的片段。
 *
 * 规则：
 *   · 长度 ≤ safeChars 的连续短行**合并成一段**（保留换行符）—— 正常内容仍只产生 1 个 Text；
 *   · 长度 > safeChars 的行按 safeChars 硬切，每段独立成段。
 *
 * 结果：任何一段的最坏像素宽 = safeChars × worstCharPx ≤ 安全预算（默认 12000px < 16383）。
 */
fun safeTextSegments(text: String, safeChars: Int): List<String> {
    val limit = safeChars.coerceAtLeast(16)
    if (text.isEmpty()) return listOf("")
    val out = ArrayList<String>()
    val buf = StringBuilder()
    fun flush() {
        if (buf.isNotEmpty()) {
            out.add(buf.toString())
            buf.setLength(0)
        }
    }
    // 逐行处理，避免对整段做 split 时产生大量临时字符串
    var lineStart = 0
    while (lineStart <= text.length) {
        val nl = text.indexOf('\n', lineStart)
        val line = if (nl < 0) text.substring(lineStart) else text.substring(lineStart, nl)
        if (line.length <= limit) {
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(line)
        } else {
            flush()
            var i = 0
            while (i < line.length) {
                out.add(line.substring(i, minOf(i + limit, line.length)))
                i += limit
            }
        }
        if (nl < 0) break
        lineStart = nl + 1
        if (lineStart == text.length) { // 末尾换行符：补一个空行，保证行数不丢
            buf.append('\n')
            break
        }
    }
    flush()
    return out.ifEmpty { listOf("") }
}

/**
 * 记忆化的安全分段（组合函数内用）。
 *
 * [fontSizeSp] 传该 Text 的字号，保证估算按实际字号算；不传按 13sp 保守估算。
 */
@Composable
fun rememberSafeTextSegments(text: String, fontSizeSp: Float = 13f): List<String> {
    val density = LocalDensity.current
    val safeChars = remember(density, fontSizeSp) {
        val worst = worstCharPx(density.density, density.fontScale, fontSizeSp)
        (12000f / worst).toInt().coerceIn(32, 4000)
    }
    return remember(text, safeChars) { safeTextSegments(text, safeChars) }
}
