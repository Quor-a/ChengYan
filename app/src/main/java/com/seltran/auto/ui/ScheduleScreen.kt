package com.seltran.auto.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import com.seltran.auto.schedule.AutomationScheduler
import com.seltran.auto.schedule.AutomationTask
import com.seltran.auto.schedule.AutomationTaskStore
import com.seltran.ui.ChatViewModel
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/** RRULE 星期代码 ↔ 中文。 */
private val RRULE_DAYS = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
private val RRULE_DAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")
private val fmtMin = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
private val fmtDay = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

/** 今天（"yyyy-MM-dd"）：重复任务的锚点日期默认就用它。 */
private fun todayStr(): String = fmtDay.format(Date())

/** 时刻文案 "HH:mm"。 */
private fun hmLabel(h: Int, m: Int): String = String.format(Locale.US, "%02d:%02d", h, m)

private fun todayRruleDay(): String = when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
    Calendar.MONDAY -> "MO"
    Calendar.TUESDAY -> "TU"
    Calendar.WEDNESDAY -> "WE"
    Calendar.THURSDAY -> "TH"
    Calendar.FRIDAY -> "FR"
    Calendar.SATURDAY -> "SA"
    else -> "SU"
}

private fun buildRrule(freq: String, interval: Int, days: Set<String>, monthDay: Int, yearMonth: Int): String {
    val sb = StringBuilder("FREQ=$freq")
    if (interval > 1) sb.append(";INTERVAL=$interval")
    when (freq) {
        "WEEKLY" -> {
            val d = if (days.isEmpty()) setOf(todayRruleDay()) else days
            sb.append(";BYDAY=").append(d.joinToString(","))
        }
        "MONTHLY" -> sb.append(";BYMONTHDAY=$monthDay")
        "YEARLY" -> sb.append(";BYMONTH=$yearMonth;BYMONTHDAY=$monthDay")
    }
    return sb.toString()
}

private data class RruleUi(
    val freq: String = "DAILY",
    val interval: Int = 1,
    val days: Set<String> = emptySet(),
    val monthDay: Int = 1,
    val yearMonth: Int = 1,
)

private fun parseRrule(rrule: String): RruleUi {
    if (rrule.isBlank()) return RruleUi()
    val p = rrule.split(";").mapNotNull { kv ->
        val i = kv.indexOf("=")
        if (i < 0) null else kv.substring(0, i).trim().uppercase() to kv.substring(i + 1).trim()
    }.toMap()
    return RruleUi(
        freq = p["FREQ"] ?: "DAILY",
        interval = p["INTERVAL"]?.toIntOrNull() ?: 1,
        days = p["BYDAY"]?.split(",")?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet(),
        monthDay = p["BYMONTHDAY"]?.toIntOrNull() ?: 1,
        yearMonth = p["BYMONTH"]?.toIntOrNull() ?: 1,
    )
}

/**
 * 定时任务页。
 * 与常规做法的差异只有视觉与两处交互：
 * 1. 编辑器从 AlertDialog 换成整页弹层 —— 表单有「日期 / 时间 / 频率 / 间隔 / 星期 /
 *    结束日期 / 目标会话」七八组字段，塞进对话框在窄屏上只能滚动着填，很难用；
 * 2. 目标会话用 `ChatViewModel.hub` 读真实会话列表（强依赖 ViewModel 单例
 *    没有实例时整个选择器不可用），没实例就明确写「当前会话」。
 */
@Composable
fun ScheduleScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(listOf<AutomationTask>()) }
    var editing by remember { mutableStateOf<AutomationTask?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    fun refresh() { tasks = AutomationTaskStore.load(context) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.seltran.auto.AutomationBoot.init(context)
        refresh()
    }
    BackHandler {
        if (showEditor) showEditor = false else onClose()
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        // 顶栏
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoIconBtn(Icons.Rounded.ArrowBack, "返回", size = 34.dp) { onClose() }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text("定时任务", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text(
                    "到点发通知；带指令的任务会直接在会话里让 AI 执行",
                    fontSize = 11.sp,
                    color = Ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AutoIconBtn(Icons.Rounded.Add, "新建任务", size = 34.dp) {
                editing = null
                showEditor = true
            }
        }

        if (tasks.isEmpty()) {
            AutoEmpty(Icons.Rounded.Alarm, "还没有定时任务", "点右上角 + 新建，或直接让 AI「每天早上 8 点提醒我…」")
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(tasks, key = { it.id }) { task ->
                    ScheduleCard(
                        task = task,
                        onToggle = { on ->
                            val updated = task.copy(enabled = on)
                            AutomationTaskStore.addOrUpdate(context, updated)
                            if (on) AutomationScheduler.schedule(context, updated)
                            else AutomationScheduler.cancel(context, task.id)
                            refresh()
                        },
                        onEdit = { editing = task; showEditor = true },
                        onDelete = {
                            AutomationScheduler.cancel(context, task.id)
                            AutomationTaskStore.remove(context, task.id)
                            refresh()
                        },
                    )
                }
            }
        }
    }

    if (showEditor) {
        TaskEditor(
            task = editing,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                AutomationTaskStore.addOrUpdate(context, saved)
                AutomationScheduler.ensureChannel(context)
                AutomationScheduler.schedule(context, saved)
                refresh()
                showEditor = false
            },
        )
    }
}

