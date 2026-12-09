package com.seltran.ui.screens

/*
 * 灵魂注入配套界面 —— 语义移植自 开源上游 SeltranSoulUi.kt：
 *   · MemoryDialog：全屏记忆库（搜索 / 增删改 / 导出导入 JSON）
 *   · MemoryEditDialog：记忆条目编辑（标题 / 内容 / 分组 / 标签）
 *   · TagManageScreen：全屏全局标签管理（创建 / 重命名 / 删除）
 *   · PersonaPackageExport / Import：灵魂卡人格包（JSON，含卡与记忆）分享与导入
 * 视觉为Seltran原创暖纸×墨×陶土橙。
 */

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.data.SoulCard
import com.seltran.data.SoulMemory
import com.seltran.data.SoulMemoryRepository
import com.seltran.data.SoulTag
import com.seltran.data.TagPoolRepository
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.OnAccent
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.frostGrain
import kotlinx.coroutines.launch
import com.seltran.ui.theme.GlassAlertDialog

/* ==================== 记忆库（全屏） ==================== */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryDialog(
    personaId: String,
    repo: SoulMemoryRepository,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<SoulMemory>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<SoulMemory?>(null) }
    var showAdd by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { entries = repo.loadAll() }
    fun reload() { scope.launch { entries = repo.loadAll() } }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            scope.launch {
                runCatching { ctx.contentResolver.openOutputStream(it)?.use { os -> os.write(repo.exportJson().toByteArray()) } }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            val text = runCatching { ctx.contentResolver.openInputStream(it)?.use { s -> s.bufferedReader().readText() } }.getOrNull().orEmpty()
            if (text.isNotBlank()) scope.launch { repo.mergeImport(text); entries = repo.loadAll() }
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
                        Column {
                            Text("SELTRAN · MEMORY", fontSize = 11.sp, color = Ink4, letterSpacing = 0.5.sp)
                            Text("记忆库", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                        }
                    },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2) } },
                    actions = {
                        IconButton(onClick = { exportLauncher.launch("seltran_memory_export.json") }) { Icon(Icons.Rounded.FileDownload, "导出", tint = Ink2) }
                        IconButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) }) { Icon(Icons.Rounded.FileUpload, "导入", tint = Ink2) }
                        IconButton(onClick = { showAdd = true }) { Icon(Icons.Rounded.Add, "新增", tint = Ink2) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
                OutlinedTextField(
                    query, { query = it },
                    placeholder = { Text("搜索记忆", fontSize = 13.sp, color = Ink4) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = Ink4) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = Ink),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entries.isEmpty()) {
                        item {
                            Text("还没有记忆条目\n点右上角 + 添加这条灵魂卡需要记住的事",
                                fontSize = 13.sp, color = Ink4, modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                    val shown = if (query.isBlank()) entries else entries.filter {
                        it.title.contains(query, true) || it.content.contains(query, true)
                    }
                    items(shown, key = { it.id }) { e ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = Paper3),
                            modifier = Modifier.fillMaxWidth().clickable { editing = e },
                        ) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    if (e.title.isNotBlank()) Text(e.title, fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
                                    Text(e.content, fontSize = 13.sp, color = Ink2)
                                    val meta = buildList {
                                        if (e.group.isNotBlank()) add("分组：" + e.group)
                                        if (e.tags.isNotEmpty()) add(e.tags.joinToString(","))
                                    }
                                    if (meta.isNotEmpty()) Text(meta.joinToString(" · "), fontSize = 11.sp, color = Ink4)
                                }
                                IconButton(onClick = { scope.launch { repo.delete(e.id) }; reload() }) {
                                    Icon(Icons.Rounded.Delete, "删除", tint = Accent)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showAdd) {
        MemoryEditDialog(
            initial = SoulMemory(id = java.util.UUID.randomUUID().toString(), personaId = personaId, updatedAt = System.currentTimeMillis()),
            onDismiss = { showAdd = false },
            onConfirm = { entry -> scope.launch { repo.add(entry) }; reload(); showAdd = false },
        )
    }
    editing?.let { e ->
        MemoryEditDialog(
            initial = e,
            onDismiss = { editing = null },
            onConfirm = { entry -> scope.launch { repo.update(entry) }; reload(); editing = null },
        )
    }
}

/** 记忆条目编辑（新增 / 修改通用）：标题、内容、分组、标签。 */
@Composable
fun MemoryEditDialog(
    initial: SoulMemory,
    onDismiss: () -> Unit,
    onConfirm: (SoulMemory) -> Unit,
) {
    var title by remember { mutableStateOf(initial.title) }
    var content by remember { mutableStateOf(initial.content) }
    var group by remember { mutableStateOf(initial.group) }
    var tags by remember { mutableStateOf(initial.tags.joinToString(",")) }

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记忆条目", fontSize = 17.sp) },
        text = {
            Column {
                listOf("标题（可选）" to title, "内容" to content, "分组（可选）" to group, "标签（逗号分隔）" to tags).forEach { (label, value) ->
                    Text(label, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(top = 8.dp, bottom = 3.dp))
                    OutlinedTextField(
                        value = value,
                        onValueChange = {
                            when (label) {
                                "标题（可选）" -> title = it
                                "内容" -> content = it
                                "分组（可选）" -> group = it
                                else -> tags = it
                            }
                        },
                        singleLine = label != "内容",
                        textStyle = TextStyle(fontSize = 14.sp, color = Ink),
                        modifier = Modifier.fillMaxWidth().heightIn(min = if (label == "内容") 80.dp else 0.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (content.isNotBlank()) {
                    onConfirm(initial.copy(
                        title = title.trim(), content = content.trim(), group = group.trim(),
                        tags = tags.split(",").map { it.trim() }.filter { it.isNotBlank() },
                        updatedAt = System.currentTimeMillis(),
                    ))
                }
            }) { Text("保存", color = Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Ink2) } },
    )
}

/* ==================== 全局标签管理（全屏 · 结构化标签） ==================== */

/**
 * 标签管理（对照旧版 `TagManageScreen`）。
 *
 * 与旧版的区别是**标签不再是裸字符串**：每条含名称 / 描述 / 提示内容 / JSON 四段。
 * 其中「提示内容（hint）」会作为语气约束进系统提示词 —— 这是标签真正的用处，
 * 只存名字的话，「毒舌」到底多毒，模型只能猜。
 *
 * @param selectedNames 当前编辑的灵魂卡已选的标签名（右上角打勾态）。
 * @param onToggleSelect 点勾选/加号时回调，直接把标签加入正在编辑的卡。
 * @param onPoolChanged 标签池被改动后通知调用方刷新（编辑器的 chips 要跟着变）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagManageScreen(
    repo: TagPoolRepository,
    onDismiss: () -> Unit,
    selectedNames: List<String> = emptyList(),
    onToggleSelect: (String) -> Unit = {},
    onPoolChanged: () -> Unit = {},
) {
    var tags by remember { mutableStateOf<List<SoulTag>>(emptyList()) }
    var showCreate by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun reload() { scope.launch { tags = repo.loadTags() } }
    LaunchedEffect(Unit) { reload() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        com.seltran.ui.theme.DialogWindowTheme()
        Surface(
            Modifier.fillMaxSize().background(Paper).frostGrain(1f),
            color = Color.Transparent,
        ) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Column {
                            Text("SELTRAN · TAGS", fontSize = 11.sp, color = Ink4, letterSpacing = 0.5.sp)
                            Text("标签管理", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                        }
                    },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2) } },
                    actions = {
                        IconButton(onClick = { showCreate = true }) { Icon(Icons.Rounded.Add, "新建标签", tint = Accent) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
                Text(
                    "标签不只是名字：「提示内容」会作为语气约束进系统提示词，" +
                        "「JSON 配置」会作为附加行为配置一起注入。",
                    fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                LazyColumn(
                    Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (tags.isEmpty()) item {
                        Text("标签池是空的\n创建标签后可在灵魂卡编辑里选用",
                            fontSize = 13.sp, color = Ink4, modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    items(tags, key = { it.name }) { t ->
                        TagManageCard(
                            tag = t,
                            selected = t.name in selectedNames,
                            onToggleSelect = onToggleSelect,
                            onChanged = { updated ->
                                scope.launch {
                                    // 改名要把卡上的引用一起换掉，否则那张卡的标签会指向不存在的名字
                                    if (updated.name != t.name) {
                                        repo.rename(t.name, updated.name)
                                        if (t.name in selectedNames) {
                                            onToggleSelect(t.name)      // 先移除旧名
                                            onToggleSelect(updated.name) // 再加入新名
                                        }
                                        repo.upsert(updated)
                                    } else {
                                        repo.upsert(updated)
                                    }
                                    reload(); onPoolChanged()
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    repo.remove(t.name)
                                    if (t.name in selectedNames) onToggleSelect(t.name)
                                    reload(); onPoolChanged()
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showCreate) {
        TagEditDialog(
            initial = null,
            onSave = { tag -> scope.launch { repo.upsert(tag); reload(); onPoolChanged() }; showCreate = false },
            onDismiss = { showCreate = false },
        )
    }
}

/** 单个标签卡片：点名字展开编辑（四段全在卡里），右侧勾选加入当前灵魂卡 / 删除。 */
@Composable
private fun TagManageCard(
    tag: SoulTag,
    selected: Boolean,
    onToggleSelect: (String) -> Unit,
    onChanged: (SoulTag) -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Paper3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistChip(
                    onClick = { expanded = !expanded },
                    label = { Text(tag.name, fontSize = 13.sp, color = Ink) },
                    shape = RoundedCornerShape(8.dp),
                    colors = AssistChipDefaults.assistChipColors(containerColor = AccentSoft),
                    trailingIcon = {
                        Text(if (expanded) "收起" else "编辑", fontSize = 10.5.sp, color = Ink3,
                            modifier = Modifier.padding(end = 4.dp))
                    },
                )
                if (tag.description.isNotBlank()) {
                    Text(
                        tag.description, fontSize = 11.sp, color = Ink4,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp).weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                IconButton(onClick = { onToggleSelect(tag.name) }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (selected) Icons.Rounded.Check else Icons.Rounded.Add,
                        if (selected) "已加入当前灵魂卡" else "加入当前灵魂卡",
                        Modifier.size(18.dp),
                        tint = if (selected) Accent else Ink3,
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Delete, "删除", Modifier.size(18.dp), tint = Err)
                }
            }
            if (tag.hint.isNotBlank()) {
                Text("提示：${tag.hint}", fontSize = 10.5.sp, color = Ink3, lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
            if (expanded) {
                TagEditFields(tag = tag, onSave = onChanged)
            }
        }
    }
}

/** 标签编辑字段（名称 / 描述 / 提示内容 / JSON），卡片展开与新建对话框共用。 */
@Composable
private fun TagEditFields(tag: SoulTag, onSave: (SoulTag) -> Unit) {
    var name by remember(tag) { mutableStateOf(tag.name) }
    var desc by remember(tag) { mutableStateOf(tag.description) }
    var hint by remember(tag) { mutableStateOf(tag.hint) }
    var json by remember(tag) { mutableStateOf(tag.json) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 10.dp)) {
        SoulTagField("名称", name, { name = it }, "如：毒舌", singleLine = true)
        SoulTagField("描述（给人看，不进提示词）", desc, { desc = it }, "如：嘴上不客气但对事不对人", singleLine = true)
        SoulTagField("提示内容（进系统提示词，约束语气）", hint, { hint = it },
            "如：说话直给不绕弯，可以吐槽但不人身攻击", minLines = 2)
        SoulTagField("JSON 配置（进提示词，高级用法）", json, { json = it },
            "如：{\"tone\":\"playful\"}  留空即可", minLines = 2)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = {
                    val n = name.trim()
                    if (n.isNotEmpty()) onSave(SoulTag(n, desc.trim(), hint.trim(), json.trim()))
                },
                enabled = name.isNotBlank(),
            ) { Text("保存标签", color = Accent) }
        }
    }
}

