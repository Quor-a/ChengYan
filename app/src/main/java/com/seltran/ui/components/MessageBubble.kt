package com.seltran.ui.components

/**
 * 消息行 —— 交互结构完整移植自 开源上游 ChatScreen.kt 的 MessageRow：
 *   · 气泡壳已删除（上游 原注释「已删除聊天气泡，正文直接走 Markdown 渲染」）：
 *     正文不再被气泡压窄，颜色只保留文字本身区分（用户暖褐 / AI 墨色），版式交给 Markdown。
 *   · 头像悬浮在左上角（Box + align(TopStart)），不挤压正文宽度；名字行留头像避让位。
 *   · 名字行「作者 · 时间」combinedClickable 长按 → MessageHeaderMenu（复制/编辑/删除）。
 *   · 思考：流式期间内联展示（surfaceVariant 底、限高），完成后折叠为「思考了 Ns ›」行，
 *     点开全量弹层（ThinkFoldRow 语义）。
 *   · 工具调用：名字行右侧「· N 工具」TinyChip 开关，点开活动流逐条明细（失败染红），
 *     点击某条打开详情弹层 —— 不再把整轮过程全量铺在正文里。
 *   · 操作按钮（复制/重新生成/删除）：只在「最后一条 AI 消息且本轮已结束」平铺
 *     （上游 showActions 门控；历史消息操作收进名字行长按菜单）。
 * 视觉仍为Seltran原创暖纸×墨×陶土橙。
 */

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.Message
import com.seltran.data.ToolCallInfo
import com.seltran.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.layout.widthIn
import com.seltran.core.SeltranUa

private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

