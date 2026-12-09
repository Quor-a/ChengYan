package com.seltran.ui.screens

import android.content.Context
import androidx.compose.animation.core.animateFloat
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.SkillManager
import com.seltran.net.ToolCatalog
import com.seltran.ui.ChatViewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.filled.PlayArrow
import com.seltran.ui.components.hapticTick
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import kotlinx.coroutines.launch

/**
 * 上下文窗口（Seltran原创设计）。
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

    GlassSheet(onDismissRequest = onDismiss) {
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
                Box(Modifier.size(11.dp).background(Color(0xFFF2F3F5), RoundedCornerShape(3.dp)))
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
        // 单色白阶：靠透明度区分五种占用，比五种品牌色更"贵"，也不会在磨砂黑上发脏
        Segment("工具定义", tool, Ink),
        Segment("系统提示词", system, Ink2),
        Segment("对话历史", history, Ink3),
        Segment("MCP 工具", mcp, Color(0xFFB9BEC5)),
        Segment("技能", skill, Color(0xFFD2D6DB)),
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

/**
 * 输入栏的思考强度控件（v1.9.51 重做）。
 *
 * 规格与底栏其它控件完全一致：30dp 高 / 10dp 圆角 / 8dp 内距 / Paper3 底 + Line 边框；
 * 只有「非自动档」这种**激活态**才换成 AccentSoft 底 + Accent 描边 + AccentInk 字。
 * [compact] = 窄屏时只留图标，把宽度让给发送键。
 *
 * 三处行为变化：
 *  1. 五档（自动/关闭/低/中/高）而不是旧的四档 —— 旧版「思考」档其实什么都不发；
 *  2. [thinkingNow] 为真时图标持续缩放脉冲 —— 模型真的在思考时输入栏会"呼吸"，
 *     这比任何文字都更能说明当前状态；
 *  3. 高/中档用暖色区分，让用户一眼看出当前强度而不是都长一样。
 */
@Composable
fun ThinkingChip(
    value: String,
    onClick: () -> Unit,
    context: Context,
    compact: Boolean = false,
    thinkingNow: Boolean = false,
) {
    val level = com.seltran.data.ReasoningEngine.normalizeLevel(value)
    val active = level != "auto"
    val tint = when (level) {
        "high" -> AccentInk
        "medium" -> AccentInk
        "low" -> Ink2
        "off" -> Ink3
        else -> AccentInk
    }
    // 思考中：图标缩放脉冲（0.86 ↔ 1.10），周期 900ms
    val pulse = if (thinkingNow) {
        val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "thinkPulse")
        tr.animateFloat(
            initialValue = 0.86f,
            targetValue = 1.10f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = androidx.compose.animation.core.tween(
                    durationMillis = 900,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
                repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "thinkScale",
        ).value
    } else 1f

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (thinkingNow || active) AccentSoft else Paper3,
        modifier = Modifier.height(30.dp).pressable(onClick, context),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.AutoAwesome, null,
                Modifier.size(13.dp).scale(pulse),
                tint = if (thinkingNow) Accent else tint,
            )
            if (!compact) {
                Spacer(Modifier.width(4.dp))
                Text(
                    when (level) {
                        "off" -> "直答"
                        "low" -> "低"
                        "medium" -> "中"
                        "high" -> "高"
                        else -> "思考"
                    },
                    fontSize = 11.sp,
                    color = if (thinkingNow) Accent else tint,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/**
 * 输入栏里的上下文控件 —— 图标 + 百分比，点开进详细面板。
 *
 * 🔴 旧版是 16dp 环形表：占用率只有几 % 时 drawArc 角度约 7°，
 *    配 3dp 圆头 Stroke 直接退化成一个「深棕色小圆点」，用户以为图标坏了。
 *    改为图标 + 数字，任何占用率都清晰可读。
 *
 * v1.9.50：去掉「上下文」三个字，只留饼图 + 百分比 —— 这三个字要占 36dp，
 * 而百分比本身就是信息，底栏该把宽度留给发送键。[compact] 时行为不变（本来就只有数字）。
 *
 * v1.9.75：删掉 `widthIn(min = 26.dp)`。它本意是「1% 与 100% 切换时不让整行左右跳」，
 * 但代价是**任何时刻都常驻 12~15dp 空白**：chip 底色是 Paper3，几乎和页面同色，
 * 于是这块空白在视觉上不属于 chip，只表现为「1% 和右边那个按钮隔得很远」。
 * 用户 2026-12-08 的截图就是这个：`◐ 1%` 与文件夹之间看着隔了 30dp 以上，
 * 实际 chip 间距只有 6dp。现在按内容自适应，左右各 7dp，间距回到真实值。
 */
@Composable
fun ContextMeterChip(percent: Int, onClick: () -> Unit, context: Context, compact: Boolean = false) {
    val p = percent.coerceIn(0, 100)
    val tone = when {
        p >= 85 -> Err
        p >= 60 -> AccentInk
        else -> Ink2
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (p >= 85) AccentSoft else Paper3,
        modifier = Modifier.height(30.dp).pressable(onClick, context),
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.PieChart, "上下文占用", Modifier.size(13.dp),
                tint = if (p >= 60) tone else Ink3,
            )
            Spacer(Modifier.width(4.dp))
            // 不再给百分比预留固定宽度：窄屏上每一 dp 都是「间距」，不是「余量」。
            Text(
                "$p%", fontSize = 11.sp, color = tone, fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * 输入栏里的上下文控件 —— 图标 + 百分比，点开进详细面板。
 *
 * 🔴 旧版是 16dp 环形表：占用率只有几 % 时 drawArc 角度约 7°，
 *    配 3dp 圆头 Stroke 直接退化成一个「深棕色小圆点」，用户以为图标坏了。
 *    改为图标 + 数字，任何占用率都清晰可读。
 */
@Composable
fun ContextMeterChip(percent: Int, onClick: () -> Unit, context: Context) {
    val p = percent.coerceIn(0, 100)
    val tone = when {
        p >= 85 -> Err
        p >= 60 -> AccentInk
        else -> Ink2
    }
    Surface(
        shape = RoundedCornerShape(10.dp), color = Paper3,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, Line),
        modifier = Modifier.height(30.dp).pressable(onClick, context),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.PieChart, null,
                Modifier.size(13.dp), tint = if (p >= 60) tone else Ink3,
            )
            Spacer(Modifier.width(4.dp))
            Text("上下文", fontSize = 11.sp, color = Ink2)
            Spacer(Modifier.width(3.dp))
            Text("$p%", fontSize = 10.sp, color = tone, fontWeight = FontWeight.Medium)
        }
    }
}
