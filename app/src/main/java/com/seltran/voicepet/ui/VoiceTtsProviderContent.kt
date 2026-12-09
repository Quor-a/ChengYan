package com.seltran.voicepet.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingActionRow
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.components.SettingsPrimaryButton
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.voicepet.core.CloudCustomVoice
import com.seltran.voicepet.core.CloudTts
import com.seltran.voicepet.core.CloudTtsCatalog
import com.seltran.voicepet.core.TtsPrefs
import com.seltran.voicepet.core.TtsProviderConfig
import com.seltran.voicepet.core.TtsProviderDef
import com.seltran.voicepet.core.TtsProviderPrefs
import com.seltran.voicepet.core.TtsProviders
import kotlinx.coroutines.launch

/**
 * 云端 TTS 服务商配置页 —— 原样对齐旧版的结构：
 * 服务商（13 家）→ 该服务商参数（动态字段）→ 音色 → 输出格式 → 流式 → 风格标签
 * → 自定义音色（设计/复刻）→ 语音克隆 → 试听。
 *
 * 这不是「一个 OpenAI 兼容端点 + 三个输入框」—— 那是上一版把它做窄了的地方。
 * 每家服务商的字段、预置音色、格式选项、风格标签池、是否支持克隆，全部来自
 * [TtsProviders.ALL] 的数据定义，UI 只是把数据渲染出来。
 *
 * 保存时会同时把「语音来源」切到云端（与旧版一致）：否则配好了却还在走系统朗读，
 * 用户看到的又是「配置了没生效」。
 */
