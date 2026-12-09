package com.seltran.browser

import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.min
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 浏览器悬浮层：**唯一**持有 WebView 的地方。
 * ## 为什么全屏页不自己挂 WebView
 * 全屏 / 小窗 / 悬浮球是同一个浏览器的三种呈现。如果每种形态各挂一份 WebView，切换时
 * 要么重载页面（登录态、AI 自动化进度全丢），要么把同一个 View 在两个父容器之间来回搬
 * （Compose 的 AndroidView 换宿主容易打架）。
 * 所以这里只做一件事：**这块画布永远只有一份，只换矩形**。
 * 全屏页通过 [BrowserHub.fullRect] 报上"内容区在窗口里的位置"，小窗和球各有一套几何，
 * 宿主按当前形态摆过去 —— 切换形态 = 一次位移动画，页面一次都不重载。
 * 收成球时宿主并没有被销毁，而是被挪到屏幕外（尺寸保持小窗内容区）。
 * 这样页面视口不变，AI 在球态下继续 click / type / read 全都正常 ——
 * 「AI 在后台干活，用户随时能点开看」这句承诺靠的就是这一点。
 * 形态切换**就是改 WebView 的尺寸**：小窗按小窗内容区重排、全屏按全屏内容区重排。
 * 不做虚拟屏、不做整体缩放 —— 缩放会让页面糊掉、点击坐标对不上，也违背"这就是一扇窗"。
 */
