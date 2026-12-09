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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.SubAgentManager
import com.seltran.lib.ui.theme.TI
import com.seltran.ui.ChatViewModel
import com.seltran.ui.components.SubAgentCard
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.GlassLevel
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.OnAccent
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.frost

/**
 * 子 Agent 对话框（2026-12-07）—— **主对话的全部能力**。
 *
 * 这不是「日志弹窗」：它是一个完整的对话界面 ——
 * 消息流复用 MessageBubble（Markdown、思考折叠、工具活动流、附件、复制/朗读/重新生成/删除），
 * 底部输入栏可以继续向子 Agent 追问或派新活（交付后可继续），运行中可停止。
 *
 * 打开路径：主对话里点 delegate_task 工具卡 / 交付卡上的「进入对话」。
 */
@Composable
fun SubAgentSheet(
    vm: ChatViewModel,
    taskId: Long,
    onDismiss: () -> Unit,
) {
    com.seltran.ui.theme.DialogWindowTheme()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val task = vm.subAgents.firstOrNull { it.id == taskId }
    val listState = rememberLazyListState()
    val msgs = task?.messages.orEmpty()
    val running = task?.running == true

    // 消息新增/流式推进时贴底跟随（key 跟消息数与列表版本）
    LaunchedEffect(msgs.size, vm.subAgents) {
        if (msgs.isNotEmpty()) listState.scrollToItem(msgs.size - 1)
    }

    // 消息朗读：与主对话同一条 TtsHolder 队列
    val speakMessage: (String) -> Unit = { t ->
        runCatching {
            com.seltran.voicepet.core.TtsHolder.prepare(ctx)
            val ok = com.seltran.voicepet.core.TtsHolder.speakAsync(t) { rc ->
                if (rc != 0) vm.showToast("朗读失败：TTS 未就绪")
            }
            if (!ok) vm.showToast("朗读失败：TTS 未就绪")
        }.onFailure { vm.showToast("朗读失败：${it.message?.take(30)}") }
    }

    // 用户消息编辑（与主对话同款能力）
    var editingMsg by remember { mutableStateOf<com.seltran.data.Message?>(null) }
    editingMsg?.let { em ->
        var editText by remember(em.id) { mutableStateOf(em.content) }
        com.seltran.ui.theme.GlassAlertDialog(
            onDismissRequest = { editingMsg = null },
            title = { Text("编辑消息", fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = editText, onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Ink, unfocusedTextColor = Ink,
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val t = editText.trim()
                    editingMsg = null
                    if (t.isNotBlank()) SubAgentManager.editAndResend(ctx, taskId, em, t, vm.config)
                }) { Text("保存并重发", color = AccentInk) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { editingMsg = null }) { Text("取消", color = Ink3) }
            },
        )
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = Paper) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                // ── 顶栏：返回 + 标题/状态 + 运行指示 ──
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(TI.ChevronLeft, "返回", tint = Ink, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 2.dp)) {
                        Text(
                            task?.title?.ifBlank { "子 Agent" } ?: "子 Agent",
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when (task?.status) {
                                "running" -> "执行中 · ${task.toolCallCount} 次工具调用"
                                "done" -> "已完成 · 交付 ${task.toolCallCount} 次工具调用"
                                "failed" -> "失败 · 可继续追问或重试"
                                else -> "已停止 · 可继续"
                            },
                            fontSize = 11.sp, color = Ink3,
                        )
                    }
                    if (running) {
                        Box(
                            Modifier.size(34.dp).clip(CircleShape)
                                .background(com.seltran.ui.theme.TintErr),
                            contentAlignment = Alignment.Center,
                        ) {
                            IconButton(onClick = { SubAgentManager.stop(taskId) }, modifier = Modifier.size(34.dp)) {
                                Icon(TI.Stop, "停止", tint = com.seltran.ui.theme.Err, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                androidx.compose.material3.HorizontalDivider(color = Line)

                // ── 任务目标（首轮固定可见，随时知道这个子 Agent 在干什么）──
                if (task != null && task.goal.isNotBlank()) {
                    Surface(
                        color = Paper3, shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            "任务目标：" + task.goal.replace("\n", " "),
                            fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }

                // ── 消息流（主对话全部能力：MessageBubble 复用）──
                if (task == null) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text("任务不存在或已清理", fontSize = 13.sp, color = Ink4)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp, start = 14.dp, end = 14.dp),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(msgs, key = { i, m -> "sam_${m.id}_$i" }) { _, m ->
                            com.seltran.ui.components.MessageBubble(
                                message = m,
                                showActions = !running,
                                onCopy = { clipboard.setText(AnnotatedString(m.content)); vm.showToast("已复制到剪贴板") },
                                onSpeak = speakMessage,
                                onRecall = { SubAgentManager.recall(ctx, taskId, m) },
                                onRegenerate = { SubAgentManager.regenerate(ctx, taskId, vm.config) },
                                onDelete = { SubAgentManager.deleteMessage(ctx, taskId, m) },
                                onRetry = { SubAgentManager.regenerate(ctx, taskId, vm.config) },
                                onEdit = { editingMsg = m },
                                onQuote = {},
                                soulName = "子 Agent",
                                soulAvatarUri = "builtin",
                                userName = vm.userProfile.name,
                                userAvatarUri = vm.userProfile.avatarUri,
                                onActionSend = { t -> SubAgentManager.sendUser(ctx, taskId, t, vm.config) },
                                subAgentTasks = vm.subAgents,
                                onOpenSubAgent = { id -> vm.openSubAgentId = id },
                            )
                        }
                    }
                }

                // ── 输入栏（交付后可继续：完整对话能力的另一半）──
                androidx.compose.material3.HorizontalDivider(color = Line)
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.fillMaxWidth().imePadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    var text by remember { mutableStateOf("") }
                    fun doSend() {
                        val t = text.trim()
                        if (t.isBlank() || task == null) return
                        text = ""
                        SubAgentManager.sendUser(ctx, taskId, t, vm.config)
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                if (running) "执行中…可先阅读过程" else "继续追问或派新活…",
                                fontSize = 13.sp, color = Ink4,
                            )
                        },
                        enabled = !running,
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Ink, unfocusedTextColor = Ink,
                            focusedContainerColor = Paper3, unfocusedContainerColor = Paper3,
                            focusedBorderColor = AccentInk, unfocusedBorderColor = Line,
                        ),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSend = { doSend() },
                        ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .background(if (running || text.isBlank()) com.seltran.ui.theme.AccentSoft else AccentInk)
                            .frost(GlassLevel.Standard, 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(
                            onClick = {
                                if (running) SubAgentManager.stop(taskId) else doSend()
                            },
                            enabled = running || text.isNotBlank(),
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                if (running) TI.Stop else TI.Send, null,
                                tint = if (running) com.seltran.ui.theme.Err else OnAccent,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
