package com.chengyan.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置主页（澄言原创）：侧边栏左下角设置图标进入。
 * 层级栈：设置主页 → 系统能力 / 连接器 / MCP，每层左上角 ← 逐层返回。
 */

@Composable
fun AppSettingsSheet(
    context: android.content.Context,
    onOpenModelConfig: () -> Unit,
    onOpenChatPrefs: () -> Unit,
    onCompactConversation: () -> Unit,
    onClose: () -> Unit,
) {
    // 返回栈：main → 各子页（← 逐层返回；系统返回键/返回手势同样逐层返回）
    val stack = remember { mutableStateListOf("main") }
    val layer = stack.lastOrNull() ?: "main"
    // 子页内部的再一层（如 Skills 里点开的 SKILL.md 详情、市场里的"添加镜像"表单）：
    // 由子页注册一个"消费返回"的回调，返回 true 表示它自己退了一层，外层栈不再动。
    val innerBack = remember { mutableStateOf<(() -> Boolean)?>(null) }
    fun goBackOnce(): Boolean {
        if (innerBack.value?.invoke() == true) return true
        if (stack.size > 1) { stack.removeAt(stack.lastIndex); innerBack.value = null; return true }
        return false
    }
    androidx.activity.compose.BackHandler {
        if (!goBackOnce()) onClose()
    }
    val title = when (layer) {
        "syscap" -> "系统能力与权限"
        "connectors" -> "连接器"
        "mcp" -> "MCP 服务"
        "skills" -> "Skills"
        "adb" -> "ADB 调试"
        "vscreen" -> "后台虚拟屏"
        "plugins" -> "插件"
        "about" -> "关于与开源许可"
        else -> "设置"
    }

    androidx.compose.ui.window.Dialog(
        // 🔴 系统返回键：先让子页自己退一层，再逐层弹设置栈，最后才关掉整个设置。
        //    之前这里是 onDismissRequest = onClose，导致任何子页按返回都直接退出全部设置。
        onDismissRequest = { if (!goBackOnce()) onClose() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 8.dp)) {
                // 顶栏：非主页时 ← 返回上一层
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (layer != "main") {
                        androidx.compose.material3.IconButton(onClick = { goBackOnce() }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", Modifier.size(20.dp), tint = Ink2)
                        }
                        Text(title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = Ink, modifier = Modifier.weight(1f))
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text("CHENGYAN · SETTINGS", fontSize = 11.sp, color = Ink4, letterSpacing = 0.5.sp)
                            Text("设置", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, color = Ink)
                        }
                        TextButton(onClick = onClose) { Text("完成", color = AccentInk) }
                    }
                }
                Spacer(Modifier.height(10.dp))

                when (layer) {
                    "main" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        SettingsRow("模型配置", "服务商 / 密钥 / 模型档案 / 参数") { onOpenModelConfig() }
                        SettingsRow("对话设置", "系统提示词 / 思考模式 / 温度") { onOpenChatPrefs() }
                        SettingsRow("压缩上下文", "把当前对话旧消息摘要成笔记") { onCompactConversation() }
                        SettingsRow("系统能力与权限", "手机权限 / 无障碍屏幕服务 / Shizuku") { stack.add("syscap") }
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(color = Line2)
                        Spacer(Modifier.height(6.dp))
                        SettingsRow("连接器", "GitHub 授权登录 / 粘贴 JSON 清单添加，零代码") { stack.add("connectors") }
                        SettingsRow("MCP 服务", "接入 MCP 服务器，勾选暴露给 AI 的工具") { stack.add("mcp") }
                        SettingsRow("Skills", "能力导入 / 开源社区与镜像市场 / SKILL.md 完整文档渲染") { stack.add("skills") }
                        SettingsRow("ADB 调试", "无线配对码 + USB 直连，两种方式同一套 adb 能力") { stack.add("adb") }
                        SettingsRow("后台虚拟屏", "AI 在独立屏上操作应用，退到后台浮在桌面（悬浮窗）") { stack.add("vscreen") }
                        SettingsRow("插件", "安装澄言插件 APK，扩展 AI 能力") { stack.add("plugins") }
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(color = Line2)
                        Spacer(Modifier.height(6.dp))
                        SettingsRow("关于与开源许可", "版本信息 · 开源组件与许可证") { stack.add("about") }
                        Spacer(Modifier.height(24.dp))
                    }
                    "skills" -> SkillsContent(context, innerBack)
                    "adb" -> AdbContent(context)
                    "vscreen" -> VScreenContent(context) { layer ->
                        // 通道不可用 → 直接跳到已有的授权页，不在本页重复造一套授权流程
                        when (layer) {
                            "shizuku", "syscap" -> stack.add("syscap")
                            "adb", "wireless" -> stack.add("adb")
                            else -> stack.add("syscap")
                        }
                    }
                    "plugins" -> PluginsContent(context)
                    "about" -> AboutContent(context)
                    "syscap" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        SystemCapabilitySection(context)
                        Spacer(Modifier.height(24.dp))
                    }
                    "connectors" -> ConnectorHub(context, onClose = { stack.removeAt(stack.lastIndex) })
                    "mcp" -> McpContent(context)
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = Ink, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = Ink3, lineHeight = 16.sp)
        }
        Text("›", fontSize = 18.sp, color = Ink4)
    }
}

/* ==================== 连接器（官方 MCP 商店 + 自定义 JSON 清单，分体不合并） ==================== */

/** 连接器中心：官方 MCP 商店（完整移植 ZorvAI）为主 + 自定义 JSON 清单为辅。 */
@Composable
private fun ConnectorHub(context: android.content.Context, onClose: () -> Unit) {
    var tab by remember { mutableStateOf(0) } // 0=官方商店 1=自定义清单
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.material3.Button(
                onClick = { tab = 0 },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = if (tab == 0) Accent else Paper3,
                    contentColor = if (tab == 0) Paper else Ink3,
                ),
                modifier = Modifier.height(34.dp),
            ) { Text("官方 MCP 商店", fontSize = 12.sp) }
            androidx.compose.material3.Button(
                onClick = { tab = 1 },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = if (tab == 1) Accent else Paper3,
                    contentColor = if (tab == 1) Paper else Ink3,
                ),
                modifier = Modifier.height(34.dp),
            ) { Text("自定义 JSON 清单", fontSize = 12.sp) }
        }
        if (tab == 0) {
            ConnectorStoreScreen(onClose = onClose, embedded = true)
        } else {
            ConnectorContent(context, onClose)
        }
    }
}

