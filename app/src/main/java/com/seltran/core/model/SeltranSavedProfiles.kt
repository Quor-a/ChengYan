package com.seltran.core.model

/*
 * 完整移植自 开源上游
 * app/src/main/java/seltran/core/model/SeltranSavedProfiles.kt
 * 仅改包名。
 */

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * 单条已保存的模型配置预设（原创）。
 *
 * 用户可在「模型配置」页将当前配置保存为一个命名预设，
 * 之后在模型选择中快速切换，无需每次手动填 BaseURL / API Key。
 */
data class SeltranSavedProfile(
    val id: String = "",                    // UUID，唯一标识
    val name: String = "",                   // 用户给的名字，如 "我的 DeepSeek"
    val provider: String = "OPENAI",         // 厂商枚举名 / 自定义名称
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val temperature: Float = 0.7f,
    val maxTokens: Int = 2048,
    val enableTools: Boolean = true,
    val isCustomProvider: Boolean = false,   // 是否为用户自建厂商
    val customProviderName: String = "",     // 自定义厂商展示名
    val createdAt: Long = 0L,
)

/** 将当前活跃配置转为可保存的 Profile。 */
fun SeltranModelConfig.toProfile(name: String): SeltranSavedProfile {
    return SeltranSavedProfile(
        id = java.util.UUID.randomUUID().toString(),
        name = name,
        provider = this.provider,
        baseUrl = this.baseUrl,
        apiKey = this.apiKey,
        model = this.model,
        temperature = this.temperature,
        maxTokens = this.maxTokens,
        enableTools = this.enableTools,
        isCustomProvider = false,
        createdAt = System.currentTimeMillis(),
    )
}

/**
 * 已保存预设仓库（原创）：用 SharedPreferences 存储多条 JSON 序列化的预设。
 *
 * 存储键：`seltran_saved_profiles` → JSONArray 字符串。
 */
class SeltranSavedProfileRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("seltran_saved_profiles", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_PROFILES = "profiles_json"
    }

    fun loadAll(): List<SeltranSavedProfile> {
        val raw = prefs.getString(KEY_PROFILES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                jsonToProfile(arr.getJSONObject(i))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(profile: SeltranSavedProfile) {
        val list = loadAll().toMutableList()
        // 如果已存在同 id 的，替换；否则追加
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(profile)
        persist(list)
    }

    fun delete(profileId: String) {
        val list = loadAll().toMutableList().filter { it.id != profileId }.toMutableList()
        persist(list)
    }

    /**
     * 用一个 Profile 覆写当前活跃配置。
     *
     * 🔴 旧实现是 `SeltranModelConfig(provider=…, baseUrl=…, …)` **构造器**，
     *    也就是新建一个只填了 7 个字段的对象 —— profile 里没有的字段全部退回默认值：
     *    contextWindow / modelContextLength / maxToolRounds / contextCompressThreshold /
     *    contextSoftTrimThreshold / useFullTools / skillToolsEnabled / maxSkillTools / local* ……
     *    结果就是「切一下模型，我的上下文窗口、压缩阀值、工具开关全被重置了」。
     *    这正是用户说的"功能逻辑乱七八糟"。
     *
     * 现在改成在**当前配置上 copy**：只有 profile 真正携带的那几项被覆盖，其余一律保持原样。
     */
    fun applyToConfig(profile: SeltranSavedProfile, configRepo: SeltranModelConfigRepository) {
        val cur = configRepo.load()
        configRepo.save(
            cur.copy(
                provider = profile.provider,
                baseUrl = profile.baseUrl,
                apiKey = profile.apiKey,
                model = profile.model,
                temperature = profile.temperature,
                maxTokens = profile.maxTokens,
                enableTools = profile.enableTools,
                // 换了接入点 → 旧接入点回填的模型上下文长度不再可信，清 0 让它按新接入点重新回填；
                // 接入点没变（只是换了个模型名）则保留。
                modelContextLength = if (profile.baseUrl.trim().trimEnd('/') == cur.baseUrl.trim().trimEnd('/')) {
                    cur.modelContextLength
                } else 0,
            )
        )
    }

    private fun persist(list: List<SeltranSavedProfile>) {
        prefs.edit {
            putString(KEY_PROFILES, JSONArray().also { arr ->
                list.forEach { p -> arr.put(profileToJson(p)) }
            }.toString())
        }
    }

    private fun profileToJson(p: SeltranSavedProfile): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("provider", p.provider)
        put("baseUrl", p.baseUrl)
        put("apiKey", p.apiKey)
        put("model", p.model)
        put("temperature", p.temperature.toDouble())
        put("maxTokens", p.maxTokens)
        put("enableTools", p.enableTools)
        put("isCustomProvider", p.isCustomProvider)
        put("customProviderName", p.customProviderName)
        put("createdAt", p.createdAt)
    }

    private fun jsonToProfile(o: JSONObject): SeltranSavedProfile = SeltranSavedProfile(
        id = o.optString("id", ""),
        name = o.optString("name", ""),
        provider = o.optString("provider", "OPENAI"),
        baseUrl = o.optString("baseUrl", ""),
        apiKey = o.optString("apiKey", ""),
        model = o.optString("model", ""),
        temperature = o.optDouble("temperature", 0.7).toFloat(),
        maxTokens = o.optInt("maxTokens", 2048),
        enableTools = o.optBoolean("enableTools", true),
        isCustomProvider = o.optBoolean("isCustomProvider", false),
        customProviderName = o.optString("customProviderName", ""),
        createdAt = o.optLong("createdAt", 0L),
    )
}
