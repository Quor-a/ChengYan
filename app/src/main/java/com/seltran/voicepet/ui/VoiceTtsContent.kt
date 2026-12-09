package com.seltran.voicepet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingActionRow
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.components.SettingsPrimaryButton
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Ok
import com.seltran.voicepet.core.CloudTts
import com.seltran.voicepet.core.CloudTtsCatalog
import com.seltran.voicepet.core.TtsHolder
import com.seltran.voicepet.core.TtsPrefs
import com.seltran.voicepet.core.TtsProviderPrefs
import com.seltran.voicepet.core.TtsProviders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 旧版原表的系统朗读语言（顺序与代码一致，不自己加）。 */
private val TTS_LANGUAGES = listOf(
    "中文（普通话）" to "zh-CN",
    "中文（繁体）" to "zh-TW",
    "粤语" to "yue-Hant",
    "English (US)" to "en-US",
    "English (UK)" to "en-GB",
    "日本語" to "ja-JP",
    "한국어" to "ko-KR",
    "Français" to "fr-FR",
    "Deutsch" to "de-DE",
    "Español" to "es-ES",
)

/**
 * 语音合成设置（对齐旧版）。
 *
 * 章节：
 *   01 语音来源（本地系统引擎 / 云模型服务）
 *   02 本地：语言    03 本地：音色    04 语速与音高
 *   02 云端：服务商入口 + 当前配置回显 + 可播音色清单 + 就绪状态
 *   05 试听（朗读 / 简化朗读 / 重置引擎） + 引擎日志
 *
 * 🔴 云端这一节是上一版做错的地方：旧版的云端语音是「服务商目录 + 每家自己的字段、
 * 音色、输出格式、风格标签、语音克隆」，不是一个 OpenAI 兼容端点加三个输入框。
 * 服务商的模型、音色、格式、克隆全部在 [VoiceTtsProviderContent] 里配置，
 * 这一页只做来源选择与状态回显——不重复输入，也不自创第二个配置源。
 */