@Composable
private fun ConnectorContent(context: android.content.Context, onClose: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    var openId by remember { mutableStateOf<String?>(null) }
    val providers = remember(tick) { com.chengyan.app.net.ConnectorManager.catalog(context) }
    val saved = remember(tick) { com.chengyan.app.net.ConnectorManager.loadAll(context) }

    val open = openId?.let { id -> providers.find { it.id == id } }
    if (open != null) {
        ConnectorDetail(context, open, saved[open.id]) { openId = null }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                "连接器目录：选择服务 → 填凭据连接 → 勾选暴露给 AI 的工具。连接后工具以 conn_ 前缀进入 AI 工具表；也可在对话框 🔧 里定向指定。",
                fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
            )
            Spacer(Modifier.height(12.dp))
            var lastCat by remember { mutableStateOf("") }
            providers.forEach { p ->
                if (p.category != lastCat) {
                    lastCat = p.category
                    Text(p.category, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                }
                val st = saved[p.id]
                val ready = com.chengyan.app.net.ConnectorManager.isReady(p, st)
                Surface(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { openId = p.id },
                    shape = RoundedCornerShape(12.dp),
                    color = Paper2,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(38.dp).background(if (ready) AccentSoft else Ink.copy(alpha = 0.06f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(p.name.firstOrNull()?.uppercase() ?: "?", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (ready) AccentInk else Ink3)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(7.dp).background(if (ready) Ok else Ink4, androidx.compose.foundation.shape.CircleShape))
                                Spacer(Modifier.width(6.dp))
                                Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                                Spacer(Modifier.width(8.dp))
                                Text("${p.tools.size} 个工具", fontSize = 11.sp, color = Ink4)
                            }
                            Text(
                                if (ready) "已连接" else if (st != null && st.creds.isNotEmpty()) "凭据已填 · 未启用" else p.desc.take(40),
                                fontSize = 11.sp, color = Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (com.chengyan.app.net.ConnectorManager.isCustom(context, p.id)) {
                            Text("删除", fontSize = 12.sp, color = Err, modifier = Modifier.clickable {
                                com.chengyan.app.net.ConnectorManager.removeCustom(context, p.id); tick++
                            })
                            Spacer(Modifier.width(10.dp))
                        }
                        Text("›", fontSize = 18.sp, color = Ink4)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            // ＋ 添加连接器：粘贴/导入声明式 JSON 清单（零代码）
            var showAdd by remember { mutableStateOf(false) }
            var addErr by remember { mutableStateOf("") }
            if (showAdd) {
                var draft by remember { mutableStateOf("") }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Paper2, border = androidx.compose.foundation.BorderStroke(1.dp, Line2)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("添加连接器 · 粘贴 JSON 清单", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text("schema：id/name/category/desc/auth/credentials/tools（参考内置清单格式）", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp))
                        androidx.compose.foundation.text.BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Ink, fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp)).border(1.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp).height(140.dp),
                        )
                        if (addErr.isNotBlank()) Text(addErr, fontSize = 12.sp, color = Err, modifier = Modifier.padding(top = 6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            Text("取消", fontSize = 13.sp, color = Ink3, modifier = Modifier.clickable { showAdd = false; addErr = "" }.padding(8.dp))
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                val err = com.chengyan.app.net.ConnectorManager.addCustom(context, draft)
                                if (err == null) { showAdd = false; addErr = ""; tick++ } else addErr = err
                            }) { Text("保存", color = AccentInk) }
                        }
                    }
                }
            } else {
                Surface(
                    Modifier.fillMaxWidth().clickable { showAdd = true },
                    shape = RoundedCornerShape(12.dp), color = Paper2,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.4f)),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(AccentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            Text("＋", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = AccentInk)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("添加连接器", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = AccentInk)
                            Text("粘贴声明式 JSON 清单，保存后立即出现在目录与 AI 工具表", fontSize = 11.sp, color = Ink3)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ConnectorDetail(context: android.content.Context, p: com.chengyan.app.net.ConnectorManager.Provider, st: com.chengyan.app.net.ConnectorManager.Connector?, onBack: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val cur = remember(tick) { com.chengyan.app.net.ConnectorManager.loadAll(context)[p.id] ?: com.chengyan.app.net.ConnectorManager.Connector(id = p.id) }
    val ready = com.chengyan.app.net.ConnectorManager.isReady(p, cur)
    val scope = rememberCoroutineScope()
    // OAuth 授权登录状态机
    var flow by remember { mutableStateOf<com.chengyan.app.net.ConnectorManager.DeviceFlow?>(null) }
    var flowStatus by remember { mutableStateOf("") }

    fun startOauth() {
        scope.launch {
            runCatching {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val df = com.chengyan.app.net.ConnectorManager.startDeviceFlow(p)
                    flow = df; flowStatus = "等待授权"
                    // 打开浏览器
                    runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(df.verificationUri)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    // 轮询直到结果（上限 ~3 分钟）
                    repeat((180 / df.intervalSec).coerceAtMost(60)) {
                        kotlinx.coroutines.delay(df.intervalSec * 1000L)
                        val r = com.chengyan.app.net.ConnectorManager.pollDeviceFlow(context, p, df)
                        if (r != "pending") { flowStatus = r; tick++; return@withContext }
                    }
                    flowStatus = "expired"
                }
            }.onFailure { flowStatus = "error：" + it.message }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Text("‹ 返回目录", fontSize = 13.sp, color = AccentInk, modifier = Modifier.clickable { onBack() })
        }
        // 头卡：身份 + 状态
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Paper2, border = androidx.compose.foundation.BorderStroke(1.dp, Line2)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).background(if (ready) AccentSoft else Ink.copy(alpha = 0.06f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    Text(p.name.firstOrNull()?.uppercase() ?: "?", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = if (ready) AccentInk else Ink3)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text(if (ready) "已连接" else "未连接", fontSize = 12.sp, color = if (ready) Ok else Ink4)
                }
            }
        }
        Text(p.desc, fontSize = 12.sp, color = Ink3, lineHeight = 17.sp, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(14.dp))

        if (p.oauth != null) {
            // ---- OAuth：授权登录即用 ----
            androidx.compose.material3.Button(
                onClick = { startOauth() },
                enabled = flow == null,
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) { Text(if (ready) "重新授权登录" else "授权登录", fontSize = 14.sp) }
            if (flowStatus == "error" || flowStatus.startsWith("error")) Text(flowStatus, fontSize = 12.sp, color = Err, modifier = Modifier.padding(top = 6.dp))
            if (flowStatus == "expired") Text("验证码已过期，请重新授权", fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 6.dp))
            if (flowStatus == "denied") Text("已取消授权", fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 6.dp))
            var manual by remember(p.id) { mutableStateOf(false) }
            Text("手动填 Token（备用）", fontSize = 12.sp, color = AccentInk,
                modifier = Modifier.padding(top = 8.dp).clickable { manual = !manual })
            if (manual) KeyForm(context, p, cur, onSaved = { tick++ })
        } else {
            KeyForm(context, p, cur, onSaved = { tick++ })
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Line2)

        // 工具清单（逐工具勾选暴露）
        Text("暴露给 AI 的工具", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.padding(vertical = 8.dp))
        if (!ready) Text("连接后可勾选", fontSize = 12.sp, color = Ink4)
        p.tools.forEach { t ->
            val full = "conn_${p.id}_${t.name}"
            val on = ready && !cur.disabledTools.contains(full)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(checked = on, onCheckedChange = {
                    com.chengyan.app.net.ConnectorManager.toggleTool(context, p.id, full, !it); tick++
                }, enabled = ready)
                Column(Modifier.weight(1f)) {
                    Text(t.name, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
                    Text(t.desc, fontSize = 11.sp, color = Ink3, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    // 授权弹窗：大号用户码 + 自动等待
    flow?.let { df ->
        if (flowStatus == "pending" || flowStatus == "等待授权") {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { flow = null; flowStatus = "" },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(df.verificationUri)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text("打开授权页", color = AccentInk) }
                },
                dismissButton = { TextButton(onClick = { flow = null; flowStatus = "" }) { Text("取消", color = Ink3) } },
                title = { Text("${p.name} 授权登录", fontSize = 16.sp) },
                text = {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("请在浏览器输入此验证码：", fontSize = 12.sp, color = Ink3)
                        Spacer(Modifier.height(8.dp))
                        Text(df.userCode, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AccentInk,
                            fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.height(8.dp))
                        Text("已自动打开授权页，正在等待你完成授权…", fontSize = 12.sp, color = Ink3)
                    }
                },
            )
        }
    }
}

