@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

/**
 * 灵魂注入 —— UI 语义完整移植自 开源上游 SeltranSoulUi.kt：
 *   · SoulInjectionSheet：底部弹层，灵魂卡列表，点卡=激活并用它开新对话；
 *     每卡 编辑 / 删除；顶部 新建灵魂卡；底部「不使用灵魂」。
 *   · SoulEditDialog：全屏编辑（头像[图片上传] / 名称 / 一句话描述 / 角色设定 / 聊天设定）。
 *   · 头像未上传时退化为「名称首字」圆标（上游 同语义，表情头像已移除）。
 * 视觉为Seltran原创暖纸×墨×陶土橙。
 */

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.data.SoulCard
import com.seltran.ui.theme.*
import com.seltran.ui.components.GlassSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/* ==================== 灵魂注入主入口（底部弹层 · 上游 SoulInjectionSheet 同构） ==================== */

@Composable
fun SoulInjectionSheet(
    souls: List<SoulCard>,
    onDismiss: () -> Unit,
    onCreate: () -> Unit,
    onEdit: (SoulCard) -> Unit,
    onDelete: (SoulCard) -> Unit,
    onPick: (SoulCard?) -> Unit,   // 点卡=用该灵魂开新对话；null=不使用灵魂
    activeId: String = "", // 当前激活的灵魂（卡片打 ✓，同语义）
    onManageMemory: () -> Unit = {}, // 记忆库入口
    // ── 孵化──
    heartbeatEnabled: Boolean = true,
    onHeartbeat: (Boolean) -> Unit = {},
    incubatingIds: Set<String> = emptySet(),
    onIncubate: (SoulCard) -> Unit = {},
    /** 主动发言设置入口（频率 / 静默时段 / 每日上限 / 立刻试一句）。 */
    onProactiveSettings: () -> Unit = {},
) {
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("灵魂注入", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    // qk_02450
                    Text("选择一张灵魂卡，AI 将以它的身份与你交流", fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 2.dp))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCreate) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("新建", fontSize = 13.sp, color = AccentInk)
                }
                // 标签管理不比 多开一个入口：它在灵魂卡编辑里（「管理标签」）
                // 弹层顶部只留 那两个（新建 / 记忆库），否则标题行被三个按钮挤成一团。
                TextButton(onClick = onManageMemory) {
                    Icon(Icons.Rounded.Memory, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("记忆库", fontSize = 13.sp, color = AccentInk)
                }
            }

            // ── 心跳孵化总开关 ──
            // 结构SoulInjectionSheet：❤ 图标 + 「心跳孵化（后台自动孵化每张灵魂卡）」
            // + 右侧「开 / 关」文字 + Switch（单行，不再折成两行说明）。
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Favorite, null, Modifier.size(15.dp),
                    tint = if (heartbeatEnabled) Accent else Ink4,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "心跳孵化（后台自动孵化每张灵魂卡）",
                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                    color = if (heartbeatEnabled) AccentInk else Ink2,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (heartbeatEnabled) "开" else "关",
                    fontSize = 12.sp,
                    color = if (heartbeatEnabled) AccentInk else Ink4,
                )
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = heartbeatEnabled,
                    onCheckedChange = onHeartbeat,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = OnAccent,
                        checkedTrackColor = Accent,
                        uncheckedThumbColor = Ink4,
                        uncheckedTrackColor = Paper3,
                        uncheckedBorderColor = Line2,
                    ),
                )
            }

            // ── 主动发言入口 ──
            // 每张卡的「主动发言」开关只决定「这张卡许不许说话」，
            // 说什么频率、几点不许说、一天最多几句是全局策略，收在这个入口里。
            // 🔴 这个入口必须显眼：开关在编辑器里，藏起来用户会以为功能没做。
            val proactiveCtx = androidx.compose.ui.platform.LocalContext.current
            // 弹层每次打开才重新算一次状态：设置页关掉再进来，数字就是新的。
            val proactiveStatus = remember { com.seltran.data.Proactive.statusText(proactiveCtx) }
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onProactiveSettings() }
                    .padding(top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.ChatBubbleOutline,
                    null, Modifier.size(15.dp), tint = AccentInk,
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("主动发言", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = AccentInk)
                    Text(proactiveStatus, fontSize = 10.5.sp, color = Ink4)
                }
                Text("设置", fontSize = 12.sp, color = AccentInk)
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = AccentInk)
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 420.dp)) {
                items(souls, key = { it.id }) { s ->
                    SoulSmallCard(
                        soul = s,
                        isActive = s.id == activeId,
                        incubating = s.id in incubatingIds,
                        onClick = { onPick(s) },
                        onEdit = { onEdit(s) },
                        onDelete = { onDelete(s) },
                        onIncubate = { onIncubate(s) },
                    )
                }
            }
            if (souls.isEmpty()) {
                // qk_02453 / qk_02454
                Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("还没有灵魂卡", fontSize = 14.sp, color = Ink3)
                        Text("点击「新建」创建第一张灵魂卡", fontSize = 12.sp, color = Ink4,
                            modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "不使用灵魂（无系统提示词）",
                fontSize = 13.sp, color = Ink3, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .clickable { onPick(null) }.padding(vertical = 14.dp),
            )
        }
    }
}

