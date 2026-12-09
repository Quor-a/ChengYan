package com.seltran.ui.components

/*
 * 活动流 —— 语义完整移植自 开源上游 的 ActivityStream.kt / ActivityStreamView.kt / ActivityDetailSheet.kt：
 *   · 一轮回复里「思考 + 工具调用」逐条明细：汇总行（按类别计数：「思考、运行了 N 条命令、…」）
 *     + 每条一行（图标 + 一句话描述，失败红字，同一动作 ×N 折叠）
 *   · 点任意一条 → 底部弹层看完整细节（按类别分派：命令/文件/搜索/思考/通用）
 *   · 标题解析：display_intent → 按类别回退提取参数（命令/路径/关键词）→ 工具名
 * 视觉为Seltran原创暖纸×墨×陶土橙。
 */

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import com.seltran.ui.theme.FontCJK
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.*
import org.json.JSONObject

/* ---------- 类别（对齐 上游 ActivityCategory，映射到Seltran的 11 手机领域 + 通用工具） ---------- */

enum class ActivityCat(val unitLabel: String, val detailTitle: String) {
    THINK("思考", "思考"),
    COMMAND("条命令", "运行命令"),
    READ_FILE("个文件", "读取文件"),
    WRITE_FILE("个文件", "写入文件"),
    DELETE_FILE("个文件", "删除文件"),
    SEARCH("次搜索", "搜索"),
    WEB("次网页", "网络能力"),
    PHONE("次手机", "操作手机"),
    CALENDAR("次日历", "读写日历"),
    ALARM("次提醒", "设置提醒"),
    DEVICE("次设备", "控制设备"),
    MEDIA("次媒体", "读取媒体"),
    APPS("次应用", "操作应用"),
    LOCATION("次定位", "获取定位"),
    TOOL("个工具", "调用工具"),
}

data class ActivityEntry(
    val category: ActivityCat,
    val title: String,
    val toolName: String = "",
    val args: String = "",
    val result: String? = null,
    val failed: Boolean = false,
    val durationMs: Long = 0,
    /**
     * 已经算好的结构化事实。
     *
     * 为什么要带着它而不是让行自己算：一条消息里 N 个工具，汇总行要报
     * 「写入 2 个文件 · 共 24.3 KB」，行内要报「写入 a.md · 1.2 KB」——
     * 两处各算一遍既费又可能不一致。在构建条目时算一次，谁要谁读。
     */
    val facts: ToolFacts? = null,
) {
    val isThink: Boolean get() = category == ActivityCat.THINK
    /** 这条调用的体积（写入/读取/生成的字节），汇总用。 */
    val bytes: Long get() = facts?.bytesWritten ?: 0
}

/**
 * 工具名 + 参数 → 类别。
 *
 * 🔴 旧实现只看工具名：`workspace` / `phone_files` / `seltranbox` 这种「一个工具多动作」
 * 被一律判成「读取文件」，于是写了 3 个文件，汇总行说的是「读取了 3 个文件」——
 * 用户看到的数字和实际发生的事完全对不上。判据必须落在 **action** 上（见 [actionOpOf]）。
 */
