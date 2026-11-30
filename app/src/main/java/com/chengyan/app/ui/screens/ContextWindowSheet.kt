package com.chengyan.app.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.data.SkillManager
import com.chengyan.app.net.ToolCatalog
import com.chengyan.app.ui.ChatViewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import com.chengyan.app.ui.components.hapticTick
import com.chengyan.app.ui.components.pressable
import com.chengyan.app.ui.theme.*
import kotlinx.coroutines.launch

/**
 * 上下文窗口（澄言原创设计）。
 *
 * 参考形态：一眼看清「窗口多大 / 已用多少 / 谁占了空间 / 还剩多少」，
 * 并能就地压缩。数值是估算：中文一字一 token，其余按四字符一 token，
 * 不追求精确，只用于判断占比。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextWindowSheet(vm: ChatViewModel, context: Context, onDismiss: () -> Unit) {
    val conv = vm.current
    val cfg = vm.config
    val data = remember(conv?.id, cfg.contextWindow, cfg.sysPrompt) {
        val defs = runCatching { ToolCatalog.defs(context) }.getOrDefault(emptyList())
        val builtin = defs.filterNot { it.source.startsWith("mcp_") || it.source.startsWith("conn_") }
        val external = defs.filter { it.source.startsWith("mcp_") || it.source.startsWith("conn_") }
        val skills = runCatching { SkillManager.list(context).filter { it.enabled } }.getOrDefault(emptyList())
        val total = cfg.contextWindow.coerceAtLeast(1)
        val toolT = tokens(builtin.joinToString(" ") { it.json.toString() })
        val systemT = tokens(cfg.sysPrompt) + 1200 // 灵魂/能力基线注入
        val histT = tokens(conv?.messages?.joinToString(" ") { it.content + it.thinking }.orEmpty())
        val mcpT = tokens(external.joinToString(" ") { it.json.toString() })
        val skillT = tokens(skills.joinToString(" ") { it.name + " " + it.desc })
        val used = toolT + systemT + histT + mcpT + skillT
        val reserve = (total / 10).coerceAtMost((total - used).coerceAtLeast(0))
        ContextData(total, used, toolT, systemT, histT, mcpT, skillT, reserve, (total - used - reserve).coerceAtLeast(0))
    }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp),
        ) {
            Text("上下文窗口", fontSize = 21.sp, fontWeight = FontWeight.Medium, color = Ink)
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${data.percent}% 已用", fontSize = 14.sp, color = Ink2)
                Spacer(Modifier.weight(1f))
                Text("${fmt(data.used)} / ${fmt(data.total)}", fontSize = 14.sp, color = Ink3)
            }
            Spacer(Modifier.height(10.dp))
            // 分段条：各段按比例无缝拼在一起，末端圆角
            Row(Modifier.fillMaxWidth().height(12.dp).background(Paper3, RoundedCornerShape(50.dp))) {
                data.segments.forEach { seg ->
                    if (seg.value > 0) {
                        Box(
                            Modifier.weight(seg.value.toFloat()).fillMaxHeight()
                                .background(seg.color),
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            data.segments.filter { it.value > 0 }.forEach { seg ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 7.dp)) {
                    Box(Modifier.size(11.dp).background(seg.color, RoundedCornerShape(3.dp)))
                    Spacer(Modifier.width(10.dp))
                    Text(seg.label, fontSize = 14.sp, color = Ink, modifier = Modifier.weight(1f))
                    Text(fmt(seg.value), fontSize = 13.sp, color = Ink2)
                    Spacer(Modifier.width(12.dp))
                    Text("${seg.percent(data.total)}%", fontSize = 12.sp, color = Ink4)
                }
            }
            HorizontalDivider(color = Line2, modifier = Modifier.padding(vertical = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 7.dp)) {
                Box(Modifier.size(11.dp).background(Paper3, RoundedCornerShape(3.dp)))
                Spacer(Modifier.width(10.dp))
                Text("自动压缩预留", fontSize = 14.sp, color = Ink, modifier = Modifier.weight(1f))
                Text(fmt(data.reserve), fontSize = 13.sp, color = Ink2)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 7.dp)) {
                Box(Modifier.size(11.dp).background(Paper, RoundedCornerShape(3.dp)))
                Spacer(Modifier.width(10.dp))
                Text("剩余空间", fontSize = 14.sp, color = Ink, modifier = Modifier.weight(1f))
                Text(fmt(data.remaining), fontSize = 13.sp, color = Ink2)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "估算值：中文按一字一 token，其余按四字符一 token，用于判断占比，不追求精确。",
                fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
            )
            if (status.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(status, fontSize = 12.sp, color = if (status.startsWith("压缩失败")) Err else Ok)
            }
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "压缩上下文", fontSize = 15.sp, color = AccentInk,
                    modifier = Modifier.pressable({
                        val c = conv ?: return@pressable
                        busy = true; status = "正在压缩…"
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            vm.compactConversation(c)
                            busy = false; status = "已压缩，历史替换为要点笔记"
                            hapticTick(context, strong = true)
                        }
                    }, context, enabled = !busy && conv != null),
                )
                Text("关闭", fontSize = 15.sp, color = AccentInk,
                    modifier = Modifier.pressable(onDismiss, context))
            }
        }
    }
}

private data class Segment(val label: String, val value: Int, val color: Color) {
    fun percent(total: Int): Int = if (total <= 0) 0 else (value * 100 / total)
}

private data class ContextData(
    val total: Int, val used: Int,
    val tool: Int, val system: Int, val history: Int, val mcp: Int, val skill: Int,
    val reserve: Int, val remaining: Int,
) {
    val percent: Int get() = if (total <= 0) 0 else (used * 100 / total)
    val segments: List<Segment> get() = listOf(
        Segment("工具定义", tool, Color(0xFFE0782A)),
        Segment("系统提示词", system, Color(0xFF9A9286)),
        Segment("对话历史", history, Color(0xFF4C7DE8)),
        Segment("MCP 工具", mcp, Color(0xFF20A8B4)),
        Segment("技能", skill, Color(0xFFD9A72B)),
    )
}

private fun tokens(s: String): Int {
    var cjk = 0
    var other = 0
    s.forEach { ch ->
        val c = ch.code
        if (c in 0x4E00..0x9FFF || c in 0x3040..0x30FF || c in 0xAC00..0xD7AF) cjk++ else other++
    }
    return cjk + other / 4
}

private fun fmt(n: Int): String = if (n >= 1000) "${n / 1000}K" else n.toString()

/** 给输入栏用的上下文占用百分比（与面板同一套估算口径）。 */
fun contextUsagePercent(context: Context, vm: ChatViewModel): Int {
    val cfg = vm.config
    val defs = runCatching { ToolCatalog.defs(context) }.getOrDefault(emptyList())
    val total = cfg.contextWindow.coerceAtLeast(1)
    val used = tokens(defs.joinToString(" ") { it.json.toString() }) +
        tokens(cfg.sysPrompt) + 1200 +
        tokens(vm.current?.messages?.joinToString(" ") { it.content + it.thinking }.orEmpty())
    return (used * 100 / total).coerceIn(0, 100)
}

