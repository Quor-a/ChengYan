package com.seltran.ui.screens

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingActionRow
import com.seltran.ui.components.SettingDivider
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.components.SettingsPrimaryButton
import com.seltran.ui.components.SettingsSegTabs
import com.seltran.ui.theme.*
import com.seltran.ui.components.GlassSwitch
import com.seltran.ui.components.tapSurface
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置主页（Seltran原创）：侧边栏左下角设置图标进入。
 * 层级栈：设置主页 → 系统能力 / 连接器 / MCP，每层左上角 ← 逐层返回。
 */

@Composable
fun AppSettingsSheet(
    context: android.content.Context,
    vm: com.seltran.ui.ChatViewModel,
    config: com.seltran.data.ModelConfig,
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
        "domain" -> "域名与远程连接"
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
        // 🔴 全屏覆盖层必须自己铺一块**不透明**的磨砂底。
        //    之前这里是 Surface(color = Color.Transparent) —— 整页完全透明，
        //    底下的聊天内容从头到尾透上来：标题压在消息上、卡片之间漏出正文。
        //    用户看到的就是"很多东西都是透明"。磨砂感来自颗粒，不来自"看得见后面"。
        com.seltran.ui.theme.DialogWindowTheme()
        // 打开时的"浮现"：整页从下方 20dp 抬上来 + 淡入。
        // 对话框有自己的 window，系统不会替它做转场 —— 不写这段，设置页就是"啪"地糊上来。
        var shown by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { shown = true }
        val appear by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (shown) 1f else 0f,
            animationSpec = androidx.compose.animation.core.tween(
                260,
                easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
            ),
            label = "settingsAppear",
        )
        Surface(
            Modifier.fillMaxSize().background(Paper).frostGrain(1f)
                .graphicsLayer { alpha = appear; translationY = (1f - appear) * 20f },
            color = Color.Transparent,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 8.dp)) {
                // 顶栏：非主页时 ← 返回上一层
                // 模型配置 / 外观与对话 是自带顶栏的整页，外壳不再叠一层（否则返回层级会乱）
                if (layer != "model" && layer != "prefs") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        if (layer != "main") {
                            // 旧版是 M3 IconButton：48dp 热区 + 涟漪，落在磨砂面上是一圈脏灰。
                            // 换成统一的按压面（变暗 + 微内收），36dp 已满足触控（外层还有 8dp 间距）。
                            Box(
                                Modifier.size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .tapSurface({ goBackOnce() }, scale = 0.92f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", Modifier.size(20.dp), tint = Ink2)
                            }
                            Spacer(Modifier.width(4.dp))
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
                            SettingNavRow("插件", "安装 Seltran 插件 APK") { stack.add("plugins") }
                        }

                        SettingsGroupTitle("控制与调试")
                        SettingsCard {
                            SettingNavRow("域名与远程连接", "本机 MCP 服务、端口、域名解析、内网穿透") { stack.add("domain") }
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

/** 连接器中心：官方 MCP 商店（完整移植 上游）为主 + 自定义 JSON 清单为辅。 */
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
    val providers = remember(tick) { com.seltran.net.ConnectorManager.catalog(context) }
    val saved = remember(tick) { com.seltran.net.ConnectorManager.loadAll(context) }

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
                val ready = com.seltran.net.ConnectorManager.isReady(p, st)
                Surface(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { openId = p.id },
                    shape = RoundedCornerShape(10.dp),
                    color = Paper2,
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(38.dp).background(if (ready) AccentSoft else Paper2, RoundedCornerShape(10.dp)),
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
                        if (com.seltran.net.ConnectorManager.isCustom(context, p.id)) {
                            Text("删除", fontSize = 12.sp, color = Err, modifier = Modifier.clickable {
                                com.seltran.net.ConnectorManager.removeCustom(context, p.id); tick++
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
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = Paper2, ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("添加连接器 · 粘贴 JSON 清单", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text("schema：id/name/category/desc/auth/credentials/tools（参考内置清单格式）", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp))
                        androidx.compose.foundation.text.BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Ink, fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).border(0.4.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp).height(140.dp),
                        )
                        if (addErr.isNotBlank()) Text(addErr, fontSize = 12.sp, color = Err, modifier = Modifier.padding(top = 6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            Text("取消", fontSize = 13.sp, color = Ink3, modifier = Modifier.clickable { showAdd = false; addErr = "" }.padding(8.dp))
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                val err = com.seltran.net.ConnectorManager.addCustom(context, draft)
                                if (err == null) { showAdd = false; addErr = ""; tick++ } else addErr = err
                            }) { Text("保存", color = AccentInk) }
                        }
                    }
                }
            } else {
                Surface(
                    Modifier.fillMaxWidth().clickable { showAdd = true },
                    shape = RoundedCornerShape(10.dp), color = Paper2,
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
private fun ConnectorDetail(context: android.content.Context, p: com.seltran.net.ConnectorManager.Provider, st: com.seltran.net.ConnectorManager.Connector?, onBack: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val cur = remember(tick) { com.seltran.net.ConnectorManager.loadAll(context)[p.id] ?: com.seltran.net.ConnectorManager.Connector(id = p.id) }
    val ready = com.seltran.net.ConnectorManager.isReady(p, cur)
    val scope = rememberCoroutineScope()
    // OAuth 授权登录状态机
    var flow by remember { mutableStateOf<com.seltran.net.ConnectorManager.DeviceFlow?>(null) }
    var flowStatus by remember { mutableStateOf("") }

    fun startOauth() {
        scope.launch {
            runCatching {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val df = com.seltran.net.ConnectorManager.startDeviceFlow(p)
                    flow = df; flowStatus = "等待授权"
                    // 打开浏览器
                    runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(df.verificationUri)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    // 轮询直到结果（上限 ~3 分钟）
                    repeat((180 / df.intervalSec).coerceAtMost(60)) {
                        kotlinx.coroutines.delay(df.intervalSec * 1000L)
                        val r = com.seltran.net.ConnectorManager.pollDeviceFlow(context, p, df)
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
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = Paper2, ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).background(if (ready) AccentSoft else Paper2, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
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
                    com.seltran.net.ConnectorManager.toggleTool(context, p.id, full, !it); tick++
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
            GlassAlertDialog(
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
private fun KeyForm(context: android.content.Context, p: com.seltran.net.ConnectorManager.Provider, cur: com.seltran.net.ConnectorManager.Connector, onSaved: () -> Unit) {
    Text("凭据", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
    var draft by remember(p.id) { mutableStateOf(cur.creds.toMutableMap()) }
    p.credentials.forEach { f ->
        Text(f.label + if (f.required) " *" else "", fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 10.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = draft[f.key] ?: f.def,
            onValueChange = { draft[f.key] = it; draft = draft.toMutableMap() },
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).border(0.4.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp)) {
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
            com.seltran.net.ConnectorManager.upsert(context, cur.copy(creds = clean, enabled = true))
            onSaved()
        }) { Text("保存并启用", color = AccentInk) }
    }
}

/* ==================== MCP 服务（协议级：URL + 可选 API Key/鉴权头 → 勾选工具） ==================== */

@Composable
private fun McpContent(context: android.content.Context) {
    var tick by remember { mutableStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<com.seltran.net.McpManager.Connector?>(null) }
    val scope = rememberCoroutineScope()

    fun refresh(c: com.seltran.net.McpManager.Connector) {
        scope.launch {
            toast = "正在连接「${c.name}」…"
            val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.seltran.net.McpManager.refresh(context, c)
            }
            tick++
            val n = com.seltran.net.McpManager.toolNamesFor(context, c.id).size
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

        // Seltran自身也是一套完整 MCP 能力源：这里按 tools/list 同款口径列出本机全部工具，
        // 不只是「连别人」，也看清自己暴露给 AI 的能力。
        var showSelfTools by remember { mutableStateOf(false) }
        val selfTools = remember(tick) {
            runCatching { com.seltran.net.ToolCatalog.defs(context) }.getOrDefault(emptyList())
        }
        SettingsCard {
            SettingNavRow(
                "Seltran 自身能力（MCP tools/list）",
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
        val connectors = remember(tick) { com.seltran.net.McpManager.loadAll(context) }
        connectors.forEach { c ->
            val toolCount = runCatching { org.json.JSONArray(c.toolsJson).length() }.getOrDefault(0)
            var expanded by remember(c.id) { mutableStateOf(false) }
            Surface(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                shape = RoundedCornerShape(10.dp),
                color = Paper2,
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { if (toolCount > 0) expanded = !expanded }) {
                        Box(
                            Modifier.size(40.dp).background(if (toolCount > 0 && c.enabled) AccentSoft else Paper2, RoundedCornerShape(10.dp)),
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
                        TextButton(onClick = { editing = c }) { Text("编辑", fontSize = 13.sp, color = AccentInk) }
                        TextButton(onClick = { com.seltran.net.McpManager.delete(context, c.id); tick++ }) {
                            Text("删除", fontSize = 13.sp, color = Err)
                        }
                    }
                    if (expanded && toolCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = Line2)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { com.seltran.net.McpManager.upsert(context, c.copy(enabled = !c.enabled)); tick++ }) {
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
                                    com.seltran.net.McpManager.toolName(c.id, o.optString("name")),
                                    o.optString("name"),
                                    o.optString("description"),
                                )
                            }
                        }.getOrDefault(emptyList())
                        tools.forEach { (full, name, desc) ->
                            val on = c.enabled && !c.disabledTools.contains(full)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Checkbox(checked = on, onCheckedChange = {
                                    if (!c.enabled) com.seltran.net.McpManager.upsert(context, c.copy(enabled = true))
                                    com.seltran.net.McpManager.toggleTool(context, c.id, full, !it); tick++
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
            McpServerFormDialog(
                context = context, initial = null,
                onDismiss = { showAdd = false },
                onSave = { n, u, hn, hv, av ->
                    val nc = com.seltran.net.McpManager.Connector(
                        id = java.util.UUID.randomUUID().toString(),
                        name = n, url = u, headerName = hn, headerValue = hv, avatarPath = av,
                    )
                    com.seltran.net.McpManager.upsert(context, nc); tick++
                    refresh(nc); showAdd = false
                },
            )
        }
        editing?.let { cur ->
            McpServerFormDialog(
                context = context, initial = cur,
                onDismiss = { editing = null },
                onSave = { n, u, hn, hv, av ->
                    com.seltran.net.McpManager.upsert(
                        context,
                        cur.copy(name = n, url = u, headerName = hn, headerValue = hv, avatarPath = av),
                    )
                    tick++; editing = null
                    toast = "已保存「$n」"
                },
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun McpField(label: String, value: String, onChange: (String) -> Unit) {
    Text(label, fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 8.dp))
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).padding(10.dp)) { inner() }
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
            .background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp))
            .border(0.4.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp),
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
    val st = remember(tick) { com.seltran.net.AdbManager.state(context) }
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
    var pairSvc by remember { mutableStateOf(com.seltran.service.AdbPairingService.readStatus(context)) }
    var pairSvcMsg by remember { mutableStateOf(com.seltran.service.AdbPairingService.readMessage(context)) }
    var pairSvcPort by remember { mutableIntStateOf(com.seltran.service.AdbPairingService.readPort(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            pairSvc = com.seltran.service.AdbPairingService.readStatus(context)
            pairSvcMsg = com.seltran.service.AdbPairingService.readMessage(context)
            pairSvcPort = com.seltran.service.AdbPairingService.readPort(context)
            kotlinx.coroutines.delay(800)
        }
    }
    // 通知权限（Android 13+ 运行时权限）：没有它，配对码输入框根本不会出现
    val notifPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            com.seltran.service.AdbPairingService.start(context)
            msg = "已开始搜索配对服务 —— 去通知栏看进度"
        } else {
            msg = "配对码输入框在通知栏，必须先允许「Seltran」发送通知"
        }
    }

    suspend fun refreshBoot() {
        bootAlive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.seltran.net.AdbBootstrap.alive() }.getOrDefault(false)
        }
        bootDesc = com.seltran.net.AdbBootstrap.describe(context)
    }
    androidx.compose.runtime.LaunchedEffect(tick) { refreshBoot() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ── ① 常驻特权状态（本页最重要的一块：它决定「关网后还有没有权限」）──
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = if (bootAlive) AccentSoft else Paper2,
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
                                    com.seltran.net.AdbBootstrap.ensureStarted(context, force = true)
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
                                    val raw = com.seltran.net.AdbBootstrap.execSafe(
                                        "id -u; getprop ro.build.version.release"
                                    )
                                    val out = com.seltran.net.AdbBootstrap.stripExit(raw)
                                    if (out.isBlank()) {
                                        com.seltran.net.AdbBootstrap.describe(context)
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
                        com.seltran.net.AdbBootstrap.clear(context); tick++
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
            shape = RoundedCornerShape(10.dp),
            color = if (svcAlive || pairSvc == "succeed") AccentSoft else Paper2,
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
                        if (!com.seltran.service.AdbPairingService.notificationsEnabled(context)) {
                            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            com.seltran.service.AdbPairingService.start(context)
                            msg = "已开始搜索 —— 去通知栏看进度"
                        }
                    }) { Text(if (svcAlive) "搜索中…" else "开始配对", color = AccentInk) }
                    TextButton(enabled = svcAlive, onClick = {
                        com.seltran.service.AdbPairingService.stop(context)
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
                            com.seltran.service.AdbPairingService.start(context)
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
                        com.seltran.net.AdbDiscovery.scan(context)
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
                    msg = com.seltran.net.AdbManager.pair(context, pairHost.trim(), pairPort.trim().toIntOrNull() ?: 0, code.trim())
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
                    msg = com.seltran.net.AdbManager.autoConnect(context, connHost.ifBlank { null })
                    busy = false; tick++
                }
            }) { Text("扫描并连接", color = AccentInk) }
            TextButton(enabled = !busy && connHost.isNotBlank() && connPort.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    msg = com.seltran.net.AdbManager.connect(context, connHost.trim(), connPort.trim().toIntOrNull() ?: 0)
                    busy = false; tick++
                }
            }) { Text("用手填地址连接", color = AccentInk) }
        }
        OutlinedField("连接地址（可留空，自动填）", connHost) { connHost = it }
        OutlinedField("连接端口（可留空，自动扫描）", connPort) { connPort = it }
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                msg = com.seltran.net.PrivilegedShell.exec("echo ok uid=$(id -u) rel=$(getprop ro.build.version.release)")
                busy = false
            }
        }) { Text("测试特权命令", color = AccentInk) }

        if (st.paired) Text(
            "已配对 · 公钥指纹 ${com.seltran.net.adb.AdbKeys.fingerprint(context)}",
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
                    remoteMsg = com.seltran.net.AdbRemote.connect(context, remoteHost.trim(), remotePort.trim().toIntOrNull() ?: 0)
                    busy = false
                }
            }) { Text("连接对方", color = AccentInk) }
            TextButton(enabled = !busy && remoteHost.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    remoteMsg = com.seltran.net.AdbRemote.shell(remoteCmd)
                    busy = false
                }
            }) { Text("在对方执行", color = AccentInk) }
            TextButton(enabled = !busy, onClick = {
                com.seltran.net.AdbRemote.disconnect()
                remoteMsg = "已断开全部远程设备"
            }) { Text("断开", color = Ink4) }
        }
        OutlinedField("要在对方执行的命令", remoteCmd) { remoteCmd = it }
        val remotes = remember(remoteMsg, tick) { com.seltran.net.AdbRemote.connectedTargets() }
        if (remotes.isNotEmpty()) Text("已连远程：" + remotes.joinToString(), fontSize = 11.sp, color = Ok)
        if (remoteMsg.isNotBlank()) Text(remoteMsg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))

        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 后台虚拟屏（上游 Shower · 悬浮窗） ==================== */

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
        displayId = com.seltran.shower.ShowerScreen.displayId()
        videoSize = com.seltran.shower.ShowerScreen.videoSize()
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { refreshState() }

    Column(Modifier.fillMaxWidth()) {
        Text("后台虚拟屏", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Spacer(Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(10.dp), color = Paper2,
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
                                    val id = com.seltran.shower.ShowerScreen.create(context)
                                    "已创建 displayId=" + id
                                }.getOrElse {
                                    val full = it.message ?: "未知错误"
                                    logText = com.seltran.shower.ShowerScreen.logTail()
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
                            fontSize = 13.sp, color = OnAccent,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        )
                    }
                    if (displayId != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp), color = Paper2,
                            onClick = {
                                com.seltran.shower.ShowerScreen.destroy(context)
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
                                        val b = com.seltran.shower.ShowerScreen.screenshot()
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
                                    com.seltran.lib.ui.common.displays.VirtualDisplayOverlay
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
                        shape = RoundedCornerShape(10.dp), color = Paper2,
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
                        logText = com.seltran.shower.ShowerScreen.logTail()
                        showLog = true
                    }
                },
            ) { Text("服务日志", fontSize = 12.sp, color = Ink4) }
        }
        Spacer(Modifier.height(20.dp))
    }


    if (showPicker) {
        val apps = remember { com.seltran.shower.ShowerScreen.launchableApps(context) }
        GlassAlertDialog(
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
                                        msg = if (com.seltran.shower.ShowerScreen.launch(context, pkg))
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
        GlassAlertDialog(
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
                                logText = com.seltran.shower.ShowerScreen.logTail()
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
            com.seltran.net.UsbAdbManager.devices(context)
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
                        com.seltran.net.UsbAdbManager.requestPermission(context, it)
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
                        val r = com.seltran.net.UsbAdbManager.connect(context, id)
                        // 首次没权限时，connect 会发起系统授权，这里顺手再连一次给用户省一步
                        if (r.contains("已弹出系统授权框")) {
                            kotlinx.coroutines.delay(1200)
                            com.seltran.net.UsbAdbManager.connect(context, id)
                        } else r
                    }
                    busy = false
                }
            }
        }

        if (com.seltran.net.UsbAdbManager.connected) {
            Spacer(Modifier.height(10.dp))
            Surface(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = AccentSoft,
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("● 正在控制：" + com.seltran.net.UsbAdbManager.targetLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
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
                            com.seltran.net.UsbAdbManager.shell(cmd)
                        }
                        busy = false
                    }
                }) { Text("执行", color = AccentInk) }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.seltran.net.UsbAdbManager.shell("dumpsys battery | grep -E 'level|status'; getprop ro.product.model; getprop ro.build.version.release")
                        }
                        busy = false
                    }
                }) { Text("查电量/型号/系统", color = AccentInk) }
                TextButton(onClick = { com.seltran.net.UsbAdbManager.close(); out = ""; msg = "已断开" }) {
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

/* ==================== 插件（APK 插件架构 · v1.9.50 重做） ==================== */

@androidx.compose.runtime.Composable
private fun PluginsContent(context: android.content.Context) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var loading by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    var plugins by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<List<com.seltran.data.PluginManager.Plugin>>(emptyList())
    }
    var expandedPkg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var showDoc by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager

    // 扫描要跨进程拉每个插件的工具表，必须离开主线程（否则装了几个插件就卡一下）
    androidx.compose.runtime.LaunchedEffect(tick) {
        loading = true
        plugins = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.seltran.data.PluginManager.list(context) }.getOrDefault(emptyList())
        }
        loading = false
    }

    // 系统安装器：选 APK → 交给 PM
    val installLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            com.seltran.data.PluginManager.install(context, uri)
            tick++
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ── 概览 ──
        val active = plugins.count { it.enabled }
        val toolTotal = plugins.filter { it.enabled }.sumOf { it.toolCount }
        Surface(
            shape = RoundedCornerShape(10.dp), color = Paper3,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${plugins.size} 个插件", fontSize = 14.sp, color = Ink,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "$active 启用", fontSize = 10.sp, color = Ink3,
                        modifier = Modifier
                            .background(Card, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "$toolTotal 个工具给 AI", fontSize = 10.sp,
                        color = if (toolTotal > 0) AccentInk else Ink4,
                        modifier = Modifier
                            .background(if (toolTotal > 0) AccentSoft else Card, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    "插件是独立安装的普通 APK。声明了能力 Provider 的插件，会把自己的功能" +
                        "注册成 AI 可调用的工具（名字以 plugin_ 开头）；未声明能力层的插件只能被拉起。",
                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                )
            }
        }

        // ── 安装 ──
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Accent)
                .clickable { installLauncher.launch("application/vnd.android.package-archive") }
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Add, null, Modifier.size(17.dp), tint = OnAccent)
                Spacer(Modifier.width(6.dp))
                Text("安装插件 APK", fontSize = 14.sp, color = OnAccent, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            "选好文件后由系统安装器确认；装完回到本页自动出现。",
            fontSize = 10.sp, color = Ink4,
            modifier = Modifier.padding(top = 5.dp, start = 2.dp),
        )

        // ── 列表 ──
        SettingsGroupTitle("已安装")
        when {
            loading -> {
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("正在读取插件能力…", fontSize = 13.sp, color = Ink3)
                    }
                }
            }
            plugins.isEmpty() -> {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 18.dp)) {
                        Text("还没有装任何插件", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "插件能做的事不只是「帮你打开一个 App」——实现能力 Provider 后，" +
                                "它的功能会直接变成 AI 的工具。契约说明见下方「插件开发契约」。",
                            fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                        )
                    }
                }
            }
            else -> {
                SettingsCard {
                    plugins.forEachIndexed { i, p ->
                        if (i > 0) SettingDivider()
                        PluginRow(
                            p = p,
                            expanded = expandedPkg == p.pkg,
                            onToggleExpand = { expandedPkg = if (expandedPkg == p.pkg) "" else p.pkg },
                            onToggleEnabled = { v ->
                                com.seltran.data.PluginManager.setEnabled(context, p.pkg, v)
                                tick++
                            },
                            onLaunch = { com.seltran.data.PluginManager.launch(context, p.pkg) },
                            onUninstall = { com.seltran.data.PluginManager.uninstall(context, p.pkg) },
                        )
                    }
                }
            }
        }

        // ── 开发契约（折叠） ──
        SettingsGroupTitle("给开发者")
        SettingsCard {
            com.seltran.ui.components.ExpandableSection(
                title = "插件开发契约",
                subtitle = "三层能力：声明身份 → 暴露工具 → 可被拉起",
                trailing = if (showDoc) "收起" else "查看",
                initiallyExpanded = false,
                onToggle = { showDoc = it },
            ) {
                Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Text(
                        com.seltran.data.PluginManager.contractDoc(),
                        fontSize = 10.sp, color = Ink2, lineHeight = 16.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .background(Paper3, RoundedCornerShape(9.dp))
                            .padding(10.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.padding(horizontal = 14.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboard?.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        "plugin-contract",
                                        com.seltran.data.PluginManager.contractDoc(),
                                    ),
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("复制契约", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 一个插件条目：名称/版本/状态/能力摘要 + 启用开关；展开看工具清单与错误原因。 */
@androidx.compose.runtime.Composable
private fun PluginRow(
    p: com.seltran.data.PluginManager.Plugin,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onLaunch: () -> Unit,
    onUninstall: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggleExpand)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(34.dp).background(
                    if (p.enabled) AccentSoft else Paper3, RoundedCornerShape(10.dp),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Extension, null, Modifier.size(18.dp),
                    tint = if (p.enabled) Accent else Ink4,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        p.name, fontSize = 14.sp, color = if (p.enabled) Ink else Ink3,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (p.version.isNotBlank()) {
                        Spacer(Modifier.width(5.dp))
                        Text(p.version, fontSize = 10.sp, color = Ink4)
                    }
                }
                Text(
                    when {
                        !p.enabled -> "已停用 · 不向 AI 暴露工具"
                        !p.hasBridge -> "仅可拉起 · 未声明能力 Provider"
                        p.error.isNotBlank() -> p.error
                        p.toolCount == 0 -> "Provider 已声明但没返回工具"
                        else -> "提供 ${p.toolCount} 个工具给 AI"
                    },
                    fontSize = 11.sp,
                    color = when {
                        !p.enabled -> Ink4
                        !p.hasBridge || p.error.isNotBlank() -> AccentInk
                        else -> Ink3
                    },
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            GlassSwitch(checked = p.enabled, onCheckedChange = onToggleEnabled)
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                    .background(Paper3, RoundedCornerShape(9.dp))
                    .padding(10.dp),
            ) {
                Text(p.pkg, fontSize = 10.sp, color = Ink4, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                if (p.desc.isNotBlank()) {
                    Text(p.desc, fontSize = 11.sp, color = Ink2, lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 4.dp))
                }
                if (p.tools.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("暴露给 AI 的工具", fontSize = 10.sp, color = Ink4)
                    p.tools.forEach { t ->
                        Text(
                            "· ${t.name}",
                            fontSize = 11.sp, color = AccentInk,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        if (t.description.isNotBlank()) {
                            Text(
                                "  ${t.description}", fontSize = 10.sp, color = Ink3,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
                if (p.error.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(p.error, fontSize = 10.sp, color = AccentInk, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (p.launchIntent != null) {
                        PluginMiniBtn("打开") { onLaunch() }
                    }
                    PluginMiniBtn("卸载", destructive = true) { onUninstall() }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun PluginMiniBtn(text: String, destructive: Boolean = false, onClick: () -> Unit) {
    Text(
        text, fontSize = 11.sp,
        color = if (destructive) Err else AccentInk,
        modifier = Modifier
            .background(
                if (destructive) TintErr else AccentSoft,
                RoundedCornerShape(8.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/* ==================== 关于与开源许可证（v1.9.50 重做） ==================== */

/**
 * 一条第三方组件声明。
 *
 * [version] 单独拆出来：旧版把版本号拼进名称字符串，列表里长短不齐、版本号淹没在括号里，
 * 扫一眼根本对不齐。拆开后右侧固定列显示版本，一眼能横向比。
 * [note] 写「这份许可证要求你做什么」的一句话摘要，而不是只给个许可证名。
 * [inApk] = false 表示只在 JVM 单测里用（JUnit / org.json）——必须在界面上标注，
 * 否则用户会以为 APK 里真的打包了这些东西。
 */
private data class LibLic(
    val name: String,
    val version: String = "",
    val lic: String,
    val note: String = "",
    val inApk: Boolean = true,
)

/** 许可证要点（详情弹窗用，准确、可读；全文走官方链接）。 */
private fun licenseFull(lic: String): String = when {
    lic.startsWith("Apache-2.0") ->
        "允许商用、修改、再分发与专利授权。\n义务：保留版权声明与许可证文本，标注你修改过哪些文件。\n不提供任何担保。\n全文：apache.org/licenses/LICENSE-2.0"
    lic.startsWith("MIT") ->
        "允许任意使用、修改、分发、商用。\n义务只有一条：保留原始版权声明与许可声明。\n不提供担保。"
    lic.startsWith("EPL") ->
        "允许商用与分发。\n义务：对 EPL 覆盖代码的修改必须以 EPL 公开源码；与 GPL 不兼容。\n全文：eclipse.org/legal/epl-2.0"
    lic.startsWith("JSON") ->
        "MIT 风格，附加一条：软件不得用于 Evil（原条款措辞如此）。"
    lic.startsWith("Bouncy") ->
        "MIT 风格，允许商用与再分发，保留版权声明即可。"
    lic.startsWith("GPL-3") ->
        "强 copyleft：可商用、可修改、可再分发，但分发（含 APK）时必须提供完整对应源码，" +
            "且衍生作品同样以 GPL-3.0 授权，不得附加额外限制。商标不在授权范围内。\n" +
            "全文：gnu.org/licenses/gpl-3.0.html"
    lic.startsWith("GPL-2") ->
        "强 copyleft（第 2 版）：分发二进制须提供对应源码。\n" +
            "本项目内为 PRoot / BusyBox 等独立可执行文件，属聚合分发。\n" +
            "全文：gnu.org/licenses/old-licenses/gpl-2.0.html"
    lic.startsWith("CC BY") ->
        "允许转载、改编与商用。义务：署名原作者、附原文链接、标注是否改动。"
    lic.startsWith("X11") ->
        "X11 风格宽松许可，等同 MIT 再加一条：未经许可不得用作者名做促销。"
    lic.startsWith("保留") ->
        "名称与图标为保留商标权，不随代码许可证授权。Fork 必须改名换标。"
    else -> "按上游项目许可证使用，版权归原作者所有。"
}

/** 许可证一句话摘要（分组标题的副标题，必须短到一行放得下）。 */
private fun licenseShort(lic: String): String = when {
    lic.startsWith("Apache-2.0") -> "可商用 · 需保留版权与许可证声明"
    lic.startsWith("MIT") -> "可商用 · 只需保留版权声明"
    lic.startsWith("EPL") -> "可商用 · 改动须以 EPL 公开"
    lic.startsWith("JSON") -> "MIT 风格 · 附「不得用于 Evil」条款"
    lic.startsWith("Bouncy") -> "MIT 风格 · 保留声明即可"
    lic.startsWith("GPL-3") -> "可商用 · 分发须同样开源并给源码"
    lic.startsWith("GPL-2") -> "聚合分发的独立二进制 · 须给源码"
    lic.startsWith("CC BY") -> "可转载改编 · 须署名"
    lic.startsWith("X11") -> "宽松 · 保留声明即可"
    lic.startsWith("保留") -> "仅供标识 · 不随代码授权"
    else -> "按上游项目许可证使用"
}

@androidx.compose.runtime.Composable
private fun AboutContent(context: android.content.Context) {
    val pm = context.packageManager
    val ver = runCatching { pm.getPackageInfo(context.packageName, 0) }.getOrNull()
    val appInfo = runCatching { pm.getApplicationInfo(context.packageName, 0) }.getOrNull()
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager

    var detail by remember { mutableStateOf<LibLic?>(null) }

    val libs = remember {
        listOf(
            // ── 进 APK 的运行时依赖 ──
            LibLic("Kotlin 标准库 / kotlinx-serialization-json", "1.6.3", "Apache-2.0"),
            LibLic("Jetpack Compose BOM（material3 / ui / graphics / foundation）", "2024.05", "Apache-2.0"),
            LibLic("androidx.activity:activity-compose", "1.9.0", "Apache-2.0"),
            LibLic("androidx.lifecycle:runtime / viewmodel-compose", "2.7.0", "Apache-2.0"),
            LibLic("androidx.datastore:datastore-preferences", "1.1.1", "Apache-2.0"),
            LibLic("androidx.documentfile:documentfile", "1.0.1", "Apache-2.0"),
            LibLic("androidx.compose.material:material-icons-extended", "", "Apache-2.0"),
            LibLic("OkHttp / okhttp-sse（Square）", "4.12.0", "Apache-2.0"),
            LibLic("Conscrypt Android（Google）", "2.5.2", "Apache-2.0"),
            LibLic("Shizuku API / Provider / AIDL（RikkaApps）", "13.1.5", "Apache-2.0"),
            LibLic("tabler-icons-android", "1.1.1", "MIT"),
            LibLic("Bouncy Castle bcprov / bcpkix", "1.70", "Bouncy Castle License"),
            LibLic(
                "Shower 虚拟屏客户端（:showerclient 模块）", "", "Apache-2.0",
                note = "移植自作者另一项目 Seltran（Apache-2.0）。依 §4(b) 保留署名；" +
                    "本仓库修改了命名空间接入方式、裁剪依赖。详见 THIRD-PARTY-NOTICES.md。",
            ),
            // ── 内嵌 Linux 运行时（独立进程聚合分发，各自原协议） ──
            LibLic(
                "GNU Bash", "5.3.9", "GPL-3.0",
                note = "随 APK 以 linux_env/bash-5.3.9-r1.apk 分发。独立进程，不与应用代码链接。" +
                    "源码：ftp.gnu.org/gnu/bash/",
            ),
            LibLic(
                "PRoot loader", "", "GPL-2.0",
                note = "libproot-loader.so，无 root 用户态 chroot 的 loader。源码：github.com/termux/proot",
            ),
            LibLic(
                "Alpine Linux 根文件系统 / BusyBox", "3.24.0", "GPL-2.0",
                note = "alpine-minirootfs-3.24.0-aarch64.tar.gz，内含各包许可证见包内 /lib/apk/db/installed。" +
                    "源码：gitlab.alpinelinux.org/alpine · busybox.net",
            ),
            LibLic("musl libc（Alpine 内）", "", "MIT"),
            LibLic("ncurses / terminfo", "6.6", "X11"),
            LibLic("Mermaid", "", "MIT"),
            // ── 只在 JVM 单测里，不进 APK ──
            LibLic("JUnit", "4.13.2", "EPL-1.0", inApk = false),
            LibLic("org.json:json", "20231013", "JSON License", inApk = false),
        )
    }

    // 本项目自身授权（多协议作用域）：放在第三方组件之前，先讲清「这个 App 本身能不能用」。
    val selfScopes = remember {
        listOf(
            "应用原创代码（app/、构建脚本、技能与连接器数据）" to "GPL-3.0",
            "showerclient/ 移植模块（源自 上游）" to "Apache-2.0",
            "文档与说明（README / docs）" to "CC BY 4.0",
            "内嵌 Linux 二进制（bash / proot / Alpine）" to "各自原协议",
            "「Seltran / Seltran」名称与图标" to "保留全部权利",
        )
    }
    val groups = remember(libs) { libs.groupBy { it.lic }.toList().sortedByDescending { it.second.size } }
    val abi = remember { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }
    val inApkCount = remember(libs) { libs.count { it.inApk } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {

        // ══════════════ 品牌卡 ══════════════
        Spacer(Modifier.height(6.dp))
        Surface(
            shape = RoundedCornerShape(10.dp), color = Card,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 22.dp, horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(64.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Ink),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "S", fontSize = 28.sp, color = Paper,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("Seltran", fontSize = 19.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(3.dp))
                Text("原生 Android AI 伴侣 · Kotlin / Compose", fontSize = 12.sp, color = Ink3)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VerPill("v${ver?.versionName ?: "?"}")
                    VerPill("构建 ${ver?.longVersionCode ?: 0}")
                    VerPill(if (abi.isNotBlank()) abi else "通用")
                }
            }
        }

        // ══════════════ 构建信息 ══════════════
        SettingsGroupTitle("构建信息")
        SettingsCard {
            InfoRow("版本名称", ver?.versionName ?: "?")
            SettingDivider()
            InfoRow("版本代码", (ver?.longVersionCode ?: 0).toString())
            SettingDivider()
            InfoRow("包名", context.packageName)
            SettingDivider()
            InfoRow("目标 SDK", (appInfo?.targetSdkVersion ?: 0).toString())
            SettingDivider()
            InfoRow("设备 ABI", abi.ifBlank { "未知" })
            SettingDivider()
            // 构建指纹很长，单独一行给满宽度（旧版挤在 200dp 里被截成 "build-179607078992 commit-d3…"）
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
                Text("构建指纹", fontSize = 13.sp, color = Ink3)
                Text(
                    runCatching { com.seltran.BuildConfig.BUILD_STAMP }
                        .getOrDefault("").ifBlank { "—" },
                    fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        // ══════════════ 本项目许可（多协议作用域） ══════════════
        // 旧版从这里直接开问「多少个组件」，用户看完仍不知道「这个 App 本身我能不能用、能不能闭源分发」。
        // 先把本项目自身的作用域讲清楚，再谈第三方组件。
        SettingsGroupTitle("本项目许可")
        SettingsCard {
            selfScopes.forEachIndexed { i, pair ->
                if (i > 0) SettingDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        pair.first, fontSize = 12.sp, color = Ink2, lineHeight = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        pair.second, fontSize = 10.sp, color = AccentInk,
                        modifier = Modifier
                            .background(AccentSoft, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            SettingDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
                Text(
                    "为什么主体是 GPL-3.0 而不是 Apache-2.0",
                    fontSize = 12.sp, color = Ink2, fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "APK 内随包分发 bash 5.3.9（GPL-3.0-or-later）与 PRoot loader（GPL-2.0+），" +
                        "声明为 Apache-2.0 会与包内 GPL 组件自相矛盾；反过来 Apache-2.0 依赖可单向并入 GPLv3，" +
                        "所以 GPL-3.0 是唯一方向成立的选择。内嵌 Linux 二进制是独立进程聚合分发，不改变应用代码授权。",
                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                )
            }
        }

        // ══════════════ 开源组件 ══════════════
        SettingsGroupTitle("开源组件")
        // 概览卡：旧版这里只有一句「共 16 项，按许可证分组」，用户看完仍不知道
        // 「这些许可会不会限制我」「到底装了些什么」。用一张卡把结论先给出。
        Surface(
            shape = RoundedCornerShape(10.dp), color = Paper3,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "$inApkCount 个组件进 APK", fontSize = 13.sp,
                        color = Ink, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${groups.size} 种许可证", fontSize = 11.sp, color = Ink3,
                        modifier = Modifier
                            .background(Card, RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    "本项目为多协议授权：原创代码 GPL-3.0（分发须给源码），移植模块保留 Apache-2.0，" +
                        "内嵌 Linux 二进制按各自原协议聚合分发。依赖侧全部为宽松许可，义务只是保留声明。",
                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                )
            }
        }

        // 每种许可证一张卡：旧版把 6 组全塞进一张大卡、把 10 个 Apache 组件平铺成
        // 10 行带 › 的列表 —— 首屏就被这一坨淹没，且看不出分组边界。
        // 现在：一组一卡、默认全折叠（标题上就有数量），点开看组件。
        groups.forEach { (lic, list) ->
            Spacer(Modifier.height(8.dp))
            SettingsCard {
                com.seltran.ui.components.ExpandableSection(
                    title = lic,
                    subtitle = licenseShort(lic),
                    trailing = "${list.size} 个",
                    initiallyExpanded = false,
                ) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        list.forEach { lib ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { detail = lib }
                                    .padding(start = 18.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        lib.name, fontSize = 11.sp, color = Ink2,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        lineHeight = 16.sp,
                                    )
                                    if (!lib.inApk) {
                                        Text(
                                            "仅测试，不进 APK", fontSize = 9.sp, color = Ink4,
                                            modifier = Modifier.padding(top = 1.dp),
                                        )
                                    }
                                }
                                if (lib.version.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        lib.version, fontSize = 10.sp, color = Ink4,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ══════════════ 说明 ══════════════
        SettingsGroupTitle("说明")
        SettingsCard {
            SettingNavRow(
                "复制完整许可证清单", "把所有组件与对应许可证复制到剪贴板",
            ) {
                clipboard?.setPrimaryClip(
                    android.content.ClipData.newPlainText(
                        "licenses",
                        buildString {
                            appendLine("Seltran 上游 ${ver?.versionName ?: ""}（${context.packageName}）许可证清单")
                            appendLine()
                            appendLine("【本项目许可（多协议）】")
                            selfScopes.forEach { (scope, lic) -> appendLine("  · $scope → $lic") }
                            appendLine()
                            groups.forEach { (lic, list) ->
                                appendLine("【$lic】${licenseShort(lic)}")
                                list.forEach { l ->
                                    appendLine("  · ${l.name}${if (l.version.isNotBlank()) " ${l.version}" else ""}" +
                                        if (l.inApk) "" else "（仅测试，不进 APK）")
                                }
                                appendLine()
                            }
                            append("各组件版权归其作者所有，按其许可证使用。")
                        },
                    ),
                )
            }
            SettingDivider()
            SettingNavRow(
                "上游署名", "移植模块按上游许可证保留署名，不继承上游品牌",
            ) {
                clipboard?.setPrimaryClip(
                    android.content.ClipData.newPlainText(
                        "attribution",
                        "Seltran 上游 为独立项目；Shower 虚拟屏通道、Skills 体系等模块移植自上游开源项目，" +
                            "版权归原作者，按原许可证使用。",
                    ),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    detail?.let { d ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { detail = null }) {
            // 独立 window ⇒ 系统栏会退回 Theme.Material.Dialog 的黑，必须单独对齐；
            // 面用实体灰 + 同一层颗粒，不再是一张贴在白纸上的纸片。
            com.seltran.ui.theme.DialogWindowTheme()
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Paper3,
                modifier = Modifier.frostGrain(1f),
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(d.name, fontSize = 15.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            d.lic, fontSize = 11.sp, color = AccentInk,
                            modifier = Modifier
                                .background(AccentSoft, RoundedCornerShape(6.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                        if (d.version.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                d.version, fontSize = 11.sp, color = Ink4,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            )
                        }
                        if (!d.inApk) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "仅测试", fontSize = 10.sp, color = Ink4,
                                modifier = Modifier
                                    .background(Paper3, RoundedCornerShape(5.dp))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (d.note.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(d.note, fontSize = 12.sp, color = Ink3, lineHeight = 18.sp)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("许可证要求", fontSize = 11.sp, color = Ink4)
                    Spacer(Modifier.height(5.dp))
                    Text(licenseFull(d.lic), fontSize = 12.sp, color = Ink2, lineHeight = 20.sp)
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            clipboard?.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    "license",
                                    "${d.name}${if (d.version.isNotBlank()) " ${d.version}" else ""} — ${d.lic}",
                                ),
                            )
                        }) { Text("复制", fontSize = 13.sp, color = AccentInk) }
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = { detail = null }) {
                            Text("关闭", fontSize = 13.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

/** 品牌卡上的版本胶囊。 */
@androidx.compose.runtime.Composable
private fun VerPill(text: String) {
    Text(
        text, fontSize = 10.sp, color = Ink2,
        modifier = Modifier
            .background(Paper3, RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** 构建信息行：左标签右值（值可长，右对齐省略）。 */
@androidx.compose.runtime.Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, color = Ink, modifier = Modifier.weight(1f))
        Text(
            value.ifBlank { "—" }, fontSize = 12.sp, color = Ink3,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 200.dp),
        )
    }
}

/**
 * 文字按钮（**同名覆盖** `androidx.compose.material3.TextButton`）。
 *
 * 为什么用同名覆盖而不是改 36 处调用点：这些按钮在 ADB / 关于 / 连接器 / MCP
 * 各页里都是「执行一次动作」的次要操作，签名完全一致；改名要改 36 处，
 * 改错一个就是编译不过或者行为变化。改名字反而增加风险，所以只换实现。
 *
 * 换掉了什么（视觉上最重要的三点）：
 * 1. **不再有涟漪**：M3 TextButton 的 indication 是圆形涟漪，浅灰底上是一圈脏灰光；
 *    现在和全 App 一样按压变暗 + 0.94 内收。
 * 2. **高度 40dp → 30dp**：M3 的 40dp + 24dp 左右内边距，在一行 11sp 说明文字旁边
 *    显得像个色块；压到 30dp 后才是一句「可点的字」。
 * 3. **统一字色**：未传 color 的 `Text` 走 LocalContentColor（墨 2 / 停用墨 4），
 *    不再各自去猜 onSurfaceVariant 是哪个灰。
 */
@Composable
private fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    androidx.compose.foundation.layout.Row(
        modifier
            .heightIn(min = 30.dp)
            .clip(RoundedCornerShape(8.dp))
            .tapSurface(onClick, enabled = enabled, scale = 0.94f, layer = 0.05f)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides (if (enabled) Ink2 else Ink4),
        ) { content() }
    }
}