/** 凭据表单（非 OAuth 连接器 / 手动备用）。 */
@Composable
private fun KeyForm(context: android.content.Context, p: com.chengyan.app.net.ConnectorManager.Provider, cur: com.chengyan.app.net.ConnectorManager.Connector, onSaved: () -> Unit) {
    Text("凭据", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
    var draft by remember(p.id) { mutableStateOf(cur.creds.toMutableMap()) }
    p.credentials.forEach { f ->
        Text(f.label + if (f.required) " *" else "", fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 10.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = draft[f.key] ?: f.def,
            onValueChange = { draft[f.key] = it; draft = draft.toMutableMap() },
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp)).border(1.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp)) {
                    if ((draft[f.key] ?: f.def).isBlank()) Text(f.placeholder, fontSize = 12.sp, color = Ink4)
                    inner()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = {
            val clean = draft.filterValues { it.isNotBlank() }
            // 🔴 v1.9.40：旧代码 `enabled = clean.isNotEmpty()` —— 免登录连接器（Jina 这类
            //    没有必填凭据的）clean 恒为空 → enabled 恒为 false → 连接器永远不可用，
            //    用户看到的就是「连了根本用不了」。是否真正就绪交给 isReady()（按 required 判）。
            com.chengyan.app.net.ConnectorManager.upsert(context, cur.copy(creds = clean, enabled = true))
            onSaved()
        }) { Text("保存并启用", color = AccentInk) }
    }
}

/* ==================== MCP 服务（协议级：URL + 可选 API Key/鉴权头 → 勾选工具） ==================== */

@Composable
private fun McpContent(context: android.content.Context) {
    var tick by remember { mutableStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun refresh(c: com.chengyan.app.net.McpManager.Connector) {
        scope.launch {
            toast = "正在连接「${c.name}」…"
            val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.chengyan.app.net.McpManager.refresh(context, c)
            }
            tick++
            val n = com.chengyan.app.net.McpManager.toolNamesFor(context, c.id).size
            toast = when {
                err.isBlank() && n > 0 -> "「${c.name}」已连接，注册 $n 个工具（已并入 AI 工具表）"
                err.isBlank() -> "「${c.name}」已连接，但该服务未暴露工具"
                else -> "连接失败：$err"
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "接入 MCP 服务器（Streamable HTTP JSON-RPC）。支持可选 API Key（Bearer）或自定义鉴权头；连接后勾选暴露给 AI 的工具。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(12.dp))
        val connectors = remember(tick) { com.chengyan.app.net.McpManager.loadAll(context) }
        connectors.forEach { c ->
            val toolCount = runCatching { org.json.JSONArray(c.toolsJson).length() }.getOrDefault(0)
            var expanded by remember(c.id) { mutableStateOf(false) }
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                shape = RoundedCornerShape(12.dp),
                color = Paper2,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { if (toolCount > 0) expanded = !expanded }) {
                        Box(
                            Modifier.size(40.dp).background(if (toolCount > 0 && c.enabled) AccentSoft else Ink.copy(alpha = 0.06f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(c.name.firstOrNull()?.uppercase() ?: "M", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = if (toolCount > 0 && c.enabled) AccentInk else Ink3)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(7.dp).background(
                                    when {
                                        c.lastError.isNotBlank() -> Err
                                        toolCount > 0 && c.enabled -> Ok
                                        else -> Ink4
                                    }, androidx.compose.foundation.shape.CircleShape))
                                Spacer(Modifier.width(6.dp))
                                Text(c.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                            }
                            Text(
                                when {
                                    c.lastError.isNotBlank() -> "连接失败"
                                    !c.enabled -> "已停用"
                                    toolCount > 0 -> "已连接 · $toolCount 个工具"
                                    else -> "未连接"
                                },
                                fontSize = 11.sp, color = Ink3, maxLines = 1,
                            )
                        }
                        TextButton(onClick = { refresh(c) }) { Text("连接", fontSize = 13.sp, color = AccentInk) }
                        TextButton(onClick = { com.chengyan.app.net.McpManager.delete(context, c.id); tick++ }) {
                            Text("删除", fontSize = 13.sp, color = Err)
                        }
                    }
                    if (expanded && toolCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = Line2)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { com.chengyan.app.net.McpManager.upsert(context, c.copy(enabled = !c.enabled)); tick++ }) {
                                Text(if (c.enabled) "停用全部" else "启用", fontSize = 13.sp, color = Ink3)
                            }
                        }
                        Text("暴露给 AI 的工具", fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(vertical = 4.dp))
                        val tools = runCatching {
                            val arr = org.json.JSONArray(c.toolsJson)
                            (0 until arr.length()).map { i ->
                                val o = arr.getJSONObject(i)
                                // 🔴 v1.9.40：全名必须与 McpManager 生成规则完全一致。
                                //    旧代码在这里用 sanitize(c.name) 拼，而注册表用的是 server id，
                                //    两边不一致 → 勾掉某工具永远勾不掉（disabledTools 存的名字对不上）。
                                Triple(
                                    com.chengyan.app.net.McpManager.toolName(c.id, o.optString("name")),
                                    o.optString("name"),
                                    o.optString("description"),
                                )
                            }
                        }.getOrDefault(emptyList())
                        tools.forEach { (full, name, desc) ->
                            val on = c.enabled && !c.disabledTools.contains(full)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Checkbox(checked = on, onCheckedChange = {
                                    if (!c.enabled) com.chengyan.app.net.McpManager.upsert(context, c.copy(enabled = true))
                                    com.chengyan.app.net.McpManager.toggleTool(context, c.id, full, !it); tick++
                                })
                                Column(Modifier.weight(1f)) {
                                    Text(name, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
                                    if (desc.isNotBlank()) Text(desc, fontSize = 11.sp, color = Ink3, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        var showAdd by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth().height(44.dp)) {
            Text("添加 MCP 服务器", fontSize = 14.sp, color = AccentInk)
        }
        toast?.let { Text(it, fontSize = 12.sp, color = AccentInk, modifier = Modifier.padding(top = 8.dp)) }

        if (showAdd) {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("") }
            var apiKey by remember { mutableStateOf("") }
            var hName by remember { mutableStateOf("") }
            var hValue by remember { mutableStateOf("") }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showAdd = false },
                confirmButton = {
                    TextButton(onClick = {
                        if (name.isNotBlank() && url.isNotBlank()) {
                            // API Key → 默认 Bearer 到 Authorization；自定义头优先
                            var hn = hName.trim(); var hv = hValue.trim()
                            if (apiKey.isNotBlank()) {
                                if (hn.isBlank()) hn = "Authorization"
                                if (hv.isBlank()) hv = "Bearer ${apiKey.trim()}"
                            }
                            val nc = com.chengyan.app.net.McpManager.Connector(
                                id = java.util.UUID.randomUUID().toString(),
                                name = name.trim(), url = url.trim(),
                                headerName = hn, headerValue = hv,
                            )
                            com.chengyan.app.net.McpManager.upsert(context, nc); tick++
                            refresh(nc)
                            showAdd = false
                        }
                    }) { Text("保存并连接", color = AccentInk) }
                },
                dismissButton = { TextButton(onClick = { showAdd = false }) { Text("取消", color = Ink3) } },
                title = { Text("添加 MCP 服务器", fontSize = 16.sp) },
                text = {
                    Column {
                        McpField("名称", name) { name = it }
                        McpField("URL（如 https://…/mcp）", url) { url = it }
                        McpField("API Key（可选，自动作 Bearer）", apiKey) { apiKey = it }
                        McpField("自定义鉴权头名（可选，优先于 API Key）", hName) { hName = it }
                        McpField("自定义鉴权头值（可选）", hValue) { hValue = it }
                    }
                },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun McpField(label: String, value: String, onChange: (String) -> Unit) {
    Text(label, fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 8.dp))
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().background(Paper2, RoundedCornerShape(8.dp)).padding(10.dp)) { inner() }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/* ==================== Skills（完整架构：SKILL.md + 启用开关 + 脚本目录） ==================== */

/* ==================== Skills（能力导入 / 市场 / SKILL.md 文档渲染） ==================== */

@Composable
private fun SkillsContent(
    context: android.content.Context,
    innerBack: androidx.compose.runtime.MutableState<(() -> Boolean)?>,
) {
    // 能力来自导入与市场，不再手写；SKILL.md 走 Markdown 完整排版渲染。详见 SkillSheet。
    SkillSheet(onRegisterBack = { innerBack.value = it })
}

@Composable
internal fun OutlinedField(label: String, value: String, onValue: (String) -> Unit) {
    Text(label, fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 10.dp))
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onValue,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp))
            .border(1.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp),
    )
}

