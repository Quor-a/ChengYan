package com.seltran.voicepet.ui

import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper3
import kotlinx.coroutines.delay

/**
 * 姿态 → 动画名候选，原样移植自旧版 genuiagent-sdk。
 *
 * 候选名必须与 PetPack.REQUIRED_ANIMATIONS 的 camelCase key 一致 —— 全小写会导致
 * animations[it] 永远查不到、落到 stand 行，帧动画形同失效（旧版踩过的坑）。
 *
 * 注意：`when` 分支按小写匹配，但 **else 分支必须保留原始大小写**。
 * `freeIdle` / `pinnedStill` 这类包内动画名是驼峰，跟着一起小写就永远查不到，
 * 结果「自由漂浮」和「固定位置」两种模式的静止帧全都退化成 stand。
 */
fun petPoseAnimationCandidates(pose: String, facingRight: Boolean, mode: String): List<String> {
    val key = pose.lowercase()
    return when (key) {
        "stand" -> listOf("stand")
        "fall" -> listOf("fall")
        "dragged", "edgeattached" -> listOf("dragged")
        "thrown" -> listOf("thrown")
        "celebrate" -> listOf("celebrate")
        "think" -> listOf("think")
        "usetool" -> listOf("useTool")
        "reply" -> listOf("reply")
        "walk" -> if (mode == "pinned") listOf("stand")
        else listOf(if (facingRight) "walkRight" else "walkLeft", "stand")
        "climb" -> listOf(if (facingRight) "climbRightEdge" else "climbLeftEdge", "dragged")
        else -> listOf(pose, "stand")
    }
}

/** PetPack.AnimDef 的轻量镜像（与旧版 SDK 同结构）。 */
data class PetPackAnimDef(
    val row: Int,
    val frames: Int,
    val frameDurationMs: Long,
    val playback: String,
)

/**
 * 宠物包帧动画渲染：从分片雪碧图按动画定义裁帧播放。
 *
 * 原样移植自旧版 genuiagent-sdk 的 PetSpriteFrames —— 这是真实宠物角色
 * （大肥鱼）的唯一渲染方式。没有包时才回退矢量兜底形象。
 *
 * @param bitmap 主分片位图
 * @param sheetBitmap 当前动作所在的分片位图；null 时用 bitmap
 */
@Composable
fun PetSpriteFrames(
    bitmap: ImageBitmap,
    cellWidth: Int,
    cellHeight: Int,
    displayWidth: Int,
    displayHeight: Int,
    animations: Map<String, PetPackAnimDef>,
    pose: String,
    facingRight: Boolean = true,
    mode: String = "physics",
    bubbleText: String = "",
    sheetBitmap: ImageBitmap? = null,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    /**
     * 直接播某个动画名（互动动作 / 待机小动作）。
     *
     * 这些名字是宠物包里的具体动画（如 `dianji-huiying-yuanqi-huishou`），
     * 不在 [petPoseAnimationCandidates] 的候选表里，只给 [pose] 永远查不到。
     */
    directAnim: String? = null,
) {
    val def = directAnim?.let { a -> animations[a] }
        ?: petPoseAnimationCandidates(pose, facingRight, mode)
            .firstNotNullOfOrNull { animations[it] }
        ?: animations.values.firstOrNull()
    val w = (displayWidth * scale).dp
    val h = (displayHeight * scale).dp

    var frameIdx by remember(def) { mutableIntStateOf(0) }
    if (def != null && def.frames > 1) {
        LaunchedEffect(def) {
            while (true) {
                // 外部导入的包可能写 0/1ms，不设下限会变成忙循环把主线程打满。
                delay(def.frameDurationMs.coerceAtLeast(16L))
                frameIdx = when (def.playback.lowercase()) {
                    "once" -> (frameIdx + 1).coerceAtMost(def.frames - 1)
                    "hold" -> 0
                    else -> (frameIdx + 1) % def.frames
                }
            }
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        if (bubbleText.isNotBlank()) PetBubbleCard(bubbleText)
        Canvas(Modifier.size(w, h).padding(2.dp)) {
            val d = def ?: return@Canvas
            val col = frameIdx % d.frames.coerceAtLeast(1)
            drawImage(
                image = sheetBitmap ?: bitmap,
                srcOffset = IntOffset(col * cellWidth, d.row * cellHeight),
                srcSize = IntSize(cellWidth, cellHeight),
                dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()),
                filterQuality = FilterQuality.Low,
            )
        }
    }
}

/**
 * 气泡：Seltran 的浅色磨砂细描边胶囊（Paper3 底 + Line 描边 + Ink 字），
 * 不照搬旧版的深墨蓝气泡 —— 这是「重新设计自己的 UI」的部分。
 */
@Composable
fun PetBubbleCard(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .background(Paper3.copy(alpha = 0.96f), RoundedCornerShape(999.dp))
                .border(1.dp, Line, RoundedCornerShape(999.dp))
                .padding(horizontal = 11.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).background(Ink2, CircleShape))
                Spacer(Modifier.width(7.dp))
                Text(
                    text,
                    color = Ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 3,
                )
            }
        }
        Canvas(Modifier.size(10.dp, 6.dp)) {
            val cw = size.width; val ch = size.height
            drawPath(
                Path().apply { moveTo(0f, 0f); lineTo(cw, 0f); lineTo(cw / 2f, ch); close() },
                color = Paper3.copy(alpha = 0.96f),
            )
            drawPath(
                Path().apply { moveTo(0f, 0f); lineTo(cw / 2f, ch); lineTo(cw, 0f) },
                color = Line,
                style = Stroke(width = 1.2f, cap = StrokeCap.Round),
            )
        }
    }
}
