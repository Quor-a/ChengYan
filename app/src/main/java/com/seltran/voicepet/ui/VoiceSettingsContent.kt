package com.seltran.voicepet.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.ChatStore
import com.seltran.ui.components.SettingDivider
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper2
import com.seltran.voicepet.core.PetFloat
import com.seltran.voicepet.core.CloudTts
import com.seltran.voicepet.core.CloudTtsCatalog
import com.seltran.voicepet.core.SttPrefs
import com.seltran.voicepet.core.TtsPrefs
import com.seltran.voicepet.core.TtsProviderKind
import com.seltran.voicepet.core.TtsProviderPrefs
import com.seltran.voicepet.core.TtsProviders
import com.seltran.voicepet.core.VoiceFeaturePrefs
import com.seltran.voicepet.core.VoicePetActions
import com.seltran.voicepet.core.VoicePetPrefs
import com.seltran.voicepet.core.VoicePetState
import com.seltran.voicepet.core.VoiceServiceCfg
import com.seltran.voicepet.service.VoicePetService
import kotlinx.coroutines.launch

/**
 * 语音设置（行为层）—— 结构对齐旧版的8 个章节：
 *   01 语音总闸  02 自动朗读  03 对话语音按钮  04 宠物绑定对话
 *   05 后台自启动  06 LLM 情绪标签  07 语色路由（AI 自动选角）  08 桌面宠物
 *
 * 这一页只放**行为开关**；模型、音色、端点都在「语音合成 / 语音识别」里。
 *
 * 🔴 06 与 07 是上一版做得最不对的两块：
 *  - 开关只存了个布尔值，提示词与合成请求都没读它 —— 打开等于没打开；
 *  - 语色路由没把当前服务商的真实音色表摊开，AI 也就无从知道能选什么。
 * 现在两个开关都有明确消费点：`VoicePetService.buildVoiceSystemPrompt` 注入提示词、
 * `CloudTts.buildRequest` 推导整体语气（styleNL）、`CloudTts.splitByVoiceColor` 逐行换声。
 * 页面说明按「当前真实服务商」算结论，不再写死任何一种引擎。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsContent(
    onOpenPetSettings: () -> Unit = {},
    onOpenStt: () -> Unit = {},
    onOpenProviderConfig: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val petPrefs by VoicePetPrefs.flow(ctx).collectAsState(initial = VoicePetPrefs.Prefs())
    val conversations by remember(ctx) { ChatStore(ctx).conversations }
        .collectAsState(initial = emptyList())

    // 01
    var petEnabled by remember { mutableStateOf(petPrefs.enabled) }
    // 03
    var dialogVoice by remember { mutableStateOf(VoiceFeaturePrefs.getDialogVoiceButton(ctx)) }
    var sttSource by remember { mutableStateOf(SttPrefs.getSource(ctx)) }
    // 04
    var bindEnabled by remember { mutableStateOf(!petPrefs.boundSession.isNullOrBlank()) }
    var boundSession by remember { mutableStateOf(petPrefs.boundSession ?: "") }
    // 05
    var autostart by remember { mutableStateOf(VoiceFeaturePrefs.getAutostart(ctx)) }
    // 06
    var emotion by remember { mutableStateOf(VoiceFeaturePrefs.getEmotionTagsEnabled(ctx)) }
    // 07
    var routing by remember { mutableStateOf(VoiceServiceCfg.routingEnabled(ctx)) }

    // 宠物偏好存在 DataStore 里（异步读），首帧只能用默认值 —— 拿到真实值后对齐，
    // 否则「明明开着却显示关」会让人以为开关没生效。
    LaunchedEffect(petPrefs.enabled) { petEnabled = petPrefs.enabled }
    LaunchedEffect(petPrefs.boundSession) {
        boundSession = petPrefs.boundSession ?: ""
        bindEnabled = !petPrefs.boundSession.isNullOrBlank()
    }

    // 当前真正会发声的引擎：06 / 07 的结论都按它算，不按「用户可能在别处选过什么」猜
    val src = TtsPrefs.getSource(ctx)
    val localLike = src == TtsPrefs.SOURCE_LOCAL
    val cloudLike = !localLike
    val providerId = if (src == TtsPrefs.SOURCE_MIMO) "mimo" else TtsProviderPrefs.getProvider(ctx)
    val providerDef = TtsProviders.byId(providerId)
    val providerCfg = providerDef?.let { TtsProviderPrefs.getConfig(ctx, it.id) }
    val providerLabel = providerDef?.name ?: providerId
    val isMimo = providerDef?.kind == TtsProviderKind.MIMO
    val styleModel = providerCfg?.model?.takeIf { it.isNotBlank() }
        ?: providerDef?.defaultModel.orEmpty()
    val naturalStyle = providerDef != null && CloudTts.supportsNaturalStyle(providerDef, styleModel)
    val palette = if (providerDef != null && providerCfg != null) {
        CloudTtsCatalog.selectableVoiceNames(providerDef, providerCfg)
    } else {
        emptyList()
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsHint(
            "这里配语音球的行为：什么时候念、念的时候带不带情绪、要不要按角色换声音。" +
                "用哪家服务商、哪个音色，在「语音合成」里配。"
        )

        // ── 01 语音总闸 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("01 · 语音总闸")
        SettingsCard {
            SettingSwitchRow(
                title = "悬浮宠物",
                subtitle = "任意界面挂着它，点一下就能说话（需要悬浮窗与麦克风权限）",
                checked = petEnabled,
            ) { v ->
                petEnabled = v
                scope.launch { VoicePetPrefs.setEnabled(ctx, v) }
                if (v) {
                    // 先过权限代理：Service 里弹不了悬浮窗授权页
                    runCatching {
                        ctx.startActivity(
                            Intent(ctx, VoicePetPermissionActivity::class.java)
                                .putExtra(VoicePetPermissionActivity.EXTRA_WANT_SHOW, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                } else {
                    VoicePetService.send(ctx, VoicePetActions.ACTION_HIDE)
                }
            }
            SettingDivider()
            SettingText(
                "关掉后宠物收起，自动朗读与对话语音按钮按各自的开关继续工作 —— 三个能力互不牵连。"
            )
        }

        // ── 02 自动朗读 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("02 · 自动朗读")
        SettingsCard {
            SettingSwitchRow(
                title = "自动朗读 AI 回复",
                subtitle = "收到回复就用 TTS 念出来",
                checked = petPrefs.autoRead,
            ) { v -> scope.launch { VoicePetPrefs.setAutoRead(ctx, v) } }
            SettingDivider()
            SettingText(
                "朗读走「语音合成」页选定的引擎与服务商；宠物语音对话也用同一套全局设置，不需要分别配置。"
            )
        }

        // ── 03 对话语音按钮 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("03 · 对话语音按钮")
        SettingsCard {
            SettingSwitchRow(
                title = "输入框旁的语音按钮",
                subtitle = "长按说话、松手结束，识别结果填进输入框",
                checked = dialogVoice,
            ) { v ->
                dialogVoice = v
                VoiceFeaturePrefs.setDialogVoiceButton(ctx, v)
            }
            if (dialogVoice) {
                SettingDivider()
                val modelName = SttPrefs.getModelName(ctx).ifBlank { SttPrefs.getModelRef(ctx) }
                val options = listOf(
                    SttPrefs.SOURCE_LOCAL to "本地识别（设备原生）",
                    SttPrefs.SOURCE_MODEL to "云端模型（已配置的转写端点）",
                    SttPrefs.SOURCE_ONDEVICE to "端侧模型（离线）",
                )
                options.forEach { (id, label) ->
                    RadioRow(
                        selected = sttSource == id,
                        title = label,
                        note = if (id != SttPrefs.SOURCE_LOCAL && sttSource == id && modelName.isNotBlank()) {
                            "已配置：$modelName"
                        } else {
                            ""
                        },
                    ) {
                        sttSource = id
                        SttPrefs.setSource(ctx, id)
                    }
                }
                SettingDivider()
                SettingText("按钮与宠物共用同一套识别设置。云端 / 端侧引擎要先在「语音识别」里配好端点与模型。")
                SettingDivider()
                SettingNavRow(
                    title = "语音识别配置",
                    subtitle = if (sttSource == SttPrefs.SOURCE_LOCAL) {
                        "当前走设备原生识别，不经过云端"
                    } else {
                        "端点、转写模型、语言与实时回显"
                    },
                    value = when (sttSource) {
                        SttPrefs.SOURCE_MODEL -> "云端"
                        SttPrefs.SOURCE_ONDEVICE -> "端侧"
                        else -> "本地"
                    },
                ) { onOpenStt() }
            }
        }

        // ── 04 宠物绑定对话 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("04 · 宠物绑定对话")
        SettingsCard {
            SettingSwitchRow(
                title = "固定写进某个对话",
                subtitle = "默认跟随你当前正在看的对话；开启后固定写进下面选中的那个",
                checked = bindEnabled,
            ) { v ->
                bindEnabled = v
                val next = if (v) {
                    boundSession.ifBlank { conversations.firstOrNull()?.id?.toString() ?: "" }
                } else {
                    ""
                }
                boundSession = next
                scope.launch { VoicePetPrefs.setBoundSession(ctx, next.ifBlank { null }) }
            }
            if (bindEnabled) {
                SettingDivider()
                RadioRow(
                    selected = boundSession.isBlank(),
                    title = "跟随当前对话（自动）",
                    note = "",
                ) {
                    boundSession = ""
                    scope.launch { VoicePetPrefs.setBoundSession(ctx, null) }
                }
                if (conversations.isEmpty()) {
                    SettingDivider()
                    SettingText("还没有其它对话。先去聊几句，这里就会出现可选的对话。")
                } else {
                    conversations.forEach { c ->
                        SettingDivider()
                        RadioRow(
                            selected = boundSession == c.id.toString(),
                            title = c.title.ifBlank { "未命名对话" },
                            note = c.messages.lastOrNull()?.content
                                ?.replace('\n', ' ')?.trim()?.take(30).orEmpty(),
                        ) {
                            boundSession = c.id.toString()
                            scope.launch { VoicePetPrefs.setBoundSession(ctx, boundSession) }
                        }
                    }
                }
            }
        }

        // ── 05 后台自启动 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("05 · 后台自启动")
        SettingsCard {
            SettingSwitchRow(
                title = "开机自动拉起宠物",
                subtitle = "只挂通知栏待命，不主动录音，等你点它再开始",
                checked = autostart,
            ) { v ->
                autostart = v
                VoiceFeaturePrefs.setAutostart(ctx, v)
            }
            SettingDivider()
            SettingText(
                "开机后尝试启动前台服务（仅通知栏，不打开麦克风）。若厂商 ROM 限制自启动，" +
                    "需要在系统「电池 / 自启动管理」里允许 Seltran。"
            )
        }

        // ── 06 LLM 情绪标签 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("06 · LLM 情绪标签")
        SettingsCard {
            SettingSwitchRow(
                title = "让 AI 的回复带情绪",
                subtitle = "回复自然穿插情绪 / 语气，念出来更有温度。情绪来源跟随「语音合成」所选服务商。",
                checked = emotion,
            ) { v ->
                emotion = v
                VoiceFeaturePrefs.setEmotionTagsEnabled(ctx, v)
            }
            if (emotion) {
                SettingDivider()
                InfoBox(
                    if (localLike) {
                        "当前是系统朗读：不解析情绪标记，AI 只能用措辞 / 语气词体现情绪，朗读不会有额外起伏。" +
                            "想要真正的情绪朗读，请到「语音合成」切到云端服务商。"
                    } else if (isMimo) {
                        "当前播放服务商：$providerLabel。✅ 支持逐段中文括号标记（如 (开心)），也接受自然语言语气指令，做真实情感合成。"
                    } else if (naturalStyle) {
                        "当前播放服务商：$providerLabel（${styleModel}）。不解析括号标记，但这个模型支持 instructions 语气指令，" +
                            "合成前会先推导一句「情绪 / 语速 / 语气」再发送。"
                    } else {
                        "当前播放服务商：$providerLabel。这家既不解析括号标记，也不接受语气指令 —— " +
                            "情绪只能靠 AI 的措辞体现，朗读不会有额外起伏。想要真实情感合成请换成小米 MiMo 或 gpt-4o-mini-tts。"
                    }
                )
                SettingDivider()
                SettingText(
                    "换情绪效果要去「语音服务 → 语音合成」换服务商（小米 MiMo 的情感合成最完整）。" +
                        "自动朗读与语音对话都用这一份全局设置，不需要分别配置。"
                )
            }
        }
        SettingsHint("情绪标记只影响朗读，不会出现在聊天正文里。")

        // ── 07 语色路由 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("07 · 语色路由（AI 自动选角）")
        SettingsCard {
            SettingSwitchRow(
                title = "按内容自动分配音色",
                subtitle = "AI 为不同段落选不同音色（旁白 / 角色音），并可边播边合成、无缝衔接。",
                checked = routing,
            ) { v ->
                routing = v
                VoiceServiceCfg.setRoutingEnabled(ctx, v)
            }
            if (routing) {
                SettingDivider()
                InfoBox(
                    if (cloudLike && palette.isNotEmpty()) {
                        "✅ 当前播放服务商：$providerLabel。语色路由已可生效 —— 下面是这家服务商真实存在的音色，" +
                            "AI 只从这里面选角，解析不到就回落默认音，不会把中文标签当 voice id 发出去。"
                    } else if (cloudLike) {
                        "当前播放服务商：$providerLabel 没有预置音色（靠手填 / 设计 / 复刻），" +
                            "语色路由只能解析成你在配置页填的那一个音色。"
                    } else {
                        "当前是系统朗读：不解析语色标记。请到「语音合成」切换为云端服务商后再用这个功能。"
                    }
                )
                if (palette.isNotEmpty()) {
                    SettingDivider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text("可选语色（取自 $providerLabel 的真实音色）", fontSize = 11.sp, color = Ink3)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            palette.forEach { name ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Paper2)
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(name, fontSize = 11.sp, color = Ink2)
                                }
                            }
                        }
                    }
                }
                SettingDivider()
                SettingText(
                    "语色路由与「LLM 情绪标签」是两个独立功能 —— 情绪决定语气（文字里的 (开心) 等标记），" +
                        "音色由 AI 用 speak 工具的 voice 参数指定。多音色时 AI 会分多次调用 speak，" +
                        "每句设不同 voice，按序串行播放；不要在文字里写 (语色:xxx) 标记。"
                )
                SettingDivider()
                SettingNavRow(
                    title = "当前服务商与音色",
                    subtitle = providerCfg?.voice?.takeIf { it.isNotBlank() } ?: "未选音色",
                    value = providerLabel,
                ) { onOpenProviderConfig() }
            }
        }
        if (!cloudLike) {
            SettingsHint("语色路由只在云端朗读时生效；系统朗读只有一个音色。")
        }

        // ── 08 桌面宠物 ──
        Spacer(Modifier.height(12.dp))
        SettingsGroupTitle("08 · 桌面宠物")
        SettingsCard {
            SettingText(
                if (VoicePetState.shown) {
                    "宠物当前挂在桌面上（位置模式：${placeModeLabel(VoicePetState.placeMode)}）。"
                } else {
                    "宠物当前没有挂在桌面上（位置模式：${placeModeLabel(VoicePetState.placeMode)}）。"
                }
            )
            SettingDivider()
            SettingText(
                "语音状态（思考 / 工具调用 / 回复）会实时同步到这只宠物，桌面不会出现第二只。" +
                    "大小、角色包、互动动作、位置模式都在「宠物形象与位置模式」里改。"
            )
            SettingDivider()
            SettingNavRow(
                title = "宠物形象与位置模式",
                subtitle = "自由漂浮 / 桌面走动 / 固定钉住",
                value = placeModeLabel(VoicePetState.placeMode),
            ) { onOpenPetSettings() }
        }

        Spacer(Modifier.height(18.dp))
    }
}

/* ───────────── 本页的小组件（与设置其余页面同一套排版） ───────────── */

@Composable
private fun SettingText(text: String, tone: Color = Ink3) {
    Text(
        text,
        fontSize = 11.sp,
        color = tone,
        lineHeight = 16.sp,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

@Composable
private fun InfoBox(text: String, tone: Color = AccentInk) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(AccentSoft)
            .padding(12.dp),
    ) {
        Text(text, fontSize = 11.sp, color = tone, lineHeight = 16.sp)
    }
}

/** 单选行：圆点 + 标题 + 一行附加说明（无箭头，点了就地生效）。 */
@Composable
private fun RadioRow(selected: Boolean, title: String, note: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(13.dp)
                .background(if (selected) Ink else Ink4.copy(alpha = 0.35f), CircleShape)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = Ink, maxLines = 1)
            if (note.isNotBlank()) {
                Text(note, fontSize = 11.sp, color = Ink3, maxLines = 1)
            }
        }
    }
}

private fun placeModeLabel(mode: String): String = when (mode) {
    PetFloat.MODE_FREEROAM -> "自由漂浮"
    PetFloat.MODE_PINNED -> "固定钉住"
    else -> "桌面走动"
}
