package com.seltran.voicepet.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 语音**识别**的独立模型配置 + 语音服务的行为开关。
 *
 * 合成的模型配置不在这里：云端合成是一整套服务商体系，配置由旧版原样搬来的
 * [TtsProviderPrefs]（服务商 + 每家的字段/音色/格式/风格标签）持有，
 * 在「语音合成 → 云模型配置」里编辑。这里只留识别端点与跨引擎的行为开关。
 *
 * 识别为什么需要独立端点：主模型通常是 DeepSeek / Qwen 这类纯文本端点，
 * 根本没有 `/audio/transcriptions`。识别必须能单独指向支持音频的端点。
 *
 * 用 SharedPreferences 而不是 DataStore：音频线程（录音、转写）需要**同步**读取，
 * DataStore 只能 suspend 读。主模型的镜像由 Service 用 [VoicePetCloudCfg] 写入。
 */
object VoiceServiceCfg {

    private const val PREFS = "seltran_voice_service"

    private const val K_STT_FOLLOW = "stt_follow_main"
    private const val K_STT_URL = "stt_url"
    private const val K_STT_KEY = "stt_key"
    private const val K_STT_MODEL = "stt_model"

    private const val K_ROUTING = "voice_color_routing"

    /** 一个语音端点。followMain=true 时下面三项被忽略（模型名除外，见 [sttResolved]）。 */
    data class Endpoint(
        val followMain: Boolean = true,
        val url: String = "",
        val key: String = "",
        val model: String = "",
    )

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── 识别 ──

    fun stt(ctx: Context): Endpoint = prefs(ctx).let {
        Endpoint(
            followMain = it.getBoolean(K_STT_FOLLOW, true),
            url = it.getString(K_STT_URL, "") ?: "",
            key = it.getString(K_STT_KEY, "") ?: "",
            model = it.getString(K_STT_MODEL, "") ?: "",
        )
    }

    fun setStt(ctx: Context, e: Endpoint) = prefs(ctx).edit()
        .putBoolean(K_STT_FOLLOW, e.followMain)
        .putString(K_STT_URL, e.url)
        .putString(K_STT_KEY, e.key)
        .putString(K_STT_MODEL, e.model)
        .apply()

    /** 没填模型时的兜底名。必须与端点支持的模型对得上，否则请求必然 400。 */
    const val DEFAULT_STT_MODEL = "whisper-1"

    /**
     * 识别端点的最终三元组 (url, key, model)。
     *
     * 🔴 「跟随主模型」只借**地址与密钥**，绝不借模型名。
     * 主模型通常是 deepseek-chat / qwen-plus 这类纯文本模型，把它填进 `model`
     * 去请求 `/audio/transcriptions` 就是 400。
     */
    fun sttResolved(ctx: Context): Triple<String, String, String> {
        val e = stt(ctx)
        val mirrorUrl = VoicePetCloudCfg.url(ctx)
        val mirrorKey = VoicePetCloudCfg.key(ctx)
        val url = if (e.followMain) mirrorUrl.ifBlank { e.url } else e.url.ifBlank { mirrorUrl }
        val key = if (e.followMain) mirrorKey.ifBlank { e.key } else e.key.ifBlank { mirrorKey }
        val model = e.model.ifBlank { DEFAULT_STT_MODEL }
        return Triple(url, key, model)
    }

    fun sttReady(ctx: Context): Boolean =
        sttResolved(ctx).let { it.first.isNotBlank() && it.second.isNotBlank() }

    /** 给设置页用的一句话回显：让它能直接看到「现在真正会发什么」。 */
    fun sttSummary(ctx: Context): String {
        val (url, key, model) = sttResolved(ctx)
        if (url.isBlank() || key.isBlank()) return "未就绪：端点地址或密钥为空"
        return "生效：${url.trimEnd('/')} · $model"
    }

    // ── 音色路由（跨引擎行为开关）──

    fun routingEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(K_ROUTING, true)
    fun setRoutingEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(K_ROUTING, v).apply()
}