fun activityCategoryOf(toolName: String, args: String = ""): ActivityCat {
    val n = toolName.trim()
    val low = n.lowercase()
    val op = actionOpOf(n, args)
    // ① 文件类动作（写 / 删 / 读 / 列目录）优先 —— 这是最能说清「干了什么」的一层
    when (op) {
        "write", "append", "generate" -> return ActivityCat.WRITE_FILE
        "delete" -> return ActivityCat.DELETE_FILE
        "read" -> if (low in setOf("workspace", "phone_files") || low.endsWith("_files")) return ActivityCat.READ_FILE
        "list", "mkdir", "move" -> return ActivityCat.READ_FILE
    }
    // ② 命令 / 终端（含脚本匣的 shell、无线的 adb_shell）
    if (low.contains("command") || low.contains("shell") || low.contains("terminal") ||
        low == "linux" || low == "adb_shell"
    ) return ActivityCat.COMMAND
    // ③ 手机域：去掉 phone_ 前缀后按域名判，比 contains 精准
    val domain = low.removePrefix("phone_")
    return when {
        low.startsWith("phone_") -> when (domain) {
            "info", "device", "sys" -> ActivityCat.DEVICE
            "contacts", "sms", "calls" -> ActivityCat.PHONE
            "calendar" -> ActivityCat.CALENDAR
            "media" -> ActivityCat.MEDIA
            "location" -> ActivityCat.LOCATION
            "alarm" -> ActivityCat.ALARM
            "apps" -> ActivityCat.APPS
            "screen" -> ActivityCat.DEVICE
            else -> ActivityCat.PHONE
        }
        low == "web_search" -> ActivityCat.WEB
        low == "browser" -> ActivityCat.WEB
        low.startsWith("mcp_") || low.startsWith("conn_") -> ActivityCat.TOOL
        low == "memory" -> ActivityCat.TOOL
        low == "write_document" -> ActivityCat.WRITE_FILE
        low == "image_gen" || low == "video_gen" || low == "vision" || low == "screenshot" -> ActivityCat.MEDIA
        low == "speak" -> ActivityCat.TOOL
        low.contains("search") -> ActivityCat.WEB
        else -> ActivityCat.TOOL
    }
}

private val INTENT_KEYS = listOf("display_intent", "intent", "description", "summary", "purpose")

/** 标题解析（上游 ActivityTitleResolver）：display_intent → 参数回退 → 类别名。 */
fun resolveActivityTitle(category: ActivityCat, toolName: String, args: String): String {
    val raw = args.trim()
    if (raw.startsWith("{")) {
        val o = runCatching { JSONObject(raw) }.getOrNull()
        if (o != null) {
            for (k in INTENT_KEYS) {
                val v = o.optString(k, "").trim()
                if (v.isNotEmpty() && v.length <= 200) return v
            }
            // 按类别回退取最有信息量的值
            fun s(vararg keys: String): String? = keys.firstOrNull { o.optString(it, "").trim().isNotEmpty() }?.let { o.optString(it).trim() }
            val v = when (category) {
                ActivityCat.COMMAND -> s("command", "cmd", "script", "code", "input")
                ActivityCat.WRITE_FILE, ActivityCat.READ_FILE, ActivityCat.DELETE_FILE -> s("path", "file_path", "filename", "file")
                ActivityCat.SEARCH, ActivityCat.WEB -> s("query", "keyword", "q", "pattern")
                ActivityCat.CALENDAR -> s("title", "event", "name")
                ActivityCat.ALARM -> s("label", "message", "hour")
                ActivityCat.APPS -> s("package", "app", "name")
                ActivityCat.MEDIA -> s("action", "query")
                ActivityCat.PHONE -> s("action", "contact", "address", "body")
                ActivityCat.DEVICE -> s("action", "setting")
                ActivityCat.LOCATION -> s("action")
                else -> null
            }
            if (v != null) {
                val short = if (v.length > 120) v.take(117) + "…" else v
                // 同一类别下动作不同，说法也该不同：列目录不是「读取」、建目录不是「读取」。
                // 标题是用户扫得最快的一行，不能在这里说谎。
                val op = actionOpOf(toolName, args)
                return when (category) {
                    ActivityCat.COMMAND -> "运行命令：$short"
                    ActivityCat.WRITE_FILE -> if (op == "generate") "生成 $short" else "写入 $short"
                    ActivityCat.READ_FILE -> when (op) {
                        "list" -> "列出 $short"
                        "mkdir" -> "新建目录 $short"
                        "move" -> "移动 $short"
                        else -> "读取 $short"
                    }
                    ActivityCat.DELETE_FILE -> "删除 $short"
                    ActivityCat.SEARCH, ActivityCat.WEB -> "搜索 $short"
                    else -> short
                }
            }
        }
    }
    return category.detailTitle
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms + 500) / 1000
    if (totalSec <= 0) return "0秒"
    val h = totalSec / 3600; val m = (totalSec % 3600) / 60; val s = totalSec % 60
    return when { h > 0 -> "${h}小时 ${m}分钟"; m > 0 -> "${m}分钟 ${s}秒"; else -> "${s}秒" }
}