/** 灵魂卡小卡片（上游 PersonaSmallCard 同构：点头像/标题=激活，右侧编辑/删除/孵化）。 */
@Composable
private fun SoulSmallCard(
    soul: SoulCard,
    isActive: Boolean,
    incubating: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onIncubate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isActive) AccentSoft else Card,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, if (isActive) Accent.copy(alpha = 0.45f) else Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SoulAvatar(soul, 36)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        soul.name.ifBlank { "未命名" },
                        fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        soul.description.ifBlank { "暂无描述" },
                        fontSize = 11.sp, color = Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                // ── 右侧四个操作，顺序：✓激活 → 编辑 → 删除 → ❤孵化 ──
                if (isActive) {
                    Icon(Icons.Rounded.Check, "激活中", Modifier.size(18.dp), tint = Accent)
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Edit, "编辑", Modifier.size(16.dp), tint = Ink3)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(16.dp), tint = Err)
                }
                IconButton(onClick = onIncubate, enabled = !incubating, modifier = Modifier.size(28.dp)) {
                    if (incubating) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Accent)
                    } else {
                        Icon(Icons.Rounded.Favorite, "AI孵化", Modifier.size(16.dp), tint = Accent)
                    }
                }
            }

            // ── 每卡独立孵化状态（孵化中… / 最近孵化 N分钟前 / N小时前 / 未孵化）──
            val status = when {
                incubating -> "孵化中…"
                soul.lastIncubatedAt > 0 -> {
                    val mins = (System.currentTimeMillis() - soul.lastIncubatedAt) / 60000
                    if (mins < 60) "最近孵化 ${mins}分钟前" else "最近孵化 ${mins / 60}小时前"
                }
                else -> "未孵化"
            }
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Favorite, null, Modifier.size(13.dp),
                    tint = when {
                        incubating -> Accent
                        soul.lastIncubatedAt > 0 -> Accent.copy(alpha = 0.6f)
                        else -> Ink4
                    },
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    status, fontSize = 11.sp,
                    color = if (incubating) AccentInk else Ink3,
                )
            }

            // 标签 chips
            if (soul.tags.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    soul.tags.take(3).forEach { tag ->
                        SuggestionChip(
                            onClick = {},
                            label = { Text(tag, fontSize = 11.sp, color = Ink2) },
                            shape = RoundedCornerShape(8.dp),
                            colors = SuggestionChipDefaults.suggestionChipColors(
                                containerColor = Color.Transparent,
                                labelColor = Ink2,
                            ),
                            border = SuggestionChipDefaults.suggestionChipBorder(
                                enabled = true,
                                borderColor = Line2,
                                borderWidth = 0.6.dp,
                            ),
                            modifier = Modifier.height(26.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (soul.tags.size > 3) Text("+${soul.tags.size - 3}", fontSize = 11.sp, color = Ink3)
                }
            }
        }
    }
}