@Composable
fun BrowserOverlay(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {

    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val screenW = with(density) { cfg.screenWidthDp.dp.toPx() }
    val screenH = with(density) { cfg.screenHeightDp.dp.toPx() }

    val titleH = with(density) { TITLE_BAR.toPx() }
    val barH = with(density) { MINI_BAR.toPx() }
    val ballR = with(density) { BALL_R.toPx() }
    val edge = with(density) { EDGE.toPx() }
    val minW = with(density) { 200.dp.toPx() }
    val minH = with(density) { (MINI_BAR + TITLE_BAR + 96.dp).toPx() }

    val presence = BrowserHub.presence
    val tab = BrowserHub.activeTab
    val ctx = LocalContext.current

    // 引擎准备：全屏页 / 小窗 / 球 谁会先进入组合都无所谓，谁先来谁负责建
    LaunchedEffect(presence, tab?.key) {
        if (presence != Presence.HIDDEN) BrowserHub.ensureReady(ctx)
    }

    /**
     * `<input type=file>` 的系统选择器。
     * WebView 在 WebChromeClient 里把回调交出来（BrowserFilePicker），这里负责真正拉起选择器：
     * 不实现的话页面上的上传按钮点了完全没反应 —— 这是内置浏览器最常见的"功能缺失"。
     */
    val fileLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        BrowserFilePicker.deliver(uris?.toTypedArray())
    }
    LaunchedEffect(BrowserFilePicker.ticket) {
        if (BrowserFilePicker.ticket == 0) return@LaunchedEffect
        val types = BrowserFilePicker.acceptTypes
            .map { it.substringBefore(';').trim() }
            .filter { it.isNotBlank() && it.contains('/') }
            .ifEmpty { listOf("*/*") }
        runCatching { fileLauncher.launch(types.toTypedArray()) }
    }

    // 标题与网址回填：轮询一次，全屏页、小窗、球共用同一份（原生回调是异步的）
    LaunchedEffect(tab?.key) {
        val t = tab ?: return@LaunchedEffect
        while (true) {
            val e = t.engine
            if (e != null) {
                if (e.title.isNotBlank()) t.title = e.title
                if (e.url.isNotBlank()) t.url = e.url
                t.loading = e.loading
            }
            delay(280)
        }
    }

    // 默认几何：小窗摆在右下偏上，球摆在右侧。
    // 先用 dp 算出"没有记忆值时该在哪"，再让状态记住它 —— 这样第一帧就有尺寸，
    // 不会出现一帧 0x0 的 WebView（WebView 以 0 视口布局过一次，页面排版会塌）。
    val defW = min(screenW * 0.86f, with(density) { 400.dp.toPx() })
    val defH = min(defW * 0.84f, screenH * 0.62f)
    val defRect = Rect(
        screenW - defW - edge,
        screenH * 0.16f,
        screenW - edge,
        screenH * 0.16f + defH,
    )
    LaunchedEffect(defRect) {
        if (screenW <= 0f || screenH <= 0f) return@LaunchedEffect
        if (BrowserHub.miniRect == null) BrowserHub.miniRect = defRect.toIntRect()
        if (BrowserHub.bubbleX < 0f) {
            BrowserHub.bubbleRadius = ballR
            BrowserHub.bubbleX = screenW - edge - ballR
            BrowserHub.bubbleY = screenH * 0.62f
        }
        if (BrowserHub.bubbleRadius <= 0f) BrowserHub.bubbleRadius = ballR
    }

    val mini: Rect = BrowserHub.miniRect?.toRect() ?: defRect

    // 小窗内容区：标题条下沿到工具栏上沿。这就是小窗里页面的**真实视口**。
    val contentRect = Rect(mini.left + 0.5f, mini.top + titleH, mini.right - 0.5f, mini.bottom - barH - 0.5f)

    // 全屏内容区：全屏页把可用矩形报上来（含 insets），没有就退成一整屏
    val fullRect = BrowserHub.fullRect.toRect()
    val full = if (fullRect.width > 8f && fullRect.height > 8f) fullRect
    else Rect(0f, 0f, screenW, screenH)

    // 三种形态只差一个矩形：WebView 的尺寸就跟着这个矩形走 —— 改形态 = 改尺寸。
    // 球/隐藏态保持小窗内容区的尺寸，只把位置挪出屏外：这样 AI 收球后继续 click/type
    // 不会触发重排，用户点开时看到的还是同一份排版。
    val target: Rect = when (presence) {
        Presence.FULL -> full
        Presence.MINI -> contentRect
        else -> contentRect.translate(-(screenW + 600f), 0f)
    }

    // 拖拽时跟手、隐藏时直接归位；尺寸一变就直接跳过去（每帧插值会让 WebView 每帧重排）
    val instant = BrowserHub.dragging || presence == Presence.HIDDEN
    val rect = animatedRect(target, instant)

    // ── 小窗外壳（标题条 + 底条）──
    // 🔴 顺序要害：外壳必须画在 WebView **之前**。外壳是 Column + 纸色底，
    //    画在后面就会把整个内容区（含 WebView）盖掉 —— 这正是"小窗里看不到页面"的真因。
    if (presence == Presence.MINI) {
        MiniShell(
            rect = mini,
            titleH = titleH,
            barH = barH,
            screenW = screenW,
            screenH = screenH,
            minW = minW,
            minH = minH,
            edge = edge,
            tab = tab,
            onRectChange = { BrowserHub.miniRect = it.toIntRect() },
            onFull = {
                BrowserHub.toFull()
                BrowserHub.fullRequest = true
            },
            onBubble = { bubbleFrom(mini); BrowserHub.toBubble() },
            onClose = { BrowserHub.dismiss() },
        )
    }

    // ── 唯一的那份 WebView：尺寸 = 当前形态的内容区 ──
    val eng = tab?.engine
    if (eng != null) {
        val clipShape = when (presence) {
            // 小窗态上面两角贴着标题条，圆了会露一条底色
            Presence.MINI -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
            else -> RoundedCornerShape(12.dp)
        }
        // key 里必须带 viewGeneration：渲染进程崩溃后引擎会重建 WebView，
        // 只按 tab.key 缓存的话 Compose 会继续挂着已 destroy 的旧视图（白屏）。
        androidx.compose.runtime.key(tab.key, eng.viewGeneration) {
            AndroidView(
                factory = { c ->
                    eng.view().also { v -> (v.parent as? ViewGroup)?.removeView(v) }
                },
                // 尺寸跟着 rect 走：页面按当前视口真实排版（小窗就是小窗的宽度）。
                modifier = Modifier
                    .size(
                        with(density) { rect.width.coerceAtLeast(1f).toDp() },
                        with(density) { rect.height.coerceAtLeast(1f).toDp() },
                    )
                    .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                    .clip(clipShape),
            )
        }
    }

    // ── 悬浮球 ──
    if (presence == Presence.BUBBLE) {
        val bx = BrowserHub.bubbleX
        val by = BrowserHub.bubbleY
        val br = if (BrowserHub.bubbleRadius > 0f) BrowserHub.bubbleRadius else ballR
        BubbleBall(
            cx = bx,
            cy = by,
            r = br,
            screenW = screenW,
            screenH = screenH,
            edge = edge,
            loading = tab?.loading == true,
            progress = tab?.progress ?: 0f,
            busy = BrowserHub.agentBusy,
            onOpen = { BrowserHub.toMini() },
            onMove = { nx, ny -> BrowserHub.bubbleX = nx; BrowserHub.bubbleY = ny },
        )
    }
    }
}

/** 收球时把球放到小窗右上角：视觉上是"这扇窗缩进去了"。 */
private fun bubbleFrom(r: Rect) {
    val radius = BrowserHub.bubbleRadius.takeIf { it > 0f } ?: 0f
    BrowserHub.bubbleX = r.right - 12f - radius * 0.4f
    BrowserHub.bubbleY = r.top + radius.coerceAtLeast(28f)
}

