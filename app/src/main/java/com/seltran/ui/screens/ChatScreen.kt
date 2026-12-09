@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Schema
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.DrawerValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.launch
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.R
import com.seltran.data.Conversation
import com.seltran.data.Message
import com.seltran.data.SUGGESTIONS
import com.seltran.ui.ChatViewModel
import com.seltran.ui.components.MessageBubble
import com.seltran.ui.components.VisualAskHost
import com.seltran.ui.components.VisualPopupHost
import com.seltran.ui.components.SeltranMark
import com.seltran.ui.components.hapticTick
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.zIndex
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke

private val dayFmt = SimpleDateFormat("M月d日", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit, onOpenPrefs: () -> Unit = {}, onOpenTerminal: () -> Unit = {}, onOpenSeltranShell: () -> Unit = {}, onOpenBrowser: () -> Unit = {}, onOpenSchedule: () -> Unit = {}, onOpenWorkflow: () -> Unit = {}, onOpenKaleido: () -> Unit = {}) {
    // ══════════════════════════════════════════════════════════════════
    // 玻璃推门侧边栏（2026-12-06 用户裁定：一扇「能推的玻璃门」，不是点一下弹出来的抽屉）
    // 门轴进度 door ∈ [0f, 1f]，手指推多少门就走多少，松手吸附到最近一档：
    //   0f   关门   —— 屏幕左缘只露出一枚三角门把手
    //   0.5f 半开   —— 打开侧边栏（对话列表）
    //   1f   全开   —— 门推到头，侧边栏更宽（**内容仍是同一份对话列表**，不换层）
    // 宽度按进度分段插值：0→0.5 走 [0, 半开宽]，0.5→1 走 [半开宽, 全开宽]；
    // 手势按**像素**累加再换算回进度，所以门板始终 1:1 跟手，不会"手指走了门没动"。
    //
    // 🔴 为什么不用「透明热区 + zIndex」：上一版把 56dp 透明热区盖在最上层，
    //    它把顶栏那颗侧栏按钮整个罩住 —— 那就是「点击按钮打不了」的真凶。
    //    现在手势挂在**根 Box** 上：父层 pointerInput 不抢子层，子层（按钮 / 列表滚动 /
    //    输入框选字）一旦消费，父层就拿不到未消费的变化，天然不会误触发。
    // ══════════════════════════════════════════════════════════════════
    val door = remember { Animatable(0f) }
    // Animatable.value 本身就是 State：组合里读它会订阅，门一动这里就重组。
    val doorProgress = door.value
    val scope = rememberCoroutineScope()
    val settleDoor: (Float) -> Unit = { target ->
        scope.launch {
            door.animateTo(target, spring(dampingRatio = 0.86f, stiffness = 420f))
        }
    }
    val closeDrawer = { settleDoor(0f) }
    // 顶栏按钮三档循环：关 → 半开 → 全开 → 关。三档只是宽度不同，内容都是对话列表。
    val toggleDrawer = {
        val p = door.value
        settleDoor(if (p < 0.25f) 0.5f else if (p < 0.75f) 1f else 0f)
    }
    val clipboard = LocalClipboardManager.current
        var confirmClear by remember { mutableStateOf(false) }
    var phoneDialog by remember { mutableStateOf(false) }
    var showAppSettings by remember { mutableStateOf(false) }
    // 子 Agent 对话框（2026-12-07）：点工具卡/交付卡「进入对话」时弹出。
    // openSubAgentId 由 ChatViewModel 持有 —— 卡片在消息流里，入口不止一处。
    if (vm.openSubAgentId != 0L) {
        SubAgentSheet(vm, vm.openSubAgentId, onDismiss = { vm.openSubAgentId = 0L })
    }
    // 设置要落到哪一层：null = 设置主页（侧栏齿轮进来走这条）；
    // "mcp" / "connectors" / "skills" / "plugins" / "adb" = 顶栏 ⋮ 直达那个子页。
    var settingsLayer by remember { mutableStateOf<String?>(null) }
    // 🔴 长文展开状态提升到 ChatScreen（Agora composer-expanded 范式）：
    //    展开时消息区 weight 收起、输入区吃满整块，按钮留在底部；ComposerBar 只管内容。
    var composerExpanded by remember { mutableStateOf(false) }
    BackHandler(enabled = composerExpanded) { composerExpanded = false }
    // 🔴 设置页打开时，返回键归设置页自己管：关掉设置要**回到侧边栏**（门保持原样），
    //    而不是被这条 BackHandler 把门推回去、落回对话框。
    BackHandler(enabled = doorProgress > 0.01f && !showAppSettings) { settleDoor(0f) }
    // 顶栏 ⋮ 菜单的能力入口：一步直达某个设置子页。
    // 🔴 从侧边栏进来时**不再先收门** —— 设置返回必须回到侧边栏，而不是回到对话框。
    val openSettingsLayer: (String?) -> Unit = { layer ->
        settingsLayer = layer
        showAppSettings = true
    }
    LaunchedEffect(Unit) { if (!vm.phoneAsked) phoneDialog = true }
    val permLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.markPhoneAsked() }
    var editing by remember { mutableStateOf<Message?>(null) }
    var editText by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    // 灵魂注入弹层（上游 SoulInjectionSheet）：抽屉「新对话」与 ⋮ 菜单共用入口
    var soulSheetOpen by remember { mutableStateOf(false) }
    var soulEditing by remember { mutableStateOf<com.seltran.data.SoulCard?>(null) }
    var soulEditOpen by remember { mutableStateOf(false) }
    var soulEditIsNew by remember { mutableStateOf(false) }
    var memoryOpen by remember { mutableStateOf(false) }
    // 主动发言设置（频率 / 静默时段 / 每日上限 / 立刻试一句）
    var proactiveOpen by remember { mutableStateOf(false) }
    // 记忆库打开的是哪一层：false=当前人格私有，true=全局共享（侧栏「共享记忆」入口）。
    var sharedMemoryOpen by remember { mutableStateOf(false) }
    // 标签管理的入口在灵魂卡编辑器内部，
    // 不再从这里单独开 —— 旧做法关掉编辑器再跳标签页，回来时编辑状态全丢。
    val context = androidx.compose.ui.platform.LocalContext.current
    // 导出分享：原本内联在顶栏 ⋮ 的 onClick 里；现在抽屉里的「导出分享」也要用同一段逻辑
    // （取 markdown → ACTION_SEND 交给系统选择器），所以提成一个 lambda 供两处共用。
    val doExport: () -> Unit = {
        vm.exportCurrent()?.let { md ->
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(android.content.Intent.EXTRA_TEXT, md)
                putExtra(android.content.Intent.EXTRA_TITLE, vm.current?.title ?: "对话")
            }
            context.startActivity(android.content.Intent.createChooser(intent, "分享对话"))
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // 玻璃推门：Row 两段，左侧是**门板**（宽度跟手），右侧 Scaffold weight(1f)。
    // 门推开时对话框被**慢慢挤小**、并排显示，不再像 ModalNavigationDrawer 那样盖一层遮罩。
    // 门板自己是一块磨砂玻璃（frost + 颗粒），右缘留一道门厚。
    // ══════════════════════════════════════════════════════════════════
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        // 半开宽 / 全开宽：全开比半开更宽（"全部推开"），但**永远给对话框留足宽度**，
        // 门推到头对话框也必须完整可用（用户：「左右互动全部展示对话框」）。
        // 360dp 手机竖屏：半开 187dp / 全开 223dp，对话牌 ≥ 137dp 且走窄屏适配。
        // 🔴 横屏兼容（2026-12-07 用户截图实锤）：横屏 1920x880 时竖屏那套 340dp 全开
        //    占掉近 700px，对话牌只剩 ~730px、几乎看不到内容。横屏单独收窄：
        //    半开 ≤210dp / 全开 ≤250dp（按 maxWidth 再限 30%/36%），对话牌留 ≥60%。
        //    横屏判定用 BoxWithConstraints 的 maxWidth > maxHeight（纯布局信息，无传感器）。
        val landscape = maxWidth > maxHeight
        val wHalf = if (landscape) 210.dp.coerceAtMost(maxWidth * 0.30f)
                    else 300.dp.coerceAtMost(maxWidth * 0.52f)
        val wFull = if (landscape) 250.dp.coerceAtMost(maxWidth * 0.36f)
                    else 340.dp.coerceAtMost(maxWidth * 0.62f)
        val wHalfPx = with(density) { wHalf.toPx() }
        val wFullPx = with(density) { wFull.toPx() }
        // 进度 ↔ 像素：分段线性，手势按像素累加，门板 1:1 跟手。
        val toPx: (Float) -> Float = { f ->
            if (f <= 0.5f) (f / 0.5f) * wHalfPx
            else wHalfPx + ((f - 0.5f) / 0.5f) * (wFullPx - wHalfPx)
        }
        val toFrac: (Float) -> Float = { px ->
            if (px <= wHalfPx) (px / wHalfPx) * 0.5f
            else 0.5f + ((px - wHalfPx) / (wFullPx - wHalfPx)) * 0.5f
        }
        val doorWidthPx = toPx(doorProgress)
        val doorWidth = with(density) { doorWidthPx.toDp() }
        // 对话牌被挤窄时走窄屏适配：顶栏只留侧栏开关、输入栏只留必要控件。
        val cardWidth = maxWidth - doorWidth
        val narrowCard = doorProgress > 0.001f && cardWidth < 260.dp
        // 松手吸附：<45% 半开宽 → 关门；<半开/全开中线 → 半开；否则全开。
        // 🔴 三档只是**宽度**不同：半开 / 全开都是同一份对话列表，全开看得更全。
        val snapTarget: (Float) -> Float = { px ->
            when {
                px < wHalfPx * 0.45f -> 0f
                px < (wHalfPx + wFullPx) / 2f -> 0.5f
                else -> 1f
            }
        }
        // 带速度的吸附 = Material3 抽屉的 fling 语义：
        // 手指甩出去的**方向**决定进哪一档，而不是只看停在哪。
        val snapWithVelocity: (Float, Float) -> Float = { px, vx ->
            when {
                vx > 900f -> if (px < wHalfPx * 0.6f) 0.5f else 1f   // 往右甩：至少半开
                vx < -900f -> if (px > wHalfPx * 1.15f) 0.5f else 0f // 往左甩：宽就退半开，否则关门
                else -> snapTarget(px)
            }
        }
        // 推门手势：ModalNavigationDrawer(gesturesEnabled = true)
        //   · 关门态 → 只有从屏幕左缘起手的右滑才推门（不抢对话区的横向滚动 / 选字）；
        //   · 开门态 → **整个屏幕任意位置**左滑都能把门推回去（遮罩铺满全屏，不是只有门板能拉）；
        //   · 子层一旦消费（列表滚动 / 按钮 / 输入框选字），父层立刻收手，绝不误触发；
        //   · 1:1 跟手 + VelocityTracker 甩动吸附。
        val doorDrag = remember(wHalfPx, wFullPx) {
            Modifier.pointerInput(wHalfPx, wFullPx) {
                val edgePx = 64.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startAcc = toPx(door.value)
                    if (startAcc <= 1f && down.position.x > edgePx) return@awaitEachGesture
                    var acc = startAcc
                    var dragging = false
                    var lastX = down.position.x
                    var lastT = down.uptimeMillis
                    var vx = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed()) break
                        if (change.isConsumed) break
                        if (!dragging) {
                            val dx = change.position.x - down.position.x
                            if (kotlin.math.abs(dx) < viewConfiguration.touchSlop) continue
                            dragging = true
                        }
                        change.consume()
                        // 速度 = 最后一段位移 / 时间差（px/s），用于 fling 吸附
                        val dt = (change.uptimeMillis - lastT).coerceAtLeast(1L)
                        vx = (change.position.x - lastX) / dt * 1000f
                        lastX = change.position.x
                        lastT = change.uptimeMillis
                        acc = (startAcc + (change.position.x - down.position.x)).coerceIn(0f, wFullPx)
                        scope.launch { door.snapTo(toFrac(acc)) }
                    }
                    if (dragging) settleDoor(snapWithVelocity(acc, vx))
                }
            }
        }
        Box(Modifier.fillMaxSize().then(doorDrag)) {
        Row(Modifier.fillMaxSize()) {
            if (doorProgress > 0.001f) {
            // ── 第二张牌（里层）：侧边栏 ──
            // 推门时它从对话框**底下**露出来；自己是一张圆角磨砂玻璃牌，四周留边，
            // 和外层对话框牌对齐 —— 两张牌并排很整齐，不是"一条色板贴着一整屏"。
            Box(
                Modifier.width(doorWidth).fillMaxHeight()
                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(20.dp))
                    // 门板 = 一块磨砂玻璃面（不是"背景上贴的色板"）
                    .frost(GlassLevel.Standard, 0.dp)
                    .frostGrain(0.9f)
            ) {
                // 🔴 侧边栏只有一层：**对话列表**。半开 / 全开都是它，
                //    全开只是把门推得更宽（看得更全），不换任何别的内容。
                //    能力入口只归顶栏 ⋮ 下拉菜单。
                ConversationDrawer(
                    // 横屏高度只有 ~440dp：固定块（标题/统计/芯片/操作/搜索/设置）几乎占满，
                    // LazyColumn 被挤成 0 → 设置按钮与对话列表整个消失（用户截图实锤）。
                    // 紧凑模式压掉统计条与多余间距、芯片改单行，保证列表+设置都能显示。
                    compact = landscape,
                    conversations = vm.conversations,
                    currentId = vm.current?.id,
                    activeSoulName = vm.souls.firstOrNull { it.id == vm.activeSoulId }?.name,
                    currentTitle = vm.current?.title,
                    currentHasMessages = vm.current?.messages?.isNotEmpty() == true,
                    onPick = { vm.pick(it); closeDrawer() },
                    onDelete = { vm.deleteConversation(it) },
                    onNew = { vm.newConversation(); closeDrawer() },
                    onSoul = { soulSheetOpen = true },
                    onDeleteAll = { vm.deleteAllConversations() },
                    onClose = { closeDrawer() },
                    onOpenSettings = { openSettingsLayer(null) },
                    // 三项都先收门再出弹窗/选择器：否则确认框背后压着一整块门板，
                    // 关掉之后还得再手动收一次。
                    onRename = {
                        closeDrawer()
                        renameText = vm.current?.title ?: ""
                        renaming = true
                    },
                    onExport = { closeDrawer(); doExport() },
                    onClear = { closeDrawer(); confirmClear = true },
                )
            }
            }
        // ── 第一张牌（外层）：对话框 ──
        // 关门时它铺满全屏（与旧版完全一致，透明底 + 圆角 0）；
        // 推门时它让出左侧、并收成一张圆角牌（留边 + 投影 + 自带底色），压在侧边栏牌**上面**。
        val cardInset = 8.dp * doorProgress.coerceIn(0f, 1f)
        val cardRadius = 20.dp * doorProgress.coerceIn(0f, 1f)
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .padding(start = cardInset, top = cardInset, bottom = cardInset, end = cardInset)
                .shadow(if (doorProgress > 0.001f) 14.dp else 0.dp, RoundedCornerShape(cardRadius))
                .clip(RoundedCornerShape(cardRadius))
                .background(if (doorProgress > 0.001f) Paper else Color.Transparent)
        ) {
    Scaffold(
        containerColor = Color.Transparent,
        // 🔴 键盘必须把整块内容顶上去，否则输入框被输入法盖住 —— 用户看不到自己正在打的字。
        //    根因有两层，缺一不可：
        //    ① Manifest 里虽然有 adjustResize，但 MainActivity 调了
        //       `setDecorFitsSystemWindows(window, false)`（全屏磨砂底要铺到系统栏下面）。
        //       一旦进入 edge-to-edge，**窗口就不再为输入法缩小**，adjustResize 实际失效；
        //    ② Scaffold 默认的 contentWindowInsets 只有 systemBars，不含 ime。
        //    所以这里换成 safeDrawing（= systemBars ∪ displayCutout ∪ ime，逐边取最大值）。
        //    用 union 而不是 `padding(pad).imePadding()`：后者会把导航栏高度和键盘高度**相加**，
        //    键盘上方凭空多出一条 48dp 的空隙。取最大值才是对的。
        //    ime 这条 insets 能收到，靠的正是 ① 里的 edge-to-edge（窗口不再被裁，系统改发 inset）。
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    // 卡片被门挤窄时整块标题收掉：窄卡片里标题会把侧栏开关顶出去。
                    if (!narrowCard) {
                    Column(Modifier.widthIn(max = 200.dp)) {
                        // 单行省略：会话标题可能很长（旧版多行标题把整个顶栏撑乱）
                        Text(
                            vm.current?.title?.takeIf { it.isNotBlank() && it != "null" } ?: "新对话",
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Text(
                            vm.config.model.ifBlank { "未配置模型" },
                            style = MaterialTheme.typography.labelSmall, fontSize = 10.sp,
                            color = Ink4, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { hapticTick(context); toggleDrawer() }) {
                        // 侧栏开关：**直接复制 那颗图标**，不再自绘。
                        // 资源 res/drawable/ic_panel_left.xml 是字节级从 仓库拷来的
                        //，
                        // 几何原封不动：24 画布、外框 3…21 圆角 2、线宽 1.7、竖分割线 x=9、
                        // 圆头圆角。尺寸 22dp 也。
                        // 🔴 不用 Icons.Rounded.ViewSidebar：类名虽叫 view_sidebar，渲染出来是
                        //    「左侧实心大块 + 右侧三个小方块」，形状完全不同（名字对 ≠ 形状对）。
                        Icon(
                            painter = painterResource(R.drawable.ic_panel_left),
                            contentDescription = "对话列表",
                            modifier = Modifier.size(22.dp),
                            tint = Ink2,
                        )
                    }
                },
                actions = {
                    // 🔴 顶栏 ⋮ 下拉菜单：**保留**（上一版误删，用户明确要求恢复）。
                    //    侧边栏只管对话列表，能力入口一律走这个菜单，两边不再重复。
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, "更多", tint = Ink2)
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            // 🔴 横屏矮屏（~440dp）菜单 7 项从顶栏展开会超出屏幕、看不到后半段；
                            //    限高到可用高的 80% 并让内部滚动，MCP→SeltranShell 全部可达。
                            modifier = Modifier.heightIn(max = 380.dp),
                        ) {
                            // 🔴 这张菜单 = 「一步直达」。只放进"打开某个页面"的入口，
                            //    不放任何"改当前对话"的动作（重命名 / 导出分享 / 清空 在左侧抽屉里）。
                            //    MCP 服务 / 连接器 / Skills / 插件 / ADB 调试 原来埋在
                            //    设置 → 能力 里，要点三层才到；这几个是高频能力入口，提到这里。
                            //    每一项都靠 settingsLayer 让设置页"直接开到那一层"，
                            //    返回仍然先回设置主页再退出，不会一按就被甩出整个设置。
                            val openLayer: (String) -> Unit = { l ->
                                menuOpen = false
                                openSettingsLayer(l)
                            }
                            // 🔴 图标按「这个东西实际是什么」选，不按形状凑：
                            //    MCP 服务 = 一堆服务进程 → Dns（机架）；连接器 = 对外接入的链子
                            //    → Link；Skills = 一块块可装的能力 → Widgets；插件 = 拼图 → Extension；
                            //    ADB = 调试桥 → BugReport。旧版给 MCP 用了天线（Router）、
                            //    给连接器用了地球（Public），一个像路由器一个像浏览器，语义全跑偏。
                            DropdownMenuItem(
                                text = { Text("MCP 服务", fontSize = 14.sp) },
                                onClick = { openLayer("mcp") },
                                leadingIcon = { MenuIcon(Icons.Rounded.Dns) },
                            )
                            DropdownMenuItem(
                                text = { Text("连接器", fontSize = 14.sp) },
                                onClick = { openLayer("connectors") },
                                leadingIcon = { MenuIcon(Icons.Rounded.Link) },
                            )
                            DropdownMenuItem(
                                text = { Text("Skills", fontSize = 14.sp) },
                                onClick = { openLayer("skills") },
                                leadingIcon = { MenuIcon(Icons.Rounded.Widgets) },
                            )
                            DropdownMenuItem(
                                // 即「安装 Seltran 插件 APK」那一页
                                text = { Text("插件", fontSize = 14.sp) },
                                onClick = { openLayer("plugins") },
                                leadingIcon = { MenuIcon(Icons.Rounded.Extension) },
                            )
                            DropdownMenuItem(
                                text = { Text("ADB 调试", fontSize = 14.sp) },
                                onClick = { openLayer("adb") },
                                leadingIcon = { MenuIcon(Icons.Rounded.BugReport) },
                            )
                            // 🔴 共享记忆 / 显示（收起）悬浮宠物 / 悬浮宠物设置 三项已从本菜单移除
                            //    （2026-12-07 用户裁定：别处都已有按钮，菜单里再放一遍是重复）：
                            //    · 共享记忆 → 灵魂注入弹层「记忆库」（MemoryDialog loadAll 本就列出
                            //      全部条目，共享层条目同样可见可管）；
                            //    · 显示/收起悬浮宠物 → 设置 → 悬浮宠物与语音 01 总闸开关；
                            //    · 悬浮宠物设置 → 设置 → 悬浮宠物与语音（同一页，顶栏 ⋮ 不再重复开）。
                            DropdownMenuItem(
                                text = { Text("终端", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenTerminal() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Terminal) },
                            )
                            DropdownMenuItem(
                                // 内置浏览器：与"终端里的 w3m/curl"完全无关，是真正的图形内核
                                // 浏览器（系统 WebView），AI 也能通过 browser 工具驱动它。
                                text = { Text("浏览器", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenBrowser() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Language) },
                            )
                            DropdownMenuItem(
                                // 定时任务：到点提醒 + 到点让 AI 干活（schedule_task 工具的界面入口）
                                text = { Text("定时任务", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenSchedule() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Alarm) },
                            )
                            DropdownMenuItem(
                                // 工作流：多节点图（wf_create / wf_trigger 的界面入口）
                                text = { Text("工作流", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenWorkflow() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Schema) },
                            )
                            DropdownMenuItem(
                                // 工具箱：工具包运行器（KaleidoBox）。插件 = 一个 App，
                                // 装进来的工具包既能在这一页打开用，也作为 AI 工具被直接调用。
                                text = { Text("工具箱", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenKaleido() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Widgets) },
                            )
                            DropdownMenuItem(
                                // 与「终端」并列但语义不同：终端是 Alpine 文件环境，
                                // SeltranShell 是进程内直调系统接口 → 芯片图标（直接摸硬件接口）。
                                // 🔴 旧版这里是两个 emoji（⌨ / ⚙）：emoji 是彩色字形，
                                //    在单色线性图标中间会显得"混进了两个贴纸"，也跟字号无关地飘。
                                text = { Text("SeltranShell", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenSeltranShell() },
                                leadingIcon = { MenuIcon(Icons.Rounded.Memory) },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 顶端同理：第一行消息从雾里升起，而不是被顶栏切掉 —— 上下两头都对上"朦胧"。
            // 🔴 展开长文时消息区收起（height 0，**不能用 weight(0f)**——Compose 的 weight 必须 > 0，
            //    会抛 IllegalArgumentException 直接崩），由下方输入区 weight(1f) 吃满整块 —— 与
            //    Agora composer-expanded 的 flex 行为一致：输入框才是主角，按钮留在底部。
            Box(if (composerExpanded) Modifier.height(0.dp) else Modifier.weight(1f)) {
                ChatArea(vm, Modifier.fillMaxSize(), onEdit = { editing = it; editText = it.content })
                Box(
                    Modifier.fillMaxWidth().height(26.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                0f to Paper,
                                1f to Color.Transparent,
                            )
                        )
                )
            }
            // 🔴 30dp 渐隐已删（2026-12-07 用户裁定：「我要的是输入框上面没有空白」）。
            //    旧版这条渐隐让最后一行消息淡进雾里、视觉上在输入框上方留了 30dp 空白带，
            //    用户红圈标出的正是这一块 —— 现在消息列表直接贴到输入框，不留空白。
            // 🔴 展开态按 Agora 的 composer-expanded：输入框覆在消息区之上（从顶栏下方铺到底），
            //    消息区保持原样在底下，不被挤压、不消失。
            // 展开态：输入区拿 weight(1f) 吃满整块（ComposerBar 内部 fillMaxHeight 接住）；
            // 收起态：不占权重，按内容高度贴底。
            Box(if (composerExpanded) Modifier.weight(1f) else Modifier) {
                ComposerBar(
                    vm,
                    onOpenModelConfig = { openSettingsLayer("model") },
                    narrow = narrowCard,
                    expanded = composerExpanded,
                    onExpandedChange = { composerExpanded = it },
                )
            }
        }
    }
    }   // Scaffold
        }   // Box(weight(1f)) —— 右侧对话区，被门板挤小
        }   // Row（门板 + 对话并排）
        }   // Box（手势挂在这一层）

    if (confirmClear) {
        GlassAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空当前对话") },
            text = { Text("将删除当前对话的全部消息，对话本身保留。确定继续？") },
            confirmButton = {
                TextButton(onClick = { vm.clearCurrent(); confirmClear = false }) { Text("清空", color = Err) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消", color = Ink2) } }
        )
    }

    editing?.let { m ->
        GlassAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑消息") },
            text = {
                OutlinedTextField(
                    value = editText, onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp),
                    textStyle = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.editAndResend(m, editText.trim()); editing = null
                }) { Text("重发", color = AccentInk) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消", color = Ink2) } }
        )
    }

    if (renaming) {
        GlassAlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameText, onValueChange = { renameText = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true, textStyle = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.current?.let { vm.renameConversation(it.id, renameText.trim()) }
                    renaming = false
                }) { Text("保存", color = AccentInk) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("取消", color = Ink2) } }
        )
    }

    // 手机能力授权引导（完整权限按领域聚合为 6 个工具）
    if (phoneDialog) {
        GlassAlertDialog(
            onDismissRequest = { phoneDialog = false; vm.markPhoneAsked() },
            title = { Text("启用手机能力？", fontFamily = androidx.compose.ui.text.font.FontFamily.Serif, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) },
            text = {
                Column {
                    Text("Seltran 可以把以下手机能力作为工具交给 AI 调用（按领域聚合，共 11 个工具）：", fontSize = 13.sp, lineHeight = 19.sp)
                    Spacer(Modifier.height(8.dp))
                    listOf(
                        "设备状态 — 电量/网络/内存/时间/剪贴板/音量/勿扰",
                        "通讯录 — 搜索、最近联系人、新建联系人",
                        "短信 — 收件箱、指定号码往来、发短信",
                        "通话 — 通话记录、拨打电话",
                        "日历 — 查询与创建日程",
                        "媒体库 — 照片/视频/音频，可把照片发给模型看（多模态）",
                        "位置 — 最近已知位置（经纬度+精度）",
                        "闹钟 — 设置系统闹钟与计时器",
                        "应用 — 列出/启动/卸载已安装应用",
                        "设备控制 — 音量/手电筒/震动/勿扰/亮度/网络面板",
                        "文件 — 保存到下载目录、应用私有笔记",
                    ).forEach { Text("• $it", fontSize = 12.sp, color = Ink2, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 2.dp)) }
                    Spacer(Modifier.height(8.dp))
                    Text("现在可以拒绝，之后随时在顶栏 ⋮「手机能力授权」开启；工具在权限未授予时会明确告知。", fontSize = 11.sp, color = Ink3, lineHeight = 17.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    phoneDialog = false
                    vm.markPhoneAsked()
                    permLauncher.launch(com.seltran.net.PhoneTools.allPermissions.toTypedArray())
                }) { Text("授权并启用", color = AccentInk) }
            },
            dismissButton = {
                TextButton(onClick = { phoneDialog = false; vm.markPhoneAsked() }) { Text("暂不", color = Ink2) }
            }
        )
    }

    // ask_user：可视化询问（回答作为工具结果回传，任务继续）。
    // 与正文里的 visual-ask 围栏是**同一个能力、同一张纸面**（VisualAskHost）——
    // 两套壳会让用户看到两个长得不一样的"AI 问你"。选项点了即作答，也可以自己写一句。
    val askReq by com.seltran.data.AskUserBridge.pending.collectAsState()
    askReq?.let { req ->
        val ask = remember(req.id) {
            val opts = when {
                req.choices.isNotEmpty() -> req.choices
                // 确认类提问没给选项时补一对默认值，否则用户只剩"自由输入"一条路
                req.kind == "confirm" -> listOf("确认", "取消")
                else -> emptyList()
                        }
            com.seltran.data.VisualFences.VisualAsk(
                question = req.question,
                options = opts,
                allowCustom = true,
                title = if (opts.isEmpty()) "AI 想问你" else "AI 想让你选",
                emoji = "\uD83D\uDCAC",
                dismissible = false,
                key = req.id,
            )
                    }
        VisualAskHost(
            ask = ask,
            onAnswer = { com.seltran.data.AskUserBridge.submit(it) },
            onSkip = { com.seltran.data.AskUserBridge.skip() },
            extra = if (req.html.isBlank()) null else {
                {
                    com.seltran.ui.components.VisualHtmlBody(
                        html = req.html,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
            },
        )
    }


    // 设置：侧边栏齿轮进主页；顶栏 ⋮ 里的能力项直接落到对应子页（startLayer）
    if (showAppSettings) {
        AppSettingsSheet(
            context = context,
            vm = vm,
            config = vm.config,
            onClose = { showAppSettings = false },
            startLayer = settingsLayer,
        )
    }

    // 灵魂注入：底部弹层（选卡开新对话）+ 全屏编辑器
    if (soulSheetOpen) {
        SoulInjectionSheet(
            souls = vm.souls,
            onDismiss = { soulSheetOpen = false },
            onCreate = { soulSheetOpen = false; soulEditIsNew = true; soulEditing = null; soulEditOpen = true },
            onEdit = { soulSheetOpen = false; soulEditIsNew = false; soulEditing = it; soulEditOpen = true },
            activeId = vm.current?.soulId?.takeIf { it.isNotBlank() }
                ?: com.seltran.data.SoulRepository.BUILTIN_ID,
            onManageMemory = { soulSheetOpen = false; sharedMemoryOpen = false; memoryOpen = true },
            onDelete = { vm.deleteSoul(it.id) },
            onPick = { card -> soulSheetOpen = false; vm.startWithSoul(card) },
            heartbeatEnabled = vm.heartbeatEnabled,
            onHeartbeat = { vm.updateHeartbeatEnabled(it) },
            incubatingIds = vm.incubatingIds,
            onIncubate = { vm.incubateSoul(it) },
            onProactiveSettings = { proactiveOpen = true },
        )
    }
    if (proactiveOpen) {
        ProactiveSettingsSheet(onDismiss = { proactiveOpen = false })
    }
    if (soulEditOpen) {
        SoulEditDialog(
            initial = soulEditing,
            tagRepo = vm.tagRepo,
            memRepo = vm.memRepo,
            distillBusy = vm.distillBusy,
            distillDraft = vm.distillDraft,
            distillError = vm.distillError,
            onDistill = { n, d, tags -> vm.distillSoulDraft(n, d, tags) },
            onClearDistill = { vm.clearDistillDraft() },
            onTagsChanged = { vm.reloadTags() },
            onSave = { vm.saveSoul(it); vm.reloadTags() },
            onDelete = if (!soulEditIsNew) {
                { soulEditOpen = false; soulEditing?.let { vm.deleteSoul(it.id) } }
            } else null,
            onDismiss = { soulEditOpen = false; vm.clearDistillDraft() },
        )
    }
    if (memoryOpen) {
        val scopeId = if (sharedMemoryOpen) com.seltran.data.MemoryBridge.SHARED_ID
        else soulEditing?.id
            ?: vm.current?.soulId?.takeIf { it.isNotBlank() }
            ?: com.seltran.data.SoulRepository.BUILTIN_ID
        MemoryDialog(
            personaId = scopeId,
            repo = vm.memRepo,
            onDismiss = {
                memoryOpen = false; sharedMemoryOpen = false; vm.reloadMemories()
            },
        )
    }

    vm.toast.collectAsState().value?.let { msg ->
        LaunchedEffect(msg) {
            kotlinx.coroutines.delay(2200)
            vm.toastShown()
        }
        // 简易 toast 条
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.padding(bottom = 96.dp)
                    .clip(RoundedCornerShape(50))
                    .frost(GlassLevel.Raised, 12.dp, baseAlpha = 0.08f)
            ) {
                Text(msg, color = Ink, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            }
        }
    }
}   // BoxWithConstraints + ChatScreen