/** 结果状态判定（上游 detectResultStatus：只扫前 200 字，避免误染红）。 */
fun detectResultFailed(result: String?): Boolean {
    if (result.isNullOrBlank()) return false
    val head = result.take(200)
    return result.startsWith("❌") || result.startsWith("✗") ||
        head.contains("失败") || head.contains("error", true) || head.startsWith("错误")
}

/** 汇总行文案（上游 buildActivitySummary：类别计数 + 总耗时取 max；文件类带真实体积）。 */
fun buildActivitySummary(entries: List<ActivityEntry>): String {
    if (entries.isEmpty()) return "处理了步骤"
    val counts = LinkedHashMap<ActivityCat, Int>()
    entries.forEach { counts[it.category] = (counts[it.category] ?: 0) + 1 }

    fun bytesOf(c: ActivityCat): Long = entries.filter { it.category == c }.sumOf { it.bytes }
    /**
     * 文件类计数优先用 facts 里的真数字：一次 `workspace list` 可能列出 40 个文件，
     * 按「条目数」算会说成「读取了 1 个文件」。facts 没有（老记录）才回退条目数。
     */
    fun fileCount(c: ActivityCat, pick: (ToolFacts) -> Int): Int {
        val real = entries.sumOf { e -> e.facts?.let(pick) ?: 0 }
        return if (real > 0) real else counts[c] ?: 0
    }
    fun sizeSuffix(bytes: Long): String = humanBytes(bytes).takeIf { it.isNotBlank() }?.let { " · 共 $it" } ?: ""

    val parts = mutableListOf<String>()
    // 文件类的三种动作分开报：`ls` 不是 read，`mkdir` 也不是 read。
    // 一次列目录会产出几十条 list 事实，混在「读取了 N 个文件」里数字会很离谱。
    val readFiles = entries.sumOf { e -> e.facts?.files?.count { it.opKey == "read" } ?: 0 }
    val listedItems = entries.sumOf { e -> e.facts?.files?.count { it.opKey == "list" } ?: 0 }
    val madeDirs = entries.sumOf { e -> e.facts?.files?.count { it.opKey == "mkdir" } ?: 0 }
    // 有没有可靠的文件事实。有就不允许按「条目数」兜底 —— 一次 ls 会被算成「读了 1 个文件」。
    val factual = entries.any { (it.facts?.files?.isNotEmpty() ?: false) }
    for (c in ActivityCat.entries) {
        val n = when (c) {
            ActivityCat.WRITE_FILE -> fileCount(c) { it.written + it.appended + it.generated }
            ActivityCat.DELETE_FILE -> fileCount(c) { it.deleted }
            ActivityCat.READ_FILE -> if (factual) readFiles else counts[c] ?: 0
            else -> counts[c] ?: 0
        }
        if (n <= 0) continue
        parts += when (c) {
            ActivityCat.THINK -> "思考"
            ActivityCat.COMMAND -> "运行了 $n 条命令"
            ActivityCat.READ_FILE -> "读取了 $n 个文件"
            ActivityCat.WRITE_FILE -> "写入了 $n 个文件" + sizeSuffix(bytesOf(c))
            ActivityCat.DELETE_FILE -> "删除了 $n 个文件" + sizeSuffix(bytesOf(c))
            ActivityCat.SEARCH -> "搜索了 $n 次"
            ActivityCat.WEB -> "访问了 $n 次网络"
            ActivityCat.PHONE -> "操作了 $n 次手机"
            ActivityCat.CALENDAR -> "读写了 $n 次日历"
            ActivityCat.ALARM -> "设置了 $n 次提醒"
            ActivityCat.DEVICE -> "控制了 $n 次设备"
            ActivityCat.MEDIA -> "处理了 $n 次媒体"
            ActivityCat.APPS -> "操作了 $n 次应用"
            ActivityCat.LOCATION -> "获取了 $n 次定位"
            ActivityCat.TOOL -> "调用了 $n 个工具"
        }
    }
    if (listedItems > 0) parts += "列出了 $listedItems 项"
    if (madeDirs > 0) parts += "新建了 $madeDirs 个目录"
    var out = parts.joinToString("、")
    val totalMs = entries.maxOfOrNull { it.durationMs } ?: 0L
    if (totalMs >= 1000) out += " · " + formatDurationMs(totalMs)
    return out
}