/* ==================== ADB 调试（无线配对 + USB 直连，合体为一个入口） ==================== */

@Composable
private fun AdbContent(context: android.content.Context) {
    // 两种物理链路（无线 / USB），同一套 adb 能力。合并为一个「ADB 调试」页，内部分两个 Tab。
    var mode by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("无线调试", "USB 直连").forEachIndexed { i, label ->
                androidx.compose.material3.Button(
                    onClick = { mode = i },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = if (mode == i) Accent else Paper3,
                        contentColor = if (mode == i) Paper else Ink3,
                    ),
                    modifier = Modifier.height(36.dp).weight(1f),
                ) { Text(label, fontSize = 13.sp) }
            }
        }
        Text(
            if (mode == 0) "无线：开发者选项 → 无线调试 → 点「使用配对码配对设备」，本页点「自动扫描」把地址与端口填好，只需敲 6 位码。" +
                "配对成功后自动连接并**固化常驻权限** —— 之后关 Wi-Fi、关无线调试、拔线都还有权限，直到手机重启。"
            else "USB：用数据线把本机连到另一台开了 USB 调试的设备（手机/平板/电视/盒子/模拟器）。授权后可以在**那台设备**上执行 shell、启应用、查电量与型号。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        when (mode) {
            0 -> WirelessAdbSection(context)
            else -> UsbAdbSection(context)
        }
    }
}

/* ==================== ADB · 无线（配对码 → 白名单 → shell 控制） ==================== */

