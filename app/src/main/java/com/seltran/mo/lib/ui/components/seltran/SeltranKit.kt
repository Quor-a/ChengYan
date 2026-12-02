package com.seltran.mo.lib.ui.components.seltran

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import com.seltran.mo.lib.ui.theme.SeltranGradientEnd
import com.seltran.mo.lib.ui.theme.SeltranGradientMid
import com.seltran.mo.lib.ui.theme.SeltranGradientStart
import com.seltran.mo.lib.ui.theme.SeltranPrimary
import com.seltran.mo.lib.ui.theme.SeltranSecondary
import com.seltran.mo.lib.ui.theme.SeltranShapesDefault
import com.seltran.mo.lib.ui.theme.SeltranTertiary
import com.seltran.mo.lib.ui.components.seltran.SeltranText
import com.seltran.mo.lib.ui.components.seltran.SeltranIcon
import com.seltran.mo.lib.ui.theme.SeltranType

/**
 * ════════════════════════════════════════════════════════════════════════════
 *  SeltranKit — 品牌组件库（可读性优先 · 实色版）
 *
 *  设计纪律（来自用户反馈，2026-07-13）：
 *  - 所有表面使用 MaterialTheme.colorScheme 的**实色容器**，不使用半透明叠层。
 *  - 所有文字使用**满不透明度**实色（onSurface / onSurfaceVariant / onPrimary），
 *    绝不使用 Color.White.copy(alpha=…) 这类低对比写法。
 *  - 渐变仅用于按钮填充等"实色面积"，绝不用于文字（BOM 不支持 Text(brush=)）。
 *  - 玻璃/光晕等装饰留在专属修饰符，不在本库内承载可读性。
 *
 *  这些组件被启动器、聊天、设置、工具箱、导航等所有层复用，是"新房子"的砖瓦。
 * ════════════════════════════════════════════════════════════════════════════
 */

// ── 渐变笔刷（仅用于实色表面，如按钮/头像环） ──────────────────────────────
fun seltranBrandGradient(
    start: Offset = Offset(0f, 0f),
    end: Offset = Offset(1000f, 1000f),
): Brush = Brush.linearGradient(
    colors = listOf(SeltranGradientStart, SeltranGradientMid, SeltranGradientEnd),
    start = start,
    end = end,
)

/**
 * 霓虹辉光：在实色表面外缘沿 shape 圆角轮廓绘制一圈品牌色柔光（glow）。
 * 通过 graphicsLayer 的彩色 elevation 阴影实现，深色模式下尤为明显。
 * 调用约定：作为 modifier 链最外层（在 clip/background/border 之前），
 *   例如 `.neonGlow(shape).clip(shape).background(...).border(2.dp, seltranBrandGradient(), shape)`。
 */
fun Modifier.neonGlow(
    shape: Shape,
    color: Color = SeltranGradientStart,
    elevation: Dp = 12.dp,
): Modifier = this.graphicsLayer {
    shadowElevation = elevation.toPx()
    this.shape = shape
    clip = false
    spotShadowColor = color.copy(alpha = 0.55f)
    ambientShadowColor = color.copy(alpha = 0.55f)
}

fun seltranAccentGradient(
    start: Offset = Offset(0f, 0f),
    end: Offset = Offset(1000f, 1000f),
): Brush = Brush.linearGradient(
    colors = listOf(SeltranSecondary, SeltranTertiary),
    start = start,
    end = end,
)

// ── Card ────────────────────────────────────────────────────────────────────
/**
 * 实色品牌卡片——上游 OS 的原子容器，同时是 Material3 Card / OutlinedCard /
 * ElevatedCard 的**即插即替替身**：签名兼容 M3 的 colors / elevation / border /
 * onClick / enabled / interactionSource，因此全仓只需把 `SeltranCard(` 机械改名为
 * `SeltranCard(` 即可统一到品牌设计系统，无需改写任何参数。
 *
 * 设计纪律：
 * - 容器色：accent=true 用 primaryContainer 实色；否则沿用调用方传入的
 *   colors.containerColor（默认 scheme.surface），保证零视觉回退。
 * - 始终带 1.dp outlineVariant 描边，给 surface-on-surface 的卡片清晰边界。
 * - elevation 参数被接受但由本库接管（tonalElevation），避免半透明阴影。
 */
@Composable
fun SeltranCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(SeltranShapesDefault.large),
    colors: CardColors = CardDefaults.cardColors(),
    elevation: CardElevation = CardDefaults.cardElevation(),
    border: androidx.compose.foundation.BorderStroke? = null,
    accent: Boolean = false,
    glow: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(SeltranShapesDefault.medium),
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor = if (accent) scheme.primaryContainer else colors.containerColor
    val contentColor = if (accent) scheme.onPrimaryContainer else colors.contentColor
    val resolvedBorder = border ?: androidx.compose.foundation.BorderStroke(
        1.dp,
        if (accent) scheme.primary else scheme.outlineVariant,
    )

    Surface(
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        enabled = enabled,
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            )
            .then(
                if (glow) {
                    Modifier.shadow(
                        elevation = 8.dp,
                        shape = shape,
                        ambientColor = SeltranPrimary.copy(alpha = 0.35f),
                        spotColor = SeltranPrimary.copy(alpha = 0.35f),
                    )
                } else {
                    Modifier
                }
            ),
        shape = shape,
        color = containerColor,
        border = resolvedBorder,
        tonalElevation = if (glow) 4.dp else 1.dp,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Column(Modifier.padding(contentPadding)) { content() }
        }
    }
}

