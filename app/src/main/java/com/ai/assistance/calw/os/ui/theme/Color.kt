package com.ai.assistance.calw.os.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Calw OS — Premium "Aurora" design tokens.
 * Dark-first luxury palette: deep-space neutrals + electric indigo/teal dual accent.
 * These tokens feed the Material3 ColorScheme in Theme.kt, so every screen that
 * reads MaterialTheme.colorScheme instantly inherits the new premium look.
 */

/**
 * Calw OS — Color aliases.
 *
 * 颜色令牌现已统一到 [CalwColor]（定义在 CalwDesign.kt，Layer1 设计系统单一真相源）。
 * 本文件仅保留对外别名以兼容旧引用；新代码请直接用 `CalwColor.*` 或
 * `MaterialTheme.colorScheme.*`。改 [CalwColor] 一处，主题与全部界面自动同步。
 */

// ── Brand accents ───────────────────────────────────────────────
val CalwPrimary = CalwColor.primary
val CalwPrimaryDark = CalwColor.primaryDark
val CalwPrimaryLight = CalwColor.primaryLight

val CalwSecondary = CalwColor.secondary
val CalwTertiary = CalwColor.tertiary

// ── Dark theme neutrals ────────────────────────────────────────
val CalwBgDark = CalwColor.bgDark
val CalwSurfaceDark = CalwColor.surfaceDark
val CalwSurfaceVariantDark = CalwColor.surfaceVariantDark
val CalwOnSurfaceDark = CalwColor.onSurfaceDark
val CalwOnSurfaceVariantDark = CalwColor.onSurfaceVariantDark
val CalwOutlineDark = CalwColor.outlineDark
val CalwOutlineVariantDark = CalwColor.outlineVariantDark

// ── Light theme neutrals ───────────────────────────────────────
val CalwBgLight = CalwColor.bgLight
val CalwSurfaceLight = CalwColor.surfaceLight
val CalwSurfaceVariantLight = CalwColor.surfaceVariantLight
val CalwOnSurfaceLight = CalwColor.onSurfaceLight
val CalwOnSurfaceVariantLight = CalwColor.onSurfaceVariantLight
val CalwOutlineLight = CalwColor.outlineLight
val CalwOutlineVariantLight = CalwColor.outlineVariantLight

// ── Semantic colors ────────────────────────────────────────────
val CalwSuccess = CalwColor.success
val CalwWarning = CalwColor.warning
val CalwError = CalwColor.error
val CalwInfo = CalwColor.info

// ── Gradient stops ─────────────────────────────────────────────
val CalwGradientStart = CalwColor.gradientStart
val CalwGradientMid = CalwColor.gradientMid
val CalwGradientEnd = CalwColor.gradientEnd

/**
 * Legacy template aliases — kept ONLY for source compatibility with the
 * unused ThemeColorSchemeResolver. Do not use these in new code.
 */
val Purple80 = CalwColor.primary
val PurpleGrey80 = CalwColor.secondary
val Pink80 = CalwColor.tertiary
val Purple40 = CalwColor.primaryDark
val PurpleGrey40 = CalwColor.onSurfaceVariantLight
val Pink40 = Color(0xFF7D5260)
