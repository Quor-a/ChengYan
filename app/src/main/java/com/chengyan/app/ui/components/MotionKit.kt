package com.chengyan.app.ui.components

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 统一交互反馈（澄言自研）。
 *
 * 目标：任何可点的东西按下去都有**轻微回弹** + 极短震动，松手不是「死板地没反应」。
 * 只在主线程做图形层变换（不触发重组），震动 8~12ms，不干扰连续输入。
 */

/** 按压回弹：按下缩到 0.94，松手用 spring 弹回，带轻震动。 */
fun Modifier.pressable(
    onClick: () -> Unit,
    context: Context? = null,
    scale: Float = 0.94f,
    enabled: Boolean = true,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(
        targetValue = if (pressed && enabled) scale else 1f,
        animationSpec = spring(stiffness = 520f, dampingRatio = 0.55f),
        label = "pressScale",
    )
    this.graphicsLayer(scaleX = s, scaleY = s).clickable(
        interactionSource = source,
        indication = null,
        enabled = enabled,
    ) {
        hapticTick(context)
        onClick()
    }
}

/** 长按也能有反馈（用于列表项/拖动把手）。 */
fun Modifier.longPressFeedback(context: Context? = null, onLongClick: () -> Unit): Modifier =
    pointerInput(Unit) {
        detectTapGestures(onLongPress = { hapticTick(context, strong = true); onLongClick() })
    }

/** 极短轻震；不支持震动或没权限时静默失败。 */
fun hapticTick(context: Context?, strong: Boolean = false) {
    if (context == null) return
    runCatching {
        val vm = if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vm?.vibrate(
            VibrationEffect.createOneShot(if (strong) 18L else 9L, if (strong) 90 else 45),
        )
    }
}

/**
 * 可展开区块（自带箭头旋转 + 高度弹簧动画）。
 *
 * 旧页面用 `if (open) { ... }` 直接插入/移除内容，视觉上是"啪"地跳出来；
 * 这里用 expandVertically + shrinkVertically，展开有节奏感，收起不闪。
 */
@Composable
fun ExpandableSection(
    title: String,
    subtitle: String = "",
    trailing: String = "",
    initiallyExpanded: Boolean = false,
    titleColor: Color = Color.Unspecified,
    container: Color = Color.Unspecified,
    onToggle: ((Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by remember { mutableStateOf(initiallyExpanded) }
    val arrow by animateFloatAsState(
        targetValue = if (open) 90f else 0f,
        animationSpec = spring(stiffness = 620f, dampingRatio = 0.75f),
        label = "expandArrow",
    )
    Column(
        Modifier.fillMaxWidth()
            .then(
                if (container != Color.Unspecified) Modifier.background(container)
                else Modifier,
            ),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    open = !open
                    onToggle?.invoke(open)
                }
                .padding(horizontal = 2.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "▸", fontSize = 13.sp,
                color = if (titleColor != Color.Unspecified) titleColor else Color(0xFF9D937F),
                modifier = Modifier.graphicsLayer(rotationZ = arrow).width(18.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    title, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    color = if (titleColor != Color.Unspecified) titleColor else Color(0xFF26221C),
                )
                if (subtitle.isNotBlank()) {
                    Text(subtitle, fontSize = 11.sp, color = Color(0xFF9D937F), lineHeight = 15.sp)
                }
            }
            if (trailing.isNotBlank()) {
                Text(trailing, fontSize = 11.sp, color = Color(0xFF9D937F))
            }
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(
                animationSpec = spring(stiffness = 520f, dampingRatio = 0.82f),
                expandFrom = Alignment.Top,
            ) + fadeIn(animationSpec = tween(160)),
            exit = shrinkVertically(
                animationSpec = spring(stiffness = 640f, dampingRatio = 0.86f),
                shrinkTowards = Alignment.Top,
            ) + fadeOut(animationSpec = tween(110)),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

/** 骨架微光占位（加载态用，避免一片空白）。 */
@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    base: Color = Color(0xFFE7DFCD),
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -320f,
        targetValue = 720f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerX",
    )
    Box(
        modifier
            .clip(shape)
            .background(base)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.42f),
                            Color.Transparent,
                        ),
                        start = Offset(x, 0f),
                        end = Offset(x + 220f, size.height),
                    ),
                )
            },
    )
}