@Composable
private fun ModelChip(config: com.seltran.data.ModelConfig, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Card,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, Color.White.copy(alpha = 0.045f)),
        onClick = onClick
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(7.dp).background(if (config.configured) Ok else Err, androidx.compose.foundation.shape.CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(config.model.ifBlank { "未配置模型" }, style = MaterialTheme.typography.labelSmall, color = Ink2)
        }
    }
    Spacer(Modifier.width(8.dp))
}

/* ---------------- 抽屉：对话列表 ---------------- */
@Composable
private fun ConversationDrawer(
    // 横屏紧凑模式：压掉统计条 / 缩小间距，保证对话列表与底部「设置」在矮屏里都可见
    compact: Boolean = false,
    conversations: List<Conversation>,
    currentId: Long?,
    activeSoulName: String? = null,
    currentTitle: String? = null,
    currentHasMessages: Boolean = false,
    onPick: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onNew: () -> Unit,
    onSoul: () -> Unit,
    onDeleteAll: () -> Unit,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onRename: () -> Unit = {},
    onExport: () -> Unit = {},
    onClear: () -> Unit = {},
) {
    // 交互结构完整移植 上游 HistoryDrawer：标题行(对话+清空全部+关闭) →
    // 一行两芯片(新对话+灵魂注入) → 搜索框 → 分组标题+会话行(两行文本, 右侧时间+每行删除) → 确认框
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteId by remember { mutableStateOf<Long?>(null) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    // 🔴 宽度自适应：门板宽度随手势变化（半开约 187dp / 全开约 223dp，窄屏更小）。
    //    实测这个宽度下「图标 18 + 间距 10 + 文字」并排两个芯片会把文字压到 20dp，
    //    「新对话」三个字于是被逐字竖排（用户截图）。所以整个抽屉按实测宽度分档：
    //      · < 250dp：两个芯片改成**上下各占满一行**（而不是并排），文字永远横排；
    //      · 任何档位下所有文字都 maxLines = 1 + Ellipsis，杜绝逐字换行。
    // 🔴 阈值 210 → 250（2026-12-07 用户截图实锤）：全开 223dp（抽屉内容宽 215dp）
    //    刚过旧阈值走并排，每块只剩 ~86dp —— 「新对话」被截成「新…」、「灵魂注入」
    //    被截成「灵魂.」，这就是"全部展开还有不兼容问题"。并排要放下
    //    「图标 18 + 间距 10 + 4 字 52 + 内距 24」×2 + 间距 10 + 外距 32 ≈ 246dp，
    //    所以阈值提到 250dp：手机全开永远走上下排（文字完整），平板/横屏宽栏仍可并排。
    BoxWithConstraints(Modifier.fillMaxHeight().fillMaxWidth()) {
    val narrow = maxWidth < 250.dp
    Column(
        // 🔴 不再写死 300dp：门板宽度随手势变化（窄屏可能只有 200dp），
        //    写死会把「返回/关闭」按钮裁到屏幕外 —— 这就是用户说的「没有返回」。
        // 🔴 也不在这里铺底色：底面是门板自己那块磨砂玻璃（外层 frost），
        //    这里再刷一层不透明 Paper 会把玻璃面盖死。
        Modifier.fillMaxHeight().fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(
                if (compact) androidx.compose.foundation.layout.PaddingValues(12.dp, 8.dp, 12.dp, 4.dp)
                else androidx.compose.foundation.layout.PaddingValues(16.dp, 16.dp, 16.dp, 8.dp)
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("对话", fontSize = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.SemiBold, color = Ink, maxLines = 1)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { showDeleteAllConfirm = true }, Modifier.size(if (compact) 32.dp else 36.dp)) {
                Icon(Icons.Filled.Delete, "清空全部", Modifier.size(20.dp), tint = Err)
            }
            IconButton(onClick = onClose, Modifier.size(if (compact) 32.dp else 36.dp)) {
                Icon(Icons.Filled.Close, "关闭", Modifier.size(20.dp), tint = Ink)
            }
        }
        // 统计条：对话数 + 当前灵魂，一眼看到侧栏状态
        // 🔴 横屏紧凑模式下整条隐藏（省 ~30dp）：用户要的是「能看到对话列表 + 设置按钮」，
        //    统计信息是锦上添花，不能挤掉真正要用的东西。
        if (!compact) Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("共 ${conversations.size} 条对话", fontSize = 11.sp, color = Ink4,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (activeSoulName != null) {
                Spacer(Modifier.width(6.dp))
                Surface(shape = RoundedCornerShape(20.dp), color = AccentSoft) {
                    Text("灵魂 · $activeSoulName", fontSize = 10.sp, color = AccentInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 96.dp).padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
        }
        Column(
            Modifier.padding(horizontal = if (compact) 12.dp else 16.dp).fillMaxWidth(),
            // 横屏紧凑：块间距 12→6dp，省出空间给对话列表与设置按钮
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)
        ) {
            // 🔴 窄宽度下两芯片改成上下排：并排时每个只有 ~70dp，装不下「图标 + 三个字」。
            //    上下排每行吃满宽度，文字恢复横排，点击区也更大。
            val chipPadV = if (compact) 7.dp else 12.dp
            val newChatChip: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AccentSoft)
                        .pressable(onNew).padding(horizontal = 12.dp, vertical = chipPadV),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(18.dp), tint = Accent)
                    Spacer(Modifier.width(10.dp))
                    Text("新对话", fontSize = 14.sp, color = AccentInk, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val soulChip: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(Paper2).pressable(onSoul).padding(horizontal = 12.dp, vertical = chipPadV),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(15.dp), tint = Ink2)
                    Spacer(Modifier.width(8.dp))
                    Text("灵魂注入", fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (narrow) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
                    newChatChip()
                    soulChip()
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { newChatChip() }
                    Box(Modifier.weight(1f)) { soulChip() }
                }
            }
            // ── 当前对话（重命名 / 导出分享 / 清空）──
            // 这三项原先在顶栏 ⋮ 里，和「终端 / SeltranShell」两个页面入口挤在同一张菜单：
            // 一半是"改这条对话"，一半是"跳另一个页面"，语义混在一起。
            // 对话级操作归对话列表管，所以整组搬进抽屉，做成等宽三块（图标在上、文字在下）。
            // 无当前对话 → 重命名禁用；当前对话没消息 → 导出 / 清空禁用（导出只会拿到空串）。
            Column(verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("当前对话", fontSize = 11.sp, color = Ink4, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    // 把名字摆出来：否则点「清空」时不知道清的是哪一条
                    // 🔴 weight(1f) 而不是固定 widthIn：窄侧栏里这一行要能自己让出空间，
                    //    固定 168dp 上限在 187dp 的门板里会把「当前对话」四个字挤掉。
                    Text(
                        currentTitle?.takeIf { it.isNotBlank() && it != "null" } ?: "新对话",
                        fontSize = 11.sp, color = Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DrawerAction("重命名", Icons.Rounded.Edit, enabled = currentId != null, compact = compact, onClick = onRename)
                    DrawerAction("导出分享", Icons.Rounded.Share, enabled = currentHasMessages, compact = compact,
                        shortLabel = if (narrow) "导出" else "导出分享", onClick = onExport)
                    DrawerAction("清空", Icons.Rounded.DeleteOutline, enabled = currentHasMessages, danger = true, compact = compact, onClick = onClear)
                }
            }
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索对话标题", fontSize = 13.sp, maxLines = 1) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = if (compact) 13.sp else 14.sp),
                modifier = Modifier.fillMaxWidth().height(if (compact) 48.dp else 56.dp),
            )
        }
        Spacer(Modifier.height(if (compact) 2.dp else 8.dp))
        // 🔴 LazyColumn：旧 Column+verticalScroll 无复用，会话多时全部 item 一次性组合
        val filtered = remember(conversations, searchQuery) {
            conversations.distinctBy { it.id }.sortedByDescending { it.updated }
                .filter { searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true) }
        }
        androidx.compose.foundation.lazy.LazyColumn(
            // 🔴 必须 weight(1f)：旧版没有 weight，列表按内容撑高，会话一多就把下面那行
            //    「设置」整个顶到屏幕外（用户：「设置按钮在全部打开侧边栏才看到」）。
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            var lastGroup = ""
            filtered.forEach { c ->
                val age = System.currentTimeMillis() - c.updated
                val group = when {
                    age < 24 * 3600_000L -> "今天"
                    age < 48 * 3600_000L -> "昨天"
                    age < 7 * 24 * 3600_000L -> "7 天内"
                    else -> "更早"
                }
                if (group != lastGroup) {
                    lastGroup = group
                    item(key = "hdr_$group") {
                        Text(group, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                    }
                }
                item(key = c.id) {
                val active = c.id == currentId
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(if (active) AccentSoft else Paper2)
                        .pressable({ onPick(c.id) }, scale = 0.98f)
                        .padding(12.dp, 10.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.title.takeIf { it.isNotBlank() && it != "null" } ?: "新对话", fontSize = 14.sp,
                            color = Ink, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // 🔴 remember：流式每 tick 对全部会话各分配一个 replace 子串
                        val sub = remember(c.id, c.messages.size, c.messages.lastOrNull()?.content?.length) {
                            c.messages.lastOrNull()?.content?.replace("\n", " ")
                        }
                        if (sub != null) Text(sub, fontSize = 12.sp, color = Ink4, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    }
                    // 🔴 时间戳 maxLines = 1 + 不参与压缩：窄侧栏里「3 分钟前」被压成两行
                    //    会把会话标题整列挤窄，标题只剩一两个字。
                    Text(relTime(c.updated), fontSize = 11.sp, color = Ink4,
                        maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                    IconButton(onClick = { pendingDeleteId = c.id }, Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp), tint = Ink4)
                    }
                }
                }
            }
            if (filtered.isEmpty()) {
                item(key = "empty") {
                    Text("没有匹配的对话", fontSize = 13.sp, color = Ink4,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        textAlign = TextAlign.Center)
                }
            }
        }

        // 底部固定一行「设置」：半开（对话列表）这一档就必须能直接进设置，
        // 不能只有全开的能力侧栏才有（用户：「设置按钮在全部打开侧边栏才看到的有问题」）。
        // 列表已经 weight(1f) 吃掉剩余高度，这一行永远贴在底边，不会被会话列表顶出屏幕。
        Row(
            Modifier.fillMaxWidth().padding(
                if (compact) androidx.compose.foundation.layout.PaddingValues(10.dp, 4.dp, 8.dp, 8.dp)
                else androidx.compose.foundation.layout.PaddingValues(12.dp, 6.dp, 12.dp, 12.dp)
            )
                .clip(RoundedCornerShape(12.dp))
                .pressable(onOpenSettings, scale = 0.98f)
                .padding(horizontal = 10.dp, vertical = if (compact) 5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Settings, "设置", Modifier.size(20.dp), tint = Ink2)
            Spacer(Modifier.width(10.dp))
            Text("设置", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
    }   // BoxWithConstraints（宽度自适应）

    if (pendingDeleteId != null) {
        GlassAlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("删除对话") },
            text = { Text("确定删除这条对话？删除后不可恢复。") },
            confirmButton = {
                TextButton(onClick = { onDelete(pendingDeleteId!!); pendingDeleteId = null }) {
                    Text("删除", color = Err)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) { Text("取消", color = Ink2) }
            }
        )
    }
    if (showDeleteAllConfirm) {
        GlassAlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text("清空全部对话") },
            text = { Text("确定删除全部对话记录？此操作不可恢复。") },
            confirmButton = {
                TextButton(onClick = { onDeleteAll(); showDeleteAllConfirm = false }) {
                    Text("清空", color = Err)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) { Text("取消", color = Ink2) }
            }
        )
    }
}

