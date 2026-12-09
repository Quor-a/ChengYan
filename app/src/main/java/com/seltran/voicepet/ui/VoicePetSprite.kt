package com.seltran.voicepet.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.OnAccent
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.voicepet.core.PetPhase
import com.seltran.voicepet.core.PetSpec
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 契约 [PetSpec] 的出厂配色是旧「墨团」的深墨色阶。按 Seltran 重做后默认应是浅磨砂，
 * 所以只在这套旧值原封不动时替换成浅色；用户一旦在设置页改过配色，就完全尊重配置。
 * 这里只比对颜色值，不复制 PetSpec 的定义，避免出现两份契约。
 */
private val LegacyBody = listOf(Color(0xFF3C3F45), Color(0xFF17191C))
private val LegacyEye = Color(0xFF101215)
private val LegacyAccent = Color(0xFF6E737B)

private data class SpriteColors(val body: List<Color>, val eye: Color, val accent: Color)

private fun resolveColors(spec: PetSpec): SpriteColors {
    val isStock = spec.body == LegacyBody && spec.eye == LegacyEye && spec.accent == LegacyAccent
    // 默认用 Paper2→Ink3：两端都在浅灰区间，团子才像长在同一块磨砂玻璃里，而不是贴上去的深色块。
    if (isStock) return SpriteColors(listOf(Paper2, Ink3), Ink, Ink2)
    return SpriteColors(
        body = spec.body.takeIf { it.size >= 2 }?.take(2) ?: listOf(Paper2, Ink3),
        eye = spec.eye,
        accent = spec.accent,
    )
}

/**
 * 细描边胶囊气泡：Seltran 不用旧版的深色卡片，改 Paper3 底 + 0.6dp 墨色刻线，
 * 这样气泡读作「同一块玻璃上的一处起伏」，而不是浮在桌面上另一块面板。
 */
@Composable
private fun PetBubbleCard(text: String, modifier: Modifier = Modifier, accent: Color = Ink2) {
    if (text.isBlank()) return
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .background(Paper3, RoundedCornerShape(999.dp))
                .border(0.6.dp, Line, RoundedCornerShape(999.dp))
                .padding(horizontal = 11.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(4.dp).background(accent.copy(alpha = 0.72f), CircleShape))
                Spacer(Modifier.width(7.dp))
                Text(text, color = Ink2, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 2)
            }
        }
        // 尖角单独画：胶囊的圆角半径很大，直接画进同一路径会让尖角被圆角吞掉。
        Canvas(Modifier.size(10.dp, 6.dp)) {
            val w = size.width
            val h = size.height
            drawPath(
                Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w, 0f)
                    lineTo(w / 2f, h)
                    close()
                },
                color = Paper3,
            )
            drawPath(
                Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w / 2f, h)
                    lineTo(w, 0f)
                },
                color = Line,
                style = Stroke(width = 1f, cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * 悬浮宠物本体。所有状态都由身体/脸/头顶标记表达，不画语音球、不引入粒子或 Lottie。
 *
 * @param bubbleText null 时跟随 [phase] 的文案；传空字符串表示该次强制不显示气泡。
 */
@Composable
fun VoicePetSprite(
    spec: PetSpec,
    phase: PetPhase,
    modifier: Modifier = Modifier,
    toolName: String? = null,
    bubbleText: String? = null,
    showBubble: Boolean = true,
    sizeOverride: Dp? = null,
) {
    val transition = rememberInfiniteTransition(label = "voicePet")

    // 呼吸(2600ms) 与眨眼(3200ms) 是所有阶段共享的底噪，保证静止时也不像一张贴图。
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "breath",
    )
    val blinkT by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "blink",
    )
    // 眨眼只在周期末 6% 发生：占空比太长会变成「一直在眯眼」。
    val blink = if (blinkT > 0.94f) 0.12f else 1f

    // 思考时加快摇摆，让「在想」这件事不用看气泡也能读出来。
    val sway by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (phase == PetPhase.THINKING) 900 else 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sway",
    )
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "spin",
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "pulse",
    )
    val ripple by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing)),
        label = "ripple",
    )
    val talk by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(420, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "talk",
    )

    val colors = remember(spec) { resolveColors(spec) }
    val spriteSize = sizeOverride ?: spec.size.dp
    val bubble = when {
        bubbleText != null -> bubbleText
        // toolName 是调用中的具体工具名，只有 phase 没到的情况下才需要读 phase 自己的文案。
        phase == PetPhase.TOOL_CALLING && !toolName.isNullOrBlank() -> "正在调用 $toolName"
        else -> phase.bubble
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        if (showBubble && bubble.isNotBlank()) {
            PetBubbleCard(bubble, accent = colors.accent)
        }
        Canvas(modifier = Modifier.size(spriteSize).padding(2.dp)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f

            // 接地影子：随呼吸微缩，给团子一点「坐在玻璃上」的重量感。
            drawOval(
                brush = Brush.verticalGradient(
                    listOf(Ink.copy(alpha = 0.13f), Color.Transparent),
                    startY = h * 0.94f,
                    endY = h,
                ),
                topLeft = Offset(w * 0.17f, h * 0.945f),
                size = Size(w * 0.66f, h * 0.055f),
            )

            // 光环和波纹都画在身体之前，避免盖住五官。
            if (phase == PetPhase.LISTENING) {
                drawListeningHalo(cx, h * 0.60f, w * 0.46f, pulse, colors.accent)
            }
            if (phase == PetPhase.SPEAKING) {
                drawSpeakingRipples(cx, h * 0.60f, w * 0.44f, ripple, colors.accent)
            }

            // DONE / PERFORMING 用 abs(sin) 做连续轻弹：状态由服务切走后自然停下，无需额外一次性动画状态。
            val hop = if (phase == PetPhase.DONE || phase == PetPhase.PERFORMING)
                -abs(sin(breath * 2f)) * h * 0.07f else 0f
            // LISTENING 的放大走 sin(pulse*2π)：在 0/1 两端取值相同，循环回绕时不会有跳变。
            val listenGrow = if (phase == PetPhase.LISTENING)
                0.045f + 0.02f * sin(pulse * (2 * Math.PI).toFloat()) else 0f

            translate(left = 0f, top = hop) {
                rotate(if (phase == PetPhase.THINKING) sway * 4f else 0f, pivot = Offset(cx, h)) {
                    scale(
                        scaleX = 1f + sin(breath) * 0.025f + listenGrow,
                        scaleY = 1f - sin(breath) * 0.018f + listenGrow,
                        pivot = Offset(cx, h * 0.62f),
                    ) {
                        drawBody(w, h, colors, spec.form)
                        drawFace(
                            w = w,
                            h = h,
                            colors = colors,
                            phase = phase,
                            blink = blink,
                            sway = sway,
                            talk = talk,
                            listening = phase == PetPhase.LISTENING,
                        )
                    }
                }
            }

            // 头顶标记不跟着身体摇摆，否则「对勾 / 问号」会歪，读不清语义。
            drawHeadMark(w, h, phase, spin, colors)
        }
    }
}