/** 用户正文暖褐色（与 上游 删除气泡壳后的文字区分一致）。 */
/** 用户消息文字：磨砂黑底上必须是浅色（原来是米色底上的深棕，换肤后它会彻底消失）。 */
private val UserInk = Color(0xFF26282C)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: Message,
    showActions: Boolean,
    onCopy: () -> Unit,
    onSpeak: (String) -> Unit = {},
    onRecall: () -> Unit = {},
    onRegenerate: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onQuote: () -> Unit = {},
    // 身份：AI = 当前灵魂角色（头像/名字跟随灵魂注入），用户 = 设置里的用户资料
    soulName: String = "",
    soulAvatarUri: String = "",
    userName: String = "",
    userAvatarUri: String = "",
    onEditSoul: () -> Unit = {},
    onEditUser: () -> Unit = {},
    // A2UI Button 动作回传：点击按钮 = 发一条用户消息让 AI 继续编排
    onActionSend: (String) -> Unit = {},
    // 子 Agent（2026-12-07）：delegate_task 工具卡 / 交付卡的任务状态与打开对话框
    subAgentTasks: List<com.seltran.data.SubAgentTask> = emptyList(),
    onOpenSubAgent: (Long) -> Unit = {},
    /**
     * 这是不是**最新一条**消息。
     * 可视化弹窗/询问只在最新消息上自动弹一次；历史消息（往上滚到的旧气泡）
     * 一律只留入口卡，点开才弹 —— 否则每滚到一处就被弹窗糊一次脸。
     */
    isLatest: Boolean = false,
) {
    val isUser = message.role == "user"
    // ── 「本轮被用户中止」 ──
    // 新记录带 stopped 标记；老记录正文里留着 `（已停止生成）` 那句文案。
    // 两种都要认，否则升级后历史消息会退化成一行裸文案。
    val stopped = !isUser && (message.stopped || message.content.contains(STOP_SENTINEL))
    // 正文里残留的标记串必须摘掉：否则「组件 + 一句灰字」在说同一件事，重复。
    val stripped = if (stopped) message.content.replace(STOP_SENTINEL, "").trim() else message.content
    // 🔴「nullnullnullnullnull」展示侧清洗（2026-12-07）：上游流式帧的 "content":null
    //    曾被旧版解析成字面量 "null" 一帧帧拼进正文（流式解析已修），但**历史消息已经写脏**的还在。
    //    连续 ≥2 个 "null" 粘连成串是典型解析残留（正常行文不可能这么写），展示时摘掉；
    //    单个 "null" 可能是正常英文词，不动。只清 AI 消息，用户消息原样。
    val displayContent = if (isUser) stripped
    else stripped.replace(Regex("(?:null){2,}"), "").trim()
    val clipboard = LocalClipboardManager.current
    val cs = MaterialTheme.colorScheme
    // 名字行长按菜单（上游 MessageHeaderMenu：复制 / 编辑 / 删除）
    var headerMenu by remember { mutableStateOf(false) }
    // 「· N 工具」活动流开关
    var showActivity by remember { mutableStateOf(false) }
    // 思考全量弹层 / 工具详情弹层
    var thinkOpen by remember { mutableStateOf(false) }
    var detailEntry by remember { mutableStateOf<com.seltran.ui.components.ActivityEntry?>(null) }
    // 工具产物（文件 / 图片 / 文档）直接点开
    var artifactOpen by remember { mutableStateOf<com.seltran.data.Attachment?>(null) }
    // 活动流条目（思考 + 工具，真实时序混排，上游 ActivityEntry 语义）
    // key 里带「最后一个工具的结果长度」：工具结果是后填的（先上卡再执行），
    // 只按 size 当 key 会让最后一条永远停在「执行中」。
    val activityEntries = remember(
        message.toolCalls.size,
        message.toolCalls.lastOrNull()?.result?.length ?: -1,
        message.thinking,
        message.reasoningTokens,
    ) {
        buildList {
            if (message.thinking.isNotBlank()) {
                add(ActivityEntry(
                    category = ActivityCat.THINK,
                    title = buildString {
                        append(if (message.thinkingMs >= 1000) "思考了 ${formatDurationMs(message.thinkingMs)}" else "思考")
                        // 端点自报的思考 token（v1.9.51）：档位高低的硬证据
                        if (message.reasoningTokens > 0) {
                            append(" · ")
                            append(
                                if (message.reasoningTokens >= 1000)
                                    "%.1fk".format(message.reasoningTokens / 1000f)
                                else "${message.reasoningTokens}"
                            )
                            append(" tokens")
                        }
                    },
                    result = message.thinking,
                    durationMs = message.thinkingMs,
                ))
            }
            message.toolCalls.forEach { t ->
                // 先用落盘的结构化事实（真实字节）；老记录没有 → 从文本里抠
                val f = extractToolFacts(t.name, t.arguments, t.result, t.filesJson)
                val cat = activityCategoryOf(t.name, t.arguments)
                add(ActivityEntry(
                    category = cat,
                    title = resolveActivityTitle(cat, t.name, t.arguments),
                    toolName = t.name,
                    args = t.arguments,
                    result = t.result.takeIf { it.isNotBlank() },
                    // 失败标记优先用执行时落盘的结论，老记录回退文本判定
                    failed = if (t.result.isNotBlank()) t.failed || detectResultFailed(t.result) else false,
                    durationMs = t.durationMs,
                    facts = f.copy(source = toolSourceLabel(t.name, t.source)),
                ))
            }
        }
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    // 头像悬浮布局（上游）：28dp 头像 → 名字行下移 3dp 对齐中线，正文再留 10dp
    val avatarSize = 28
    val avatarIndent = (avatarSize + 10).dp

    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        // 🔴 头像：悬浮左上角，不是流式兄弟节点（两侧统一靠左，上游 同款）
        Box(Modifier.align(Alignment.TopStart)) {
            if (!isUser) AiAvatar(soulName, soulAvatarUri, onEditSoul) else UserAvatar(userName, userAvatarUri, onEditUser)
        }

        Column(Modifier.fillMaxWidth()) {
            // ── 名字行：作者 · 模型 · 时间（长按出菜单）+ 工具胶囊 ──
            Row(
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = avatarIndent, top = 3.dp, bottom = 4.dp),
            ) {
                Box {
                    Text(
                        "${if (isUser) userName.ifBlank { "你" } else soulName.ifBlank { "Seltran" }} · ${timeFmt.format(Date(message.time))}",
                        fontSize = 11.sp,
                        color = if (isUser) Ink3 else Ink2,
                        modifier = Modifier.combinedClickable(
                            onClick = {},
                            onLongClick = {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                headerMenu = true
                            },
                        ),
                    )
                    MessageHeaderMenu(
                        expanded = headerMenu,
                        onDismiss = { headerMenu = false },
                        showEdit = isUser,
                        onCopy = { headerMenu = false; clipboard.setText(AnnotatedString(message.content)); onCopy() },
                        onEdit = { headerMenu = false; onEdit() },
                        onDelete = { headerMenu = false; onDelete() },
                        onQuote = { headerMenu = false; onQuote() },
                    )
                }
                if (!isUser && message.model != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(message.model, fontSize = 10.sp, color = Ink4, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // 「· N 工具」胶囊（上游 TinyChip）：只数工具调用，思考有自己的一行。
                // 有产物时把「几个文件」也报上 —— 用户最关心的就是「它到底动了几个文件」。
                if (!isUser && message.toolCalls.isNotEmpty()) {
                    val artifactCount = activityEntries
                        .flatMap { it.facts?.files ?: emptyList() }
                        // 只数「交给用户的产物」：读/删/列目录不是交付物
                        .filter { it.opKey in setOf("write", "append", "generate", "download") && !it.dir }
                        .distinctBy { it.path }
                        .size
                    Spacer(Modifier.width(6.dp))
                    TinyChip(
                        onClick = { showActivity = !showActivity },
                        containerColor = Paper2,
                    ) {
                        Text(
                            if (showActivity) "收起" else buildString {
                                append("· ${message.toolCalls.size} 工具")
                                if (artifactCount > 0) append(" · $artifactCount 文件")
                                if (message.thinking.isNotBlank()) append(" · 思考")
                            },
                            fontSize = 9.sp, color = AccentInk,
                        )
                    }
                }
            }

            // ── 子 Agent 专属工具调用显示（delegate_task）──────────────────
            // 这一次工具调用不走通用工具行：渲染独立卡片（状态徽章 / 实时活动 /
            // 语义计数 / 进入对话 / 停止），子 Agent 的执行过程在主对话里持续可见。
            if (!isUser) {
                message.toolCalls.filter { it.name == "delegate_task" }.forEach { tc ->
                    val tid = Regex("\"task_id\"\\s*:\\s*(\\d+)").find(tc.result)
                        ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    SubAgentCard(
                        task = subAgentTasks.firstOrNull { it.id == tid },
                        onOpen = { if (tid != 0L) onOpenSubAgent(tid) },
                        onStop = { if (tid != 0L) com.seltran.data.SubAgentManager.stop(tid) },
                        modifier = Modifier.padding(start = avatarIndent, top = 2.dp, bottom = 6.dp),
                    )
                }
            }

            // ── 活动流（上游 ActivityStreamView 同构：汇总行 + 逐条明细 + 详情弹层）──
            if (showActivity && activityEntries.isNotEmpty()) {
                ActivityStreamView(
                    entries = activityEntries,
                    onOpenEntry = { e -> if (e.isThink) thinkOpen = true else detailEntry = e },
                    modifier = Modifier.padding(start = avatarIndent),
                )
                Spacer(Modifier.height(6.dp))
            }

            // ── 产物条：工具调用产出的文件 / 图片 / 文档 / 网页，一条条可直接点开 ──
            // 不必先展开「N 工具」再进详情 —— 交付物应当一眼可见、一按即开。
            // 每条标明「点了会怎么打开」（看图 / 播放 / 预览网页 / 打开 / 外部打开），
            // 并带上真实体积，用户不用先点进去猜。
            if (!isUser) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                var externalFile by remember { mutableStateOf<java.io.File?>(null) }
                val artifacts = remember(message.toolCalls) {
                    message.toolCalls
                        .flatMap { tc -> extractToolFacts(tc.name, tc.arguments, tc.result, tc.filesJson).files }
                        // 交付物只算「写/追加/生成/下载」：读过的、列过的、删掉的
                        // 都不是「给你的东西」，混进产物条只会让用户以为多了几个文件。
                        .filter { it.opKey in setOf("write", "append", "generate", "download") && !it.dir }
                        .distinctBy { it.path }
                        .take(8)
                }
                if (artifacts.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = avatarIndent)
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        artifacts.forEach { f ->
                            val resolved = androidx.compose.runtime.remember(f.path) {
                                runCatching { com.seltran.data.WorkspaceManager.resolveAny(ctx, f.path) }.getOrNull()
                            }
                            androidx.compose.material3.Surface(
                                shape = RoundedCornerShape(11.dp),
                                color = Color(0xFFF2F3F5),
                                border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                                modifier = Modifier.padding(end = 6.dp)
                                    .clickable(enabled = resolved != null) {
                                        val file = resolved ?: return@clickable
                                        // 唯一分派点：图片/视频/网页/文档进应用内，压缩包交外部
                                        if (routeOf(f.kind) == FileRoute.EXTERNAL) externalFile = file
                                        else artifactOpen = attachmentOf(file, f.kind)
                                    },
                            ) {
                                Row(Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Icon(fileKindIcon(f.kind), null, Modifier.size(13.dp),
                                        tint = if (resolved != null) AccentInk else Ink4)
                                    Spacer(Modifier.width(5.dp))
                                    Column {
                                        Text(f.path.substringAfterLast('/').ifBlank { f.path },
                                            fontSize = 10.5.sp,
                                            color = if (resolved != null) Ink else Ink3,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 132.dp))
                                        Text(
                                            buildString {
                                                append(f.op)
                                                if (f.sizeLabel.isNotBlank()) append(" · ").append(f.sizeLabel)
                                                if (resolved != null) append(" · ").append(routeLabelOf(f.kind))
                                            },
                                            fontSize = 8.5.sp, color = Ink4,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                // 外部打开是副作用：放在 effect 里，别在组合期直接 startActivity
                externalFile?.let { file ->
                    LaunchedEffect(file) {
                        com.seltran.ui.screens.SeltranDocOpener.open(ctx, file)
                        externalFile = null
                    }
                }
            }

            // ── 思考：流式内联 / 完成折叠行（上游 ThinkFoldRow）──
            if (!isUser && message.thinking.isNotBlank()) {
                val active = message.streaming && message.content.isBlank()
                if (active) {
                    ThinkInlineContent(message.thinking)
                    Spacer(Modifier.height(6.dp))
                } else {
                    ThinkFoldRow(
                        durationMs = message.thinkingMs,
                        reasoningTokens = message.reasoningTokens,
                        onClick = { thinkOpen = true },
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }

            // ── 附件（图片 / 视频 / 文档 / 音频，用户与 AI 双向）──
            if (message.images.isNotEmpty() || message.attachments.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = avatarIndent, bottom = 6.dp)) {
                    message.images.forEach { b64 -> ImageThumb(b64) }
                    message.attachments.forEach { a -> AttachmentBubble(a) }
                }
            }

            // ── 主动发言标记 ──
            // 人格自己开口说的那句，不标出来用户会以为自己漏看了一条提问，
            // 也会奇怪「我什么都没说它为什么在回我」。
            if (!isUser && message.proactive) {
                Row(
                    Modifier.padding(start = avatarIndent, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(AccentSoft)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("主动", fontSize = 10.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "没人说话时它自己找的你",
                        fontSize = 10.sp, color = Ink4,
                    )
                }
            }

            // ── 正文（气泡壳已删除，直接渲染，满宽）──
            Box(Modifier.padding(top = 10.dp)) {
                if (message.isError) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(message.content, style = MaterialTheme.typography.bodySmall, color = Err, lineHeight = 20.sp)
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)) {
                            Text("重试", fontSize = 11.sp, color = AccentInk)
                        }
                    }
                } else if (isUser) {
                    // 用户消息给一块玻璃：整页助手内容满宽无底时，没有这块的话
                    // 屏幕就是一整片深色文字，视觉上"一片黑"、也读不出谁在说话。
                    Box(
                        Modifier
                            .widthIn(max = 560.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .frost(GlassLevel.Standard, 10.dp)
                            .padding(horizontal = 13.dp, vertical = 10.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                message.content,
                                style = MaterialTheme.typography.bodyMedium,
                                color = UserInk,
                                lineHeight = 23.sp,
                            )
                        }
                    }
                } else if (message.subAgentTaskId != 0L) {
                    // ── 子 Agent 交付消息：专属交付卡（标题 + 交付内容 + 查看对话）──
                    // 不渲染成普通 AI 气泡 —— 交付是「子 Agent 结束不静默」的可见凭证。
                    SubAgentDeliverCard(
                        task = subAgentTasks.firstOrNull { it.id == message.subAgentTaskId },
                        title = message.subAgentTitle,
                        summary = displayContent,
                        onOpen = { onOpenSubAgent(message.subAgentTaskId) },
                    )
                } else {
                    Column(Modifier.fillMaxWidth()) {
                        // A2UI 画布：先摘出 ```a2ui 围栏（Agent-to-UI 协议，声明式组件树）
                        val a2 = remember(displayContent) {
                            com.seltran.data.A2uiParser.parse(displayContent)
                        }
                        // ui-card 富卡片：从正文摘出围栏 JSON，渲染成结构化组件
                        val parsed = remember(a2.first, displayContent) {
                            com.seltran.data.UiCardParser.parse(a2.first)
                        }
                        // 可视化小卡片（vision-card 围栏）：统一卡壳 + AI 自由写的卡体 HTML
                        val vCards = remember(parsed.first) {
                            com.seltran.data.VisualFences.parseCards(parsed.first)
                        }
                        // 可视化弹窗（visual-popup 围栏）：一张可操作的表单 —— 正文/配图/输入框/按钮
                        val vPopups = remember(vCards.first) {
                            com.seltran.data.VisualFences.parsePopups(vCards.first)
                        }
                        // 可视化询问（visual-ask 围栏）：一个问题 + 候选答案
                        val vAsks = remember(vPopups.first) {
                            com.seltran.data.VisualFences.parseAsks(vPopups.first)
                        }
                        // AIP 文档排版（aip 围栏）：一页纸的标题/段落/表格/代码/图表
                        val aipDoc = remember(vAsks.first) {
                            com.seltran.data.AipDoc.parseFences(vAsks.first)
                        }
                        // 围栏被摘除后正文可能只剩空白。此时不要再渲染一个空 Text（会留出空行），
                        // 并且若「无正文 + 无卡片 + 无工具 + 非流式」，给一行提示，
                        // 避免用户看到一条完全空白的气泡（旧版正是这种现象）。
                        // 被中止的那轮不适用：它有专门的 StoppedNotice，不再叠一行灰字。
                        val bodyText = aipDoc.first
                        val hasVisual = a2.second.isNotEmpty() || parsed.second.isNotEmpty() ||
                            vCards.second.isNotEmpty() || vPopups.second.isNotEmpty() ||
                            vAsks.second.isNotEmpty() || aipDoc.second.isNotEmpty()
                        if (bodyText.isNotBlank()) {
                            // 🔴 2026-12-07 修复「不能自由复制」：MarkdownText 是 Column + 多个 Text，
                            //    Compose 里跨 Text 选字必须包 SelectionContainer，否则长按无选择柄。
                            //    只包正文，不包按钮/卡片（否则点按钮会被文本选择抢走）。
                            SelectionContainer { MarkdownText(bodyText) }
                        } else if (!hasVisual && !message.streaming && message.toolCalls.isEmpty() &&
                            message.thinking.isBlank() && !stopped
                        ) {
                            Text("（这条消息没有正文内容）", fontSize = 12.sp, color = Ink4)
                        }
                        if (a2.second.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            a2.second.forEach { surface ->
                                A2uiSurface(surface) { label, action ->
                                    onActionSend("【界面操作】$label " + action.optString("name") +
                                        (if (action.optJSONObject("context")?.length() ?: 0 > 0)
                                            " 上下文：" + action.optJSONObject("context").toString() else ""))
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        if (parsed.second.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            parsed.second.forEach { card ->
                                UiCardView(card, onAction = onActionSend)
                                Spacer(Modifier.height(6.dp))
                            }
                        }

                        // ── 可视化小卡片 ──
                        if (vCards.second.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            vCards.second.forEach { card ->
                                var expand by remember(card.raw) { mutableStateOf(false) }
                                VisualCardView(card, onExpand = { expand = true })
                                if (expand) {
                                    androidx.compose.ui.window.Dialog(
                                        onDismissRequest = { expand = false },
                                        properties = androidx.compose.ui.window.DialogProperties(
                                            usePlatformDefaultWidth = false,
                                        ),
                                    ) {
                                        Column(
                                            Modifier.fillMaxSize()
                                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                                .padding(14.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(Paper)
                                                .border(0.5.dp, Line, RoundedCornerShape(16.dp)),
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    card.title.ifBlank { "小卡片" },
                                                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                                    color = Ink, modifier = Modifier.weight(1f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    "关闭", fontSize = 12.sp, color = Ink2,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(Paper3)
                                                        .border(0.5.dp, Line, RoundedCornerShape(9.dp))
                                                        .clickable { expand = false }
                                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                                )
                                            }
                                            Column(
                                                Modifier.fillMaxWidth().weight(1f)
                                                    .verticalScroll(rememberScrollState()),
                                            ) {
                                                VisualHtmlBody(
                                                    card.html,
                                                    com.seltran.data.VisualFences.parseColor(card.accent)
                                                        ?.let { Color(it) } ?: AccentInk,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                        }

                        // ── AIP 文档排版 ──
                        if (aipDoc.second.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            aipDoc.second.forEach { doc ->
                                var full by remember(doc.raw) { mutableStateOf(false) }
                                AipDocView(doc, onExpand = { full = true })
                                if (full) AipDocDialog(doc, onClose = { full = false })
                                Spacer(Modifier.height(6.dp))
                            }
                        }

                        // ── 可视化弹窗（表单）：气泡里留入口卡，首次自动弹出一次 ──
                        //    提交 = 把「按钮 + 各输入框的值」作为一条用户消息回给 AI；
                        //    取消 = 静默关掉不回传（用户没表态，不替他答）。
                        run {
                            val popups = vPopups.second
                            if (popups.isNotEmpty()) {
                                var open by remember(message.id, popups) {
                                    mutableStateOf(
                                        // 只有最新一条、且没弹过，才自动弹出
                                        if (!isLatest) null
                                        else popups.firstOrNull { p ->
                                            VisualPopupGate.claim(message.id.toString() + ":p:" + p.key)
                                        },
                                    )
                                }
                                popups.forEach { p ->
                                    VisualEntryCard(
                                        title = p.cardTitle.ifBlank { p.title },
                                        subtitle = p.cardDesc.ifBlank {
                                            p.subtitle.ifBlank {
                                                if (p.inputs.isNotEmpty()) "填写后提交" else "点开查看"
                                            }
                                        },
                                        emoji = p.emoji.ifBlank { p.icon },
                                        tag = "弹窗",
                                        tags = p.tags,
                                        onClick = { open = p },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                }
                                val cur = open
                                if (cur != null) {
                                    VisualPopupHost(
                                        popup = cur,
                                        onDismiss = { open = null },
                                        onSubmit = { label, value, inputs ->
                                            val labels = cur.inputs.associate { it.id to it.label }
                                            open = null
                                            onActionSend(visualPopupReply(label, value, inputs, labels))
                                        },
                                    )
                                }
                            }
                        }
                        // ── 可视化询问（与 ask_user 同一条通道）：作答与跳过都回传 ──
                        run {
                            val asks = vAsks.second
                            if (asks.isNotEmpty()) {
                                var open by remember(message.id, asks) {
                                    mutableStateOf(
                                        // 同上：历史气泡不自动弹，只留入口卡
                                        if (!isLatest) null
                                        else asks.firstOrNull { a ->
                                            VisualPopupGate.claim(message.id.toString() + ":a:" + a.key)
                                        },
                                    )
                                }
                                asks.forEach { a ->
                                    VisualEntryCard(
                                        title = a.title.ifBlank { "AI 想问你" },
                                        subtitle = a.question,
                                        emoji = a.emoji,
                                        tag = "询问",
                                        onClick = { open = a },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                }
                                val cur = open
                                if (cur != null) {
                                    VisualAskHost(
                                        ask = cur,
                                        onAnswer = { ans ->
                                            open = null
                                            onActionSend(visualAskReply(ans))
                                        },
                                        onSkip = {
                                            open = null
                                            onActionSend(visualAskReply(""))
                                        },
                                    )
                                }
                            }
                        }
                        // 搜索来源胶囊（对标 开源上游 引用溯源）：web_search 结果里的标题+链接，可点开
                        val sources = remember(message.toolCalls) {
                            message.toolCalls.filter { it.name == "web_search" }.flatMap { tc ->
                                Regex("(\\d+)\\. (.+)\\n\\s+(https?://\\S+)").findAll(tc.result).map { m ->
                                    Triple(m.groupValues[2].trim(), m.groupValues[3].trim(), m.groupValues[1])
                                }.toList()
                            }.distinctBy { it.second }.take(6)
                        }
                        if (sources.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                                val ctx = androidx.compose.ui.platform.LocalContext.current
                                sources.forEach { (title, url, idx) ->
                                    androidx.compose.material3.Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color(0xFFF2F3F5),
                                        border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                                        modifier = Modifier.padding(end = 6.dp).clickable {
                                            // 搜索来源决定落点：内置浏览器 / 系统浏览器
                                            if (com.seltran.data.SearchSource.current == com.seltran.data.SearchSource.BROWSER) {
                                                com.seltran.browser.BrowserHub.openUrl(url)
                                            } else {
                                                runCatching {
                                                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                                                }
                                            }
                                        },
                                    ) {
                                        Row(Modifier.padding(horizontal = 9.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text("[$idx]", fontSize = 10.sp, color = AccentInk)
                                            Spacer(Modifier.width(4.dp))
                                            Text(title.take(24), fontSize = 11.sp, color = Ink2, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        if (message.streaming) StreamingCursor()
                        // 「已停止」状态条：放在正文之后，作为这一轮的收尾标记。
                        // 不放在正文之前 —— 用户先看到的应该是已经生成的内容，再是"到此为止"。
                        if (stopped) {
                            Spacer(Modifier.height(if (bodyText.isNotBlank() || hasVisual) 10.dp else 2.dp))
                            StoppedNotice(hasBody = bodyText.isNotBlank() || hasVisual || message.toolCalls.isNotEmpty())
                        }
                    }
                }
            }

            // ── 操作按钮行（2026-12-07 用户裁定：每条消息都有，不再只显示最后一条）──
            if (showActions && !message.streaming) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().padding(start = avatarIndent)
                        .horizontalScroll(rememberScrollState()),   // 按钮多了横向可滑，不挤压/不裁掉
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BubbleActionButton("复制", Ink3) { clipboard.setText(AnnotatedString(displayContent)); onCopy() }
                    // 🔴 引用：操作栏直接可见（之前只藏在名字行长按菜单里，用户根本找不到）。
                    //    点一下加入/移出引用，可连续点多条；输入框上方显示引用 chips。
                    if (displayContent.isNotBlank()) {
                        BubbleActionButton("引用", AccentInk, onQuote)
                    }
                    // 朗读：接 TTS 通道（与 speak 工具、语音宠物同一条 TtsHolder 队列）
                    if (displayContent.isNotBlank()) {
                        BubbleActionButton("朗读", AccentInk) { onSpeak(displayContent) }
                    }
                    if (!isUser) BubbleActionButton("重新生成", AccentInk, onRegenerate)
                    if (isUser) {
                        BubbleActionButton("编辑", Ink3, onEdit)
                        // 撤回：连同后面 AI 已输出的回复一起撤，正文填回输入框
                        BubbleActionButton("撤回", Ink3, onRecall)
                    }
                    BubbleActionButton("删除", Ink3, onDelete)
                }
            }
        }
    }

    // 思考过程全量弹层
    if (thinkOpen) {
        GlassAlertDialog(
            onDismissRequest = { thinkOpen = false },
            title = {
                Text(
                    if (message.thinkingMs > 0) "思考了 ${message.thinkingMs / 1000}s" else "思考过程",
                    fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    message.thinking,
                    style = MaterialTheme.typography.bodySmall, color = Ink2, lineHeight = 20.sp,
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { thinkOpen = false }) { Text("关闭", color = Ink2) } },
        )
    }

    // 工具产物浏览（文件 / 图片 / 文档，应用内打开 + 可保存）
    artifactOpen?.let { a ->
        com.seltran.ui.screens.AttachmentViewer(a, onDismiss = { artifactOpen = null })
    }
    // 工具/思考详情弹层（结构化事实：工具 / 功能 / 文件 / 参数 / 指标 / 结果）
    detailEntry?.let { e ->
        ActivityDetailSheet(entry = e, onDismiss = { detailEntry = null })
    }
}

/* ---------- 名字行长按菜单（上游 MessageHeaderMenu） ---------- */

@Composable
private fun MessageHeaderMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    showEdit: Boolean,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onQuote: () -> Unit = {},
) {
    androidx.compose.material3.DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("复制", fontSize = 14.sp) }, onClick = onCopy)
        // 🔴 引用入口只在操作栏（长按菜单已有复制，再放引用会混淆；用户裁定删掉）
        if (showEdit) DropdownMenuItem(text = { Text("编辑", fontSize = 14.sp) }, onClick = onEdit)
        DropdownMenuItem(text = { Text("删除", fontSize = 14.sp, color = Err) }, onClick = onDelete)
    }
}

/* ---------- TinyChip（上游 同款：20dp 高圆角胶囊） ---------- */

@Composable
private fun TinyChip(
    onClick: () -> Unit,
    containerColor: Color,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(20.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
    }
}


/** 思考折叠行（上游 ThinkFoldRow：✦ 思考了 Ns ›）。 */
@Composable
private fun ThinkFoldRow(durationMs: Long, reasoningTokens: Int = 0, onClick: () -> Unit) {
    val label = buildString {
        append(if (durationMs >= 1000) "思考了 ${formatDurationMs(durationMs)}" else "思考过程")
        // 端点自报的思考 token（v1.9.51）—— 档位调高调低时这个数字会跟着变，
        // 是用户验证「思考强度真的生效」的唯一硬证据，值得放在折叠行上。
        if (reasoningTokens > 0) {
            append(" · ")
            append(if (reasoningTokens >= 1000) "%.1fk".format(reasoningTokens / 1000f) else "$reasoningTokens")
            append(" tokens")
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("✦", fontSize = 12.sp, color = Accent)
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 13.sp, color = Ink.copy(alpha = 0.82f))
        Spacer(Modifier.width(4.dp))
        Text("›", fontSize = 12.sp, color = Ink4)
    }
}

/** 流式期间内联展示实时思考（surfaceVariant 底 + 细边框，限高滚动）。 */
@Composable
private fun ThinkInlineContent(text: String) {
    val cs = MaterialTheme.colorScheme
    // 三点依次呼吸（v1.9.51）：静态的「思考中…」看不出它还活着，
    // 尤其是深度推理要等十几秒的时候，用户会以为卡死。
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "thinkDots")
    val dots = (0..2).map { i ->
        tr.animateFloat(
            initialValue = 0.2f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = androidx.compose.animation.core.tween(
                    durationMillis = 620,
                    delayMillis = i * 160,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
                repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "dot$i",
        )
    }
    // 顶部一条来回扫过的微光，提示"正在产出"而不是"已经停在这了"
    val scan by tr.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                durationMillis = 1600,
                easing = androidx.compose.animation.core.LinearEasing,
            ),
        ),
        label = "scan",
    )
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Paper2)
            .border(0.4.dp, Line.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
            .padding(10.dp, 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✦", fontSize = 11.sp, color = AccentInk)
            Spacer(Modifier.width(4.dp))
            Text("思考中", fontSize = 10.sp, color = AccentInk, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(3.dp))
            dots.forEach { a ->
                Box(
                    Modifier
                        .padding(horizontal = 1.dp)
                        .size(3.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(AccentInk.copy(alpha = a.value)),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        // 微光扫描线
        Box(Modifier.fillMaxWidth().height(1.dp)) {
            Box(
                Modifier
                    .fillMaxWidth(0.34f)
                    .fillMaxHeight()
                    .offset(x = (scan * 200).dp)
                    .background(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                AccentInk.copy(alpha = 0.45f),
                                Color.Transparent,
                            )
                        )
                    ),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text.takeLast(600),
            fontSize = 11.sp, color = Ink3, lineHeight = 17.sp,
            modifier = Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
        )
    }
}

/* ---------- 操作按钮（上游 BubbleActionButton：28dp 高文字按钮） ---------- */

@Composable
private fun BubbleActionButton(label: String, tint: Color, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        modifier = Modifier.height(28.dp),
    ) {
        Text(label, fontSize = 11.sp, color = tint)
    }
}

/* ---------- 头像（Seltran原创视觉，布局同 上游 悬浮位） ---------- */

@Composable
private fun AiAvatar(name: String, avatarUri: String, onClick: () -> Unit) {
    Box(
        Modifier.size(28.dp).background(AccentSoft, RoundedCornerShape(9.dp))
            .border(0.4.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.045f), RoundedCornerShape(9.dp))
            // 点 AI 头像 = 编辑当前灵魂角色资料
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        AvatarImageOrChar(avatarUri, name.ifBlank { "Seltran" })
    }
}

@Composable
private fun UserAvatar(name: String, avatarUri: String, onClick: () -> Unit) {
    Box(
        Modifier.size(28.dp).background(Paper3, RoundedCornerShape(9.dp))
            .border(0.4.dp, Line2, RoundedCornerShape(9.dp))
            // 点自己的头像 = 编辑用户资料
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        AvatarImageOrChar(avatarUri, name.ifBlank { "你" })
    }
}

/** 头像渲染：builtin = 内置 Sela vector；文件路径 = 用户上传图；空 = 首字圆标。 */
@Composable
private fun AvatarImageOrChar(avatarUri: String, fallback: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp = remember(avatarUri) {
        when {
            avatarUri == "builtin" -> null
            avatarUri.isBlank() -> null
            else -> runCatching {
                android.graphics.BitmapFactory.decodeFile(avatarUri)
            }.getOrNull()
        }
    }
    when {
        avatarUri == "builtin" -> Image(
            painter = androidx.compose.ui.res.painterResource(com.seltran.R.drawable.ic_soul_default),
            contentDescription = fallback,
            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        bmp != null -> Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = fallback,
            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        else -> Text(fallback.take(1), fontSize = 11.sp, color = Ink2)
    }
}

@Composable
private fun ImageThumb(base64: String) {
    val bmp = remember(base64) {
        runCatching {
            val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "附图",
            modifier = Modifier.size(110.dp).background(Paper3, RoundedCornerShape(10.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop
        )
    }
}

@Composable
fun StreamingCursor() {
    val transition = rememberInfiniteTransition(label = "cursor")
    val alpha by transition.animateFloat(
        initialValue = 1f, targetValue = 0.1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "blink"
    )
    Box(
        Modifier.padding(start = 3.dp).size(width = 2.dp, height = 16.dp)
            .background(Accent.copy(alpha = alpha), RoundedCornerShape(1.dp))
    )
}

/** 消息附件卡片：一律应用内浏览（图片/视频/文档统一走 AttachmentViewer，可保存）。 */
@Composable
private fun AttachmentBubble(a: com.seltran.data.Attachment) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasUri = !a.uri.isNullOrBlank()
    // 🔴 2026-12-07：点附件一律应用内打开，不再「手机打开 or 应用内打开」二选一。
    var viewerOpen by remember { mutableStateOf(false) }
    if (viewerOpen) {
        com.seltran.ui.screens.AttachmentViewer(a, onDismiss = { viewerOpen = false })
    }
    fun open() { viewerOpen = true }
    when (a.type) {
        "image" -> {
            if (a.base64 != null) {
                Box(Modifier.clickable { open() }) { ImageThumb(a.base64!!) }
            } else if (hasUri) {
                // 无 coil 依赖：用 ContentResolver 解码本地 URI 显示缩略图
                val bmp = runCatching {
                    android.graphics.BitmapFactory.decodeStream(
                        context.contentResolver.openInputStream(android.net.Uri.parse(a.uri))
                    )
                }.getOrNull()
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = a.name,
                        modifier = Modifier
                            .sizeIn(maxWidth = 200.dp, maxHeight = 200.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { open() },
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }
            }
        }
        "video" -> {
            Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFF2F3F5),
                modifier = Modifier.clickable { open() }) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("▶", fontSize = 20.sp, color = Ink2)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text("视频 · ${a.name}", fontSize = 12.sp, color = Ink, maxLines = 1)
                        Text("${a.size / 1024}KB · 点击播放", fontSize = 10.sp, color = Ink3)
                    }
                }
            }
        }
        "html" -> {
            // AI 生成的网页：点开是**渲染后的页面**（HtmlPageView），不是源码。
            // 卡片上必须写「网页」，否则用户会以为是文档、点开看到排版才反应过来。
            Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFF2F3F5),
                modifier = Modifier.clickable { open() }) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Language, null, Modifier.size(16.dp), tint = AccentInk)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(a.name, fontSize = 12.sp, color = Ink, maxLines = 1)
                        Text(
                            "网页 · ${a.size / 1024}KB · 点击预览",
                            fontSize = 10.sp, color = Ink2,
                        )
                    }
                }
            }
        }
        else -> {
            Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFF2F3F5),
                modifier = Modifier.clickable { open() }) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (a.type == "audio") "♪" else "📄", fontSize = 18.sp)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(a.name, fontSize = 12.sp, color = Ink, maxLines = 1)
                        Text(
                            "${if (a.type == "audio") "音频" else "文档"} · ${a.size / 1024}KB · 点击浏览",
                            fontSize = 10.sp, color = Ink2,
                        )
                    }
                }
            }
        }
    }
}