/**
 * 抽屉里的对话级操作块：图标在上、文字在下，等宽三等分。
 * 为什么不做成一整行长条：三块并排、每块只有 icon + 两三个字时，
 * 长条会让点击区横向拉得很宽、视觉上像一排标签；竖排小卡才像"动作"。
 * 不可用时整块降透明度（而不是隐藏）——位置稳定，不会随对话状态跳动。
 *
 * 🔴 `shortLabel`：门板只有 ~187dp 时三等分每块约 50dp，「导出分享」四个字放不下，
 *    只剩「…」看不出是什么。窄宽度传短标签（「导出」），宽侧栏仍用全称。
 */
@Composable
private fun RowScope.DrawerAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    danger: Boolean = false,
    // 横屏紧凑：操作卡垂直内距 9→5dp，省 ~8dp/行
    compact: Boolean = false,
    shortLabel: String = label,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> Ink4.copy(alpha = 0.5f)
        danger -> Err
        else -> Ink2
    }
    Column(
        Modifier.weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(Paper2)
            .pressable(onClick, enabled = enabled)
            .padding(horizontal = 4.dp, vertical = if (compact) 5.dp else 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = tint)
        Spacer(Modifier.height(if (compact) 2.dp else 4.dp))
        Text(
            shortLabel, fontSize = 11.sp,
            color = when {
                !enabled -> tint
                danger -> Err
                else -> Ink
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * ⋮ 菜单统一图标槽。
 *
 * 只有一个职责：让菜单里所有图标**同尺寸、同色阶**。旧版把 ⌨ / ⚙ 两个 emoji 混在
 * 线性图标中间，emoji 是彩色字形、基线也跟字体走，整列看上去像贴了两张纸片。
 * leadingIcon 槽本身给了 24dp 的固定宽度，所以这里只画 18dp 图标、不再套底片——
 * 菜单不是列表页，给每行加圆角底片会显得过重。
 */
@Composable
private fun MenuIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(icon, null, Modifier.size(18.dp), tint = Ink3)
}

/**
 * 附件菜单的一行：28dp 图标底片 + 主标题 + 一句后果说明。
 *
 * 为什么不用纯文本项：这一菜单只有三项，纯文本时三行字之间没有视觉锚点，
 * 用户得逐个读字才能分辨；加上图标底片后可以"扫形状"选。底片用 Paper3（与输入框
 * 那个「+」按钮同色系），保持同一套材质，不引入新颜色。
 */
@Composable
private fun AttachMenuItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        onClick = onClick,
        modifier = Modifier.widthIn(min = 208.dp),
        leadingIcon = {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Paper3),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(15.dp), tint = Ink2) }
        },
        text = {
            Column {
                Text(title, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
                Text(
                    subtitle, fontSize = 10.5.sp, color = Ink4,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        },
    )
}

private fun relTime(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    return when {
        s < 60 -> "刚刚"
        s < 3600 -> "${s / 60} 分钟前"
        s < 86400 -> "${s / 3600} 小时前"
        else -> dayFmt.format(Date(t))
    }
}

/* ---------------- 对话区 ---------------- */
// 贴底用的大偏移：scrollToItem 超出内容会被钳制到列表末尾 → 稳定停在真正的底部
private const val SCROLL_BOTTOM_OFFSET = 1_000_000
@Composable
private fun ChatArea(vm: ChatViewModel, modifier: Modifier = Modifier, onEdit: (Message) -> Unit = {}) {
    val conv = vm.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val listState = rememberLazyListState()
    val msgs = conv?.messages ?: emptyList()
    // 当前对话的灵魂角色（决定 AI 头像与名字）；点 AI 头像可编辑其资料
    // 显示 = 绝对跟随对话绑定的灵魂（prompt 同源，见 historyUpTo）；未绑定时跟随全局激活灵魂
    val currentSoul = conv?.soulId?.takeIf { it.isNotBlank() }?.let { id -> vm.souls.firstOrNull { it.id == id } }
        ?: vm.activeSoulId.takeIf { it.isNotBlank() }?.let { id -> vm.souls.firstOrNull { it.id == id } }
    var editSoulOpen by remember { mutableStateOf(false) }
    var editUserOpen by remember { mutableStateOf(false) }
    // 消息朗读：与 speak 工具 / 语音宠物共用 TtsHolder 同一条串行队列。
    // 纯用户主动触发，不置位 speakToolFiredThisTurn（那是给「模型主动播报→自动朗读让位」用的）。
    val speakCtx = androidx.compose.ui.platform.LocalContext.current
    val speakMessage: (String) -> Unit = { t ->
        runCatching {
            com.seltran.voicepet.core.TtsHolder.prepare(speakCtx)
            val ok = com.seltran.voicepet.core.TtsHolder.speakAsync(t) { rc ->
                if (rc != 0) vm.showToast("朗读失败：" + when (rc) {
                    -1 -> "TTS 未就绪"
                    else -> "合成或播放失败"
                })
            }
            if (!ok) vm.showToast("朗读失败：TTS 未就绪")
        }.onFailure { vm.showToast("朗读失败：${it.message?.take(30)}") }
    }

    // 智能滚动：流式输出时自动贴底跟随；用户向上拖动即停止跟随；滚回底部或点 ↓ 恢复跟随
    val autoFollow = remember { mutableStateOf(true) }
    var lastFollowScrollMs by remember { mutableStateOf(0L) }
    var prevMsgCount by remember { mutableStateOf(msgs.size) }
    val scrollScope = rememberCoroutineScope()

    // 是否真的停在底部（用布局实测，不再依赖 autoFollow 这个"意图"标志）
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount == 0) true
            else {
                val last = info.visibleItemsInfo.lastOrNull()
                last != null && last.index >= info.totalItemsCount - 1 &&
                    (last.offset + last.size) <= info.viewportEndOffset + 48
            }
        }
    }

    // 用户手指拖动 → 立即停止跟随（只认 drag，不认程序触发的 scroll，避免互相打架）
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging) autoFollow.value = false }

    // 新消息产生 → 恢复跟随（用户刚发完消息就应该跟到最新）
    LaunchedEffect(msgs.size) {
        if (msgs.size > prevMsgCount) autoFollow.value = true
        prevMsgCount = msgs.size
    }

    // 流式跟随：内容增长就贴底；流式期间限速 120ms（避免每 tick 强制整列表重布局），
    // 本轮结束时（streaming=false）无条件做最后一次贴底 —— 修复"最后一个字看不到"。
    val lastMsgId = msgs.lastOrNull()?.id
    val lastMsgLen = msgs.lastOrNull()?.content?.length ?: 0
    LaunchedEffect(lastMsgId, lastMsgLen, msgs.size, vm.streaming) {
        if (!autoFollow.value || msgs.isEmpty()) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (vm.streaming && now - lastFollowScrollMs < 120) return@LaunchedEffect
        lastFollowScrollMs = now
        val n = listState.layoutInfo.totalItemsCount
        if (n > 0) listState.scrollToItem(n - 1, SCROLL_BOTTOM_OFFSET)
    }

    // 键盘弹起 / 收起会把列表**视口高度**改掉，但 LazyColumn 锚定的仍是原来那个首可见项
    // → 最后一条消息会被顶出视野（正是用户说的"换了键盘就看不见了"）。
    // 这里的 keys 与上面那条贴底效果不重合（那条只认消息变化），所以必须单独跟一次 ime。
    val imeBottom = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)
    LaunchedEffect(imeBottom > 0) {
        if (imeBottom <= 0 || !autoFollow.value || msgs.isEmpty()) return@LaunchedEffect
        // 等 insets 把新高度量完再贴底，否则量到的是旧视口、算了也白算
        kotlinx.coroutines.delay(80)
        val n = listState.layoutInfo.totalItemsCount
        if (n > 0) listState.scrollToItem(n - 1, SCROLL_BOTTOM_OFFSET)
    }

    if (conv == null || msgs.isEmpty()) {
        Box(modifier) {
            WelcomeView(
                config = vm.config,
                picks = vm.welcomePicks,
                onSend = vm::send,
                onReroll = vm::rerollWelcome,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    Box(modifier) {
        // bottom 16→4dp：用户要「输入框上面没有空白」，最后一条消息直接贴到输入框上沿
        LazyColumn(state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 4.dp, start = 14.dp, end = 14.dp),
            modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 🔴 外提：原来每个 item lambda 内 O(n) 扫一遍 msgs（整体 O(n²)/次重组）
            val lastAiIdx = msgs.indexOfLast { it.role != "user" }
            itemsIndexed(msgs, key = { i, m -> "msg_${m.id}_$i" }) { i, m ->
                // 🔴 正在生成的这条消息，正文一律取 vm.liveContent（独立 State）。
                //    msgs 来自 current，而 current 会被磁盘快照整体替换 —— 旧快照里的
                //    content 更短，直接显示它就是用户看到的「AI 内容被收回」。
                val base = if (m.id == vm.liveMsgId && vm.liveContent.isNotEmpty())
                    vm.liveContent else m.content
                // 🔴 老数据兜底：早期版本把技能全文拼进 user 消息并落库了，
                //    这里显示前剥掉，对话框里只留用户真正说的话。
                val visible = if (m.role == "user")
                    com.seltran.data.skills.SkillStore.stripAttached(base) else base
                val shown = if (visible == m.content) m else m.copy(content = visible)
                MessageBubble(
                    message = shown,
                    // 可视化弹窗/询问只在最新一条自动弹：历史气泡只留入口卡，
                    // 否则往上翻聊天记录时会被旧弹窗反复糊脸（v1.9.72 修）
                    isLatest = i == msgs.lastIndex,
                    // 🔴 2026-12-07 用户裁定：操作行**每条消息都有**（原来只显示最后一条 AI 消息）。
                    //    流式生成期间仍隐藏（避免边生成边显示按钮），其余一律显示。
                    showActions = !vm.streaming,
                    onCopy = { clipboard.setText(AnnotatedString(shown.content)); vm.showToast("已复制到剪贴板") },
                    onSpeak = { t -> speakMessage(t) },
                    onRecall = { vm.recallMessage(m) },
                    onQuote = { vm.toggleQuote(m) },
                    onRegenerate = { vm.regenerate(m) },
                    onDelete = { vm.deleteMessage(m) },
                    onRetry = { vm.regenerate(m) },
                    onEdit = { onEdit(m) },
                    soulName = currentSoul?.name ?: "",
                    soulAvatarUri = currentSoul?.avatarUri ?: "builtin",
                    userName = vm.userProfile.name,
                    userAvatarUri = vm.userProfile.avatarUri,
                    onEditSoul = { editSoulOpen = true },
                    onEditUser = { editUserOpen = true },
                    // A2UI 按钮/卡片动作：点击 = 发用户消息让 AI 继续执行
                    onActionSend = { text -> vm.send(text, emptyList(), emptyList()) },
                    // 子 Agent 工具卡 / 交付卡：打开子 Agent 对话框
                    subAgentTasks = vm.subAgents,
                    onOpenSubAgent = { id -> vm.openSubAgentId = id },
                )
            }
        }
        if (!atBottom) {
            // ↓ 回到最新：点击后立即（snap，不做长动画）贴底，并恢复跟随。
            // 旧实现用 animateScrollToItem + 1e6 偏移 → 动画距离过大，看起来"点了没反应"。
            Surface(
                onClick = {
                    scrollScope.launch {
                        val n = listState.layoutInfo.totalItemsCount
                        if (n > 0) listState.scrollToItem(n - 1, SCROLL_BOTTOM_OFFSET)
                        autoFollow.value = true
                    }
                },
                shape = androidx.compose.foundation.shape.CircleShape,
                color = Card, shadowElevation = 4.dp, border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("↓", color = AccentInk, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
    // 点 AI 头像 → 编辑当前灵魂角色；点自己的头像 → 编辑用户资料
    if (editSoulOpen) {
        SoulEditDialog(
            initial = currentSoul,
            onSave = { vm.saveSoul(it); editSoulOpen = false },
            onDelete = null,
            onDismiss = { editSoulOpen = false },
        )
    }
    if (editUserOpen) {
        UserProfileDialog(
            initial = vm.userProfile,
            onSave = { vm.updateUserProfile(it) },
            onDismiss = { editUserOpen = false },
        )
    }
}


/**
 * 空对话欢迎页（v1.9.80 重做）。
 *
 * ## 旧版为什么"内容不完整"
 *
 * 旧实现是 `SUGGESTIONS.chunked(2).forEach { Row { ... } }`，两个致命点：
 * 1. 卡片是 `Box(wrapContent)`，Row 里**没有 weight** —— 每张卡按自己的文字宽度定宽，
 *    两列宽度不相等、左右边距对不齐，右侧那张被挤出可视区（截图里就是"半个卡"）。
 * 2. 文字没有 `maxLines` —— 描述一行放不下就往下长，同一行的两张卡高度不同，
 *    视觉上像被人掰歪了；长一点的描述还会被裁掉半个字。
 *
 * 现在：两列**等分**（weight(1f)）+ 统一卡高 + 标题一行、描述两行、超出省略，
 * 信息再长也不会破版。
 *
 * ## 为什么是一百多条、而且每条都是完整句子
 *
 * 用户两次裁定：一版说「内置多到 100 个以上、内容要符合 App 内的功能使用、每次换对话框都随机」，
 * 一版说「内容全是『帮我写一份通知，事情是：』这种没有然后的模糊提示词」。
 * 灵感池在 data/Models.kt（SUGGESTIONS）：每条 prefix 都是带具体时间/数字/场景的
 * **完整可发送指令**，卡片上直接显示，点一下就等于把这句话发出去。
 * 这里只负责布局与「换一批」入口。
 */
@Composable
private fun WelcomeView(
    config: com.seltran.data.ModelConfig,
    picks: List<com.seltran.data.Suggestion>,
    onSend: (String) -> Unit,
    onReroll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 换一批时整块淡入上浮，避免四张卡"啪"地换脸（Compose 会直接重绘，没有过渡会很硬）
    val appear = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(picks) {
        appear.snapTo(0f)
        appear.animateTo(1f, androidx.compose.animation.core.tween(240))
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SeltranMark(56.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                "SELTRAN",
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 4.sp,
                color = Ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (config.configured) "说一句要做的事，或者从下面挑一个开始"
                else "先在右上角「设置」里填入接口地址与密钥",
                style = MaterialTheme.typography.labelSmall,
                color = Ink3,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(18.dp))

            Column(
                Modifier.fillMaxWidth().graphicsLayer {
                    alpha = appear.value
                    translationY = (1f - appear.value) * 10.dp.toPx()
                },
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                    picks.chunked(2).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            row.forEach { s ->
                                SuggestionCard(s, Modifier.weight(1f)) { onSend(s.prefix) }
                            }
                            // 奇数条兜底：最后一行只有一个时，右边留同宽空位，卡片不会被拉成通栏
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(Ink.copy(alpha = 0.04f))
                    .glassPress(onClick = onReroll)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(14.dp), tint = Ink3)
                Spacer(Modifier.width(6.dp))
                Text("换一批", fontSize = 12.sp, color = Ink2, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Text("灵感库 ${SUGGESTIONS.size} 条", fontSize = 10.5.sp, color = Ink4)
            }
        }
    }
}

/** 每种主题一个低饱和的墨色，只用于卡片上的小标签，不抢标题。 */
private fun suggestionTint(tag: String): Color = when (tag) {
    "写作" -> Color(0xFF8A5A2B)
    "解释" -> Color(0xFF2F6F6A)
    "编程" -> Color(0xFF35507A)
    "检索" -> Color(0xFF3E6B3A)
    "文档" -> Color(0xFF6B4A72)
    "设备" -> Color(0xFF3D5C74)
    "脚本" -> Color(0xFF7A4A3A)
    "人格" -> Color(0xFF5F4B8A)
    "效率" -> Color(0xFF4A5A2E)
    "生活" -> Color(0xFF8A5252)
    "浏览器" -> Color(0xFF2C6070)
    "钩子" -> Color(0xFF7A3E5C)
    "图像" -> Color(0xFF7A5A22)
    "长任务" -> Color(0xFF3A4F6B)
    else -> Color(0xFF55595F)
}

@Composable
private fun SuggestionCard(
    s: com.seltran.data.Suggestion,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val tint = suggestionTint(s.tag)
    Column(
        modifier
            .height(104.dp)
            .clip(shape)
            .background(Card)
            .border(0.5.dp, Ink.copy(alpha = 0.07f), shape)
            .glassPress(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.tag,
                fontSize = 9.5.sp,
                color = tint,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(tint.copy(alpha = 0.10f))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            )
            Spacer(Modifier.weight(1f))
            Text("›", fontSize = 12.sp, color = Ink4)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            s.title,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        // 🔴 这里显示 **prefix（真正会发出去的那句话）**，不是 desc。
        //    旧版显示「说清目的，我来起草」这类说明，用户看到的全是"帮我写一份通知，事情是："
        //    这种半截货，点下去直接发送 → 模型只能反问「写什么通知」。现在卡片上就是完整指令，
        //    用户一眼能判断"点了会发生什么"。
        Text(
            s.tip,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            color = Ink3,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ---------------- 输入区 ---------------- */
@Composable
private fun ComposerBar(
    vm: ChatViewModel,
    onOpenModelConfig: () -> Unit = {},
    // 对话牌被门挤窄时走窄屏适配：发送键并进底栏那一行，输入框吃满卡片宽度。
    narrow: Boolean = false,
    // 长文展开状态由 ChatScreen 持有：展开时消息区让位、输入区吃满（Agora 范式）
    expanded: Boolean = false,
    onExpandedChange: (Boolean) -> Unit = {},
) {
    var text by remember { mutableStateOf("") }
    var composerFocused by remember { mutableStateOf(false) }
    // 🔴 长文编辑 = 输入框**就地拉长**（2026-12-07 用户裁定：「设计成把输入框拉长那种」）。
    //    不再另开全屏页、不再有 longText 第二份草稿来回搬运 —— 点「长文」只是把同一个
    //    BasicTextField 长高，输入的就是最终要发的内容，展开/收起零成本。
    val longForm = expanded
    // 展开时把光标交给输入框（展开即可打字，不用再点一下）
    val longFocus = androidx.compose.ui.focus.FocusRequester()
    LaunchedEffect(longForm) { if (longForm) runCatching { longFocus.requestFocus() } }
    // 🔴 收起态输入框随内容**逐行长高**（用户 2026-12-07：「一行大一点，顶多大 4 行」）：
    //    onTextLayout 数行数 → 目标高度 = 首行 26dp + 每多一行一个行高，超过 4 行封顶、内部滚动；
    //    弹簧过渡让长大是"慢慢"的，不是一格格跳。展开态用 weight(1f) 吃满，不走这个高度。
    val density = androidx.compose.ui.platform.LocalDensity.current
    val lineDp = with(density) { 20.sp.toDp() }
    var textLines by remember { mutableStateOf(1) }
    val fieldH by animateDpAsState(
        targetValue = 26.dp + lineDp * (textLines.coerceIn(1, 4) - 1).toFloat(),
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 200f),
        label = "longFieldHeight",
    )
    val prefill by vm.composerPrefill.collectAsState()
    LaunchedEffect(prefill) {
        prefill?.let { text = it; vm.composerPrefill.value = null }
    }
    // 统一附件列表：图片/视频/文档/音频都走 Attachment，发送时一次性交给 VM。
    var pending by remember { mutableStateOf<List<com.seltran.data.Attachment>>(emptyList()) }
    val context = androidx.compose.ui.platform.LocalContext.current

    fun addUri(uri: android.net.Uri) {
        val a = com.seltran.data.AttachmentStore.fromUri(context, uri) ?: return
        if (pending.size < 8) pending = pending + a
    }
    val pickImage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) addUri(uri) }
    val pickVideo = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) addUri(uri) }
    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) addUri(uri) }
    var showToolPicker by remember { mutableStateOf(false) }
    // 模型选择：输入框上方条 → 面板，切换已保存的模型档案（与设置页同一条链路）
    var showModelPicker by remember { mutableStateOf(false) }
    // 图片/视频/文件统一收进一个「+」，点开小卡片三选一
    var showAttachMenu by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }
    var thinkingSheet by remember { mutableStateOf(false) }
    // 工作区入口放在输入框（用户要求：不要再放设置里）
    var showWorkspace by remember { mutableStateOf(false) }
    var wsTick by remember { mutableStateOf(0) }
    // 是否正处于「思考中」：最后一条 AI 消息还在流式、已有思考内容、正文还没开始。
    // 用于让思考 chip 跳动呼吸 —— 用户能直接看到"它现在真的在想"。
    val thinkingNow = remember(vm.current?.messages?.size, vm.current?.messages?.lastOrNull()?.thinking,
        vm.current?.messages?.lastOrNull()?.content, vm.streaming) {
        val last = vm.current?.messages?.lastOrNull()
        vm.streaming && last != null && last.role == "assistant" &&
            last.thinking.isNotBlank() && last.content.isBlank()
    }
    if (thinkingSheet) {
        ThinkingSheet(vm, context, onDismiss = { thinkingSheet = false })
    }
    if (showToolPicker) {
        ToolPickerSheet(vm, onDismiss = { showToolPicker = false })
    }
    // 长文编辑已改为输入框就地拉长（见下方 BasicTextField 的 longForm 分支），不再另开全屏页。
    if (showModelPicker) {
        ModelPickerSheet(
            vm = vm,
            onDismiss = { showModelPicker = false },
            // 「前往完整模型配置」= 那一行：打开独立模型配置页，不在面板里内联表单。
            onOpenModelConfig = { showModelPicker = false; onOpenModelConfig() },
        )
    }
    if (showWorkspace) {
        WorkspaceSheet(context, onDismiss = { showWorkspace = false }, onChanged = { wsTick++ })
    }
    if (showContextSheet) {
        ContextWindowSheet(vm, context, onDismiss = { showContextSheet = false })
    }

    fun doSend() {
        // 搜索来源选「内置浏览器」时，发送 = 把这句话当搜索词直接丢进内置浏览器。
        // 这条能力以前挂在输入栏那个额外的放大镜键上（和来源钮并排，看着就是重复图标，
        // 2026-12-08 用户裁定删掉），现在合并到发送键：来源决定去向，图标只留一个。
        // 带附件时不拦，附件只能按对话发。
        if (com.seltran.data.SearchSource.current == com.seltran.data.SearchSource.BROWSER &&
            pending.isEmpty()
        ) {
            val q = text.trim()
            if (q.isNotBlank()) {
                com.seltran.browser.BrowserHub.search(q)
                text = ""
                return
            }
            return   // 空输入：不发起空搜索，也不往对话里塞空消息
        }
        val imgs = pending.filter { it.type == "image" && it.base64 != null }.map { it.base64!! }
        val body = (text.trim() + "\n\n" + pending.filter { it.type != "image" }
            .mapNotNull { it.text }.joinToString("\n\n")).trim()
        if (body.isNotBlank() || imgs.isNotEmpty()) {
            vm.send(body.ifBlank { "请看附件" }, imgs, pending)
            text = ""; pending = emptyList()
        }
    }

    // 🔴 外层**不画任何底色**。
    //    旧版给这一层铺了一条 Sunken 深色带，然后在里面再放一个 Standard 圆角框 ——
    //    同一位置出现两个不同明度的面，就是用户反复说的"双层"。
    //    现在整条输入区只有**一个**面（下面那个圆角框），其余全是渐隐下来的雾。
    // 🔴 对齐 Agora 的 composer-expanded：展开时整块覆盖层吃满高度，输入框 weight(1f)，
    //    底栏控件留在底部原位 —— 不再出现"收起/发送飘在中部"。
    Column(
        Modifier.fillMaxWidth()
            .then(if (longForm) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = 14.dp, vertical = if (longForm) 8.dp else 3.dp)
    ) {
            // 🔴 长文编辑入口已从「输入框上方独占一行」移到**发送按钮上方**（2026-12-07
            //    用户裁定）：旧版这一行把输入框顶下去、上面还留一大片空白（截图红圈）。
            //    现在输入框上方只剩引用/工具 chips（有内容才出现），常态只保留输入框本体；
            //    长文按钮见下方右侧操作列 SendButton 上方。
            // ── 多选引用 chips（AI 和自己的消息都能引用，可多选）──
            val quotes by vm.quotedMessages.collectAsState()
            if (quotes.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("引用 ${quotes.size}", fontSize = 10.sp, color = Ink3)
                    quotes.forEach { q ->
                        Surface(
                            shape = RoundedCornerShape(8.dp), color = AccentSoft,
                            modifier = Modifier.clickable { vm.removeQuote(q.id) },
                        ) {
                            Row(Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    (if (q.role == "user") "我：" else "AI：") + q.content.replace("\n", " ").take(14),
                                    fontSize = 10.5.sp, color = AccentInk,
                                )
                                Spacer(Modifier.width(3.dp))
                                Text("×", fontSize = 12.sp, color = Ink3)
                            }
                        }
                    }
                    Text("清空", fontSize = 10.5.sp, color = Ink3,
                        modifier = Modifier.clickable { vm.clearQuotes() })
                }
            }
            // 已选定向工具胶囊（对标 LobeChat：选中工具显示在输入框上方，随请求生效）
            val activeIds = vm.current?.enabledTools.orEmpty()
            if (activeIds.isNotEmpty()) {
                // 展示名统一走 vm.sourceLabel（内部 = ToolCatalog 的同一份来源表），
                // 旧代码用 removePrefix("mcp_") 硬剥前缀 —— Exa 会显示成 "exa"，
                // 而用户设置里写的是「Exa 搜索」，对不上就会以为选的不是它。
                val labels = remember(activeIds) { activeIds.associateWith { vm.sourceLabel(it) } }
                val n = remember(activeIds) { vm.previewToolNames(activeIds).size }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    activeIds.forEach { t ->
                        Surface(shape = RoundedCornerShape(12.dp), color = AccentSoft,
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Accent.copy(alpha = 0.3f))) {
                            Text("⚙ " + (labels[t] ?: t), fontSize = 11.sp, color = AccentInk,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                    }
                    Text(if (n > 0) "本轮 $n 个工具" else "本轮 0 个工具", fontSize = 10.sp,
                        color = if (n > 0) Ink4 else Err)
                    Text("清除", fontSize = 11.sp, color = AccentInk,
                        modifier = Modifier.clickable { vm.setEnabledTools(emptyList()) })
                }
            }
            // 🔴 未聚焦时**完全无描边**。
            // 旧版常年挂着白 11% 的圈，等于在磨砂面上画了一条"玻璃片轮廓线" ——
            // 用户一眼就是"双层 + 透明玻璃"。现在只有拿到焦点才亮起一圈极淡的边，
            // 而且只到白 18%：这是"被点亮"，不是"多了个边框"。
            val rim by animateFloatAsState(
                if (composerFocused) 0.18f else 0f,
                animationSpec = androidx.compose.animation.core.tween(220),
                label = "composerRim",
            )
            Box(
                Modifier.fillMaxWidth()
                    .then(if (longForm) Modifier.fillMaxHeight() else Modifier)
                    .clip(RoundedCornerShape(12.dp))
                    .frost(GlassLevel.Standard, 12.dp)
                    .then(
                        if (rim > 0.001f) Modifier.border(
                            0.5.dp, Ink.copy(alpha = rim), RoundedCornerShape(12.dp),
                        ) else Modifier
                    )
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (longForm) Modifier.fillMaxHeight() else Modifier)
                        .padding(
                            // 展开态：按钮组靠右缘且上提（用户 2026-12-08「在上一点，还是黏在一起」→
                            // 再抬 10dp + 两钮之间 8dp 间距）
                            start = if (narrow) 8.dp else 14.dp,
                            end = if (longForm) 1.dp else if (narrow) 8.dp else 14.dp,
                            top = 10.dp,
                            bottom = if (longForm) 48.dp else 10.dp,
                        ),
                    // 展开态顶部对齐：输入框 weight(1f) 吃满，底栏控件自然沉底
                    verticalAlignment = if (longForm) Alignment.Top else Alignment.CenterVertically,
                ) {
                Column(
                    Modifier.weight(1f)
                        .then(if (longForm) Modifier.fillMaxHeight() else Modifier)
                ) {
                    // 统一附件预览栏
                    if (pending.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pending.forEachIndexed { i, a ->
                                AttachmentChip(a, onRemove = { pending = pending.filterIndexed { j, _ -> j != i } })
                            }
                        }
                    }
                    // 🔴 长文态 = 同一个输入框拉长到 fieldH（弹簧动画 + 可拖拽把手），
                    //    不另开页面、不搬运草稿：展开即聚焦，收起内容还在原处待发。
                    BasicTextField(
                        value = text, onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = Ink,
                            lineHeight = if (longForm) 28.sp else 20.sp,
                        ),
                        modifier = Modifier.fillMaxWidth()
                            // 收起态高度随行数生长（fieldH，最多 4 行）；展开态 weight(1f) 吃满覆盖层。
                            .then(if (longForm) Modifier.weight(1f) else Modifier.height(fieldH))
                            .focusRequester(longFocus)
                            .onFocusChanged { composerFocused = it.isFocused },
                        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { doSend() }),
                        onTextLayout = { r -> textLines = r.lineCount },
                        maxLines = if (longForm) 40 else 6,
                        decorationBox = { inner ->
                            // 展开态不放占位文字：干净的空输入框（用户裁定 2026-12-07）
                            if (text.isEmpty() && !longForm) Text(
                                "写下你想说的话…",
                                color = Ink3, style = MaterialTheme.typography.bodyMedium,
                            )
                            inner()
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    // ══════════════════════════════════════════════════════
                    // 底栏（v1.9.50 按截图逐项重做）
                    //
                    // 截图暴露的真问题 → 逐条修法：
                    //  ① 「+」是深色实底方块，其余全是浅底浅描边 —— 五套底色、三套形状并存，
                    //     看着像几个组件拼在一起。→ 统一：高 30dp、圆角 10dp、Paper3 底、
                    //     1dp Line 描边、8dp 内距、图标 15dp。只有**激活态**
                    //     （思考非直答 / 工具已选 / 上下文 ≥85%）才换 AccentSoft + Accent 描边。
                    //  ② 「上下文」三个字白占 33dp，把整行顶出容器。→ 删字，只留饼图 + 百分比。
                    //  ③ 发送键被挤成一条竖线、右边缘被容器裁掉：父 Row 内容超宽时，
                    //     末尾的 size(36dp) 会被约束压缩。→ BoxWithConstraints 量真实可用宽度，
                    //     窄屏自动隐藏文字标签只留图标；发送键固定尺寸不参与压缩。
                    // ══════════════════════════════════════════════════════
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        // 发送键提到 Row 层之后，这里可用宽 = 原可用宽 - 44dp 按钮 - 10dp 间距：
                        // 360dp 宽机型约 332dp - 54dp = 278dp，325dp 的文字版塞不下，
                        // 所以阈值抬到 300dp —— 一律走 compact（只留图标），绝不再挤压。
                        val compact = maxWidth < 300.dp
                        Row(
                            // 窄屏：底栏控件横向滚动，绝不把上面的输入框挤成竖排。
                            modifier = Modifier.fillMaxWidth()
                                .then(if (narrow) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                            verticalAlignment = Alignment.CenterVertically,
                            // 用户 2026-12-08：上下文窗口 ↔ 工作区 之间有「傻逼距离」。
                            // 根因是 ContextMeterChip 里那块看不见的 widthIn(min=26.dp) 保留宽度
                            // （已删），剩下的就是 chip 内距 + 行间距。这里把行间距 6→4dp，
                            // 让工作区及其后面两个图标整体往左贴，间距读起来才像「一组」。
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // ── 模型选择 chip：紧凑单行，和其它底栏控件同规格 ──
                            ModelPickerBar(vm = vm, onClick = { showModelPicker = true }, context = context, compact = compact)
                            // ── 附件「+」：与其它控件同规格（旧版是深色实底，最扎眼的一处）──
                            Box {
                                Surface(
                                    shape = RoundedCornerShape(10.dp), color = Paper3,
                                    modifier = Modifier.size(30.dp)
                                        .pressable({ showAttachMenu = true }, context),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.Add, "添加附件", tint = Ink2,
                                            modifier = Modifier.size(17.dp))
                                    }
                                }
                                androidx.compose.material3.DropdownMenu(
                                    expanded = showAttachMenu,
                                    onDismissRequest = { showAttachMenu = false },
                                ) {
                                    // 🔴 旧版是三个光秃秃的词（图片 / 视频 / 文件），无图标、无说明，
                                    //    既分不出层级，也看不出"选了会发生什么"。
                                    //    现在每行 = 图标底片 + 主标题 + 一句后果说明，宽度也对齐。
                                    AttachMenuItem(
                                        icon = Icons.Rounded.Image,
                                        title = "图片",
                                        subtitle = "照片或截图，AI 能看图",
                                    ) {
                                        showAttachMenu = false
                                        pickImage.launch(androidx.activity.result.PickVisualMediaRequest(
                                            androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }
                                    AttachMenuItem(
                                        icon = Icons.Rounded.Videocam,
                                        title = "视频",
                                        subtitle = "从相册选一段视频",
                                    ) { showAttachMenu = false; pickVideo.launch("video/*") }
                                    AttachMenuItem(
                                        icon = Icons.Rounded.Description,
                                        title = "文件",
                                        subtitle = "文档 / 代码 / 任意文件",
                                    ) { showAttachMenu = false; pickFile.launch("*/*") }
                                }
                            }
                            // ── 思考强度（v1.9.51）──
                            // 🔴 旧版是个 4 项文字的 DropdownMenu：「默认/不思考/低/高」，
                            //    其中「默认」什么都不发、高低只发 reasoning_effort，对绝大多数
                            //    厂商等于空转，用户点完毫无反馈 → 被判定为假实现。
                            //    现在点开是完整面板：方言徽章 + 五档弹簧滑块 + 实际下发预览
                            //    + 实测端点 + 手动强制方言。思考进行中 chip 会呼吸。
                            ThinkingChip(
                                value = vm.config.thinking,
                                onClick = { thinkingSheet = true },
                                context = context,
                                compact = compact,
                                thinkingNow = thinkingNow,
                            )
                            // ── 上下文占用：图标 + 百分比，点开进详细面板 ──
                            ContextMeterChip(
                                remember(vm.current?.id, vm.current?.messages?.size) {
                                    com.seltran.ui.screens.contextUsagePercent(context, vm)
                                },
                                { showContextSheet = true }, context, compact,
                            )
                            // ── 工作区 ──
                            Surface(
                                shape = RoundedCornerShape(10.dp), color = Paper3,
                                modifier = Modifier.height(30.dp)
                                    .pressable({ showWorkspace = true }, context),
                            ) {
                                Row(
                                    // 工作区是「这两个」里的右边那个：内距收到 6dp，
                                    // 和上下文图标共享同一条基线，不再各自 8dp 撑开。
                                    Modifier.padding(horizontal = 6.dp).fillMaxHeight(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Folder, null, Modifier.size(13.dp), tint = Ink3)
                                    if (!compact) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            remember(wsTick) { com.seltran.data.WorkspaceManager.displayName(context) },
                                            fontSize = 11.sp, color = Ink2, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            // 48dp：够放「工作区」三字与常见文件夹名，不把整行顶宽
                                            modifier = Modifier.widthIn(max = 48.dp),
                                        )
                                    }
                                }
                            }
                            // ── 搜索来源：查资料用什么（网页搜索 / 内置浏览器 / 不搜索）──
                            // 选「内置浏览器」时，搜索键直接把词送进内置浏览器（还能设为系统默认浏览器）；
                            // 选「网页搜索」时走 web_search 工具，回复末尾出可点的来源胶囊。
                            var showSearchSource by remember { mutableStateOf(false) }
                            Box {
                                val srcOn = com.seltran.data.SearchSource.current != com.seltran.data.SearchSource.OFF
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (srcOn) AccentSoft else Paper3,
                                    modifier = Modifier.height(30.dp)
                                        .pressable({ showSearchSource = true }, context),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 8.dp).fillMaxHeight(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            when (com.seltran.data.SearchSource.current) {
                                                com.seltran.data.SearchSource.BROWSER -> Icons.Rounded.Language
                                                com.seltran.data.SearchSource.OFF -> Icons.Rounded.Stop
                                                else -> Icons.Rounded.Search
                                            },
                                            "搜索来源", Modifier.size(13.dp),
                                            tint = if (srcOn) Accent else Ink3,
                                        )
                                        if (!compact) {
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                com.seltran.data.SearchSource.shortLabel(),
                                                fontSize = 11.sp, color = Ink2, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 52.dp),
                                            )
                                        }
                                    }
                                }
                                DropdownMenu(expanded = showSearchSource, onDismissRequest = { showSearchSource = false }) {
                                    listOf(
                                        Triple(com.seltran.data.SearchSource.WEB, "网页搜索", "web_search 工具 · 回复末尾出来源胶囊"),
                                        Triple(com.seltran.data.SearchSource.BROWSER, "内置浏览器", "发送即把输入内容送进内置浏览器搜索 · 可设为默认"),
                                        Triple(com.seltran.data.SearchSource.OFF, "不搜索", "只当普通对话，链接仍可点"),
                                    ).forEach { (value, title, hint) ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(title, fontSize = 13.sp,
                                                        fontWeight = if (com.seltran.data.SearchSource.current == value)
                                                            FontWeight.SemiBold else FontWeight.Normal)
                                                    Text(hint, fontSize = 10.sp, color = Ink3)
                                                }
                                            },
                                            onClick = {
                                                showSearchSource = false
                                                com.seltran.data.SearchSource.set(context, value)
                                            },
                                            leadingIcon = {
                                                if (com.seltran.data.SearchSource.current == value) {
                                                    Icon(Icons.Rounded.Search, null, Modifier.size(15.dp), tint = Accent)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            // ── 搜索键已移除（2026-12-08 用户裁定）──
                            // 旧版这里还挂了一个放大镜，和左边的「搜索来源」挤在一起：
                            // 选「网页搜索」时左边也是放大镜 → 两个一模一样的图标并排；
                            // 选「内置浏览器」时是地球 + 放大镜 → 看着仍像重复。
                            // 它的唯一独特作用是「把词送进内置浏览器」，而这件事本来就该由
                            // 来源本身决定，所以能力并进 doSend()：来源选了浏览器，发送即搜索。
                            // 结果：输入栏只剩一个来源钮 + 发送键，不再有第二个放大镜。
                            // ── 工具选择器：勾选本对话暴露给 AI 的工具 ──
                            val toolsOn = vm.current?.enabledTools.orEmpty().isNotEmpty()
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (toolsOn) AccentSoft else Paper3,
                                modifier = Modifier.size(30.dp)
                                    .pressable({ showToolPicker = true }, context),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.Handyman, "选择工具",
                                        tint = if (toolsOn) Accent else Ink2,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            // 发送键：宽屏在输入框右侧（垂直居中于整块内容）；
                            // 窄屏外层放不下，挪到底栏这一行行尾。
                            if (narrow) {
                                // 窄卡片（侧栏推开）时右侧操作列不显示，长文/收起按钮补在底栏行
                                // 同一槽位两态切换（展开态也得能收回来）。
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (longForm) AccentSoft else Paper3,
                                    modifier = Modifier.size(30.dp).pressable({
                                        hapticTick(context); onExpandedChange(!longForm)
                                    }, context),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            if (longForm) Icons.Rounded.UnfoldLess else Icons.Rounded.Edit,
                                            if (longForm) "收起" else "长文",
                                            Modifier.size(15.dp),
                                            tint = if (longForm) AccentInk else Ink2,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(2.dp))
                                SendButton(vm, text.isNotBlank() || pending.isNotEmpty(), { doSend() }, context, 34.dp)
                            }
                        }
                    }
                }
                if (!narrow) {
                Spacer(Modifier.width(10.dp))
                // ── 右侧操作列：长文编辑在发送按钮**上方** ──
                // 用户 2026-12-07 裁定：长文按钮别再独占输入框上方一行（那一行 + 上方空白
                // 是截图里那一大片无效区域），改挂在发送键上方，输入框上方只留输入框。
                Column(
                    // Agora 对齐：展开态控制列贴底、**靠右对齐**、并且两个按钮之间留间距
                    // （Arrangement.Bottom 间距是 0，收起钮会黏在发送键上）；收起态仍居中列排。
                    verticalArrangement = if (longForm) Arrangement.spacedBy(8.dp, Alignment.Bottom)
                                          else Arrangement.spacedBy(6.dp),
                    horizontalAlignment = if (longForm) Alignment.End else Alignment.CenterHorizontally,
                    modifier = if (longForm) Modifier.fillMaxHeight() else Modifier,
                ) {
                    // 同一个按钮：收起态「长文」→ 展开态「收起」，位置不变。
                    // 🔴 只留图标（用户裁定 2026-12-07：删掉"长文/收起"文字）；展开态图标用
                    //    UnfoldLess（两箭头向内聚拢 = 收起语义），不是 ✕（✕ 像删除/关闭）。
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (longForm) AccentSoft else Paper3,
                        modifier = Modifier.size(30.dp).pressable({
                            hapticTick(context)
                            onExpandedChange(!longForm)
                        }, context),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                            if (longForm) Icons.Rounded.UnfoldLess else Icons.Rounded.Edit,
                        if (longForm) "收起" else "长文",
                            Modifier.size(15.dp),
                            tint = if (longForm) AccentInk else Ink3,
                            )
                        }
                    }
                    // ── 发送 / 停止：40dp（用户要「小一点点」，44→40 只缩 4dp）──
                    SendButton(vm, text.isNotBlank() || pending.isNotEmpty(), { doSend() }, context, 40.dp)
                }
                }
            }
            }
    }
}