// ════════════════════════════════════════════════════════════════════
// 小窗
// ════════════════════════════════════════════════════════════════════

@Composable
private fun MiniShell(
    rect: Rect,
    titleH: Float,
    barH: Float,
    screenW: Float,
    screenH: Float,
    minW: Float,
    minH: Float,
    edge: Float,
    tab: BrowserTab?,
    onRectChange: (Rect) -> Unit,
    onFull: () -> Unit,
    onBubble: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    // 拖拽需要"最新一帧"的矩形，pointerInput 只会捕获组合时的值
    var cur by remember { mutableStateOf(rect) }
    if (!BrowserHub.dragging && cur != rect) cur = rect

    val shape = RoundedCornerShape(with(density) { 14.dp })

    Column(
        Modifier
            .offset { IntOffset(cur.left.roundToInt(), cur.top.roundToInt()) }
            .size(
                with(density) { cur.width.toDp() },
                with(density) { cur.height.toDp() },
            )
            .shadow(14.dp, shape)
            .clip(shape)
            .background(Paper2)
            .border(0.5.dp, Line, shape),
    ) {
        // ── 标题条 ──
        Row(
            Modifier
                .fillMaxWidth()
                .height(with(density) { titleH.toDp() })
                .background(Paper3)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { BrowserHub.dragging = true },
                        onDragEnd = {
                            BrowserHub.dragging = false
                            // 松手吸附到左右边缘，别让小窗半挂在屏幕外
                            val w = cur.width
                            val left = when {
                                cur.left + w / 2 < screenW / 2 -> edge
                                else -> screenW - w - edge
                            }
                            val top = cur.top.coerceIn(edge, (screenH - cur.height - edge).coerceAtLeast(edge))
                            onRectChange(Rect(left, top, left + w, top + cur.height))
                        },
                        onDragCancel = { BrowserHub.dragging = false },
                        onDrag = { change, drag ->
                            change.consume()
                            val left = (cur.left + drag.x).coerceIn(-cur.width * 0.35f, screenW - cur.width * 0.65f)
                            val top = (cur.top + drag.y).coerceIn(edge, (screenH - cur.height - edge).coerceAtLeast(edge))
                            cur = Rect(left, top, left + cur.width, top + cur.height)
                            onRectChange(cur)
                        },
                    )
                }
                .padding(start = 9.dp, end = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Public, null, Modifier.size(11.dp), tint = Ink3)
            Spacer(Modifier.width(6.dp))
            val busy = BrowserHub.agentBusy
            Text(
                if (busy) "AI · " + BrowserHub.agentLabel.ifBlank { "执行中" }
                else tab?.title?.ifBlank { tab.url.ifBlank { "新标签页" } } ?: "新标签页",
                fontSize = 11.sp,
                color = if (busy) Accent else Ink2,
                fontWeight = if (busy) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MiniBtn(Icons.Rounded.OpenInFull, "全屏", onFull)
            MiniBtn(Icons.Rounded.PictureInPicture, "收成球", onBubble)
            MiniBtn(Icons.Rounded.Close, "关闭", onClose)
        }

        // ── 加载进度：1dp，只在加载时出现 ──
        val p = if (tab?.loading == true) (tab.progress).coerceIn(0.06f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(1.dp)) {
            if (p > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(p)
                        .height(1.dp)
                        .background(Accent.copy(alpha = 0.5f)),
                )
            }
        }

        // ── 内容区：只占位不留底，WebView 由 BrowserOverlay 画在这一块上面 ──
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Paper3),
        )

        // ── 底条：后退 / 前进 / 网址 / 缩放手柄 ──
        Row(
            Modifier
                .fillMaxWidth()
                .height(with(density) { barH.toDp() })
                .background(Paper3)
                .padding(start = 3.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val e = tab?.engine
            MiniBtn(Icons.Rounded.ArrowBack, "后退", { e?.goBack() }, enabled = e?.canGoBack == true, size = 22.dp)
            MiniBtn(Icons.Rounded.ArrowForward, "前进", { e?.goForward() }, enabled = e?.canGoForward == true, size = 22.dp)
            Spacer(Modifier.width(4.dp))
            Text(
                tab?.url?.takeIf { it.isNotBlank() && !it.startsWith("data:") } ?: "",
                fontSize = 9.5.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 右下角缩放手柄：拖它就改小窗大小（不压在 WebView 上，否则点不到）
            Box(
                Modifier
                    .size(with(density) { barH.toDp() })
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { BrowserHub.dragging = true },
                            onDragEnd = {
                                BrowserHub.dragging = false
                                onRectChange(BrowserHub.miniRect?.toRect() ?: cur)
                            },
                            onDragCancel = { BrowserHub.dragging = false },
                            onDrag = { change, drag ->
                                change.consume()
                                val w = (cur.width + drag.x).coerceIn(minW, screenW - edge * 2)
                                val h = (cur.height + drag.y).coerceIn(minH, screenH * 0.82f)
                                cur = Rect(cur.left, cur.top, cur.left + w, cur.top + h)
                                onRectChange(cur)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.DragHandle, "拖拽调整大小", Modifier.size(14.dp), tint = Ink4)
            }
        }
    }
}

