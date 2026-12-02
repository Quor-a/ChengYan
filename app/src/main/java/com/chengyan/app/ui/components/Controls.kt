package com.chengyan.app.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.ui.theme.Accent
import com.chengyan.app.ui.theme.DisabledAlpha
import com.chengyan.app.ui.theme.Ink
import com.chengyan.app.ui.theme.Ink3
import com.chengyan.app.ui.theme.Motion
import com.chengyan.app.ui.theme.OnAccent
import com.chengyan.app.ui.theme.Paper2
import com.chengyan.app.ui.theme.Paper3
import com.chengyan.app.ui.theme.PressLayer

/**
 * 交互构件（澄言自研）。
 *
 * 这里只放**会被反复点击**的东西：按压面、开关、分段、标签。
 * 统一从 [Motion] 取时长，统一从主题取色，页面不再各写一套。
 */

// ════════════════════════════════════════════════════════════════
// 1. 按压面：全 App 唯一的"可点"反馈
// ════════════════════════════════════════════════════════════════

/**
 * 按压面：**按下立刻缩一点 + 面变暗一点**，松手弹回，带极短震动。
 *
 * 为什么不用 Material ripple：
 * - ripple 是液体语义（水面涟漪扩散），磨砂玻璃是固体，扩散圆看起来像"里面漏水"；
 * - ripple 在半透明面上会糊成一坨灰边，浅灰底上尤其脏；
 * - ripple 只有按下才出现，长按拖动时会一直扩散，无法收回。
 *
 * 为什么缩放下限是 0.978 而不是 0.94：
 * 0.94 用在 40dp 图标上正合适，但同一条参数被套到**整行设置项**上时，
 * 整行会明显"缩一下"，看起来像行在被挤压，而不是被按下。
 * 所以：大面只靠变暗 + 极小位移，小图标才允许更大缩放（由调用方传 scale）。
 */
fun Modifier.tapSurface(
    onClick: () -> Unit,
    enabled: Boolean = true,
    scale: Float = 0.978f,
    layer: Float = 0.045f,
    haptic: Boolean = true,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val active = pressed && enabled

    val s by animateFloatAsState(
        targetValue = if (active) scale else 1f,
        animationSpec = if (active) Motion.pressIn else Motion.pressOut,
        label = "tapScale",
    )
    // 变暗量按 layer 归一：传入 0.045 时对应 PressLayer 的 4.5% 黑。
    val shade by animateFloatAsState(
        targetValue = if (active) (layer / 0.045f).coerceIn(0f, 2f) else 0f,
        animationSpec = if (active) Motion.layerIn else Motion.layerOut,
        label = "tapLayer",
    )
    val ctx = LocalContext.current

    this
        .graphicsLayer { scaleX = s; scaleY = s }
        .drawWithContent {
            drawContent()
            if (shade > 0.001f) {
                // 只叠一层薄黑：光被按下去的手挡住了一点，不是"上了一个灰罩"。
                drawRect(PressLayer.copy(alpha = PressLayer.alpha * shade))
            }
        }
        .clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
        ) {
            if (haptic) hapticTick(ctx)
            onClick()
        }
}

// ════════════════════════════════════════════════════════════════
// 2. 开关：不用 M3 Switch
// ════════════════════════════════════════════════════════════════

/**
 * 磨砂开关。
 *
 * 不用 `androidx.compose.material3.Switch` 的原因不是审美，而是**几何**：
 * M3 的 track 是 52×32、thumb 24 带 state layer 圈，在一个 14sp 正文的设置行里
 * 它比所有文字都重，一眼就看出是"系统控件贴进来"的。
 * 这里用 44×26 / thumb 20，与 13~15sp 的文字同一视觉重量。
 *
 * 细节（这三处是"便宜"和"贵"的分界）：
 * 1. **按下时 thumb 会横向拉长 4dp**，并且从它当前那一侧长出去 —— 人会下意识
 *    觉得"我要把它推过去"；没有这个拉伸，开关就只是一个会瞬移的圆。
 * 2. **位移与拉伸共用同一套公式**，所以拉长时它始终贴着边，不会左右乱晃。
 * 3. 未选中的轨色是 #D9DCE1 实色，不用半透明白 —— 半透明在浅灰卡上会消失。
 */
