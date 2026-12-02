package com.chengyan.app.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.data.SkillManager
import com.chengyan.app.data.SkillMarket
import com.chengyan.app.ui.components.MarkdownText
import com.chengyan.app.ui.components.SettingsSegTabs
import com.chengyan.app.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Skills 页（澄言独立自研）。
 *
 * 三个分区：
 * - 已安装：技能列表 + 启停开关 + 点开看 SKILL.md 完整文档（Markdown 排版渲染）；
 * - 市场：内置「开源社区」「社区镜像」+ 可自定义的镜像源，拉取索引、一键安装；
 * - 导入：从本地 SKILL.md / ZIP 能力包导入（含 scripts/）。
 *
 * 能力来自导入与市场，不提供"手写三字段新建"。
 *
 * @param onRegisterBack 向宿主注册一层返回：详情页/表单打开时返回 true 消费返回键，
 *   避免系统返回直接退出整个设置（逐层返回）。
 */
@Composable
fun SkillSheet(onRegisterBack: ((() -> Boolean)?) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    // 提到这一层：既给子视图用，也让"返回"能逐层退（详情 → 表单 → 列表）
    var reading by remember { mutableStateOf<SkillManager.Skill?>(null) }
    var editingSource by remember { mutableStateOf(false) }

    DisposableEffect(reading, editingSource) {
        onRegisterBack {
            when {
                reading != null -> { reading = null; true }
                editingSource -> { editingSource = false; true }
                else -> false
            }
        }
        onDispose { }
    }

    Column(Modifier.fillMaxSize()) {
        if (reading == null && !editingSource) {
            SettingsSegTabs(
                listOf("已安装", "市场", "导入"), tab,
                Modifier.padding(bottom = 12.dp),
            ) { tab = it }
        }
        when {
            reading != null -> SkillDetail(ctx, reading!!) { reading = null }
            editingSource -> AddSourceForm(ctx, onDone = { editingSource = false })
            else -> when (tab) {
                0 -> InstalledSkills(ctx, onOpen = { reading = it })
                1 -> MarketTab(ctx, onAddSource = { editingSource = true })
                2 -> ImportTab(ctx, scope)
            }
        }
    }
}

/* ==================== 已安装：列表 ==================== */