@Composable
private fun ScheduleCard(
    task: AutomationTask,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val at = task.scheduledAt.substringAfter(" ", "").takeIf { it.contains(":") }
    val ruleText = if (task.scheduleType == "once") "一次性 · ${task.scheduledAt}"
    else (AutomationScheduler.humanRrule(task.rrule).takeIf { it.isNotBlank() } ?: task.rrule) +
        (at?.let { " $it" } ?: "")
    val next = AutomationScheduler.nextTriggerTime(task)

    AutoCard {
        Column(Modifier.padding(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            task.title,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (task.enabled) Ink else Ink4,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!task.enabled) {
                            Spacer(Modifier.width(6.dp))
                            Text("已暂停", fontSize = 10.sp, color = Ink4)
                        }
                    }
                    AutoMeta(ruleText, Modifier.padding(top = 3.dp), color = Ink2)
                    if (task.content.isNotBlank()) {
                        AutoMeta("指令：" + task.content, Modifier.padding(top = 2.dp))
                    }
                    if (next != null && task.enabled) {
                        AutoMeta("下次 ${fmtMin.format(Date(next))}", Modifier.padding(top = 2.dp), color = Ink4)
                    }
                }
                // 开关：自绘（Material 的 Switch 在这套浅灰配色里显得很跳）
                ToggleDot(checked = task.enabled, onChange = onToggle)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.Edit, "编辑", size = 30.dp) { onEdit() }
                AutoIconBtn(Icons.Rounded.Delete, "删除", size = 30.dp) { onDelete() }
            }
        }
    }
}

/** 极简开关：一颗深色圆点滑动。 */
@Composable
private fun ToggleDot(checked: Boolean, onChange: (Boolean) -> Unit) {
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
                .background(if (checked) androidx.compose.ui.graphics.Color.White else Ink4),
        )
    }
}