/** 新建标签对话框。 */
@Composable
private fun TagEditDialog(
    initial: SoulTag?,
    onSave: (SoulTag) -> Unit,
    onDismiss: () -> Unit,
) {
    val base = initial ?: SoulTag("")
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color.Transparent) {
            Box(Modifier.background(Paper).frostGrain(1f)) {
                Column(
                    Modifier.widthIn(max = 420.dp).heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState()).padding(20.dp),
                ) {
                    Text(if (initial == null) "新建标签" else "编辑标签", fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = Ink)
                    TagEditFields(tag = base, onSave = onSave)
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                        Text("取消", color = Ink2)
                    }
                }
            }
        }
    }
}

/** 标签字段（与灵魂编辑器同款下划线排版，但独立命名避免跨文件私有冲突）。 */
@Composable
private fun SoulTagField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean = false,
    minLines: Int = 1,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(bottom = 3.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            placeholder = { Text(placeholder, fontSize = 12.5.sp, color = Ink4) },
            singleLine = singleLine,
            minLines = minLines,
            textStyle = TextStyle(fontSize = 13.5.sp, color = Ink),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Accent.copy(alpha = 0.5f),
                unfocusedBorderColor = Line,
                focusedContainerColor = Paper3,
                unfocusedContainerColor = Paper3,
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/* ==================== 人格包（.bot.zip） ==================== */

/**
 * 导出人格包为 .bot.zip 字节流 —— 与旧版同构，四个文件：
 * - bot.json   : 卡元数据（name/description/chat_setting/voice_setting/tags/memory_enabled/evolution_enabled）
 * - prompt.md  : 角色设定（roleSetting）
 * - soul.md    : 人格画像（soul）
 * - memory.md  : 该卡记忆条目（每行一条，导入时入记忆库）
 * 🔴 用户不要的字段（开场白 / 模型覆盖 / 采样 / 工具白名单）一概不写进包里。
 */
suspend fun buildPersonaPackageZip(soul: SoulCard, memRepo: SoulMemoryRepository): ByteArray {
    val memories = memRepo.loadForPersona(soul.id)
    val botJson = org.json.JSONObject().apply {
        put("format_version", "1.0")
        put("name", soul.name)
        put("description", soul.description)
        put("chat_setting", soul.chatSetting)
        put("voice_setting", soul.voiceSetting)
        put("memory_enabled", soul.memoryEnabled)
        put("evolution_enabled", soul.evolutionEnabled)
        put("tags", org.json.JSONArray().apply { soul.tags.forEach { put(it) } })
    }
    val memoryMd = memories.joinToString("\n") { "${it.title}：${it.content}" }
    return zipOf(
        "bot.json" to botJson.toString(2),
        "prompt.md" to soul.roleSetting,
        "soul.md" to soul.soul,
        "memory.md" to memoryMd,
    )
}

/**
 * 分享用的 JSON：**只带卡，不带记忆**（对照旧版）。
 * 记忆是与它相处出来的私事，不跟着卡发给别人；对方导入后从零相处。
 */
fun buildShareJson(card: SoulCard): String {
    val json = kotlinx.serialization.json.Json { encodeDefaults = true; prettyPrint = true }
    return json.encodeToString(
        PersonaPackage.serializer(),
        PersonaPackage(cards = listOf(card), memories = emptyList()),
    )
}

/** 从 .bot.zip 导入：返回新卡（id 重建、名字冲突加后缀），记忆逐行入库。 */
suspend fun importPersonaPackage(bytes: ByteArray, memRepo: SoulMemoryRepository): SoulCard? {
    val files = runCatching { unzip(bytes) }.getOrNull() ?: return null
    val botJson = runCatching { org.json.JSONObject(files["bot.json"] ?: return null) }.getOrNull() ?: return null
    val promptMd = files["prompt.md"].orEmpty()
    val soulMd = files["soul.md"].orEmpty()
    val memoryMd = files["memory.md"].orEmpty()
    val now = System.currentTimeMillis()
    val card = SoulCard(
        id = java.util.UUID.randomUUID().toString(),
        name = botJson.optString("name", "导入的人格").ifBlank { "导入的人格" },
        description = botJson.optString("description", ""),
        roleSetting = promptMd,
        chatSetting = botJson.optString("chat_setting", ""),
        voiceSetting = botJson.optString("voice_setting", ""),
        soul = soulMd,
        soulUpdatedAt = if (soulMd.isNotBlank()) now else 0,
        tags = (0 until (botJson.optJSONArray("tags")?.length() ?: 0))
            .mapNotNull { botJson.optJSONArray("tags")?.optString(it)?.takeIf { s -> s.isNotBlank() } },
        memoryEnabled = botJson.optBoolean("memory_enabled", true),
        evolutionEnabled = botJson.optBoolean("evolution_enabled", true),
        createdAt = now,
        updatedAt = now,
    )
    memoryMd.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }.take(200)
        .forEach { line ->
            memRepo.add(
                SoulMemory(
                    id = java.util.UUID.randomUUID().toString(),
                    personaId = card.id,
                    title = line.take(40),
                    content = line,
                    group = "人格包导入",
                    updatedAt = now,
                )
            )
        }
    return card
}

private fun zipOf(vararg files: Pair<String, String>): ByteArray {
    val bos = java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(bos).use { zos ->
        files.forEach { (name, content) ->
            zos.putNextEntry(java.util.zip.ZipEntry(name))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
    }
    return bos.toByteArray()
}

private fun unzip(bytes: ByteArray): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zis ->
        while (true) {
            val e = zis.nextEntry ?: break
            if (!e.isDirectory) out[e.name] = zis.readBytes().toString(Charsets.UTF_8)
            zis.closeEntry()
        }
    }
    return out
}

@kotlinx.serialization.Serializable
data class PersonaPackage(
    val type: String = "seltran_persona_package",
    val cards: List<SoulCard> = emptyList(),
    val memories: List<SoulMemory> = emptyList(),
)