/** 悬浮宠物底部状态小胶囊：与气泡同一套细描边语言，但更短更小，只承载一行状态。 */
@Composable
fun VoicePetStatusPill(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Row(
        modifier = modifier
            .background(Paper3, RoundedCornerShape(999.dp))
            .border(0.6.dp, Line, RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(4.dp).background(Ink2.copy(alpha = 0.7f), CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(text, color = Ink2, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/**
 * LISTENING 的脉冲光环：径向渐变让圈层从内到外淡出，而不是一条硬边圆环。
 * 两圈错开半个周期，视觉上就是连续向外推的柔光。
 */
private fun DrawScope.drawListeningHalo(cx: Float, cy: Float, baseR: Float, pulse: Float, accent: Color) {
    repeat(2) { i ->
        val t = (pulse + i * 0.5f) % 1f
        val r = baseR * (0.88f + t * 0.46f)
        // 末段平方衰减：环扩到最大前就淡没了，回绕时的半径突变看不见。
        val alpha = 0.24f * (1f - t) * (1f - t)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.Transparent,
                    accent.copy(alpha = alpha * 0.75f),
                    accent.copy(alpha = alpha),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = r,
            ),
            radius = r,
            center = Offset(cx, cy),
        )
    }
}

/** SPEAKING 的扩散波纹：用描边圆而不是粒子，和磨砂语言的「一层一层」一致。 */
private fun DrawScope.drawSpeakingRipples(cx: Float, cy: Float, baseR: Float, ripple: Float, accent: Color) {
    repeat(3) { i ->
        val t = (ripple + i / 3f) % 1f
        val r = baseR * (0.90f + t * 0.60f)
        drawCircle(
            color = accent.copy(alpha = 0.20f * (1f - t)),
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = (0.6f + 1.4f * (1f - t)).dp.toPx()),
        )
    }
}

private fun DrawScope.drawBody(w: Float, h: Float, colors: SpriteColors, form: String) {
    val brush = Brush.verticalGradient(colors.body, startY = h * 0.08f, endY = h * 0.98f)
    when (form.lowercase()) {
        "cat" -> {
            // 猫耳画在身体之前，尖角才会被圆头身体压住，接缝更自然。
            val ear = Path().apply {
                moveTo(w * 0.14f, h * 0.30f)
                lineTo(w * 0.08f, h * 0.02f)
                lineTo(w * 0.42f, h * 0.16f)
                close()
                moveTo(w * 0.86f, h * 0.30f)
                lineTo(w * 0.92f, h * 0.02f)
                lineTo(w * 0.58f, h * 0.16f)
                close()
            }
            drawPath(ear, brush)
            val innerEar = Path().apply {
                moveTo(w * 0.19f, h * 0.26f)
                lineTo(w * 0.145f, h * 0.075f)
                lineTo(w * 0.345f, h * 0.175f)
                close()
                moveTo(w * 0.81f, h * 0.26f)
                lineTo(w * 0.855f, h * 0.075f)
                lineTo(w * 0.655f, h * 0.175f)
                close()
            }
            drawPath(innerEar, colors.accent.copy(alpha = 0.32f))
            drawPath(bodyPath(w, h), brush)
        }

        "ghost" -> drawPath(ghostPath(w, h), brush)

        else -> drawPath(bodyPath(w, h), brush)
    }

    // 轮廓用 accent 低透明度：磨砂面上不该出现硬黑描边，只留一点厚度感。
    drawPath(
        path = if (form.lowercase() == "ghost") ghostPath(w, h) else bodyPath(w, h),
        color = colors.accent.copy(alpha = 0.45f),
        style = Stroke(width = w * 0.02f),
    )

    if (form.lowercase() != "ghost") {
        val foot = colors.body.last().copy(alpha = 0.85f)
        drawCircle(foot, radius = w * 0.085f, center = Offset(w * 0.34f, h * 0.90f))
        drawCircle(foot, radius = w * 0.085f, center = Offset(w * 0.66f, h * 0.90f))
    }

    // 果冻感靠顶部柔光，压到 30% 以内，避免变成塑料高光。
    val hlTop = if (form.lowercase() == "ghost") 0.06f else 0.10f
    drawOval(
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.02f)),
            startY = h * hlTop,
            endY = h * (hlTop + 0.20f),
        ),
        topLeft = Offset(w * 0.18f, h * hlTop),
        size = Size(w * 0.44f, h * 0.20f),
    )
    drawCircle(Color.White.copy(alpha = 0.34f), radius = w * 0.07f, center = Offset(w * 0.32f, h * 0.24f))
}