/* ==================== ui-card 富卡片渲染 ==================== */
/**
 * 状态徽章文案本地化。
 *
 * 模型几乎总是直接给 `ok` / `err` / `warn` 这种英文枚举（对照用户截图：
 * 徽章上写的就是 "ok"、"err"、"warn"，中文界面里非常突兀）。
 * 颜色仍按**原值**判定（见调用点的 fg 计算），这里只负责显示文案。
 */
private fun statusLabel(state: String): String {
    val s = state.trim().lowercase()
    return when {
        s == "ok" || s == "on" || s == "true" || s == "yes" || s == "up" || s == "okay" -> "正常"
        s == "err" || s == "error" || s == "fail" || s == "failed" ||
            s == "false" || s == "no" || s == "down" -> "异常"
        s == "warn" || s == "warning" || s == "degraded" -> "警告"
        s == "pending" || s == "waiting" || s == "todo" -> "待处理"
        s == "running" || s == "loading" || s == "busy" || s == "working" -> "进行中"
        s == "done" || s == "success" || s == "finished" || s == "complete" -> "完成"
        s == "off" || s == "disabled" -> "关闭"
        s == "enabled" || s == "active" -> "已启用"
        s == "idle" -> "空闲"
        else -> state.ifBlank { "—" }
    }
}