@Composable
private fun WirelessAdbSection(context: android.content.Context) {
    var tick by remember { mutableStateOf(0) }
    val st = remember(tick) { com.chengyan.app.net.AdbManager.state(context) }
    val scope = rememberCoroutineScope()
    var pairHost by remember { mutableStateOf(st.host ?: "") }
    var pairPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var connHost by remember { mutableStateOf(st.host ?: "") }
    var connPort by remember { mutableStateOf(st.port.takeIf { it > 0 }?.toString() ?: "") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 常驻特权（starter）状态：真正的「关网也有权限」就是它
    var bootAlive by remember { mutableStateOf(false) }
    var bootDesc by remember { mutableStateOf("检测中…") }
    // 远程设备（控制别人）
    var remoteHost by remember { mutableStateOf("") }
    var remotePort by remember { mutableStateOf("") }
    var remoteCmd by remember { mutableStateOf("getprop ro.product.model") }
    var remoteMsg by remember { mutableStateOf("") }

    // ── 通知栏配对服务的实时状态（对齐 Shizuku AdbPairingService）──
    var pairSvc by remember { mutableStateOf(com.chengyan.app.service.AdbPairingService.readStatus(context)) }
    var pairSvcMsg by remember { mutableStateOf(com.chengyan.app.service.AdbPairingService.readMessage(context)) }
    var pairSvcPort by remember { mutableIntStateOf(com.chengyan.app.service.AdbPairingService.readPort(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            pairSvc = com.chengyan.app.service.AdbPairingService.readStatus(context)
            pairSvcMsg = com.chengyan.app.service.AdbPairingService.readMessage(context)
            pairSvcPort = com.chengyan.app.service.AdbPairingService.readPort(context)
            kotlinx.coroutines.delay(800)
        }
    }
    // 通知权限（Android 13+ 运行时权限）：没有它，配对码输入框根本不会出现
    val notifPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            com.chengyan.app.service.AdbPairingService.start(context)
            msg = "已开始搜索配对服务 —— 去通知栏看进度"
        } else {
            msg = "配对码输入框在通知栏，必须先允许「澄言」发送通知"
        }
    }

    suspend fun refreshBoot() {
        bootAlive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.chengyan.app.net.AdbBootstrap.alive() }.getOrDefault(false)
        }
        bootDesc = com.chengyan.app.net.AdbBootstrap.describe(context)
    }
    androidx.compose.runtime.LaunchedEffect(tick) { refreshBoot() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ── ① 常驻特权状态（本页最重要的一块：它决定「关网后还有没有权限」）──
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (bootAlive) AccentSoft else Paper2,
            border = androidx.compose.foundation.BorderStroke(1.dp, if (bootAlive) Accent.copy(alpha = 0.4f) else Line2),
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (bootAlive) "●" else "○", fontSize = 12.sp, color = if (bootAlive) Ok else Ink4)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (bootAlive) "常驻特权已生效" else "常驻特权未启动",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(bootDesc, fontSize = 11.sp, color = Ink3, lineHeight = 16.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.chengyan.app.net.AdbBootstrap.ensureStarted(context, force = true)
                                }.ifBlank { "已固化：之后关 Wi-Fi / 关无线调试 / 拔线都还有权限，直到手机重启。" }
                                busy = false; tick++
                            }
                        },
                    ) { Text("固化权限", color = AccentInk) }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            // 🔴 这里以前直接调 AdbBootstrap.exec()：starter 没起来时它抛
                            //    IllegalStateException（ECONNREFUSED），Compose 协程里没人接住 →
                            //    整个 App FATAL 闪退（用户贴的堆栈就是这一行）。改成永不抛的 execSafe。
                            msg = runCatching {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    val raw = com.chengyan.app.net.AdbBootstrap.execSafe(
                                        "id -u; getprop ro.build.version.release"
                                    )
                                    val out = com.chengyan.app.net.AdbBootstrap.stripExit(raw)
                                    if (out.isBlank()) {
                                        com.chengyan.app.net.AdbBootstrap.describe(context)
                                    } else {
                                        "常驻特权可用 · uid / 版本 = " + out.lines()
                                            .filter { it.isNotBlank() }.joinToString(" / ")
                                    }
                                }
                            }.getOrElse { "测试失败：${it.message ?: it.javaClass.simpleName}" }
                            busy = false; tick++
                        }
                    }) { Text("测试命令", color = AccentInk) }
                    TextButton(enabled = !busy && bootAlive, onClick = {
                        com.chengyan.app.net.AdbBootstrap.clear(context); tick++
                    }) { Text("断开常驻", color = Ink4) }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "「常驻特权」是本 App 的 starter：借一次 adb shell，拉起一个 uid 2000 的常驻进程，" +
                "之后所有特权命令走回环 socket —— 断开 Wi-Fi、关掉无线调试、拔掉数据线都**不影响**，只有手机重启才需要重新固化一次。" +
                "（这也是 Shizuku 的做法。）",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )

        Spacer(Modifier.height(14.dp))
        // ── ①.5 通知栏配对（Shizuku 同款：系统配对码弹窗 App 读不到，反把输入框放通知栏）──
        val svcAlive = pairSvc == "searching" || pairSvc == "found" || pairSvc == "working"
        val svcColor = when (pairSvc) {
            "succeed" -> Ok
            "failed" -> Err
            "found" -> AccentInk
            "working" -> AccentInk
            "searching" -> Ink3
            else -> Ink4
        }
        val svcLabel = when (pairSvc) {
            "searching" -> "搜索中"
            "found" -> "已找到端口 $pairSvcPort"
            "working" -> "配对中"
            "succeed" -> "配对成功"
            "failed" -> "配对失败"
            else -> "未启动"
        }
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (svcAlive || pairSvc == "succeed") AccentSoft else Paper2,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                when {
                    pairSvc == "succeed" -> Ok.copy(alpha = 0.5f)
                    pairSvc == "failed" -> Err.copy(alpha = 0.5f)
                    svcAlive -> Accent.copy(alpha = 0.45f)
                    else -> Line2
                },
            ),
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("通知栏配对", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = svcColor.copy(alpha = 0.14f),
                    ) {
                        Text(
                            svcLabel, fontSize = 10.sp, color = svcColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "系统那个「6 位配对码」对话框是 systemui 的窗口，App 读不到（除非用无障碍去抓）。" +
                        "所以配对码反过来放到**通知栏**里收 —— Shizuku 就是这么做的：" +
                        "本 App 用 mDNS 自己找到配对端口，你只需把系统弹窗上的 6 位数字敲进通知栏那个输入框。",
                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "① 点「打开无线调试」→ 系统页里点「使用配对码配对设备」，别关那个弹窗\n" +
                        "② 回来点「开始配对」，下拉通知栏会看到「正在搜索 / 已找到配对服务」\n" +
                        "③ 点通知上的「输入配对码」，直接在下拉通知里敲 6 位数字\n" +
                        "④ 成功通知出现即完成：已自动连接 + 自动固化特权",
                    fontSize = 11.sp, color = Ink4, lineHeight = 17.sp,
                )
                if (pairSvcMsg.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        pairSvcMsg, fontSize = 10.sp, color = svcColor.copy(alpha = 0.9f),
                        lineHeight = 15.sp, maxLines = 6, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val i = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                        i.flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                        runCatching { context.startActivity(i) }
                            .onFailure { msg = "打不开开发者选项，请手动去 设置 › 开发者选项" }
                    }) { Text("打开无线调试", color = AccentInk) }
                    TextButton(enabled = !svcAlive, onClick = {
                        if (!com.chengyan.app.service.AdbPairingService.notificationsEnabled(context)) {
                            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            com.chengyan.app.service.AdbPairingService.start(context)
                            msg = "已开始搜索 —— 去通知栏看进度"
                        }
                    }) { Text(if (svcAlive) "搜索中…" else "开始配对", color = AccentInk) }
                    TextButton(enabled = svcAlive, onClick = {
                        com.chengyan.app.service.AdbPairingService.stop(context)
                        msg = "已停止搜索"
                    }) { Text("停止", color = Ink4) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val i = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        i.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        i.flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        runCatching { context.startActivity(i) }
                    }) { Text("通知设置", color = Ink4) }
                    if (pairSvc == "failed") {
                        TextButton(onClick = {
                            com.chengyan.app.service.AdbPairingService.start(context)
                            msg = "重新搜索…"
                        }) { Text("重试", color = AccentInk) }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        // ── ② 一键：扫描 + 连接（免手抄端口）──
        Text("步骤一：配对（一次性，需要 6 位码）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(
            "手机开发者选项 → 无线调试 → 点「使用配对码配对设备」，那个页面会显示 IP、端口和 6 位码。" +
                "先点「自动扫描」把地址端口填好，你只需要敲 6 位码。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val (pairing, connect) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.chengyan.app.net.AdbDiscovery.scan(context)
                    }
                    val p = pairing.firstOrNull()
                    if (p != null) { pairHost = p.host; pairPort = p.port.toString() }
                    val c = connect.firstOrNull()
                    if (c != null) { connHost = c.host; connPort = c.port.toString() }
                    msg = if (p != null || c != null)
                        "已发现：" + (p?.let { "配对 ${it}" } ?: "无配对端口（配对页要开着）") +
                            "；" + (c?.let { "连接 ${it}" } ?: "无连接端口") +
                            "\n地址已自动填好（走本机回环），你只需输入 6 位配对码。"
                    else "没扫到端口：确认「无线调试」页打开着、且手机 Wi-Fi 已连接（mDNS 需要）"
                    busy = false
                }
            }) { Text("自动扫描端口", color = AccentInk) }
        }
        OutlinedField("配对地址（留空 = 本机 127.0.0.1，推荐留空）", pairHost) { pairHost = it }
        OutlinedField("配对端口", pairPort) { pairPort = it }
        OutlinedField("6 位配对码", code) { code = it }
        TextButton(
            enabled = !busy && pairPort.isNotBlank() && code.length == 6,
            onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.pair(context, pairHost.trim(), pairPort.trim().toIntOrNull() ?: 0, code.trim())
                    busy = false; tick++
                }
            },
        ) { Text(if (busy) "处理中…" else "配对（成功后自动连接 + 自动固化）", color = AccentInk) }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(10.dp))
        Text("步骤二：连接（端口每次开关无线调试都会变，点下面一键）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.autoConnect(context, connHost.ifBlank { null })
                    busy = false; tick++
                }
            }) { Text("扫描并连接", color = AccentInk) }
            TextButton(enabled = !busy && connHost.isNotBlank() && connPort.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.connect(context, connHost.trim(), connPort.trim().toIntOrNull() ?: 0)
                    busy = false; tick++
                }
            }) { Text("用手填地址连接", color = AccentInk) }
        }
        OutlinedField("连接地址（可留空，自动填）", connHost) { connHost = it }
        OutlinedField("连接端口（可留空，自动扫描）", connPort) { connPort = it }
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                msg = com.chengyan.app.net.PrivilegedShell.exec("echo ok uid=$(id -u) rel=$(getprop ro.build.version.release)")
                busy = false
            }
        }) { Text("测试特权命令", color = AccentInk) }

        if (st.paired) Text(
            "已配对 · 公钥指纹 ${com.chengyan.app.net.adb.AdbKeys.fingerprint(context)}",
            fontSize = 11.sp, color = Ok, modifier = Modifier.padding(top = 8.dp),
        )
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))

        // ── ③ 控制局域网里的另一台设备（无线）──
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(12.dp))
        Text("控制另一台设备（同一局域网）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(
            "对方设备也要开「无线调试」。先在那台设备上点「使用配对码配对设备」，把它的 IP / 配对端口 / 6 位码填这里配对；" +
                "之后填它的连接端口点连接，就能在它上面执行 shell、启应用、查电量和型号。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        OutlinedField("对方 IP", remoteHost) { remoteHost = it }
        OutlinedField("对方连接端口", remotePort) { remotePort = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy && remoteHost.isNotBlank() && remotePort.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    remoteMsg = com.chengyan.app.net.AdbRemote.connect(context, remoteHost.trim(), remotePort.trim().toIntOrNull() ?: 0)
                    busy = false
                }
            }) { Text("连接对方", color = AccentInk) }
            TextButton(enabled = !busy && remoteHost.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    remoteMsg = com.chengyan.app.net.AdbRemote.shell(remoteCmd)
                    busy = false
                }
            }) { Text("在对方执行", color = AccentInk) }
            TextButton(enabled = !busy, onClick = {
                com.chengyan.app.net.AdbRemote.disconnect()
                remoteMsg = "已断开全部远程设备"
            }) { Text("断开", color = Ink4) }
        }
        OutlinedField("要在对方执行的命令", remoteCmd) { remoteCmd = it }
        val remotes = remember(remoteMsg, tick) { com.chengyan.app.net.AdbRemote.connectedTargets() }
        if (remotes.isNotEmpty()) Text("已连远程：" + remotes.joinToString(), fontSize = 11.sp, color = Ok)
        if (remoteMsg.isNotBlank()) Text(remoteMsg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))

        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 后台虚拟屏（App 自建屏 · 拉真实应用进去） ==================== */

