package com.seltran.mo.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.mo.core.model.SeltranFunctionModelBinding
import com.seltran.mo.core.model.SeltranFunctionModelConfigRepository
import com.seltran.mo.core.model.SeltranFunctionType
import com.seltran.mo.data.ApiProfile
import com.seltran.mo.data.ModelConfig
import com.seltran.mo.data.SettingsStore
import com.seltran.mo.net.MediaApi
import com.seltran.mo.ui.theme.Accent
import com.seltran.mo.ui.theme.AccentInk
import com.seltran.mo.ui.theme.AccentSoft
import com.seltran.mo.ui.theme.Card
import com.seltran.mo.ui.theme.Err
import com.seltran.mo.ui.theme.Ink
import com.seltran.mo.ui.theme.Ink2
import com.seltran.mo.ui.theme.Ink3
import com.seltran.mo.ui.theme.Ink4
import com.seltran.mo.ui.theme.Line
import com.seltran.mo.ui.theme.Line2
import com.seltran.mo.ui.theme.Ok
import com.seltran.mo.ui.theme.Paper2
import kotlinx.coroutines.launch

/**
 * 功能模型配置 —— 界面结构与交互完整对齐 Seltran
 * `ui/features/settings/screens/FunctionalConfigScreen.kt`（833 行）。
 *
 * 对齐的四个部分：
 *  1. 顶部说明卡：标题 + 说明 + 分割线 + 「管理所有模型配置 ›」入口；
 *  2. 每个功能一张卡：名称、描述、当前配置行（点击展开选配置）、右侧「测试」按钮与展开箭头；
 *  3. 展开区：可选配置列表（当前项打勾；多模型的可再展开选模型）；
 *  4. 底部「全部恢复默认」+ 保存成功提示（2 秒自动消失）。
 *
 * 与 上游 的差异只在数据层，原因如实写在下方：
 *  上游 有多套 ModelConfig（每套内含模型列表），Seltran mo是「一个主配置 + 若干已保存档案」。
 *  所以「可选配置列表」= ① 跟随主模型 ② 每个已保存档案（ApiProfile）③ 自定义（填 baseUrl/key/model）。
 *  映射仍存 (useGlobal, model, baseUrl, apiKey)，与 [SeltranFunctionModelConfigRepository] 一致。
 */