private fun bodyPath(w: Float, h: Float): Path = Path().apply {
    addOval(Rect(0f, h * 0.14f, w, h * 0.98f))
}

private fun ghostPath(w: Float, h: Float): Path = Path().apply {
    moveTo(0f, h * 0.55f)
    quadraticBezierTo(0f, 0f, w / 2f, 0f)
    quadraticBezierTo(w, 0f, w, h * 0.55f)
    val wave = w / 4f
    for (i in 0..3) {
        quadraticBezierTo(
            w - wave * i - wave / 2f,
            h * (if (i % 2 == 0) 0.92f else 1.0f),
            w - wave * (i + 1),
            h * 0.55f,
        )
    }
    close()
}

private fun DrawScope.drawFace(
    w: Float,
    h: Float,
    colors: SpriteColors,
    phase: PetPhase,
    blink: Float,
    sway: Float,
    talk: Float,
    listening: Boolean,
) {
    val cx = w / 2f
    val eyeY = h * 0.52f
    val eyeDX = w * 0.205f
    // LISTENING 把眼睛放大而不是画声波：状态写在表情上，才不会破坏磨砂的安静感。
    val baseEyeR = w * 0.082f * (if (listening) 1.18f else 1f)
    val eyeR = baseEyeR * blink
    val pupilShift = when (phase) {
        PetPhase.THINKING -> Offset(w * 0.02f * sway, -baseEyeR * 0.35f)
        PetPhase.GENERATING -> Offset(w * 0.025f * sway, 0f)
        else -> Offset.Zero
    }

    for (dir in listOf(-1f, 1f)) {
        val c = Offset(cx + dir * eyeDX, eyeY)
        if (blink < 0.5f) {
            drawLine(
                colors.eye,
                Offset(c.x - baseEyeR, c.y),
                Offset(c.x + baseEyeR, c.y),
                strokeWidth = w * 0.026f,
                cap = StrokeCap.Round,
            )
        } else {
            drawCircle(OnAccent, radius = eyeR, center = c)
            drawCircle(colors.eye, radius = eyeR * 0.55f, center = c + pupilShift)
            drawCircle(
                Color.White,
                radius = eyeR * 0.22f,
                center = c + pupilShift - Offset(eyeR * 0.20f, eyeR * 0.22f),
            )
            drawCircle(
                Color.White.copy(alpha = 0.7f),
                radius = eyeR * 0.11f,
                center = c + pupilShift + Offset(eyeR * 0.22f, eyeR * 0.12f),
            )
        }
    }

    // 眉毛压到 45%：默认态要克制，只有思考时左眉挑起才值得被看见。
    for (dir in listOf(-1f, 1f)) {
        val browCx = cx + dir * eyeDX
        val lift = if (phase == PetPhase.THINKING && dir < 0) baseEyeR * 0.35f else 0f
        val browY = eyeY - baseEyeR * 1.9f - lift
        drawLine(
            colors.eye.copy(alpha = 0.45f),
            Offset(browCx - baseEyeR * 0.5f, browY + baseEyeR * 0.08f),
            Offset(browCx + baseEyeR * 0.5f, browY - baseEyeR * 0.08f),
            strokeWidth = w * 0.02f,
            cap = StrokeCap.Round,
        )
    }

    drawCircle(colors.accent.copy(alpha = 0.7f), radius = w * 0.026f, center = Offset(cx, h * 0.595f))

    val mouthY = h * 0.625f
    if (phase == PetPhase.SPEAKING) {
        // 嘴部开合用实心椭圆：talk 在 0..1 之间往返，开合幅度足够读成「在说话」。
        val open = w * 0.008f + talk * w * 0.05f
        drawOval(
            color = colors.eye.copy(alpha = 0.82f),
            topLeft = Offset(cx - w * 0.05f, mouthY - open),
            size = Size(w * 0.10f, open * 2f),
        )
    } else {
        drawArc(
            colors.eye.copy(alpha = 0.72f),
            startAngle = 160f,
            sweepAngle = 200f,
            useCenter = false,
            topLeft = Offset(cx - w * 0.085f, mouthY - w * 0.045f),
            size = Size(w * 0.085f, w * 0.075f),
            style = Stroke(width = w * 0.018f),
        )
        drawArc(
            colors.eye.copy(alpha = 0.72f),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(cx + w * 0.001f, mouthY - w * 0.045f),
            size = Size(w * 0.085f, w * 0.075f),
            style = Stroke(width = w * 0.018f),
        )
    }

    // 腮红用 accent 低透明度，深墨主题下读作脸侧的阴影，不是粉红圆点。
    drawCircle(colors.accent.copy(alpha = 0.16f), radius = w * 0.07f, center = Offset(cx - w * 0.30f, h * 0.63f))
    drawCircle(colors.accent.copy(alpha = 0.16f), radius = w * 0.07f, center = Offset(cx + w * 0.30f, h * 0.63f))
}

