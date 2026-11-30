package com.chengyan.app.ui.components

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput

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
