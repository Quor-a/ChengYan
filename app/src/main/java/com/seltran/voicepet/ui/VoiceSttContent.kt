package com.seltran.voicepet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.core.network.SeltranModelListFetcher
import com.seltran.core.network.SeltranModelListResult
import com.seltran.ui.components.SettingActionRow
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.voicepet.core.SttHolder
import com.seltran.voicepet.core.SttPrefs
import com.seltran.voicepet.core.VoicePetCloudCfg
import com.seltran.voicepet.core.VoiceServiceCfg
import kotlinx.coroutines.launch

/**
 * 语音识别设置。
 *
 * 章节照旧版的来（来源 → 模型 → 语言与回显 → 测试），
 * 但端侧离线模型（Sherpa-NCNN）按既定决定不移植，所以「模型」这一节只保留
 * **云端转写模型**：可以直接从端点 /models 拉列表选，也可以手填。
 */
@Composable
fun VoiceSttContent() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var source by remember { mutableStateOf(SttPrefs.getSource(ctx)) }
    var followMain by remember { mutableStateOf(VoiceServiceCfg.stt(ctx).followMain) }
    var url by remember { mutableStateOf(VoiceServiceCfg.stt(ctx).url) }
    var key by remember { mutableStateOf(VoiceServiceCfg.stt(ctx).key) }
    var model by remember { mutableStateOf(VoiceServiceCfg.stt(ctx).model.ifBlank { VoiceServiceCfg.DEFAULT_STT_MODEL }) }

    var language by remember { mutableStateOf(SttPrefs.getLanguage(ctx)) }
    var partial by remember { mutableStateOf(SttPrefs.getPartial(ctx)) }

    var endpointDialog by remember { mutableStateOf(false) }
    var modelDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchMsg by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    val LANGS = listOf(
        "zh-CN" to "中文（普通话）",
        "zh-HK" to "中文（粤语）",
        "en-US" to "English",
        "ja-JP" to "日本語",
        "ko-KR" to "한국어",
    )

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsGroupTitle("识别来源")
        SettingsCard {
            Text(
                if (source == SttPrefs.SOURCE_MODEL) "当前：云端转写（录音上传到你的端点）"
                else "当前：系统识别（离线可用，不消耗额度）",
                fontSize = 12.sp, color = Ink2,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
            SettingSwitchRow(
                title = "使用云端转写",
                subtitle = "关掉则用系统 SpeechRecognizer",
                checked = source == SttPrefs.SOURCE_MODEL,
            ) { v ->
                source = if (v) SttPrefs.SOURCE_MODEL else SttPrefs.SOURCE_LOCAL
                SttPrefs.setSource(ctx, source)
            }
        }
        SettingsHint("系统识别需要设备预装语音输入服务；云端转写不依赖它，长句识别更稳。")

        if (source == SttPrefs.SOURCE_MODEL) {
            Spacer(Modifier.height(12.dp))
            SettingsGroupTitle("云端端点")
            SettingsCard {
                SettingSwitchRow(
                    title = "跟随主对话模型",
                    subtitle = if (followMain) "借「模型配置」里的地址与密钥（转写模型仍是下面的）"
                    else "单独指定转写端点",
                    checked = followMain,
                ) { v ->
                    followMain = v
                    VoiceServiceCfg.setStt(ctx, VoiceServiceCfg.Endpoint(v, url, key, model))
                }
                SettingNavRow(
                    title = "端点配置",
                    subtitle = when {
                        followMain -> VoicePetCloudCfg.url(ctx).ifBlank { "主模型还没配置" }
                        url.isNotBlank() -> url
                        else -> "未填写"
                    },
                ) { endpointDialog = true }

                SettingNavRow(
                    title = "转写模型",
                    subtitle = "如 whisper-1 / gpt-4o-mini-transcribe",
                    value = model.ifBlank { VoiceServiceCfg.DEFAULT_STT_MODEL },
                ) { modelDialog = true }
            }
            SettingsHint("端点要支持 OpenAI 兼容的 /audio/transcriptions，或开启「走 chat/completions 传音频」的网关。")

            // 当前生效：直接取运行时解析结果，保证「页面上看到的」= 「实际发出去的」
            Spacer(Modifier.height(8.dp))
            SettingsCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    val ready = VoiceServiceCfg.sttReady(ctx)
                    Text(
                        if (ready) "当前生效" else "当前未就绪",
                        fontSize = 12.sp,
                        color = if (ready) com.seltran.ui.theme.Ok else com.seltran.ui.theme.Err,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        VoiceServiceCfg.sttSummary(ctx),
                        fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "跟随主模型只借地址与密钥，绝不把对话模型名当转写模型——那必然 400。",
                        fontSize = 10.sp, color = Ink4, lineHeight = 14.sp,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            SettingsCard {
                SettingActionRow(
                    title = if (fetching) "正在拉取模型列表…" else "从端点拉取模型列表",
                    subtitle = fetchMsg ?: "调用 /models，挑一个支持音频的模型",
                ) {
                    if (fetching) return@SettingActionRow
                    fetching = true
                    fetchMsg = null
                    scope.launch {
                        val base = if (followMain) VoicePetCloudCfg.url(ctx) else url
                        val k = if (followMain) VoicePetCloudCfg.key(ctx) else key
                        if (base.isBlank()) {
                            fetchMsg = "端点地址为空"
                            fetching = false
                            return@launch
                        }
                        val r = SeltranModelListFetcher().fetch(base, k)
                        when (r) {
                            is SeltranModelListResult.Success -> {
                                models = r.models.map { it.id }
                                fetchMsg = "共 ${models.size} 个模型"
                                if (models.isNotEmpty()) modelDialog = true
                            }
                            is SeltranModelListResult.Error -> fetchMsg = "拉取失败：${r.message}"
                        }
                        fetching = false
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("识别选项")
        SettingsCard {
            SettingNavRow(
                title = "识别语言",
                subtitle = LANGS.firstOrNull { it.first == language }?.second ?: language,
            ) { langDialog = true }
            SettingSwitchRow(
                title = "实时回显",
                subtitle = "说话时把听到的字显示在宠物气泡上",
                checked = partial,
            ) { v ->
                partial = v
                SttPrefs.setPartial(ctx, v)
            }
        }

        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("测试")
        SettingsCard {
            SettingActionRow(
                title = if (testing) "正在听…（再点一次停止）" else "录一句试试",
                subtitle = testResult ?: "会按当前来源与模型识别一段话",
            ) {
                if (testing) {
                    SttHolder.stopListening()
                    testing = false
                    testResult = "已停止"
                } else {
                    testing = true
                    testResult = "请说话…"
                    if (source == SttPrefs.SOURCE_MODEL) {
                        // 云端路径走统一的录制+VAD+转写，与悬浮宠物同一套
                        com.seltran.voicepet.core.SttRecorder.recognize(
                            context = ctx,
                            onStatus = { testResult = it },
                            onFinal = { text ->
                                testing = false
                                testResult = text.ifBlank { "没有识别到内容" }
                            },
                            onError = { _, msg ->
                                testing = false
                                testResult = "失败：$msg"
                            },
                        )
                    } else {
                        SttHolder.startListening(
                            context = ctx,
                            language = language,
                            partialResults = partial,
                            onPartial = { testResult = it },
                            onFinal = { text ->
                                testing = false
                                testResult = text.ifBlank { "没有识别到内容" }
                            },
                            onError = { _, msg ->
                                testing = false
                                testResult = "失败：$msg"
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }

    if (endpointDialog) {
        var eUrl by remember { mutableStateOf(url) }
        var eKey by remember { mutableStateOf(key) }
        AlertDialog(
            onDismissRequest = { endpointDialog = false },
            title = { Text("云端端点", fontSize = 16.sp) },
            text = {
                Column {
                    OutlinedTextField(
                        value = eUrl, onValueChange = { eUrl = it },
                        label = { Text("地址", fontSize = 12.sp) },
                        placeholder = { Text("https://api.openai.com/v1", fontSize = 12.sp) },
                        singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = eKey, onValueChange = { eKey = it },
                        label = { Text("密钥", fontSize = 12.sp) },
                        singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "留空则用主模型配置。地址指到 /v1 这一级即可。",
                        fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    url = eUrl.trim(); key = eKey.trim()
                    VoiceServiceCfg.setStt(ctx, VoiceServiceCfg.Endpoint(followMain, url, key, model))
                    endpointDialog = false
                }) { Text("保存") }
            },
        )
    }

    if (modelDialog) {
        AlertDialog(
            onDismissRequest = { modelDialog = false },
            title = { Text("转写模型", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(380.dp).verticalScroll(rememberScrollState())) {
                    if (models.isEmpty()) {
                        Text("还没拉取过模型列表。也可以直接手填。", fontSize = 12.sp, color = Ink2)
                    } else {
                        models.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        model = m
                                        VoiceServiceCfg.setStt(
                                            ctx, VoiceServiceCfg.Endpoint(followMain, url, key, m)
                                        )
                                        modelDialog = false
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(14.dp).background(
                                        if (model == m) Ink else Ink4.copy(alpha = 0.3f), CircleShape
                                    )
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(m, fontSize = 14.sp, color = Ink2)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    var manual by remember { mutableStateOf(model) }
                    OutlinedTextField(
                        value = manual, onValueChange = { manual = it },
                        label = { Text("手填模型名", fontSize = 12.sp) },
                        singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = {
                        model = manual.trim().ifBlank { VoiceServiceCfg.DEFAULT_STT_MODEL }
                        VoiceServiceCfg.setStt(ctx, VoiceServiceCfg.Endpoint(followMain, url, key, model))
                        modelDialog = false
                    }) { Text("用这个名字") }
                }
            },
            confirmButton = {
                TextButton(onClick = { modelDialog = false }) { Text("关闭") }
            },
        )
    }

    if (langDialog) {
        AlertDialog(
            onDismissRequest = { langDialog = false },
            title = { Text("识别语言", fontSize = 16.sp) },
            text = {
                Column {
                    LANGS.forEach { (code, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    language = code
                                    SttPrefs.setLanguage(ctx, code)
                                    langDialog = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(14.dp).background(
                                    if (language == code) Ink else Ink4.copy(alpha = 0.3f), CircleShape
                                )
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(label, fontSize = 14.sp, color = Ink2)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { langDialog = false }) { Text("关闭") } },
        )
    }
}
