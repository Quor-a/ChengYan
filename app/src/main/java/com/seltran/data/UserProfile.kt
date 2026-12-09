package com.seltran.data

/*
 * 用户资料 —— 设置里的「用户资料」：头像 + 用户名称。
 * 设置后全局显示：用户消息行的头像与名字替换「你」占位。
 * 存储走 DataStore（与 SettingsStore/SoulRepository 同管线）。
 */

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.userStore by preferencesDataStore(name = "seltran_user")
private val userJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val USER_KEY = stringPreferencesKey("profile")

@Serializable
data class UserProfile(
    val name: String = "",               // 用户自己填的名字；空 = 显示「你」，AI 不得臆造称呼
    val nickname: String = "",           // 希望 AI 怎么称呼（可空）
    val avatarUri: String = "",          // 应用私有目录里的头像绝对路径；空 = 「你」字圆标
    val city: String = "",               // 城市（可空）
    val occupation: String = "",         // 职业（可空）
    val birthday: String = "",           // 生日/纪念日（可空）
    val preferences: List<String> = emptyList(), // 偏好/习惯，AI 可记录
    val facts: List<String> = emptyList(),       // AI 在对话中自动记住的事实（最多 40 条）
) {
    /** AI 应使用的称呼：用户没填就空，绝不能自己起名字。 */
    val addressName: String get() = name.ifBlank { nickname }

    fun withFact(fact: String): UserProfile {
        val v = fact.trim().take(120)
        if (v.isBlank() || v in facts) return this
        return copy(facts = (facts + v).takeLast(40))
    }
}

class UserProfileRepository(private val context: Context) {
    suspend fun load(): UserProfile =
        context.userStore.data.first()[USER_KEY]?.let {
            runCatching { userJson.decodeFromString<UserProfile>(it) }.getOrDefault(UserProfile())
        } ?: UserProfile()

    suspend fun save(p: UserProfile) {
        context.userStore.edit { it[USER_KEY] = userJson.encodeToString(p) }
    }
}