@Composable
private fun UiCardView(
    card: com.seltran.data.UiCardParser.Card,
    onAction: (String) -> Unit = {},
) {
    // ── 无壳形态 ──
    // 分隔线和留白以前也套了一层卡壳 → 用户看到的是两张「空白卡」。
    // 这两种组件本来不是一个盒子，直接画本体。
    if (card.kind == com.seltran.data.UiCardParser.Kind.SPACER) {
        Spacer(Modifier.height(card.progress.toInt().coerceIn(2, 96).dp))
        return
    }
    if (card.kind == com.seltran.data.UiCardParser.Kind.DIVIDER) {
        Box(Modifier.fillMaxWidth().padding(vertical = 7.dp).height(0.5.dp).background(Line))
        return
    }
    val accent = if (card.tone == "accent" || card.tone == "warn") AccentInk else Ink2
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .frost(GlassLevel.Standard, 10.dp, baseAlpha = 0.05f),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (card.title.isNotBlank()) {
                Text(card.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = accent)
                Spacer(Modifier.height(6.dp))
            }
            // 兜底：任何组件都不许渲染成「一个空白框」。字段全空时给一行灰字，
            // 让用户知道是模型没给内容，而不是客户端坏了（用户测试台里
            // palette / formula / translate 就是这么变成空卡的）。
            if (uiCardIsBlank(card)) {
                Text(
                    "（" + card.genericType.ifBlank { "这张卡片" } + " 没有可显示的内容）",
                    fontSize = 12.sp, color = Ink4,
                )
                return@Column
            }
            when (card.kind) {

                com.seltran.data.UiCardParser.Kind.NOTE,
                com.seltran.data.UiCardParser.Kind.CODE -> {
                    if (card.label.isNotBlank()) {
                        Text(statusLabel(card.label), fontSize = 11.sp, color = Ink3)
                        Spacer(Modifier.height(3.dp))
                    }
                    if (card.body.isNotBlank()) {
                        if (card.kind == com.seltran.data.UiCardParser.Kind.CODE) {
                            Box(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                    .background(Paper2).padding(10.dp),
                            ) {
                                Text(
                                    card.body, fontSize = 11.5.sp, color = CodeFg,
                                    fontFamily = FontFamily.Monospace, lineHeight = 17.sp,
                                )
                            }
                        } else {
                            Text(card.body, fontSize = 13.sp, color = Ink, lineHeight = 20.sp)
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.LIST -> {
                    when (card.mode) {
                        // 面包屑：一条路径，不该被编号成一列
                        "inline" -> Text(
                            card.items.joinToString("  ›  "),
                            fontSize = 12.5.sp, color = Ink2,
                        )
                        // 标签云 / 头像组：横排小片
                        "chips" -> UiChipsRow(options = card.items, accent = accent)
                        else -> {
                            if (card.itemsDetailed.isNotEmpty()) {
                                card.itemsDetailed.forEachIndexed { i, item ->
                                    Row(Modifier.padding(vertical = 3.dp)) {
                                        Box(
                                            Modifier.size(20.dp)
                                                .background(accent.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                "${i + 1}", fontSize = 11.sp, color = accent,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                item.title, fontSize = 13.sp, color = Ink,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            if (item.desc.isNotBlank()) {
                                                Text(item.desc, fontSize = 12.sp, color = Ink3, lineHeight = 17.sp)
                                            }
                                        }
                                        if (item.value.isNotBlank()) {
                                            Text(
                                                item.value, fontSize = 12.sp, color = accent,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                }
                            } else {
                                card.items.forEach { item ->
                                    Row(Modifier.padding(vertical = 2.dp)) {
                                        Text("· ", fontSize = 13.sp, color = accent)
                                        Text(item, fontSize = 13.sp, color = Ink, modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.KV -> {
                    card.kv.forEach { (k, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(k, fontSize = 12.sp, color = Ink2, modifier = Modifier.weight(1f))
                            Text(v, fontSize = 12.sp, color = Ink, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.QUOTE -> {
                    Row {
                        Box(Modifier.width(3.dp).height(IntrinsicSize.Min).background(accent, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                "“${card.body}”", fontSize = 14.sp, color = Ink, lineHeight = 22.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            )
                            if (card.author.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text("—— ${card.author}", fontSize = 12.sp, color = Ink3)
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.TIMELINE -> {
                    if (card.itemsDetailed.isEmpty()) {
                        Text(card.body.ifBlank { "（没有时间线条目）" }, fontSize = 12.sp, color = Ink3)
                    } else card.itemsDetailed.forEachIndexed { i, item ->
                        Row {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(10.dp).background(accent, CircleShape))
                                if (i < card.itemsDetailed.lastIndex) {
                                    Box(Modifier.width(2.dp).height(28.dp).background(Ink4.copy(alpha = 0.45f)))
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.padding(bottom = 6.dp)) {
                                Text(item.title, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
                                if (item.desc.isNotBlank()) {
                                    Text(item.desc, fontSize = 12.sp, color = Ink3, lineHeight = 17.sp)
                                }
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.STAT -> {
                    if (card.kv.isEmpty()) {
                        Text(card.body.ifBlank { "（没有数据）" }, fontSize = 12.sp, color = Ink3)
                    } else card.kv.forEach { (k, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
                            Column(Modifier.weight(1f)) {
                                Text(k, fontSize = 11.sp, color = Ink3)
                                Text(v, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = accent)
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.ACTION -> {
                    if (card.body.isNotBlank()) Text(card.body, fontSize = 13.sp, color = Ink, lineHeight = 20.sp)
                    if (card.actions.isNotEmpty()) {
                        if (card.body.isNotBlank()) Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            card.actions.forEach { a ->
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = accent.copy(alpha = 0.13f),
                                    border = androidx.compose.foundation.BorderStroke(0.4.dp, accent.copy(alpha = 0.35f)),
                                    modifier = Modifier.clickable { onAction("【界面操作】$a") },
                                ) {
                                    Text(
                                        a, fontSize = 12.sp, color = accent, fontWeight = FontWeight.Medium,
                                        // 横向滚动行里 maxWidth = Infinity，标签必须自己收窄：
                                        // 否则超长标签会把 Text 固有宽度撑过 Compose Constraints 上限（16383px）崩掉
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                            .widthIn(max = 260.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.METRIC -> {
                    // 大数字（时钟 / 倒计时 / 汇率 / 天气 / 价格）
                    if (card.label.isNotBlank()) {
                        Text(card.label, fontSize = 11.5.sp, color = Ink3)
                        Spacer(Modifier.height(2.dp))
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            card.value.ifBlank { if (card.body.isNotBlank()) card.body else "—" },
                            fontSize = 28.sp, fontWeight = FontWeight.Bold, color = accent, lineHeight = 32.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        if (card.unit.isNotBlank()) {
                            Spacer(Modifier.width(5.dp))
                            Text(card.unit, fontSize = 13.sp, color = Ink3, modifier = Modifier.padding(bottom = 4.dp))
                        }
                    }
                    if (card.body.isNotBlank() && card.value.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(card.body, fontSize = 12.sp, color = Ink2, lineHeight = 18.sp)
                    }
                }

                com.seltran.data.UiCardParser.Kind.BUTTON_GROUP -> {
                    if (card.buttons.isEmpty()) {
                        Text(card.body.ifBlank { "（缺少按钮）" }, fontSize = 12.sp, color = Ink3)
                    } else Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        card.buttons.forEachIndexed { i, b ->
                            val primary = i == 0
                            Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = if (primary) accent else Paper3,
                                border = if (primary) null
                                else androidx.compose.foundation.BorderStroke(0.5.dp, Line),
                                modifier = Modifier.clickable { onAction(b.action.ifBlank { b.label }) },
                            ) {
                                Text(
                                    b.label, fontSize = 12.sp,
                                    color = if (primary) Color.White else Ink,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                                        .widthIn(max = 260.dp),
                                )
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.TABLE -> {
                    val cols = maxOf(card.headers.size, card.tableRows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                            .border(0.5.dp, Line, RoundedCornerShape(9.dp)),
                    ) {
                        if (card.headers.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().background(Paper2)) {
                                card.headers.forEach { h ->
                                    Text(
                                        h, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                                        modifier = Modifier.weight(1f).padding(horizontal = 7.dp, vertical = 6.dp),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                repeat(cols - card.headers.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        card.tableRows.forEachIndexed { ri, row ->
                            Row(Modifier.fillMaxWidth()) {
                                row.forEach { cell ->
                                    Text(
                                        cell, fontSize = 11.5.sp, color = Ink2,
                                        modifier = Modifier.weight(1f).padding(horizontal = 7.dp, vertical = 5.dp),
                                    )
                                }
                                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                            if (ri != card.tableRows.lastIndex) {
                                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Line))
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.PROGRESS -> {
                    val max = card.progressMax.takeIf { it > 0.0 } ?: 100.0
                    val frac = (card.progress / max).toFloat().coerceIn(0f, 1f)
                    val shown = card.value.ifBlank {
                        if (card.progress % 1.0 == 0.0) card.progress.toLong().toString()
                        else String.format("%.1f", card.progress)
                    }
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            if (card.label.isNotBlank()) {
                                Text(
                                    card.label, fontSize = 12.sp, color = Ink2,
                                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            } else Spacer(Modifier.weight(1f))
                            Text(
                                shown + card.unit + " / " +
                                    (if (max % 1.0 == 0.0) max.toLong().toString() else String.format("%.1f", max)),
                                fontSize = 11.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        Box(Modifier.fillMaxWidth().height(7.dp).background(Paper3, RoundedCornerShape(4.dp))) {
                            Box(
                                Modifier.fillMaxWidth(frac.coerceAtLeast(0.01f)).height(7.dp)
                                    .background(accent, RoundedCornerShape(4.dp)),
                            )
                        }
                    }
                }

                // 仪表盘：以前 gauge / ring / speedometer 被当成饼图，而它们没有 series → 整块空白。
                com.seltran.data.UiCardParser.Kind.GAUGE -> {
                    val max = card.progressMax.takeIf { it > 0.0 } ?: 100.0
                    val frac = (card.progress / max).toFloat().coerceIn(0f, 1f)
                    val shown = card.value.ifBlank {
                        if (card.progress % 1.0 == 0.0) card.progress.toLong().toString()
                        else String.format("%.1f", card.progress)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(78.dp)) {
                            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                                val w = 9f
                                val tl = androidx.compose.ui.geometry.Offset(w / 2, w / 2)
                                val sz = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
                                drawArc(
                                    Paper2, 135f, 270f, false,
                                    topLeft = tl, size = sz,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        w, cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                    ),
                                )
                                drawArc(
                                    accent, 135f, 270f * frac, false,
                                    topLeft = tl, size = sz,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        w, cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                    ),
                                )
                            }
                            Column(
                                Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    shown, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = accent,
                                    fontFamily = FontFamily.Monospace,
                                )
                                if (card.unit.isNotBlank()) Text(card.unit, fontSize = 9.5.sp, color = Ink3)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            if (card.label.isNotBlank()) {
                                Text(card.label, fontSize = 12.5.sp, color = Ink2, maxLines = 2)
                                Spacer(Modifier.height(2.dp))
                            }
                            Text(
                                "$shown / " + (if (max % 1.0 == 0.0) max.toLong().toString() else String.format("%.1f", max)),
                                fontSize = 11.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.HEATMAP -> {
                    val cells = card.gridRows.flatMap { it.cells }
                    if (cells.isEmpty()) {
                        Text(card.body.ifBlank { "（热力图没有 data 矩阵）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        val peak = cells.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
                        // labels 的语义有两种：等于列数 → 列名（周一…周日，画表头）；
                        // 等于行数 → 行名（画左侧）。以前一律当行名，7 个格子的一天只有 2 行时对不上。
                        val colLabels = card.items.takeIf { l -> card.gridRows.firstOrNull()?.cells?.size == l.size }
                        val rowLabels = card.items.takeIf { l -> card.gridRows.size == l.size && colLabels == null }
                        Column(Modifier.fillMaxWidth()) {
                            if (colLabels != null) {
                                Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                                    colLabels.forEach { lb ->
                                        Text(
                                            lb, fontSize = 9.sp, color = Ink4,
                                            modifier = Modifier.weight(1f).padding(horizontal = 1.5.dp),
                                            maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            overflow = TextOverflow.Clip,
                                        )
                                    }
                                }
                            }
                            card.gridRows.take(8).forEachIndexed { ri, row ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 1.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (rowLabels != null && ri < rowLabels.size) {
                                        Text(
                                            rowLabels[ri], fontSize = 9.5.sp, color = Ink3,
                                            modifier = Modifier.width(18.dp),
                                            maxLines = 1, overflow = TextOverflow.Clip,
                                        )
                                    }
                                    row.cells.forEach { v ->
                                        val a = (v / peak).toFloat().coerceIn(0.06f, 1f)
                                        Box(
                                            Modifier.weight(1f).padding(horizontal = 1.5.dp).height(16.dp)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(accent.copy(alpha = 0.10f + 0.78f * a)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.IMAGES -> {
                    val urls = card.items.filter { it.isNotBlank() }
                    if (urls.isEmpty()) {
                        Text(card.body.ifBlank { "（图组没有地址）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        if (card.label.isNotBlank()) {
                            Text(card.label, fontSize = 10.5.sp, color = Ink3)
                            Spacer(Modifier.height(5.dp))
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            urls.forEach { u -> UiCardThumb(u, u) }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.STEPS -> {
                    val steps = card.items.ifEmpty { card.itemsDetailed.map { it.title } }
                    if (steps.isEmpty()) {
                        Text(card.body.ifBlank { "（没有步骤）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        // current：以前写死「第 0 个高亮」，flow/steps 传了 current 也不认
                        val cur = card.value.toIntOrNull() ?: 0
                        Column(Modifier.fillMaxWidth()) {
                            steps.forEachIndexed { i, st ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                    val done = i <= cur
                                    Box(
                                        Modifier.size(19.dp).clip(CircleShape)
                                            .background(if (done) accent else Paper3),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "${i + 1}", fontSize = 10.sp,
                                            color = if (done) Color.White else Ink3,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            st, fontSize = 12.5.sp,
                                            color = if (done) Ink else Ink3, lineHeight = 19.sp,
                                            fontWeight = if (i == cur) FontWeight.Medium else FontWeight.Normal,
                                        )
                                        val d = card.itemsDetailed.getOrNull(i)?.desc.orEmpty()
                                        if (d.isNotBlank()) {
                                            Text(d, fontSize = 11.5.sp, color = Ink3, lineHeight = 17.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 标签页 / 折叠面板 / 分组列表 / 树：以前统一塌成「一串标题」，
                // 里面的正文和条目全丢。
                com.seltran.data.UiCardParser.Kind.SECTIONS -> UiSectionsBlock(card, accent)

                com.seltran.data.UiCardParser.Kind.KANBAN -> {
                    if (card.sections.isEmpty()) {
                        Text(card.body.ifBlank { "（看板没有 columns）" }, fontSize = 12.sp, color = Ink3)
                    } else Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        card.sections.forEach { col ->
                            Column(
                                Modifier.width(148.dp).clip(RoundedCornerShape(10.dp))
                                    .background(Paper3).padding(9.dp),
                            ) {
                                Text(
                                    col.title.ifBlank { "列" }, fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold, color = Ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                if (col.items.isEmpty()) {
                                    Text("（空）", fontSize = 11.sp, color = Ink4)
                                } else col.items.forEach { it0 ->
                                    Box(
                                        Modifier.fillMaxWidth().padding(bottom = 5.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(Paper2).padding(horizontal = 8.dp, vertical = 6.dp),
                                    ) {
                                        Text(it0.title, fontSize = 11.5.sp, color = Ink, lineHeight = 16.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // 交互控件：开关 / 滑块 / 计数 / 评分 / 分段 / 标签 / 搜索 / 秒表 / 表单 / 勾选
                com.seltran.data.UiCardParser.Kind.WIDGET -> UiWidgetBlock(card, accent, onAction)

                com.seltran.data.UiCardParser.Kind.QR -> {
                    // 离线不带二维码编码器：这里是「内容本体 + 明确说明」，
                    // 至少不是一张写着「图组没有地址」的空卡。
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .border(0.5.dp, Line, RoundedCornerShape(10.dp))
                            .background(Paper3).padding(12.dp),
                    ) {
                        Text(
                            card.value.ifBlank { "（没有内容）" },
                            fontSize = 12.sp, color = Ink, fontFamily = FontFamily.Monospace,
                            lineHeight = 18.sp, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("二维码 / 条码内容（本机离线不生成图形）", fontSize = 9.5.sp, color = Ink4)
                }

                com.seltran.data.UiCardParser.Kind.HTML -> {
                    if (card.html.isBlank()) {
                        Text(card.body.ifBlank { "（HTML 为空）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        VisualHtmlBody(html = card.html, accent = accent, modifier = Modifier.fillMaxWidth())
                    }
                }

                com.seltran.data.UiCardParser.Kind.MATH -> {
                    if (card.latex.isBlank()) {
                        Text(card.body.ifBlank { "（公式为空）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        val pretty = runCatching { MathUnicode.inline(card.latex) }.getOrDefault("")
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                pretty.ifBlank { card.latex },
                                fontSize = 16.sp, color = Ink, lineHeight = 24.sp,
                                fontFamily = if (pretty.isBlank()) FontFamily.Monospace else FontFamily.Serif,
                            )
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.COLORS -> {
                    val list = card.colors.filter { it.second.isNotBlank() }
                    if (list.isEmpty()) {
                        Text(card.body.ifBlank { "（没有颜色）" }, fontSize = 12.sp, color = Ink3)
                    } else Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        list.take(12).forEach { (nm, hex) ->
                            val c = runCatching { Color(android.graphics.Color.parseColor(hex)) }
                                .getOrNull() ?: Paper2
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(c)
                                        .border(0.5.dp, Line, RoundedCornerShape(9.dp)),
                                )
                                Spacer(Modifier.height(3.dp))
                                if (nm.isNotBlank()) Text(nm, fontSize = 9.5.sp, color = Ink2, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 88.dp))
                                Text(hex.uppercase(), fontSize = 9.sp, color = Ink4, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 88.dp))
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.CHART -> {
                    if (card.chartType == "pie" || card.chartType == "donut") {
                        val vals = card.series.map { it.value }.ifEmpty {
                            card.multiSeries.firstOrNull()?.second ?: emptyList()
                        }
                        if (vals.isEmpty()) {
                            Text(card.body.ifBlank { "（图表没有数据）" }, fontSize = 12.sp, color = Ink3)
                        } else {
                            val total = vals.sum().takeIf { it > 0.0 } ?: 1.0
                            val palette = listOf(
                                accent, Color(0xFF4F6BFF), Color(0xFF18B89A),
                                Color(0xFFFF9A4C), Color(0xFFFF5F6D),
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.foundation.Canvas(Modifier.size(96.dp)) {
                                    var start = -90f
                                    vals.forEachIndexed { i, v ->
                                        val sweep = (v / total * 360.0).toFloat()
                                        drawArc(
                                            color = palette[i % palette.size],
                                            startAngle = start, sweepAngle = sweep - 1.5f, useCenter = false,
                                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                                width = 16f,
                                                cap = androidx.compose.ui.graphics.StrokeCap.Butt,
                                            ),
                                            size = androidx.compose.ui.geometry.Size(size.width - 18f, size.height - 18f),
                                            topLeft = androidx.compose.ui.geometry.Offset(9f, 9f),
                                        )
                                        start += sweep
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    val labels = card.series.map { it.label }
                                    vals.forEachIndexed { i, v ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                Modifier.size(7.dp).clip(RoundedCornerShape(2.dp))
                                                    .background(palette[i % palette.size]),
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                labels.getOrNull(i) ?: "项${i + 1}",
                                                fontSize = 11.sp, color = Ink2, modifier = Modifier.weight(1f),
                                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (v % 1.0 == 0.0) v.toLong().toString() else String.format("%.1f", v),
                                                fontSize = 11.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (card.chartType == "line") {
                        // 折线 / 迷你趋势：单系列 list 也要能画（sparkline 以前 series 为空 → 空白）
                        val values = card.multiSeries.firstOrNull()?.second
                            ?: card.series.map { it.value }
                        if (values.isEmpty()) {
                            Text(card.body.ifBlank { "（图表没有数据）" }, fontSize = 12.sp, color = Ink3)
                        } else {
                            val maxV = (values.maxOrNull() ?: 1.0).takeIf { it > 0.0 } ?: 1.0
                            val minV = values.minOrNull() ?: 0.0
                            val span = (maxV - minV).takeIf { it > 0.0 } ?: 1.0
                            androidx.compose.foundation.Canvas(
                                Modifier.fillMaxWidth().height(96.dp).padding(top = 4.dp),
                            ) {
                                drawLine(
                                    Ink.copy(alpha = 0.12f),
                                    androidx.compose.ui.geometry.Offset(0f, size.height),
                                    androidx.compose.ui.geometry.Offset(size.width, size.height),
                                    1f,
                                )
                                val n = values.size
                                var prev: androidx.compose.ui.geometry.Offset? = null
                                values.forEachIndexed { i, v ->
                                    val x = if (n == 1) size.width / 2 else size.width * i / (n - 1)
                                    val y = size.height - ((v - minV) / span * (size.height - 10f)).toFloat() - 5f
                                    val pt = androidx.compose.ui.geometry.Offset(x, y)
                                    prev?.let { drawLine(accent, it, pt, 2.4f) }
                                    if (n <= 24) drawCircle(accent, 2.3f, pt)
                                    prev = pt
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            card.series.takeIf { it.isNotEmpty() }?.let { ss ->
                                Row(Modifier.fillMaxWidth()) {
                                    ss.forEach { p ->
                                        Text(
                                            p.label, fontSize = 9.5.sp, color = Ink4,
                                            modifier = Modifier.weight(1f), maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    } else if (card.series.isEmpty()) {
                        Text(card.body.ifBlank { "（图表没有数据：series 为空）" }, fontSize = 12.sp, color = Ink3)
                    } else {
                        val maxV = card.series.maxOf { it.value }.takeIf { it > 0.0 } ?: 1.0
                        card.series.take(14).forEach { it ->
                            Column(Modifier.padding(vertical = 3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        it.label, fontSize = 11.sp, color = Ink2,
                                        modifier = Modifier.weight(1f), maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (it.value == it.value.toLong().toDouble()) it.value.toLong().toString()
                                        else String.format("%.1f", it.value),
                                        fontSize = 11.sp, color = Ink3, fontWeight = FontWeight.Medium,
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    Modifier.fillMaxWidth().height(8.dp)
                                        .background(Paper3, RoundedCornerShape(4.dp)),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth((it.value / maxV).toFloat().coerceIn(0.02f, 1f))
                                            .height(8.dp).background(accent, RoundedCornerShape(4.dp)),
                                    )
                                }
                            }
                        }
                    }
                }

                com.seltran.data.UiCardParser.Kind.SKELETON -> {
                    repeat(card.rows.coerceIn(1, 12)) { i ->
                        val frac = listOf(1f, 0.72f, 0.88f, 0.6f)[i % 4]
                        Box(
                            Modifier.fillMaxWidth(frac).height(11.dp).padding(vertical = 2.dp)
                                .background(Paper3, RoundedCornerShape(6.dp)),
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }

                // 通用兜底卡：名册里认得出、但没有原生长相的组件（gantt / sankey / ranking …）。
                // 原则是「有什么画什么」：表格、柱图、条目、键值、按钮，全都能出；
                // 末尾一行小字说明它被降级了，方便用户和模型都知道真实类型是什么。
                com.seltran.data.UiCardParser.Kind.GENERIC -> {
                    Column(Modifier.fillMaxWidth()) {
                        if (card.body.isNotBlank()) {
                            Text(card.body, fontSize = 12.5.sp, color = Ink2, lineHeight = 19.sp)
                            Spacer(Modifier.height(6.dp))
                        }
                        if (card.value.isNotBlank()) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(card.value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                                if (card.unit.isNotBlank()) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(card.unit, fontSize = 11.5.sp, color = Ink3)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        if (card.headers.isNotEmpty() && card.tableRows.isNotEmpty()) {
                            val cols = card.tableRows.maxOfOrNull { it.size } ?: 0
                            Column(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().background(Paper2, RoundedCornerShape(6.dp))) {
                                    card.headers.take(maxOf(cols, 1)).forEach { h ->
                                        Text(
                                            h, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Ink2,
                                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 5.dp),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                card.tableRows.forEachIndexed { ri, row ->
                                    Row(Modifier.fillMaxWidth()) {
                                        row.take(maxOf(cols, 1)).forEach { cell ->
                                            Text(
                                                cell, fontSize = 11.5.sp, color = Ink,
                                                modifier = Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 5.dp),
                                            )
                                        }
                                    }
                                    if (ri != card.tableRows.lastIndex) {
                                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Line))
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        if (card.series.isNotEmpty()) {
                            val maxV = card.series.maxOf { it.value }.takeIf { it > 0.0 } ?: 1.0
                            Column(Modifier.fillMaxWidth()) {
                                card.series.take(8).forEach { p ->
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            p.label.ifBlank { "-" }, fontSize = 11.sp, color = Ink3,
                                            modifier = Modifier.width(64.dp), maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Box(
                                            Modifier.weight(1f).height(7.dp)
                                                .background(Paper3, RoundedCornerShape(4.dp)),
                                        ) {
                                            Box(
                                                Modifier.fillMaxWidth((p.value / maxV).toFloat().coerceIn(0.01f, 1f))
                                                    .height(7.dp).background(accent, RoundedCornerShape(4.dp)),
                                            )
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (p.value == p.value.toLong().toDouble()) p.value.toLong().toString()
                                            else String.format("%.2f", p.value),
                                            fontSize = 10.5.sp, color = Ink2,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        if (card.itemsDetailed.isNotEmpty()) {
                            card.itemsDetailed.take(10).forEach { it0 ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Text("·", fontSize = 12.sp, color = Ink4)
                                    Spacer(Modifier.width(6.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(it0.title, fontSize = 12.sp, color = Ink, lineHeight = 18.sp)
                                        if (it0.desc.isNotBlank()) {
                                            Text(it0.desc, fontSize = 11.sp, color = Ink3, lineHeight = 16.sp)
                                        }
                                    }
                                    if (it0.value.isNotBlank()) {
                                        Text(it0.value, fontSize = 11.5.sp, color = accent, fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        } else if (card.items.isNotEmpty()) {
                            card.items.take(12).forEach { it0 ->
                                Row(Modifier.padding(vertical = 2.dp)) {
                                    Text("·", fontSize = 12.sp, color = Ink4)
                                    Spacer(Modifier.width(6.dp))
                                    Text(it0, fontSize = 12.sp, color = Ink, lineHeight = 18.sp)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        if (card.kv.isNotEmpty()) {
                            card.kv.entries.take(12).forEach { (k, v) ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Text(k, fontSize = 11.5.sp, color = Ink3, modifier = Modifier.width(88.dp))
                                    Text(v, fontSize = 11.5.sp, color = Ink, modifier = Modifier.weight(1f))
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        if (card.buttons.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                                card.buttons.take(4).forEachIndexed { i, b ->
                                    val primary = i == 0
                                    Box(
                                        Modifier.padding(end = 6.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .then(
                                                if (primary) Modifier.background(Accent)
                                                else Modifier.background(Paper3)
                                                    .border(0.5.dp, Line, RoundedCornerShape(9.dp)),
                                            )
                                            .clickable { onAction(b.action.ifBlank { b.label }) }
                                            .padding(horizontal = 11.dp, vertical = 7.dp),
                                    ) {
                                        Text(
                                            b.label, fontSize = 12.sp,
                                            color = if (primary) Color.White else Ink, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 240.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        if (card.genericType.isNotBlank()) {
                            Text("组件 " + card.genericType + " · 按通用卡呈现", fontSize = 10.sp, color = Ink4)
                        }
                    }
                }

                else -> if (card.body.isNotBlank()) Text(card.body, fontSize = 13.sp, color = Ink)
            }
        }
    }
}

/**
 * 这张卡是不是「一个字段都没给」。
 *
 * 只判渲染会用到的字段：模型写了 `{\"type\":\"palette\"}` 而没给 colors 时，
 * 以前会画出一个 0 内容的卡壳（玻璃底 + 圆角），看着像渲染失败。
 */
private fun uiCardIsBlank(card: com.seltran.data.UiCardParser.Card): Boolean {
    // 这几种本身就是「有形体、可以没有数据」的：骨架条、0% 的进度、空仪表盘
    if (card.kind == com.seltran.data.UiCardParser.Kind.SKELETON ||
        card.kind == com.seltran.data.UiCardParser.Kind.PROGRESS ||
        card.kind == com.seltran.data.UiCardParser.Kind.GAUGE
    ) return false
    return card.body.isBlank() && card.label.isBlank() && card.value.isBlank() &&
        card.html.isBlank() && card.latex.isBlank() && card.widget.isBlank() &&
        card.widgetPlaceholder.isBlank() && card.genericType.isBlank() &&
        card.items.isEmpty() && card.itemsDetailed.isEmpty() && card.kv.isEmpty() &&
        card.buttons.isEmpty() && card.actions.isEmpty() && card.series.isEmpty() &&
        card.sections.isEmpty() && card.colors.isEmpty() && card.gridRows.isEmpty() &&
        card.widgetOptions.isEmpty() && card.headers.isEmpty() && card.tableRows.isEmpty()
}

/** 横排小片：分段控件 / 标签 / 标签云共用。 */
@Composable
private fun UiChipsRow(
    options: List<String>,
    accent: Color,
    selected: List<String> = emptyList(),
    onPick: ((String) -> Unit)? = null,
) {
    if (options.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { o ->
            val on = selected.contains(o)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (on) accent.copy(alpha = 0.15f) else Paper3,
                border = androidx.compose.foundation.BorderStroke(
                    0.5.dp, if (on) accent.copy(alpha = 0.45f) else Line,
                ),
                modifier = if (onPick != null) Modifier.clickable { onPick(o) } else Modifier,
            ) {
                Text(
                    o, fontSize = 12.sp, color = if (on) accent else Ink2,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        .widthIn(max = 220.dp),
                )
            }
        }
    }
}

/** 分区卡：标签页（tabs）/ 折叠面板（accordion/expandable）/ 分组或树（grid）。 */
@Composable
private fun UiSectionsBlock(card: com.seltran.data.UiCardParser.Card, accent: Color) {
    val secs = card.sections
    if (secs.isEmpty()) {
        Text(card.body.ifBlank { "（没有分区内容）" }, fontSize = 12.sp, color = Ink3)
        return
    }
    when (card.mode) {
        "tabs" -> {
            val titles = secs.mapIndexed { i, s -> s.title.ifBlank { "标签 ${i + 1}" } }
            var sel by remember(card.raw) { mutableStateOf(0) }
            UiChipsRow(
                options = titles,
                accent = accent,
                selected = listOf(titles.getOrNull(sel).orEmpty()),
                onPick = { lb -> val i = titles.indexOf(lb); if (i >= 0) sel = i },
            )
            Spacer(Modifier.height(8.dp))
            val s = secs.getOrNull(sel)
            if (s != null) {
                if (s.content.isNotBlank()) {
                    Text(s.content, fontSize = 12.5.sp, color = Ink, lineHeight = 19.sp)
                }
                if (s.items.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    s.items.forEach { it0 ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text("·", fontSize = 12.sp, color = Ink4)
                            Spacer(Modifier.width(6.dp))
                            Text(it0.title, fontSize = 12.sp, color = Ink, lineHeight = 18.sp)
                        }
                    }
                }
                if (s.content.isBlank() && s.items.isEmpty()) {
                    Text("（这个标签页没有内容）", fontSize = 12.sp, color = Ink3)
                }
            }
        }
        "accordion" -> {
            var open by remember(card.raw) { mutableStateOf(0) }
            secs.forEachIndexed { i, s ->
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (open == i) "▾" else "▸",
                        fontSize = 11.sp, color = accent, modifier = Modifier.width(14.dp),
                    )
                    Text(
                        s.title.ifBlank { "第 ${i + 1} 项" }, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium, color = Ink, modifier = Modifier.weight(1f),
                    )
                }
                if (open == i) {
                    if (s.content.isNotBlank()) {
                        Text(
                            s.content, fontSize = 12.sp, color = Ink2, lineHeight = 18.sp,
                            modifier = Modifier.padding(start = 14.dp, bottom = 6.dp),
                        )
                    }
                    s.items.forEach { it0 ->
                        Text(
                            "· " + it0.title, fontSize = 12.sp, color = Ink2,
                            modifier = Modifier.padding(start = 14.dp, bottom = 3.dp),
                        )
                    }
                }
                if (i != secs.lastIndex) Box(Modifier.fillMaxWidth().height(0.5.dp).background(Line))
            }
        }
        else -> {
            secs.forEach { s ->
                if (s.title.isNotBlank()) {
                    Text(s.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Ink2)
                    Spacer(Modifier.height(3.dp))
                }
                if (s.content.isNotBlank()) {
                    Text(s.content, fontSize = 12.sp, color = Ink2, lineHeight = 18.sp)
                }
                s.items.forEach { it0 ->
                    Row(Modifier.padding(vertical = 1.5.dp)) {
                        Text("·", fontSize = 12.sp, color = Ink4)
                        Spacer(Modifier.width(6.dp))
                        Text(it0.title, fontSize = 12.sp, color = Ink, lineHeight = 18.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/**
 * 交互控件块：开关 / 滑块 / 计数 / 评分 / 分段 / 标签 / 搜索 / 秒表 / 表单 / 勾选。
 *
 * 这些都是「用户会在卡片上直接操作」的组件，以前全部落进通用卡 → 只剩一个标题，
 * 用户看到的就是「组件名 + 空卡」。现在每一种都有实体形态：
 *  · 状态是**本地**的（remember），点一下就变，不必等模型回包；
 *  · 只有带 command / 明确动作的才回传一条「【界面操作】…」；
 *  · 数值类给 ± 和刻度，拖动留给后续（不在卡片里塞手势冲突的 swipe）。
 */
@Composable
private fun UiWidgetBlock(
    card: com.seltran.data.UiCardParser.Card,
    accent: Color,
    onAction: (String) -> Unit,
) {
    val label = card.label.ifBlank { card.title }
    when (card.widget) {
        "toggle" -> {
            var on by remember(card.raw) { mutableStateOf(card.widgetOn) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label.ifBlank { "开关" }, fontSize = 12.5.sp, color = Ink,
                    modifier = Modifier.weight(1f), maxLines = 2,
                )
                Box(
                    Modifier.width(42.dp).height(24.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (on) accent else Paper2)
                        .clickable {
                            on = !on
                            if (card.widgetValue.isNotBlank()) {
                                onAction("【界面操作】$label = " + if (on) "开" else "关")
                            }
                        },
                ) {
                    Box(
                        Modifier.align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                            .padding(horizontal = 3.dp).size(18.dp).clip(CircleShape).background(Color.White),
                    )
                }
            }
        }

        "slider" -> {
            var v by remember(card.raw) {
                mutableStateOf(card.widgetValue.toDoubleOrNull() ?: card.widgetMin)
            }
            val span = (card.widgetMax - card.widgetMin).takeIf { it > 0.0 } ?: 1.0
            val frac = ((v - card.widgetMin) / span).toFloat().coerceIn(0f, 1f)
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label, fontSize = 12.5.sp, color = Ink,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        fmtNum(v) + card.unit, fontSize = 12.sp, color = accent,
                        fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "−", fontSize = 15.sp, color = Ink2, modifier = Modifier
                            .clickable { v = (v - card.widgetStep).coerceAtLeast(card.widgetMin) }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                    Box(Modifier.weight(1f).height(7.dp).background(Paper3, RoundedCornerShape(4.dp))) {
                        Box(
                            Modifier.fillMaxWidth(frac.coerceAtLeast(0.01f)).height(7.dp)
                                .background(accent, RoundedCornerShape(4.dp)),
                        )
                    }
                    Text(
                        "＋", fontSize = 15.sp, color = Ink2, modifier = Modifier
                            .clickable {
                                v = (v + card.widgetStep).coerceAtMost(card.widgetMax)
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }

        "counter" -> {
            var v by remember(card.raw) {
                mutableStateOf(card.widgetValue.toDoubleOrNull() ?: card.widgetMin)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label.ifBlank { "数量" }, fontSize = 12.5.sp, color = Ink,
                    modifier = Modifier.weight(1f), maxLines = 2,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Paper2)
                            .clickable { v = (v - card.widgetStep).coerceAtLeast(card.widgetMin) },
                        contentAlignment = Alignment.Center,
                    ) { Text("−", fontSize = 14.sp, color = Ink2) }
                    Text(
                        fmtNum(v), fontSize = 14.sp, color = Ink, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.width(46.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Box(
                        Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Paper2)
                            .clickable { v = (v + card.widgetStep).coerceAtMost(card.widgetMax) },
                        contentAlignment = Alignment.Center,
                    ) { Text("＋", fontSize = 14.sp, color = Ink2) }
                }
            }
        }

        "rating" -> {
            var v by remember(card.raw) { mutableStateOf(card.widgetValue.toIntOrNull() ?: 0) }
            val n = card.widgetMax.toInt().coerceIn(1, 10)
            Column(Modifier.fillMaxWidth()) {
                if (label.isNotBlank()) {
                    Text(label, fontSize = 12.5.sp, color = Ink, maxLines = 2)
                    Spacer(Modifier.height(4.dp))
                }
                Row {
                    (1..n).forEach { i ->
                        Text(
                            if (i <= v) "★" else "☆", fontSize = 20.sp,
                            color = if (i <= v) accent else Ink4,
                            modifier = Modifier.clickable { v = i }.padding(end = 2.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "$v / $n", fontSize = 11.sp, color = Ink3,
                        fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }

        "segmented" -> {
            val opts = card.widgetOptions
            var sel by remember(card.raw) { mutableStateOf(card.widgetSelected.firstOrNull().orEmpty()) }
            Column(Modifier.fillMaxWidth()) {
                if (label.isNotBlank()) {
                    Text(label, fontSize = 11.5.sp, color = Ink3)
                    Spacer(Modifier.height(5.dp))
                }
                if (opts.isEmpty()) {
                    Text("（没有可选项）", fontSize = 12.sp, color = Ink3)
                } else UiChipsRow(options = opts, accent = accent, selected = listOf(sel), onPick = { sel = it })
                if (sel.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text("已选：$sel", fontSize = 10.5.sp, color = Ink4)
                }
            }
        }

        "chips" -> {
            val opts = card.widgetOptions
            var sel by remember(card.raw) { mutableStateOf(card.widgetSelected.toSet()) }
            Column(Modifier.fillMaxWidth()) {
                if (label.isNotBlank()) {
                    Text(label, fontSize = 11.5.sp, color = Ink3)
                    Spacer(Modifier.height(5.dp))
                }
                if (opts.isEmpty()) {
                    Text("（没有标签）", fontSize = 12.sp, color = Ink3)
                } else UiChipsRow(
                    options = opts, accent = accent, selected = sel.toList(),
                    onPick = { o -> sel = if (sel.contains(o)) sel - o else sel + o },
                )
                if (sel.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("已选：" + sel.joinToString("、"), fontSize = 10.5.sp, color = Ink4)
                }
            }
        }

        "search" -> {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(Paper3)
                    .border(0.5.dp, Line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("⌕", fontSize = 14.sp, color = Ink3)
                Spacer(Modifier.width(7.dp))
                Text(
                    card.widgetPlaceholder.ifBlank { "搜索…" },
                    fontSize = 12.5.sp, color = Ink4, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        "stopwatch" -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (label.isNotBlank()) Text(label, fontSize = 11.5.sp, color = Ink3)
                    Text(
                        card.widgetValue.ifBlank { "00:00" }, fontSize = 24.sp,
                        fontWeight = FontWeight.Bold, color = accent, fontFamily = FontFamily.Monospace,
                    )
                }
                val running = card.mode.contains("run") || card.mode.contains("play") ||
                    card.mode.contains("active")
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) { Text(if (running) "❚❚" else "▶", fontSize = 12.sp, color = accent) }
            }
        }

        "form" -> {
            if (card.itemsDetailed.isEmpty()) {
                Text(card.body.ifBlank { "（表单没有字段）" }, fontSize = 12.sp, color = Ink3)
            } else Column(Modifier.fillMaxWidth()) {
                card.itemsDetailed.forEachIndexed { i, f ->
                    Text(f.title.ifBlank { "字段 ${i + 1}" }, fontSize = 11.sp, color = Ink3)
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Paper3)
                            .border(0.5.dp, Line, RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                    ) {
                        Text(
                            card.fieldPlaceholders.getOrNull(i).orEmpty().ifBlank { f.desc }.ifBlank { "输入…" },
                            fontSize = 12.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                }
            }
        }

        "checklist" -> {
            val titles = card.itemsDetailed.map { it.title }.ifEmpty { card.items }
            var flags by remember(card.raw) {
                mutableStateOf(
                    List(titles.size) { i -> card.doneFlags.getOrNull(i) ?: false },
                )
            }
            Column(Modifier.fillMaxWidth()) {
                titles.forEachIndexed { i, t ->
                    val done = flags.getOrNull(i) == true
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            flags = flags.toMutableList().also { it[i] = !done }
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(17.dp).clip(RoundedCornerShape(5.dp))
                                .background(if (done) accent else Paper3)
                                .border(0.5.dp, if (done) accent else Line, RoundedCornerShape(5.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (done) Text("✓", fontSize = 10.sp, color = Color.White)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            t, fontSize = 12.5.sp, color = if (done) Ink4 else Ink,
                            lineHeight = 18.sp, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        else -> if (card.body.isNotBlank()) Text(card.body, fontSize = 13.sp, color = Ink)
    }
}

/** 数值显示：整数不带小数点，其余保留一位 / 两位。 */
private fun fmtNum(d: Double): String =
    when {
        d == d.toLong().toDouble() -> d.toLong().toString()
        d * 10 == (d * 10).toLong().toDouble() -> String.format("%.1f", d)
        else -> String.format("%.2f", d)
    }

/**
 * 图组缩略图：网络图走 BitmapFactory 解码（无 coil 依赖），失败回落文字。
 *
 * [label] 是条目自己的文字。名册里 `gallery` / `carousel` 常常给的是标题（「图一」「第二张」）
 * 而不是 URL —— 以前一律按 URL 处理，结果整排都是「加载失败」，看着像功能坏了。
 * 现在非 http/data/base64 的条目直接画成文字瓦片。
 */
@Composable
private fun UiCardThumb(url: String, label: String = "") {
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    val isUrl = url.startsWith("http", true) || url.startsWith("data:", true) ||
        url.startsWith("file:", true) || url.startsWith("content:", true)
    androidx.compose.runtime.LaunchedEffect(url) {
        failed = false
        if (!isUrl) {
            failed = true
            return@LaunchedEffect
        }
        runCatching {
            bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 6000; conn.readTimeout = 12000
                conn.setRequestProperty("User-Agent", SeltranUa.value)
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (opts.outWidth / sample > 720) sample *= 2
                android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }
        }.onFailure { failed = true }
    }
    val b = bmp
    when {
        b != null -> Image(
            b.asImageBitmap(), "图组图片",
            Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        failed -> Box(
            Modifier.size(112.dp).background(Paper3, RoundedCornerShape(10.dp)).padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label.ifBlank { "图片" }.take(24),
                fontSize = 11.sp, color = Ink3, lineHeight = 15.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        else -> Box(
            Modifier.size(112.dp).background(Paper3, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("加载中…", fontSize = 10.sp, color = Ink4) }
    }
}

/* ==================== 「已停止生成」状态组件 ==================== */

/** 老记录里那句占位文案；新记录改用 [Message.stopped]，此处只作兼容识别。 */
private const val STOP_SENTINEL = "（已停止生成）"

/**
 * 本轮被用户中止的状态条。
 *
 * 旧版就是正文里一行 `（已停止生成）`：全角括号让它读起来像模型吐出来的字，
 * 既不是正文也不是按钮，用户看到的只是"被打断后没人管的一行灰字"。
 *
 * 现在做成一条状态条，而不是文本：
 *   · 左侧 2.5dp 强调竖线（Accent 45%，本主题 Accent 就是墨色 → 一条深灰竖线）——
 *     满色会像报错，全灰又会被当成正文；
 *   · 方形停止图标：与输入框那个「停止」按钮同一符号，语义直接对上；
 *   · 主文案「已停止生成」+ 一句灰副文案解释后果（有没有产出内容分两种说法）。
 * 高度约 34dp，比正文轻，但明显是一个"状态"而不是一段话。
 */
@Composable
private fun StoppedNotice(hasBody: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth()
            .widthIn(max = 560.dp)
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(10.dp))
            .background(Paper2)
            // Line2 在本主题里是全透明（留给需要"只占位不出线"的地方），
            // 这里要的是一条真能看见的发丝线 → 用 Line（8% 黑）。
            .border(0.4.dp, Line, RoundedCornerShape(10.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(2.5.dp).fillMaxHeight().background(Accent.copy(alpha = 0.45f)))
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Stop, null,
                Modifier.size(13.dp), tint = Ink3,
            )
            Spacer(Modifier.width(7.dp))
            Text("已停止生成", fontSize = 12.5.sp, color = Ink2, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(7.dp))
            Text(
                if (hasBody) "内容可能不完整" else "没有产出内容，可重新生成",
                fontSize = 11.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
