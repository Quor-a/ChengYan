package com.seltran.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.skills.OpenSkillHub
import com.seltran.data.skills.SeltranSkill
import com.seltran.data.skills.SkillStore
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper3
import kotlinx.coroutines.launch

/**
 * 技能市场（真正能下载的那个）。
 *
 * 🔴 为什么必须单独有这一个页面：全仓只有 AI 工具（SkillTools）调用过
 *    OpenSkillHub.install，UI 从来没有接过 —— 设置里的 Skills 页只是「本地库管理」
 *    （导入文件 / GitHub / 手写）。所以用户在功能选择器点「从技能市场下载」，
 *    跳过去看到的是空库，误判成「已经下载的技能不显示」。
 *    这里把远端目录、下载、卸载、已装态做成完整闭环。
 *
 * 数据源：OpenSkillHub.SOURCES 四个开源源，走 GitHub contents API。
 * 失败一律显示明确中文原因（限流 / 网络 / 仓库改动），绝不静默成空列表。
 */
@Composable
fun SkillMarketScreen(onInstalled: (Int) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // 已安装集合：每次 install/remove 后 +1 触发重算。
    // 🔴 loadAll = prefs + filesDir/skills 双读，设置 › Skills 页下载的也算「已装」。
    var tick by remember { mutableIntStateOf(0) }
    val installed by remember(tick) {
        mutableStateOf(SkillStore.loadAll(ctx))
    }
    // 文件式库的目录名（整目录安装的落点）与 prefs 库的技能名：两端都算「已装」
    val installedDirNames = remember(tick) {
        runCatching {
            com.seltran.data.SkillManager.list(ctx).map { it.id }.toHashSet()
        }.getOrDefault(hashSetOf())
    }
    val installedNames = remember(installed) { installed.map { it.name }.toHashSet() }

    // tab：null = 已安装，其它 = 源 id
    var tab by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var remote by remember { mutableStateOf<List<OpenSkillHub.RemoteEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var showImport by remember { mutableStateOf(false) }
    var ghUrl by remember { mutableStateOf("") }
    var ghBusy by remember { mutableStateOf(false) }

    fun idOf(e: OpenSkillHub.RemoteEntry) =
        "cluster_gh_" + SeltranSkill.sha1hex(e.key).take(12)

    /** 卸一个技能：文件式库（`fs_` 前缀）走 SkillManager.delete，prefs 库走 SkillStore.remove。 */
    fun uninstall(id: String) {
        if (id.startsWith(SkillStore.FS_PREFIX)) {
            com.seltran.data.SkillManager.delete(ctx, id.removePrefix(SkillStore.FS_PREFIX))
        } else {
            SkillStore.remove(ctx, id)
        }
    }

    // 本地导入：SKILL.md 单文件，或整个技能 ZIP（完整解包，含 references/ scripts/）
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("读不到文件内容")
                    // ZIP 头 PK\x03\x04 → 当技能包完整解包；否则当 SKILL.md 文本导入
                    if (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                        com.seltran.data.SkillManager.importSkillZip(ctx, bytes)
                    } else {
                        com.seltran.data.SkillManager.importSkillMd(ctx, String(bytes, Charsets.UTF_8))
                    }
                }
            }
            r.onSuccess {
                tick++
                toast = "已导入「$it」"
                onInstalled(SkillStore.loadAll(ctx).size)
            }.onFailure {
                toast = "导入失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    // 切源就拉目录（已安装 tab 不发网络）。
    // 🔴 只依赖 tab：下载成功后靠 installed 重算已装态，不要再重拉一次目录 ——
    //    GitHub 匿名 API 每小时只有 60 次配额，每装一个技能重拉一次会很快被限流。
    androidx.compose.runtime.LaunchedEffect(tab, reloadKey) {
        val t = tab ?: return@LaunchedEffect
        loading = true
        error = null
        remote = emptyList()
        val r = OpenSkillHub.listSource(ctx, t)
        loading = false
        error = r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        remote = r.getOrDefault(emptyList())
    }

    androidx.compose.runtime.LaunchedEffect(toast) {
        if (toast != null) { kotlinx.coroutines.delay(2200); toast = null }
    }

    Column(Modifier.fillMaxSize().background(Paper).padding(horizontal = 14.dp)) {

        // ── 标题 ──
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("技能市场", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text(
                    "已装 ${installed.size} 个 · 选中后随消息下发给 AI",
                    fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp),
                )
            }
            // 直接下载之外，导入通道必须留在这里（用户明确要求「直接下载和导入」都在）
            Text(
                "＋ 导入",
                fontSize = 11.5.sp, color = AccentInk,
                modifier = Modifier
                    .background(Paper3, RoundedCornerShape(8.dp))
                    .pressable({ showImport = true }, scale = 0.94f)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
            )
        }

        // ── 分类 chips ──
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MarketChip("已装 ${installed.size}", tab == null) { tab = null }
            OpenSkillHub.SOURCES.forEach { src ->
                MarketChip(
                    label = src.label.removeSuffix("技能集").removeSuffix("技能"),
                    active = tab == src.id,
                ) { tab = if (tab == src.id) null else src.id }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (tab != null) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                placeholder = { Text("搜索技能名…", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }

        // ── 内容 ──
        when {
            // 已安装
            tab == null -> {
                val list = remember(installed, query) {
                    installed.filter {
                        query.isBlank() || it.name.contains(query, true) ||
                            it.descriptionZh.contains(query, true) ||
                            it.description.contains(query, true)
                    }
                }
                if (list.isEmpty()) {
                    EmptyHint(
                        title = "本地技能库是空的",
                        body = "点上面的源标签（Anthropic / Superpowers / Composio），挑一个技能按「下载」即可装上。装好的技能会立刻出现在这里，也能在对话的功能选择器里勾选。"
                    )
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(list, key = { it.id }) { s ->
                            InstalledRow(s) {
                                uninstall(s.id)
                                tick++
                                toast = "已卸载「${s.name}」"
                                onInstalled(SkillStore.loadAll(ctx).size)
                            }
                        }
                    }
                }
            }

            loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Ink3)
                        Spacer(Modifier.height(10.dp))
                        Text("正在读取 GitHub 目录…", fontSize = 12.sp, color = Ink3)
                    }
                }
            }

            error != null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    ) {
                        Text("读取失败", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Err)
                        Spacer(Modifier.height(6.dp))
                        Text(error!!, fontSize = 11.sp, color = Ink3)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "重试", fontSize = 13.sp, color = AccentInk,
                            modifier = Modifier
                                .background(Paper3, RoundedCornerShape(9.dp))
                                .pressable({ reloadKey++ }, scale = 0.94f)
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            else -> {
                val q = query.trim().lowercase()
                val list = remember(remote, q) {
                    if (q.isEmpty()) remote
                    else remote.filter { it.dir.lowercase().contains(q) || it.name.lowercase().contains(q) }
                }
                if (list.isEmpty()) {
                    EmptyHint(
                        title = if (q.isEmpty()) "这个源里没有目录" else "没有匹配「$query」的技能",
                        body = "技能来自开源仓库的目录结构（每目录一个 SKILL.md）。仓库被改名或改结构时这里会变空，换一个源试试。",
                    )
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(list, key = { it.key }) { e ->
                            val localDir = OpenSkillHub.localDirName(e.dir)
                            val done = (localDir != null && localDir in installedDirNames) ||
                                e.dir in installedNames || idOf(e) in installedNames
                            RemoteRow(
                                entry = e,
                                installed = done,
                                busy = busyKey == e.key,
                            ) {
                                if (done) {
                                    if (localDir != null && localDir in installedDirNames) {
                                        com.seltran.data.SkillManager.delete(ctx, localDir)
                                    } else {
                                        uninstall(idOf(e))
                                    }
                                    tick++
                                    toast = "已卸载「${e.name}」"
                                    onInstalled(SkillStore.loadAll(ctx).size)
                                } else {
                                    busyKey = e.key
                                    scope.launch {
                                        // 🔴 installFull：整目录递归下载（SKILL.md + references/ + scripts/ + 资源），
                                        //    旧 install 只存 SKILL.md 正文到 prefs，附属文件全丢 → 用户说的「下载不完整」。
                                        val r = OpenSkillHub.installFull(ctx, e.sourceId, e.dir)
                                        busyKey = null
                                        r.onSuccess { (localName, overwritten) ->
                                            tick++
                                            toast = if (overwritten) "已更新「$localName」" else "已下载「$localName」"
                                            onInstalled(SkillStore.loadAll(ctx).size)
                                        }.onFailure {
                                            toast = "下载失败：${it.message ?: it.javaClass.simpleName}"
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (toast != null) {
            Text(
                toast!!,
                fontSize = 11.sp, color = AccentInk,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .background(Paper3, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
    }

    // ── 导入通道：本地 SKILL.md / 技能 ZIP（完整解包）· GitHub 仓库链接 ──
    if (showImport) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!ghBusy) showImport = false },
            containerColor = Paper,
            title = {
                Text("导入技能", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            },
            text = {
                Column {
                    Text("方式一 · 本地文件", fontSize = 11.5.sp, color = Ink3)
                    Text(
                        "选择 SKILL.md 或技能 ZIP（ZIP 会完整解包：references / scripts / 资源全部保留）",
                        fontSize = 10.5.sp, color = Ink4,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(7.dp))
                    Text(
                        "选择文件…",
                        fontSize = 12.sp, color = AccentInk,
                        modifier = Modifier
                            .background(Paper3, RoundedCornerShape(8.dp))
                            .pressable({ importLauncher.launch(arrayOf("*/*")) }, scale = 0.94f)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("方式二 · GitHub 链接", fontSize = 11.5.sp, color = Ink3)
                    OutlinedTextField(
                        value = ghUrl,
                        onValueChange = { ghUrl = it },
                        singleLine = true,
                        placeholder = { Text("https://github.com/owner/repo", fontSize = 12.sp) },
                        textStyle = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            },
            confirmButton = {
                Text(
                    if (ghBusy) "导入中…" else "从链接导入",
                    fontSize = 13.sp,
                    color = if (ghUrl.isBlank() || ghBusy) Ink4 else AccentInk,
                    modifier = Modifier.pressable({
                        if (ghUrl.isBlank() || ghBusy) return@pressable
                        ghBusy = true
                        scope.launch {
                            val r = runCatching {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    SkillStore.importFromGitHub(ctx, ghUrl.trim(), "")
                                }
                            }
                            ghBusy = false
                            r.onSuccess { (added, updated) ->
                                tick++
                                toast = "GitHub 导入：新增 $added / 更新 $updated"
                                showImport = false
                                ghUrl = ""
                                onInstalled(SkillStore.loadAll(ctx).size)
                            }.onFailure {
                                toast = "导入失败：${it.message ?: it.javaClass.simpleName}"
                            }
                        }
                    }, scale = 0.94f).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            },
            dismissButton = {
                Text(
                    "取消", fontSize = 13.sp, color = Ink3,
                    modifier = Modifier.pressable({ if (!ghBusy) showImport = false }, scale = 0.94f)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            },
        )
    }
}

@Composable
private fun MarketChip(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 12.sp,
        color = if (active) Paper else Ink3,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .background(if (active) AccentInk else Paper3, RoundedCornerShape(9.dp))
            .pressable(onClick, scale = 0.94f)
            .padding(horizontal = 11.dp, vertical = 6.dp),
    )
}

@Composable
private fun EmptyHint(title: String, body: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Ink2)
            Spacer(Modifier.height(6.dp))
            Text(body, fontSize = 11.5.sp, color = Ink3, lineHeight = 17.sp)
        }
    }
}

/**
 * 常见技能目录的中文注解。
 * GitHub 目录接口只返回目录名（没有描述），不注一句的话列表全是 docx / pdf 这种裸词，
 * 用户根本不知道该不该装。未收录的目录退回显示目录名本身，绝不编造。
 */
private val KNOWN_DIR_NOTES = mapOf(
    "docx" to "Word 文档读写与排版",
    "pptx" to "演示文稿生成",
    "xlsx" to "Excel 表格处理",
    "pdf" to "PDF 解析与生成",
    "frontend-design" to "前端界面设计",
    "brand-guidelines" to "品牌视觉规范",
    "algorithmic-art" to "算法生成图形",
    "canvas-design" to "画布视觉排版",
    "artifacts-builder" to "网页工件构建",
    "webapp-testing" to "网页应用测试",
    "mcp-builder" to "MCP 服务构建",
    "skill-creator" to "技能创作",
    "brainstorming" to "需求头脑风暴",
    "writing-plans" to "写实施计划",
    "executing-plans" to "执行实施计划",
    "systematic-debugging" to "系统化排查缺陷",
    "test-driven-development" to "测试驱动开发",
    "requesting-code-review" to "发起代码评审",
    "receiving-code-review" to "接收并处理评审",
    "subagent-driven-development" to "子智能体编排开发",
    "using-git-worktrees" to "Git 工作树隔离",
    "slack-gif-creator" to "GIF 动图制作",
    "internal-comms" to "内部沟通文案",
    "web-artifacts" to "网页工件",
)

/** 远端一项：名字 + 来源目录 + 下载/卸载。 */
@Composable
private fun RemoteRow(
    entry: OpenSkillHub.RemoteEntry,
    installed: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Paper3, RoundedCornerShape(11.dp))
            .pressable(onClick, scale = 0.985f)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                entry.description.ifBlank { KNOWN_DIR_NOTES[entry.dir] ?: entry.dir },
                fontSize = 10.5.sp, color = Ink4,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        when {
            busy -> CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 1.8.dp, color = Ink3)
            installed -> Text(
                "已装", fontSize = 11.sp, color = Ok,
                modifier = Modifier
                    .background(Paper, RoundedCornerShape(7.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
            else -> Text(
                "下载", fontSize = 11.5.sp, color = AccentInk,
                modifier = Modifier
                    .background(Paper, RoundedCornerShape(7.dp))
                    .padding(horizontal = 11.dp, vertical = 4.dp),
            )
        }
    }
}

/** 已安装一项：可点卸载。 */
@Composable
private fun InstalledRow(s: SeltranSkill, onRemove: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Paper3, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                s.name, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val sub = when {
                s.descriptionZh.isNotBlank() -> s.descriptionZh
                s.description.isNotBlank() -> s.description
                s.suite.isNotBlank() -> s.suite
                else -> s.id
            }
            Text(
                sub, fontSize = 10.5.sp, color = Ink4,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "卸载", fontSize = 11.sp, color = Err,
            modifier = Modifier
                .background(Paper, RoundedCornerShape(7.dp))
                .pressable(onRemove, scale = 0.94f)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
