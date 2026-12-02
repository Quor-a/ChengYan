package com.seltran.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.LinuxBridge
import com.seltran.ui.theme.FontCJK
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 终端视觉（v1.9.52 浅色化）：
 * 全屏平铺、无卡片/无圆角浮块/无彩色胶囊——只有背景、文字、发丝分隔线。
 * 一切元素等宽字体；唯一的强调是深墨提示符。
 *
 * 🔴 这里是「终端一片黑」的根因：`TermTheme` 还是给上一代**磨砂黑**主题写的
 * （Bg #262A30、字 #F0F2F5、白 14% 发丝线）。整块 App 翻成浅雾灰之后，
 * 只有这一页还是深色 —— 从设置点进来像跳进了另一个程序。
 *
 * 现在三段式全部对齐浅雾灰：
 * - 输出区 = [Paper]（与全屏磨砂底同值，终端不再是"另一块世界"）；
 * - 功能行/输入行 = 下沉一档（Paper2），靠明度差分层，不描边；
 * - 发丝线 = 深墨 12%（浅底上必须用暗线，白线在浅灰上直接消失）。
 *
 * ANSI 16 色**整套换成浅底版本**：原来的暖色高亮（#F0957A / #E8CC7A）是给深底调的，
 * 白底上会糊成一片荧光；浅底要压暗、去饱和，才能保持等宽文本的可读性。
 */
private object TermTheme {
    val Bg = Color(0xFFECEDEF)            // 输出区：与 Paper 同值
    val BgAlt = Color(0xFFE4E6E9)         // 功能行/输入行：下沉一档
    val Line = Color(0x1F000000)          // 发丝分隔线（深墨 12%）
    val Fg = Color(0xFF17191C)            // 输出主文字
    val FgDim = Color(0xFF71767E)         // 次文字
    val Prompt = Color(0xFF17191C)        // 提示符：深墨（不再用陶土橙）
    val Ok = Color(0xFF1F7A4D)
    val Err = Color(0xFFB0332A)
    val KeyFg = Color(0xFF3C3F45)
    // ANSI 8+8 色（浅底版：压暗去饱和，保证 12sp 等宽字仍可读）
    val Ansi = listOf(
        Color(0xFF3A3E45), Color(0xFFA62D24), Color(0xFF1F7A4D), Color(0xFF7A5C00),
        Color(0xFF2B5A94), Color(0xFF8B3A6E), Color(0xFF1C6A6A), Color(0xFF5F646B),
    )
    val AnsiBright = listOf(
        Color(0xFF17191C), Color(0xFFC0392B), Color(0xFF227A4A), Color(0xFF8A6A12),
        Color(0xFF34689F), Color(0xFF9B4A7A), Color(0xFF20757A), Color(0xFF45484E),
    )
}

private val Mono = FontFamily.Monospace

