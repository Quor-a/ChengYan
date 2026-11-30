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
import com.chengyan.app.ui.components.SettingActionRow
import com.chengyan.app.ui.components.SettingDivider
import com.chengyan.app.ui.components.SettingNavRow
import com.chengyan.app.ui.components.SettingSwitchRow
import com.chengyan.app.ui.components.SettingsCard
import com.chengyan.app.ui.components.SettingsGroupTitle
import com.chengyan.app.ui.components.SettingsHint
import com.chengyan.app.ui.components.SettingsPrimaryButton
import com.chengyan.app.ui.components.SettingsSegTabs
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
    vm: com.chengyan.app.ui.ChatViewModel,
    config: com.chengyan.app.data.ModelConfig,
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
        "funcmodel" -> "功能模型配置"
        "syscap" -> "权限"
        "connectors" -> "连接器"
        "mcp" -> "MCP 服务"
        "skills" -> "Skills"
        "domain" -> "域名与远程访问"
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
                // 模型配置 / 外观与对话 是自带顶栏的整页，外壳不再叠一层（否则返回层级会乱）
                if (layer != "model" && layer != "prefs") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        if (layer != "main") {
                            androidx.compose.material3.IconButton(onClick = { goBackOnce() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", Modifier.size(20.dp), tint = Ink2)
                            }
                            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = Ink, modifier = Modifier.weight(1f))
                        } else {
                            Text(
                                "设置", fontWeight = FontWeight.SemiBold, fontSize = 19.sp, color = Ink,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onClose) { Text("完成", color = AccentInk) }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))

                when (layer) {
                    "main" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        SettingsGroupTitle("对话")
                        SettingsCard {
                            SettingNavRow("模型配置", "服务商、密钥、模型与参数") { stack.add("model") }
                            SettingDivider()
                            SettingNavRow("功能模型配置", "视觉 / 图片生成 / 视频生成各用哪个模型") { stack.add("funcmodel") }
                            SettingDivider()
                            SettingNavRow("外观与对话", "人格、字号主题、测试连接、备份与恢复") { stack.add("prefs") }
                        }

                        SettingsGroupTitle("能力")
                        SettingsCard {
                            SettingNavRow("权限", "权限、无障碍、Shizuku") { stack.add("syscap") }
                            SettingDivider()
                            SettingNavRow("Skills", "已装技能、市场安装、SKILL.md 全文") { stack.add("skills") }
                            SettingDivider()
                            SettingNavRow("连接器", "账号授权接入") { stack.add("connectors") }
                            SettingDivider()
                            SettingNavRow("MCP 服务", "接入 MCP 服务器，选择暴露给 AI 的工具") { stack.add("mcp") }
                            SettingDivider()
                            SettingNavRow("插件", "安装澄言插件 APK") { stack.add("plugins") }
                        }

                        SettingsGroupTitle("控制与调试")
                        SettingsCard {
                            SettingNavRow("域名与远程访问", "本机 MCP 服务、端口、域名解析、内网穿透") { stack.add("domain") }
                            SettingDivider()
                            SettingNavRow("ADB 调试", "无线配对码 + USB 直连") { stack.add("adb") }
                            SettingDivider()
                            SettingNavRow("后台虚拟屏", "AI 在独立屏上操作真实应用") { stack.add("vscreen") }
                        }

                        SettingsGroupTitle("其他")
                        SettingsCard {
                            SettingNavRow("关于与开源许可", "版本信息、开源组件") { stack.add("about") }
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                    // 模型配置 / 外观与对话：整页自带顶栏，返回逐层退回设置列表
                    "model" -> SettingsScreen(
                        config = config, vm = vm,
                        onSave = { vm.saveConfig(it) },
                        onBack = { goBackOnce() },
                        onOpenPrefs = { stack.add("prefs") },
                    )
                    "prefs" -> ChatPrefsScreen(
                        config = config, vm = vm,
                        onSave = { vm.saveConfig(it) },
                        onBack = { goBackOnce() },
                    )
                    "funcmodel" -> FunctionalModelScreen(
                        onBack = { goBackOnce() },
                        onOpenModelConfig = { stack.add("model") },
                    )
                    "skills" -> SkillsContent(context, innerBack)
                    "domain" -> DomainSettingsScreen(context, onBack = { goBackOnce() })
                    "adb" -> AdbContent(context)
                    "vscreen" -> VirtualScreenSection()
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

/** 分组标题：直接用统一组件，改样式只改 SettingsKit。 */
@Composable
private fun GroupLabel(text: String) {
    SettingsGroupTitle(text)
}

/** 列表行：统一走 SettingNavRow，保证设置内所有可点行长相一致。 */
@Composable
private fun SettingsRow(title: String, subtitle: String, onClick: () -> Unit) {
    SettingNavRow(title = title, subtitle = subtitle, onClick = onClick)
}

/* ==================== 连接器（官方 MCP 商店 + 自定义 JSON 清单，分体不合并） ==================== */

/** 连接器中心：官方 MCP 商店（完整移植 ZorvAI）为主 + 自定义 JSON 清单为辅。 */
@Composable
private fun ConnectorHub(context: android.content.Context, onClose: () -> Unit) {
    var tab by remember { mutableStateOf(0) } // 0=官方商店 1=自定义清单
    Column(Modifier.fillMaxSize()) {
        SettingsSegTabs(listOf("官方商店", "自定义清单"), tab, Modifier.padding(bottom = 10.dp)) { tab = it }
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
        SettingsHint("Streamable HTTP JSON-RPC。连接后勾选要暴露给 AI 的工具。")
        Spacer(Modifier.height(4.dp))

        // 澄言自身也是一套完整 MCP 能力源：这里按 tools/list 同款口径列出本机全部工具，
        // 不只是「连别人」，也看清自己暴露给 AI 的能力。
        var showSelfTools by remember { mutableStateOf(false) }
        val selfTools = remember(tick) {
            runCatching { com.chengyan.app.net.ToolCatalog.defs(context) }.getOrDefault(emptyList())
        }
        SettingsCard {
            SettingNavRow(
                "澄言自身能力（MCP tools/list）",
                "本机 ${selfTools.size} 个工具，AI 可直接调用；不只是连接外部 MCP",
                value = if (showSelfTools) "收起" else "展开",
            ) { showSelfTools = !showSelfTools }
            if (showSelfTools) {
                SettingDivider()
                val grouped = selfTools.groupBy { it.source }.toSortedMap()
                grouped.forEach { (source, defs) ->
                    SettingNavRow(source, defs.joinToString("、") { it.name }) {}
                    SettingDivider()
                }
            }
        }
        Spacer(Modifier.height(10.dp))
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
                            val av = remember(c.avatarPath) {
                                if (c.avatarPath.isBlank()) null
                                else runCatching { android.graphics.BitmapFactory.decodeFile(c.avatarPath) }.getOrNull()
                            }
                            if (av != null) androidx.compose.foundation.Image(remember(av) { av.asImageBitmap() }, c.name, Modifier.fillMaxSize())
                            else Text(c.name.firstOrNull()?.uppercase() ?: "M", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = if (toolCount > 0 && c.enabled) AccentInk else Ink3)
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
        Spacer(Modifier.height(10.dp))
        var showAdd by remember { mutableStateOf(false) }
        SettingsPrimaryButton("添加 MCP 服务器") { showAdd = true }
        toast?.let { Text(it, fontSize = 12.sp, color = AccentInk, modifier = Modifier.padding(top = 8.dp)) }

        if (showAdd) {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("") }
            var apiKey by remember { mutableStateOf("") }
            var hName by remember { mutableStateOf("") }
            var hValue by remember { mutableStateOf("") }
            var avatarPath by remember { mutableStateOf("") }
            val pickAvatar = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.GetContent()
            ) { uri: android.net.Uri? ->
                if (uri != null) scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val path = runCatching {
                        val dir = java.io.File(context.filesDir, "mcp_avatars").apply { mkdirs() }
                        val dst = java.io.File(dir, "mcp_${System.currentTimeMillis()}.png")
                        context.contentResolver.openInputStream(uri)?.use { input -> dst.outputStream().use { input.copyTo(it) } }
                        dst.absolutePath
                    }.getOrNull()
                    if (path != null) avatarPath = path
                }
            }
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
                                headerName = hn, headerValue = hv, avatarPath = avatarPath,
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("头像（选填）", fontSize = 12.sp, color = Ink3, modifier = Modifier.weight(1f))
                            TextButton(onClick = { pickAvatar.launch("image/*") }) { Text("选择图片", fontSize = 12.sp, color = AccentInk) }
                            if (avatarPath.isNotBlank()) TextButton(onClick = { avatarPath = "" }) { Text("清除", fontSize = 12.sp, color = Ink3) }
                        }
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
        SettingsSegTabs(listOf("无线调试", "USB 直连"), mode, Modifier.padding(bottom = 10.dp)) { mode = it }
        SettingsHint(
            if (mode == 0) "开发者选项 → 无线调试 →「使用配对码配对设备」，本页扫描后填 6 位码；配对成功即固化权限，重启前一直有效。"
            else "用数据线连另一台设备，授权后可在那台设备上执行 shell、启应用、查电量与型号。"
        )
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

/* ==================== 后台虚拟屏（ZorvAI Shower · 悬浮窗） ==================== */

@Composable
private fun VirtualScreenSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var displayId by remember { mutableStateOf<Int?>(null) }
    var videoSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var preview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }

    fun refreshState() {
        displayId = com.chengyan.app.shower.ShowerScreen.displayId()
        videoSize = com.chengyan.app.shower.ShowerScreen.videoSize()
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { refreshState() }

    Column(Modifier.fillMaxWidth()) {
        Text("后台虚拟屏", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Spacer(Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(14.dp), color = Paper2,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(8.dp).background(
                            if (displayId != null) Ok else Ink4,
                            androidx.compose.foundation.shape.CircleShape,
                        ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (displayId != null) {
                            "运行中" + (videoSize?.let { " · " + it.first + "×" + it.second } ?: "")
                        } else {
                            "未创建"
                        },
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp), color = Accent,
                        onClick = {
                            if (busy) return@Surface
                            busy = true
                            scope.launch {
                                msg = runCatching {
                                    val id = com.chengyan.app.shower.ShowerScreen.create(context)
                                    "已创建 displayId=" + id
                                }.getOrElse {
                                    val full = it.message ?: "未知错误"
                                    logText = com.chengyan.app.shower.ShowerScreen.logTail()
                                    showLog = true
                                    "创建失败：" + full.lineSequence().first().take(120)
                                }
                                busy = false
                                refreshState()
                            }
                        },
                    ) {
                        Text(
                            if (busy) "…" else if (displayId == null) "创建" else "重建",
                            fontSize = 13.sp, color = AccentInk,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        )
                    }
                    if (displayId != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp), color = Paper2,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
                            onClick = {
                                com.chengyan.app.shower.ShowerScreen.destroy(context)
                                msg = "已销毁"
                                preview = null
                                refreshState()
                            },
                        ) {
                            Text(
                                "销毁", fontSize = 13.sp, color = Ink,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp), color = Paper2,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
                            onClick = { showPicker = true },
                        ) {
                            Text(
                                "拉应用", fontSize = 13.sp, color = Ink,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
                if (displayId != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val b = com.chengyan.app.shower.ShowerScreen.screenshot()
                                        if (b == null) msg = "取帧失败：屏里没有画面"
                                        else {
                                            preview = android.graphics.BitmapFactory
                                                .decodeByteArray(b, 0, b.size)
                                            msg = "已取帧 " + (b.size / 1024) + " KB"
                                        }
                                    }.onFailure { msg = "取帧失败：" + it.message }
                                }
                            },
                        ) { Text("取一帧", fontSize = 12.sp, color = AccentInk) }
                        TextButton(
                            onClick = {
                                runCatching {
                                    com.ai.assistance.calw.os.ui.common.displays.VirtualDisplayOverlay
                                        .getInstance(context, "default").show(displayId!!)
                                    msg = ""
                                }.onFailure { msg = "显示失败：" + it.message }
                            },
                        ) { Text("显示悬浮窗", fontSize = 12.sp, color = AccentInk) }
                    }
                }
                if (preview != null) {
                    Spacer(Modifier.height(8.dp))
                    val bmp = preview!!
                    Surface(
                        shape = RoundedCornerShape(12.dp), color = Ink.copy(alpha = 0.04f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line2),
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = remember(bmp) { bmp.asImageBitmap() },
                            contentDescription = "后台虚拟屏画面",
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                        )
                    }
                }
                if (msg.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(msg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp)
                }
            }
        }

        Row {
            TextButton(
                onClick = {
                    scope.launch {
                        logText = com.chengyan.app.shower.ShowerScreen.logTail()
                        showLog = true
                    }
                },
            ) { Text("服务日志", fontSize = 12.sp, color = Ink4) }
        }
        Spacer(Modifier.height(20.dp))
    }


    if (showPicker) {
        val apps = remember { com.chengyan.app.shower.ShowerScreen.launchableApps(context) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("选择要拉进虚拟屏的应用", fontSize = 15.sp) },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(apps.size) { idx ->
                        val (label, pkg) = apps[idx]
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    showPicker = false
                                    scope.launch {
                                        msg = if (com.chengyan.app.shower.ShowerScreen.launch(context, pkg))
                                            "已把 " + label + " 拉进虚拟屏，点「取一帧」确认"
                                        else "launch 失败：" + pkg
                                    }
                                }
                                .padding(vertical = 10.dp),
                        ) {
                            Text(label, fontSize = 14.sp, color = Ink)
                            Text(pkg, fontSize = 11.sp, color = Ink4)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) { Text("关闭") }
            },
        )
    }

    if (showLog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("服务日志 /data/local/tmp/shower.log", fontSize = 14.sp) },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item {
                        Text(
                            if (logText.isBlank()) "（日志为空）" else logText,
                            fontSize = 11.sp, color = Ink2, lineHeight = 15.sp,
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            scope.launch {
                                logText = com.chengyan.app.shower.ShowerScreen.logTail()
                            }
                        },
                    ) { Text("刷新") }
                    TextButton(onClick = { showLog = false }) { Text("关闭") }
                }
            },
        )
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
        SettingsGroupTitle("应用")
        SettingsCard {
            SettingNavRow("澄言 ChengYan", "原生 Android AI 伴侣 · Kotlin / Compose", value = ver?.versionName ?: "?") {}
            SettingDivider()
            SettingNavRow("版本代码", "用于区分构建", value = (ver?.longVersionCode ?: 0).toString()) {}
            SettingDivider()
            SettingNavRow("构建指纹", "终端与自检里可见", value = runCatching { com.chengyan.app.BuildConfig.BUILD_STAMP }.getOrDefault("")) {}
        }

        SettingsGroupTitle("开源组件")
        SettingsHint("按 app/build.gradle.kts 实际依赖逐条列出；点击行可复制名称与许可证。")
        SettingsCard {
            val licenses = listOf(
                "Kotlin 标准库 / kotlinx-serialization-json 1.6.3" to "Apache-2.0",
                "Jetpack Compose BOM 2024.05 / material3 / ui / graphics" to "Apache-2.0",
                "androidx.activity:activity-compose 1.9.0" to "Apache-2.0",
                "androidx.lifecycle:runtime / viewmodel-compose 2.7.0" to "Apache-2.0",
                "androidx.datastore:datastore-preferences 1.1.1" to "Apache-2.0",
                "androidx.documentfile:documentfile 1.0.1" to "Apache-2.0",
                "material-icons-extended" to "Apache-2.0",
                "tabler-icons-android 1.1.1" to "MIT",
                "OkHttp / okhttp-sse 4.12.0 (Square)" to "Apache-2.0",
                "Conscrypt Android 2.5.2 (Google)" to "Apache-2.0",
                "Bouncy Castle bcprov / bcpkix 1.70" to "Bouncy Castle License (MIT 风格)",
                "Shizuku API / Provider / AIDL 13.1.5 (RikkaApps)" to "Apache-2.0",
                "org.json:json 20231013（仅 JVM 单测）" to "JSON License (MIT 风格)",
                "JUnit 4.13.2（仅 JVM 单测）" to "EPL-1.0",
                "Shower 客户端 / 服务端（ZorvAI 原样复制）" to "见上游项目许可证",
            )
            licenses.forEachIndexed { i, (name, lic) ->
                if (i > 0) SettingDivider()
                SettingNavRow(name, lic, onClick = {
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("license", "$name — $lic"))
                })
            }
        }

        SettingsGroupTitle("说明")
        SettingsCard {
            SettingNavRow("许可证条款", "各组件版权归其作者所有，按其许可证使用") {}
            SettingDivider()
            SettingNavRow("自研部分", "澄言原创代码与界面不继承上游品牌；移植模块按上游许可证保留署名") {}
        }
        Spacer(Modifier.height(24.dp))
    }
}