private fun activityIcon(c: ActivityCat) = when (c) {
    ActivityCat.THINK -> Icons.Rounded.AutoAwesome
    ActivityCat.COMMAND -> Icons.Rounded.Terminal
    ActivityCat.READ_FILE -> Icons.Rounded.Description
    ActivityCat.WRITE_FILE -> Icons.Rounded.EditNote
    ActivityCat.DELETE_FILE -> Icons.Rounded.DeleteOutline
    ActivityCat.SEARCH -> Icons.Rounded.Search
    ActivityCat.WEB -> Icons.Rounded.Language
    ActivityCat.PHONE -> Icons.Rounded.Sms
    ActivityCat.CALENDAR -> Icons.Rounded.Event
    ActivityCat.ALARM -> Icons.Rounded.Alarm
    ActivityCat.DEVICE -> Icons.Rounded.Settings
    ActivityCat.MEDIA -> Icons.Rounded.Image
    ActivityCat.APPS -> Icons.Rounded.Apps
    ActivityCat.LOCATION -> Icons.Rounded.LocationOn
    ActivityCat.TOOL -> Icons.Rounded.Build
}

/** 文件种类 → 图标（活动行与产物条共用，别在四处各写一份 when）。 */
internal fun fileKindIcon(kind: FileKind) = when (kind) {
    FileKind.IMAGE -> Icons.Rounded.Image
    FileKind.VIDEO -> Icons.Rounded.Movie
    FileKind.AUDIO -> Icons.Rounded.Audiotrack
    FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDE -> Icons.Rounded.Description
    FileKind.HTML -> Icons.Rounded.Language
    FileKind.TEXT, FileKind.CODE -> Icons.Rounded.Article
    FileKind.ARCHIVE -> Icons.Rounded.FolderZip
    FileKind.OTHER -> Icons.Rounded.InsertDriveFile
}

/* ---------- 活动流（汇总行 + 逐条，上游 ActivityStream 同构） ---------- */

@Composable
fun ActivityStreamView(
    entries: List<ActivityEntry>,
    onOpenEntry: (ActivityEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    // 收起重置用条目数当 key（上游 教训：流式新 List 每帧都不同，不能当 remember key）
    var summaryOpen by remember(entries.size) { mutableStateOf(true) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .clickable { summaryOpen = !summaryOpen }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                buildActivitySummary(entries),
                fontSize = 13.sp, color = Ink.copy(alpha = 0.86f),
                maxLines = if (summaryOpen) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            val chevronRot by animateFloatAsState(if (summaryOpen) 180f else 0f, tween(220), label = "chev")
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(14.dp).rotate(chevronRot), tint = Ink3)
        }
        val visible = if (summaryOpen) entries else entries.takeLast(3)
        AnimatedVisibility(
            visible = summaryOpen || entries.size <= 3,
            enter = fadeIn(tween(160)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(200)),
        ) {
            Column {
                visible.forEach { e -> ActivityRow(e) { onOpenEntry(e) } }
            }
        }
        if (!summaryOpen && entries.size > 3) {
            Text("还有 ${entries.size - 3} 条…", fontSize = 11.sp, color = Ink3,
                modifier = Modifier.clickable { summaryOpen = true }.padding(start = 24.dp, top = 2.dp))
        }
    }
}

