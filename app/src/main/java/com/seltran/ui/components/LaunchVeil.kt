package com.seltran.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2

/**
 * 启动界面（冷启后的第一屏，压在全 App 之上）。
 *
 * 🔴 上一版这里是**系统窗口背景**：`themes.xml` 里一个 `@color/paper` 纯色。
 * 那东西是死的 —— 从图标点进来，屏幕先静一帧灰，然后界面"啪"地出现。
 * 用户看到的"启动界面是静态的"就是这个：它不是设计，是系统占位。
 *
 * 这一版用一层 Compose 浮层顶在最前面，做四件事：
 * 1. **有厚度**：底不是纯色，是同一块磨砂玻璃（颗粒由外层 AppBackdrop 统一提供，
 *    这里只铺 Paper 实体色，绝不叠第二层渐变）。
 * 2. **有节奏**：标记从 0.94 缩放到 1（轻微过冲）、文字字距从 10sp 收到 3.5sp
 *    —— 字距收紧是"成形"的手感，比淡入高级得多，而且只花 700ms。
 * 3. **有生命**：外圈一段弧在缓慢自转，表示引擎在起；它不是无限转圈的死胶水，
 *    弧长会呼吸（0.62~0.92 之间摆动）。
 * 4. **有互动**：整屏可点，点哪儿都能提前结束（按下时标记会被"按下去"一点），
 *    并有轻震动。用户不想等的时候不需要找按钮。
 *
 * 时长：最短 900ms（再短会闪），最长 1600ms；点按可立即退出。
 */
@Composable
fun LaunchVeil(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()

    // 入场：0 → 1
    var entered by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }

    val reveal by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 260f),
        label = "veilReveal",
    )
    // 字距：10sp → 3.5sp，只在入场时跑一次
    val tracking by animateFloatAsState(
        targetValue = if (entered) 3.5f else 10f,
        animationSpec = tween(720, easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
        label = "veilTracking",
    )
    // 退场
    val out by animateFloatAsState(
        targetValue = if (closing) 1f else 0f,
        animationSpec = tween(380, easing = androidx.compose.animation.core.LinearOutSlowInEasing),
        label = "veilOut",
    )

    fun dismiss() {
        if (closing) return
        closing = true
    }

    // 自动结束（不阻塞真机冷启：这里只是"至少看一眼"的时间，不是 loading 门闸）
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1600)
        dismiss()
    }
    // 退场动画结束后才真正移除，否则会"啪"地消失
    LaunchedEffect(closing) {
        if (closing) {
            kotlinx.coroutines.delay(400)
            onDone()
        }
    }

    val spin = rememberInfiniteTransition(label = "veilSpin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "veilAngle",
    )
    val arcSweep by spin.animateFloat(
        initialValue = 62f,
        targetValue = 92f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "veilSweep",
    )

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = reveal * (1f - out)
                // 退场时轻微放大：像从门缝里被推远，而不是缩小成点
                val s = (1f - out * 0.035f)
                scaleX = s; scaleY = s
            }
            .background(Paper)
            .clickable(
                interactionSource = source,
                indication = null,
            ) {
                hapticTick(ctx)
                dismiss()
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 标记 + 旋转弧
            Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 1.6.dp.toPx()
                    val inset = stroke / 2 + 2.dp.toPx()
                    drawArc(
                        color = Ink4.copy(alpha = 0.22f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2, size.height - inset * 2),
                        style = Stroke(width = stroke),
                    )
                    drawArc(
                        color = Ink.copy(alpha = if (pressed) 0.72f else 0.42f),
                        startAngle = angle - 90f,
                        sweepAngle = arcSweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2, size.height - inset * 2),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
                // 与图标同源的标记：深墨圆角方 + 浅灰 S
                Box(
                    Modifier
                        .size(64.dp)
                        .graphicsLayer {
                            val s = 0.94f + reveal * 0.06f + if (pressed) 0.02f else 0f
                            scaleX = s; scaleY = s
                        }
                        .clip(RoundedCornerShape(20.dp))
                        .background(Ink),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "S",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Paper,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            Spacer(Modifier.height(26.dp))
            Text(
                "SELTRAN",
                fontSize = 13.sp,
                letterSpacing = tracking.sp,
                color = Ink,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.height(9.dp))
            Text(
                "正在唤醒本地引擎",
                fontSize = 11.sp,
                color = Ink3,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
            )
        }

        // 底部提示：告诉用户"可以不等"，这本身就是互动的一部分
        Text(
            "轻触任意处跳过",
            fontSize = 10.sp,
            color = Ink4,
            letterSpacing = 0.4.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 56.dp)
                .graphicsLayer { alpha = reveal * 0.9f },
        )

        // 底部一条极细的进度：900ms 走完，纯装饰，不做数值承诺
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp)
                .width(56.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(Paper2),
        ) {
            Box(
                Modifier
                    .height(2.dp)
                    .graphicsLayer { scaleX = reveal; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                    .width(56.dp)
                    .background(Ink.copy(alpha = 0.65f)),
            )
        }
    }
}