@Composable
fun VoiceTtsProviderContent() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var providerId by remember { mutableStateOf(TtsProviderPrefs.getProvider(ctx)) }
    val def: TtsProviderDef =
        TtsProviders.byId(providerId) ?: TtsProviders.byId("edge")!!
    var cfg by remember(providerId) {
        mutableStateOf(TtsProviderPrefs.getConfig(ctx, providerId))
    }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    var voiceDialog by remember { mutableStateOf(false) }
    var formatDialog by remember { mutableStateOf(false) }
    var tagDialog by remember { mutableStateOf(false) }
    var customDialog by remember { mutableStateOf(false) }

    fun configuredFor(id: String) = TtsProviderPrefs.isConfiguredFor(ctx, id)

    fun save(preview: Boolean) {
        val model = (cfg.fields["model"] ?: cfg.model).ifBlank { def.defaultModel }
        val toSave = cfg.copy(model = model, format = cfg.format.ifBlank { def.defaultFormat })
        TtsProviderPrefs.saveConfig(ctx, providerId, toSave)
        TtsProviderPrefs.setProvider(ctx, providerId)
        // 保存即启用云端朗读：和旧版的行为一致，省掉「另去来源页再切一次」
        TtsPrefs.setSource(ctx, TtsPrefs.SOURCE_CLOUD)
        cfg = toSave
        status = "已保存「${def.name}」并切到云端朗读"
        if (!preview) return
        busy = true
        scope.launch {
            status = "合成中…"
            runCatching { CloudTts.play(ctx, toSave.preview.ifBlank { def.name }) }
                .onSuccess { status = "试听完成 ✅" }
                .onFailure { status = "试听失败：${it.message?.take(120)}" }
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsHint("选一家云端 TTS 服务商并填参数。保存后自动切到云端朗读，聊天与悬浮宠物立即生效。")

        // ── 服务商 ──
        SettingsGroupTitle("服务商")
        SettingsCard {
            TtsProviders.ALL.forEachIndexed { i, p ->
                val selected = p.id == providerId
                Column(
                    Modifier.fillMaxWidth()
                        .pressable({ providerId = p.id; status = null }, scale = 0.995f)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(15.dp)
                                .background(if (selected) Ink else Ink4.copy(alpha = 0.35f), CircleShape)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.name,
                                fontSize = 15.sp,
                                color = Ink,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            )
                            Text(
                                p.desc,
                                fontSize = 11.sp, color = Ink3,
                                maxLines = if (selected) 3 else 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 15.sp,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (p.requiredFields.isEmpty()) "免密钥" else if (configuredFor(p.id)) "已配置" else "未配置",
                            fontSize = 11.sp,
                            color = when {
                                p.requiredFields.isEmpty() -> Ink3
                                configuredFor(p.id) -> Ok
                                else -> Err
                            },
                        )
                    }
                    if (selected && p.requiredFields.isNotEmpty()) {
                        Text(
                            "必填：" + p.requiredFields.joinToString(" / ") { key ->
                                p.fields.firstOrNull { it.key == key }?.label ?: key
                            },
                            fontSize = 10.sp, color = Ink4,
                            modifier = Modifier.padding(start = 25.dp, top = 3.dp),
                        )
                    }
                }
                if (i != TtsProviders.ALL.lastIndex) {
                    Box(Modifier.fillMaxWidth().padding(start = 14.dp).height(0.7.dp).background(Line))
                }
            }
        }
        SettingsHint("共 ${TtsProviders.ALL.size} 家。预置音色的服务商（Edge / OpenAI / 讯飞 …）音色是枚举；自由文本服务商（硅基流动 / MiniMax …）直接填该平台真实的 voice id。")

        // ── 当前服务商参数 ──
        SettingsGroupTitle("「${def.name}」参数")
        if (def.fields.isEmpty()) {
            SettingsCard {
                Text(
                    "该服务商无需任何参数（${def.name} 免费、免密钥）。",
                    fontSize = 12.sp, color = Ink2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        } else {
            SettingsCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    def.fields.forEach { f ->
                        OutlinedTextField(
                            value = cfg.fields[f.key] ?: "",
                            onValueChange = { v ->
                                cfg = cfg.copy(fields = cfg.fields.toMutableMap().apply { put(f.key, v) })
                            },
                            label = { Text(f.label, fontSize = 12.sp) },
                            placeholder = {
                                Text(f.placeholder.ifBlank { "必填" }, fontSize = 12.sp, color = Ink4)
                            },
                            singleLine = true,
                            visualTransformation = if (f.secret) PasswordVisualTransformation()
                            else androidx.compose.ui.text.input.VisualTransformation.None,
                            textStyle = TextStyle(fontSize = 13.sp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }

        // ── 音色 ──
        SettingsGroupTitle("音色")
        SettingsCard {
            if (def.voices.isNotEmpty()) {
                SettingNavRow(
                    title = "当前音色",
                    subtitle = if (cfg.voice.isBlank()) "未选（用服务商默认）" else cfg.voice,
                    value = "${def.voices.size} 个预置",
                ) { voiceDialog = true }
            }
            if (def.voiceFreeText) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = cfg.voice,
                        onValueChange = { cfg = cfg.copy(voice = it) },
                        label = { Text("voice id", fontSize = 12.sp) },
                        placeholder = { Text("填该服务商真实支持的 voice id", fontSize = 12.sp) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (cfg.customVoices.isNotEmpty()) {
                cfg.customVoices.forEach { cv ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(cv.name, fontSize = 14.sp, color = Ink)
                            Text(
                                if (cv.type == "clone")
                                    "复刻" + (if (cv.registeredId.isNotBlank()) " · 已注册" else " · 未注册")
                                else "设计 · ${cv.designText.take(20)}",
                                fontSize = 11.sp, color = Ink3,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            if (cfg.voice == "custom::${cv.name}") "已选" else "选用",
                            fontSize = 12.sp, color = Ink4,
                            modifier = Modifier
                                .pressable({ cfg = cfg.copy(voice = "custom::${cv.name}") })
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "删除",
                            fontSize = 12.sp, color = Err,
                            modifier = Modifier
                                .pressable({
                                    cfg = cfg.copy(
                                        customVoices = cfg.customVoices.filterNot { it.name == cv.name },
                                        voice = if (cfg.voice == "custom::${cv.name}") "" else cfg.voice,
                                    )
                                })
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            if (def.voices.isEmpty() && !def.voiceFreeText && cfg.customVoices.isEmpty()) {
                Text(
                    "该服务商的音色由后端决定，无需选择。",
                    fontSize = 11.sp, color = Ink4,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        // ── 输出格式 / 流式 ──
        if (def.formatOptions.size > 1) {
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("输出格式")
            SettingsCard {
                SettingNavRow(
                    title = "格式",
                    subtitle = "可选：${def.formatOptions.joinToString(" / ")}",
                    value = cfg.format.ifBlank { def.defaultFormat },
                ) { formatDialog = true }
            }
        }
        if (def.streamingSupport) {
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("传输")
            SettingsCard {
                SettingSwitchRow(
                    title = "流式输出",
                    subtitle = "边合成边播，首字延迟更低；关掉则等整段合成完再播",
                    checked = cfg.streaming,
                ) { cfg = cfg.copy(streaming = it) }
            }
        }

        // ── 风格标签 ──
        if (def.styleSupport) {
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("风格标签")
            SettingsCard {
                SettingNavRow(
                    title = "选中的标签",
                    subtitle = if (cfg.styleTags.isEmpty() && cfg.customStyleTags.isEmpty())
                        "未选：按服务商默认语气朗读"
                    else (cfg.styleTags + cfg.customStyleTags).joinToString("、"),
                    value = "${cfg.styleTags.size + cfg.customStyleTags.size} 个",
                ) { tagDialog = true }
            }
            SettingsHint("标签交给 AI 做情绪/语气控制，各服务商按自身能力翻译或忽略；同一条话不需要每个标签都选。")
        }

        // ── 自定义音色（设计 / 复刻）──
        if (def.cloneSupport) {
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("自定义音色")
            SettingsCard {
                SettingActionRow(
                    title = "新增自定义音色",
                    subtitle = if (def.id == "mimo") "文字设计音色 或 音频复刻" else "上传一段音频样本做复刻",
                ) { customDialog = true }
                SettingSwitchRow(
                    title = "启用语音克隆",
                    subtitle = "允许把复刻音色用于朗读",
                    checked = cfg.cloneEnabled,
                ) { cfg = cfg.copy(cloneEnabled = it) }
            }
        }

        // ── 试听 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("试听文本")
        SettingsCard {
            Column(Modifier.padding(14.dp)) {
                OutlinedTextField(
                    value = cfg.preview,
                    onValueChange = { cfg = cfg.copy(preview = it) },
                    minLines = 2,
                    maxLines = 4,
                    textStyle = TextStyle(fontSize = 14.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                status?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = when {
                            it.contains("失败") || it.contains("异常") -> Err
                            it.contains("✅") -> Ok
                            else -> Ink3
                        },
                        lineHeight = 17.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsPrimaryButton(if (busy) "试听中…" else "保存并试听") {
            if (!busy) save(preview = true)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(
                "仅保存",
                fontSize = 13.sp, color = Ink2,
                modifier = Modifier
                    .pressable({ save(preview = false) })
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            )
            Spacer(Modifier.width(18.dp))
            Text(
                "清除这家配置",
                fontSize = 13.sp, color = Err,
                modifier = Modifier
                    .pressable({
                        TtsProviderPrefs.clearConfig(ctx, providerId)
                        cfg = TtsProviderPrefs.getConfig(ctx, providerId)
                        status = "已清除「${def.name}」的配置"
                    })
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
    }

    // ── 对话框：预置音色 ──
    if (voiceDialog) {
        AlertDialog(
            onDismissRequest = { voiceDialog = false },
            title = { Text("${def.name} · 音色", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(400.dp).verticalScroll(rememberScrollState())) {
                    PickerRow(selected = cfg.voice.isBlank(), text = "（不指定，用服务商默认）") {
                        cfg = cfg.copy(voice = "")
                        voiceDialog = false
                    }
                    def.voices.forEach { v ->
                        PickerRow(
                            selected = cfg.voice == v.id,
                            text = buildString {
                                append(v.name)
                                if (v.gender.isNotBlank()) append(" · ${v.gender}")
                                if (v.lang.isNotBlank()) append(" · ${v.lang}")
                                append("  [${v.id}]")
                            },
                        ) {
                            cfg = cfg.copy(voice = v.id)
                            voiceDialog = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { voiceDialog = false }) { Text("关闭") } },
        )
    }

    // ── 对话框：输出格式 ──
    if (formatDialog) {
        AlertDialog(
            onDismissRequest = { formatDialog = false },
            title = { Text("输出格式", fontSize = 16.sp) },
            text = {
                Column {
                    def.formatOptions.forEach { f ->
                        PickerRow(selected = cfg.format == f, text = f) {
                            cfg = cfg.copy(format = f)
                            formatDialog = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { formatDialog = false }) { Text("关闭") } },
        )
    }

    // ── 对话框：风格标签 ──
    if (tagDialog) {
        var newTag by remember { mutableStateOf("") }
        val pool = if (def.providerTags.isNotEmpty()) def.providerTags
        else CloudTtsCatalog.ALL_EMOTION_TAGS
        AlertDialog(
            onDismissRequest = { tagDialog = false },
            title = { Text("风格标签", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(420.dp)) {
                    Text(
                        "点选该服务商原生支持的标签；服务商自有标签与通用情绪词库会一起列出。",
                        fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        pool.forEach { tag ->
                            val on = cfg.styleTags.contains(tag)
                            Row(
                                Modifier.fillMaxWidth()
                                    .pressable({
                                        cfg = cfg.copy(
                                            styleTags = if (on) cfg.styleTags - tag else cfg.styleTags + tag
                                        )
                                    })
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(14.dp)
                                        .background(if (on) Ink else Ink4.copy(alpha = 0.3f), CircleShape)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(tag, fontSize = 12.sp, color = if (on) Ink else Ink3, maxLines = 1)
                            }
                        }
                        if (cfg.customStyleTags.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text("自定义标签", fontSize = 11.sp, color = Ink3)
                            cfg.customStyleTags.forEach { t ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(t, fontSize = 12.sp, color = Ink, modifier = Modifier.weight(1f))
                                    Text(
                                        "移除", fontSize = 11.sp, color = Err,
                                        modifier = Modifier
                                            .pressable({
                                                cfg = cfg.copy(customStyleTags = cfg.customStyleTags - t)
                                            })
                                            .padding(horizontal = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newTag,
                            onValueChange = { newTag = it },
                            label = { Text("自定义标签", fontSize = 11.sp) },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "添加", fontSize = 12.sp, color = Ink2,
                            modifier = Modifier
                                .pressable({
                                    val t = newTag.trim()
                                    if (t.isNotBlank() && !cfg.customStyleTags.contains(t)) {
                                        cfg = cfg.copy(customStyleTags = cfg.customStyleTags + t)
                                        newTag = ""
                                    }
                                })
                                .padding(6.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { tagDialog = false }) { Text("完成") } },
        )
    }

    // ── 对话框：新增自定义音色 ──
    if (customDialog) {
        AddCustomVoiceDialog(
            allowDesign = def.id == "mimo",
            onDismiss = { customDialog = false },
            onAdd = { cv -> cfg = cfg.copy(customVoices = cfg.customVoices + cv) },
        )
    }
}

/** 设计 / 复刻音色新增对话框：字段与 [CloudCustomVoice] 一一对应。 */
@Composable
private fun AddCustomVoiceDialog(
    allowDesign: Boolean,
    onDismiss: () -> Unit,
    onAdd: (CloudCustomVoice) -> Unit,
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(if (allowDesign) "design" else "clone") }
    var designText by remember { mutableStateOf("") }
    var cloneUri by remember { mutableStateOf("") }
    var cloneText by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) cloneUri = uri.toString()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增自定义音色", fontSize = 16.sp) },
        text = {
            Column(Modifier.height(380.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("音色名称", fontSize = 12.sp) },
                    singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("类型", fontSize = 12.sp, color = Ink3)
                    Spacer(Modifier.width(10.dp))
                    if (allowDesign) {
                        TypeChip(selected = type == "design", text = "文字设计") { type = "design" }
                        Spacer(Modifier.width(8.dp))
                    }
                    TypeChip(selected = type == "clone", text = "音频复刻") { type = "clone" }
                }
                Spacer(Modifier.height(8.dp))
                if (type == "design") {
                    OutlinedTextField(
                        value = designText, onValueChange = { designText = it },
                        label = { Text("音色描述", fontSize = 12.sp) },
                        placeholder = { Text("如：低沉温柔的男声，语速偏慢", fontSize = 11.sp) },
                        minLines = 2, maxLines = 4, textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = cloneUri, onValueChange = { cloneUri = it },
                        label = { Text("音频样本 URI", fontSize = 12.sp) },
                        placeholder = { Text("content:// 或 https:// 直链", fontSize = 11.sp) },
                        singleLine = true, textStyle = TextStyle(fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "选择音频文件",
                            fontSize = 12.sp, color = Ink2,
                            modifier = Modifier
                                .pressable({ picker.launch("audio/*") })
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (cloneUri.startsWith("content://")) "已选择本地文件" else "或直接粘贴直链",
                            fontSize = 11.sp, color = Ink4,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = cloneText, onValueChange = { cloneText = it },
                        label = { Text("样本旁白文本（部分服务商必填）", fontSize = 12.sp) },
                        minLines = 2, maxLines = 3, textStyle = TextStyle(fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "复刻音色需要服务端注册，首次使用时会自动注册并回填注册 ID。",
                    fontSize = 10.sp, color = Ink4, lineHeight = 14.sp,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && (if (type == "design") designText.isNotBlank() else cloneUri.isNotBlank()),
                onClick = {
                    onAdd(
                        CloudCustomVoice(
                            name = name.trim(),
                            type = type,
                            designText = if (type == "design") designText.trim() else "",
                            cloneUri = if (type == "clone") cloneUri.trim() else "",
                            cloneText = if (type == "clone") cloneText.trim() else "",
                        )
                    )
                    onDismiss()
                },
            ) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun TypeChip(selected: Boolean, text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Paper3 else Paper2)
            .pressable(onClick, scale = 0.96f)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, fontSize = 12.sp, color = if (selected) Ink else Ink3)
    }
}

/** 单选行（对话框内用），与语音合成页保持同一视觉。 */
@Composable
internal fun PickerRow(selected: Boolean, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(14.dp)
                .background(if (selected) Ink else Ink4.copy(alpha = 0.3f), CircleShape)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text, fontSize = 12.sp,
            color = if (selected) Ink else Ink3,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.Default,
        )
    }
}