@Composable
fun TerminalScreen(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(listOf<String>()) }
    var histIdx by remember { mutableStateOf(-1) }
    var error by remember { mutableStateOf<String?>(null) }
    var follow by remember { mutableStateOf(true) }
    var clearAt by remember { mutableStateOf(0) }
    // 「终端坏了」的真实观感来源：ensure() 首次要解压 rootfs，可能几十秒到两分钟，
    // 而这期间输出区是空的 → 直接落到 motd()，屏幕上写着 "Welcome to Seltran terminal"，
    // 看起来已经好了；用户敲命令没反应，就判定为坏。这里把启动态显式画出来。
    var booting by remember { mutableStateOf(true) }
    var stage by remember { mutableStateOf("") }
    val outScroll = rememberScrollState()
    val scope = rememberCoroutineScope()

    // ensure 有解压 rootfs(最长 600s)+forkpty，阻塞 → IO 线程。
    LaunchedEffect(Unit) {
        val thrown = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val r = withContext(Dispatchers.IO) {
            runCatching { LinuxBridge.ensure() }.getOrElse {
                thrown.set(it)
                -10L
            }
        }
        booting = false
        if (r <= 0) {
            // 🔴 优先级：桥层记录的真实原因 > 抛出的异常原文 > 裸错误码。
            //    旧实现先写异常原文、再被 ifBlank 兜底覆盖成「会话启动失败（-10）」，
            //    把「libpty.so 的 JNI 符号名不匹配」这条唯一线索擦掉了。
            error = LinuxBridge.lastError.ifBlank {
                thrown.get()?.let { "会话启动失败：${it.javaClass.simpleName} ${it.message}" }
                    ?: "会话启动失败（$r）"
            }
        }
    }
    // 150ms 轮询读 PTY，切 IO。
    LaunchedEffect(Unit) {
        while (true) {
            delay(150)
            stage = com.seltran.data.TtyBridge.stage
            withContext(Dispatchers.IO) {
                runCatching { LinuxBridge.poll() }.onFailure { error = it.message }
            }
        }
    }
    val st by LinuxBridge.stateFlow.collectAsState()
    LaunchedEffect(outScroll) {
        var prev = 0
        snapshotFlow { outScroll.value }.collect { v ->
            if (v < prev) follow = false
            if (v >= outScroll.maxValue) follow = true
            prev = v
        }
    }
    LaunchedEffect(st.output.length, follow) {
        // scrollTo（非 animate）：动画会连续重组抢主线程。
        if (follow) outScroll.scrollTo(outScroll.maxValue)
    }

    fun send(cmd: String) {
        if (cmd.isBlank()) return
        // 🔴 只在真正发出去之后才清空输入框：旧实现在点击瞬间就 input=""，
        //    命令被会话忙拒绝时用户打的字直接消失，只能重打。
        scope.launch(Dispatchers.IO) {
            val r = LinuxBridge.run(cmd)
            withContext(Dispatchers.Main) {
                if (r >= 0) {
                    input = ""
                    history = history + cmd
                    histIdx = -1
                    error = null
                } else {
                    error = if (r == -3L) {
                        // 桥层已给出「跑了多久 / 静默多久 / 怎么脱困」，别再覆盖成一句空白。
                        LinuxBridge.lastError.ifBlank { "会话忙：上一条命令还没结束（点 ^C 中断）" }
                    } else {
                        LinuxBridge.lastError.ifBlank { "启动失败（$r）" }
                    }
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(TermTheme.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ---------- 标题行：真实终端标签页形态 ----------
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "‹", color = TermTheme.FgDim, fontSize = 20.sp, fontFamily = Mono,
                modifier = Modifier
                    .size(48.dp)
                    .clickable { onBack() }
                    .wrapContentHeight(Alignment.CenterVertically)
                    .semantics { contentDescription = "返回上一页" }
            )
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("seltran", color = TermTheme.Fg, fontSize = 13.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                    Text("@localhost", color = TermTheme.FgDim, fontSize = 13.sp, fontFamily = Mono)
                    Text(" ~", color = TermTheme.Prompt, fontSize = 13.sp, fontFamily = Mono)
                }
                Text(
                    com.seltran.BuildConfig.BUILD_STAMP,
                    color = TermTheme.FgDim, fontSize = 9.sp, fontFamily = Mono, lineHeight = 11.sp
                )
            }
            // 状态：终端模拟器的纯文本指示灯
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 10.dp)
            ) {
                Box(
                    Modifier.size(8.dp).background(
                        if (st.busy) TermTheme.Ok else TermTheme.Prompt,
                        androidx.compose.foundation.shape.CircleShape
                    )
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (st.busy) "RUN" else "RDY",
                    color = if (st.busy) TermTheme.Ok else TermTheme.FgDim,
                    fontSize = 11.sp, fontFamily = Mono, letterSpacing = 1.sp
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(TermTheme.Line))

        // ---------- 输出：全屏平铺文本，无容器 ----------
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val from = clearAt.coerceAtMost(st.output.length)
            val window = st.output.drop(from).let { if (it.length > 12_000) it.takeLast(12_000) else it }
            val rendered = remember(window) { renderAnsi(window) }
            if (booting && window.isBlank()) {
                BootNotice(stage)
            } else {
                Text(
                    rendered.ifBlank { motd() },
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = TermTheme.Fg,
                    fontFamily = Mono,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(outScroll)
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .semantics { contentDescription = "终端输出区" }
                )
            }
            if (!follow && !booting) {
                Text(
                    "⤓ 最新",
                    color = TermTheme.Bg,
                    fontSize = 12.sp,
                    fontFamily = Mono,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .background(TermTheme.Prompt)
                        .clickable { follow = true }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { contentDescription = "滚动到最新输出" }
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(TermTheme.Line))

        // ---------- 错误条（平铺一行，不是浮卡） ----------
        error?.let {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFF6E4E2))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("! ", color = TermTheme.Err, fontSize = 12.sp, fontFamily = Mono, fontWeight = FontWeight.Bold)
                Text(it, color = TermTheme.Err, fontSize = 11.sp, fontFamily = FontCJK)
            }
        }

        // ---------- 快捷键：终端附件条（紧凑方块，等宽字体） ----------
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .background(TermTheme.BgAlt)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TermKey("清屏", fg = TermTheme.KeyFg) { clearAt = st.output.length }
            TermKey("Tab", fg = TermTheme.KeyFg) { input += "    " }
            TermKey("↑", fg = TermTheme.KeyFg) {
                if (history.isNotEmpty()) {
                    histIdx = if (histIdx == -1) history.size - 1 else (histIdx - 1).coerceAtLeast(0)
                    input = history.getOrNull(histIdx) ?: input
                }
            }
            TermKey("↓", fg = TermTheme.KeyFg) {
                if (history.isNotEmpty() && histIdx >= 0) {
                    histIdx++
                    input = history.getOrNull(histIdx) ?: ""
                    if (histIdx >= history.size) histIdx = -1
                }
            }
            TermKey("^C", fg = TermTheme.Err) { LinuxBridge.interrupt() }
            TermKey("自检", fg = TermTheme.KeyFg) { error = LinuxBridge.diag() }
            TermKey("重建", fg = TermTheme.Err) {
                scope.launch(Dispatchers.IO) {
                    LinuxBridge.restart()
                    clearAt = 0
                }
            }
        }

        // ---------- 输入行：与输出同构的终端行（提示符 + 输入） ----------
        Row(
            Modifier
                .fillMaxWidth()
                .background(TermTheme.BgAlt)
                .heightIn(min = 52.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "#", color = TermTheme.Prompt, fontSize = 14.sp, fontFamily = Mono,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp)
            )
            Text(
                " ", fontSize = 14.sp, fontFamily = Mono
            )
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                enabled = !booting,
                textStyle = TextStyle(color = TermTheme.Fg, fontFamily = Mono, fontSize = 14.sp, lineHeight = 18.sp),
                cursorBrush = SolidColor(TermTheme.Prompt),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
                    .semantics { contentDescription = "命令输入框" },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input); input = "" }),
                decorationBox = { inner ->
                    Box(Modifier.wrapContentHeight(Alignment.CenterVertically)) {
                        if (input.isEmpty()) Text(
                            if (booting) "等待运行环境就绪…" else "type a command…",
                            color = TermTheme.FgDim, fontSize = 13.sp, fontFamily = Mono
                        )
                        inner()
                    }
                }
            )
            Text(
                "⏎", color = TermTheme.KeyFg, fontSize = 18.sp, fontFamily = Mono,
                modifier = Modifier
                    .size(48.dp)
                    .clickable { send(input); input = "" }
                    .wrapContentHeight(Alignment.CenterVertically)
                    .semantics { contentDescription = "执行命令" }
            )
        }
    }
}