@Composable
fun FunctionalModelScreen(
    onBack: () -> Unit,
    onOpenModelConfig: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { SeltranFunctionModelConfigRepository(context) }
    val store = remember { SettingsStore(context) }
    val global by store.config.collectAsState(initial = ModelConfig())
    val profiles by store.profiles.collectAsState(initial = emptyList())

    // 绑定状态：任何一次修改都会刷新它（repo 是 SharedPreferences，不是 Flow）
    var bindings by remember { mutableStateOf(repo.load()) }
    var savedHint by remember { mutableStateOf(false) }

    LaunchedEffect(savedHint) {
        if (savedHint) {
            kotlinx.coroutines.delay(2000)
            savedHint = false
        }
    }

    fun update(type: SeltranFunctionType, binding: SeltranFunctionModelBinding) {
        repo.setBinding(type, binding)
        bindings = repo.load()
        savedHint = true
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        // ── ① 顶部说明卡（对齐 上游：标题 + 说明 + 分割线 + 管理入口）──
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                shape = RoundedCornerShape(12.dp),
                color = Paper2,
                border = BorderStroke(0.4.dp, Line),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(Accent, androidx.compose.foundation.shape.CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Text("功能模型配置", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "不同用途可以分别指定模型：看图的、画图的、出视频的、写总结的可以各用各的。" +
                            "不单独指定就跟随主模型。",
                        fontSize = 12.sp, color = Ink2, lineHeight = 18.sp,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Line)
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenModelConfig() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("管理所有模型配置", fontSize = 13.sp, color = Ink)
                        Text("›", fontSize = 16.sp, color = Accent)
                    }
                }
            }
        }

        // ── ② 功能列表（视觉/生成 在前，文本在后）──
        val groups = listOf(
            "视觉与生成" to listOf(
                SeltranFunctionType.IMAGE_RECOGNITION,
                SeltranFunctionType.IMAGE_GEN,
                SeltranFunctionType.VIDEO_GEN,
                SeltranFunctionType.VIDEO_RECOGNITION,
                SeltranFunctionType.AUDIO_RECOGNITION,
                SeltranFunctionType.VIDEO_CALL,
            ),
            "文本与对话" to listOf(
                SeltranFunctionType.CHAT,
                SeltranFunctionType.SUMMARY,
                SeltranFunctionType.MEMORY,
                SeltranFunctionType.UI_CONTROL,
                SeltranFunctionType.TRANSLATION,
                SeltranFunctionType.GREP,
                SeltranFunctionType.PERSONA_INCUBATE,
            ),
        )
        groups.forEach { (title, types) ->
            item {
                Text(
                    title, fontSize = 11.sp, color = Ink3, letterSpacing = 0.6.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                )
            }
            types.forEach { type ->
                item(key = type.name) {
                    FunctionConfigCard(
                        type = type,
                        binding = bindings[type] ?: SeltranFunctionModelBinding(),
                        global = global,
                        profiles = profiles,
                        onSelect = { update(type, it) },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        // ── ③ 底部：全部恢复默认 + 保存提示（对齐 上游）──
        item {
            Spacer(Modifier.height(4.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = Card,
                border = BorderStroke(0.4.dp, Line2),
                onClick = {
                    repo.resetAll()
                    bindings = repo.load()
                    savedHint = true
                },
            ) {
                Text(
                    "全部恢复为跟随主模型", fontSize = 13.sp, color = Ink2,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            AnimatedVisibility(visible = savedHint) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text("✓", fontSize = 12.sp, color = Ok)
                    Spacer(Modifier.width(6.dp))
                    Text("已保存", fontSize = 12.sp, color = Ok)
                }
            }
        }
    }

    // onBack 参数保留给宿主（子页自己注册返回时用），此处不渲染顶栏 —— 顶栏在设置外壳统一画
    @Suppress("UNUSED_EXPRESSION")
    onBack
}

/**
 * 单个功能的配置卡（对应 上游 `FunctionConfigCard`）。
 *
 * 组成：名称 → 描述 → 当前配置行（点击展开/收起）→ 右侧「测试」→ 展开后的配置列表。
 */
@Composable
private fun FunctionConfigCard(
    type: SeltranFunctionType,
    binding: SeltranFunctionModelBinding,
    global: ModelConfig,
    profiles: List<ApiProfile>,
    onSelect: (SeltranFunctionModelBinding) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // 自定义输入框（仅在 showCustom 时使用）
    var cUrl by remember { mutableStateOf(binding.baseUrl) }
    var cKey by remember { mutableStateOf(binding.apiKey) }
    var cModel by remember { mutableStateOf(binding.model) }

    LaunchedEffect(testResult) {
        if (testResult != null) {
            kotlinx.coroutines.delay(5000)
            testResult = null
        }
    }

    val useGlobal = binding.useGlobal ||
        (binding.baseUrl.isBlank() && binding.apiKey.isBlank() && binding.model.isBlank())
    val currentModel = when {
        useGlobal -> global.model.ifBlank { "（主模型未配置）" }
        binding.model.isNotBlank() -> binding.model
        else -> "（未填模型名）"
    }
    // 生成类必须单独配置：主对话模型基本都不做生成，回落到主模型只会得到一个难懂的 400
    val generationType = type == SeltranFunctionType.IMAGE_GEN || type == SeltranFunctionType.VIDEO_GEN
    val needsOwnConfig = generationType && useGlobal

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Card,
        border = BorderStroke(0.4.dp, Line),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text(type.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink)
                Spacer(Modifier.height(2.dp))
                Text(type.desc, fontSize = 11.5.sp, color = Ink3, lineHeight = 16.sp)
                Spacer(Modifier.height(10.dp))

                // 当前配置行
                Surface(
                    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                    shape = RoundedCornerShape(8.dp),
                    color = Paper2,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (useGlobal) "当前：跟随主模型" else "当前：独立模型",
                                fontSize = 12.sp, color = Ink2,
                            )
                            Spacer(Modifier.height(1.dp))
                            Text(currentModel, fontSize = 12.5.sp, color = Ink, maxLines = 1)
                            if (needsOwnConfig) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    "需要单独指定一个生成模型，主对话模型不能用来生成",
                                    fontSize = 11.sp, color = Err, lineHeight = 15.sp,
                                )
                            }
                            testResult?.let { (ok, msg) ->
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    if (ok) "✓ $msg" else "✕ $msg",
                                    fontSize = 11.sp, color = if (ok) Ok else Err,
                                    lineHeight = 15.sp, maxLines = 2,
                                )
                            }
                        }
                        // 测试按钮（对齐 上游：真发一次请求，不是只看有没有填）
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Paper2,
                            border = BorderStroke(0.4.dp, Line2),
                            onClick = {
                                if (testing) return@Surface
                                testing = true
                                testResult = null
                                scope.launch {
                                    val ep = MediaApi.endpoint(context, type, global)
                                    val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        runCatching { MediaApi.test(type, ep) }
                                    }
                                    testResult = r.fold(
                                        { true to it.take(60) },
                                        { false to (it.message ?: "测试失败").take(60) },
                                    )
                                    testing = false
                                }
                            },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (testing) {
                                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = Accent)
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text("测试", fontSize = 11.5.sp, color = Ink2)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (expanded) "▲" else "▼", fontSize = 10.sp, color = Ink3)
                    }
                }
            }

            // 展开区：可选配置列表
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                    Text("选择配置", fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(bottom = 6.dp))

                    // ① 跟随主模型
                    SelectRow(
                        title = "跟随主模型",
                        subtitle = global.model.ifBlank { "主模型未配置" },
                        selected = useGlobal,
                        onClick = {
                            cUrl = ""; cKey = ""; cModel = ""
                            onSelect(SeltranFunctionModelBinding(useGlobal = true))
                            expanded = false
                        },
                    )
                    // ② 已保存档案
                    profiles.forEach { p ->
                        SelectRow(
                            title = p.name.ifBlank { p.model },
                            subtitle = listOf(p.model, hostOf(p.url)).filter { it.isNotBlank() }.joinToString(" · "),
                            selected = !useGlobal && binding.model == p.model && binding.baseUrl == p.url,
                            onClick = {
                                cUrl = p.url; cKey = p.key; cModel = p.model
                                onSelect(
                                    SeltranFunctionModelBinding(
                                        useGlobal = false, model = p.model, baseUrl = p.url, apiKey = p.key,
                                    ),
                                )
                                expanded = false
                            },
                        )
                    }
                    // ③ 自定义
                    SelectRow(
                        title = "自定义…",
                        subtitle = "直接用另一家的接入点（生图/视频常用）",
                        selected = !useGlobal && profiles.none { it.model == binding.model && it.url == binding.baseUrl },
                        onClick = { showCustom = !showCustom },
                    )
                    if (showCustom) {
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = cUrl, onValueChange = { cUrl = it },
                            label = { Text("Base URL", fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = cKey, onValueChange = { cKey = it },
                            label = { Text("API Key", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = cModel, onValueChange = { cModel = it },
                            label = { Text("模型名", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                if (cUrl.isBlank() || cKey.isBlank() || cModel.isBlank()) {
                                    testResult = false to "三项都要填"
                                    return@TextButton
                                }
                                onSelect(
                                    SeltranFunctionModelBinding(
                                        useGlobal = false,
                                        model = cModel.trim(),
                                        baseUrl = cUrl.trim(),
                                        apiKey = cKey.trim(),
                                    ),
                                )
                                showCustom = false
                                expanded = false
                            }) { Text("保存", fontSize = 12.sp, color = AccentInk) }
                        }
                    }
                }
            }

            HorizontalDivider(color = Line.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun SelectRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) AccentSoft else Paper2,
        border = BorderStroke(0.4.dp, if (selected) Accent.copy(alpha = 0.4f) else Line),
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Text("✓", fontSize = 12.sp, color = AccentInk)
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 12.5.sp, color = if (selected) AccentInk else Ink, maxLines = 1)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, fontSize = 11.sp, color = Ink3, maxLines = 1)
                }
            }
        }
    }
}

private fun hostOf(url: String): String =
    url.trim().removePrefix("https://").removePrefix("http://").substringBefore('/')