/** 灵魂卡头像：图片 或 名称首字圆标（上游 AvatarContent 语义）。 */
@Composable
fun SoulAvatar(soul: SoulCard, size: Int) {
    val bmp = remember(soul.avatarUri) {
        if (soul.avatarUri == "builtin") null
        else runCatching {
            android.graphics.BitmapFactory.decodeFile(soul.avatarUri)
        }.getOrNull()
    }
    if (soul.avatarUri == "builtin") {
        // 内置角色「Sela」：原创 vector 小猫头像
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(com.seltran.R.drawable.ic_soul_default),
            contentDescription = "Sela",
            modifier = Modifier.size(size.dp).clip(CircleShape),
            contentScale = ContentScale.Crop,
        )
    } else if (bmp != null) {
        androidx.compose.foundation.Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "头像",
            modifier = Modifier.size(size.dp).clip(CircleShape),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            Modifier.size(size.dp).clip(CircleShape)
                .background(AccentSoft)
                .border(0.4.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.045f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(soul.name.take(1).ifBlank { "灵" }, fontSize = (size * 0.42).sp, color = AccentInk, fontFamily = FontFamily.Serif)
        }
    }
}

/* ==================== 全屏编辑（上游 PersonaEditDialog 同构） ==================== */

@Composable
fun SoulEditDialog(
    initial: SoulCard?,
    onSave: (SoulCard) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
    // 配套能力（上游 PersonaEditDialog 同语义）：全局标签池 / 人格包导出导入
    tagRepo: com.seltran.data.TagPoolRepository? = null,
    memRepo: com.seltran.data.SoulMemoryRepository? = null,
    // 孵化
    distillBusy: Boolean = false,
    distillDraft: com.seltran.data.IncubateDraft? = null,
    distillError: String? = null,
    onDistill: (name: String, description: String, tags: List<String>) -> Unit = { _, _, _ -> },
    onClearDistill: () -> Unit = {},
    // 标签池被改动（改名 / 删除 / 新增）→ 通知外层刷新缓存，否则提示词里还是旧 hint
    onTagsChanged: () -> Unit = {},
) {
    val isNew = initial == null
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var avatarUri by remember { mutableStateOf(initial?.avatarUri ?: "") }
    var description by remember { mutableStateOf(initial?.description ?: "") }
    var roleSetting by remember { mutableStateOf(initial?.roleSetting ?: "") }
    var chatSetting by remember { mutableStateOf(initial?.chatSetting ?: "") }
    // 语音设定：不进系统提示词，是给语音通道的一句话定位。
    var voiceSetting by remember { mutableStateOf(initial?.voiceSetting ?: "") }
    var selectedTags by remember { mutableStateOf(initial?.tags ?: emptyList()) }
    // 🔴 池里存的是**结构化标签**（名字 + 描述 + 提示内容 + JSON），
    //    原来只取名字，标签的「该怎么说话」永远进不了提示词。
    var poolTags by remember { mutableStateOf<List<com.seltran.data.SoulTag>>(emptyList()) }
    var showTagManager by remember { mutableStateOf(false) }
    // 🔴 2026-12-06：灵魂注入没有「性格 / 说话方式 / 关系 / 禁忌 / 开场白」这五栏
    //    也没有「绑定模型 / 温度 / TopP / 推理档位 / 工具白名单」这些拨杆 ——
    // 那些是本仓自己长出来的，已按用户裁定全部删除。
    //    数据类里的老字段保留（老卡不丢、加载不炸），但本页不再读也不再写。

    // ── 动态沉淀 / 进化 + 主设置两段 ──
    var soulText by remember { mutableStateOf(initial?.soul ?: "") }
    var openItemsText by remember { mutableStateOf(initial?.openItems ?: "") }
    var showSoulViewer by remember { mutableStateOf(false) }
    var memoryEnabled by remember { mutableStateOf(initial?.memoryEnabled ?: true) }
    var evolutionEnabled by remember { mutableStateOf(initial?.evolutionEnabled ?: true) }
    var proactiveMode by remember { mutableStateOf(initial?.proactiveMode ?: false) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { poolTags = tagRepo?.loadTags().orEmpty() }
    fun reloadPool() { scope.launch { poolTags = tagRepo?.loadTags().orEmpty() } }

    // 孵化产出回填：
    // 只要模型给了东西就填进对应的框，用户看过再保存 —— 绝不直接落库。
    // 孵化器仍会产出「开场白」，但本页已无该字段（用户裁定不要），这里直接丢弃。
    LaunchedEffect(distillDraft) {
        val d = distillDraft ?: return@LaunchedEffect
        if (d.roleSetting.isNotBlank()) roleSetting = d.roleSetting
        if (d.chatSetting.isNotBlank()) chatSetting = d.chatSetting
        if (d.voiceSetting.isNotBlank()) voiceSetting = d.voiceSetting
        onClearDistill()
    }

    // 人格包导出（.bot.zip：QuroBotPackage）/ 导入（SAF 选 zip 合并记忆）
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val card = initial ?: return@rememberLauncherForActivityResult
        val repo = memRepo ?: return@rememberLauncherForActivityResult
        uri?.let {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val bytes = buildPersonaPackageZip(card, repo)
                runCatching { ctx.contentResolver.openOutputStream(it)?.use { os -> os.write(bytes) } }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val bytes = runCatching { ctx.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull()
            if (bytes != null) {
                scope.launch {
                    val card = importPersonaPackage(bytes, memRepo ?: return@launch)
                    if (card != null) { selectedTags = card.tags; name = card.name; avatarUri = card.avatarUri
                        description = card.description; roleSetting = card.roleSetting; chatSetting = card.chatSetting
                        voiceSetting = card.voiceSetting; soulText = card.soul }
                }
            }
        }
    }

    // 头像选择 → 复制进应用私有目录（上游 copyAvatarToInternal 语义）
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val path = runCatching {
                    val dir = File(ctx.filesDir, "seltran_avatars").apply { mkdirs() }
                    val dst = File(dir, "soul_${System.currentTimeMillis()}.jpg")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        dst.outputStream().use { out -> input.copyTo(out) }
                    }
                    dst.absolutePath
                }.getOrNull()
                if (path != null) avatarUri = path
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // 🔴 全屏覆盖层必须自己铺一块**不透明**的磨砂底。
        //    之前这里是 Surface(color = Color.Transparent) —— 整页完全透明，
        //    底下的聊天内容从头到尾透上来：标题压在消息上、卡片之间漏出正文。
        //    用户看到的就是"很多东西都是透明"。磨砂感来自颗粒，不来自"看得见后面"。
        com.seltran.ui.theme.DialogWindowTheme()
        Surface(
            Modifier.fillMaxSize().background(Paper).frostGrain(1f),
            color = Color.Transparent,
        ) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        // 新建时标题「灵魂注入」，编辑时「灵魂编辑」，无副标题
                        Text(
                            if (isNew) "灵魂注入" else "灵魂编辑",
                            fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2) }
                    },
                    actions = {
                        if (!isNew && onDelete != null) {
                            IconButton(onClick = onDelete) {
                                Icon(Icons.Rounded.DeleteOutline, "删除", tint = Err)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // ── 头像──
                    Text("头像", fontSize = 12.sp, color = Ink4)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SoulAvatar(SoulCard(id = "x", name = name.ifBlank { "灵" }, avatarUri = avatarUri), 64)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(
                                if (avatarUri.isNotBlank()) "图片头像" else "未设置头像（将显示名称首字母）",
                                fontSize = 11.sp,
                                color = if (avatarUri.isNotBlank()) AccentInk else Ink4,
                            )
                            OutlinedButton(
                                onClick = { imagePicker.launch("image/*") },
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2),
                                modifier = Modifier.padding(top = 4.dp),
                            ) {
                                Icon(if (avatarUri.isBlank()) Icons.Rounded.Add else Icons.Rounded.Edit, null, Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (avatarUri.isBlank()) "上传图片" else "更换 / 裁剪图片", fontSize = 13.sp)
                            }
                        }
                    }
                    DividerLine()

                    SoulField("灵魂卡名称", name, { name = it }, placeholder = "例如：鲁迅", singleLine = true)
                    SoulField("描述", description, { description = it }, placeholder = "卡片上显示的简介", minLines = 2)

                    DividerLine()
                    SoulField("角色设定（系统提示词核心）", roleSetting, { roleSetting = it },
                        placeholder = "你将扮演……。说话风格、知识领域、立场与禁忌……", minLines = 4)
                    SoulField("聊天设定", chatSetting, { chatSetting = it },
                        placeholder = "输出格式、长度、结构等附加要求（可选）", minLines = 2)
                    SoulField("语音设定（自然语言，可选）", voiceSetting, { voiceSetting = it },
                        placeholder = "如：清亮女声，语速偏快，句尾略上扬", singleLine = true)

                    // ── AI 孵化──
                    // 它不替你保存：结果只回填到上面的框，你看过再点保存。
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { onDistill(name.trim(), description.trim(), selectedTags) },
                            enabled = !distillBusy && (name.isNotBlank() || description.isNotBlank() || selectedTags.isNotEmpty()),
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentInk),
                        ) {
                            if (distillBusy) {
                                CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.6.dp, color = Accent)
                                Spacer(Modifier.width(6.dp))
                                Text("孵化中…", fontSize = 13.sp)
                            } else {
                                Icon(Icons.Rounded.Favorite, null, Modifier.size(14.dp), tint = Accent)
                                Spacer(Modifier.width(6.dp))
                                Text("AI 孵化", fontSize = 13.sp)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                distillError != null -> distillError!!
                                name.isBlank() && description.isBlank() -> "先填名称或描述"
                                else -> "已回填，看过再保存"
                            },
                            fontSize = 10.5.sp,
                            color = if (distillError != null) Err else Ink4,
                            lineHeight = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // 🔴 2026-12-06 用户裁定：灵魂注入没有「性格 / 说话方式 / 关系 /
                    // 禁忌 / 开场白」这几栏，是我自己拆出来的 —— 一律移除，字段集。
                    //    数据字段保留（老卡不丢），但编辑器不再暴露，提示词也不再注入。

                    // ── 标签：从全局标签池选择──
                    DividerLine()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("标签", fontSize = 12.sp, color = Ink4)
                            Text(
                                "标签的「提示内容」会作为语气约束进系统提示词",
                                fontSize = 10.5.sp, color = Ink4, lineHeight = 14.sp,
                            )
                        }
                        TextButton(onClick = { showTagManager = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("管理标签", fontSize = 12.sp, color = AccentInk)
                        }
                    }
                    if (poolTags.isEmpty()) {
                        Text("标签池是空的，点「管理标签」创建", fontSize = 12.sp, color = Ink4)
                    } else {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            poolTags.forEach { tag ->
                                val on = tag.name in selectedTags
                                AssistChip(
                                    onClick = {
                                        selectedTags = if (on) selectedTags - tag.name else selectedTags + tag.name
                                    },
                                    label = { Text(tag.name, fontSize = 12.sp, color = if (on) AccentInk else Ink2) },
                                    shape = RoundedCornerShape(8.dp),
                                    colors = AssistChipDefaults.assistChipColors(
                                        containerColor = if (on) AccentSoft else Card,
                                    ),
                                    leadingIcon = if (on) {
                                        { Icon(Icons.Rounded.Check, null, Modifier.size(13.dp), tint = Accent) }
                                    } else null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                            }
                        }
                        // 已选标签的提示内容直接摊开：用户看得见「这句话会怎么影响它说话」
                        val hintLines = selectedTags.mapNotNull { n ->
                            poolTags.firstOrNull { it.name == n }?.hint?.takeIf { it.isNotBlank() }?.let { "$n：$it" }
                        }
                        if (hintLines.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            hintLines.forEach { line ->
                                Text(line, fontSize = 10.5.sp, color = Ink3, lineHeight = 15.sp)
                            }
                        }
                    }

                    // ══════════════════════════════════════════════════════════
                    // 人格画像 / 记忆与进化 / 模型采样
                    // 对照 上游 PersonaEditDialog 的剩余一半：这些是人格卡「活着」的部分。
                    // 只有静态设定没有动态沉淀，人格永远停在第一天。
                    // ══════════════════════════════════════════════════════════
                    // ══════════════════════════════════════════════════════════
                    // 人格画像（Soul）/ 主设置 —— PersonaEditDialog：
                    //   · 画像 = 摘要行 + 「查看完整 Soul」进全屏编辑（不再在主表单里摊三个输入框）
                    //   · 待学清单 = 只读「📚 学习计划」卡片（进化产物，不是手填项）
                    //   · 主设置 = 自动进化 / 记忆 / 主动模式 三开关，平铺可见（原先折叠了两层）
                    // 删掉的（用户 2026-12-06 裁定不要）：进化进度条 / 最短间隔 / 攒够轮数 /
                    // 模型与采样覆盖（绑定模型 + 温度 + TopP + 推理档位）/ 工具白名单。
                    // ══════════════════════════════════════════════════════════
                    DividerLine()
                    // qk_04742「人格内核（Soul）」
                    Text("人格内核（Soul）", fontSize = 12.sp, color = Ink4)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (soulText.isNotBlank()) "已沉淀人格画像，点击查看完整内容"
                                else "尚未形成 Soul，开启自动进化与它长期互动，看看吧",
                                fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                            )
                            if ((initial?.soulUpdatedAt ?: 0L) > 0L && soulText.isNotBlank()) {
                                Text(
                                    "最近沉淀：" + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                                        .format(java.util.Date(initial!!.soulUpdatedAt)),
                                    fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                        TextButton(
                            onClick = { showSoulViewer = true },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Icon(Icons.Rounded.Favorite, null, Modifier.size(14.dp), tint = Accent)
                            Spacer(Modifier.width(4.dp))
                            Text("查看完整 Soul", fontSize = 12.sp, color = AccentInk)
                        }
                    }
                    if (openItemsText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AccentSoft.copy(alpha = 0.55f),
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("📚 学习计划（自我进化产出，下次进化自动检查完成情况）", fontSize = 11.sp, color = Ink2)
                                openItemsText.lines().filter { it.isNotBlank() }.forEach { item ->
                                    Text(item, fontSize = 11.sp, color = Ink3, lineHeight = 16.sp)
                                }
                            }
                        }
                    }

                    DividerLine()
                    Text("主设置", fontSize = 12.sp, color = Ink4)
                    SoulSwitchRow(
                        "自动进化",
                        "对话若干轮后自动总结沉淀，长成本人格独有的人格画像",
                        evolutionEnabled,
                    ) { evolutionEnabled = it }
                    SoulSwitchRow(
                        "记忆",
                        "关闭后本人格的系统提示词不携带记忆库条目",
                        memoryEnabled,
                    ) { memoryEnabled = it }
                    // qk_04752「主动发言」
                    // 🔴 这个开关以前是纯装饰：值存进了卡里，但全仓没有一行代码读它。
                    //    现在它真的会把人格接进主动发言链路（Proactive），
                    //    频率/静默时段/每日上限在上方弹层的「主动发言 › 设置」里调。
                    SoulSwitchRow(
                        "主动发言",
                        "没人说话时允许本人格主动找你（频率与静默时段见弹层顶部「主动发言」）",
                        proactiveMode,
                    ) { proactiveMode = it }


                    // ── 人格包：导出/导入（.bot.zip，含记忆）──
                    DividerLine()
                    Text("人格包（Seltran + 灵魂名称）", fontSize = 12.sp, color = Ink4)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedButton(
                            // 文件名 = Seltran + 灵魂名称（用户裁定），后缀保留 .zip 供系统识别
                            onClick = { exportLauncher.launch("Seltran+${name.ifBlank { "灵魂" }}.bot.zip") },
                            enabled = !isNew && memRepo != null,
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2),
                        ) {
                            Icon(Icons.Rounded.FileDownload, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("导出人格包", fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                            enabled = memRepo != null,
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2),
                        ) {
                            Icon(Icons.Rounded.FileUpload, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("导入人格包", fontSize = 13.sp)
                        }
                    }
                    // ── 分享──
                    // 与「导出人格包」的分工：导出是给自己存档（含记忆），分享是给人（只带卡）。
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            // qk_04762 / qk_04763
                            Text("分享人格", fontSize = 13.sp, color = Ink2)
                            Text(
                                "导出完整配置 JSON（含 Soul），对方导入即可恢复",
                                fontSize = 10.5.sp, color = Ink4, lineHeight = 14.sp,
                            )
                        }
                        TextButton(
                            enabled = !isNew,
                            onClick = {
                                val shareJson = buildShareJson(
                                    (initial ?: return@TextButton).copy(
                                        roleSetting = roleSetting.trim(),
                                        chatSetting = chatSetting.trim(),
                                        voiceSetting = voiceSetting.trim(),
                                        soul = soulText.trim(),
                                        tags = selectedTags,
                                    ),
                                )
                                runCatching {
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_TITLE, "${name.ifBlank { "soul" }}.json")
                                        putExtra(android.content.Intent.EXTRA_TEXT, shareJson)
                                    }
                                    ctx.startActivity(
                                        android.content.Intent.createChooser(send, "分享人格卡"),
                                    )
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("分享", fontSize = 12.sp, color = AccentInk) }
                    }

                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Accent)
                            .clickable {
                                val now = System.currentTimeMillis()
                                val soulId = initial?.id ?: java.util.UUID.randomUUID().toString()
                                // 🔴 必须用 copy 而不是新建 SoulCard：
                                //    v1.9.49 给数据层加了 soul / openItems / incubation /
                                //    模型覆盖 / 进化参数等字段，但保存时若新建对象，
                                //    这些没在本对话框渲染的字段会被全部清空 —— 用户编辑一次
                                //    人格画像就没了。copy 只覆盖本次真正编辑的字段。
                                val base = initial ?: SoulCard(
                                    id = soulId,
                                    name = name.trim().ifBlank { "未命名灵魂" },
                                    createdAt = now,
                                )
                                onSave(base.copy(
                                    id = soulId,
                                    name = name.trim().ifBlank { "未命名灵魂" },
                                    avatarUri = avatarUri,
                                    description = description.trim(),
                                    roleSetting = roleSetting.trim(),
                                    chatSetting = chatSetting.trim(),
                                    voiceSetting = voiceSetting.trim(),
                                    tags = selectedTags,
                                    // ── 动态沉淀 / 进化开关（本页可编辑的三项）──
                                    // 🔴 其余字段（采样覆盖 / 推理档位 / 工具白名单 / 模型绑定）
                                    //    用户 2026-12-06 裁定「不要」，编辑器不再给入口；
                                    //    这里也**不写**它们 —— copy 会原样保留老卡上的值，
                                    //    不会因为一次保存被清空。
                                    soul = soulText.trim(),
                                    memoryEnabled = memoryEnabled,
                                    evolutionEnabled = evolutionEnabled,
                                    proactiveMode = proactiveMode,
                                    updatedAt = now,
                                ))
                                onDismiss()
                            }
                            .padding(14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("保存灵魂卡", fontSize = 15.sp, color = OnAccent, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }

    // ── 人格内核（Soul）全屏编辑器──
    // 🔴 之前这里是「按钮点了没反应」：showSoulViewer 被置 true 却没有任何 Dialog 消费它，
    //    用户点「查看完整 Soul」完全无反馈 —— 这就是「人格内核不可用」的真因。
    //    现在补上全屏可编辑层：改完点「完成」回到主表单，再点「保存灵魂卡」落盘。
    if (showSoulViewer) {
        com.seltran.ui.theme.DialogWindowTheme()
        Dialog(onDismissRequest = { showSoulViewer = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize().background(Paper).frostGrain(1f), color = Color.Transparent) {
                Column(Modifier.fillMaxSize()) {
                    TopAppBar(
                        title = { Text("人格内核（Soul）", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold) },
                        navigationIcon = {
                            IconButton(onClick = { showSoulViewer = false }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    )
                    OutlinedTextField(
                        value = soulText,
                        onValueChange = { soulText = it },
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
                        placeholder = { Text("尚未形成 Soul。开启自动进化或与它长期互动，人格画像会逐步沉淀", color = Ink4) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Ink, unfocusedTextColor = Ink,
                            focusedContainerColor = Card, unfocusedContainerColor = Card,
                            focusedBorderColor = Accent, unfocusedBorderColor = Line,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Text(
                        "修改后点「完成」回到主表单，再点「保存灵魂卡」落盘；Soul 是自动进化沉淀 + 手动编辑的长期人格画像",
                        fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showSoulViewer = false }) { Text("取消", color = Ink2) }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { showSoulViewer = false }) {
                            Text("完成", fontSize = 13.sp, color = OnAccent)
                        }
                    }
                }
            }
        }
    }

    // ── 标签管理（编辑对话框里直接叠一层 TagManageScreen
    //    勾选即加入本卡）──
    // 🔴 旧实现是「关掉编辑器 → 跳去标签页 → 回来时编辑状态全丢」——
    //    用户辛苦填的设定被扔掉，只为了加一个标签。
    if (showTagManager && tagRepo != null) {
        TagManageScreen(
            repo = tagRepo,
            onDismiss = { showTagManager = false },
            selectedNames = selectedTags,
            onToggleSelect = { n ->
                selectedTags = if (n in selectedTags) selectedTags - n else selectedTags + n
            },
            onPoolChanged = { reloadPool(); onTagsChanged() },
        )
    }

    // 用户裁定「工具白名单不要」：入口与弹窗已移除（2026-12-06）。
    // 数据层的 enabledToolCategories 仅保留兼容老卡，编辑器不再读写，运行时不再过滤。
}

@Composable
private fun DividerLine() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
}

