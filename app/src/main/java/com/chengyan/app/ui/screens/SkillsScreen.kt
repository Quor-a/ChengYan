package com.chengyan.app.ui.screens

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.data.skills.ChengYanSkill
import com.chengyan.app.data.skills.ChengYanSkillSuites
import com.chengyan.app.data.skills.DEFAULT_SKILL_PARAMS
import com.chengyan.app.data.skills.SkillStore
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.chengyan.app.ui.theme.GlassAlertDialog
import androidx.compose.ui.graphics.Color
import com.chengyan.app.ui.theme.Accent
import com.chengyan.app.ui.theme.Ink
import com.chengyan.app.ui.theme.OnAccent
import com.chengyan.app.ui.components.GlassSwitch

/**
 * 技能 SKILL 管理页（忠实移植自 Zorv AI 的 QuroSkillsScreen.kt，字符串改为澄言内置中文）。
 *
 * - 列出所有技能，支持编辑 / 导出 / 删除。
 * - 技能在这里只管「库里有什么」，AI 通过系统提示词里的 Skills Catalog 发现技能，
 *   需要时调 `skill` 工具加载全文；用户选中的技能也可随消息全文下发。
 * - 右上/浮动按钮：导出（SKILL.md / JSON）、导入（文件 / GitHub / 技能包 ZIP）、
 *   说明文档、内置技能签名校验。
 */

/** 「如何添加技能」说明（开发者文档）。 */
private val SKILL_AUTHOR_GUIDE = """
技能（SKILL）是一段工作指令。它不会自动生效：AI 从系统提示词的 Skills Catalog 里发现相关技能后，调用 `skill` 工具加载全文，照着做；用户也可以把技能选中后随消息发送全文。

一、最小可用技能（SKILL.md 风格）：
---
name: 示例技能
description: 一句话说清这个技能做什么，AI 据此决定是否启用
---
# 指令正文
当用户说 XXX 时，你应当……（作为技能全文发给 AI 的内容）

二、应用内字段对照：
• 名称（必填）：技能的 key，建议小写蛇形。
• 简介：对应 description，影响 AI 自动匹配。
• 技能指令：技能的正文（留空则加载了也没有内容）。
• 触发词：逗号分隔，供搜索与自动匹配（如「订票,买火车票」）。
• 参数 Schema (JSON)：当「可作为工具调用」开启时，这是 function calling 的入参定义，必须是标准 JSON Schema：
  {"type":"object","properties":{"city":{"type":"string","description":"城市名"}},"required":["city"]}
• 可作为工具调用：开启后 AI 能直接调用该技能（注册为函数），这是另一条独立通道。
• 没有「启用」开关：技能库只是素材库，用不用由 AI 按目录与用户选择决定。

三、参数怎么写（JSON Schema 要点）：
• 根必须是 {"type":"object","properties":{...},"required":[...]}。
• 每个参数：type ∈ string/integer/number/boolean/array/object；用 description 说明含义。
• required 数组列出必填参数名。

四、导入 / 导出 / 转换：
• 「导入」支持开源 SKILL.md、应用内技能 JSON、工具规格 JSON（工具→技能转换）。
• 单技能可导出为标准 SKILL.md，与 anthropics/skills 等生态兼容。
• GitHub 导入支持仓库链接或 /tree/<分支>/<路径>，自动扫描包内全部 SKILL.md。
""".trimIndent()

