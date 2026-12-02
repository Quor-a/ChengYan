package com.seltran.mo.lib.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 上游 OS — 新设计系统地基（可读优先，非玻璃）。
 *
 * 设计决策（来自用户反馈）：之前暗玻璃 + 半透明白字导致界面/字体看不清。
 * 这一版所有文字使用**实色、满不透明度**；表面使用 MaterialTheme.colorScheme
 * 的**实色容器**（surface / surfaceVariant / primaryContainer），不再依赖
 * 半透明叠层。玻璃效果仅作为非文字装饰保留在专属修饰符里，绝不承载可读性。
 *
 * 这是"拆旧房子"的统一标尺：排版、间距、形状都从这里取，屏与屏之间节奏一致。
 */

// ── 排版层级 ──────────────────────────────────────────────────────────────
/** 统一字体层级。文字一律实色，不用 alpha 半透明。 */
object SeltranType {
    /** 大标题 / 空状态主标题 */
    val display = TextStyle(
        fontSize = 30.sp, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp, lineHeight = 36.sp
    )
    /** Hero 问候 / 区块大标题 */
    val hero = TextStyle(
        fontSize = 26.sp, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp, lineHeight = 32.sp
    )
    /** 页面标题（设置/工具箱头部） */
    val headline = TextStyle(
        fontSize = 22.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 0.sp, lineHeight = 28.sp
    )
    /** 卡片标题 / 列表项主标题 */
    val title = TextStyle(
        fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp, lineHeight = 24.sp
    )
    /** 小标题 / 区块头 */
    val titleSmall = TextStyle(
        fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp, lineHeight = 20.sp
    )
    /** 正文 */
    val body = TextStyle(
        fontSize = 15.sp, fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp, lineHeight = 22.sp
    )
    /** 次要正文 / 副标题 */
    val bodySmall = TextStyle(
        fontSize = 13.sp, fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp, lineHeight = 18.sp
    )
    /** 标签 / 按钮文字 */
    val label = TextStyle(
        fontSize = 13.sp, fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp, lineHeight = 18.sp
    )
    /** 小标签 / 角标 */
    val labelSmall = TextStyle(
        fontSize = 11.sp, fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp, lineHeight = 14.sp
    )
    /** 启动器大时钟 */
    val clock = TextStyle(
        fontSize = 60.sp, fontWeight = FontWeight.Thin,
        letterSpacing = (-2).sp, lineHeight = 64.sp
    )
}

// ── 间距标尺（4dp 倍数，统一节奏） ─────────────────────────────────────────
object SeltranSpace {
    val xs = 4.dp
    val sm = 8.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
}

// ── 圆角令牌（与 SeltranShapesDefault 对齐：small/medium/large） ──────────────
object SeltranRadius {
    val xs = 12.dp
    val sm = 16.dp   // SeltranShapesDefault.small
    val md = 22.dp   // SeltranShapesDefault.medium
    val lg = 30.dp   // SeltranShapesDefault.large
    val pill = 999.dp
}

// ── 层级 / 阴影令牌（实色表面靠 elevation 区分层级，不靠透明） ───────────────
object SeltranElevation {
    val none = 0.dp
    val low = 1.dp
    val medium = 4.dp
    val high = 8.dp
}

// ── 颜色令牌（设计系统唯一的颜色真相源） ──────────────────────────────────
/**
 * 上游 OS 颜色令牌——Layer1 设计系统里**唯一的颜色真相源**。
 *
 * 旧 [SeltranColor] 时代的分散定义在 Color.kt，现全部委托到本对象；Theme.kt 直接
 * 消费本对象构建 Material3 ColorScheme。于是「改这里一处 → MaterialTheme
 * .colorScheme 与所有 @Composable 自动同步 → 第四层 RenderNode 颜色随之重绘」，
 * 正是四层一根线在颜色维度上的体现。
 *
 * 上游 Nova 视觉身份：暖石墨背景 + 焦橙/琥珀余烬点缀，集中在此便于统一调参（暗/亮双主题共用同一组语义）。
 */
object SeltranColor {
    // ── 品牌主色（上游 Flux：深墨底 + 霓虹紫/青/粉 三色点缀，全屏焕新）──
    /** 霓虹紫 — 新品牌主色。深到足以承载白字（对比 ≥5:1）。 */
    val primary = Color(0xFF7C5CFF)
    /** 更深的紫，用于按下态 / 容器。 */
    val primaryDark = Color(0xFF5B3FD6)
    /** 明亮紫，用于辉光与 hover。 */
    val primaryLight = Color(0xFFA78BFA)
    // 双点缀
    /** 电青 — 承载深色文字。 */
    val secondary = Color(0xFF2DD4BF)
    /** 霓虹粉 — 强调与活跃态。 */
    val tertiary = Color(0xFFFF6FB5)
    // 暗色中性（深墨底，替代原冷藏蓝与暖炭灰）
    val bgDark = Color(0xFF0B0C12)
    val surfaceDark = Color(0xFF15161F)
    val surfaceVariantDark = Color(0xFF1F2030)
    val onSurfaceDark = Color(0xFFECECF4)
    val onSurfaceVariantDark = Color(0xFF9A9CB4)
    val outlineDark = Color(0xFF2A2C3A)
    val outlineVariantDark = Color(0xFF1F2030)
    // 亮色中性（冷纸白）
    val bgLight = Color(0xFFF7F7FB)
    val surfaceLight = Color(0xFFFFFFFF)
    val surfaceVariantLight = Color(0xFFEDEDF4)
    val onSurfaceLight = Color(0xFF14151C)
    val onSurfaceVariantLight = Color(0xFF5C5E72)
    val outlineLight = Color(0xFFE0E0EA)
    val outlineVariantLight = Color(0xFFECECF4)
    // 语义色
    val success = Color(0xFF34D399)
    val warning = Color(0xFFFBBF24)
    val error = Color(0xFFEF4444)
    val info = secondary
    // 渐变停点（紫 → 青 → 粉）
    val gradientStart = Color(0xFF7C5CFF)
    val gradientMid = Color(0xFF2DD4BF)
    val gradientEnd = Color(0xFFFF6FB5)
}