/** 全屏编辑弹层。 */
@Composable
private fun TaskEditor(
    task: AutomationTask?,
    onDismiss: () -> Unit,
    onSave: (AutomationTask) -> Unit,
) {
    val context = LocalContext.current
    val isNew = task == null
    var title by remember(task?.id) { mutableStateOf(task?.title ?: "") }
    var content by remember(task?.id) { mutableStateOf(task?.content ?: "") }

    // 触发时刻 + 开始日期。
    // 🔴 重复任务也必须有"几点"：RRULE（FREQ=DAILY/WEEKLY…）只描述多久一次，
    //    具体几点由锚点 scheduledAt 承载。之前重复任务不给锚点，结果只能在
    //    「你创建它的那一分钟」触发 —— 这是这块面板最要命的缺口。
    val anchorParts = (task?.scheduledAt ?: "").split(" ")
    var atHour by remember(task?.id) {
        mutableStateOf(anchorParts.getOrNull(1)?.substringBefore(":")?.toIntOrNull() ?: 8)
    }
    var atMinute by remember(task?.id) {
        mutableStateOf(anchorParts.getOrNull(1)?.substringAfter(":", "0")?.toIntOrNull() ?: 0)
    }
    var startDate by remember(task?.id) { mutableStateOf(anchorParts.getOrNull(0) ?: "") }
    var scheduleType by remember(task?.id) { mutableStateOf(task?.scheduleType ?: "recurring") }
    var endAt by remember(task?.id) { mutableStateOf(task?.endAt ?: "") }
    var targetMode by remember(task?.id) {
        mutableStateOf(if (task?.autoNew == true) "auto" else if (task?.cwds.isNullOrBlank()) "default" else "specific")
    }
    var selectedConvId by remember(task?.id) { mutableStateOf(task?.cwds ?: "") }

    val initOnce = if (task?.scheduleType == "once" && !task.scheduledAt.isNullOrBlank()) task.scheduledAt.split(" ") else listOf("", "")
    var onceDate by remember(task?.id) { mutableStateOf(initOnce.getOrNull(0) ?: "") }
    var onceTime by remember(task?.id) { mutableStateOf(initOnce.getOrNull(1) ?: "") }

    val initR = parseRrule(task?.rrule ?: "")
    var freq by remember(task?.id) { mutableStateOf(initR.freq) }
    var interval by remember(task?.id) { mutableStateOf(initR.interval) }
    var days by remember(task?.id) { mutableStateOf(initR.days) }
    var monthDay by remember(task?.id) { mutableStateOf(initR.monthDay) }
    var yearMonth by remember(task?.id) { mutableStateOf(initR.yearMonth) }
    var dateError by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Paper)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            // 弹层顶栏
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "取消", size = 34.dp) { onDismiss() }
                Text(
                    if (isNew) "新建定时任务" else "编辑定时任务",
                    Modifier.weight(1f).padding(start = 4.dp),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                )
                AutoMainBtn("保存", enabled = title.isNotBlank()) {
                    if (title.isBlank()) return@AutoMainBtn
                    val (finalAt, finalRrule) = if (scheduleType == "once") {
                        if (onceDate.isBlank() || onceTime.isBlank()) {
                            dateError = true; return@AutoMainBtn
                        }
                        "$onceDate $onceTime" to ""
                    } else {
                        // 锚点 = 起始日期 + 触发时刻。少了它，RRULE 只知道"每天"、
                        // 不知道"几点"，任务就只能在创建它的那一分钟触发。
                        "${startDate.ifBlank { todayStr() }} ${hmLabel(atHour, atMinute)}" to
                            buildRrule(freq, interval, days, monthDay, yearMonth)
                    }
                    val saved = (task ?: AutomationTask(id = UUID.randomUUID().toString(), title = title)).copy(
                        title = title,
                        content = content,
                        scheduleType = scheduleType,
                        scheduledAt = finalAt,
                        rrule = finalRrule,
                        endAt = if (scheduleType == "recurring") endAt.trim() else "",
                        cwds = if (targetMode == "specific") selectedConvId.trim() else "",
                        autoNew = targetMode == "auto",
                        enabled = task?.enabled ?: true,
                        createdAt = task?.createdAt ?: System.currentTimeMillis(),
                    )
                    onSave(saved)
                }
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column {
                    AutoLabel("任务名称")
                    AutoField(title, { title = it }, "例如：早会提醒")
                }
                Column {
                    AutoLabel("到点要 AI 做什么（可留空，仅提醒）")
                    // 模板：一句话填好「名称 + 完整指令 + 推荐时刻 + 推荐频率」，
                    // 空文本框对用户不友好，而指令写得粗，模型跑出来的结果也粗。
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ScheduleTemplates.all, key = { it.key }) { t ->
                            AutoChip(t.label, content.trim() == t.prompt.trim()) {
                                content = t.prompt
                                if (title.isBlank()) title = t.title
                                atHour = t.hour
                                atMinute = t.minute
                                if (scheduleType == "recurring") freq = t.freq
                            }
                        }
                    }
                    AutoField(
                        content,
                        { content = it },
                        "写清要它做什么、按什么顺序、多长（比如：先看我今天的安排，再给三条建议）",
                        Modifier.padding(top = 7.dp),
                        singleLine = false,
                        minHeight = 132.dp,
                    )
                    AutoMeta(
                        if (content.isBlank()) "留空 = 到点只弹提醒，不惊动 AI"
                        else "${content.length} 字 · 到点会原样交给 AI 执行，写得越具体结果越稳",
                        Modifier.padding(top = 5.dp),
                        color = Ink4,
                    )
                }

                Column {
                    AutoLabel("触发方式")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutoChip("仅一次", scheduleType == "once", Modifier.weight(1f)) { scheduleType = "once" }
                        AutoChip("重复", scheduleType == "recurring", Modifier.weight(1f)) { scheduleType = "recurring" }
                    }
                }

                if (scheduleType == "once") {
                    Column {
                        AutoLabel("触发时刻")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoGhostBtn(if (onceDate.isBlank()) "选日期" else onceDate, Modifier.weight(1f)) {
                                val c = Calendar.getInstance()
                                AutomationScheduler.parseLocal("$onceDate 00:00")?.let { c.timeInMillis = it }
                                DatePickerDialog(
                                    context,
                                    { _, y, m, d ->
                                        onceDate = String.format("%04d-%02d-%02d", y, m + 1, d)
                                        dateError = false
                                    },
                                    c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH),
                                ).show()
                            }
                            AutoGhostBtn(if (onceTime.isBlank()) "选时间" else onceTime, Modifier.weight(1f)) {
                                val c = Calendar.getInstance()
                                if (onceTime.contains(":")) {
                                    val p = onceTime.split(":")
                                    c.set(Calendar.HOUR_OF_DAY, p.getOrNull(0)?.toIntOrNull() ?: 0)
                                    c.set(Calendar.MINUTE, p.getOrNull(1)?.toIntOrNull() ?: 0)
                                }
                                TimePickerDialog(
                                    context,
                                    { _, h, m ->
                                        onceTime = String.format("%02d:%02d", h, m)
                                        dateError = false
                                    },
                                    c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true,
                                ).show()
                            }
                        }
                        Row(
                            Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(
                                "5 分钟后" to 5L,
                                "30 分钟后" to 30L,
                                "1 小时后" to 60L,
                                "明早 8 点" to -1L,
                            ).forEach { (label, mins) ->
                                AutoChip(label, false) {
                                    val c = Calendar.getInstance()
                                    if (mins > 0) {
                                        c.timeInMillis = System.currentTimeMillis() + mins * 60_000L
                                    } else {
                                        c.add(Calendar.DAY_OF_YEAR, 1)
                                        c.set(Calendar.HOUR_OF_DAY, 8)
                                        c.set(Calendar.MINUTE, 0)
                                    }
                                    onceDate = fmtDay.format(Date(c.timeInMillis))
                                    onceTime = String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
                                    dateError = false
                                }
                            }
                        }
                        if (dateError) {
                            Text("日期和时间都要选", Modifier.padding(top = 5.dp), fontSize = 11.sp, color = com.seltran.ui.theme.Accent)
                        }
                    }
                } else {
                    Column {
                        AutoLabel("触发时刻")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoGhostBtn(hmLabel(atHour, atMinute), Modifier.weight(1f)) {
                                TimePickerDialog(
                                    context,
                                    { _, h, m -> atHour = h; atMinute = m },
                                    atHour, atMinute, true,
                                ).show()
                            }
                            AutoGhostBtn(
                                if (startDate.isBlank()) "今天开始" else "从 $startDate 起",
                                Modifier.weight(1f),
                            ) {
                                val c = Calendar.getInstance()
                                AutomationScheduler.parseLocal("${startDate.ifBlank { todayStr() }} 00:00")
                                    ?.let { c.timeInMillis = it }
                                DatePickerDialog(
                                    context,
                                    { _, y, m, d -> startDate = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d) },
                                    c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH),
                                ).show()
                            }
                        }
                        Row(
                            Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(8 to 0, 12 to 30, 21 to 0).forEach { (h, m) ->
                                AutoChip(hmLabel(h, m), atHour == h && atMinute == m) { atHour = h; atMinute = m }
                            }
                            if (startDate.isNotBlank()) {
                                AutoChip("清除起始日", false) { startDate = "" }
                            }
                        }
                    }
                    Column {
                        AutoLabel("重复频率")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("DAILY" to "每天", "WEEKLY" to "每周", "MONTHLY" to "每月", "YEARLY" to "每年")
                                .forEach { (f, label) ->
                                    AutoChip(label, freq == f, Modifier.weight(1f)) { freq = f }
                                }
                        }
                    }
                    Column {
                        AutoLabel("间隔")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoField(
                                interval.toString(),
                                { it.toIntOrNull()?.let { v -> if (v in 1..365) interval = v } },
                                "1",
                                Modifier.width(76.dp),
                                keyboardType = KeyboardType.Number,
                            )
                            Text(
                                when (freq) {
                                    "WEEKLY" -> "周"
                                    "MONTHLY" -> "个月"
                                    "YEARLY" -> "年"
                                    else -> "天"
                                } + "一次",
                                fontSize = 12.sp,
                                color = Ink3,
                            )
                        }
                    }
                    if (freq == "WEEKLY") {
                        Column {
                            AutoLabel("星期几（可多选）")
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                RRULE_DAYS.forEachIndexed { i, code ->
                                    AutoChip(
                                        RRULE_DAY_LABELS[i],
                                        days.contains(code),
                                        Modifier.weight(1f),
                                    ) {
                                        days = if (days.contains(code)) days - code else days + code
                                    }
                                }
                            }
                        }
                    }
                    if (freq == "MONTHLY" || freq == "YEARLY") {
                        Column {
                            AutoLabel("几号")
                            AutoField(
                                monthDay.toString(),
                                { it.toIntOrNull()?.let { v -> if (v in 1..31) monthDay = v } },
                                "1",
                                Modifier.width(90.dp),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                    }
                    if (freq == "YEARLY") {
                        Column {
                            AutoLabel("几月")
                            AutoField(
                                yearMonth.toString(),
                                { it.toIntOrNull()?.let { v -> if (v in 1..12) yearMonth = v } },
                                "1",
                                Modifier.width(90.dp),
                                keyboardType = KeyboardType.Number,
                            )
                        }
                    }
                    Column {
                        AutoLabel("结束日期（可选，留空=一直重复）")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            AutoGhostBtn(if (endAt.isBlank()) "选日期" else endAt, Modifier.weight(1f)) {
                                val c = Calendar.getInstance()
                                AutomationScheduler.parseLocal("$endAt 23:59")?.let { c.timeInMillis = it }
                                DatePickerDialog(
                                    context,
                                    { _, y, m, d -> endAt = String.format("%04d-%02d-%02d", y, m + 1, d) },
                                    c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH),
                                ).show()
                            }
                            if (endAt.isNotBlank()) {
                                AutoChip("清除", false) { endAt = "" }
                            }
                        }
                    }
                }

                // 保存前就把"下一次到底几点响"摆出来：规则填错不用等到它不响才发现
                AutoCard {
                    Column(Modifier.padding(12.dp)) {
                        val previewTask = AutomationTask(
                            id = "draft",
                            title = "draft",
                            scheduleType = scheduleType,
                            scheduledAt = if (scheduleType == "once") "$onceDate $onceTime".trim()
                            else "${startDate.ifBlank { todayStr() }} ${hmLabel(atHour, atMinute)}",
                            rrule = if (scheduleType == "recurring") buildRrule(freq, interval, days, monthDay, yearMonth) else "",
                            endAt = if (scheduleType == "recurring") endAt.trim() else "",
                        )
                        val draftNext = AutomationScheduler.nextTriggerTime(previewTask)
                        AutoMeta("日程确认", color = Ink3)
                        AutoMeta(
                            when {
                                draftNext != null -> "下次触发：" + fmtMin.format(Date(draftNext))
                                scheduleType == "once" -> "还没选好日期和时间"
                                else -> "当前规则算不出下次触发，检查一下日期与时刻"
                            },
                            Modifier.padding(top = 3.dp),
                            color = if (draftNext != null) Ink2 else com.seltran.ui.theme.Accent,
                        )
                        AutoMeta(
                            if (content.isBlank()) "到点只提醒，不叫 AI"
                            else "到点会把指令交给 AI 执行，完成后补一条「已完成」通知",
                            Modifier.padding(top = 2.dp),
                            color = Ink4,
                        )
                    }
                }

                Column {
                    AutoLabel("任务落在哪个会话")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AutoChip("当前会话", targetMode == "default", Modifier.weight(1f)) { targetMode = "default" }
                        AutoChip("每次新建", targetMode == "auto", Modifier.weight(1f)) { targetMode = "auto" }
                        AutoChip("指定会话", targetMode == "specific", Modifier.weight(1f)) { targetMode = "specific" }
                    }
                    if (targetMode == "specific") {
                        val convs = ChatViewModel.hub?.conversations.orEmpty().sortedByDescending { it.updated }
                        if (convs.isEmpty()) {
                            Text(
                                "当前没有可选的会话（打开一次聊天页后这里会列出对话）",
                                Modifier.padding(top = 6.dp),
                                fontSize = 11.5.sp,
                                color = Ink3,
                            )
                        } else {
                            Column(
                                Modifier
                                    .padding(top = 6.dp)
                                    .heightIn(max = 200.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Paper2)
                                    .padding(4.dp),
                            ) {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    items(convs, key = { it.id }) { c ->
                                        val sel = selectedConvId == c.id.toString()
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (sel) Paper3 else androidx.compose.ui.graphics.Color.Transparent)
                                                .clickable { selectedConvId = c.id.toString() }
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(14.dp)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (sel) com.seltran.ui.theme.Accent else Paper3)
                                                    .padding(3.dp),
                                            ) {
                                                if (sel) {
                                                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)).background(androidx.compose.ui.graphics.Color.White))
                                                }
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    c.title.ifBlank { "未命名对话" },
                                                    fontSize = 13.sp,
                                                    color = Ink,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (targetMode == "auto") {
                        Text(
                            "每次触发都新开一个会话，不打扰你正在聊的内容",
                            Modifier.padding(top = 6.dp),
                            fontSize = 11.5.sp,
                            color = Ink3,
                        )
                    } else {
                        Text(
                            "写到当前打开的会话；应用没在前台时退化为只发通知",
                            Modifier.padding(top = 6.dp),
                            fontSize = 11.5.sp,
                            color = Ink3,
                        )
                    }
                }
            }
        }
    }
}