private fun DrawScope.drawHeadMark(w: Float, h: Float, phase: PetPhase, spin: Float, colors: SpriteColors) {
    val c = Offset(w * 0.86f, h * 0.13f)
    when (phase) {
        PetPhase.THINKING -> {
            drawCircle(Paper3.copy(alpha = 0.92f), radius = w * 0.085f, center = c)
            drawCircle(
                colors.accent.copy(alpha = 0.35f),
                radius = w * 0.085f,
                center = c,
                style = Stroke(width = 1f),
            )
            // 问号用弧线+短竖+点手绘：比 drawText 少一次文字测量，纯 Canvas 即可。
            val q = Offset(c.x, c.y - w * 0.008f)
            drawArc(
                colors.accent,
                startAngle = 200f,
                sweepAngle = 250f,
                useCenter = false,
                topLeft = Offset(q.x - w * 0.035f, q.y - w * 0.035f),
                size = Size(w * 0.07f, w * 0.07f),
                style = Stroke(width = w * 0.017f, cap = StrokeCap.Round),
            )
            drawLine(
                colors.accent,
                Offset(q.x + w * 0.012f, q.y + w * 0.018f),
                Offset(q.x, q.y + w * 0.045f),
                strokeWidth = w * 0.017f,
                cap = StrokeCap.Round,
            )
            drawCircle(colors.accent, radius = w * 0.011f, center = Offset(q.x, q.y + w * 0.066f))
        }

        PetPhase.TOOL_CALLING -> {
            val r = w * 0.075f
            repeat(3) { i ->
                val angle = spin + i * 120f
                drawCircle(
                    colors.accent.copy(alpha = 0.85f),
                    radius = w * 0.022f,
                    center = Offset(
                        c.x + cos(Math.toRadians(angle.toDouble())).toFloat() * r,
                        c.y + sin(Math.toRadians(angle.toDouble())).toFloat() * r,
                    ),
                )
            }
        }

        PetPhase.DONE -> {
            // 成功是语义色，主题允许唯一一处彩色；其余强调一律 Ink2。
            drawCircle(Ok, radius = w * 0.075f, center = c)
            drawLine(
                Color.White,
                Offset(c.x - w * 0.032f, c.y),
                Offset(c.x - w * 0.008f, c.y + w * 0.026f),
                strokeWidth = w * 0.02f,
                cap = StrokeCap.Round,
            )
            drawLine(
                Color.White,
                Offset(c.x - w * 0.008f, c.y + w * 0.026f),
                Offset(c.x + w * 0.036f, c.y - w * 0.026f),
                strokeWidth = w * 0.02f,
                cap = StrokeCap.Round,
            )
        }

        else -> Unit
    }
}
