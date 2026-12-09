package com.seltran.ui.components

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.data.VisualFences
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.core.SeltranUa

// ════════════════════════════════════════════════════════════════════
// 可视化弹窗：可操作的表单浮层（要一组结构化结果）
// ════════════════════════════════════════════════════════════════════

/**
 * 可视化弹窗宿主。
 * 语义是「把一张表单摆到用户面前」：可能有正文、富卡体、配图、若干输入框，底部一排按钮。
 * 用户填完点按钮 → 关闭 → 把**按钮值 + 所有输入框的值**作为一条用户消息回给 AI。
 * 视觉与交互按本项目重做：不是 Material AlertDialog，而是同一块纸面（圆角 18、细描边、
 * 顶栏 emoji/竖条 + 标题 + 副标题、正文可滚、底排按钮主深底白字 / 次描边 / danger 红字）。
 */
@Composable
fun VisualPopupHost(
    popup: VisualFences.VisualPopup,
    onDismiss: () -> Unit,
    onSubmit: (label: String, value: String, inputs: Map<String, String>) -> Unit,
) {
    val accent = VisualFences.parseColor(popup.accent)?.let { Color(it) } ?: AccentInk
    // 输入框是全弹窗共享的一份状态：按钮点击时一次性带走
    val values = remember(popup.key) {
        mutableStateMapOf<String, String>().apply {
            popup.inputs.forEach { put(it.id, it.defaultValue) }
        }
    }
    var error by remember(popup.key) { mutableStateOf("") }

    // 超时：到点自动关（等于用户没表态，不回传任何东西）。
    // 以前协议里的 timeout 被完全忽略，模型写 timeout=30 也永远挂着。
    var left by remember(popup.key) { mutableStateOf(popup.timeoutSec) }
    if (popup.timeoutSec > 0) {
        androidx.compose.runtime.LaunchedEffect(popup.key) {
            while (left > 0) {
                kotlinx.coroutines.delay(1000)
                left -= 1
            }
            onDismiss()
        }
    }

    val maxW = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    val widthMod = popup.widthDp?.let { w -> Modifier.width(minOf(w.dp, maxW - 24.dp)) }
        ?: Modifier.fillMaxWidth()
    val bodyMaxH = popup.heightDp?.dp ?: 460.dp

    Dialog(
        onDismissRequest = { if (popup.dismissible) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = popup.dismissible,
        ),
    ) {
        Box(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                widthMod
                    .clip(RoundedCornerShape(18.dp))
                    .background(Paper3)
                    .border(0.5.dp, Line, RoundedCornerShape(18.dp)),
            ) {
                // 顶栏
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val icon = popup.emoji.ifBlank { popup.icon }
                    if (icon.isNotBlank()) {
                        Text(icon, fontSize = 17.sp)
                        Spacer(Modifier.width(9.dp))
                    } else {
                        Box(Modifier.width(3.dp).height(15.dp).background(accent, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(9.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            popup.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if (popup.subtitle.isNotBlank()) {
                            Text(
                                popup.subtitle, fontSize = 11.sp, color = Ink3,
                                modifier = Modifier.padding(top = 2.dp),
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (popup.timeoutSec > 0) {
                        Text("${left}s", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(end = 4.dp))
                    }
                    if (popup.dismissible) {
                        Box(Modifier.clickable { onDismiss() }.padding(horizontal = 6.dp, vertical = 2.dp)) {
                            Text("关闭", fontSize = 11.sp, color = Ink4)
                        }
                    }
                }

                // 标签 / 进度条（协议里的 tags、progress：以前解析都没读，等于丢字段）
                if (popup.tags.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        popup.tags.forEach { t ->
                            Box(
                                Modifier.clip(RoundedCornerShape(7.dp))
                                    .background(Ink.copy(alpha = 0.05f))
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                            ) { Text(t, fontSize = 10.5.sp, color = Ink3, maxLines = 1) }
                        }
                    }
                }
                popup.progress?.let { p ->
                    Box(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                            .height(4.dp).clip(RoundedCornerShape(2.dp))
                            .background(Ink.copy(alpha = 0.08f)),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).height(4.dp)
                                .clip(RoundedCornerShape(2.dp)).background(accent),
                        )
                    }
                }

                // 正文 + 配图 + 输入框，整块可滚
                Column(
                    Modifier.fillMaxWidth().heightIn(max = bodyMaxH).verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    if (popup.imageUrl.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        PopupImage(popup.imageUrl)
                        Spacer(Modifier.height(10.dp))
                    }
                    if (popup.body.isNotBlank()) {
                        // 正文按 Markdown 排：模型写 **加粗**、- 列表、`代码` 时不该显示成一堆符号
                        SelectionContainer {
                            MarkdownText(popup.body, Modifier.fillMaxWidth().padding(bottom = 4.dp))
                        }
                    }
                    if (popup.html.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        VisualHtmlBody(popup.html, accent = accent, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                    }
                    popup.inputs.forEach { field ->
                        PopupInputField(
                            field = field,
                            value = values[field.id].orEmpty(),
                            onValueChange = { values[field.id] = it },
                        )
                    }
                    if (error.isNotBlank()) {
                        Text(
                            error, fontSize = 11.5.sp, color = com.seltran.ui.theme.Err,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }

                // 按钮排：1 个整行、2 个并排、3 个以上竖排整行（手机宽度下横排一定挤爆）
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 14.dp)) {
                    fun submit(b: VisualFences.VisualPopup.Btn) {
                        // 必填校验：缺项时不关窗，指出来让用户补
                        val missing = popup.inputs.firstOrNull {
                            it.required && values[it.id].orEmpty().isBlank()
                        }
                        if (missing != null) {
                            error = "「${missing.label}」必填"
                        } else {
                            onSubmit(b.label, b.value, values.toMap())
                        }
                    }
                    val btnMod = if (popup.buttons.size == 1) Modifier.fillMaxWidth()
                    else Modifier.fillMaxWidth()
                    if (popup.buttons.size <= 2) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            popup.buttons.forEach { b ->
                                PopupButtonBox(b, btnMod.weight(1f)) { submit(b) }
                            }
                        }
                    } else {
                        popup.buttons.forEachIndexed { i, b ->
                            PopupButtonBox(
                                b,
                                Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 8.dp),
                            ) { submit(b) }
                        }
                    }
                }
            }
        }
    }
}

