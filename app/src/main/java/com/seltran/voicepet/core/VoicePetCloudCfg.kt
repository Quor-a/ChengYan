package com.seltran.voicepet.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 云端语音的**同步配置缓存**。
 *
 * 为什么需要这一层：Seltran 的模型配置存在 DataStore 里（suspend 读），而旧版搬过来的
 * `TtsHolder` / `SttRecorder` 是在音频线程里**同步**判断「云端是否可用」的
 * （`TtsProviderPrefs.isConfigured`）。DataStore 不能同步读，所以由 Service 在拿到
 * 配置后写一份镜像到这里，音频线程同步读，两边永远同源。
 *
 * 只存**当前生效**的一份，不存历史、不做预设列表——预设管理归设置页。
 */
object VoicePetCloudCfg {

    private const val PREFS = "seltran_voicepet_cloud"
    private const val K_URL = "url"
    private const val K_KEY = "key"
    private const val K_MODEL = "chat_model"
    private const val K_TTS_MODEL = "tts_model"
    private const val K_TTS_VOICE = "tts_voice"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 由 Service 在每次读到 SettingsStore 配置后调用。 */
    fun sync(
        ctx: Context,
        url: String,
        key: String,
        chatModel: String,
        ttsModel: String = "tts-1",
        ttsVoice: String = "alloy",
    ) {
        prefs(ctx).edit()
            .putString(K_URL, url)
            .putString(K_KEY, key)
            .putString(K_MODEL, chatModel)
            .putString(K_TTS_MODEL, ttsModel)
            .putString(K_TTS_VOICE, ttsVoice)
            .apply()
    }

    fun url(ctx: Context): String = prefs(ctx).getString(K_URL, "") ?: ""
    fun key(ctx: Context): String = prefs(ctx).getString(K_KEY, "") ?: ""
    fun chatModel(ctx: Context): String = prefs(ctx).getString(K_MODEL, "") ?: ""
    fun ttsModel(ctx: Context): String = prefs(ctx).getString(K_TTS_MODEL, "tts-1") ?: "tts-1"
    fun ttsVoice(ctx: Context): String = prefs(ctx).getString(K_TTS_VOICE, "alloy") ?: "alloy"

    /** 云端可用 = 有地址 + 有密钥。缺一不可，否则请求必然 401/404，不如直接不进云路径。 */
    fun isConfigured(ctx: Context): Boolean = url(ctx).isNotBlank() && key(ctx).isNotBlank()
}
