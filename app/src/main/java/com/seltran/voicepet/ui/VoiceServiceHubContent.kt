package com.seltran.voicepet.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Ok
import com.seltran.voicepet.core.SttPrefs
import com.seltran.voicepet.core.TtsPrefs
import com.seltran.voicepet.core.TtsProviderPrefs
import com.seltran.voicepet.core.TtsProviders
import com.seltran.voicepet.core.VoiceServiceCfg

/**
 * 语音服务（总入口）。
 *
 * 结构与旧版的一致：先一句说明，再按能力分层给三个入口——
 * 语音合成 / 语音识别 / 语音设置。
 *
 * 多出来的一块是「当前生效」：把运行时**真正解析出来的**端点与模型直接写在首页。
 * 之前配置对不上，是因为页面只显示你填了什么，没人告诉你引擎最终拿了什么；
 * 这里两行对比一看就知道是「没填」「填了但被跟随主模型覆盖」还是「已经生效」。
 */
@Composable
fun VoiceServiceHubContent(
    onOpenTts: () -> Unit = {},
    onOpenStt: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val ttsSource = TtsPrefs.getSource(ctx) == TtsPrefs.SOURCE_LOCAL
    val sttSource = SttPrefs.getSource(ctx) == SttPrefs.SOURCE_MODEL
    // 云端的真值只有一个来源：旧版搬来的服务商体系，
    // 不再从这里另算一份端点。
    val providerId = TtsProviderPrefs.getProvider(ctx)
    val providerDef = TtsProviders.byId(providerId)
    val providerCfg = TtsProviderPrefs.getConfig(ctx, providerId)
    val ttsReady = TtsProviderPrefs.isConfiguredFor(ctx, providerId)
    val sttReady = VoiceServiceCfg.sttReady(ctx)

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(
            "语音能力的总入口。识别负责把说的话转成文字，合成负责把回复念出来，两边可以各用各的引擎。",
            fontSize = 11.sp, color = Ink2, lineHeight = 16.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
        )

        SettingsGroupTitle("能力")
        SettingsCard {
            SettingNavRow(
                title = "语音合成",
                subtitle = when {
                    ttsSource -> "系统朗读 · 离线可用"
                    providerDef == null -> "服务商目录里没有 $providerId"
                    ttsReady -> "${providerDef.name} · 已就绪"
                    else -> "${providerDef.name} · 缺配置"
                },
                value = when {
                    ttsSource -> "系统"
                    ttsReady -> providerDef?.name ?: "云端"
                    else -> "缺配置"
                },
            ) { onOpenTts() }
            SettingNavRow(
                title = "语音识别",
                subtitle = when {
                    !sttSource -> "系统识别 · 离线可用"
                    sttReady -> "云端转写 · 已就绪"
                    else -> "云端转写 · 端点未配置"
                },
                value = if (!sttSource) "系统" else if (sttReady) "云端" else "缺配置",
            ) { onOpenStt() }
            SettingNavRow(
                title = "语音设置",
                subtitle = "自动朗读、情绪标签、音色路由与音色表",
            ) { onOpenVoiceSettings() }
        }

        SettingsGroupTitle("当前生效")
        SettingsCard {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(
                    if (ttsSource) "合成：系统朗读（不经过云端）"
                    else "合成：" + ttsSummaryLine(providerDef?.name ?: providerId, providerCfg.model, providerCfg.voice) +
                        (if (ttsReady) "" else "  ← 缺必填字段，去「服务商配置」补"),
                    fontSize = 11.sp,
                    color = when {
                        ttsSource -> Ink3
                        ttsReady -> Ok
                        else -> Err
                    },
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (!sttSource) "识别：系统识别（不经过云端）"
                    else "识别：" + VoiceServiceCfg.sttSummary(ctx) + (if (sttReady) "" else "  ← 需补地址或密钥"),
                    fontSize = 11.sp,
                    color = when {
                        !sttSource -> Ink3
                        sttReady -> Ok
                        else -> Err
                    },
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "合成的模型、音色、输出格式由服务商自己定义，不在「跟随主模型」里算；识别才借主模型的地址与密钥。",
                    fontSize = 10.sp, color = Ink4, lineHeight = 14.sp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        SettingsHint(
            "云端合成有 13 家服务商（Edge、OpenAI、MiniMax、硅基流动、火山、讯飞、腾讯、小米 MiMo…），" +
                "每家的字段与音色都不一样，在「语音合成 → 服务商配置」里按服务商自己的定义填。"
        )
        Spacer(Modifier.height(18.dp))
    }
}

/** 「当前生效」那一行的合成回显：只写真正会发出去的服务商 / 模型 / 音色。 */
private fun ttsSummaryLine(providerName: String, model: String, voice: String): String {
    val m = model.ifBlank { "默认模型" }
    val v = voice.ifBlank { "未选音色" }
    return "$providerName · $m · $v"
}