@Composable
private fun InstalledSkills(ctx: Context, onOpen: (SkillManager.Skill) -> Unit) {
    var tick by remember { mutableStateOf(0) }
    // 🔴 目录遍历 + 文件读取放后台线程：技能多了以后在主线程扫盘会卡首帧
    val skills by produceState(initialValue = emptyList<SkillManager.Skill>(), tick) {
        value = withContext(Dispatchers.IO) { SkillManager.list(ctx) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "能力来自导入或市场安装。点开查看 SKILL.md 完整文档；启用后匹配任务时注入系统提示词。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(12.dp))
        if (skills.isEmpty()) {
            Text("还没有已安装的能力。去「市场」或「导入」添加一个。", fontSize = 13.sp, color = Ink4)
        }
        skills.forEach { s ->
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onOpen(s) },
                shape = RoundedCornerShape(12.dp), color = Paper2,
                border = BorderStroke(0.4.dp, Line2),
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(if (s.enabled) Ok else Ink4, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        if (s.desc.isNotBlank()) Text(s.desc, fontSize = 11.sp, color = Ink3, maxLines = 2)
                        if (s.hasScripts) Text("含脚本 ${s.scripts.size} 个", fontSize = 10.sp, color = AccentInk)
                    }
                    Checkbox(checked = s.enabled, onCheckedChange = { SkillManager.setEnabled(ctx, s.id, it); tick++ })
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

/* ==================== 详情：SKILL.md 完整文档渲染 ==================== */

@Composable
private fun SkillDetail(ctx: Context, skill: SkillManager.Skill, onBack: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val s = remember(tick) { SkillManager.get(ctx, skill.id) ?: skill }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            Text("‹ 返回列表", fontSize = 13.sp, color = AccentInk, modifier = Modifier.clickable { onBack() })
            Spacer(Modifier.weight(1f))
            Text(if (s.enabled) "已启用" else "已停用", fontSize = 11.sp, color = if (s.enabled) Ok else Ink4)
        }
        Text(
            s.name, fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold, fontSize = 22.sp, color = Ink,
        )
        if (s.desc.isNotBlank()) Text(s.desc, fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(10.dp))
        // SKILL.md 完整文档：标题 / 列表 / 表格 / 代码块 / 引用 / 图片 全走 Markdown 排版
        MarkdownText(s.body)
        if (s.hasScripts) {
            Spacer(Modifier.height(14.dp))
            Text("随附脚本（AI 可用终端工具执行）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentInk)
            s.scripts.forEach { f -> Text("· ${f.name}  ${f.absolutePath}", fontSize = 10.sp, color = Ink3) }
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.material3.Button(onClick = {
                SkillManager.setEnabled(ctx, s.id, !s.enabled); tick++
            }) { Text(if (s.enabled) "停用" else "启用") }
            androidx.compose.material3.Button(
                onClick = { SkillManager.delete(ctx, s.id); onBack() },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Err, contentColor = Color.White),
            ) { Text("卸载") }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 市场：源管理 + 索引 + 一键安装 ==================== */

@Composable
private fun MarketTab(ctx: Context, onAddSource: () -> Unit) {
    var sources by remember { mutableStateOf(SkillMarket.sources(ctx)) }
    var entries by remember { mutableStateOf<List<SkillMarket.Entry>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 已安装集合：市场里装过的条目直接标「已安装」，不再重复按钮
    val installedIds by produceState(initialValue = emptySet<String>(), entries, status) {
        value = withContext(Dispatchers.IO) {
            runCatching { SkillManager.list(ctx).map { it.id }.toSet() }.getOrDefault(emptySet())
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("技能源（${sources.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
            Text("＋ 自定义镜像", fontSize = 12.sp, color = AccentInk, modifier = Modifier.clickable { onAddSource() })
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(
                    "市场 = 一个返回 JSON 技能索引的地址。内置「开源社区」与「社区镜像」两套真实仓库（anthropics/skills、obra/superpowers）；也可添加自己的镜像。浏览时会逐个读取技能文档，把「这是什么」显示出来。",
                    fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                )
            }
            sources.forEach { src ->
                item(key = "src_${src.id}") {
                    Surface(
                        shape = RoundedCornerShape(12.dp), color = Paper2,
                        border = BorderStroke(0.4.dp, Line2), modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    src.name + if (src.builtin) "" else " · 自定义",
                                    fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink,
                                )
                                Text(src.url, fontSize = 10.sp, color = Ink4, maxLines = 1)
                            }
                            TextButton(onClick = {
                                busy = true
                                status = "正在拉取 ${src.name}…"
                                scope.launch {
                                    val r = runCatching {
                                        withContext(Dispatchers.IO) {
                                            val base = SkillMarket.fetch(ctx, src)
                                            // 索引只有 slug；简介要进 SKILL.md 里取，否则用户只看到一串英文名
                                            if (base.isEmpty()) base else SkillMarket.enrich(ctx, base)
                                        }
                                    }
                                    entries = r.getOrDefault(emptyList())
                                    status = r.exceptionOrNull()?.let { "拉取失败：${it.message}" }
                                        ?: "「${src.name}」共 ${entries.size} 个能力"
                                    busy = false
                                }
                            }) { Text("浏览", fontSize = 12.sp, color = AccentInk) }
                        }
                    }
                }
            }
            item {
                if (busy) Text(status, fontSize = 12.sp, color = AccentInk)
                else if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = Ink3)
            }
            entries.forEach { e ->
                item(key = "entry_${e.sourceId}_${e.id}") {
                    Surface(
                        shape = RoundedCornerShape(12.dp), color = Card,
                        border = BorderStroke(0.4.dp, Line2), modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(e.displayName, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink)
                                    // 有中文名时把 slug 小字留在后面，方便对照仓库里的真实目录
                                    if (e.zhName.isNotBlank()) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(e.id, fontSize = 10.sp, color = Ink4, maxLines = 1)
                                    }
                                }
                                if (e.desc.isNotBlank()) Text(e.desc, fontSize = 11.sp, color = Ink3, maxLines = 3, lineHeight = 15.sp)
                            }
                            if (e.id in installedIds) {
                                Text("已安装", fontSize = 11.sp, color = Ok, modifier = Modifier.padding(horizontal = 10.dp))
                            } else TextButton(enabled = !busy, onClick = {
                                busy = true; status = "安装 ${e.displayName}…"
                                scope.launch {
                                    val r = runCatching { withContext(Dispatchers.IO) { SkillMarket.install(ctx, e) } }
                                    status = r.fold({
                                        "已安装「${e.displayName}」→ $it"
                                    }, { "安装失败：${it.message}" })
                                    busy = false
                                }
                            }) { Text("安装", fontSize = 12.sp, color = AccentInk) }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

/* ==================== 市场：添加自定义镜像 ==================== */

@Composable
private fun AddSourceForm(ctx: Context, onDone: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("‹ 返回", fontSize = 13.sp, color = AccentInk, modifier = Modifier.clickable { onDone() })
        Spacer(Modifier.height(10.dp))
        Text("添加自定义镜像", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(
            "镜像返回一个 JSON 技能索引（数组，或 {\"skills\":[…] }）。条目字段：id / name / desc / skillMdUrl 或 zipUrl。",
            fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 4.dp), lineHeight = 16.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedField("镜像名称", name) { name = it }
        OutlinedField("索引 URL（https://…）", url) { url = it }
        if (err.isNotBlank()) Text(err, fontSize = 12.sp, color = Err, modifier = Modifier.padding(top = 6.dp))
        TextButton(onClick = {
            val e = SkillMarket.addSource(ctx, name, url)
            if (e == null) onDone() else err = e
        }) { Text("保存镜像", color = AccentInk) }
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 导入：本地 SKILL.md / ZIP ==================== */

@Composable
private fun ImportTab(ctx: Context, scope: CoroutineScope) {
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pickMd = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; status = "导入中…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("无法读取文件")
                    SkillManager.importSkillMd(ctx, text)
                }
            }
            status = r.fold({ "已导入能力：$it" }, { "导入失败：${it.message}" })
            busy = false
        }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; status = "导入中…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取 ZIP")
                    SkillManager.importSkillZip(ctx, bytes)
                }
            }
            status = r.fold({ "已导入能力包：$it" }, { "导入失败：${it.message}" })
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "从本地导入完整能力：SKILL.md 连同其 Markdown 文档排版一起安装；ZIP 包还会带入 scripts/ 脚本。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(14.dp))
        ImportCard("导入 SKILL.md", "选择一份能力文档（YAML frontmatter + Markdown 正文）") {
            pickMd.launch(arrayOf("text/markdown", "text/plain", "*/*"))
        }
        Spacer(Modifier.height(8.dp))
        ImportCard("导入能力包 ZIP", "包含 SKILL.md 与 scripts/ 的压缩包") {
            pickZip.launch(arrayOf("application/zip", "*/*"))
        }
        Spacer(Modifier.height(12.dp))
        if (busy) Text("处理中…", fontSize = 12.sp, color = AccentInk)
        else if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = Ink2)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ImportCard(title: String, desc: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = Paper2,
        border = BorderStroke(0.4.dp, Line2),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).background(AccentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Text("↓", fontSize = 18.sp, color = AccentInk)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = AccentInk)
                Text(desc, fontSize = 11.sp, color = Ink3)
            }
            Text("›", fontSize = 18.sp, color = Ink4)
        }
    }
}