// ── Button ──────────────────────────────────────────────────────────────────
enum class SeltranButtonVariant { Gradient, Tonal, Outline, Ghost }

/**
 * 实色品牌按钮，带磁吸按压缩放 + 涟漪。
 * Gradient = 品牌渐变实色填充 + 白字；Tonal = primaryContainer 实色；Outline = 描边；Ghost = 透明。
 */
@Composable
fun SeltranButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: SeltranButtonVariant = SeltranButtonVariant.Gradient,
    shape: Shape = RoundedCornerShape(SeltranShapesDefault.medium),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "seltranBtnScale")

    val scheme = MaterialTheme.colorScheme
    val brush = if (variant == SeltranButtonVariant.Gradient) seltranBrandGradient() else null
    val solidBg: Color = when (variant) {
        SeltranButtonVariant.Tonal -> scheme.primaryContainer
        else -> Color.Transparent
    }
    val contentColor: Color = when (variant) {
        SeltranButtonVariant.Gradient -> scheme.onPrimary
        SeltranButtonVariant.Tonal -> scheme.onPrimaryContainer
        SeltranButtonVariant.Outline -> scheme.primary
        SeltranButtonVariant.Ghost -> scheme.primary
    }

    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .defaultMinSize(minHeight = 44.dp, minWidth = 64.dp)
            .clip(shape)
            .then(if (brush != null) Modifier.background(brush, shape) else Modifier.background(solidBg, shape))
            .then(
                if (variant == SeltranButtonVariant.Outline) {
                    Modifier.border(1.5.dp, scheme.primary, shape)
                } else {
                    Modifier
                }
            )
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

// ── Icon button ─────────────────────────────────────────────────────────────
/**
 * 实色圆形图标按钮。默认底色 surfaceVariant（实色），内容色 onSurface（实色）。
 */
@Composable
fun SeltranIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 40.dp,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(scheme.surfaceVariant, CircleShape)
            .border(1.dp, scheme.outlineVariant, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint) { content() }
    }
}

// ── Chip ────────────────────────────────────────────────────────────────────
/**
 * 筛选 / 选择芯片。选中 = primary 实色填充 + onPrimary 文字；未选 = surfaceVariant 实色。
 */
@Composable
fun SeltranChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    label: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val contentColor = if (selected) scheme.onPrimary else scheme.onSurface
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(SeltranShapesDefault.small))
            .then(
                if (selected) {
                    Modifier.background(scheme.primary, RoundedCornerShape(SeltranShapesDefault.small))
                } else {
                    Modifier.background(scheme.surfaceVariant, RoundedCornerShape(SeltranShapesDefault.small))
                }
            )
            .border(
                1.dp,
                if (selected) scheme.primary else scheme.outlineVariant,
                RoundedCornerShape(SeltranShapesDefault.small),
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (leadingIcon != null) leadingIcon()
                ProvideTextStyle(
                    value = SeltranType.label.copy(color = contentColor),
                    content = label,
                )
            }
        }
    }
}

// ── List item ───────────────────────────────────────────────────────────────
/**
 * 图标 + 标题（+ 可选副标题）+ 可选尾部槽。用于设置行、工具箱条目、导航项、聊天元数据。
 * 文字实色：标题 onSurface，副标题 onSurfaceVariant。
 */
@Composable
fun SeltranListItem(
    modifier: Modifier = Modifier,
    leading: @Composable (() -> Unit)? = null,
    title: @Composable () -> Unit,
    subtitle: @Composable (() -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    minHeight: Dp = 56.dp,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .heightIn(min = minHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) leading()
        Column(modifier = Modifier.weight(1f)) {
            ProvideTextStyle(
                value = SeltranType.titleSmall.copy(color = scheme.onSurface),
                content = title,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                ProvideTextStyle(
                    value = SeltranType.body.copy(color = scheme.onSurfaceVariant),
                    content = subtitle,
                )
            }
        }
        if (trailing != null) trailing()
    }
}


// ── Pill (search / input wrapper) ───────────────────────────────────────────
/**
 * 实色搜索 / 输入胶囊。无状态容器——调用方填入图标 + 输入框。
 */
