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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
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
import androidx.compose.ui.platform.LocalClipboardManager
import kotlinx.coroutines.launch
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.Conversation
import com.seltran.data.Message
import com.seltran.data.SUGGESTIONS
import com.seltran.ui.ChatViewModel
import com.seltran.ui.components.MessageBubble
import com.seltran.ui.components.SeltranMark
import com.seltran.ui.components.hapticTick
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.focus.onFocusChanged

private val dayFmt = SimpleDateFormat("M月d日", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit, onOpenPrefs: () -> Unit = {}, onOpenTerminal: () -> Unit = {}, onOpenSeltranShell: () -> Unit = {}) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed, confirmStateChange = { true })
    val scope = rememberCoroutineScope()
    val openDrawer = { scope.launch { drawerState.open() } }
    val closeDrawer = { scope.launch { drawerState.close() } }
    val clipboard = LocalClipboardManager.current
        var confirmClear by remember { mutableStateOf(false) }
    var phoneDialog by remember { mutableStateOf(false) }
    var showAppSettings by remember { mutableStateOf(false) }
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
    var tagManageOpen by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    // 🔴 上游 同款结构：ModalNavigationDrawer 包在 Scaffold **外面**——
    // 抽屉全屏高、遮罩盖住顶栏；放 Scaffold 内部会被顶栏裁剪（已踩坑）。
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = Color(0xE814161A),
                drawerTonalElevation = 0.dp,
                drawerShape = RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp),
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
            ) {
                ConversationDrawer(
                    conversations = vm.conversations,
                    currentId = vm.current?.id,
                    activeSoulName = vm.souls.firstOrNull { it.id == vm.activeSoulId }?.name,
                    onPick = { vm.pick(it); closeDrawer() },
                    onDelete = { vm.deleteConversation(it) },
                    onNew = { vm.newConversation(); closeDrawer() },
                    onSoul = { soulSheetOpen = true },
                    onDeleteAll = { vm.deleteAllConversations() },
                    onClose = { closeDrawer() },
                    onOpenSettings = { closeDrawer(); showAppSettings = true },
                )
            }
        }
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
                },
                navigationIcon = {
                    IconButton(onClick = { hapticTick(context); openDrawer() }) {
                        Icon(Icons.Rounded.Menu, "对话列表", tint = Ink2)
                    }
                },
                actions = {
                    // 模型名已在标题副行显示，右侧胶囊删除（重复信息只会让顶栏更乱）；点 ⋮ 可进模型配置
                    // 次级操作收进「更多」菜单：顶栏只留一个入口
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, "更多", tint = Ink2)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("导出分享", fontSize = 14.sp) },
                                enabled = vm.current?.messages?.isNotEmpty() == true,
                                onClick = {
                                    menuOpen = false
                                    vm.exportCurrent()?.let { md ->
                                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                            type = "text/markdown"
                                            putExtra(android.content.Intent.EXTRA_TEXT, md)
                                            putExtra(android.content.Intent.EXTRA_TITLE, vm.current?.title ?: "对话")
                                        }
                                        context.startActivity(android.content.Intent.createChooser(intent, "分享对话"))
                                    }
                                },
                                leadingIcon = { Icon(Icons.Rounded.Share, null, Modifier.size(17.dp), tint = Ink3) },
                            )
                            DropdownMenuItem(
                                text = { Text("重命名", fontSize = 14.sp) },
                                enabled = vm.current != null,
                                onClick = { menuOpen = false; renameText = vm.current?.title ?: ""; renaming = true },
                                leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(17.dp), tint = Ink3) },
                            )
                            DropdownMenuItem(
                                text = { Text("清空当前对话", fontSize = 14.sp) },
                                enabled = vm.current?.messages?.isNotEmpty() == true,
                                onClick = { menuOpen = false; confirmClear = true },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(17.dp), tint = Ink3) },
                            )
                            DropdownMenuItem(
                                text = { Text("灵魂注入", fontSize = 14.sp) },
                                onClick = { menuOpen = false; soulSheetOpen = true },
                                leadingIcon = { Text("✦", fontSize = 15.sp, color = AccentInk) },
                            )
                            DropdownMenuItem(
                                text = { Text("终端", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenTerminal() },
                                leadingIcon = { Text("⌨", fontSize = 13.sp, color = Ink3) },
                            )
                            DropdownMenuItem(
                                // 与「终端」并列但语义不同：终端是 Alpine 文件环境，
                                // SeltranShell 是进程内直调系统接口。图标用 ⚙ 区分。
                                text = { Text("SeltranShell", fontSize = 14.sp) },
                                onClick = { menuOpen = false; onOpenSeltranShell() },
                                leadingIcon = { Text("⚙", fontSize = 13.sp, color = Ink3) },
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 顶端同理：第一行消息从雾里升起，而不是被顶栏切掉 —— 上下两头都对上"朦胧"。
            Box(Modifier.weight(1f)) {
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
            // 🔴 「朦胧」唯一真正的来源就在这里。
            //    之前每一版都只在调色值，但**所有边界都是硬边**：消息列表被一个硬断点
            //    切断，紧接着一块硬边圆角输入条 —— 无论灰调得多准，眼睛看到的都是
            //    "几张不透明的板子拼在一起"，也就是用户说的"没有朦胧透明玻璃感"。
            //    加一条 30dp 的竖直渐隐（透明 → 本体灰），最后一行消息会**逐渐消失**
            //    在雾里，而不是撞在一条线上。这一条比调二十个色值都管用。
            Box(
                Modifier.fillMaxWidth().height(30.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Paper,
                        )
                    )
            )
            ComposerBar(vm)
        }
    }
    }

    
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

    // ask_user：AI 提问弹窗（回答作为工具结果回传，任务继续）
    val askReq by com.seltran.data.AskUserBridge.pending.collectAsState()
    askReq?.let { req ->
        var askText by remember(req.id) { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { com.seltran.data.AskUserBridge.skip() },
            confirmButton = {
                TextButton(onClick = {
                    com.seltran.data.AskUserBridge.submit(askText.trim().ifBlank { "（用户未填写）" })
                }) { Text("回答", color = AccentInk) }
            },
            dismissButton = { TextButton(onClick = { com.seltran.data.AskUserBridge.skip() }) { Text("跳过", color = Ink3) } },
            title = { Text("AI 想问你", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(req.question, fontSize = 14.sp, color = Ink, lineHeight = 21.sp)
                    if (req.choices.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        req.choices.forEach { c ->
                            androidx.compose.material3.OutlinedButton(
                                onClick = { com.seltran.data.AskUserBridge.submit(c) },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            ) { Text(c, fontSize = 13.sp, color = AccentInk) }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    BasicTextField(
                        value = askText,
                        onValueChange = { askText = it },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth().background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).padding(10.dp)) {
                                if (askText.isBlank()) Text("输入你的回答…", fontSize = 13.sp, color = Ink4)
                                inner()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
        )
    }

    // 设置主页：侧边栏「设置」进入（模型/对话/压缩/连接器/MCP/系统能力）
    if (showAppSettings) {
        AppSettingsSheet(
            context = context,
            vm = vm,
            config = vm.config,
            onClose = { showAppSettings = false },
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
            onManageMemory = { soulSheetOpen = false; memoryOpen = true },
            onManageTags = { soulSheetOpen = false; tagManageOpen = true },
            onDelete = { vm.deleteSoul(it.id) },
            onPick = { card -> soulSheetOpen = false; vm.startWithSoul(card) },
        )
    }
    if (soulEditOpen) {
        SoulEditDialog(
            initial = soulEditing,
            tagRepo = vm.tagRepo,
            memRepo = vm.memRepo,
            onManageTags = { soulEditOpen = false; tagManageOpen = true },
            onSave = { vm.saveSoul(it) },
            onDelete = if (!soulEditIsNew) {
                { soulEditOpen = false; soulEditing?.let { vm.deleteSoul(it.id) } }
            } else null,
            onDismiss = { soulEditOpen = false },
        )
    }
    if (memoryOpen) {
        val activeSoulId = soulEditing?.id
            ?: vm.current?.soulId?.takeIf { it.isNotBlank() }
            ?: com.seltran.data.SoulRepository.BUILTIN_ID
        MemoryDialog(
            personaId = activeSoulId,
            repo = vm.memRepo,
            onDismiss = { memoryOpen = false; vm.reloadMemories() },
        )
    }
    if (tagManageOpen) {
        TagManageScreen(
            repo = vm.tagRepo,
            onDismiss = { tagManageOpen = false },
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
}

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
    conversations: List<Conversation>,
    currentId: Long?,
    activeSoulName: String? = null,
    onPick: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onNew: () -> Unit,
    onSoul: () -> Unit,
    onDeleteAll: () -> Unit,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    // 交互结构完整移植 上游 HistoryDrawer：标题行(对话+清空全部+关闭) →
    // 一行两芯片(新对话+灵魂注入) → 搜索框 → 分组标题+会话行(两行文本, 右侧时间+每行删除) → 确认框
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteId by remember { mutableStateOf<Long?>(null) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxHeight().width(300.dp).background(Paper)
            .border(0.4.dp, Color.White.copy(alpha = 0.045f), RoundedCornerShape(0.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("对话", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { showDeleteAllConfirm = true }, Modifier.size(36.dp)) {
                Icon(Icons.Filled.Delete, "清空全部", Modifier.size(20.dp), tint = Err)
            }
            IconButton(onClick = onClose, Modifier.size(36.dp)) {
                Icon(Icons.Filled.Close, "关闭", Modifier.size(20.dp), tint = Ink)
            }
        }
        // 统计条：对话数 + 当前灵魂，一眼看到侧栏状态
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("共 ${conversations.size} 条对话", fontSize = 11.sp, color = Ink4)
            Spacer(Modifier.weight(1f))
            if (activeSoulName != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = AccentSoft) {
                    Text("灵魂 · $activeSoulName", fontSize = 10.sp, color = AccentInk,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
        }
        Column(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(AccentSoft)
                        .pressable(onNew).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(18.dp), tint = Accent)
                    Spacer(Modifier.width(10.dp))
                    Text("新对话", fontSize = 14.sp, color = AccentInk, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .background(Paper2).pressable(onSoul).padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(15.dp), tint = Ink2)
                    Spacer(Modifier.width(8.dp))
                    Text("灵魂注入", fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索对话标题", fontSize = 13.sp) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        // 🔴 LazyColumn：旧 Column+verticalScroll 无复用，会话多时全部 item 一次性组合
        val filtered = remember(conversations, searchQuery) {
            conversations.distinctBy { it.id }.sortedByDescending { it.updated }
                .filter { searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true) }
        }
        androidx.compose.foundation.lazy.LazyColumn(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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
                    Text(relTime(c.updated), fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(start = 8.dp))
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

        // 左下角设置图标（小图标入口，非长条）
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 14.dp)) {
            IconButton(onClick = onOpenSettings, Modifier.size(40.dp)) {
                Icon(Icons.Rounded.Settings, "设置", Modifier.size(22.dp), tint = Ink2)
            }
        }
    }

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
        Box(modifier) { WelcomeView(vm.config, vm::send, Modifier.fillMaxSize()) }
        return
    }
    Box(modifier) {
        LazyColumn(state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp, start = 14.dp, end = 14.dp),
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
                    // 上游 showActions 门控：只在最后一条 AI 消息且本轮已结束时平铺操作行
                    showActions = i == lastAiIdx && !vm.streaming,
                    onCopy = { clipboard.setText(AnnotatedString(shown.content)); vm.showToast("已复制到剪贴板") },
                    onQuote = { vm.quoteReply(shown) },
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


@Composable
private fun WelcomeView(config: com.seltran.data.ModelConfig, onSend: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        // 与桌面图标、启动页同一套标记（Sela 猫脸 + 纸感浅底）
        SeltranMark(64.dp)
        Spacer(Modifier.height(18.dp))
        Text("SELTRAN", fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = 4.sp, color = Ink)
        if (!config.configured) {
            Text(
                "先在右上角「设置」中填入接口地址与密钥",
                style = MaterialTheme.typography.bodySmall, color = Ink3,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
        SUGGESTIONS.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                row.forEach { s ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .frost(GlassLevel.Standard, 10.dp, baseAlpha = 0.05f)
                            .glassPress(onClick = { onSend(s.prefix) })
                    ) {
                        Row(Modifier.padding(12.dp)) {
                            Column {
                                Text(s.title, style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                Text(s.desc, style = MaterialTheme.typography.labelSmall, color = Ink3)
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ---------------- 输入区 ---------------- */
@Composable
private fun ComposerBar(vm: ChatViewModel) {
    var text by remember { mutableStateOf("") }
    var composerFocused by remember { mutableStateOf(false) }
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
    if (showWorkspace) {
        WorkspaceSheet(context, onDismiss = { showWorkspace = false }, onChanged = { wsTick++ })
    }
    if (showContextSheet) {
        ContextWindowSheet(vm, context, onDismiss = { showContextSheet = false })
    }

    fun doSend() {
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
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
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
                    .clip(RoundedCornerShape(12.dp))
                    .frost(GlassLevel.Standard, 12.dp)
                    .then(
                        if (rim > 0.001f) Modifier.border(
                            0.5.dp, Ink.copy(alpha = rim), RoundedCornerShape(12.dp),
                        ) else Modifier
                    )
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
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
                    BasicTextField(
                        value = text, onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 26.dp, max = 150.dp)
                            .onFocusChanged { composerFocused = it.isFocused },
                        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { doSend() }),
                        maxLines = 6,
                        decorationBox = { inner ->
                            if (text.isEmpty()) Text("写下你想说的话…", color = Ink3, style = MaterialTheme.typography.bodyMedium)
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
                        // 带文字时约 325dp；360dp 宽机型减外层内距后可用约 332dp → 刚好。
                        // 低于 330dp（窄屏 / 大字体）就退成纯图标，绝不让发送键再被裁。
                        val compact = maxWidth < 330.dp
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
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
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text("图片", fontSize = 13.sp) },
                                        onClick = {
                                            showAttachMenu = false
                                            pickImage.launch(androidx.activity.result.PickVisualMediaRequest(
                                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        },
                                    )
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text("视频", fontSize = 13.sp) },
                                        onClick = { showAttachMenu = false; pickVideo.launch("video/*") },
                                    )
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text("文件", fontSize = 13.sp) },
                                        onClick = { showAttachMenu = false; pickFile.launch("*/*") },
                                    )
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
                                    Modifier.padding(horizontal = 8.dp).fillMaxHeight(),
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
                            Spacer(Modifier.weight(1f))
                            // ── 发送 / 停止：36dp 圆形填充，底栏唯一的视觉主行动 ──
                            // 尺寸固定不参与压缩，窄屏由上面的 compact 让位给它。
                            if (vm.streaming) {
                                Surface(
                                    shape = CircleShape, color = Paper3,
                                    modifier = Modifier.size(36.dp).pressable({ vm.stop() }, context),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.Stop, "停止", tint = Ink,
                                            modifier = Modifier.size(18.dp))
                                    }
                                }
                            } else {
                                val canSend = text.isNotBlank() || pending.isNotEmpty()
                                // 颜色**渐变**而不是跳变：输入第一个字时按钮从灰底变成墨底，
                                // 硬切会被读成"重绘了一下"，渐变才是"它活了"。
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
                                    modifier = Modifier.size(36.dp)
                                        .pressable({ doSend() }, context, enabled = canSend),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.Send, "发送",
                                            tint = sendFg,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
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

            Crossfade(targetState = cat, label = "pickerLevel") { level ->
                if (level == null) {
                    // ── 概览：三张分类卡，不铺条目 ──
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