/** 空态 motd：真实登录横幅形态。 */
/**
 * 启动态提示。
 *
 * 之前这里没有这一层：ensure() 解压 rootfs 期间输出为空，`rendered.ifBlank { motd() }`
 * 直接把欢迎语画出来，屏幕上看起来一切正常，可敲命令没反应 —— 用户就判定"终端坏了"。
 * 现在把"正在解压 / 大约多久 / 卡住怎么办"直接写在输出区，坏不坏一眼能分辨。
 */
@Composable
private fun BootNotice(stage: String) {
    var dots by remember { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(380)
            dots = if (dots >= 3) 1 else dots + 1
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 14.dp)) {
        Text(
            "正在准备 Linux 运行环境" + ".".repeat(dots),
            color = TermTheme.Fg, fontSize = 12.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold,
        )
        // 桥层真实阶段（解压 rootfs / 启动 shell）：有就报，别让用户对着转圈猜
        if (stage.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                stage,
                color = TermTheme.Prompt, fontSize = 11.sp, fontFamily = Mono, lineHeight = 17.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "首次进入要解压 Alpine rootfs，通常 30 秒到 2 分钟；已经解压过则是秒开。",
            color = TermTheme.FgDim, fontSize = 11.sp, fontFamily = Mono, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "就绪后这里会立刻变成真实 shell 输出。如果超过 3 分钟还停在这一行，点下面「自检」。",
            color = TermTheme.FgDim, fontSize = 11.sp, fontFamily = Mono, lineHeight = 17.sp,
        )
    }
}