@Composable
private fun VScreenContent(context: android.content.Context, onNavigate: (String) -> Unit = {}) {
    var tick by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    var info by remember(tick) { mutableStateOf<com.chengyan.app.net.VirtualScreenManager.Info?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 实时画面 + 屏状态（与 ZorvAI 的管理页一致：看得见、点得动）
    val vsState by com.chengyan.app.net.VirtualScreenManager.state.collectAsState()
    val frame by com.chengyan.app.net.VirtualScreenManager.frames.collectAsState()
    var frameBox by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }

    suspend fun refresh() { info = com.chengyan.app.net.VirtualScreenManager.info(context) }
    LaunchedEffect(Unit) { refresh() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "AI 在一个独立的虚拟屏上打开并操作应用，不弹到你面前、不干扰你用手机。\n" +
                "创建后按 Home 键回桌面 —— 这块屏会**浮在桌面上**（悬浮窗），你随时能看见 AI 在干什么。\n" +
                "⚠️ 刚创建的屏是**空的**（黑屏），这正常：必须往里面「启动应用」才有画面。" +
                "AI 会自己拉（virtual_screen: create → apps → launch），你也可以点下面「往屏里启动应用」手动拉一个验证。\n" +
                "建屏与截图不需要任何特权；只有「把第三方应用拉进这块屏」才需要 Shizuku / 无线调试 / USB / Root 任选其一，" +
                "不需要同时开启，也不需要无障碍服务。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(14.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Paper2, border = androidx.compose.foundation.BorderStroke(1.dp, Line2)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).background(if (info != null) AccentSoft else Ink.copy(alpha = 0.06f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                    Text("屏", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = if (info != null) AccentInk else Ink3)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (info != null) "虚拟屏运行中" else "虚拟屏未创建", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text(
                        info?.let { "displayId=${it.id} · ${it.w}x${it.h}@${it.dpi}" } ?: "点下方按钮创建",
                        fontSize = 12.sp, color = Ink3,
                    )
                    if (info != null) {
                        Text("引擎：${vsState.engine.label} · 画面：${vsState.frameSource}", fontSize = 11.sp, color = Ink4)
                    }
                    vsState.topActivity?.takeIf { it.isNotBlank() }?.let {
                        Text("当前前台：$it", fontSize = 11.sp, color = AccentInk, maxLines = 1)
                    }
                    vsState.error?.takeIf { it.isNotBlank() }?.let {
                        Text(it, fontSize = 11.sp, color = Err, lineHeight = 15.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        // 分辨率档位（对齐 ZorvAI VdisplayPrefs.SCALES）：0.5 / 0.75 / 1.0，默认 0.75。
        // 这是虚拟屏相对真机的等比缩放；densityDpi 同步缩放，否则屏里控件会挤成一团。
        var scaleSel by remember { mutableStateOf(com.chengyan.app.net.VScreenPrefs.scale(context)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("分辨率档位", fontSize = 13.sp, color = Ink2)
            Spacer(Modifier.width(12.dp))
            com.chengyan.app.net.VScreenPrefs.SCALES.forEach { sc ->
                val on = kotlin.math.abs(scaleSel - sc) < 0.01
                Surface(
                    Modifier.padding(end = 8.dp).clickable {
                        scaleSel = sc
                        com.chengyan.app.net.VScreenPrefs.setScale(context, sc)
                        msg = "已设为 ${(sc * 100).toInt()}%（下次创建生效；已建屏请先销毁再创建）"
                    },
                    shape = RoundedCornerShape(9.dp),
                    color = if (on) Accent.copy(alpha = 0.16f) else Paper2,
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (on) Accent.copy(alpha = 0.5f) else Line2),
                ) {
                    Text(
                        "${(sc * 100).toInt()}%",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        color = if (on) AccentInk else Ink2,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.material3.Button(
                enabled = !busy && info == null,
                onClick = {
                    busy = true; scope.launch {
                        runCatching { com.chengyan.app.net.VirtualScreenManager.create(context) }
                            .onSuccess { info = it; msg = "已创建：displayId=${it.id}（${it.w}x${it.h}）—— 屏里还是空的，让 AI 用 virtual_screen(launch) 把应用拉进去" }
                            .onFailure { msg = "创建失败：${it.message}" }
                        busy = false; tick++
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("创建虚拟屏", fontSize = 13.sp) }
            OutlinedButton(
                enabled = !busy && info != null,
                onClick = {
                    busy = true; scope.launch {
                        msg = runCatching { com.chengyan.app.net.VirtualScreenManager.destroy(context) }
                            .getOrElse { "销毁失败：${it.message}" }
                        refresh(); busy = false; tick++
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("销毁", color = Err) }
        }

        // ── 往屏里拉应用（这块屏是给真实应用用的，不拉就是空的） ────────────────
        //
        // 为什么必须有这个入口：VirtualDisplay 建出来是**一块空屏**（黑）。用户看到黑屏的
        // 第一反应就是「根本没有屏」。ZorvAI 的做法从来不是往屏里塞自己的界面，而是把
        // **真实应用**拉进去 —— AI 走 android_vdisplay_launch_app，人在这里手动拉一个验证。
        if (info != null) {
            var pickApps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
            var showPicker by remember { mutableStateOf(false) }
            var loadingApps by remember { mutableStateOf(false) }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                enabled = !busy && !loadingApps,
                onClick = {
                    loadingApps = true
                    scope.launch {
                        pickApps = runCatching {
                            com.chengyan.app.net.VirtualScreenManager.launchableApps(context, 200)
                        }.getOrDefault(emptyList())
                        loadingApps = false
                        if (pickApps.isEmpty()) msg = "读不到可启动应用清单（PackageManager 查询为空）"
                        else showPicker = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (loadingApps) "读取应用…" else "往屏里启动应用（让屏里有真实画面）", fontSize = 13.sp)
            }
            if (showPicker) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showPicker = false },
                    title = { Text("选择要拉进虚拟屏的应用", fontSize = 15.sp) },
                    text = {
                        Column(
                            Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())
                        ) {
                            pickApps.forEach { (label, pkg) ->
                                Text(
                                    "$label  ·  $pkg",
                                    fontSize = 12.sp,
                                    color = Ink,
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable {
                                            showPicker = false
                                            busy = true
                                            scope.launch {
                                                msg = com.chengyan.app.net.VirtualScreenManager
                                                    .launchApp(context, pkg)
                                                busy = false; tick++
                                            }
                                        }
                                        .padding(vertical = 9.dp),
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showPicker = false }) { Text("关闭") }
                    },
                )
            }
        }

        // ── 桌面悬浮窗（对齐 ZorvAI `VdisplayFloat`） ──────────────────────────
        //
        // 用户原话：「你这个是虚拟屏隐藏在他的设置界面里面，乱七八糟」。
        // ZorvAI 的「后台虚拟屏」是**系统级悬浮窗**：App 退到后台时，虚拟屏画面浮在桌面上，
        // 能拖动、右下角缩放、点按出 ✕ 收起成贴边把手。这一页里的 SurfaceView 只是
        // 「在前台时的查看器」，两者是同一块屏的两个 viewer —— 别再把浮窗做成这一页的控件。
        var floatOn by remember { mutableStateOf(com.chengyan.app.net.VScreenFloat.enabled(context)) }
        var overlayOk by remember { mutableStateOf(com.chengyan.app.net.VScreenFloat.canDrawOverlays(context)) }
        Spacer(Modifier.height(14.dp))
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = Paper2,
            border = androidx.compose.foundation.BorderStroke(1.dp, if (floatOn && overlayOk) Accent.copy(alpha = 0.35f) else Line2),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("桌面悬浮窗", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(
                            "退到后台时把这块屏浮在桌面上：可拖动、右下角缩放、点一下出 ✕ 收起成贴边把手。\n" +
                                "收起不会销毁虚拟屏 —— AI 还在里面操作，点把手就恢复。",
                            fontSize = 11.sp, color = Ink3, lineHeight = 15.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.material3.Switch(
                        checked = floatOn && overlayOk,
                        enabled = overlayOk || !floatOn,
                        onCheckedChange = { on ->
                            if (on && !overlayOk) {
                                com.chengyan.app.net.VScreenFloat.requestOverlayPermission(context)
                            } else {
                                com.chengyan.app.net.VScreenFloat.setEnabled(context, on)
                                floatOn = on
                                if (!on) msg = "已关闭悬浮窗"
                            }
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (!overlayOk) {
                    Text(
                        "缺少「显示在其他应用上层」权限，悬浮窗无法显示。",
                        fontSize = 11.sp, color = Err, lineHeight = 15.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { com.chengyan.app.net.VScreenFloat.requestOverlayPermission(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("去授予悬浮窗权限", fontSize = 12.sp, color = AccentInk) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        androidx.compose.material3.Button(
                            enabled = info != null,
                            onClick = {
                                overlayOk = com.chengyan.app.net.VScreenFloat.canDrawOverlays(context)
                                val ok = com.chengyan.app.net.VScreenFloat.show(context, force = true)
                                msg = if (ok) "悬浮窗已显示（按 Home 键回桌面能看到；它是系统级窗口，会压在桌面上）"
                                else "显示失败：没有虚拟屏或权限被拒 —— 先创建虚拟屏"
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("立即显示悬浮窗", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = {
                                com.chengyan.app.net.VScreenFloat.hide(ignorePinned = true)
                                msg = "已隐藏悬浮窗"
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("隐藏", fontSize = 12.sp, color = Ink3) }
                    }
                }
            }
        }

        // ── 特权通道矩阵：四个通道各自独立判定，任意一个可用就能跑 ──
        // 🔴 探测要起 su/Shizuku ping 进程 → 必须后台跑，组合期同步调用会 ANR
        var channels by remember { mutableStateOf<List<com.chengyan.app.net.PrivilegedShell.Status>>(emptyList()) }
        LaunchedEffect(tick) {
            channels = withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.chengyan.app.net.VirtualScreenManager.channels() }.getOrDefault(emptyList())
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("特权通道", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Spacer(Modifier.weight(1f))
            Text(
                if (channels.any { it.ready }) "任一可用即可" else "全部不可用",
                fontSize = 11.sp,
                color = if (channels.any { it.ready }) Ok else Err,
            )
        }
        Spacer(Modifier.height(8.dp))
        channels.forEach { st ->
            Surface(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clickable {
                        when (st.kind) {
                            com.chengyan.app.net.PrivilegedShell.Kind.STARTER,
                            com.chengyan.app.net.PrivilegedShell.Kind.WIRELESS_ADB,
                            com.chengyan.app.net.PrivilegedShell.Kind.USB_ADB -> onNavigate("adb")
                            com.chengyan.app.net.PrivilegedShell.Kind.SHIZUKU,
                            com.chengyan.app.net.PrivilegedShell.Kind.ROOT -> onNavigate("syscap")
                        }
                    },
                shape = RoundedCornerShape(10.dp),
                color = if (st.ready) AccentSoft else Paper2,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (st.ready) "●" else "○", fontSize = 11.sp, color = if (st.ready) Ok else Ink4)
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(st.kind.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Ink)
                        Text(st.detail, fontSize = 11.sp, color = Ink3, lineHeight = 15.sp)
                    }
                    if (!st.ready) Text("去开启 ›", fontSize = 11.sp, color = AccentInk)
                }
            }
        }
        TextButton(onClick = { tick++ }, modifier = Modifier.align(Alignment.End)) {
            Text("重新探测", fontSize = 12.sp, color = Ink3)
        }
        // ── 画面 ──
        // 应用内建屏：用真 SurfaceView 挂到 VirtualDisplay 的输出面 —— 这就是"看得见的屏"，
        // 不是缩略帧、不是文件轮询。其它引擎（Shizuku AIDL / 常驻进程）仍走缩略帧。
        if (info != null && vsState.engine == com.chengyan.app.net.VirtualScreenManager.Engine.APP) {
            Spacer(Modifier.height(14.dp))
            Text("后台屏真实画面（点按 = 在屏上点击）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Spacer(Modifier.height(6.dp))
            val iw = com.chengyan.app.net.VirtualScreenManager.frameWidth().coerceAtLeast(1)
            val ih = com.chengyan.app.net.VirtualScreenManager.frameHeight().coerceAtLeast(1)
            val ratio = (iw.toFloat() / ih.toFloat()).takeIf { it in 0.15f..6.5f } ?: 0.62f
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = androidx.compose.ui.graphics.Color.Black,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
            ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { c ->
                        android.view.SurfaceView(c).apply {
                            holder.addCallback(object : android.view.SurfaceHolder.Callback {
                                override fun surfaceCreated(h: android.view.SurfaceHolder) {
                                    com.chengyan.app.net.VirtualScreenManager.attachViewer(h.surface, "settings")
                                }

                                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {
                                    com.chengyan.app.net.VirtualScreenManager.attachViewer(h.surface, "settings")
                                }

                                override fun surfaceDestroyed(h: android.view.SurfaceHolder) {
                                    com.chengyan.app.net.VirtualScreenManager.detachViewer("settings")
                                }
                            })
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                        .onSizeChanged { frameBox = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }
                        .pointerInput(info!!.id, iw, ih) {
                            detectTapGestures { off ->
                                if (frameBox.width <= 0f || frameBox.height <= 0f) return@detectTapGestures
                                val sx = iw / frameBox.width
                                val sy = ih / frameBox.height
                                scope.launch {
                                    msg = runCatching {
                                        com.chengyan.app.net.VirtualScreenManager.tap(
                                            context, (off.x * sx).toInt(), (off.y * sy).toInt(),
                                        )
                                    }.getOrElse { "点击失败：${it.message}" }
                                }
                            }
                        },
                )
            }
            TextButton(onClick = {
                scope.launch {
                    msg = runCatching {
                        val b = withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.chengyan.app.net.AppVDisplay.screenshotPng()
                        }
                        if (b == null) "读不到画面（屏上没有内容？先用「启动应用」把 App 拉进来）"
                        else "已取帧 ${b.size / 1024} KB —— 这就是 AI 看到的画面"
                    }.getOrElse { "取帧失败：${it.message}" }
                }
            }) { Text("取一帧看看（AI 视角）", fontSize = 12.sp, color = AccentInk) }
        } else frame?.let { bmp ->
            Spacer(Modifier.height(14.dp))
            Text("实时画面（点按 = 在后台屏点击）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Spacer(Modifier.height(6.dp))
            val img = remember(bmp) { bmp.asImageBitmap() }
            Surface(
                shape = RoundedCornerShape(12.dp), color = Ink.copy(alpha = 0.04f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
            ) {
                androidx.compose.foundation.Image(
                    bitmap = img,
                    contentDescription = "后台虚拟屏实时画面",
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .onSizeChanged { frameBox = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }
                        .pointerInput(bmp) {
                            detectTapGestures { off ->
                                val fw = com.chengyan.app.net.VirtualScreenManager.frameWidth()
                                val fh = com.chengyan.app.net.VirtualScreenManager.frameHeight()
                                if (fw <= 0 || fh <= 0 || frameBox.width <= 0f) return@detectTapGestures
                                val sx = fw / frameBox.width
                                val sy = fh / frameBox.height
                                scope.launch {
                                    com.chengyan.app.net.VirtualScreenManager.tap(
                                        context, (off.x * sx).toInt(), (off.y * sy).toInt(),
                                    )
                                }
                            }
                        },
                )
            }
        }
        // 截图：验证"能不能出画面"的最快手段（AI 侧对应 virtual_screen(screenshot)，画面会直接给模型看）
        if (info != null) {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true; scope.launch {
                        msg = runCatching { com.chengyan.app.net.VirtualScreenManager.screenshot(context) }
                            .getOrElse { "截图失败：${it.message}" }
                        busy = false
                    }
                },
            ) { Text("截一张看画面", fontSize = 12.sp, color = AccentInk) }
        }
        Text(
            "也可以直接对 AI 说：「用后台虚拟屏打开微信给我抢个红包」——它会自动 create → 截图看清界面 → 点击操作。",
            fontSize = 11.sp, color = Ink4, lineHeight = 15.sp, modifier = Modifier.padding(top = 10.dp),
        )
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = Ink2, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== ADB · USB（USB Host 直连其他设备，完整 ADB） ==================== */

@Composable
private fun UsbAdbSection(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var devs by remember { mutableStateOf(listOf<String>()) }
    var cmd by remember { mutableStateOf("getprop ro.product.model; dumpsys battery | head -3") }
    var out by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }

    suspend fun scan() {
        devs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.chengyan.app.net.UsbAdbManager.devices(context)
        }
    }
    androidx.compose.runtime.LaunchedEffect(tick) { scan() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "用数据线（OTG）把本机连到**另一台**开了「USB 调试」的设备：手机、平板、电视盒子、车机、模拟器都行。" +
                "同一套 ADB 协议，能力与电脑上的 adb 一样 —— 可以在这台设备上执行 shell、启应用、查电量 / 型号 / 存储。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = { busy = true; scope.launch { scan(); busy = false } }) {
                Text("重新扫描", color = AccentInk)
            }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    devs.forEach { d -> Regex("id=(\\d+)").find(d)?.groupValues?.get(1)?.toIntOrNull()?.let {
                        com.chengyan.app.net.UsbAdbManager.requestPermission(context, it)
                    } }
                    busy = false
                    msg = "已为所有 adb 设备发起 USB 授权请求：在系统弹窗点「允许」后，再点设备连接。"
                }
            }) { Text("申请 USB 权限", color = AccentInk) }
        }

        if (devs.isEmpty()) {
            Text(
                "未发现 adb 设备。检查：① 对方设备已打开「开发者选项 › USB 调试」；" +
                    "② 数据线支持数据传输（很多充电线只有电源线）；③ 本机 OTG 已开启；④ 电脑上的 adb server 正占着该设备时会互斥。",
                fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
            )
        }
        devs.forEach { d ->
            val id = Regex("id=(\\d+)").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            SettingsRow(d, "点这里连接这台设备（对方会弹「允许 USB 调试」，点允许）") {
                if (id < 0) { msg = "设备 id 解析失败：$d"; return@SettingsRow }
                busy = true
                scope.launch {
                    msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val r = com.chengyan.app.net.UsbAdbManager.connect(context, id)
                        // 首次没权限时，connect 会发起系统授权，这里顺手再连一次给用户省一步
                        if (r.contains("已弹出系统授权框")) {
                            kotlinx.coroutines.delay(1200)
                            com.chengyan.app.net.UsbAdbManager.connect(context, id)
                        } else r
                    }
                    busy = false
                }
            }
        }

        if (com.chengyan.app.net.UsbAdbManager.connected) {
            Spacer(Modifier.height(10.dp))
            Surface(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = AccentSoft,
                border = androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.35f)),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("● 正在控制：" + com.chengyan.app.net.UsbAdbManager.targetLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text("下面所有命令都在这台被连接的设备上执行，不是本机", fontSize = 11.sp, color = Ink3)
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedField("要在这台设备上执行的命令", cmd) { cmd = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.chengyan.app.net.UsbAdbManager.shell(cmd)
                        }
                        busy = false
                    }
                }) { Text("执行", color = AccentInk) }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.chengyan.app.net.UsbAdbManager.shell("dumpsys battery | grep -E 'level|status'; getprop ro.product.model; getprop ro.build.version.release")
                        }
                        busy = false
                    }
                }) { Text("查电量/型号/系统", color = AccentInk) }
                TextButton(onClick = { com.chengyan.app.net.UsbAdbManager.close(); out = ""; msg = "已断开" }) {
                    Text("断开", color = Ink4)
                }
            }
            if (out.isNotBlank()) {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = Paper3) {
                    Text(out, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 11.sp,
                        color = Ink2, lineHeight = 16.sp,
                        modifier = Modifier.padding(10.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()))
                }
            }
        }

        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = Line2)
        Text(
            "也可以直接对 AI 说：「用数据线连的那台设备打开计算器」「查一下被连接设备的电量」——" +
                "对应工具 adb_shell 的 devices / usb_connect / usb_shell。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 插件（声明式 APK 插件） ==================== */

@androidx.compose.runtime.Composable
private fun PluginsContent(context: android.content.Context) {
    var tick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val plugins = androidx.compose.runtime.remember(tick) { com.chengyan.app.data.PluginManager.list(context) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "插件 = 普通可安装 APK，在其 AndroidManifest 的 <application> 里声明 <meta-data android:name=\"com.chengyan.plugin\" android:value=\"插件名\"/> 即成为澄言插件。点下方「安装插件 APK」走系统安装器；装完自动出现在列表。AI 可用 plugin 工具列出并启动插件。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = {
            runCatching {
                val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                    type = "application/vnd.android.package-archive"
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                }
                context.startActivity(android.content.Intent.createChooser(intent, "选择插件 APK").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }) { Text("安装插件 APK（选择文件后由系统安装器确认）", color = AccentInk) }
        Spacer(Modifier.height(8.dp))
        if (plugins.isEmpty()) Text("暂无插件", fontSize = 13.sp, color = Ink4)
        plugins.forEach { p ->
            SettingsRow(p.name, "${p.pkg} · v${p.version}") {
                runCatching { com.chengyan.app.data.PluginManager.launch(context, p.pkg) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 关于与开源许可证（全面排查） ==================== */

@androidx.compose.runtime.Composable
private fun AboutContent(context: android.content.Context) {
    val pm = context.packageManager
    val ver = runCatching { pm.getPackageInfo(context.packageName, 0) }.getOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("澄言 ChengYan", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, color = Ink)
        Text("版本 ${ver?.versionName ?: "?"}（${ver?.longVersionCode ?: 0}）", fontSize = 12.sp, color = Ink3)
        Text("原生 Android AI 伴侣 · Kotlin/Compose 构建", fontSize = 12.sp, color = Ink3)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(14.dp))
        Text("开源组件与许可证", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Spacer(Modifier.height(6.dp))
        val licenses = listOf(
            "Kotlin / kotlinx-serialization-json 1.6.3" to "Apache License 2.0",
            "Jetpack Compose（BOM 2024.05）· material3 · material-icons-extended" to "Apache License 2.0",
            "AndroidX：core-ktx 1.13.1 · lifecycle 2.7.0 · activity-compose 1.9.0 · datastore-preferences 1.1.1 · documentfile 1.0.1" to "Apache License 2.0",
            "OkHttp / okhttp-sse 4.12.0（Square）" to "Apache License 2.0",
            "Conscrypt 2.5.2（Google）" to "Apache License 2.0",
            "Shizuku API/Provider/AIDL 13.1.5（RikkaApps）" to "Apache License 2.0",
            "Bouncy Castle bcprov/bcpkix 1.70" to "Bouncy Castle License（MIT 风格）",
            "tananaev/adblib（ADB 协议参考）" to "Apache License 2.0",
            "xswl369/android-wireless-debug（无线配对 SPAKE2 参考）" to "Apache License 2.0",
            "JUnit 4.13.2" to "Eclipse Public License 1.0",
        )
        licenses.forEach { (name, lic) ->
            Text(name, fontSize = 13.sp, color = Ink)
            Text(lic, fontSize = 11.sp, color = Ink4)
            Spacer(Modifier.height(6.dp))
        }
        Text(
            "以上组件版权属其各自作者，依其许可证条款使用；完整许可证文本可在各项目仓库查阅。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}