@Composable
fun SeltranPill(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(SeltranShapesDefault.small)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(scheme.surfaceVariant, shape)
            .border(1.dp, scheme.outlineVariant, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

// ── Avatar ──────────────────────────────────────────────────────────────────
/**
 * 渐变环头像。显示 painter（裁剪）或首字母。
 */
@Composable
fun SeltranAvatar(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    painter: Painter? = null,
    initials: String? = null,
    ringColors: List<Color> = listOf(SeltranGradientStart, SeltranGradientEnd),
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(size)
            .border(width = 2.dp, brush = Brush.linearGradient(ringColors), shape = CircleShape)
            .padding(2.dp)
            .clip(CircleShape)
            .background(scheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        when {
            painter != null -> Image(
                painter = painter,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            initials != null -> SeltranText(text = initials, type = SeltranType.titleSmall, color = scheme.onSurface)
        }
    }
}

// ── Badge ───────────────────────────────────────────────────────────────────
/**
 * 小状态 / 计数胶囊。默认强调色 = tertiary。
 */
@Composable
fun SeltranBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = SeltranTertiary,
    textColor: Color = Color.White,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        SeltranText(text = text, type = SeltranType.labelSmall, color = textColor)
    }
}

// ── Divider ─────────────────────────────────────────────────────────────────
@Composable
fun SeltranDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
        thickness = 1.dp,
    )
}

// ── Brand mark（独立字标） ──────────────────────────────────────────────────
/**
 * 紧凑品牌字标，用于头部、空状态、关于页。实色文字（无 Text brush）。
 */
@Composable
fun SeltranBrandMark(
    modifier: Modifier = Modifier,
    showDot: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SeltranText(text = "Seltran", type = SeltranType.title)
        if (showDot) {
            Spacer(Modifier.width(2.dp))
            SeltranText(text = "OS", type = SeltranType.title)
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════
//  原子组件（Layer2 最小零件）—— 全屏只许拼这些，禁止散装 Row/Text/Icon
// ════════════════════════════════════════════════════════════════════════════

// ── Text（原子） ────────────────────────────────────────────────────────────
/**
 * 原子文字：统一吃 SeltranType 排版令牌 + 语义色，禁止裸 Text 带 alpha。
 * 全屏文字一律经此组件，保证排版/对比度一致。
 */
@Composable
fun SeltranText(
    text: String,
    type: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    Text(
        text = text,
        style = type,
        color = color,
        modifier = modifier,
        maxLines = maxLines,
        overflow = overflow,
    )
}

// ── Icon（原子） ────────────────────────────────────────────────────────────
/** 原子图标：默认实色 onSurface，尺寸走令牌。替代裸 SeltranIcon(imageVector = ...)。 */
@Composable
fun SeltranIcon(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    size: Dp = 22.dp,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(size),
    )
}

// ── Spacer（原子） ──────────────────────────────────────────────────────────
@Composable
fun SeltranVSpacer(height: Dp) {
    Spacer(Modifier.height(height))
}

@Composable
fun SeltranHSpacer(width: Dp) {
    Spacer(Modifier.width(width))
}

// ── Toggle（分子） ──────────────────────────────────────────────────────────
/** 开关：checked 轨道用品牌 primary 实色；可选 label 走 SeltranText。 */
@Composable
fun SeltranToggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)? = {},
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    if (label != null) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            SeltranText(text = label, type = SeltranType.body, modifier = Modifier.weight(1f))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedTrackColor = scheme.primary),
            )
        }
    } else {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            colors = SwitchDefaults.colors(checkedTrackColor = scheme.primary),
        )
    }
}

// ── TextField（分子） ───────────────────────────────────────────────────────
/**
 * 实色输入框：surfaceVariant 容器 + 描边 + 品牌光标。带可选前/后置图标槽。
 * 替代散装 BasicTextField，统一搜索/输入控件的视觉（Layer2 分子件）。
 */
@Composable
fun SeltranTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    singleLine: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(SeltranShapesDefault.small)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(scheme.surfaceVariant, shape)
            .border(1.dp, scheme.outlineVariant, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) leadingIcon()
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(color = scheme.onSurface, fontSize = SeltranType.body.fontSize),
            cursorBrush = SolidColor(scheme.primary),
            singleLine = singleLine,
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    SeltranText(text = placeholder, type = SeltranType.body, color = scheme.onSurfaceVariant)
                }
                inner()
            },
        )
        if (trailingIcon != null) trailingIcon()
    }
}

// ── SectionHeader（增强：支持前导图标） ─────────────────────────────────────
/**
 * 区块标题：品牌强调条 + 可选前导图标 + 标题 + 可选尾部操作。文字 onSurface 实色。
 */
@Composable
fun SeltranSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 3.dp, height = 18.dp)
                .background(scheme.primary, RoundedCornerShape(2.dp)),
        )
        Spacer(Modifier.width(10.dp))
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(6.dp))
        }
        SeltranText(text = title, type = SeltranType.titleSmall, color = scheme.onSurface)
        Spacer(Modifier.weight(1f))
        if (action != null) action()
    }
}