@Composable
private fun ActivityRow(e: ActivityEntry, onClick: () -> Unit) {
    val tint = if (e.failed) Err else Ink.copy(alpha = 0.82f)
    // facts 在构建条目时已算好（带真实字节）；老记录/思考行没有就现算
    val facts = remember(e) { e.facts ?: extractToolFacts(e.toolName, e.args, e.result.orEmpty()) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(activityIcon(e.category), null, Modifier.size(15.dp), tint = tint)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    e.title, fontSize = 13.sp, color = tint,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // 「这次调用有没有界面」——有就挂个徽标，点进去能看到具体是什么
                if (facts.hasUi) {
                    Spacer(Modifier.width(5.dp))
                    UiKindBadge(facts.uiKind)
                }
            }
            // 副行一句话：哪个工具 · 哪个模块 · 干了什么 · 多少
            val sub = buildSubLine(e, facts)
            if (sub.isNotBlank()) {
                Text(
                    sub, fontSize = 10.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        if (e.result.isNullOrBlank() && !e.isThink) {
            Spacer(Modifier.width(6.dp))
            Text("执行中", fontSize = 10.sp, color = Ink3)
        } else if (e.durationMs > 0) {
            Spacer(Modifier.width(6.dp))
            Text(shortDuration(e.durationMs), fontSize = 10.sp, color = Ink4)
        }
        Spacer(Modifier.width(4.dp))
        Text("›", fontSize = 12.sp, color = Ink4)
    }
}

/** 副行：`workspace · 手机 · 写入 2 · 共 1.2 KB`。工具名放最前，用户问的就是「调了哪个工具」。 */
private fun buildSubLine(e: ActivityEntry, facts: ToolFacts): String = buildList {
    if (e.isThink) return@buildList
    if (e.toolName.isNotBlank()) add(e.toolName)
    if (facts.source.isNotBlank()) add(facts.source)
    // 单个文件时标题里已经有路径（"写入 notes/a.md"），副行只报数量与体积，不再重复路径；
    // 多个文件时标题是概括性的，副行才需要逐条列。
    val detail = if (facts.files.size == 1 && facts.countLine.isNotBlank()) facts.countLine
    else facts.summaryLine
    if (detail.isNotBlank()) add(detail)
}.joinToString(" · ")

/** 短耗时：`820ms` / `1.4s` / `2m10s`。活动行只有一行位置，不能写「1分钟 12秒」。 */
internal fun shortDuration(ms: Long): String = when {
    ms <= 0 -> ""
    ms < 1000 -> "${ms}ms"
    ms < 60_000 -> "%.1fs".format(ms / 1000.0)
    else -> "${ms / 60_000}m${(ms % 60_000) / 1000}s"
}

/** 「界面」徽标：卡片 / 询问 / 图片 / 子任务 / 语音 / 浏览器 / 文档 / 截图。 */
@Composable
private fun UiKindBadge(kind: ToolUiKind) {
    Surface(color = AccentSoft, shape = RoundedCornerShape(5.dp)) {
        Text(
            kind.label, fontSize = 9.sp, color = AccentInk,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

/* ---------- 详情弹层（按类别分派 + 结构化事实：文件 / 参数 / 指标 / 产物） ---------- */

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 11.5.sp, color = Ink4, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 5.dp))
}

/** 键值表：参数逐条列，不是 JSON 糊一坨。 */
@Composable
private fun ParamTable(params: List<Pair<String, String>>) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        params.forEachIndexed { i, (k, v) ->
            if (i > 0) Spacer(Modifier.height(5.dp))
            Row(Modifier.fillMaxWidth()) {
                Text(k, fontSize = 10.5.sp, color = Ink4, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.widthIn(min = 64.dp, max = 116.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(v, fontSize = 11.sp, color = Ink.copy(alpha = 0.88f), modifier = Modifier.weight(1f))
            }
        }
    }
}

/** 指标条：状态 / 耗时 / 字节 / 条数 / 退出码。 */
@Composable
private fun MetricRow(metrics: List<Pair<String, String>>) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        metrics.forEachIndexed { i, (k, v) ->
            if (i > 0) {
                Box(Modifier.padding(horizontal = 7.dp).width(0.6.dp).height(11.dp).background(Line2))
            }
            Text("$k $v", fontSize = 11.sp, color = Ink.copy(alpha = 0.85f))
        }
    }
}