/**
 * 采样参数行：标题 + 当前值 + 右侧开关，下面跟一条带两端刻度的滑块。
 *
 * 旧版是「开关 → 一行孤零零的值文字 → 裸 Slider」三件套平铺，
 * 开关与滑块的从属关系看不出来，值也离滑块很远。现在收进一张卡：
 * 关闭时整块淡化并禁用滑块（明确「跟随全局」），当前值显示在标题右侧。
 */
@Composable
private fun SoulSlidingParam(
    title: String,
    hint: String,
    enabled: Boolean,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    minLabel: String,
    maxLabel: String,
    context: android.content.Context,
    onEnabled: (Boolean) -> Unit,
    onValue: (Float) -> Unit,
) {
    val dim = if (enabled) 1f else 0.42f
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (enabled) Card else Paper3,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, if (enabled) Line2 else Line),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(title, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (enabled) String.format(java.util.Locale.US, "%.2f", value) else "跟随全局",
                    fontSize = 11.sp,
                    color = if (enabled) AccentInk else Ink4,
                    fontWeight = FontWeight.Medium,
                    modifier = if (enabled) {
                        Modifier
                            .background(AccentSoft, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    } else Modifier,
                )
                Spacer(Modifier.weight(1f))
                GlassSwitch(checked = enabled, onCheckedChange = onEnabled)
            }
            // 滑块：关闭时禁用（disabled 态 M3 自带灰化，配合整卡的 dim 已足够明确）
            Box(Modifier.fillMaxWidth().alpha(dim)) {
                Slider(
                    value = value, onValueChange = onValue,
                    valueRange = range, steps = steps, enabled = enabled,
                    colors = SliderDefaults.colors(
                        thumbColor = Accent,
                        activeTrackColor = Accent,
                        inactiveTrackColor = Paper2,
                        disabledThumbColor = Ink4,
                        disabledActiveTrackColor = Ink4,
                        disabledInactiveTrackColor = Paper2,
                    ),
                )
            }
            Row(Modifier.fillMaxWidth()) {
                Text(minLabel, fontSize = 9.sp, color = Ink4)
                Spacer(Modifier.weight(1f))
                Text(maxLabel, fontSize = 9.sp, color = Ink4)
            }
            Spacer(Modifier.height(4.dp))
            Text(hint, fontSize = 10.sp, color = Ink4, lineHeight = 14.sp)
        }
    }
}