/**
 * 发送 / 停止键。宽屏 44dp 立在输入框右侧；窄卡片（门推开后）挪到底栏行尾，34dp。
 * 颜色渐变而不是跳变：输入第一个字时按钮从灰底变成墨底，硬切会被读成"重绘了一下"。
 */
@Composable
private fun SendButton(
    vm: ChatViewModel,
    canSend: Boolean,
    doSend: () -> Unit,
    context: android.content.Context,
    size: androidx.compose.ui.unit.Dp,
) {
    if (vm.streaming) {
        Surface(
            shape = CircleShape, color = Paper3,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            modifier = Modifier.size(size).pressable({ vm.stop() }, context),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Stop, "停止", tint = Ink, modifier = Modifier.size(size * 0.45f))
            }
        }
    } else {
        val sendBg by androidx.compose.animation.animateColorAsState(
            targetValue = if (canSend) Accent else Paper3,
            animationSpec = androidx.compose.animation.core.tween(180),
            label = "sendBg",
        )
        val sendFg by androidx.compose.animation.animateColorAsState(
            targetValue = if (canSend) OnAccent else Ink4,
            animationSpec = androidx.compose.animation.core.tween(180),
            label = "sendFg",
        )
        Surface(
            shape = CircleShape,
            color = sendBg,
            border = androidx.compose.foundation.BorderStroke(
                1.dp, if (canSend) androidx.compose.ui.graphics.Color.Transparent else Line,
            ),
            modifier = Modifier.size(size).pressable({ doSend() }, context, enabled = canSend),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send, "发送",
                    tint = sendFg,
                    modifier = Modifier.size(size * 0.48f),
                )
            }
        }
    }
}