/** 涉及的文件：类型图标 + 路径 + 做了什么 + 真实体积 + 能开就直说怎么开。 */
@Composable
private fun FileRow(f: FileFact, onOpen: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val resolved = remember(f.path) { runCatching { com.seltran.data.WorkspaceManager.resolveAny(ctx, f.path) }.getOrNull() }
    val icon = if (f.opKey == "delete") Icons.Rounded.DeleteOutline else fileKindIcon(f.kind)
    val route = routeOf(f.kind)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .clickable(enabled = resolved != null, onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = if (resolved != null) AccentInk else Ink4)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    f.path.substringAfterLast('/').ifBlank { f.path }, fontSize = 11.5.sp,
                    color = if (resolved != null) Ink else Ink3, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(5.dp))
                Text(f.kind.label, fontSize = 9.sp, color = Ink4)
            }
            Text(f.path, fontSize = 9.5.sp, color = Ink4, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(f.op, fontSize = 10.sp, color = if (f.opKey == "delete") Err else AccentInk)
        if (f.sizeLabel.isNotBlank()) {
            Spacer(Modifier.width(5.dp))
            Text(f.sizeLabel, fontSize = 10.sp, color = Ink3)
        }
        if (resolved != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                // 说清「点了会用哪里打开」：看图 / 播放 / 预览网页 / 打开 / 外部打开
                routeLabelOf(f.kind), fontSize = 10.sp, color = AccentInk,
            )
        } else if (route == FileRoute.EXTERNAL) {
            Spacer(Modifier.width(6.dp))
            Text("不在本机", fontSize = 9.5.sp, color = Ink4)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailSheet(
    entry: ActivityEntry,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 优先用条目里已算好的事实（带真实字节数），没有再按文本兜底
    val facts = remember(entry) { entry.facts ?: extractToolFacts(entry.toolName, entry.args, entry.result.orEmpty()) }
    var openAttachment by remember { mutableStateOf<com.seltran.data.Attachment?>(null) }
    // 外部分派（压缩包/未知格式）：应用内没有对应查看器，交给系统
    var externalFile by remember { mutableStateOf<java.io.File?>(null) }

    GlassSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 20.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.title,
                    Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    color = if (entry.failed) Err else Ink,
                )
                TextButton(onClick = {
                    val detail = buildString {
                        appendLine(entry.title)
                        if (entry.toolName.isNotBlank()) {
                            appendLine("工具：${entry.toolName}（${facts.verb} · ${facts.source}）")
                        }
                        if (facts.uiKind != ToolUiKind.NONE) {
                            appendLine("界面：${facts.uiKind.label} —— ${facts.uiKind.hint}")
                        }
                        if (facts.countLine.isNotBlank()) appendLine("数量：${facts.countLine}")
                        if (facts.requestLine.isNotBlank()) appendLine("请求：${facts.requestLine}")
                        if (entry.durationMs > 0) appendLine("耗时：${formatDurationMs(entry.durationMs)}")
                        appendLine()
                        if (facts.files.isNotEmpty()) {
                            appendLine("涉及文件：")
                            facts.files.forEach { f ->
                                val sz = if (f.sizeLabel.isNotBlank()) " · ${f.sizeLabel}" else ""
                                appendLine("  ${f.op} ${f.path}$sz（${f.kind.label}）")
                            }
                            appendLine()
                        }
                        if (facts.params.isNotEmpty()) {
                            appendLine("参数：")
                            facts.params.forEach { (k, v) -> appendLine("  $k = $v") }
                            appendLine()
                        }
                        if (!entry.result.isNullOrBlank()) { appendLine("结果："); appendLine(entry.result) }
                    }
                    clipboard.setText(AnnotatedString(detail))
                }) { Text("复制全部", fontSize = 12.sp) }
            }

            // 工具 + 模块 + 执行的功能 + 有界面就挂徽标
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(color = Paper2, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        entry.toolName.ifBlank { "工具" },
                        fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Ink3,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(facts.source, fontSize = 10.sp, color = Ink4)
                Spacer(Modifier.width(6.dp))
                Text(facts.verb, fontSize = 11.sp, color = AccentInk)
                if (facts.hasUi) {
                    Spacer(Modifier.width(6.dp))
                    UiKindBadge(facts.uiKind)
                }
            }
            Spacer(Modifier.height(8.dp))
            StatusRow(entry)

            // 「写了几个、删了几个、一共多少字节」——用户直接问的那件事
            if (facts.countLine.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                CountBar(facts)
            }

            if (facts.hasRequest) {
                SectionTitle("请求")
                MonoBlock(facts.requestLine, 60)
            }
            if (facts.metrics.isNotEmpty()) {
                SectionTitle("关键指标")
                MetricRow(facts.metrics)
            }
            // 有界面产物：说清「这次调用到底长出了什么」
            if (facts.hasUi) {
                SectionTitle("界面")
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                        .background(AccentSoft.copy(alpha = 0.45f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UiKindBadge(facts.uiKind)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        facts.uiKind.hint, fontSize = 11.sp,
                        color = Ink.copy(alpha = 0.85f), modifier = Modifier.weight(1f),
                    )
                }
            }
            if (facts.hasFiles) {
                SectionTitle("涉及文件 · ${facts.files.size}")
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    // 列目录可能一次几十项：只铺前 12 行，其余报总数 —— 详情弹层不该变成文件管理器
                    facts.files.take(12).forEach { f ->
                        FileRow(f, onOpen = {
                            val file = runCatching {
                                com.seltran.data.WorkspaceManager.resolveAny(ctx, f.path)
                            }.getOrNull() ?: return@FileRow
                            // 按文件种类分派：图片/视频/网页/文档进应用内，压缩包与未知格式交外部
                            if (routeOf(f.kind) == FileRoute.EXTERNAL) externalFile = file
                            else openAttachment = attachmentOf(file, f.kind)
                        })
                    }
                    if (facts.files.size > 12) {
                        Text(
                            "还有 ${facts.files.size - 12} 个未列出",
                            fontSize = 10.sp, color = Ink4,
                            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                        )
                    }
                }
            }
            if (facts.params.isNotEmpty()) {
                SectionTitle("参数 · ${facts.params.size}")
                ParamTable(facts.params)
            }

            when (entry.category) {
                ActivityCat.THINK -> {
                    SectionTitle("思考内容")
                    MonoBlock(entry.result.orEmpty().ifBlank { "这次思考没有留下文本内容。" }, 420)
                }
                ActivityCat.COMMAND -> {
                    val o = runCatching { JSONObject(entry.args.ifBlank { "{}" }) }.getOrNull()
                    val cmd = o?.optString("command", null)?.takeIf { it.isNotBlank() }
                        ?: o?.optString("cmd", null)?.takeIf { it.isNotBlank() } ?: entry.args
                    SectionTitle("执行的命令")
                    MonoBlock("$ ${cmd.trim().ifEmpty { "（未记录命令）" }}", 120)
                    if (!entry.result.isNullOrBlank()) {
                        SectionTitle("输出")
                        MonoBlock(entry.result!!, 260)
                    }
                }
                else -> {
                    SectionTitle("结果")
                    MonoBlock(entry.result.orEmpty().ifBlank { "（执行中，尚无结果）" }, 260,
                        color = if (entry.failed) Err else null)
                }
            }
        }
    }

    openAttachment?.let { a ->
        com.seltran.ui.screens.AttachmentViewer(a, onDismiss = { openAttachment = null })
    }
    // 压缩包/未知格式：应用内没有查看器，明确交给系统（而不是点了没反应）
    externalFile?.let { f ->
        LaunchedEffect(f) {
            com.seltran.ui.screens.SeltranDocOpener.open(ctx, f)
            externalFile = null
        }
    }
}