/** 开关行：标题 + 说明 + 右侧 Switch（上游 人格编辑里的开关同款排版）。 */
@Composable
private fun SoulSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, color = Ink)
            if (hint.isNotBlank()) {
                Text(hint, fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 1.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        GlassSwitch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * 步进条：用 Slider 承担取值，右侧显示当前值。
 * 关卡数与步长按 [range] / [step] 反推，保证每个停靠点都是 step 的整数倍。
 */
@Composable
private fun SoulStepper(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    hint: String,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.sp, color = Ink3, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 12.sp, color = AccentInk, fontWeight = FontWeight.Medium)
        }
        val steps = (((range.endInclusive - range.start) / step).toInt() - 1).coerceAtLeast(0)
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
        Text(hint, fontSize = 11.sp, color = Ink4, lineHeight = 15.sp)
    }
}

/** 下划线字段（与设置页同款编辑排版）。 */
@Composable
private fun SoulField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean = false,
    minLines: Int = 1,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(bottom = 4.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onValue,
            modifier = Modifier.fillMaxWidth(),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, color = Ink, lineHeight = 22.sp),
            singleLine = singleLine,
            minLines = minLines,
            decorationBox = { inner ->
                Column {
                    if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = Ink4, lineHeight = 22.sp)
                    inner()
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                }
            },
        )
    }
}
