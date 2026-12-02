package com.seltran.mo.lib.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 上游 OS premium corner-radius scale.
 * Generous, consistent rounding gives surfaces a soft, luxury feel.
 * Consumed by Theme.kt via [SeltranShapes.toShapes] so default M3 components
 * (cards, sheets, FABs, buttons) inherit the radius automatically.
 */
data class SeltranShapes(
    val extraSmall: Dp = 12.dp,
    val small: Dp = 16.dp,
    val medium: Dp = 22.dp,
    val large: Dp = 30.dp,
    val extraLarge: Dp = 40.dp,
)

val SeltranShapesDefault = SeltranShapes()

fun SeltranShapes.toShapes(): Shapes = Shapes(
    extraSmall = RoundedCornerShape(extraSmall),
    small = RoundedCornerShape(small),
    medium = RoundedCornerShape(medium),
    large = RoundedCornerShape(large),
    extraLarge = RoundedCornerShape(extraLarge),
)