/**
 * 计数条：`写入 2 · 删除 1 · 读取 1 · 共 24.3 KB`。
 *
 * 单独一条、颜色偏重（陶土橙底），因为这是用户最先想知道的「到底动了几个文件、多大」。
 * 没有文件动作就不显示（`facts.countLine` 为空），不做「0 个」的噪音。
 */
@Composable
private fun CountBar(facts: ToolFacts) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
            .background(AccentSoft.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("数量", fontSize = 10.sp, color = AccentInk)
        Spacer(Modifier.width(8.dp))
        Text(
            facts.countLine, fontSize = 11.5.sp, color = Ink,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun StatusRow(entry: ActivityEntry) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val (label, color) = when {
            entry.failed -> "失败" to Err
            entry.result.isNullOrBlank() -> "执行中" to Ink3
            else -> "完成" to Ok
        }
        Surface(color = Paper2, shape = RoundedCornerShape(6.dp)) {
            Text(label, fontSize = 10.sp, color = color, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
        }
        if (entry.durationMs > 0) {
            Spacer(Modifier.width(8.dp))
            Text(formatDurationMs(entry.durationMs), fontSize = 10.sp, color = Ink3)
        }
    }
}

/**
 * 等宽文本块（可纵/横滚动，超长单行不裁尾）。
 *
 * 🔴 崩溃根治（2026-12-08 点工具调用必崩：`Can't represent a size of 988769 in Constraints`）：
 *   `horizontalScroll` 给子项 `maxWidth = Infinity`，而 `softWrap = false` 的单行 Text
 *   会按「整段固有宽度」建 Constraints —— 工具结果里只要有一条超长单行（base64 / 压缩
 *   JSON / 长路径 / 单行 minified 代码），固有宽度就是几十万像素，直接超过 Compose
 *   Constraints 的 16383px 上限 → IllegalArgumentException。
 *   换行救不了（无界宽度下换行宽度也是无限）。根治办法见 TextSafety.kt：超长行按
 *   安全字符数硬切分段、每段单独排版，普通长度的行仍然一段一个 Text，视觉零变化。
 */
@Composable
private fun MonoBlock(text: String, maxHeight: Int, color: Color? = null) {
    val segments = rememberSafeTextSegments(text, fontSizeSp = 11f)
    Box(
        Modifier.fillMaxWidth().heightIn(max = maxHeight.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState()),
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            segments.forEach { seg ->
                Text(seg, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = monoSafe(text),
                    softWrap = false, color = color ?: Ink.copy(alpha = 0.9f))
            }
        }
    }
}

/** 参数 JSON 美化（键值对每行一个，上游 FormattedResultContent 精简语义）。 */
fun prettifyArgs(args: String): String {
    val o = runCatching { JSONObject(args) }.getOrNull() ?: return args.ifBlank { "{}" }
    return buildString {
        appendLine("{")
        o.keys().forEach { k ->
            val v = o.optString(k, "")
            val shown = if (v.length > 120) v.take(117) + "…" else v
            appendLine("  \"$k\": $shown")
        }
        append("}")
    }
}