@Composable
private fun MiniBtn(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    size: Dp = 26.dp,
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(7.dp))
            .pointerInput(Unit) { detectTapGestures { if (enabled) onClick() } },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(13.dp), tint = if (enabled) Ink2 else Ink4.copy(alpha = 0.45f))
    }
}

// ════════════════════════════════════════════════════════════════════
// 悬浮球
// ════════════════════════════════════════════════════════════════════

@Composable
private fun BubbleBall(
    cx: Float,
    cy: Float,
    r: Float,
    screenW: Float,
    screenH: Float,
    edge: Float,
    loading: Boolean,
    progress: Float,
    busy: Boolean,
    onOpen: () -> Unit,
    onMove: (Float, Float) -> Unit,
) {
    val density = LocalDensity.current
    var x by remember { mutableStateOf(cx) }
    var y by remember { mutableStateOf(cy) }
    if (!BrowserHub.dragging && (x != cx || y != cy)) { x = cx; y = cy }

    // AI 忙碌时外圈有一道慢慢转的弧 —— 收成球也能看出"它还在干活"。
    // 用 LaunchedEffect 自己推角度，而不是 infiniteTransition：不忙时一帧都不跑。
    var angle by remember { mutableStateOf(0f) }
    LaunchedEffect(busy) {
        if (!busy) return@LaunchedEffect
        while (true) {
            angle = (angle + 9f) % 360f
            delay(16)
        }
    }

    Box(
        Modifier
            .offset { IntOffset((x - r).roundToInt(), (y - r).roundToInt()) }
            .size(with(density) { (r * 2).toDp() })
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(Paper3)
            .border(0.5.dp, Line, CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onOpen() })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { BrowserHub.dragging = true },
                    onDragEnd = {
                        BrowserHub.dragging = false
                        // 吸附到最近的边缘
                        val snapped = if (x < screenW / 2) edge + r else screenW - edge - r
                        val ny = y.coerceIn(edge + r, (screenH - edge - r).coerceAtLeast(edge + r))
                        x = snapped; y = ny
                        onMove(snapped, ny)
                    },
                    onDragCancel = { BrowserHub.dragging = false },
                    onDrag = { change, drag ->
                        change.consume()
                        x = (x + drag.x).coerceIn(edge + r, (screenW - edge - r).coerceAtLeast(edge + r))
                        y = (y + drag.y).coerceIn(edge + r, (screenH - edge - r).coerceAtLeast(edge + r))
                        onMove(x, y)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.Public, "浏览器",
            Modifier.size(with(density) { (r * 0.92f).toDp() }),
            tint = if (busy) Accent else Ink2,
        )
        if (busy || loading) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 1.8.dp.toPx()
                val inset = stroke / 2 + 1.dp.toPx()
                val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
                val topLeft = Offset(inset, inset)
                if (busy) {
                    drawArc(
                        color = Accent.copy(alpha = 0.55f),
                        startAngle = angle,
                        sweepAngle = 96f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                } else {
                    drawArc(
                        color = Accent.copy(alpha = 0.42f),
                        startAngle = -90f,
                        sweepAngle = 360f * progress.coerceIn(0.02f, 1f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════
// 工具
// ════════════════════════════════════════════════════════════════════

private val TITLE_BAR = 30.dp
private val MINI_BAR = 24.dp
private val BALL_R = 24.dp
private val EDGE = 10.dp

@Composable
private fun animatedRect(target: Rect, instant: Boolean): Rect {
    val anim = remember { Animatable(target, Rect.VectorConverter) }
    LaunchedEffect(target, instant) {
        if (instant) anim.snapTo(target)
        else anim.animateTo(target, tween(260, easing = FastOutSlowInEasing))
    }
    return anim.value
}

private fun androidx.compose.ui.unit.IntRect.toRect(): Rect =
    Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

private fun Rect.toIntRect(): androidx.compose.ui.unit.IntRect =
    androidx.compose.ui.unit.IntRect(
        left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt(),
    )
