package com.seltran.auto.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schema
import androidx.compose.material.icons.rounded.Subject
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.auto.schedule.AutomationScheduler
import com.seltran.auto.wf.data.WorkflowRepository
import com.seltran.auto.wf.data.model.FlowNode
import com.seltran.auto.wf.data.model.NodeType
import com.seltran.auto.wf.data.model.Variable
import com.seltran.auto.wf.data.model.Workflow
import com.seltran.auto.wf.executor.WorkflowEngine
import com.seltran.auto.wf.trigger.TriggerEngine
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val wfFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

/** 触发方式的人话说明。 */
private fun triggerText(wf: Workflow): String = when (wf.trigger) {
    "time" -> "定时 · " + (when {
        wf.schedule.startsWith("daily:") -> "每天 ${wf.schedule.removePrefix("daily:")}"
        wf.schedule.startsWith("interval:") -> "每 ${wf.schedule.removePrefix("interval:")}"
        wf.schedule.startsWith("cron:") -> "cron ${wf.schedule.removePrefix("cron:")}"
        wf.schedule.isBlank() -> "未设置时间"
        else -> wf.schedule
    })
    "event" -> "事件 · " + (when (wf.schedule) {
        "boot" -> "开机"
        "user_present" -> "解锁"
        "screen_on" -> "亮屏"
        "screen_off" -> "息屏"
        "connectivity" -> "网络变化"
        else -> wf.schedule
    })
    else -> "手动 / AI 点燃"
}

/**
 * 工作流页。
 * 三处与常规工作流面板不同：
 * 1. 编辑框只有「名称 / trigger / schedule」三个裸输入框，trigger 还要手打英文 ——
 *    这里改成选触发方式 + 按方式显示对应输入（时间型带格式提示，事件型给下拉胶囊）；
 * 2. 新增「导入 JSON」：画布式节点编辑本来就不存在（节点只能由 AI 的 `wf_create` 创建）
 *    所以这里给一条明路 —— 粘贴 JSON 建流程、导出 JSON 改流程；
 * 3. 新增「看运行日志」：原来只在卡片上显示 lastStatus，没有看日志的入口
 *    跑失败时用户完全不知道错在哪。
 */
@Composable
fun WorkflowScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var list by remember { mutableStateOf(listOf<Workflow>()) }
    var editing by remember { mutableStateOf<Workflow?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var importOpen by remember { mutableStateOf(false) }
    var exportOpen by remember { mutableStateOf(false) }
    var logOf by remember { mutableStateOf<Workflow?>(null) }

    fun refresh() { list = WorkflowRepository.getAll() }

    LaunchedEffect(Unit) {
        com.seltran.auto.AutomationBoot.init(context)
        refresh()
    }
    BackHandler {
        when {
            logOf != null -> logOf = null
            exportOpen -> exportOpen = false
            importOpen -> importOpen = false
            showEditor -> showEditor = false
            else -> onClose()
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoIconBtn(Icons.Rounded.ArrowBack, "返回", size = 34.dp) { onClose() }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text("工作流", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text(
                    "多节点流程：可定时/事件触发，也能让 AI 用 wf_create 现场生成",
                    fontSize = 11.sp,
                    color = Ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AutoIconBtn(Icons.Rounded.Subject, "导入 JSON", size = 34.dp) { importOpen = true }
            AutoIconBtn(Icons.Rounded.ContentCopy, "复制全部 JSON", size = 34.dp) { exportOpen = true }
            AutoIconBtn(Icons.Rounded.Add, "新建", size = 34.dp) { editing = null; showEditor = true }
        }

        if (list.isEmpty()) {
            AutoEmpty(Icons.Rounded.Schema, "还没有工作流", "点 + 新建一个骨架，或让 AI 用 wf_create 直接生成带节点的流程")
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list, key = { it.id }) { wf ->
                    WorkflowCard(
                        wf = wf,
                        onToggle = { on ->
                            WorkflowRepository.upsert(wf.copy(enabled = on))
                            if (on) TriggerEngine.arm(wf) else TriggerEngine.disarm(wf.id)
                            refresh()
                        },
                        onRun = {
                            if (wf.nodes.isEmpty()) {
                                logOf = wf
                            } else {
                                WorkflowEngine.run(wf.id)
                            }
                            refresh()
                        },
                        onEdit = { editing = wf; showEditor = true },
                        onLog = { logOf = wf },
                        onDelete = {
                            TriggerEngine.disarm(wf.id)
                            WorkflowRepository.delete(wf.id)
                            refresh()
                        },
                    )
                }
            }
        }
    }

    if (showEditor) {
        WorkflowEditor(
            wf = editing,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                WorkflowRepository.upsert(saved)
                if (saved.enabled && saved.trigger == "time") TriggerEngine.arm(saved) else TriggerEngine.disarm(saved.id)
                refresh()
                showEditor = false
            },
        )
    }

    if (importOpen) {
        ImportDialog(
            onDismiss = { importOpen = false },
            onImport = { text ->
                val (n, err) = WorkflowRepository.importJson(text)
                importOpen = false
                refresh()
                if (err != null) n to err else n to null
            },
        )
    }

    if (exportOpen) ExportDialog(onDismiss = { exportOpen = false })

    logOf?.let { wf ->
        LogDialog(wf = WorkflowRepository.get(wf.id) ?: wf, onDismiss = { logOf = null; refresh() })
    }
}