/** 输入栏里的思考控件：图标 + 强度，按强度变色，不再是纯文字胶囊。 */
@Composable
fun ThinkingChip(value: String, onClick: () -> Unit, context: Context) {
    val active = value != "off"
    val tint = when (value) {
        "high" -> Color(0xFFB25A29)
        "low" -> Color(0xFFC58A4B)
        "off" -> Ink3
        else -> AccentInk
    }
    Surface(
        shape = RoundedCornerShape(11.dp), color = if (active) AccentSoft else Paper3,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (active) Accent.copy(alpha = 0.35f) else Line),
        modifier = Modifier.pressable(onClick, context),
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(13.dp), tint = tint)
            Spacer(Modifier.width(4.dp))
            Text(
                when (value) { "off" -> "直答"; "low" -> "低"; "high" -> "高"; else -> "思考" },
                fontSize = 11.sp, color = tint, fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** 输入栏里的上下文控件：环形占用表，一眼看出还剩多少，点开进详细面板。 */
@Composable
fun ContextMeterChip(percent: Int, onClick: () -> Unit, context: Context) {
    val ring = Accent
    val track = Paper3
    Surface(
        shape = RoundedCornerShape(11.dp), color = Paper3,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.pressable(onClick, context),
    ) {
        Row(Modifier.padding(horizontal = 7.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(16.dp)) {
                drawArc(track, 0f, 360f, false, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
                drawArc(ring, -90f, 360f * (percent / 100f), false,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }
            Spacer(Modifier.width(4.dp))
            Text("上下文", fontSize = 11.sp, color = Ink2)
        }
    }
}
