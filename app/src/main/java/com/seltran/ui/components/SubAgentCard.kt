package com.seltran.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.SubAgentTask
import com.seltran.lib.ui.theme.TI
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.GlassLevel
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.Warn
import com.seltran.ui.theme.frost

/**
 * 子 Agent 专属工具调用显示（2026-12-07）。
 *
 * 主对话里 `delegate_task` 这一次工具调用**不再走通用工具行**，而是渲染这张卡：
 * 任务标题 / 状态徽章（图标+文字，不靠颜色单独表意）/ 实时活动行 / 语义化计数 /
 * 「进入对话」「停止」。子 Agent 的执行过程在这张卡上持续可见 ——
 * 它结束也在这张卡上翻牌（配合写回主对话的交付气泡，绝不静默）。
 *
 * 设计约束（UI/UX Pro Max 交付清单）：语义 token 配色、动效 180ms 级、
 * 状态=图标+文字、计数带语义上下文、长文韧性换行不截断。
 */
@Composable
fun SubAgentCard(
    task: SubAgentTask?,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 任务被清理（备份恢复/清库）时降级成静态占位卡，不崩不空
    if (task == null) {
        Box(
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0x55E4E6E9))
                .padding(14.dp),
        ) {
            Text("子 Agent 任务（已不存在）", fontSize = 12.sp, color = Ink4)
        }
        return
    }
    val running = task.running
    val accent = statusColor(task.status)
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .frost(GlassLevel.Standard, 14.dp)
            .clickable(onClick = onOpen)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            // ── 状态行：图标 + 文字徽章（状态不靠颜色单独表意）──
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (running) {
                    RunningDot(accent)
                    Spacer(Modifier.width(6.dp))
                } else {
                    Icon(
                        statusIcon(task.status), null,
                        tint = accent, modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text("子 Agent", fontSize = 11.sp, color = Ink3, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(6.dp))
                StatusBadge(task.status, accent)
                Spacer(Modifier.weight(1f))
                Icon(TI.ChevronRight, null, tint = Ink4, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.height(7.dp))
            // ── 标题 ──
            Text(
                task.title.ifBlank { "子任务" },
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // ── 任务目标摘要（韧性文本：换行不截断，最多 2 行）──
            if (task.goal.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    task.goal.replace("\n", " "),
                    fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            // ── 实时活动行（运行中才有意义）──
            if (running) {
                Spacer(Modifier.height(8.dp))
                val act = liveActivity(task)
                Text(
                    act, fontSize = 11.sp, color = AccentInk,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.animateContentSize(tween(180)),
                )
            }
            // ── 失败时的错误一句话 ──
            if (task.status == "failed" && task.error.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    task.error, fontSize = 11.sp, color = Err,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            // ── 语义化计数：裸数字没有意义，一律带上下文 ──
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        append("${task.toolCallCount} 次工具调用")
                        val dur = task.updated - task.created
                        if (dur > 1000) append(" · 运行 ${formatDur(dur)}")
                        if (task.status == "done" && task.summary.isNotBlank()) append(" · 已交付")
                    },
                    fontSize = 11.sp, color = Ink4,
                )
                Spacer(Modifier.weight(1f))
                // ── 动作：进入对话（主能力）/ 运行中可停 ──
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (running) {
                        CardTextButton("停止", Err, onClick = onStop)
                        Spacer(Modifier.width(4.dp))
                    }
                    CardTextButton("进入对话", AccentInk, onClick = onOpen)
                }
            }
        }
    }
}

/**
 * 子 Agent 交付卡（写回主对话的可见气泡体）。
 *
 * 「子 Agent 结束不静默」的另一半：完成后一条带此卡的气泡落进主对话流，
 * 标题 + 交付内容 + 「查看对话」（交付后仍可继续追问）。
 */
@Composable
fun SubAgentDeliverCard(
    task: SubAgentTask?,
    title: String,
    summary: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ok = task?.status != "failed"
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .frost(GlassLevel.Standard, 14.dp)
            .clickable(onClick = onOpen)
            .padding(14.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape)
                        .background(if (ok) Color(0x141F7A4D) else Color(0x14B0332A)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (ok) TI.Check else TI.Error, null,
                        tint = if (ok) Ok else Err, modifier = Modifier.size(12.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (ok) "子 Agent 交付" else "子 Agent 未完成",
                        fontSize = 11.sp, color = if (ok) Ok else Err, fontWeight = FontWeight.Medium,
                    )
                    Text(
                        title.ifBlank { "子任务" },
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(TI.ChevronRight, null, tint = Ink4, modifier = Modifier.size(15.dp))
            }
            if (summary.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    summary, fontSize = 13.sp, color = Ink2, lineHeight = 20.sp,
                    maxLines = 8, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("交付后可在子 Agent 对话里继续追问", fontSize = 11.sp, color = Ink4)
                Spacer(Modifier.weight(1f))
                CardTextButton("查看对话", AccentInk, onClick = onOpen)
            }
        }
    }
}

// ────────────────────────────── 内部零件 ──────────────────────────────

@Composable
private fun StatusBadge(status: String, accent: Color) {
    val (label, icon) = when (status) {
        "running" -> "运行中" to TI.HourglassTop
        "done" -> "已完成" to TI.Check
        "failed" -> "失败" to TI.Error
        else -> "已停止" to TI.Stop
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(accent.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Icon(icon, null, tint = accent, modifier = Modifier.size(11.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 10.sp, color = accent, fontWeight = FontWeight.Medium)
    }
}

/** 运行中呼吸点（动效 1.2s 循环，幅度克制）。 */
@Composable
private fun RunningDot(color: Color) {
    val t = rememberInfiniteTransition(label = "subagent-pulse")
    val a by t.animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "pulse-alpha",
    )
    Box(
        Modifier.size(8.dp).clip(CircleShape).background(color).alpha(a),
    )
}

@Composable
private fun CardTextButton(label: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .border(BorderStroke(0.5f.dp, Line), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(label, fontSize = 11.sp, color = tint, fontWeight = FontWeight.Medium)
    }
}

private fun statusColor(status: String): Color = when (status) {
    "running" -> AccentInk
    "done" -> Ok
    "failed" -> Err
    else -> Warn
}

private fun statusIcon(status: String) = when (status) {
    "done" -> TI.Check
    "failed" -> TI.Error
    "running" -> TI.HourglassTop
    else -> TI.Stop
}

/** 卡片实时活动行：正在思考 / 正在调用 X / 上一步 X。 */
private fun liveActivity(task: SubAgentTask): String {
    val lastAi = task.messages.lastOrNull { it.role == "assistant" } ?: return "正在启动…"
    val lastTool = lastAi.toolCalls.lastOrNull()
    return when {
        lastAi.thinking.isNotBlank() && lastAi.content.isBlank() -> "… 正在思考"
        lastTool != null && lastTool.result.isBlank() -> "… 正在调用 ${lastTool.name}"
        lastTool != null -> "… ${lastTool.name} 完成，继续执行中"
        lastAi.content.isBlank() -> "… 正在生成"
        else -> "… 正在执行"
    }
}

private fun formatDur(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 60 -> "${s} 秒"
        s < 3600 -> "${s / 60} 分 ${s % 60} 秒"
        else -> "${s / 3600} 时 ${(s % 3600) / 60} 分"
    }
}