@Composable
private fun WorkflowCard(
    wf: Workflow,
    onToggle: (Boolean) -> Unit,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onLog: () -> Unit,
    onDelete: () -> Unit,
) {
    val statusColor = when (wf.lastStatus) {
        "success" -> Color(0xFF2E7D32)
        "failed" -> Color(0xFFC62828)
        "running" -> Ink2
        else -> Ink4
    }
    AutoCard {
        Column(Modifier.padding(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            wf.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (wf.enabled) Ink else Ink4,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!wf.enabled) {
                            Spacer(Modifier.width(6.dp))
                            Text("已停用", fontSize = 10.sp, color = Ink4)
                        }
                    }
                    AutoMeta("${triggerText(wf)} · ${wf.nodes.size} 个节点", Modifier.padding(top = 3.dp), color = Ink2)
                    val statusText = when (wf.lastStatus) {
                        "success" -> "上次成功"
                        "failed" -> "上次失败（点日志看原因）"
                        "running" -> "正在运行"
                        "idle" -> "还没跑过"
                        else -> wf.lastStatus
                    }
                    AutoMeta(
                        statusText + if (wf.lastRun > 0) " · ${wfFmt.format(Date(wf.lastRun))}" else "",
                        Modifier.padding(top = 2.dp),
                        color = statusColor,
                    )
                }
                ToggleDotSmall(checked = wf.enabled, onChange = onToggle)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoGhostBtn("运行", Modifier.weight(1f)) { onRun() }
                AutoGhostBtn("日志", Modifier.weight(1f)) { onLog() }
                AutoGhostBtn("编辑", Modifier.weight(1f)) { onEdit() }
                AutoIconBtn(Icons.Rounded.Delete, "删除", size = 32.dp) { onDelete() }
            }
        }
    }
}

@Composable
private fun ToggleDotSmall(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        Modifier
            .size(width = 38.dp, height = 22.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (checked) com.seltran.ui.theme.Accent else Paper2)
            .clickable { onChange(!checked) }
            .padding(2.dp),
    ) {
        Box(
            Modifier
                .size(18.dp)
                .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                .clip(RoundedCornerShape(9.dp))
                .background(if (checked) Color.White else Ink4),
        )
    }
}

