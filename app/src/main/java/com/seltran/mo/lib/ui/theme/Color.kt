package com.seltran.mo.lib.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 上游 OS — Premium "Aurora" design tokens.
 * Dark-first luxury palette: deep-space neutrals + electric indigo/teal dual accent.
 * These tokens feed the Material3 ColorScheme in Theme.kt, so every screen that
 * reads MaterialTheme.colorScheme instantly inherits the new premium look.
 */

/**
 * 上游 OS — Color aliases.
 *
 * 颜色令牌现已统一到 [SeltranColor]（定义在 SeltranDesign.kt，Layer1 设计系统单一真相源）。
 * 本文件仅保留对外别名以兼容旧引用；新代码请直接用 `SeltranColor.*` 或
 * `MaterialTheme.colorScheme.*`。改 [SeltranColor] 一处，主题与全部界面自动同步。
 */

// ── Brand accents ───────────────────────────────────────────────
val SeltranPrimary = SeltranColor.primary
val SeltranPrimaryDark = SeltranColor.primaryDark
val SeltranPrimaryLight = SeltranColor.primaryLight

val SeltranSecondary = SeltranColor.secondary
val SeltranTertiary = SeltranColor.tertiary

// ── Dark theme neutrals ────────────────────────────────────────
val SeltranBgDark = SeltranColor.bgDark
val SeltranSurfaceDark = SeltranColor.surfaceDark
val SeltranSurfaceVariantDark = SeltranColor.surfaceVariantDark
val SeltranOnSurfaceDark = SeltranColor.onSurfaceDark
val SeltranOnSurfaceVariantDark = SeltranColor.onSurfaceVariantDark
val SeltranOutlineDark = SeltranColor.outlineDark
val SeltranOutlineVariantDark = SeltranColor.outlineVariantDark

// ── Light theme neutrals ───────────────────────────────────────
val SeltranBgLight = SeltranColor.bgLight
val SeltranSurfaceLight = SeltranColor.surfaceLight
val SeltranSurfaceVariantLight = SeltranColor.surfaceVariantLight
val SeltranOnSurfaceLight = SeltranColor.onSurfaceLight
val SeltranOnSurfaceVariantLight = SeltranColor.onSurfaceVariantLight
val SeltranOutlineLight = SeltranColor.outlineLight
val SeltranOutlineVariantLight = SeltranColor.outlineVariantLight

// ── Semantic colors ────────────────────────────────────────────
val SeltranSuccess = SeltranColor.success
val SeltranWarning = SeltranColor.warning
val SeltranError = SeltranColor.error
val SeltranInfo = SeltranColor.info

// ── Gradient stops ─────────────────────────────────────────────
val SeltranGradientStart = SeltranColor.gradientStart
val SeltranGradientMid = SeltranColor.gradientMid
val SeltranGradientEnd = SeltranColor.gradientEnd

/**
 * Legacy template aliases — kept ONLY for source compatibility with the
 * unused ThemeColorSchemeResolver. Do not use these in new code.
 */
val Purple80 = SeltranColor.primary
val PurpleGrey80 = SeltranColor.secondary
val Pink80 = SeltranColor.tertiary
val Purple40 = SeltranColor.primaryDark
val PurpleGrey40 = SeltranColor.onSurfaceVariantLight
val Pink40 = Color(0xFF7D5260)
