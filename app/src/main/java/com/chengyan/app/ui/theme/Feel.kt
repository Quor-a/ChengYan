package com.chengyan.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color

/**
 * 手感令牌（interaction tokens）。
 *
 * 上一版的问题不是「没有动画」，而是**动画不成体系**：
 * 全 App 同时存在 0.94、0.96、0.985、0.988 四种按压比例，两套 spring 参数，
 * 有的按下去 300ms 才回弹、有的瞬间弹回。单个看都还行，连起来用就是"每一块
 * 手感都不一样"——这是拼装感和廉价感的真正来源，比配色不准更难察觉。
 *
 * 这里把「按下去有多快 / 松开怎么回 / 状态变化多久」固定成三个数字 + 一条曲线，
 * 所有可交互元素只允许从这里取值。改手感只改这个文件。
 *
 * 三条判断标准（来自 taste / ui-ux-pro-max 的 motion 检查表）：
 * 1. **按下必须立刻有回应**（≤70ms），松手才是弹簧；反过来就会觉得"点空了"。
 * 2. **不做夸张特效**：位移不超过 2%、不旋转、不缩放弹跳超过 1.0，磨砂材质是固体。
 * 3. **同一次操作只讲一件事**：要么缩放，要么变暗，要么指示块滑动，不叠加。
 */
object Motion {
    /** 按下到位：70ms、线性减速。再长就有延迟感。 */
    val pressIn: TweenSpec<Float> = tween(70, easing = LinearOutSlowInEasing)

    /** 松手回位：阻尼 0.72、刚度 520 —— 有回弹但不过冲，像厚玻璃被放开。 */
    val pressOut = spring<Float>(dampingRatio = 0.72f, stiffness = 520f)

    /** 状态层（按压变暗）淡入：比缩放更快，因为它是"光变暗"，不是物体移动。 */
    val layerIn: TweenSpec<Float> = tween(55, easing = LinearOutSlowInEasing)

    /** 状态层淡出：不能立刻消失，否则松手像闪了一下。 */
    val layerOut: TweenSpec<Float> = tween(200, easing = LinearOutSlowInEasing)

    /**
     * 位置互换（分段指示块、Tab 下划线）。
     * 曲线 0.22 / 1 / 0.36 / 1：起步快、尾段极慢地贴住 —— 这是"滑动"而不是"跳跃"。
     */
    val swap: TweenSpec<Float> = tween(220, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))

    /** 进场（首屏一次性）：只允许页面加载时用一次，列表项不要用。 */
    val enter: TweenSpec<Float> = tween(320, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))

    /** 开关滑块位移：稍慢于 swap，因为它带着"重量"。 */
    val knob: TweenSpec<Float> = tween(230, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))
}

/**
 * 按压变暗的叠色。
 *
 * 🔴 光靠缩放不够：浅雾灰面上 0.985 的缩放几乎看不出来，用户会觉得"点了没反应"，
 * 于是又去加 ripple —— 而 ripple 是液体语义，在磨砂玻璃上是错的。
 * 正确的做法是**让这块面被按下去时略微变暗**（光被挡住一点点），
 * 4.5% 就够，再多就成了灰色污渍。
 */
val PressLayer = Color(0x0B000000)

/** 停用态的统一不透明度。全 App 只允许用这一个值，避免"这个灰一点那个灰两点"。 */
const val DisabledAlpha = 0.36f
