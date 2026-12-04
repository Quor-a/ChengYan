package com.seltran.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.shell.kit.SeltranShellEngine
import com.seltran.ui.theme.FontCJK
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SeltranShell —— App 进程内的系统 shell 界面。
 *
 * 与「终端」页的区别必须让用户一眼看出来：
 *  - 终端 = 内置 Linux（proot/Alpine），管的是文件和脚本；
 *  - 这一页 = 直接调 Android Binder/AIDL，管的是系统本身（属性、设置、服务、权限、输入）。
 *
 * 所以这里不做 ANSI 渲染、也不做 PTY：每条命令是「一次请求 → 一段结构化输出」，
 * 按条目累积显示。视觉上沿用终端的等宽平铺语言（同一套色阶），但结构上更接近
 * 「命令历史」而不是「字符流」。
 */
private object ShTheme {
    val Bg = Color(0xFFECEDEF)
    val Bar = Color(0xFFE4E6E9)
    val Line = Color(0x1F000000)
    val Fg = Color(0xFF17191C)
    val Dim = Color(0xFF71767E)
    val Ok = Color(0xFF1F7A4D)
    val Err = Color(0xFFB0332A)
    val KeyFg = Color(0xFF3C3F45)
}

private val Mono = FontFamily.Monospace

/** 一条执行记录。 */
private data class ShEntry(val cmd: String, val out: String, val ok: Boolean)

/** 首屏速查：覆盖面最大、最不容易踩权限坑的几条。 */
private val QUICK = listOf(
    "sysinfo",
    "service list",
    "settings list global",
    "ps",
    "mem",
    "battery",
    "display",
    "binder ifaces",
    "help",
)