private fun motd(): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = TermTheme.FgDim, fontSize = 12.sp, fontFamily = Mono)) {
        append("Welcome to Seltran terminal (Alpine 3.24, aarch64)\n")
        append("Kernel-type musl · shell bash/ash · real PTY via proot\n\n")
    }
    withStyle(SpanStyle(color = TermTheme.Fg, fontSize = 12.sp, fontFamily = Mono)) {
        append("* 文档: ")
    }
    withStyle(SpanStyle(color = TermTheme.Prompt, fontSize = 12.sp, fontFamily = Mono)) {
        append("ls / · bash --version · apk --version\n")
    }
    withStyle(SpanStyle(color = TermTheme.FgDim, fontSize = 12.sp, fontFamily = Mono)) {
        append("* 首次联网启动自动安装 bash；python3 用 apk add")
    }
}

/** 快捷键方块：46-48dp 触控目标，等宽字，无圆角浮块。 */
@Composable
private fun RowScope.TermKey(label: String, fg: Color, onClick: () -> Unit) {
    Text(
        label,
        color = fg,
        fontSize = 12.sp,
        fontFamily = Mono,
        fontWeight = FontWeight.Medium,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier
            .size(width = 52.dp, height = 48.dp)
            .clickable(onClick = onClick)
            .wrapContentHeight(Alignment.CenterVertically)
            .semantics { contentDescription = "快捷键 $label" }
    )
}

/**
 * 输出渲染：SGR 前景色/加粗 → AnnotatedString 真彩色；其余序列剥除。
 * 协议噪音行（LOGIN_SUCCESSFUL/TERMINAL_READY）不进入显示层。
 */
private fun renderAnsi(out: String): AnnotatedString {
    // 先滤掉协议标记行
    val cleaned = out.replace(Regex("(?m)^(LOGIN_SUCCESSFUL|TERMINAL_READY|PREPARE_DONE)\\s*$"), "")
    return buildAnnotatedString {
        var color: Color? = null
        var bold = false
        var i = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isEmpty()) return
            withStyle(SpanStyle(
                color = color ?: TermTheme.Fg,
                fontWeight = if (bold) FontWeight.SemiBold else null
            )) { append(plain.toString()) }
            plain.setLength(0)
        }
        while (i < cleaned.length) {
            val c = cleaned[i]
            if (c == '\u001B') {
                flush()
                i++
                when {
                    i < cleaned.length && cleaned[i] == '[' -> {
                        i++
                        val params = StringBuilder()
                        while (i < cleaned.length && cleaned[i].code in 0x20..0x3F) { params.append(cleaned[i]); i++ }
                        val final = if (i < cleaned.length) cleaned[i] else ' '
                        if (i < cleaned.length) i++
                        if (final == 'm') {
                            val ps = params.toString().ifBlank { "0" }
                            for (seg in ps.split(';')) {
                                when (seg.trim().toIntOrNull()) {
                                    0 -> { color = null; bold = false }
                                    1 -> bold = true
                                    22 -> bold = false
                                    39 -> color = null
                                    in 30..37 -> color = TermTheme.Ansi[seg.trim().toInt() - 30]
                                    in 90..97 -> color = TermTheme.AnsiBright[seg.trim().toInt() - 90]
                                    else -> {}
                                }
                            }
                        }
                    }
                    i < cleaned.length && cleaned[i] == ']' -> {
                        i++
                        while (i < cleaned.length) {
                            if (cleaned[i] == '\u0007') { i++; break }
                            if (cleaned[i] == '\u001B' && i + 1 < cleaned.length && cleaned[i + 1] == '\\') { i += 2; break }
                            i++
                        }
                    }
                    i < cleaned.length && cleaned[i].code in 0x40..0x5F -> i++
                }
            } else {
                plain.append(c)
                i++
            }
        }
        flush()
    }
}
