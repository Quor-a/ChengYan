@file:OptIn(ExperimentalMaterial3Api::class)

package com.chengyan.app.ui.screens

/*
 * 灵魂注入 —— UI 语义完整移植自 Quor-a/ZorvAI QuroSoulUi.kt：
 *   · SoulInjectionSheet：底部弹层，灵魂卡列表，点卡=激活并用它开新对话；
 *     每卡 编辑 / 删除；顶部 新建灵魂卡；底部「不使用灵魂」。
 *   · SoulEditDialog：全屏编辑（头像[图片上传] / 名称 / 一句话描述 / 角色设定 / 聊天设定）。
 *   · 头像未上传时退化为「名称首字」圆标（ZorvAI 同语义，表情头像已移除）。
 * 视觉为澄言原创暖纸×墨×陶土橙。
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
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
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
import com.chengyan.app.data.SoulCard
import com.chengyan.app.ui.theme.*
import com.chengyan.app.ui.components.GlassSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/* ==================== 灵魂注入主入口（底部弹层 · ZorvAI SoulInjectionSheet 同构） ==================== */

@Composable
fun SoulInjectionSheet(
    souls: List<SoulCard>,
    onDismiss: () -> Unit,
    onCreate: () -> Unit,
    onEdit: (SoulCard) -> Unit,
    onDelete: (SoulCard) -> Unit,
    onPick: (SoulCard?) -> Unit,   // 点卡=用该灵魂开新对话；null=不使用灵魂
    activeId: String = "",         // 当前激活的灵魂（卡片打 ✓，ZorvAI 同语义）
    onManageMemory: () -> Unit = {},   // 记忆库入口（ZorvAI onManageMemory）
    onManageTags: () -> Unit = {},     // 全局标签管理入口
) {
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("灵魂注入", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    Text("选一张灵魂卡开始新对话；卡片可在编辑中完善", fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 2.dp))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCreate) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("新建", fontSize = 13.sp, color = AccentInk)
                }
                TextButton(onClick = onManageMemory) {
                    Icon(Icons.Rounded.Memory, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("记忆库", fontSize = 13.sp, color = AccentInk)
                }
                TextButton(onClick = onManageTags) {
                    Icon(Icons.Rounded.Sell, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Text("标签", fontSize = 13.sp, color = AccentInk)
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 420.dp)) {
                items(souls, key = { it.id }) { s ->
                    SoulSmallCard(
                        soul = s,
                        isActive = s.id == activeId,
                        onClick = { onPick(s) },
                        onEdit = { onEdit(s) },
                        onDelete = { onDelete(s) },
                    )
                }
            }
            if (souls.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    Text("还没有灵魂卡\n点右上「新建灵魂卡」创造第一张", fontSize = 14.sp, color = Ink3,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 22.sp)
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

/** 灵魂卡小卡片（ZorvAI PersonaSmallCard 同构：点头像/标题=激活，右侧编辑/删除）。 */
@Composable
private fun SoulSmallCard(
    soul: SoulCard,
    isActive: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isActive) AccentSoft else Card,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, if (isActive) Accent.copy(alpha = 0.45f) else Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SoulAvatar(soul, 44)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(soul.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        soul.description.ifBlank { soul.roleSetting.take(40).ifBlank { "（未填写描述）" } },
                        fontSize = 12.sp, color = Ink3, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (isActive) {
                    Icon(Icons.Rounded.Check, "激活中", Modifier.size(18.dp), tint = Accent)
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Edit, "编辑", Modifier.size(16.dp), tint = Ink3)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(16.dp), tint = Ink3)
                }
            }
            // 标签 chips（ZorvAI 同语义：take(3) + "+N"）
            if (soul.tags.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    soul.tags.take(3).forEach { tag ->
                        AssistChip(
                            onClick = {},
                            label = { Text(tag, fontSize = 11.sp, color = Ink2) },
                            shape = RoundedCornerShape(8.dp),
                            colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xFFF2F3F5)),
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

/** 灵魂卡头像：图片 或 名称首字圆标（ZorvAI AvatarContent 语义）。 */
@Composable
fun SoulAvatar(soul: SoulCard, size: Int) {
    val bmp = remember(soul.avatarUri) {
        if (soul.avatarUri == "builtin") null
        else runCatching {
            android.graphics.BitmapFactory.decodeFile(soul.avatarUri)
        }.getOrNull()
    }
    if (soul.avatarUri == "builtin") {
        // 内置角色「小澄」：原创 vector 小猫头像
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(com.chengyan.app.R.drawable.ic_soul_default),
            contentDescription = "小澄",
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

/* ==================== 全屏编辑（ZorvAI PersonaEditDialog 同构） ==================== */

@Composable
fun SoulEditDialog(
    initial: SoulCard?,
    onSave: (SoulCard) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
    // 配套能力（ZorvAI PersonaEditDialog 同语义）：全局标签池 / 人格包导出导入
    tagRepo: com.chengyan.app.data.TagPoolRepository? = null,
    memRepo: com.chengyan.app.data.SoulMemoryRepository? = null,
    onManageTags: () -> Unit = {},
) {
    val isNew = initial == null
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var avatarUri by remember { mutableStateOf(initial?.avatarUri ?: "") }
    var description by remember { mutableStateOf(initial?.description ?: "") }
    var roleSetting by remember { mutableStateOf(initial?.roleSetting ?: "") }
    var chatSetting by remember { mutableStateOf(initial?.chatSetting ?: "") }
    // v1.9.39 人格维度：只靠「角色设定」一栏时模型容易退回通用助手腔，
    // 把性格 / 说话方式 / 关系 / 禁忌 / 开场白拆成独立字段后，人格一致性明显提升。
    var personality by remember { mutableStateOf(initial?.personality ?: "") }
    var speechStyle by remember { mutableStateOf(initial?.speechStyle ?: "") }
    var relationship by remember { mutableStateOf(initial?.relationship ?: "") }
    var boundaries by remember { mutableStateOf(initial?.boundaries ?: "") }
    var greeting by remember { mutableStateOf(initial?.greeting ?: "") }
    // v1.9.48 结构化灵魂（对照 ZorvAI RoleSoul）：可判据清单，每行一条
    var dutiesText by remember { mutableStateOf(initial?.duties?.joinToString("\n") ?: "") }
    var beliefsText by remember { mutableStateOf(initial?.beliefs?.joinToString("\n") ?: "") }
    var despisesText by remember { mutableStateOf(initial?.despises?.joinToString("\n") ?: "") }
    var standardsText by remember { mutableStateOf(initial?.standards?.joinToString("\n") ?: "") }
    var selectedTags by remember { mutableStateOf(initial?.tags ?: emptyList()) }
    var poolTags by remember { mutableStateOf<List<String>>(emptyList()) }
    // v1.9.48 分工（对照 ZorvAI RoleKind）：它是执行者 / 规划者 / 评审
    var roleKind by remember { mutableStateOf(initial?.roleKind ?: "GENERAL") }

    // ── v1.9.49 对照 ZorvAI PersonaEditDialog 补齐的「活着」的部分 ──
    // 上一版数据层加了这些字段但编辑器没有入口，等于用户永远改不到。
    var soulText by remember { mutableStateOf(initial?.soul ?: "") }
    var openItemsText by remember { mutableStateOf(initial?.openItems ?: "") }
    var incubationText by remember { mutableStateOf(initial?.incubation ?: "") }
    var memoryEnabled by remember { mutableStateOf(initial?.memoryEnabled ?: true) }
    var evolutionEnabled by remember { mutableStateOf(initial?.evolutionEnabled ?: true) }
    var evolutionHours by remember { mutableStateOf((initial?.evolutionMinIntervalHours ?: 8).toFloat()) }
    var evolutionTurns by remember { mutableStateOf((initial?.evolutionTurnsPerCheck ?: 10).toFloat()) }
    var proactiveMode by remember { mutableStateOf(initial?.proactiveMode ?: false) }
    var modelOverride by remember { mutableStateOf(initial?.defaultModelId ?: "") }
    var tempEnabled by remember { mutableStateOf(initial?.temperatureEnabled ?: false) }
    var tempValue by remember { mutableStateOf(initial?.temperature ?: 1.0f) }
    var topPEnabled by remember { mutableStateOf(initial?.topPEnabled ?: false) }
    var topPValue by remember { mutableStateOf(initial?.topP ?: 1.0f) }
    var reasoningLevel by remember { mutableStateOf(initial?.reasoningLevel ?: "") }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { poolTags = tagRepo?.loadAll().orEmpty() }
    fun reloadPool() { scope.launch { poolTags = tagRepo?.loadAll().orEmpty() } }

    // 人格包导出（分享 JSON）/ 导入（SAF 选 JSON 合并记忆）
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val card = initial ?: return@rememberLauncherForActivityResult
        val repo = memRepo ?: return@rememberLauncherForActivityResult
        uri?.let {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val text = buildPersonaPackageJson(card, repo)
                runCatching { ctx.contentResolver.openOutputStream(it)?.use { os -> os.write(text.toByteArray()) } }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val text = runCatching { ctx.contentResolver.openInputStream(it)?.use { s -> s.bufferedReader().readText() } }.getOrNull().orEmpty()
            if (text.isNotBlank()) {
                scope.launch {
                    val card = importPersonaPackage(text, memRepo ?: return@launch)
                    if (card != null) { selectedTags = card.tags; name = card.name; avatarUri = card.avatarUri
                        description = card.description; roleSetting = card.roleSetting; chatSetting = card.chatSetting
                        personality = card.personality; speechStyle = card.speechStyle; relationship = card.relationship
                        boundaries = card.boundaries; greeting = card.greeting
                        dutiesText = card.duties.joinToString("\n")
                        beliefsText = card.beliefs.joinToString("\n")
                        despisesText = card.despises.joinToString("\n")
                        standardsText = card.standards.joinToString("\n") }
                }
            }
        }
    }

    // 头像选择 → 复制进应用私有目录（ZorvAI copyAvatarToInternal 语义）
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val path = runCatching {
                    val dir = File(ctx.filesDir, "chengyan_avatars").apply { mkdirs() }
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
        com.chengyan.app.ui.theme.DialogWindowTheme()
        Surface(
            Modifier.fillMaxSize().background(Paper).frostGrain(1f),
            color = Color.Transparent,
        ) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Column {
                            Text(if (isNew) "新建灵魂卡" else "编辑灵魂卡", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
                            Text("角色设定与聊天设定将作为系统提示词注入", fontSize = 10.sp, color = Ink4)
                        }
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
                    // ── 头像 ──
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SoulAvatar(SoulCard(id = "x", name = name.ifBlank { "灵" }, avatarUri = avatarUri), 64)
                        Spacer(Modifier.width(16.dp))
                        OutlinedButton(
                            onClick = { imagePicker.launch("image/*") },
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2),
                        ) {
                            Icon(if (avatarUri.isBlank()) Icons.Rounded.Add else Icons.Rounded.Edit, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (avatarUri.isBlank()) "上传头像" else "更换头像", fontSize = 13.sp)
                        }
                    }
                    DividerLine()

                    SoulField("名称", name, { name = it }, placeholder = "例如：鲁迅", singleLine = true)
                    SoulField("一句话描述", description, { description = it }, placeholder = "卡片上显示的简介", singleLine = true)

                    DividerLine()
                    SoulField("角色设定", roleSetting, { roleSetting = it },
                        placeholder = "你将扮演……。说话风格、知识领域、立场与禁忌……", minLines = 5)
                    SoulField("聊天设定", chatSetting, { chatSetting = it },
                        placeholder = "输出格式、长度、结构等附加要求（可选）", minLines = 3)

                    DividerLine()
                    Text("人格细节（填了才立得住，留空则靠角色设定推断）", fontSize = 11.sp, color = Ink4)
                    SoulField("性格", personality, { personality = it },
                        placeholder = "如：热心但有分寸，怕耽误别人的事，不怕说不知道", minLines = 3)
                    SoulField("说话方式", speechStyle, { speechStyle = it },
                        placeholder = "句长、用词、口头禅。如：短句为主，口语，常说\"嗯\"\"好嘞\"，不写总结段", minLines = 3)
                    SoulField("与用户的关系", relationship, { relationship = it },
                        placeholder = "如：住在一起的老搭档，叫\"你\"，可以互怼但不哄人", minLines = 2)
                    SoulField("禁忌与边界", boundaries, { boundaries = it },
                        placeholder = "绝不做什么。如：不编造未查证事实、不擅自发消息、不过度夸赞", minLines = 3)
                    SoulField("开场白", greeting, { greeting = it },
                        placeholder = "新对话的第一句（可自然变体），如：我在，今天先干哪件？", singleLine = true)

                    // ── 结构化灵魂（对照 ZorvAI RoleSoul：可判据清单，不是空壳描述）──
                    DividerLine()
                    Text("结构化灵魂（ZorvAI 同构：给可判据清单，不写「你是个专业的 XX」空壳）", fontSize = 11.sp, color = Ink4)
                    SoulField("职责（每行一条）", dutiesText, { dutiesText = it },
                        placeholder = "必须承担的事。如：评审 UI 时给出具体 HEX 色值与间距", minLines = 3)
                    SoulField("信念（每行一条）", beliefsText, { beliefsText = it },
                        placeholder = "如何判断与取舍。如：可用性高于美观；宁可少做不凑数", minLines = 3)
                    SoulField("鄙视什么（每行一条）", despisesText, { despisesText = it },
                        placeholder = "出现即失败。如：用形容词搪塞「大气」「高级」「有质感」", minLines = 3)
                    SoulField("什么叫做好（每行一条）", standardsText, { standardsText = it },
                        placeholder = "可判据。如：主色 1 个 + 语义色 3 个 + 灰阶 5 级，全部给 HEX", minLines = 3)

                    // ── 标签：从全局标签池选择（ZorvAI 同语义）──
                    DividerLine()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("标签", fontSize = 12.sp, color = Ink4, modifier = Modifier.weight(1f))
                        TextButton(onClick = onManageTags, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("管理标签", fontSize = 12.sp, color = AccentInk)
                        }
                    }
                    if (poolTags.isEmpty()) {
                        Text("标签池是空的，点「管理标签」创建", fontSize = 12.sp, color = Ink4)
                    } else {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            poolTags.forEach { tag ->
                                val on = tag in selectedTags
                                AssistChip(
                                    onClick = { selectedTags = if (on) selectedTags - tag else selectedTags + tag },
                                    label = { Text(tag, fontSize = 12.sp, color = if (on) AccentInk else Ink2) },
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
                    }

                    // ── 分工（ZorvAI RoleKind）：它是执行者 / 规划者 / 评审 ──
                    DividerLine()
                    Text("分工", fontSize = 12.sp, color = Ink4)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        listOf(
                            "GENERAL" to "通用", "EXECUTOR" to "执行",
                            "PLANNER" to "规划", "REVIEWER" to "评审",
                        ).forEach { (v, label) ->
                            val on = roleKind == v
                            AssistChip(
                                onClick = { roleKind = v },
                                label = {
                                    Text(label, fontSize = 12.sp, color = if (on) AccentInk else Ink2)
                                },
                                shape = RoundedCornerShape(8.dp),
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = if (on) AccentSoft else Card,
                                ),
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }

                    // ══════════════════════════════════════════════════════════
                    // 人格画像 / 记忆与进化 / 模型采样
                    // 对照 ZorvAI PersonaEditDialog 的剩余一半：这些是人格卡「活着」的部分。
                    // 只有静态设定没有动态沉淀，人格永远停在第一天。
                    // ══════════════════════════════════════════════════════════
                    DividerLine()
                    com.chengyan.app.ui.components.ExpandableSection(
                        title = "人格画像（长期相处沉淀）",
                        subtitle = if (soulText.isBlank()) "还没沉淀：可手动写，或交给自动进化" else "已沉淀 ${soulText.length} 字",
                        trailing = if ((initial?.soulUpdatedAt ?: 0L) > 0L)
                            "更新于 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                                .format(java.util.Date(initial!!.soulUpdatedAt))
                        else "",
                        initiallyExpanded = soulText.isNotBlank(),
                    ) {
                        Text(
                            "这是「它已经长成了什么样」——和上面手写的角色设定不同，它是动态沉淀下来的" +
                                "说话习惯、默契约定、踩过的坑。自动进化会往这里写，你也可以直接编辑。",
                            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        SoulField("人格画像", soulText, { soulText = it },
                            placeholder = "如：\n· 说话越来越短，能用一句话说完不写两段\n· 上次把时间算错被你纠正过，现在时间类问题一律先调工具\n· 你不喜欢被夸，夸了会反感",
                            minLines = 6)
                        SoulField("待学清单（进化产出的作业，每行一条）", openItemsText, { openItemsText = it },
                            placeholder = "如：待学 :: 正则后行断言 :: 你不熟，遇到就绕开了", minLines = 3)
                        SoulField("孵化灵感（备忘，不进提示词）", incubationText, { incubationText = it },
                            placeholder = "想到什么先记这里，成熟了再提炼进人格画像", minLines = 2)
                    }

                    DividerLine()
                    com.chengyan.app.ui.components.ExpandableSection(
                        title = "记忆与自我进化",
                        subtitle = buildString {
                            if (memoryEnabled) append("记忆开") else append("记忆关")
                            append(" · ")
                            if (evolutionEnabled) {
                                append("进化 ")
                                val done = initial?.evolutionTurnCount ?: 0
                                append("$done/${evolutionTurns.toInt()} 轮")
                            } else append("进化关")
                            if (proactiveMode) append(" · 主动")
                        },
                        initiallyExpanded = false,
                    ) {
                        SoulSwitchRow(
                            "注入长期记忆",
                            "关掉后这个人格的系统提示词不带记忆段（记忆本身不会被删）",
                            memoryEnabled,
                        ) { memoryEnabled = it }
                        SoulSwitchRow(
                            "自动进化",
                            "对话攒够轮数就回头看一遍，把学到的东西写进人格画像",
                            evolutionEnabled,
                        ) { evolutionEnabled = it }
                        if (evolutionEnabled) {
                            // 进化进度：让用户看得见它在跑，而不是只能靠"感觉好像变了"。
                            val done = initial?.evolutionTurnCount ?: 0
                            val need = evolutionTurns.toInt().coerceAtLeast(2)
                            val pct = (done.toFloat() / need).coerceIn(0f, 1f)
                            Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("下一轮进化的进度", fontSize = 12.sp, color = Ink3, modifier = Modifier.weight(1f))
                                    Text("$done / $need 轮", fontSize = 12.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                                }
                                Spacer(Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { pct },
                                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                    color = Accent,
                                    trackColor = Paper2,
                                )
                                Text(
                                    when {
                                        done >= need -> "已达标，下次对话结束后会沉淀一次"
                                        else -> "还差 ${need - done} 轮；同时要满足最短间隔 ${evolutionHours.toInt()} 小时"
                                    },
                                    fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                            SoulStepper("最短间隔", "${evolutionHours.toInt()} 小时",
                                value = evolutionHours, range = 1f..72f, step = 1f,
                                hint = "距上次进化不到这个时长就不触发，防止频繁改写人格") { evolutionHours = it }
                            SoulStepper("攒够轮数", "${evolutionTurns.toInt()} 轮",
                                value = evolutionTurns, range = 4f..60f, step = 2f,
                                hint = "累计这么多轮对话后才检查一次") { evolutionTurns = it }
                        }
                        SoulSwitchRow(
                            "主动模式",
                            "允许被心跳/事件触发主动发消息（默认关，开了会更像真人但更吵）",
                            proactiveMode,
                        ) { proactiveMode = it }
                    }

                    DividerLine()
                    com.chengyan.app.ui.components.ExpandableSection(
                        title = "模型与采样覆盖",
                        subtitle = buildString {
                            append(if (modelOverride.isBlank()) "跟随全局模型" else modelOverride)
                            if (tempEnabled) append(" · T=${String.format(java.util.Locale.US, "%.2f", tempValue)}")
                            if (topPEnabled) append(" · topP=${String.format(java.util.Locale.US, "%.2f", topPValue)}")
                            if (reasoningLevel.isNotBlank()) append(" · 思考=${reasoningLevel}")
                        },
                        initiallyExpanded = false,
                    ) {
                        // ── 说明卡（旧版是一段裸文字，读起来像条款；给它一个容器和图标）──
                        Surface(
                            shape = RoundedCornerShape(10.dp), color = Paper3,
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line),
                        ) {
                            Row(Modifier.padding(10.dp)) {
                                Icon(
                                    Icons.Rounded.Tune, null, Modifier.size(14.dp), tint = Ink3,
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    "留空或关闭 = 跟随全局。只有这个角色需要不同脾气时才改：" +
                                        "评审类调低温度更稳，创作类调高更活。",
                                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))

                        // ── 绑定模型 ──
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("绑定模型", fontSize = 12.sp, color = Ink4, modifier = Modifier.weight(1f))
                            if (modelOverride.isBlank()) {
                                Text(
                                    "跟随全局", fontSize = 10.sp, color = Ink3,
                                    modifier = Modifier
                                        .background(Paper3, RoundedCornerShape(5.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        SoulField("", modelOverride, { modelOverride = it },
                            placeholder = "留空跟随全局。如 deepseek-chat / qwen-max", singleLine = true)

                        Spacer(Modifier.height(16.dp))
                        // ── 温度 ──
                        SoulSlidingParam(
                            title = "温度",
                            hint = "越低越稳、越高越发散。评审/执行类建议 0.2–0.5，创作类 0.8–1.1。",
                            enabled = tempEnabled,
                            value = tempValue,
                            range = 0f..2f,
                            steps = 19,
                            minLabel = "0 死板",
                            maxLabel = "2 发散",
                            context = ctx,
                            onEnabled = { tempEnabled = it },
                            onValue = { tempValue = it },
                        )

                        Spacer(Modifier.height(14.dp))
                        // ── topP ──
                        SoulSlidingParam(
                            title = "topP",
                            hint = "只从累计概率最高的一批词里采样。一般与温度二选一调整即可。",
                            enabled = topPEnabled,
                            value = topPValue,
                            range = 0.1f..1f,
                            steps = 8,
                            minLabel = "0.1 保守",
                            maxLabel = "1.0 全部",
                            context = ctx,
                            onEnabled = { topPEnabled = it },
                            onValue = { topPValue = it },
                        )

                        Spacer(Modifier.height(16.dp))
                        // ── 推理档位：分段控件（旧版是横向滚动 chips，最后一项常被切掉）──
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("推理档位", fontSize = 12.sp, color = Ink4, modifier = Modifier.weight(1f))
                            Text(
                                if (reasoningLevel.isBlank()) "跟随全局" else "已覆盖",
                                fontSize = 10.sp, color = if (reasoningLevel.isBlank()) Ink3 else AccentInk,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp), color = Paper3,
                            border = androidx.compose.foundation.BorderStroke(0.4.dp, Line),
                        ) {
                            Row(Modifier.padding(3.dp).fillMaxWidth()) {
                                // 五档（v1.9.51）：旧版只有 低/中/高，缺「关」——
                                // 而「中」在旧链路里被折成 default 后其实什么都没发。
                                // 「自动」与「跟随全局」语义等价，这里只保留后者，省一格宽度。
                                listOf(
                                    "" to "全局", "off" to "关",
                                    "low" to "低", "medium" to "中", "high" to "高",
                                ).forEach { (v, label) ->
                                        val on = reasoningLevel == v
                                        Surface(
                                            shape = RoundedCornerShape(7.dp),
                                            color = if (on) Card else Color.Transparent,
                                            border = if (on) {
                                                androidx.compose.foundation.BorderStroke(0.4.dp, Line)
                                            } else null,
                                            modifier = Modifier.weight(1f).height(28.dp)
                                                .clickable { reasoningLevel = v },
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    label, fontSize = 12.sp,
                                                    color = if (on) AccentInk else Ink3,
                                                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                                                )
                                            }
                                        }
                                    }
                            }
                        }
                    }

                    // ── 人格包：导出/导入（JSON，含记忆）──
                    DividerLine()
                    Text("人格包（JSON）", fontSize = 12.sp, color = Ink4)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedButton(
                            onClick = { exportLauncher.launch("chengyan_persona_${name.ifBlank { "soul" }}.json") },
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
                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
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
                                    personality = personality.trim(),
                                    speechStyle = speechStyle.trim(),
                                    relationship = relationship.trim(),
                                    boundaries = boundaries.trim(),
                                    greeting = greeting.trim(),
                                    duties = dutiesText.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                                    beliefs = beliefsText.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                                    despises = despisesText.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                                    standards = standardsText.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                                    roleKind = roleKind,
                                    tags = selectedTags,
                                    // ── 动态沉淀 / 进化 / 模型覆盖 ──
                                    soul = soulText.trim(),
                                    openItems = openItemsText.trim(),
                                    incubation = incubationText.trim(),
                                    memoryEnabled = memoryEnabled,
                                    evolutionEnabled = evolutionEnabled,
                                    evolutionMinIntervalHours = evolutionHours.toInt().coerceIn(1, 168),
                                    evolutionTurnsPerCheck = evolutionTurns.toInt().coerceIn(2, 200),
                                    proactiveMode = proactiveMode,
                                    defaultModelId = modelOverride.trim(),
                                    temperatureEnabled = tempEnabled,
                                    temperature = tempValue,
                                    topPEnabled = topPEnabled,
                                    topP = topPValue,
                                    reasoningLevel = reasoningLevel,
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

/** 开关行：标题 + 说明 + 右侧 Switch（ZorvAI 人格编辑里的开关同款排版）。 */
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