@Composable
fun SeltranShellScreen(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(listOf<ShEntry>()) }
    var busy by remember { mutableStateOf(false) }
    var cmdCount by remember { mutableStateOf(0) }
    var initErr by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()

    // 引擎初始化要反射 framework 类、读 prefs → 必须下后台线程
    LaunchedEffect(Unit) {
        val n = withContext(Dispatchers.IO) {
            SeltranShellEngine.commandList()
        }
        cmdCount = n.size
        initErr = SeltranShellEngine.lastInitError
    }
    LaunchedEffect(entries.size) {
        // scrollTo 而非 animate：动画会连续重组抢主线程（终端页踩过这个坑）
        scroll.scrollTo(scroll.maxValue)
    }

    fun run(cmd: String) {
        val c = cmd.trim()
        if (c.isEmpty() || busy) return
        busy = true
        if (input == cmd) input = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { SeltranShellEngine.runLine(c) }
            // 只留最近 40 条：系统命令输出可能很长，全留会把内存顶爆
            entries = (entries + ShEntry(c, r.output, r.ok)).takeLast(40)
            busy = false
            initErr = SeltranShellEngine.lastInitError
        }
    }

    BackHandler { onBack() }

    Column(Modifier.fillMaxSize().background(ShTheme.Bg)) {

        // ---------- 顶栏 ----------
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(start = 6.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "‹",
                fontSize = 22.sp, color = ShTheme.Fg, fontFamily = Mono,
                modifier = Modifier
                    .clickable { onBack() }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .semantics { contentDescription = "返回" },
            )
            Column(Modifier.weight(1f)) {
                Text("SeltranShell", fontSize = 14.sp, color = ShTheme.Fg, fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                Text(
                    if (cmdCount > 0) "$cmdCount 条命令 · 进程内直调系统接口" else "系统接口 shell · 无需 root / adb",
                    fontSize = 10.sp, color = ShTheme.Dim, fontFamily = FontCJK,
                )
            }
            Box(
                Modifier.size(8.dp).background(
                    when {
                        initErr != null -> ShTheme.Err
                        busy -> ShTheme.Ok
                        else -> ShTheme.Dim
                    },
                    CircleShape,
                ),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                when {
                    initErr != null -> "ERR"
                    busy -> "RUN"
                    else -> "RDY"
                },
                fontSize = 10.sp, fontFamily = Mono, letterSpacing = 1.sp,
                color = when {
                    initErr != null -> ShTheme.Err
                    busy -> ShTheme.Ok
                    else -> ShTheme.Dim
                },
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(ShTheme.Line))

        // ---------- 输出区 ----------
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .semantics { contentDescription = "命令输出区" },
        ) {
            initErr?.let {
                Text(
                    "SeltranShell 不可用：$it\n本 ROM 可能禁止解除隐藏 API 限制。",
                    fontSize = 12.sp, color = ShTheme.Err, fontFamily = FontCJK, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(8.dp))
            }
            if (entries.isEmpty() && initErr == null) {
                Text(
                    motd(),
                    fontSize = 11.5.sp, color = ShTheme.Dim, fontFamily = Mono, lineHeight = 17.sp,
                )
            }
            entries.forEach { e ->
                Row(verticalAlignment = Alignment.Top) {
                    Text("# ", fontSize = 12.sp, color = ShTheme.Ok, fontFamily = Mono, fontWeight = FontWeight.Bold)
                    Text(e.cmd, fontSize = 12.sp, color = ShTheme.Fg, fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    e.out,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = if (e.ok) ShTheme.Fg else ShTheme.Err,
                    fontFamily = Mono,
                    modifier = Modifier.padding(start = 12.dp, top = 3.dp),
                )
                Spacer(Modifier.height(12.dp))
            }
            if (busy) {
                Text("执行中…", fontSize = 11.sp, color = ShTheme.Dim, fontFamily = FontCJK)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(ShTheme.Line))

        // ---------- 速查条 ----------
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .background(ShTheme.Bar)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QUICK.forEach { q ->
                Text(
                    q,
                    fontSize = 11.sp, fontFamily = Mono, color = ShTheme.KeyFg,
                    modifier = Modifier
                        .clickable(enabled = !busy) { run(q) }
                        .padding(horizontal = 8.dp, vertical = 12.dp)
                        .semantics { contentDescription = "运行 $q" },
                )
            }
            Text(
                "清空",
                fontSize = 11.sp, fontFamily = FontCJK, color = ShTheme.Err,
                modifier = Modifier
                    .clickable { entries = emptyList() }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
            )
        }

        // ---------- 输入行 ----------
        Row(
            Modifier
                .fillMaxWidth()
                .background(ShTheme.Bar)
                .heightIn(min = 52.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "#", fontSize = 14.sp, fontFamily = Mono, fontWeight = FontWeight.Bold,
                color = ShTheme.Ok, modifier = Modifier.padding(start = 8.dp),
            )
            Box(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 10.dp)) {
                if (input.isEmpty()) {
                    Text("输入命令，如 sysprop get ro.build.version.release", fontSize = 12.sp, color = ShTheme.Dim, fontFamily = FontCJK)
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = TextStyle(fontSize = 12.sp, color = ShTheme.Fg, fontFamily = Mono),
                    cursorBrush = SolidColor(ShTheme.Fg),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { run(input) }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "命令输入框" },
                )
            }
            Text(
                if (busy) "…" else "运行",
                fontSize = 12.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold,
                color = if (busy) ShTheme.Dim else ShTheme.Fg,
                modifier = Modifier
                    .clickable(enabled = !busy && input.isNotBlank()) { run(input) }
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .semantics { contentDescription = "执行命令" },
            )
        }
    }
}

/** 首屏说明：直接讲清"这一页不是 Linux 终端"，否则用户会拿两套命令互相试。 */
private fun motd(): String = """
    SeltranShell —— 直接调用 Android 系统接口，不 fork 进程、不需要 root 或 adb。
    与「终端」页不同：终端管文件与脚本（Alpine），这一页管系统本身。

    先试这几条（都只需普通权限）：
      sysinfo                 整机信息汇总
      service list            服务管理器里登记的全部服务
      settings list global    全局设置表的真实键值
      binder methods power    列出 IPowerManager 全部方法
      dumpsys power           直接 dump 服务
      hidden status           隐藏 API 解除状态

    help                    全部命令
    help <命令>              某条命令的完整用法
    <命令> | grep <关键字>    支持管道
    a ; b                   支持分号串联
""".trimIndent()