@Composable
private fun WorkflowEditor(
    wf: Workflow?,
    onDismiss: () -> Unit,
    onSave: (Workflow) -> Unit,
) {
    var name by remember(wf?.id) { mutableStateOf(wf?.name ?: "") }
    var trigger by remember(wf?.id) { mutableStateOf(wf?.trigger ?: "manual") }
    var schedule by remember(wf?.id) { mutableStateOf(wf?.schedule ?: "") }
    var enabled by remember(wf?.id) { mutableStateOf(wf?.enabled ?: true) }
    // 节点必须在这里可编辑：引擎有 17 种节点，之前界面只能改名称/触发/时间，
    // 节点只能靠 AI 或粘贴整段 JSON —— 那正是"工作流不完整"。
    var nodes by remember(wf?.id) { mutableStateOf(wf?.nodes ?: emptyList()) }
    // 变量也要能在界面里填：节点参数里写 ${...} 时靠它注入初始值，
    // 之前只能由 AI 或导入 JSON 提供，用户手动加一个变量都做不到。
    var vars by remember(wf?.id) { mutableStateOf(wf?.variables ?: emptyList()) }
    var nodeDialog by remember { mutableStateOf(false) }
    var editingNode by remember { mutableStateOf<FlowNode?>(null) }

    fun idForNew(): String {
        val used = nodes.mapNotNull { it.id.removePrefix("n").toIntOrNull() }.maxOrNull() ?: 0
        return "n${used + 1}"
    }

    // 删节点时同步清掉所有指向它的连线，否则运行时会报「节点不存在」
    fun removeNode(id: String) {
        nodes = nodes.filter { it.id != id }.map { n ->
            n.copy(
                next = n.next?.takeIf { it != id },
                onError = n.onError?.takeIf { it != id },
                branches = n.branches.filterValues { it != id },
                children = n.children.filter { it != id },
            )
        }
    }

    fun moveNode(index: Int, delta: Int) {
        val to = index + delta
        if (to !in nodes.indices) return
        val list = nodes.toMutableList()
        val tmp = list[index]
        list[index] = list[to]
        list[to] = tmp
        nodes = list
    }

    fun acceptNode(node: FlowNode) {
        val editing = editingNode
        if (editing != null) {
            nodes = nodes.map { if (it.id == editing.id) node else it }
        } else {
            val list = nodes.toMutableList()
            // 线性编写：末尾节点还没接下一跳时自动接上（要分支就编辑末尾节点自己设）
            if (list.isNotEmpty()) {
                val last = list.last()
                if (last.next == null && last.branches.isEmpty() && last.type != NodeType.PARALLEL) {
                    list[list.lastIndex] = last.copy(next = node.id)
                }
            }
            list.add(node)
            nodes = list
        }
        nodeDialog = false
        editingNode = null
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(Paper).windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "取消", size = 34.dp) { onDismiss() }
                Text(
                    if (wf == null) "新建工作流" else "编辑工作流",
                    Modifier.weight(1f).padding(start = 4.dp),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                )
                AutoMainBtn("保存", enabled = name.isNotBlank()) {
                    if (name.isBlank()) return@AutoMainBtn
                    val base = wf ?: Workflow(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        trigger = trigger,
                        schedule = schedule,
                    )
                    onSave(
                        base.copy(
                            name = name,
                            trigger = trigger,
                            schedule = if (trigger == "manual") "" else schedule,
                            enabled = enabled,
                            nodes = nodes,
                            variables = vars,
                            // start 指向第一个节点：界面写出来的图都是线性主线
                            start = nodes.firstOrNull()?.id ?: "",
                        ),
                    )
                }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column {
                    AutoLabel("名称")
                    AutoField(name, { name = it }, "例如：每日早报")
                }

                if (wf == null) {
                    Column {
                        AutoLabel("从模板开始（节点已连好，保存即可运行）")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(WorkflowTemplates.all, key = { it.key }) { t ->
                                AutoChip(t.label, false) {
                                    name = t.name
                                    trigger = t.trigger
                                    schedule = t.schedule
                                    // 走与「导入 JSON」完全相同的解析路径，不留第二套解析
                                    val parsed = runCatching {
                                        Workflow.fromJson(
                                            JSONObject().put("name", t.name).put("nodes", JSONArray(t.nodesJson)),
                                        )
                                    }.getOrNull()
                                    if (parsed != null) nodes = parsed.nodes
                                }
                            }
                        }
                    }
                }

                Column {
                    AutoLabel("触发方式")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutoChip("手动 / AI", trigger == "manual", Modifier.weight(1f)) { trigger = "manual" }
                        AutoChip("定时", trigger == "time", Modifier.weight(1f)) { trigger = "time" }
                        AutoChip("系统事件", trigger == "event", Modifier.weight(1f)) { trigger = "event" }
                    }
                }
                when (trigger) {
                    "time" -> Column {
                        AutoLabel("时间规则")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AutoChip("每天 HH:mm", schedule.startsWith("daily:"), Modifier.weight(1f)) {
                                schedule = "daily:08:30"
                            }
                            AutoChip("每 N 分钟", schedule.startsWith("interval:"), Modifier.weight(1f)) {
                                schedule = "interval:30m"
                            }
                            AutoChip("cron", schedule.startsWith("cron:"), Modifier.weight(1f)) {
                                schedule = "cron:30 8 * * *"
                            }
                        }
                        AutoField(schedule, { schedule = it }, "daily:08:30", Modifier.padding(top = 8.dp))
                        AutoMeta(
                            "daily:HH:mm 每天同一时刻；interval:30m 每 30 分钟；cron:分 时 日 月 周",
                            Modifier.padding(top = 5.dp),
                        )
                    }
                    "event" -> Column {
                        AutoLabel("事件")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("boot" to "开机", "user_present" to "解锁", "screen_on" to "亮屏")
                                .forEach { (v, label) -> AutoChip(label, schedule == v) { schedule = v } }
                        }
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("screen_off" to "息屏", "connectivity" to "网络变化")
                                .forEach { (v, label) -> AutoChip(label, schedule == v) { schedule = v } }
                        }
                    }
                    else -> Column {
                        AutoMeta("手动触发：点卡片上的「运行」，或让 AI 调 wf_trigger 点燃。")
                    }
                }
                Column {
                    AutoLabel("启用")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutoChip("启用", enabled) { enabled = true }
                        AutoChip("停用", !enabled) { enabled = false }
                    }
                }

                Column {
                    AutoLabel("变量（可选，节点里用 ${'$'}{名字} 引用）")
                    vars.forEachIndexed { i, v ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AutoField(
                                v.name,
                                { nv -> vars = vars.toMutableList().also { it[i] = v.copy(name = nv) } },
                                "名字",
                                Modifier.weight(1f),
                            )
                            AutoField(
                                v.default,
                                { nv -> vars = vars.toMutableList().also { it[i] = v.copy(default = nv) } },
                                "默认值",
                                Modifier.weight(1f),
                            )
                            AutoChip("删", false) { vars = vars.filterIndexed { k, _ -> k != i } }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AutoGhostBtn("+ 加一个变量", Modifier.weight(1f)) {
                            vars = vars + Variable(name = "v${vars.size + 1}", default = "")
                        }
                    }
                }

                // ══ 节点：完整增删改 + 连线 ══
                Column {
                    AutoLabel("节点（${nodes.size} 个，按连线执行）")
                    if (nodes.isEmpty()) {
                        AutoMeta(
                            "还没有节点。点下面「添加节点」逐个搭，或用上面的模板 / 让 AI 用 wf_create 生成。",
                            color = Ink4,
                        )
                    }
                    nodes.forEachIndexed { i, n ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Paper2)
                                .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${i + 1}. ${n.id}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Ink,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(n.type.value, fontSize = 10.sp, color = Ink3)
                                }
                                AutoMeta(
                                    nodeSummary(n).ifBlank { "（无参数）" },
                                    Modifier.padding(top = 2.dp),
                                    color = Ink2,
                                )
                                val link = buildString {
                                    n.next?.let { append("→ $it  ") }
                                    if (n.branches.isNotEmpty()) {
                                        n.branches.forEach { (k, v) -> append("$k:$v  ") }
                                    }
                                    if (n.children.isNotEmpty()) append("∥ ${n.children.joinToString(",")}  ")
                                    n.onError?.let { append("err→ $it") }
                                }
                                if (link.isNotBlank()) AutoMeta(link, Modifier.padding(top = 1.dp), color = Ink4)
                            }
                            AutoIconBtn(Icons.Rounded.ArrowUpward, "上移", size = 26.dp, enabled = i > 0) {
                                moveNode(i, -1)
                            }
                            AutoIconBtn(
                                Icons.Rounded.ArrowDownward, "下移", size = 26.dp, enabled = i < nodes.lastIndex,
                            ) { moveNode(i, 1) }
                            AutoIconBtn(Icons.Rounded.Edit, "编辑", size = 26.dp) {
                                editingNode = n
                                nodeDialog = true
                            }
                            AutoIconBtn(Icons.Rounded.Delete, "删除", size = 26.dp) { removeNode(n.id) }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AutoGhostBtn("+ 添加节点", Modifier.weight(1f)) {
                            editingNode = null
                            nodeDialog = true
                        }
                        AutoGhostBtn("清空节点", Modifier.weight(1f)) { nodes = emptyList() }
                    }
                }
            }
        }
    }

    if (nodeDialog) {
        NodeEditorDialog(
            initial = editingNode,
            allIds = nodes.map { it.id },
            autoId = idForNew(),
            onDismiss = {
                nodeDialog = false
                editingNode = null
            },
            onSave = { acceptNode(it) },
        )
    }
}

