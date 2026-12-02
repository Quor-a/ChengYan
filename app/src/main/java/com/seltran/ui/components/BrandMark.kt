package com.seltran.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.seltran.R
import com.seltran.ui.theme.Ink

/**
 * 应用内品牌标记 —— 与桌面图标同一套视觉（Sela 猫脸 + 纸感浅底）。
 *
 * 历史问题：启动页、欢迎页、关于页各自画一个「深墨方块 + 字母 S」，
 * 既和启动图标不是同一形象，也被用户点名「旧 s 图标」「这个字才是丑的原因」。
 * 现在三处统一走这里：浅纸渐变底 + 图标前景位图，去掉所有字母标。
 */
@Composable
fun SeltranMark(
    size: Dp,
    modifier: Modifier = Modifier,
    cornerRatio: Float = 0.30f,
    showEdge: Boolean = true,
) {
    val shape = RoundedCornerShape(size * cornerRatio)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFFFCF9F4),
                    0.55f to Color(0xFFF0EBE2),
                    1f to Color(0xFFDCD4C6),
                )
            )
            .then(
                if (showEdge) Modifier.border(0.5.dp, Ink.copy(alpha = 0.10f), shape) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