@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val ctx = LocalContext.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val active = pressed && enabled

    val thumbBase = 20.dp
    val inset = 3.dp
    val trackW = 44.dp
    val trackH = 26.dp

    val frac by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = Motion.knob,
        label = "switchFrac",
    )
    val stretch by animateDpAsState(
        targetValue = if (active) 4.dp else 0.dp,
        animationSpec = if (active) spring(dampingRatio = 0.9f, stiffness = 900f)
        else spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "switchStretch",
    )
    val thumbW: Dp = thumbBase + stretch
    val travel: Dp = trackW - inset * 2 - thumbW

    Box(
        modifier
            .size(width = trackW, height = trackH)
            .graphicsLayer { alpha = if (enabled) 1f else DisabledAlpha }
            .clip(CircleShape)
            .background(if (checked) Accent else Color(0xFFD9DCE1))
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
            ) {
                hapticTick(ctx)
                onCheckedChange(!checked)
            },
    ) {
        Box(
            Modifier
                .offset(x = inset + travel * frac, y = inset)
                .size(width = thumbW, height = thumbBase)
                .clip(CircleShape)
                .background(if (checked) OnAccent else Color(0xFFFCFCFD)),
        )
    }
}

// ════════════════════════════════════════════════════════════════
// 3. 分段：选中块真的滑过去
// ════════════════════════════════════════════════════════════════

/**
 * 分段控件。
 *
 * 旧实现是"选中格自己换背景色"：切换时左边灭、右边亮，同一帧发生，
 * 眼睛读不到"移动"，只读到两次闪烁 —— 这就是廉价感的来源之一。
 * 现在是一条**独立的选中块在槽里滑动**，文字颜色跟着时间淡入淡出。
 *
 * 槽用 [Paper2] 实色（下沉），选中块用 [Paper3]（提亮）= 同一块玻璃上的凹与凸，
 * 不描边、不加阴影，符合整块磨砂的材质规则。
 */
@Composable
fun GlassSegTabs(
    labels: List<String>,
    index: Int,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    if (labels.isEmpty()) return
    val n = labels.size
    val radius = 11.dp
    val pad = 3.dp

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(radius))
            .background(Paper2)
            .padding(pad),
    ) {
        val itemW: Dp = maxWidth / n
        val x by animateDpAsState(
            targetValue = itemW * index.coerceIn(0, n - 1),
            animationSpec = tweenSwap(),
            label = "segX",
        )
        // 选中块（在下层）
        Box(
            Modifier
                .offset(x = x)
                .width(itemW)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .background(Paper3),
        )
        // 文字层
        Row(Modifier.fillMaxSize()) {
            labels.forEachIndexed { i, label ->
                val on = i == index
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onChange(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                        color = if (on) Ink else Ink3,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// 分段位移需要 Dp 版本的曲线；拆出来避免在 BoxWithConstraints 里写泛型。
private fun tweenSwap() = androidx.compose.animation.core.tween<Dp>(
    durationMillis = 220,
    easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
)

// ════════════════════════════════════════════════════════════════
// 4. 小标签（可选中）
// ════════════════════════════════════════════════════════════════

/** 可选中小标签：26dp 高、8dp 圆角；选中 = 深墨实底 + 浅字。 */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .height(26.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Accent else Paper2)
            .tapSurface(onClick, scale = 0.95f, layer = 0.05f)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) OnAccent else Ink3,
            maxLines = 1,
        )
    }
}

// ════════════════════════════════════════════════════════════════
// 5. 进场：只给首屏用一次
// ════════════════════════════════════════════════════════════════

/**
 * 进场：上移 12dp + 淡入，索引越大越晚（每格 45ms，最多 6 格）。
 *
 * 🔴 只允许用在**页面第一次出现**的内容上（欢迎页、空态、设置首屏的大块）。
 * 列表项绝对不要用：滚动回收会反复触发，整个列表会一直"抽动"。
 */
@Composable
fun Modifier.enterRise(index: Int = 0, distance: Float = 12f): Modifier {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 320,
            delayMillis = 30 + index.coerceIn(0, 6) * 45,
            easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
        ),
        label = "enterRise",
    )
    return this.graphicsLayer {
        alpha = p
        translationY = (1f - p) * distance
    }
}