/** 导入工作流 JSON。 */
@Composable
private fun ImportDialog(onDismiss: () -> Unit, onImport: (String) -> Pair<Int, String?>) {
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "取消", size = 34.dp) { onDismiss() }
                Text(
                    "导入工作流 JSON",
                    Modifier.weight(1f).padding(start = 4.dp),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                )
                AutoMainBtn("导入", enabled = text.isNotBlank()) {
                    val (n, err) = onImport(text)
                    result = if (err != null) "导入失败：$err" else "已导入 $n 个工作流"
                }
            }
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AutoMeta("支持单个对象或数组；同 id 的工作流会被覆盖。结构见 wf_create 工具说明。")
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 420.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Paper2)
                        .padding(11.dp),
                ) {
                    if (text.isEmpty()) {
                        Text("{\"name\":\"每日早报\",\"trigger\":\"time\",\"schedule\":\"daily:08:30\",\"nodes\":[…] }", fontSize = 11.5.sp, color = Ink4, fontFamily = FontFamily.Monospace)
                    }
                    androidx.compose.foundation.text.BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontSize = 12.sp,
                            color = Ink,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 17.sp,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (result.isNotBlank()) AutoMeta(result, color = Ink2)
            }
        }
    }
}

/** 最近一次运行日志。 */
@Composable
private fun LogDialog(wf: Workflow, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "关闭", size = 34.dp) { onDismiss() }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(wf.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink, maxLines = 1)
                    AutoMeta("状态：${wf.lastStatus} · ${if (wf.lastRun > 0) wfFmt.format(Date(wf.lastRun)) else "未运行"}")
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Paper3)
                    .padding(12.dp),
            ) {
                if (wf.lastLog.isBlank()) {
                    Text(
                        if (wf.nodes.isEmpty()) "这个工作流还没有节点，先让 AI 用 wf_create 生成，或导入 JSON。"
                        else "还没有运行日志，点卡片上的「运行」跑一次。",
                        fontSize = 12.sp,
                        color = Ink3,
                        lineHeight = 18.sp,
                    )
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Text(
                            wf.lastLog,
                            fontSize = 11.5.sp,
                            color = Ink2,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
        }
    }
}

/** 导出全部工作流 JSON（复制到剪贴板）：AI 侧可以拿去改，改完再导入回来。 */
@Composable
private fun ExportDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val text = remember { WorkflowRepository.exportAll() }
    var copied by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "关闭", size = 34.dp) { onDismiss() }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("工作流 JSON", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    AutoMeta(if (copied) "已复制到剪贴板" else "复制后可交给 AI 改，改完从「导入 JSON」贴回来")
                }
                AutoMainBtn("复制") {
                    runCatching {
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("seltran-workflows", text))
                        copied = true
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Paper3)
                    .padding(12.dp),
            ) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text(
                        text,
                        fontSize = 11.sp,
                        color = Ink2,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
    }
}