/**
 * 能力选择器（v1.9.51 重写）：**先分类，再进清单**。
 *
 * 旧版（截图反馈）一进来就把 MCP 服务器与连接器全平铺，顶上两段解释文字，
 * 底下还铺一行「将下发：adb_shell, ask_user, calculator…」的工具名长串。
 * 用户原话：「不是点进去就看到所有的 Skills/MCP/连接点，而是分类组件」。
 *
 * 现在：三张分类入口卡（技能 / MCP / 连接器），概览页只报数量；
 * 点进去才是这一类自己的清单（带搜索 + 全选）。底部只留一条事实：下发 N 个工具。
 */
@Composable
private fun ToolPickerSheet(vm: ChatViewModel, onDismiss: () -> Unit) {
    val all = remember { vm.allSources() }
    var cat by remember { mutableStateOf<String?>(null) }        // null = 分类概览
    var q by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>().apply { addAll(vm.current?.enabledTools.orEmpty()) } }
    val selList = selected.toList()
    val toolCount = remember(selList) { vm.previewToolNames(selList).size }
    var skills by remember { mutableStateOf(vm.allSkills()) }
    // 技能的真正生效通道是「选中随消息下发」，不是 enabled（库内启停）
    var skillSel by remember { mutableStateOf(vm.current?.selectedSkills.orEmpty().toSet() ?: emptySet()) }
    // 分类页里的「下载 / 连接 / 添加」入口：在 sheet 内嵌现成的市场与表单，不跳出当前对话
    var subPage by remember { mutableStateOf<String?>(null) }   // "skills" / "connectors" / "mcp"
    var showMcpForm by remember { mutableStateOf(false) }

    // 🔴 技能库必须在每次进入选择器时重新读磁盘：市场导入是在另一个 Dialog 里完成的，
    //    remember 初始化只在首次组合时取值，之后导入的技能永远不显示。
    LaunchedEffect(subPage) {
        if (subPage == null) {
            skills = vm.allSkills()
            skillSel = vm.current?.selectedSkills.orEmpty().toSet()
        }
    }

    val mcpAll = all.filter { it.group == "MCP 服务器" }
    val connAll = all.filter { it.group == "连接器" }
    val mcpPicked = mcpAll.count { it.id in selected && it.ready }
    val connPicked = connAll.count { it.id in selected && it.ready }
    val skillOn = skillSel.size

    // 🔴 系统返回键也必须逐层退：以前在分类页按返回直接把整个选择器关掉。
    BackHandler(enabled = cat != null && subPage == null) { cat = null; q = "" }

    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).padding(horizontal = 16.dp)) {

            // ── 顶栏：面包屑显示层级，返回箭头永远可点 ──
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(40.dp)) {
                if (cat != null || subPage != null) {
                    Text(
                        "‹", fontSize = 22.sp, color = Ink3,
                        modifier = Modifier
                            .size(28.dp)
                            .then(Modifier.pressable({
                                if (subPage != null) {
                                    subPage = null
                                    skills = vm.allSkills()
                                    skillSel = vm.current?.selectedSkills.orEmpty().toSet()
                                } else { cat = null; q = "" }
                            }, scale = 0.92f)),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    when {
                        subPage == "skills" -> "技能市场"
                        subPage == "connectors" -> "连接器商店"
                        subPage == "mcp" -> "添加 MCP"
                        cat == "skill" -> "能力  ›  技能"
                        cat == "mcp" -> "能力  ›  MCP"
                        cat == "conn" -> "能力  ›  连接器"
                        else -> "能力"
                    },
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    modifier = Modifier.weight(1f),
                )
                if (cat == null) {
                    Text("$toolCount 个工具", fontSize = 11.sp, color = if (toolCount == 0) Err else Ink4)
                }
            }

            // 🔴 布局塌陷修复（用户真机截图：「能力 › 连接器」里搜索框、全选行、首条连接器三层叠字）：
            //   Crossfade 的内容是一个 Box。旧代码把「Row + 搜索框 + LazyColumn」直接摊在
            //   这个 Box 里，而 Modifier.weight 是 ColumnScope 的扩展 —— 调用点在外层 Column
            //   的 lambda 里所以能编译，但实际父级是 Crossfade 的 Box，weight 被忽略，
            //   四个兄弟节点全部从同一个原点开画 → 视觉上叠成一坨。
            //   修法：让 Crossfade 自己吃掉剩余高度（它的调用点确实是外层 Column 的直接子节点，
            //   这里的 weight 才真的生效），两个分支内部各用一根 fillMaxSize 的 Column 串起来，
            //   weight 就落在真正的 Column 上。
            Crossfade(
                targetState = cat,
                label = "pickerLevel",
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) { level ->
                if (level == null) {
                    // ── 概览：三张分类卡，不铺条目 ──
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Spacer(Modifier.height(4.dp))
                        PickerCategoryCard(
                            title = "技能",
                            detail = if (skills.isEmpty()) "技能库为空" else "已选 $skillOn / ${skills.size}",
                            accent = skillOn > 0,
                        ) { if (skills.isEmpty()) subPage = "skills" else cat = "skill" }
                        PickerCategoryCard(
                            title = "MCP",
                            detail = if (mcpAll.isEmpty()) "未接入" else "已选 $mcpPicked / ${mcpAll.size}",
                            accent = mcpPicked > 0,
                        ) { if (mcpAll.isEmpty()) { showMcpForm = true; subPage = "mcp" } else cat = "mcp" }
                        PickerCategoryCard(
                            title = "连接器",
                            detail = if (connAll.isEmpty()) "未接入" else "已选 $connPicked / ${connAll.size}",
                            accent = connPicked > 0,
                        ) { if (connAll.isEmpty()) subPage = "connectors" else cat = "conn" }
                    }
                } else {
                    // ── 分类清单 ──
                    // 自成一根 Column：Row / 搜索框 / 列表必须垂直串起来。散在 Crossfade
                    // 的 Box 里会全部叠在顶部（截图里搜索框被「全选 / 首条连接器」压住就是这个）。
                    Column(Modifier.fillMaxSize()) {
                        // 直接下载 / 连接 / 添加：不用退出选择器去设置页
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.padding(bottom = 6.dp)) {
                            when (level) {
                                "skill" -> Text("＋ 从技能市场下载", fontSize = 11.sp, color = AccentInk,
                                    modifier = Modifier.pressable({ subPage = "skills" }, scale = 0.94f))
                                "mcp" -> Text("＋ 添加 MCP 服务器", fontSize = 11.sp, color = AccentInk,
                                    modifier = Modifier.pressable({ showMcpForm = true; subPage = "mcp" }, scale = 0.94f))
                                "conn" -> Text("＋ 连接 / 下载连接器", fontSize = 11.sp, color = AccentInk,
                                    modifier = Modifier.pressable({ subPage = "connectors" }, scale = 0.94f))
                                else -> {}
                            }
                        }
                        OutlinedTextField(
                            value = q, onValueChange = { q = it },
                            placeholder = { Text(if (level == "skill") "搜索技能…" else "搜索来源 / 工具名…", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Ink3, modifier = Modifier.size(18.dp)) },
                            singleLine = true, textStyle = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        val kw = q.lowercase()
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (level == "skill") {
                                val list = skills.filter {
                                    kw.isBlank() || it.name.lowercase().contains(kw) ||
                                        it.descriptionZh.lowercase().contains(kw) ||
                                        it.description.lowercase().contains(kw)
                                }
                                if (list.isEmpty()) {
                                    item {
                                        Text(
                                            if (skills.isEmpty()) "技能库是空的 —— 点上方「＋ 从技能市场下载」，装完立刻出现在这里。"
                                            else "没有匹配的技能。",
                                            fontSize = 12.sp, color = Ink3,
                                            modifier = Modifier.padding(top = 12.dp),
                                        )
                                    }
                                }
                                items(list.size, key = { i -> "sk_" + list[i].id }) { i ->
                                    SkillPickerRow(
                                        skill = list[i],
                                        selected = list[i].id in skillSel,
                                    ) { on ->
                                        vm.setSkillSelected(list[i].id, on)
                                        skillSel = vm.current?.selectedSkills.orEmpty().toSet()
                                    }
                                }
                            } else {
                                val list = (if (level == "mcp") mcpAll else connAll).filter {
                                    kw.isBlank() || it.name.lowercase().contains(kw) ||
                                        it.toolNames.any { t -> t.lowercase().contains(kw) }
                                }
                                if (list.isEmpty()) {
                                    item {
                                        Text(
                                            if (level == "mcp") "还没接入 MCP —— 去 设置 › MCP 服务 加一个。"
                                            else "还没连接任何连接器 —— 去 设置 › 连接器 授权。",
                                            fontSize = 12.sp, color = Ink3,
                                            modifier = Modifier.padding(top = 12.dp),
                                        )
                                    }
                                } else {
                                    item {
                                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                            val readyIds = list.filter { it.ready }.map { it.id }
                                            Text("全选", fontSize = 11.sp, color = AccentInk, modifier = Modifier
                                                .pressable({
                                                    readyIds.forEach { id -> if (id !in selected) selected.add(id) }
                                                    vm.setEnabledTools(selected.toList())
                                                }, scale = 0.94f))
                                            Text("全不选", fontSize = 11.sp, color = Ink3, modifier = Modifier
                                                .pressable({
                                                    readyIds.forEach { id -> selected.remove(id) }
                                                    vm.setEnabledTools(selected.toList())
                                                }, scale = 0.94f))
                                        }
                                    }
                                    items(list.size, key = { i -> list[i].id }) { i -> SourceRow(vm, list[i], selected) }
                                }
                            }
                            item { Spacer(Modifier.height(10.dp)) }
                        }
                    }
                }

            }

            // ── 底栏：一个事实 + 完成。不再铺工具名 ──
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (toolCount == 0) "没有可用工具" else "下发 $toolCount 个工具",
                    fontSize = 11.sp, color = if (toolCount == 0) Err else Ink4,
                    modifier = Modifier.weight(1f),
                )
                if (cat == null) {
                    Text(
                        "清空", fontSize = 12.sp, color = Ink3,
                        modifier = Modifier.pressable({
                            selected.clear(); vm.setEnabledTools(emptyList())
                        }, scale = 0.94f),
                    )
                } else {
                    Text(
                        "‹ 返回", fontSize = 12.sp, color = AccentInk,
                        modifier = Modifier.pressable({ cat = null; q = "" }, scale = 0.94f),
                    )
                }
                Button(
                    onClick = { vm.setEnabledTools(selected.toList()); onDismiss() },
                    shape = RoundedCornerShape(10.dp),
                ) { Text("完成", fontSize = 13.sp) }
            }
        }
    }

    // 🔴 子页用独立全屏 Dialog，不能嵌进 sheet 的 Box(weight)：
    //    ModalBottomSheet 的 Column 是 wrapContent，weight 给的是无限高约束，
    //    里面的 LazyColumn/verticalScroll 会崩
    //    "Vertically scrollable component was measured with an infinity maximum height"。
    //    Dialog 自带确定尺寸，关闭即回到选择器，逐层返回保持不变。
    if (subPage != null) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        BackHandler {
        subPage = null
        skills = vm.allSkills()
        skillSel = vm.current?.selectedSkills.orEmpty().toSet()
    }
        when (subPage) {
            "skills" -> androidx.compose.ui.window.Dialog(onDismissRequest = {
                    subPage = null
                    skills = vm.allSkills()
                    skillSel = vm.current?.selectedSkills.orEmpty().toSet()
                }) {
                androidx.compose.material3.Surface(
                    Modifier.fillMaxWidth().fillMaxHeight(0.92f),
                    shape = RoundedCornerShape(14.dp), color = Paper,
                ) {
                    // 🔴 这里必须是技能市场（可下载），不是本地库管理页。
                    //    旧实现跳 SeltranSkillsScreen —— 那页只有导入/编辑，没有远端目录，
                    //    用户点了「从技能市场下载」看到的永远是空库，误判成「下载的技能不显示」。
                    com.seltran.ui.screens.SkillMarketScreen(
                        onInstalled = { skills = vm.allSkills() },
                    )
                }
            }
            "connectors" -> androidx.compose.ui.window.Dialog(onDismissRequest = {
                    subPage = null
                    skills = vm.allSkills()
                }) {
                androidx.compose.material3.Surface(
                    Modifier.fillMaxWidth().fillMaxHeight(0.92f),
                    shape = RoundedCornerShape(14.dp), color = Paper,
                ) {
                    com.seltran.ui.screens.ConnectorStoreScreen(
                        onClose = { subPage = null }, embedded = true,
                    )
                }
            }
            "mcp" -> if (showMcpForm) {
                com.seltran.ui.screens.McpServerFormDialog(
                    context = ctx, initial = null,
                    onDismiss = { showMcpForm = false; subPage = null },
                    onSave = { n, u, hn, hv, av ->
                        com.seltran.net.McpManager.upsert(
                            ctx,
                            com.seltran.net.McpManager.Connector(
                                id = java.util.UUID.randomUUID().toString(),
                                name = n, url = u, headerName = hn, headerValue = hv, avatarPath = av,
                            ),
                        )
                        showMcpForm = false
                        subPage = null
                    },
                )
            }
        }
    }

}