@Composable
fun ChengYanSkillsScreen(context: Context) {
    val ctx = LocalContext.current
    var skills by remember { mutableStateOf(SkillStore.load(ctx)) }
    var showEditor by remember { mutableStateOf(false) }
    var showAuthorGuide by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ChengYanSkill?>(null) }
    var showExportPicker by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<List<ChengYanSkill>>(emptyList()) }
    var showGithubImport by remember { mutableStateOf(false) }
    val skillsScope = rememberCoroutineScope()

    fun refresh() { skills = SkillStore.load(ctx) }

    var query by remember { mutableStateOf("") }
    val visibleSkills = remember(skills, query) {
        val q = query.trim()
        if (q.isEmpty()) skills
        else skills.filter {
            it.name.contains(q, true) || it.description.contains(q, true) ||
                it.descriptionZh.contains(q, true) || it.id.contains(q, true) ||
                it.suite.contains(q, true) || it.trigger.contains(q, true)
        }
    }

    // ═══ 导入技能（从 JSON / SKILL.md 文件） ═══
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            Toast.makeText(ctx, "读不到文件内容", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        // 宽松导入策略：依次尝试 SKILL.md 解析（兼容 anthropics/skills 等生态）→ 应用内技能 JSON →
        // 工具规格 JSON（"技能转换"：工具 → 技能）。三者均失败才报错。
        val toolSpecSkill = runCatching { ChengYanSkill.fromToolSpec(text) }.getOrNull()
        val imported = SkillStore.parseSkillMd(text).takeIf { it.isNotEmpty() }
            ?: runCatching { parseSkillJson(text) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: toolSpecSkill?.let { listOf(it) }
        if (imported.isNullOrEmpty()) {
            Toast.makeText(ctx, "解析失败：不是 SKILL.md / 技能 JSON / 工具规格格式", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        imported.forEach { SkillStore.addOrUpdate(ctx, it) }
        refresh()
        Toast.makeText(ctx, "已导入 ${imported.size} 个技能", Toast.LENGTH_SHORT).show()
    }

    // ═══ 导出技能 ═══
    var pendingSkill by remember { mutableStateOf<ChengYanSkill?>(null) }
    val exportMdLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val s = pendingSkill ?: return@rememberLauncherForActivityResult
        pendingSkill = null
        runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(s.toSkillMd().toByteArray()) }
        }.onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_LONG).show() }
    }
    val exportSelectedLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val list = pendingExport
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(it.toExportJson()) }
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(arr.toString(2).toByteArray()) }
        }.onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_LONG).show() }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { showExportPicker = true }) {
                    Icon(Icons.Filled.Share, contentDescription = "导出技能", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                    Icon(Icons.Filled.FileDownload, contentDescription = "导入技能", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { showAuthorGuide = true }) {
                    Icon(Icons.Filled.Help, contentDescription = "如何添加技能", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = {
                    val r = SkillStore.verifyBuiltinSignatures(ctx)
                    val msg = buildString {
                        append("内置技能签名校验：通过 ${r.verified}/${r.total}")
                        if (r.failed > 0) append("，⚠️ 失败(疑似篡改) ${r.failed}：${r.failedNames.joinToString("、")}")
                        if (r.unsigned > 0) append("，未签名 ${r.unsigned}")
                    }
                    Toast.makeText(ctx, msg, if (r.failed > 0) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.Filled.Verified, contentDescription = "验证签名", tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "共 ${skills.size} 个技能",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索技能名称、描述、触发词或套件") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            )

            if (visibleSkills.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isBlank()) "技能库为空：点右下角 ＋ 新建，或用 ↑ 导入开源技能" else "没有匹配「$query」的技能",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val grouped = remember(visibleSkills) { ChengYanSkillSuites.group(visibleSkills) }
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    grouped.forEach { (suiteId, groupSkills) ->
                        item(key = "suite_header_$suiteId") {
                            SuiteHeader(suiteId = suiteId, count = groupSkills.size)
                        }
                        items(groupSkills, key = { it.id }) { s ->
                            SkillRow(
                                skill = s,
                                onEdit = { editing = s; showEditor = true },
                                onExport = { pendingSkill = s; exportMdLauncher.launch("${s.name}.skill.md") },
                                onDelete = {
                                    SkillStore.remove(ctx, s.id)
                                    refresh()
                                },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }

        SmallFloatingActionButton(
            onClick = { showGithubImport = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 92.dp),
            containerColor = Color(0xFFF2F3F5),
        ) {
            Icon(Icons.Filled.FileDownload, "从 GitHub 导入技能", tint = Ink)
        }
        val packageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            skillsScope.launch(Dispatchers.IO) {
                val result = runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("读不到文件")
                    val (a, u) = SkillStore.importSkillPackage(ctx, bytes, "")
                    "导入成功：新增 $a 个，更新 $u 个"
                }.getOrElse { "导入失败：${it.message}" }
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, result, Toast.LENGTH_LONG).show()
                    if (result.startsWith("导入成功")) refresh()
                }
            }
        }
        SmallFloatingActionButton(
            onClick = { packageLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 152.dp),
            containerColor = Color(0xFFF2F3F5),
        ) {
            Icon(Icons.Filled.FileUpload, "导入技能包（ZIP/.skill）", tint = Ink)
        }

        FloatingActionButton(
            onClick = { editing = null; showEditor = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            containerColor = Accent,
        ) {
            Icon(Icons.Filled.Add, contentDescription = "新建技能", tint = OnAccent)
        }
    }

    if (showGithubImport) {
        var ghUrl by remember { mutableStateOf("") }
        var importing by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        GlassAlertDialog(
            onDismissRequest = { if (!importing) showGithubImport = false },
            title = { Text("从 GitHub 导入技能", fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        "支持仓库链接或 /tree/<分支>/<路径> 链接。\n自动扫描包内全部 SKILL.md，同名技能覆盖更新。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = ghUrl,
                        onValueChange = { ghUrl = it },
                        placeholder = { Text("https://github.com/owner/repo", fontSize = 13.sp) },
                        singleLine = true,
                        enabled = !importing,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (importing) {
                        Spacer(Modifier.height(8.dp))
                        Text("正在读取…", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !importing && ghUrl.isNotBlank(),
                    onClick = {
                        importing = true
                        scope.launch(Dispatchers.IO) {
                            val result = runCatching { SkillStore.importFromGitHub(ctx, ghUrl.trim(), "") }
                                .fold({ (a, u) -> "导入成功：新增 $a 个，更新 $u 个" },
                                    { "导入失败：${it.message}" })
                            withContext(Dispatchers.Main) {
                                importing = false
                                Toast.makeText(ctx, result, Toast.LENGTH_LONG).show()
                                if (result.startsWith("导入成功")) { showGithubImport = false; refresh() }
                            }
                        }
                    },
                ) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showGithubImport = false }) { Text("取消") } },
        )
    }

    if (showExportPicker) {
        var selected by remember(showExportPicker) { mutableStateOf(skills.map { it.id }.toSet()) }
        GlassAlertDialog(
            onDismissRequest = { showExportPicker = false },
            confirmButton = {
                Button(onClick = {
                    val pick = skills.filter { it.id in selected }
                    showExportPicker = false
                    if (pick.isEmpty()) {
                        Toast.makeText(ctx, "至少选择一个技能", Toast.LENGTH_SHORT).show()
                    } else {
                        pendingExport = pick
                        exportSelectedLauncher.launch("chengyan_skills_${pick.size}_${System.currentTimeMillis()}.json")
                    }
                }) { Text("导出 ${selected.size} 个") }
            },
            dismissButton = { TextButton(onClick = { showExportPicker = false }) { Text("取消") } },
            title = { Text("选择要导出的技能") },
            text = {
                if (skills.isEmpty()) {
                    Text("技能库为空", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(skills) { s ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { selected = if (s.id in selected) selected - s.id else selected + s.id }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = s.id in selected, onCheckedChange = { selected = if (it) selected + s.id else selected - s.id })
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(s.name, style = MaterialTheme.typography.bodyMedium)
                                    if (s.description.isNotBlank())
                                        Text(s.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    if (showEditor) {
        SkillEditorDialog(
            initial = editing,
            onDismiss = { showEditor = false; editing = null },
            onSave = { name, description, descriptionZh, prompt, _, trigger, parametersJson, callable, alwaysOn ->
                val base = editing ?: ChengYanSkill(id = UUID.randomUUID().toString(), name = "")
                SkillStore.addOrUpdate(
                    ctx,
                    base.copy(
                        name = name,
                        description = description,
                        descriptionZh = descriptionZh,
                        prompt = prompt,
                        enabled = true,
                        trigger = trigger,
                        parametersJson = parametersJson,
                        callable = callable,
                        alwaysOn = alwaysOn,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                showEditor = false
                editing = null
                refresh()
            },
        )
    }

    if (showAuthorGuide) {
        GlassAlertDialog(
            onDismissRequest = { showAuthorGuide = false },
            confirmButton = { TextButton(onClick = { showAuthorGuide = false }) { Text("知道了") } },
            title = { Text("如何添加技能") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Text(SKILL_AUTHOR_GUIDE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
}

@Composable
private fun SkillRow(
    skill: ChengYanSkill,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(skill.name, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
            val skillDesc = if (skill.descriptionZh.isNotBlank()) skill.descriptionZh else skill.description
            if (skillDesc.isNotBlank()) {
                Text(skillDesc, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2)
            }
            Text(
                if (skill.prompt.isBlank()) "待补正文" else "正文 ${skill.prompt.length} 字 · 对话可选",
                style = MaterialTheme.typography.labelSmall,
                color = if (skill.prompt.isBlank()) cs.error else cs.onSurfaceVariant,
            )
            if (skill.signState != "unknown") {
                val (label, color) = when (skill.signState) {
                    "verified" -> "签名已校验" to cs.primary
                    "failed" -> "签名失败·疑似篡改" to cs.error
                    "unsigned" -> "未签名" to cs.outline
                    else -> "" to cs.onSurfaceVariant
                }
                if (label.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall, color = color)
                }
            }
        }
        IconButton(onClick = onExport) { Icon(Icons.Filled.FileDownload, contentDescription = "导出 SKILL.md", tint = cs.primary) }
        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "编辑", tint = cs.primary) }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "删除", tint = cs.error) }
    }
}

@Composable
private fun SuiteHeader(suiteId: String, count: Int) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.5f),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                ChengYanSkillSuites.label(suiteId),
                style = MaterialTheme.typography.titleSmall,
                color = cs.primary,
            )
            Spacer(Modifier.width(8.dp))
            Text("$count 个", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun SkillEditorDialog(
    initial: ChengYanSkill?,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String, descriptionZh: String, prompt: String, enabled: Boolean, trigger: String, parametersJson: String, callable: Boolean, alwaysOn: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf(TextFieldValue(initial?.name ?: "")) }
    var description by remember { mutableStateOf(TextFieldValue(initial?.description ?: "")) }
    var descriptionZh by remember { mutableStateOf(TextFieldValue(initial?.descriptionZh ?: "")) }
    var prompt by remember { mutableStateOf(TextFieldValue(initial?.prompt ?: "")) }
    var trigger by remember { mutableStateOf(TextFieldValue(initial?.trigger ?: "")) }
    var parametersJson by remember { mutableStateOf(TextFieldValue(initial?.parametersJson ?: DEFAULT_SKILL_PARAMS)) }
    var callable by remember { mutableStateOf(initial?.callable ?: true) }
    var alwaysOn by remember { mutableStateOf(initial?.alwaysOn ?: true) }

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(onClick = {
                val n = name.text.trim()
                // enabled 恒为 true：库内条目一律可选，不再有「关掉就 AI 不知道」的隐性状态。
                if (n.isNotEmpty()) onSave(n, description.text.trim(), descriptionZh.text.trim(), prompt.text, true, trigger.text.trim(), parametersJson.text.ifBlank { DEFAULT_SKILL_PARAMS }, callable, alwaysOn)
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        title = { Text(if (initial == null) "新建技能" else "编辑技能") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("名称（必填）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = description, onValueChange = { description = it },
                    label = { Text("简介") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = descriptionZh, onValueChange = { descriptionZh = it },
                    label = { Text("简介（中文）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it },
                    label = { Text("技能指令正文") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                    maxLines = 12,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = trigger, onValueChange = { trigger = it },
                    label = { Text("触发词（逗号分隔）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = parametersJson, onValueChange = { parametersJson = it },
                    label = { Text("参数 Schema (JSON)") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                    maxLines = 8,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("可作为工具调用（function calling）", modifier = Modifier.weight(1f))
                    GlassSwitch(checked = callable, onCheckedChange = { callable = it })
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("常驻技能目录（Skills Catalog）", modifier = Modifier.weight(1f))
                    GlassSwitch(checked = alwaysOn, onCheckedChange = { alwaysOn = it })
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "保存后 AI 可从 Skills Catalog 发现本技能，并用 skill 工具加载全文执行。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

// ==================== 技能导入（JSON 文件解析） ====================

/**
 * 从 JSON 字符串解析技能列表。
 * 支持两种格式：单个对象 {"name":"...","prompt":"..."} 与数组。
 * 导入时自动生成新 UUID（避免 id 冲突），并统一置为库内可选。
 */
private fun parseSkillJson(json: String): List<ChengYanSkill> {
    val raw = json.trim()
    val arr = if (raw.startsWith("[")) JSONArray(raw) else JSONArray("[$raw]")
    val out = mutableListOf<ChengYanSkill>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val name = o.optString("name", "").trim()
        if (name.isEmpty()) continue
        out.add(
            ChengYanSkill(
                id = UUID.randomUUID().toString(),
                name = name,
                description = o.optString("description", "").trim(),
                descriptionZh = o.optString("description_zh", "").trim(),
                prompt = o.optString("prompt", "").trim(),
                enabled = true,
                trigger = o.optString("trigger", "").trim(),
                parametersJson = o.optString("parametersJson", DEFAULT_SKILL_PARAMS),
                callable = o.optBoolean("callable", true),
                alwaysOn = o.optBoolean("alwaysOn", true),
                updatedAt = System.currentTimeMillis(),
            )
        )
    }
    return out
}
