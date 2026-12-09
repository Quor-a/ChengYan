@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

import com.seltran.net.ShizukuBridge

/*
 * 模型配置页 —— 界面结构与交互完整移植自（云端模式；上游 的「01 导入模型」为本地引擎专区，Seltran纯云端故自 02 起编号） 开源上游 ui/SeltranModelConfigScreen.kt（云端模式部分）
 * 与 ui/SeltranSettingsComponents.kt：
 * - 章节序号排版（ChapterLabel）：陶土色衬线序号 + 衬线标题 + 分隔线
 * - 服务商为「选择器行 + 搜索式弹窗」（ApiProviderDialogWithCustom：内置 33 家 + 自建供应商分组）
 * - 下划线字段（UnderlineField / SeltranField / ApiKeyField）
 * - 温度滑块（0..1）+ maxTokens 字段与工具轮次步进器并排 + 上下文窗口/压缩/软精简阀值
 * - 保存为预设（toProfile）+ 预设卡片（首字母头像 + 编辑/应用/删除）
 * - 模型列表弹窗：选中后回填 modelContextLength 并把 contextWindow 写为真实上下文长度
 * 视觉配色使用Seltran原创主题（暖纸 × 墨色 × 陶土橙）。
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.core.model.ApiProviderConfigs
import com.seltran.core.model.ApiProviderType
import com.seltran.core.model.SeltranCustomProvider
import com.seltran.core.model.SeltranModelConfig
import com.seltran.core.network.SeltranModelListResult
import com.seltran.data.ModelConfig
import com.seltran.net.OpenAiClient
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.theme.*
import com.seltran.ui.components.GlassSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: com.seltran.ui.ChatViewModel,
    onBack: () -> Unit,
    onOpenPrefs: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    // 本页直接编辑 上游 配置（SeltranModelConfig），保存时同步到流式客户端
    var cfg by remember { mutableStateOf(vm.seltranConfig) }
    /**
     * 编辑配置（对齐旧版 .update）：
     * ① **每次编辑即落盘** —— 旧实现只在点「保存配置」才写盘，用户选完服务商/填完 Key
     *    直接返回就全丢，聊天还在用旧配置（"内置了不接线，也不给用"）。
     * ② **Base URL 变更自动识别服务商**（detectProviderFromUrl）—— 手贴 URL 后
     *    provider 与端点脱节的断点。只在识别出**具体厂商**时覆盖；
     *    识别为通用（OPENAI_GENERIC）不抢用户显式选的厂商（如 MiMo 中转端点）。
     * ③ autoDetect=false 用于弹窗显式点选（服务商/自建供应商）—— 显式选择优先，不被识别结果翻掉。
     */
    fun update(autoDetect: Boolean = true, f: (SeltranModelConfig) -> SeltranModelConfig) {
        val old = cfg
        var c = f(old)
        if (autoDetect && c.baseUrl != old.baseUrl && c.baseUrl.isNotBlank()) {
            val detected = ApiProviderConfigs.detectProviderFromUrl(c.baseUrl)
            if (detected != ApiProviderType.OPENAI_GENERIC && detected.name != c.provider) {
                c = c.copy(provider = detected.name)
            }
        }
        cfg = c
        vm.saveSeltranConfig(c)
    }

    var isFetchingModels by remember { mutableStateOf(false) }
    var modelListResult by remember { mutableStateOf<SeltranModelListResult?>(null) }

    var showProviderDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showEditProfileDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<com.seltran.core.model.SeltranSavedProfile?>(null) }
    var editProfileName by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val profiles = vm.seltranProfiles

    val selectedProvider = ApiProviderType.fromProviderTypeId(cfg.provider) ?: ApiProviderType.OPENAI
    val selectedName = if (cfg.provider == "OTHER" && cfg.customProviderName.isNotBlank()) {
        cfg.customProviderName
    } else {
        getProviderDisplayName(selectedProvider)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            // 顶栏：返回 + 眉标 + 衬线大标题（SeltranModelConfigScreen 同款结构）
            TopAppBar(
                title = {
                    Column {
                        Text("SELTRAN · MODEL", fontSize = 11.sp, color = Ink4, letterSpacing = 0.5.sp)
                        Text("模型配置", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                actions = {
                    TextButton(onClick = onOpenPrefs) { Text("对话设置", color = AccentInk) }
                }
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp)
        ) {
            // ====== 01 我的模型（已保存档案：点按即切换使用，对标 开源上游） ======
            ChapterLabel("01", "我的模型", profiles.size.toString())
            if (profiles.isEmpty()) {
                Text(
                    "还没有保存的模型档案。在下方填好服务商 / 密钥 / 模型后，点「保存为新档案」，之后在这里点一下即可切换。",
                    style = MaterialTheme.typography.bodySmall, color = Ink3, lineHeight = 18.sp,
                )
            } else {
                profiles.forEach { profile ->
                    val inUse = profile.provider == cfg.provider && profile.model == cfg.model &&
                        profile.baseUrl == cfg.baseUrl && profile.apiKey == cfg.apiKey
                    Card(
                        onClick = { vm.applySeltranProfile(profile); cfg = vm.seltranConfig },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        colors = CardDefaults.cardColors(containerColor = if (inUse) Color(0xFFF2F3F5) else Color(0xFFF2F3F5)),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            ProviderAvatar(profile.name.ifBlank { "?" }.firstOrNull()?.uppercase() ?: "?", 34.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(profile.name, style = MaterialTheme.typography.bodyLarge)
                                    if (inUse) {
                                        Spacer(Modifier.width(8.dp))
                                        Text("使用中", fontSize = 11.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                                    }
                                }
                                Text(
                                    "${profile.provider} · ${profile.model.ifBlank { "?" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = {
                                editingProfile = profile
                                editProfileName = profile.name
                                showEditProfileDialog = true
                            }) { Icon(Icons.Filled.Edit, "编辑", Modifier.size(18.dp), tint = AccentInk) }
                            IconButton(onClick = { vm.deleteSeltranProfile(profile.id) }) {
                                Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp), tint = Err)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            androidx.compose.material3.OutlinedButton(
                onClick = { showSaveDialog = true },
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) { Text("把当前配置保存为新档案", fontSize = 14.sp, color = AccentInk) }
            Spacer(Modifier.height(18.dp))

            // ====== 02 服务商（SettingsSelectorRow + ApiProviderDialogWithCustom） ======
            ChapterLabel("02", "服务商")
            SettingsSelectorRow(
                title = "服务商",
                subtitle = "内置 32 家预设与自建供应商，点击选择",
                value = selectedName,
                onClick = { showProviderDialog = true },
            )
            Spacer(Modifier.height(18.dp))

            // ====== 02 连接 ======
            ChapterLabel("03", "连接")
            SeltranField("Base URL", cfg.baseUrl, KeyboardOptions.Default) { v -> update { c -> c.copy(baseUrl = v) } }
            Spacer(Modifier.height(12.dp))
            ApiKeyField(value = cfg.apiKey) { v -> update { c -> c.copy(apiKey = v) } }
            Text(
                "本地回环地址（localhost / 10.0.2.2）无需密钥",
                style = MaterialTheme.typography.bodySmall, color = Ink4,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
            )
            Spacer(Modifier.height(18.dp))

            // ====== 03 参数 ======
            ChapterLabel("04", "参数")
            SeltranField("模型名称 Model", cfg.model, KeyboardOptions.Default) { v -> update { c -> c.copy(model = v) } }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        if (cfg.baseUrl.isBlank()) { return@TextButton }
                        isFetchingModels = true
                        scope.launch {
                            // 先读缓存（SeltranModelConfigRepository.loadModelListCache，按 baseUrl 失效）
                            val cached = vm.seltranConfigRepo.loadModelListCache(cfg.baseUrl.trim().trimEnd('/'))
                            if (cached != null) { modelListResult = cached; isFetchingModels = false; return@launch }
                            modelListResult = com.seltran.core.network.SeltranModelListFetcher()
                                .fetch(cfg.baseUrl.trim().trimEnd('/'), cfg.apiKey)
                            (modelListResult as? SeltranModelListResult.Success)?.let {
                                vm.seltranConfigRepo.saveModelListCache(cfg.baseUrl.trim().trimEnd('/'), it)
                            }
                            isFetchingModels = false
                        }
                    },
                    enabled = !isFetchingModels && cfg.baseUrl.isNotBlank()
                ) { Text(if (isFetchingModels) "获取中…" else "获取服务端模型列表") }
                if (isFetchingModels) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.height(14.dp))

            // 温度（滑块 0..1，SeltranModelConfigScreen 同款）
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("温度", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("%.2f".format(cfg.temperature), fontSize = 13.sp, color = AccentInk, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = cfg.temperature.coerceIn(0f, 1f),
                onValueChange = { v -> update { c -> c.copy(temperature = v) } },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Paper2),
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SeltranField(
                    "输出上限 tokens", cfg.maxTokens.toString(),
                    KeyboardOptions(keyboardType = KeyboardType.Number), Modifier.weight(1f),
                ) { v -> update { c -> c.copy(maxTokens = v.toIntOrNull() ?: 65536) } }
                StepperField(
                    "工具轮次上限", cfg.maxToolRounds,
                    { v -> update { c -> c.copy(maxToolRounds = v) } }, Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "上下文窗口（输入 token 预算）：0=不限制；非 0 时按预算从最旧轮次裁剪历史，始终保留 system",
                style = MaterialTheme.typography.bodySmall, color = Ink4,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
            SeltranField(
                "上下文窗口", cfg.contextWindow.toString(),
                KeyboardOptions(keyboardType = KeyboardType.Number),
            ) { v -> update { c -> c.copy(contextWindow = v.toIntOrNull() ?: 262144) } }
            Spacer(Modifier.height(10.dp))
            Text(
                "上下文双阀值（#22）：压缩 = 达到窗口该比例时从最旧裁剪；软精简 = 就地精简超长工具输出",
                style = MaterialTheme.typography.bodySmall, color = Ink4,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SeltranField(
                    "压缩阀值 %", cfg.contextCompressThreshold.toString(),
                    KeyboardOptions(keyboardType = KeyboardType.Number), Modifier.weight(1f),
                ) { v -> update { c -> c.copy(contextCompressThreshold = (v.toIntOrNull() ?: 80).coerceIn(10, 100)) } }
                SeltranField(
                    "软精简阀值 %", cfg.contextSoftTrimThreshold.toString(),
                    KeyboardOptions(keyboardType = KeyboardType.Number), Modifier.weight(1f),
                ) { v -> update { c -> c.copy(contextSoftTrimThreshold = (v.toIntOrNull() ?: 50).coerceIn(0, 100)) } }
            }
            Spacer(Modifier.height(12.dp))
            // 云端工具调用开关（v453 补回逻辑，SeltranModelConfigScreen 同款）
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassSwitch(checked = cfg.enableTools, onCheckedChange = { v -> update { c -> c.copy(enableTools = v) } })
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("工具调用", style = MaterialTheme.typography.bodyMedium)
                    Text("关闭后模型无法调用时间/计算器/随机数等内置工具",
                        style = MaterialTheme.typography.bodySmall, color = Ink4)
                }
            }
            Spacer(Modifier.height(18.dp))

            // 保存配置（陶土强调色块，SeltranModelConfigScreen 同款）
            // 🔴 2026-12-07：去掉旧的 onSave(config.copy(url/key/model/temperature)) ——
            //    那是以**进页面时的旧 config** 为基底覆盖 ModelConfig，会把这期间在
            //    「对话设置 / ThinkingSheet」里改的 thinking/topP 等字段打回旧值。
            //    现在 update() 已即改即存，这里只需收尾确认 + 返回。
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Accent)
                    .clickable {
                        vm.saveSeltranConfig(cfg)
                        onBack()
                    }
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("保存配置", fontSize = 15.sp, color = OnAccent, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(22.dp))

        }
    }

    // ====== 服务商选择弹窗（ApiProviderDialogWithCustom 完整移植） ======
    if (showProviderDialog) {
        ApiProviderDialogWithCustom(
            currentCustomName = cfg.customProviderName,
            customProviders = vm.seltranCustomProviders,
            onDismissRequest = { showProviderDialog = false },
            onProviderSelected = { type ->
                val defaultModel = ApiProviderConfigs.getDefaultModelName(type)
                val defaultEndpoint = ApiProviderConfigs.getDefaultApiEndpoint(type)
                update(autoDetect = false) {
                    var c = it.copy(provider = type.name, customProviderName = "")
                    if (defaultModel.isNotEmpty()) c = c.copy(model = defaultModel)
                    if (defaultEndpoint.isNotEmpty()) c = c.copy(baseUrl = defaultEndpoint)
                    c
                }
                showProviderDialog = false
            },
            onCustomSelected = { cp ->
                update(autoDetect = false) {
                    it.copy(provider = "OTHER", baseUrl = cp.baseUrl, customProviderName = cp.name,
                        model = if (cp.defaultModel.isNotBlank()) cp.defaultModel else it.model)
                }
                showProviderDialog = false
            },
            onCustomSaved = { name, url, model ->
                vm.addCustomProvider(name, url, model)
            },
            onCustomDeleted = { vm.deleteCustomProvider(it) },
        )
    }

    // ====== 保存预设弹窗 ======
    if (showSaveDialog) {
        var presetName by remember { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { showSaveDialog = false },
            confirmButton = {
                Button(onClick = {
                    val name = presetName.trim().ifBlank { "预设 ${profiles.size + 1}" }
                    vm.saveSeltranProfile(name)
                    showSaveDialog = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSaveDialog = false }) { Text("取消") } },
            title = { Text("保存为预设") },
            text = {
                OutlinedTextField(value = presetName, onValueChange = { presetName = it },
                    label = { Text("预设名称") }, placeholder = { Text("如「我的 DeepSeek」") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            },
        )
    }

    // ====== 编辑预设弹窗（SeltranModelConfigScreen 同款） ======
    if (showEditProfileDialog && editingProfile != null) {
        val ep = editingProfile!!
        GlassAlertDialog(
            onDismissRequest = { showEditProfileDialog = false; editingProfile = null },
            confirmButton = {
                Button(onClick = {
                    val updated = ep.copy(name = editProfileName.trim().ifBlank { ep.name })
                    vm.seltranProfileRepo.save(updated)
                    showEditProfileDialog = false
                    editingProfile = null
                }, enabled = editProfileName.isNotBlank()) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showEditProfileDialog = false; editingProfile = null }) { Text("取消") } },
            title = { Text("编辑预设", style = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editProfileName, onValueChange = { editProfileName = it },
                        label = { Text("预设名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("服务商：${ep.provider}", style = MaterialTheme.typography.bodySmall, color = Ink4)
                    Text("模型：${ep.model.ifBlank { "未设置" }}", style = MaterialTheme.typography.bodySmall, color = Ink4)
                    Text("地址：${ep.baseUrl.ifBlank { "未设置" }}", style = MaterialTheme.typography.bodySmall, color = Ink4, maxLines = 1)
                    Text("API Key 不在此处修改，切换预设时会一并应用", style = MaterialTheme.typography.bodySmall, color = Ink4)
                }
            },
        )
    }

    // ====== 拉取结果弹窗（选中回填 modelContextLength + contextWindow，SeltranModelConfigScreen 同款） ======
    val ml = modelListResult
    if (ml != null) {
        when (ml) {
            is SeltranModelListResult.Success -> {
                GlassAlertDialog(onDismissRequest = { modelListResult = null }, confirmButton = {},
                    title = { Text("选择模型（${ml.models.size}）") },
                    text = {
                        if (ml.models.isEmpty()) Text("接入点未返回任何模型")
                        else LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                            items(ml.models) { info ->
                                TextButton(onClick = {
                                    update {
                                        // 总开关：把从 /models 接口取到的真实上下文长度写回 contextWindow，
                                        // 不再硬编码；并记入 modelContextLength 作为单次输入硬上限来源。
                                        it.copy(
                                            model = info.id,
                                            modelContextLength = info.contextLength,
                                            contextWindow = if (info.contextLength > 0) info.contextLength else it.contextWindow,
                                        )
                                    }
                                    modelListResult = null
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = if (info.contextLength > 0) "${info.id}  (ctx ${info.contextLength})" else info.id,
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Start
                                    )
                                }
                            }
                        }
                    })
            }
            is SeltranModelListResult.Error -> {
                GlassAlertDialog(onDismissRequest = { modelListResult = null },
                    confirmButton = { TextButton(onClick = { modelListResult = null }) { Text("确定") } },
                    title = { Text("拉取失败") }, text = { Text(ml.message) })
            }
        }
    }
}