/** 概览页的分类入口卡：标题 + 数量，右侧 ›。 */
@Composable
private fun PickerCategoryCard(
    title: String,
    detail: String,
    accent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (accent) AccentSoft else Paper2,
        modifier = Modifier.fillMaxWidth().pressable(onClick, scale = 0.985f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                color = if (accent) AccentInk else Ink,
            )
            Spacer(Modifier.weight(1f))
            Text(detail, fontSize = 11.sp, color = if (accent) AccentInk else Ink4)
            Spacer(Modifier.width(6.dp))
            Text("›", fontSize = 17.sp, color = Ink4)
        }
    }
}

/** 技能行：名称 + 一句说明 + 启停开关（启用即进 Skills Catalog，AI 可发现）。 */
@Composable
private fun SkillPickerRow(
    skill: com.seltran.data.skills.SeltranSkill,
    selected: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val s = skill
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) AccentSoft else Paper2,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    s.name.ifBlank { s.id }, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = if (selected) Ink else Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val d = s.descriptionZh.ifBlank { s.description }
                if (d.isNotBlank()) {
                    Text(
                        d, fontSize = 10.sp, color = Ink4, lineHeight = 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            com.seltran.ui.components.GlassSwitch(
                checked = selected,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun SourceRow(
    vm: ChatViewModel,
    s: com.seltran.net.ToolCatalog.SourceInfo,
    selected: MutableList<String>,
) {
    val on = s.id in selected && s.ready
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (on) AccentSoft else Paper2,
        border = androidx.compose.foundation.BorderStroke(if (on) 1.5.dp else 1.dp, if (on) Accent else Line),
        modifier = Modifier.fillMaxWidth().clickable {
            when {
                on -> { selected.remove(s.id); vm.setEnabledTools(selected.toList()) }
                s.ready -> { selected.add(s.id); vm.setEnabledTools(selected.toList()) }
                else -> vm.showToast("「" + s.name + "」还不可用：" + s.detail)
            }
        },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(32.dp).background(
                    if (on) AccentSoft else Paper2, RoundedCornerShape(9.dp)
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    s.name.firstOrNull()?.uppercase() ?: "?",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    color = if (on || s.ready) AccentInk else Ink4,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    s.name, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = if (s.ready) Ink else Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (s.ready) s.count.toString() + " 个工具 · " + s.detail.take(44) else s.detail.take(64),
                    fontSize = 10.sp,
                    color = if (s.ready) Ink4 else Err.copy(alpha = 0.85f),
                    maxLines = 2, lineHeight = 13.sp,
                )
            }
            Box(
                Modifier.size(20.dp).background(if (on) Accent else Color(0xFFE4E6E9), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (on) Text("✓", fontSize = 12.sp, color = OnAccent, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** 附件预览 chip：图片缩略图、视频/音频图标、文档名称。 */
@Composable
private fun AttachmentChip(a: com.seltran.data.Attachment, onRemove: () -> Unit) {
    Box {
        Surface(shape = RoundedCornerShape(10.dp), color = Paper3) {
            when (a.type) {
                "image" -> {
                    if (a.base64 != null) {
                        // 🔴 remember：ComposerBar 每次重组（每敲一个字/每流式 tick）不再重复
                        //    Base64+BitmapFactory 解码整图（主线程可达数 MB 位图分配）
                        val bmp = remember(a.base64) { com.seltran.data.AttachmentStore.decodeBase64Bitmap(a.base64).asImageBitmap() }
                        androidx.compose.foundation.Image(
                            bitmap = bmp,
                            contentDescription = a.name, modifier = Modifier.size(64.dp),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    } else Text("🖼", fontSize = 22.sp, modifier = Modifier.size(64.dp).padding(20.dp))
                }
                "video" -> Text("▶", fontSize = 24.sp, modifier = Modifier.size(64.dp).padding(18.dp))
                "audio" -> Text("♪", fontSize = 24.sp, modifier = Modifier.size(64.dp).padding(18.dp))
                else -> Column(Modifier.size(64.dp).padding(6.dp), verticalArrangement = Arrangement.Center) {
                    Text("📄", fontSize = 16.sp)
                    Text(a.name.take(8), fontSize = 9.sp, color = Ink2, maxLines = 2)
                }
            }
        }
        Surface(shape = androidx.compose.foundation.shape.CircleShape, color = Ink,
            modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(18.dp).clickable { onRemove() }
        ) { Text("×", color = Paper, fontSize = 11.sp, modifier = Modifier.padding(2.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    }
}

/**
 * 工作区选择（输入框 📁 打开）。
 * 工作区 = AI 文件工具（workspace: list/read/write/mkdir/delete）的根目录。
 * 默认在应用私有目录；也可选手机任意文件夹（SAF 长期授权，重启仍有效）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceSheet(
    context: android.content.Context,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    var tick by remember { mutableStateOf(0) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null && com.seltran.data.WorkspaceManager.onPicked(context, uri)) {
            tick++; onChanged()
        }
    }
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("工作区", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Spacer(Modifier.weight(1f))
                Text("完成", fontSize = 13.sp, color = AccentInk, modifier = Modifier.clickable { onDismiss() })
            }
            Text(
                "AI 产出的文件（报告/笔记/代码/截图）都写进这里；workspace 工具的 list / read / write / mkdir / delete 也以此目录为根。",
                fontSize = 12.sp, color = Ink3, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(14.dp))
            Surface(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Paper2,
                border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
            ) {
                Row(Modifier.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(42.dp).background(AccentSoft, RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Text("📁", fontSize = 18.sp) }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text("当前工作区", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(
                            remember(tick) { com.seltran.data.WorkspaceManager.displayName(context) },
                            fontSize = 12.sp, color = Ink3, maxLines = 2,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = { picker.launch(null) }, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                Text("选择手机文件夹…", fontSize = 14.sp)
            }
            TextButton(
                onClick = { com.seltran.data.WorkspaceManager.reset(context); tick++; onChanged() },
                modifier = Modifier.align(Alignment.End),
            ) { Text("恢复默认（应用内）", color = Ink3) }
        }
    }
}

/* ---------------- 图片工具 ---------------- */
/** 读取相册图片，缩放至最长边 ≤1024px 后压成 JPEG base64。 */
fun readImageAsBase64(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    val resolver = context.contentResolver
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        ?: return null
    val out = java.io.ByteArrayOutputStream()
    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
    bmp.recycle()
    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
}.getOrNull()

fun decodeBase64Bitmap(base64: String): android.graphics.Bitmap = runCatching {
    val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrDefault(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888))