@Composable
fun VoiceTtsContent(onOpenProviderConfig: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var source by remember { mutableStateOf(TtsPrefs.getSource(ctx)) }
    var language by remember { mutableStateOf(TtsPrefs.getLanguage(ctx)) }
    var voice by remember { mutableStateOf(TtsPrefs.getVoice(ctx)) }
    var rate by remember { mutableStateOf(TtsPrefs.getRate(ctx)) }
    var pitch by remember { mutableStateOf(TtsPrefs.getPitch(ctx)) }

    // 云端：只是回显服务商体系里的真实状态，不在这一页保存任何东西
    var providerTick by remember { mutableStateOf(0) }
    val providerId = TtsProviderPrefs.getProvider(ctx)
    val providerDef = remember(providerId, providerTick) { TtsProviders.byId(providerId) }
    val providerCfg = remember(providerId, providerTick) {
        TtsProviderPrefs.getConfig(ctx, providerId)
    }
    val providerReady = remember(providerId, providerTick) {
        TtsProviderPrefs.isConfiguredFor(ctx, providerId)
    }

    var previewText by remember { mutableStateOf("你好，我是你的语音助手，这段话用来试听当前音色。") }
    var speakStatus by remember { mutableStateOf<String?>(null) }
    var engineVoices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var languageDialog by remember { mutableStateOf(false) }
    var voiceDialog by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    var showLogs by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }

    // 引擎日志：旧版的诊断区就是靠这一路回调，没有它「点了没声音」只能靠猜
    DisposableEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        TtsHolder.setLogCallback { msg ->
            logs = (logs + "[${fmt.format(Date())}] $msg").takeLast(80)
        }
        onDispose { TtsHolder.setLogCallback(null) }
    }

    /** 系统音色按语言过滤——和旧版一样，切语言就重取一次。 */
    suspend fun refreshVoices() {
        if (source != TtsPrefs.SOURCE_LOCAL) return
        TtsHolder.prepare(ctx)
        TtsHolder.ensure(ctx) { }
        delay(300)
        engineVoices = withContext(Dispatchers.IO) {
            runCatching {
                val target = Locale.forLanguageTag(language).language
                TtsHolder.getVoices()
                    .filter { v ->
                        val tag = v.locale.toLanguageTag().replace('_', '-')
                        tag == language || v.locale.language == target
                    }
                    .map { it.name to it.locale.toLanguageTag() }
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(source, language, refreshTick) { refreshVoices() }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {

        // ── 01 语音来源 ──
        SettingsGroupTitle("语音来源")
        SettingsCard {
            Text(
                if (source == TtsPrefs.SOURCE_LOCAL) "当前：系统朗读（离线可用，不消耗额度）"
                else "当前：云模型服务（走服务商接口，音色与格式由服务商决定）",
                fontSize = 12.sp, color = Ink2,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
            SettingSwitchRow(
                title = "使用云端朗读",
                subtitle = "关掉则用设备自带的系统 TTS 引擎",
                checked = source != TtsPrefs.SOURCE_LOCAL,
            ) { v ->
                source = if (v) TtsPrefs.SOURCE_CLOUD else TtsPrefs.SOURCE_LOCAL
                TtsPrefs.setSource(ctx, source)
                // 打开云端但服务商还没配好——不静默失败，直接把人送到配置页
                if (v) {
                    providerTick++
                    if (!TtsProviderPrefs.isConfiguredFor(ctx, TtsProviderPrefs.getProvider(ctx))) {
                        speakStatus = "云端朗读需要先配好服务商（地址/密钥/音色）"
                    }
                }
            }
        }

        if (source == TtsPrefs.SOURCE_LOCAL) {
            // ── 02 本地系统引擎：语言 ──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("本地系统引擎")
            SettingsCard {
                SettingNavRow(
                    title = "朗读语言",
                    subtitle = TTS_LANGUAGES.firstOrNull { it.second == language }?.second ?: language,
                    value = TTS_LANGUAGES.firstOrNull { it.second == language }?.first ?: "自定义",
                ) { languageDialog = true }
            }

            // ── 03 声音 ──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("声音")
            SettingsCard {
                if (engineVoices.isEmpty()) {
                    Text(
                        "这个语言下没有可用音色。设备缺语音包时会这样，可改语言或改用云端朗读。",
                        fontSize = 12.sp, color = Ink2,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                } else {
                    SettingNavRow(
                        title = "当前音色",
                        subtitle = voice.ifBlank { "跟随系统默认" },
                        value = "${engineVoices.size} 个",
                    ) { voiceDialog = true }
                }
                SettingActionRow(
                    title = "重新扫描音色",
                    subtitle = "装了新语音包后点它重取列表",
                ) {
                    refreshTick++
                }
            }
            SettingsHint("系统音色由设备语音包提供；语速与音高只对系统朗读生效。")

            // ── 04 语速与音高 ──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("语速与音高")
            SettingsCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text("语速：${"%.2f".format(rate)}x", fontSize = 13.sp, color = Ink)
                    Slider(
                        value = rate,
                        onValueChange = { rate = it; TtsPrefs.setRate(ctx, it) },
                        valueRange = 0.5f..2f,
                        steps = 14,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("音高：${"%.2f".format(pitch)}x", fontSize = 13.sp, color = Ink)
                    Slider(
                        value = pitch,
                        onValueChange = { pitch = it; TtsPrefs.setPitch(ctx, it) },
                        valueRange = 0.5f..2f,
                        steps = 14,
                    )
                }
            }
        } else {
            // ── 02 云端：服务商 ──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("服务商")
            SettingsCard {
                SettingNavRow(
                    title = "当前服务商",
                    subtitle = providerDef?.desc ?: "未知服务商 $providerId",
                    value = providerDef?.name ?: providerId,
                ) { onOpenProviderConfig() }

                SettingNavRow(
                    title = "服务商配置",
                    subtitle = when {
                        providerDef == null -> "服务商目录里没有 $providerId"
                        providerReady -> "地址、密钥、音色都已填好"
                        else -> "还缺必填项：${providerDef.requiredFields.joinToString("、")}"
                    },
                    value = if (providerReady) "可用" else "去配置",
                ) { onOpenProviderConfig() }
            }

            SettingsHint(
                "云端合成有 13 家服务商，每家的字段、音色、输出格式、风格标签都不一样，全部在配置页里按服务商自己的定义填写。"
            )

            // ── 03 当前生效（只读回显，取运行时真值）──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("当前生效")
            SettingsCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        if (providerReady) "已就绪" else "未就绪",
                        fontSize = 12.sp, color = if (providerReady) Ok else Err,
                    )
                    Spacer(Modifier.height(6.dp))
                    val rows = buildList {
                        providerDef?.let { add("服务商" to it.name) }
                        providerDef?.let { d ->
                            add("模型" to providerCfg.model.ifBlank { d.defaultModel.ifBlank { "—（该服务商不需要）" } })
                        }
                        add("音色" to providerCfg.voice.ifBlank { "未选（多数服务商必填）" })
                        add("输出格式" to providerCfg.format.ifBlank { providerDef?.defaultFormat ?: "—" })
                        add("流式" to if (providerCfg.streaming) "开" else "关")
                        if (providerCfg.styleTags.isNotEmpty()) {
                            add("风格标签" to providerCfg.styleTags.joinToString("、"))
                        }
                        if (providerCfg.customVoices.isNotEmpty()) {
                            add("自定义音色" to providerCfg.customVoices.joinToString("、") { it.name })
                        }
                        if (providerDef?.cloneSupport == true) {
                            add("语音克隆" to if (providerCfg.cloneEnabled) "开" else "关")
                        }
                    }
                    rows.forEach { (k, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(k, fontSize = 11.sp, color = Ink4, modifier = Modifier.width(66.dp))
                            Text(v, fontSize = 11.sp, color = Ink3, lineHeight = 15.sp)
                        }
                    }
                }
            }

            // ── 04 可播音色 ──
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("可播音色")
            SettingsCard {
                if (providerDef == null) {
                    Text(
                        "服务商目录里没有 $providerId。",
                        fontSize = 12.sp, color = Err,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                } else {
                    val names = CloudTtsCatalog.selectableVoiceNames(providerDef, providerCfg)
                    if (names.isEmpty()) {
                        Text(
                            "这家服务商没有预置音色，音色靠手填或自行设计/复刻，去配置页填。",
                            fontSize = 12.sp, color = Ink2,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    } else {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                CloudTtsCatalog.voiceColorCatalogText(providerDef, providerCfg),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Ink3,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                    Text(
                        "${names.size} 个可选 · 大模型按行首 (语色:名称) 分角色朗读",
                        fontSize = 11.sp, color = Ink4,
                        modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 10.dp),
                    )
                }
            }
            SettingsHint("音色表由服务商决定，这里只读展示。要换音色去「服务商配置」里改，不要在别处另填一份。")
        }

        // ── 05 试听 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("试听")
        SettingsCard {
            Column(Modifier.padding(14.dp)) {
                OutlinedTextField(
                    value = previewText,
                    onValueChange = { previewText = it },
                    minLines = 2,
                    maxLines = 4,
                    textStyle = TextStyle(fontSize = 14.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                speakStatus?.let {
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = when {
                            it.contains("失败") || it.contains("异常") || it.contains("❌") ||
                                it.contains("未就绪") || it.contains("需要先") -> Err
                            it.contains("完成") || it.contains("✅") -> Ok
                            else -> Ink3
                        },
                        lineHeight = 17.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                SettingsPrimaryButton(if (speakingBusy(speakStatus)) "朗读中…" else "朗读这段文字") {
                    if (speakingBusy(speakStatus)) return@SettingsPrimaryButton
                    speakStatus = "合成中…"
                    scope.launch {
                        TtsHolder.prepare(ctx)
                        val rc = withContext(Dispatchers.IO) {
                            runCatching { TtsHolder.speak(previewText.ifBlank { " " }) }
                                .getOrDefault(-1)
                        }
                        speakStatus = when (rc) {
                            0 -> "完成 ✅"
                            -1 -> "失败：朗读引擎没有就绪。${engineHint(ctx)}"
                            -2 -> "合成失败。${CloudTts.lastError.ifBlank { engineHint(ctx) }}"
                            else -> "失败（返回码 $rc）"
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        "简化朗读",
                        fontSize = 13.sp, color = Ink2,
                        modifier = Modifier
                            .clickable {
                                speakStatus = "简化朗读中…"
                                scope.launch {
                                    TtsHolder.prepare(ctx)
                                    val rc = withContext(Dispatchers.IO) {
                                        runCatching { TtsHolder.speakMinimal(previewText.ifBlank { " " }) }
                                            .getOrDefault(-1)
                                    }
                                    speakStatus = if (rc == 0) "简化朗读完成 ✅" else "简化朗读失败（$rc）"
                                }
                            }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        "重置引擎",
                        fontSize = 13.sp, color = Err,
                        modifier = Modifier
                            .clickable {
                                TtsHolder.reset()
                                speakStatus = "引擎已重置，下次朗读会重新初始化"
                            }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                    if (source != TtsPrefs.SOURCE_LOCAL) {
                        Spacer(Modifier.width(16.dp))
                        Text(
                            "去配服务商",
                            fontSize = 13.sp, color = Ink2,
                            modifier = Modifier
                                .clickable { onOpenProviderConfig() }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                    }
                }
            }
        }
        SettingsHint("朗读没声音时：先看下面的引擎日志，再点「重置引擎」重试。")

        // ── 引擎日志（诊断）──
        if (logs.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            SettingsCard {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "引擎日志（${logs.size}）",
                        fontSize = 12.sp, color = Ink3,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (showLogs) "收起" else "展开",
                        fontSize = 12.sp, color = Ink4,
                        modifier = Modifier
                            .clickable { showLogs = !showLogs }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "复制",
                        fontSize = 12.sp, color = Ink2,
                        modifier = Modifier
                            .clickable {
                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                    as android.content.ClipboardManager
                                cm.setPrimaryClip(
                                    android.content.ClipData.newPlainText("tts-log", logs.joinToString("\n"))
                                )
                                speakStatus = "日志已复制"
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (showLogs) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        logs.forEach { line ->
                            Text(
                                line,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    line.contains("❌") || line.contains("失败") || line.contains("error", true) -> Err
                                    line.contains("✅") -> Ok
                                    else -> Ink3
                                },
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }

    // ── 对话框：语言 ──
    if (languageDialog) {
        AlertDialog(
            onDismissRequest = { languageDialog = false },
            title = { Text("朗读语言", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    TTS_LANGUAGES.forEach { (label, code) ->
                        PickerRow(selected = language == code, text = "$label · $code") {
                            language = code
                            TtsPrefs.setLanguage(ctx, code)
                            voice = ""
                            TtsPrefs.setVoice(ctx, "")
                            languageDialog = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { languageDialog = false }) { Text("关闭") } },
        )
    }

    // ── 对话框：系统音色（云端音色不在这里选，见服务商配置页）──
    if (voiceDialog) {
        AlertDialog(
            onDismissRequest = { voiceDialog = false },
            title = { Text("系统音色", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(380.dp).verticalScroll(rememberScrollState())) {
                    if (engineVoices.isEmpty()) {
                        Text("没有可用音色", fontSize = 12.sp, color = Ink3)
                    }
                    engineVoices.forEach { (name, tag) ->
                        PickerRow(selected = voice == name, text = "$name · $tag") {
                            voice = name
                            TtsPrefs.setVoice(ctx, name)
                            voiceDialog = false
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    voice = ""
                    TtsPrefs.setVoice(ctx, "")
                    voiceDialog = false
                }) { Text("用默认") }
            },
        )
    }
}

private fun speakingBusy(status: String?): Boolean =
    status != null && (status.contains("中…") || status.contains("中..."))

/** 引擎不可用时给出可执行的下一步，而不是只说「失败」。 */
private fun engineHint(ctx: android.content.Context): String = runCatching {
    if (TtsPrefs.getSource(ctx) == TtsPrefs.SOURCE_LOCAL) {
        if (TtsProviderPrefs.isConfigured(ctx)) "可改用云端朗读（服务商已配好）"
        else "设备缺语音包，或去「服务商配置」填好地址与密钥后改走云端朗读"
    } else {
        CloudTts.lastError.ifBlank { "服务商未就绪或返回异常" }
    }
}.getOrDefault("引擎未就绪")