/* ==================== 组件（移植自 SeltranSettingsComponents.kt，配色换Seltran主题） ==================== */

/**
 * 手机能力权限状态卡（真实数据）：列出 AI 手机工具实际用到的运行时权限的授予状态。
 * 🔴 旧版「无障碍/Shizuku」卡已删：App 未声明 AccessibilityService、也未集成 Shizuku SDK，
 *    那两张卡是纯检测型死 UI——检测了永远不会被使用的能力，即「根本不能用」。
 */
@Composable
fun SystemCapabilitySection(context: android.content.Context) {
    var states by remember { mutableStateOf(mapOf<String, Boolean>()) }
    fun refresh() {
        states = listOf(
            "短信读取" to android.Manifest.permission.READ_SMS,
            "短信发送" to android.Manifest.permission.SEND_SMS,
            "通讯录读取" to android.Manifest.permission.READ_CONTACTS,
            "通话记录读取" to android.Manifest.permission.READ_CALL_LOG,
            "电话状态" to android.Manifest.permission.READ_PHONE_STATE,
            "麦克风" to android.Manifest.permission.RECORD_AUDIO,
            "相机" to android.Manifest.permission.CAMERA,
            "精确定位" to android.Manifest.permission.ACCESS_FINE_LOCATION,
            "文件存储（旧版）" to android.Manifest.permission.READ_EXTERNAL_STORAGE,
            "媒体图片（13+）" to android.Manifest.permission.READ_MEDIA_IMAGES,
            "媒体视频（13+）" to android.Manifest.permission.READ_MEDIA_VIDEO,
            "通知（13+）" to android.Manifest.permission.POST_NOTIFICATIONS,
        ).associate { (label, p) ->
            label to (runCatching {
                context.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false))
        }
    }
    LaunchedEffect(Unit) { refresh() }

    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFF2F3F5))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---- 无障碍屏幕服务（真实能力：屏幕读取 + 全局动作） ----
            var a11yOn by remember { mutableStateOf(com.seltran.service.SeltranAccessibilityService.instance != null) }
            CapabilityRow(
                name = "屏幕服务（无障碍）",
                desc = if (a11yOn) "已启用 · AI 可读取屏幕文本并执行返回/主页"
                       else "未启用 · 启用后 AI 的 phone_screen 工具可读屏与执行全局动作",
                on = a11yOn,
                actionLabel = "去启用",
                onAction = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            androidx.compose.material3.HorizontalDivider(color = Line)
            // ---- Shizuku（真实集成：shell 级 pm grant 解锁受限权限） ----
            var shizukuOk by remember { mutableStateOf(ShizukuBridge.granted()) }
            var shizukuAvail by remember { mutableStateOf(ShizukuBridge.available()) }
            var shizukuDiag by remember { mutableStateOf(ShizukuBridge.statusLine(context)) }
            var shizukuMsg by remember { mutableStateOf<String?>(null) }
            fun refreshShizuku() {
                Thread {
                    val ok = ShizukuBridge.granted()
                    val avail = ShizukuBridge.available()
                    val diag = ShizukuBridge.statusLine(context)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        shizukuOk = ok; shizukuAvail = avail; shizukuDiag = diag
                    }
                }.start()
            }
            CapabilityRow(
                name = "Shizuku",
                desc = when {
                    shizukuOk -> "已授权 · 可一键授予短信/通话记录等受限权限\n$shizukuDiag"
                    shizukuAvail -> "已运行 · 待授权本应用\n$shizukuDiag"
                    else -> "服务未运行（已装的话打开 Shizuku 启动服务）\n$shizukuDiag"
                },
                on = shizukuOk,
                actionLabel = "去授权",
                onAction = {
                    // 🔴 绝不跳应用商店：绝大多数人早就装了 Shizuku，被丢去商店只会以为应用坏了。
                    //    统一走 authorize：已授权→空转；服务在跑→弹 Shizuku 授权框；
                    //    装了但没跑→把 Shizuku 打开；真没装→只给提示文字。
                    ShizukuBridge.authorize { st ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            shizukuMsg = when (st) {
                                ShizukuBridge.GrantState.GRANTED -> "Shizuku 已授权"
                                ShizukuBridge.GrantState.DENIED -> "你在 Shizuku 里拒绝了授权，再点一次可重试"
                                ShizukuBridge.GrantState.NEED_START -> "已打开 Shizuku：先让它启动服务（无线调试 / root），再回来点「去授权」"
                                ShizukuBridge.GrantState.NOT_INSTALLED -> "没检测到 Shizuku 应用：请先安装（shizuku.rikka.app），装完回来点「去授权」"
                            }
                            refreshShizuku()
                        }
                    }
                }
            )
            shizukuMsg?.let { msg ->
                Text(
                    msg,
                    fontSize = 11.sp,
                    color = if (shizukuOk) Ok else Ink3,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
                )
            }
            androidx.compose.material3.HorizontalDivider(color = Line)
            // ---- Root（Magisk / KernelSU / APatch）：完整能力，不是只显示一个绿点 ----
            var rootAvail by remember { mutableStateOf(com.seltran.net.RootBridge.available()) }
            var rootChecking by remember { mutableStateOf(false) }
            var rootInfo by remember { mutableStateOf("") }
            fun probeRoot() {
                rootChecking = true
                Thread {
                    val ok = com.seltran.net.RootBridge.available(force = true)
                    rootAvail = ok
                    rootInfo = if (ok) {
                        runCatching {
                            val uid = com.seltran.net.RootBridge.exec("id -u")?.trim() ?: "?"
                            val su = com.seltran.net.RootBridge.exec("which su")?.trim() ?: "未知"
                            val magisk = com.seltran.net.RootBridge.exec("magisk -V 2>/dev/null")?.trim()
                            val ksu = com.seltran.net.RootBridge.exec("ksud --version 2>/dev/null")?.trim()
                            val apatch = com.seltran.net.RootBridge.exec("apd --version 2>/dev/null")?.trim()
                            val mgr = when {
                                !magisk.isNullOrBlank() -> "Magisk $magisk"
                                !ksu.isNullOrBlank() -> "KernelSU $ksu"
                                !apatch.isNullOrBlank() -> "APatch $apatch"
                                else -> "未知 root 方案"
                            }
                            "uid=$uid · su=$su · $mgr"
                        }.getOrDefault("")
                    } else ""
                    rootChecking = false
                }.start()
            }
            LaunchedEffect(Unit) { if (rootAvail) probeRoot() }
            CapabilityRow(
                name = "Root（Magisk / KernelSU / APatch）",
                desc = when {
                    rootAvail -> "已授权 · 系统最高权限，下面全部能力可用"
                    rootChecking -> "探测中…（若弹 su 授权框请点允许）"
                    else -> "未授权或设备未 root · 点「申请授权」会触发 su 弹窗"
                },
                on = rootAvail,
                actionLabel = if (rootAvail) "重新检测" else "申请授权",
                onAction = { probeRoot() },
            )
            if (rootInfo.isNotBlank()) {
                Text(
                    rootInfo, style = MaterialTheme.typography.bodySmall, color = Ink3,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            Text(
                "Root 下可用的能力",
                style = MaterialTheme.typography.bodySmall, color = Ink4,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "静默装/卸载", "改系统设置", "读写 /data", "冻结应用",
                    "hosts / iptables", "强停应用", "备份应用数据", "pm grant 提权",
                ).forEach { cap ->
                    Text(
                        cap, fontSize = 11.sp,
                        color = if (rootAvail) AccentInk else Ink4,
                        modifier = Modifier
                            .background(if (rootAvail) AccentSoft else Paper3, RoundedCornerShape(7.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                if (rootAvail)
                    "AI 通过 root_shell 工具调用这些能力：每条命令真实以 uid=0 执行，结果原样回报。"
                else
                    "未授权时 root_shell 工具不可用；AI 会如实告知，不会假装执行成功。",
                style = MaterialTheme.typography.bodySmall, color = Ink3,
            )
            androidx.compose.material3.HorizontalDivider(color = Line)
            val grantedCount = states.count { it.value }
            Text(
                "运行时权限 · 已授予 $grantedCount / ${states.size}（由「手机能力」工具按需申请，拒绝不影响其他功能）",
                style = MaterialTheme.typography.bodySmall, color = Ink3,
            )
            // 两列状态网格：已授予用绿色 chip，未授予用纸底 chip（不再一行一个、占满整屏）
            states.entries.toList().chunked(2).forEach { pair ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    pair.forEach { (label, granted) ->
                        Row(
                            Modifier.weight(1f)
                                .background(
                                    if (granted) Ok.copy(alpha = 0.10f) else Paper3,
                                    RoundedCornerShape(8.dp),
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(6.dp).background(
                                    if (granted) Ok else Ink4,
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                label, fontSize = 12.sp,
                                color = if (granted) Ink else Ink3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (granted) "已授予" else "未授予", fontSize = 10.sp,
                                color = if (granted) Ok else Ink4,
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            androidx.compose.material3.HorizontalDivider(color = Line)

            // ── Seltran 主应用本身的自定义权限（对齐 Shizuku 的 MANAGER / API_V23）──
            // 以前设置页只列 AOSP 运行时权限，用户看不到「本应用自己声明了哪些权限、
            // 谁被授权接入」，等于声明做了但看不见。这里把声明状态、结构校验、
            // 已授权应用和撤销入口一次性摊开。
            var apiTick by remember { mutableIntStateOf(0) }
            var showHow by remember { mutableStateOf(false) }
            val apiDesc = remember(apiTick) {
                com.seltran.permission.SeltranApiPermission.describe(context)
            }
            val apiOk = remember(apiTick) {
                com.seltran.permission.SeltranApiPermission.structureOk(context)
            }
            val apiGrants = remember(apiTick) {
                com.seltran.permission.SeltranApiPermission.list(context)
            }
            CapabilityRow(
                name = "Seltran 自定义权限（主应用）",
                desc = if (apiOk) "MANAGER 签名自授 + API / API_V23 对外申请，结构与 Shizuku 一致"
                else "声明或自授状态不符，看下方逐项明细",
                on = apiOk,
                actionLabel = "刷新",
                onAction = { apiTick++ },
            )
            Text(
                apiDesc,
                fontSize = 10.sp,
                color = Ink3,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                lineHeight = 14.sp,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.TextButton(onClick = { showHow = !showHow }) {
                    Text(if (showHow) "收起接入说明" else "外部接入说明", fontSize = 11.sp, color = AccentInk)
                }
                if (apiGrants.isNotEmpty()) {
                    androidx.compose.material3.TextButton(onClick = {
                        com.seltran.permission.SeltranApiPermission.revokeAll(context)
                        apiTick++
                    }) {
                        Text("撤销全部授权 (${apiGrants.size})", fontSize = 11.sp, color = androidx.compose.ui.graphics.Color(0xFFB4232A))
                    }
                }
            }
            if (showHow) {
                Text(
                    com.seltran.permission.SeltranApiPermission.howToIntegrate(context),
                    fontSize = 10.sp,
                    color = Ink3,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    lineHeight = 14.sp,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            // ── 提醒三权限：AI 说「提醒我…」到底能不能弹出来，全看这三枚 ──
            //
            // 以前这里只给了「显示在其他应用上层」一个入口，缺了通知权限和全屏提醒两枚，
            // 用户把悬浮窗开了却发现通知栏也没有、息屏也不亮，看不出到底还差什么。
            // 现在三枚逐项列出状态，并且支持用特权 shell 一键全开（普通 App 做不到这件事）。
            var notifyTick by remember { mutableIntStateOf(0) }
            var permBusy by remember { mutableStateOf(false) }
            var permMsg by remember { mutableStateOf("") }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val notifyPerms = remember(notifyTick) {
                com.seltran.net.NotifyPermission.status(context)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("提醒权限", style = MaterialTheme.typography.bodyLarge, color = Ink)
                    Text(
                        "AI 的「提醒我…」要真的弹出来，这三枚缺一不可",
                        style = MaterialTheme.typography.bodySmall, color = Ink3,
                    )
                }
                androidx.compose.material3.TextButton(
                    onClick = {
                        if (permBusy) return@TextButton
                        permBusy = true
                        permMsg = "正在通过特权通道开启…"
                        scope.launch {
                            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.seltran.net.NotifyTools.ensurePermissions(context)
                            }
                            permMsg = r.message
                            permBusy = false
                            notifyTick++
                        }
                    },
                ) {
                    Text(if (permBusy) "开启中…" else "一键开启", color = AccentInk, fontSize = 13.sp)
                }
            }
            notifyPerms.forEach { item ->
                CapabilityRow(
                    name = item.label,
                    desc = if (item.ok) "已开启" else "未开启 · " + item.how,
                    on = item.ok,
                    actionLabel = if (item.ok) "查看" else "去开启",
                    onAction = {
                        com.seltran.net.NotifyPermission.openSettingsFor(context, item.key)
                        // 从系统设置页返回后刷新状态（返回时机不确定，延迟一次即可）
                        android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed({ notifyTick++ }, 1500L)
                    },
                )
            }
            if (permMsg.isNotBlank()) {
                Text(
                    permMsg,
                    fontSize = 10.5.sp,
                    color = if (notifyPerms.all { it.ok }) Ok else Ink3,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            // 不用等 AI：点一下立刻发一条真提醒。
            // 弹得出来 → 三通道通，问题在模型有没有调工具；弹不出来 → 就是权限/通道问题。
            // 以前用户只能靠「对 AI 说提醒我」来试，一次说不清是链路坏还是模型没调。
            androidx.compose.material3.TextButton(
                onClick = {
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.seltran.net.NotifyTools.execute(
                                context, "notify",
                                """{"title":"这是一条测试提醒","body":"能看见这张卡片，就说明系统弹窗这条链通了","mode":"popup","timeoutSec":15}""",
                            )
                        }
                    }
                },
            ) {
                Text("试一下（立刻弹一条）", color = AccentInk, fontSize = 12.sp)
            }

            // ── AI 回复完成通知：把「系统弹窗」接进对话框 ──
            // notify 是给模型调的工具；「AI 回完了」是宿主事件，模型不会为此发工具调用，
            // 所以这里给一个独立开关 + 试一下，让用户能确认这条宿主链路到底通不通。
            androidx.compose.material3.HorizontalDivider(color = Line)
            var replyMode by remember {
                mutableStateOf(com.seltran.net.ReplyCompletionNotifier.mode(context))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("AI 回复完成通知", style = MaterialTheme.typography.bodyLarge, color = Ink)
                    Text(
                        "每轮回复结束（含失败）自动弹系统弹窗；前台小卡片，后台/息屏亮屏提醒",
                        style = MaterialTheme.typography.bodySmall, color = Ink3,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.seltran.net.ReplyCompletionNotifier.Mode.values().forEach { m ->
                    androidx.compose.material3.TextButton(
                        onClick = {
                            com.seltran.net.ReplyCompletionNotifier.setMode(context, m)
                            replyMode = m
                        },
                        modifier = Modifier
                            .border(
                                width = 1.dp,
                                color = if (replyMode == m) AccentInk else Line,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .background(
                                if (replyMode == m) AccentInk.copy(alpha = 0.10f)
                                else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(8.dp),
                            ),
                    ) {
                        Text(
                            m.label,
                            color = if (replyMode == m) AccentInk else Ink3,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            Text(
                replyMode.desc,
                fontSize = 10.5.sp, color = Ink3,
                modifier = Modifier.padding(vertical = 2.dp),
            )
            androidx.compose.material3.TextButton(
                onClick = {
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.seltran.net.ReplyCompletionNotifier.preview(context)
                        }
                    }
                },
            ) {
                Text("试一下（模拟一条回复完成）", color = AccentInk, fontSize = 12.sp)
            }

            // ── 锁屏通知 / 横幅 ──
            // 这两个勾在系统「通知渠道」页里，应用不能用代码强制打开，只能如实自检 + 直接跳过去。
            // 悬浮窗卡片是窗口通道，跟它俩不是一回事，所以单独列出。
            var lockTick by remember { mutableIntStateOf(0) }
            val lock = remember(lockTick) {
                com.seltran.net.ReplyNotifier.lockscreen(context)
            }
            CapabilityRow(
                name = "锁屏通知 / 横幅",
                desc = (if (lock.ok) "已就绪 · " else "未就绪 · ") + lock.detail,
                on = lock.ok,
                actionLabel = "去开启",
                onAction = {
                    com.seltran.net.ReplyNotifier.openChannelSettings(context)
                    android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed({ lockTick++ }, 1500L)
                },
            )
            androidx.compose.material3.TextButton(
                onClick = {
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.seltran.net.ReplyNotifier.preview(context)
                        }
                        lockTick++
                    }
                },
            ) {
                Text("试一下（发一条锁屏通知）", color = AccentInk, fontSize = 12.sp)
            }
            androidx.compose.material3.HorizontalDivider(color = Line)
            CapabilityRow(
                name = "权限设置",
                desc = "前往系统设置手动管理本应用的全部权限",
                on = true,
                actionLabel = "去设置",
                onAction = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.fromParts("package", context.packageName, null)
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun CapabilityRow(
    name: String, desc: String, on: Boolean,
    actionLabel: String, onAction: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyLarge, color = Ink)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(7.dp).background(if (on) Ok else Ink4, CircleShape))
            }
            Text(desc, style = MaterialTheme.typography.bodySmall, color = Ink3)
        }
        TextButton(onClick = onAction) { Text(actionLabel, color = AccentInk, fontSize = 13.sp) }
    }
}

/**
 * 章节小标题。原来是「衬线序号 + 衬线标题」，AI 味重；现在统一成设置内的分组标题：
 * 小号无衬线、灰、无装饰线、无序号。
 */
@Composable
private fun ChapterLabel(num: String, title: String, sub: String = "") {
    SettingsGroupTitle(if (sub.isBlank()) title else "$title · $sub")
}

/**
 * 选择入口行：统一成设置内的扁平行，不再用彩色图标盒 + 高亮描边（生成式 UI 的套路）。
 * 保留原签名，所有调用点无需改动。
 */
@Composable
private fun SettingsSelectorRow(
    title: String,
    subtitle: String,
    value: String,
    onClick: () -> Unit,
) {
    SettingNavRow(title = title, subtitle = subtitle, value = value, onClick = onClick)
}

/** 下划线输入框（编辑排版风，SeltranSettingsComponents 同款） */
@Composable
private fun UnderlineField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    isSecret: Boolean = false,
    showSecret: Boolean = false,
    onToggleSecret: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(bottom = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                textStyle = TextStyle(fontSize = 15.sp, color = cs.onSurface),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Next,
                ),
                visualTransformation = if (isSecret && !showSecret) PasswordVisualTransformation() else VisualTransformation.None,
                decorationBox = { it -> if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = Ink4); it() },
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Accent),
            )
            if (isSecret) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.clickable(onClick = onToggleSecret)) {
                    Icon(
                        if (showSecret) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        "切换可见", Modifier.size(18.dp), tint = Ink4,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
    }
}

/** 普通字段（包装 UnderlineField，签名与 SeltranSettingsComponents 保持一致） */
@Composable
private fun SeltranField(
    label: String,
    value: String,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    UnderlineField(
        label = label,
        value = value,
        onValueChange = onValueChange,
        placeholder = "",
        modifier = modifier,
        numeric = keyboardOptions.keyboardType == KeyboardType.Number,
    )
}

/** 密钥字段（可切换可见，SeltranSettingsComponents 同款） */
@Composable
private fun ApiKeyField(value: String, onValueChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    UnderlineField(
        label = "API Key",
        value = value,
        onValueChange = onValueChange,
        placeholder = "sk-••••••••",
        isSecret = true,
        showSecret = visible,
        onToggleSecret = { visible = !visible },
    )
}

/** 步进器（编辑排版风，SeltranSettingsComponents 同款） */
@Composable
private fun StepperField(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(bottom = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(CircleShape).border(0.4.dp, Line, CircleShape)
                    .clickable { if (value > 0) onValueChange(value - 1) },
                contentAlignment = Alignment.Center,
            ) { Text("−", fontSize = 18.sp, color = cs.onSurface) }
            Spacer(Modifier.width(12.dp))
            Text(value.toString(), fontSize = 15.sp, color = cs.onSurface,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.widthIn(min = 20.dp), textAlign = TextAlign.Center)
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(Accent).clickable { onValueChange(value + 1) },
                contentAlignment = Alignment.Center,
            ) { Text("+", fontSize = 18.sp, color = OnAccent, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** 信息/状态展示盒（纸感，SeltranSettingsComponents 同款） */
@Composable
private fun InfoBox(text: String, tone: Color = AccentInk) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(AccentSoft).padding(12.dp),
    ) {
        Text(text, fontSize = 13.sp, color = tone, lineHeight = 18.sp)
    }
}

/** 供应商首字母头像（SeltranModelConfigScreen.ProviderAvatar，头像图片选择略） */
@Composable
private fun ProviderAvatar(mark: String, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(AccentSoft), contentAlignment = Alignment.Center) {
        Text(mark.ifBlank { "?" }, fontSize = 14.sp, color = AccentInk, fontWeight = FontWeight.SemiBold)
    }
}

/** 服务商展示名（SeltranModelConfigScreen 硬编码中文表，字符串资源改为内联） */
private fun getProviderDisplayName(provider: ApiProviderType): String =
    when (provider) {
        ApiProviderType.OPENAI -> "OpenAI"
        ApiProviderType.OPENAI_RESPONSES -> "OpenAI Responses"
        ApiProviderType.OPENAI_RESPONSES_GENERIC -> "OpenAI Responses 通用（自定义端点）"
        ApiProviderType.OPENAI_GENERIC -> "OpenAI 通用（自定义端点）"
        ApiProviderType.ANTHROPIC -> "Anthropic Claude"
        ApiProviderType.ANTHROPIC_GENERIC -> "Anthropic 通用（自定义端点）"
        ApiProviderType.GOOGLE -> "Google Gemini"
        ApiProviderType.GEMINI_GENERIC -> "Gemini 通用（自定义端点）"
        ApiProviderType.BAIDU -> "百度 文心一言"
        ApiProviderType.ALIYUN -> "阿里云 通义千问"
        ApiProviderType.XUNFEI -> "讯飞 星火认知"
        ApiProviderType.ZHIPU -> "智谱AI ChatGLM"
        ApiProviderType.BAICHUAN -> "百川大模型"
        ApiProviderType.MOONSHOT -> "月之暗面 Kimi"
        ApiProviderType.MIMO -> "小米 MiMo"
        ApiProviderType.DEEPSEEK -> "DeepSeek"
        ApiProviderType.MISTRAL -> "Mistral AI"
        ApiProviderType.SILICONFLOW -> "硅基流动"
        ApiProviderType.IFLOW -> "iFlow"
        ApiProviderType.OPENROUTER -> "OpenRouter"
        ApiProviderType.FOUR_ROUTER -> "4Router"
        ApiProviderType.NOUS_PORTAL -> "Nous Portal"
        ApiProviderType.INFINIAI -> "无问芯穹"
        ApiProviderType.ALIPAY_BAILING -> "支付宝百灵"
        ApiProviderType.DOUBAO -> "豆包（火山）"
        ApiProviderType.NVIDIA -> "NVIDIA NIM"
        ApiProviderType.LMSTUDIO -> "LM Studio 本地"
        ApiProviderType.OLLAMA -> "Ollama 本地"
        ApiProviderType.OPENAI_LOCAL -> "OpenAI 兼容本地"
        ApiProviderType.MNN -> "MNN 本地引擎"
        ApiProviderType.LLAMA_CPP -> "llama.cpp 本地引擎"
        ApiProviderType.PPINFRA -> "派欧云"
        ApiProviderType.NOVITA -> "Novita AI"
        ApiProviderType.OPENCODE_GO -> "OpenCode Go"
        ApiProviderType.OTHER -> "其他供应商（自定义端点）"
    }

/**
 * 服务商选择弹窗 —— 完整移植自 SeltranModelConfigScreen.ApiProviderDialogWithCustom：
 * 搜索框 + 自建供应商分组（首字母头像 + 删除）+ 内置 33 家列表 + 「添加供应商」表单。
 */
@Composable
private fun ApiProviderDialogWithCustom(
    currentCustomName: String,
    customProviders: List<SeltranCustomProvider>,
    onDismissRequest: () -> Unit,
    onProviderSelected: (ApiProviderType) -> Unit,
    onCustomSelected: (SeltranCustomProvider) -> Unit,
    onCustomSaved: (name: String, url: String, model: String) -> Unit,
    onCustomDeleted: (String) -> Unit,
) {
    val builtIn = remember {
        ApiProviderType.values().filter {
            it != ApiProviderType.OTHER && it != ApiProviderType.MNN && it != ApiProviderType.LLAMA_CPP
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var showCustomForm by remember { mutableStateOf(false) }

    val filtered = remember(searchQuery) {
        if (searchQuery.isEmpty()) builtIn
        else builtIn.filter {
            getProviderDisplayName(it).contains(searchQuery, ignoreCase = true) || it.name.contains(searchQuery, ignoreCase = true)
        }
    }
    val filteredCustom = remember(searchQuery, customProviders) {
        if (searchQuery.isEmpty()) customProviders
        else customProviders.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    if (showCustomForm) {
        var cName by remember { mutableStateOf("") }
        var cUrl by remember { mutableStateOf("") }
        var cModel by remember { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { showCustomForm = false },
            confirmButton = {
                Button(enabled = cName.trim().isNotEmpty() && cUrl.trim().isNotEmpty(), onClick = {
                    onCustomSaved(cName.trim(), cUrl.trim(), cModel.trim())
                    onCustomSelected(SeltranCustomProvider(name = cName.trim(), baseUrl = cUrl.trim(), defaultModel = cModel.trim()))
                    showCustomForm = false
                }) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { showCustomForm = false }) { Text("取消") } },
            title = { Text("添加供应商", style = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProviderAvatar(cName.firstOrNull()?.uppercase() ?: "+", 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("保存后出现在供应商列表，点击即回填其端点与默认模型", fontSize = 12.sp, color = Ink4)
                    }
                    OutlinedTextField(value = cName, onValueChange = { cName = it },
                        label = { Text("名称") }, placeholder = { Text("如「我的私有服务」") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = cUrl, onValueChange = { cUrl = it },
                        label = { Text("Base URL（不含 /chat/completions）") },
                        placeholder = { Text("https://api.example.com/v1") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = cModel, onValueChange = { cModel = it },
                        label = { Text("默认模型（可空）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
        )
    } else {
        GlassAlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = {
                TextButton(onClick = { showCustomForm = true }) {
                    Icon(Icons.Filled.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加供应商")
                }
            },
            dismissButton = { TextButton(onClick = onDismissRequest) { Text("取消") } },
            title = { Text("选择服务商") },
            text = {
                Column {
                    OutlinedTextField(
                        value = searchQuery, onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索服务商…", style = MaterialTheme.typography.bodySmall) },
                        singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        shape = RoundedCornerShape(8.dp),
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) IconButton({ searchQuery = "" }, Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Clear, null)
                            }
                        },
                    )
                    // 🔴 不能用 weight(1f)：GlassAlertDialog 的 text 槽外面包着 verticalScroll
                    //    （内容按无限高测量），Column 里的权重子项会塌成 0 高 ——
                    //    整个内置服务商列表不渲染 = 「服务商选择有问题，旧版能选」。
                    //    改成纯 heightIn 上限约束（与「选择模型」弹窗同款），列表自己滚。
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        if (filteredCustom.isNotEmpty()) {
                            item {
                                Text("我的供应商", style = MaterialTheme.typography.labelMedium, color = AccentInk,
                                    modifier = Modifier.padding(vertical = 4.dp))
                            }
                            items(filteredCustom) { cp ->
                                Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    .clickable { onCustomSelected(cp) }, shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)) {
                                    Row(Modifier.padding(vertical = 12.dp, horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        ProviderAvatar(cp.name.firstOrNull()?.uppercase() ?: "?", 32.dp)
                                        Spacer(Modifier.width(16.dp))
                                        Column {
                                            Text(cp.name, style = MaterialTheme.typography.bodyLarge)
                                            Text(cp.baseUrl, style = MaterialTheme.typography.bodySmall,
                                                color = Ink3, maxLines = 1)
                                        }
                                        Spacer(Modifier.weight(1f))
                                        IconButton(onClick = { onCustomDeleted(cp.id) }) {
                                            Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = Err)
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Text("内置服务商", style = MaterialTheme.typography.labelMedium, color = AccentInk,
                                modifier = Modifier.padding(vertical = 4.dp))
                        }
                        items(filtered) { pt ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .clickable { onProviderSelected(pt) }
                                    .padding(vertical = 12.dp, horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(getProviderDisplayName(pt), style = MaterialTheme.typography.bodyLarge)
                                    ApiProviderConfigs.getDefaultApiEndpoint(pt).takeIf { it.isNotBlank() }?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = Ink3, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
    }
}