/** 弹窗按钮的实体：主/危险/成功实底，其余描边。 */
@Composable
private fun PopupButtonBox(
    b: VisualFences.VisualPopup.Btn,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val style = b.style.lowercase()
    val solid = style == "primary" || style == "danger" || style == "success"
    val bg = when (style) {
        "primary" -> Accent
        "danger" -> com.seltran.ui.theme.Err
        "success" -> Ok
        else -> Paper3
    }
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (solid) Modifier.background(bg)
                else Modifier.background(Paper3)
                    .border(0.5.dp, Ink.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            b.label, fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = if (solid) Color.White else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PopupInputField(
    field: VisualFences.VisualPopup.Input,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val multiline = field.type == "multiline"
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, fontSize = 11.5.sp, color = Ink3)
            if (field.required) {
                Text(" *", fontSize = 11.5.sp, color = com.seltran.ui.theme.Err)
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(Paper2)
                .border(0.5.dp, Ink.copy(alpha = 0.10f), RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            if (value.isEmpty() && field.placeholder.isNotBlank()) {
                Text(field.placeholder, fontSize = 13.sp, color = Ink4)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = TextStyle(fontSize = 13.sp, color = Ink),
                cursorBrush = SolidColor(Accent),
                singleLine = !multiline,
                minLines = if (multiline) 2 else 1,
                maxLines = if (multiline) 6 else 1,
                visualTransformation =
                    if (field.type == "password") PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = when (field.type) {
                        "number" -> KeyboardType.Number
                        "password" -> KeyboardType.Password
                        "email" -> KeyboardType.Email
                        "uri", "url" -> KeyboardType.Uri
                        else -> KeyboardType.Text
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 弹窗内配图：只在 http(s) 下异步解码（限宽采样），失败写一行说明 —— 不空白、不崩、不卡主线程。 */
@Composable
private fun PopupImage(url: String) {
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(url) {
        failed = false
        if (!url.startsWith("http", true)) {
            failed = true
            return@LaunchedEffect
        }
        runCatching {
            bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 12000
                conn.setRequestProperty("User-Agent", SeltranUa.value)
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1080) sample *= 2
                android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }
        }.onFailure { failed = true }
    }
    val b = bmp
    when {
        b != null -> androidx.compose.foundation.Image(
            bitmap = b.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(10.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        failed -> Text("图片无法加载", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(vertical = 6.dp))
        else -> Box(
            Modifier.fillMaxWidth().height(120.dp).background(Paper2, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("图片加载中…", fontSize = 11.sp, color = Ink4) }
    }
}

/**
 * 气泡里的**入口卡**：弹窗/询问被自动弹过一次之后，正文还留一张能再打开的卡。
 * 为什么要有它：弹窗是一次性浮层，用户关掉就再也找不回来（滚动出去、退出重进都算）。
 * 入口卡把「这条消息绑着一个弹窗/一个问题」这件事留在正文里，随时点开重看/重答。
 */
@Composable
fun VisualEntryCard(
    title: String,
    subtitle: String,
    emoji: String,
    tag: String,
    onClick: () -> Unit,
    tags: List<String> = emptyList(),
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Paper3)
            .border(0.5.dp, Line, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (emoji.isNotBlank()) {
            Text(emoji, fontSize = 15.sp)
        } else {
            Box(Modifier.width(3.dp).height(14.dp).background(AccentInk, RoundedCornerShape(2.dp)))
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle, fontSize = 11.sp, color = Ink3,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            if (tags.isNotEmpty()) {
                Text(
                    tags.joinToString(" · "), fontSize = 10.sp, color = Ink4,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text("$tag · 打开", fontSize = 11.sp, color = Ink4)
    }
}

/**
 * 弹窗 / 询问「只自动弹一次」的记账本。
 * 为什么是进程级单例而不是 Composable 里的 remember：气泡在 LazyColumn 里会被回收重建，
 * `remember` 会跟着丢 → 一滚动就重新弹（用户最烦的那种）。这里按「消息 id + 内容 key」
 * 记一次，同一进程内不再重复弹；进程重启后旧消息会再弹一次，但这比"滚一下就糊脸"好得多。
 */
object VisualPopupGate {
    private val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** 第一次见到返回 true（该弹），之后返回 false。 */
    fun claim(id: String): Boolean = seen.add(id)
}

/**
 * 弹窗结果 → 回传给 AI 的一句话（按钮 + 各输入框的值一次性带走）。
 *
 * [labels] 是「输入框 id → 显示名」：以前直接把 id 拼进去，模型看到的是 `f1=张三 f2=138…`，
 * 还得回头猜哪个是姓名字段。现在按用户看到的标题回传。
 */
fun visualPopupReply(
    label: String,
    value: String,
    inputs: Map<String, String>,
    labels: Map<String, String> = emptyMap(),
): String {
    val head = if (value.isBlank() || value == label) "【弹窗】$label" else "【弹窗】$label（$value）"
    val filled = inputs.filterValues { it.isNotBlank() }
    if (filled.isEmpty()) return head
    val kv = filled.entries.joinToString("、") { (id, v) ->
        val name = labels[id]?.takeIf { it.isNotBlank() } ?: id
        "$name=$v"
    }
    return head + "，填写：" + kv
}

/** 询问答案 → 回传给 AI 的一句话。 */
fun visualAskReply(answer: String): String {
    val a = answer.trim()
    return if (a.isBlank()) "【询问回答】用户跳过了这个问题" else "【询问回答】$a"
}


// ════════════════════════════════════════════════════════════════════
// 可视化询问：一个问题 + 候选答案（要一个答案）
// ════════════════════════════════════════════════════════════════════

/**
 * 可视化询问宿主。
 * 也是 `ask_user` 工具的可视化形态：两者用同一个壳、同一条回传通道，
 * 用户看到的永远是同一种"AI 在问你"的样子。
 * 与弹窗的区别在内容形态：这里是**问题 + 一排可选答案 + 可自由作答的输入行**，
 * 点选项即作答（不必再点确认），回答直接回传。
 */
@Composable
fun VisualAskHost(
    ask: VisualFences.VisualAsk,
    onAnswer: (String) -> Unit,
    onSkip: () -> Unit,
    /** 额外内容（ask_user 的候选项说明等）暂不需要，保留位以免将来又要改签名。 */
    extra: (@Composable () -> Unit)? = null,
) {
    val accent = VisualFences.parseColor(ask.accent)?.let { Color(it) } ?: AccentInk
    var custom by remember(ask.key) { mutableStateOf("") }

    Dialog(
        onDismissRequest = { if (ask.dismissible) onSkip() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = ask.dismissible,
        ),
    ) {
        Box(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Paper3)
                    .border(0.5.dp, Line, RoundedCornerShape(18.dp)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (ask.emoji.isNotBlank()) {
                        Text(ask.emoji, fontSize = 17.sp)
                        Spacer(Modifier.width(9.dp))
                    } else {
                        Box(Modifier.width(3.dp).height(15.dp).background(accent, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(9.dp))
                    }
                    Text(
                        ask.title.ifBlank { "请回答" }, fontSize = 12.sp, color = Ink3,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (ask.dismissible) {
                        Box(Modifier.clickable { onSkip() }.padding(horizontal = 6.dp, vertical = 2.dp)) {
                            Text("跳过", fontSize = 11.sp, color = Ink4)
                        }
                    }
                }

                Column(
                    Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    Text(ask.question, fontSize = 14.5.sp, color = Ink, lineHeight = 22.sp)
                    if (ask.detail.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(ask.detail, fontSize = 12.sp, color = Ink3, lineHeight = 18.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    ask.options.forEachIndexed { i, opt ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .then(
                                    if (i == 0) Modifier.background(Accent)
                                    else Modifier.background(Paper2)
                                        .border(0.5.dp, Ink.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                )
                                .clickable { onAnswer(opt) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(
                                opt, fontSize = 13.sp,
                                color = if (i == 0) Color.White else Ink,
                                lineHeight = 19.sp,
                            )
                        }
                    }
                    extra?.let { it() }
                }

                if (ask.allowCustom) {
                    // 有候选项时也保留自由作答：模型给的选项常常不是用户真正想说的那句
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 12.dp)) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(Paper2)
                                .border(0.5.dp, Ink.copy(alpha = 0.10f), RoundedCornerShape(9.dp))
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            if (custom.isEmpty()) {
                                Text("也可以自己说一句…", fontSize = 13.sp, color = Ink4)
                            }
                            BasicTextField(
                                value = custom,
                                onValueChange = { custom = it },
                                textStyle = TextStyle(fontSize = 13.sp, color = Ink),
                                cursorBrush = SolidColor(Accent),
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (custom.isBlank()) Paper2 else Accent)
                                    .clickable(enabled = custom.isNotBlank()) { onAnswer(custom.trim()) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    "回答这句", fontSize = 12.5.sp,
                                    color = if (custom.isBlank()) Ink4 else Color.White,
                                )
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}
