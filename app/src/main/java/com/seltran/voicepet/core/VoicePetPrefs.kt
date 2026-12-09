package com.seltran.voicepet.core

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.voicePetDataStore by preferencesDataStore("seltran_voice_pet")

/**
 * 悬浮宠物 + 语音服务偏好。
 *
 * 只存**宠物自身**的状态与行为，不存语音引擎选择（那由旧版原样搬来的
 * SttPrefs / TtsPrefs 持有，两处各存一份开关的结果就是"设置里选了云端、服务仍走系统"）。
 *
 * 字段对齐旧版 `PetSettingsScreen`：
 *   显示 / 点击说话 / 长按互动 / 状态气泡 / 思考匹配 / 自由位置（本 App 用三档位置模式）
 *   / 宠物大小 / 动作间隔 / 自定义互动动作。
 *
 * 用 DataStore 而不是 SharedPreferences：显示状态会被设置页、通知栏按钮、顶栏菜单
 * 三处同时读写，Flow 可以让三处自动同步，不必手动发广播。
 */
object VoicePetPrefs {
    private val KEY_ENABLED = booleanPreferencesKey("enabled")
    private val KEY_SHOWN = booleanPreferencesKey("shown")
    private val KEY_AUTO_READ = booleanPreferencesKey("auto_read")
    private val KEY_BOUND_SESSION = stringPreferencesKey("bound_session")
    private val KEY_SPEC_NAME = stringPreferencesKey("spec_name")
    private val KEY_SPEC_FORM = stringPreferencesKey("spec_form")
    private val KEY_SPEC_SIZE = stringPreferencesKey("spec_size")

    // ── 行为（对应旧版功能设置 / 行为 / 外观）──
    private val KEY_TAP_TALK = booleanPreferencesKey("tap_talk")
    private val KEY_LONG_PRESS_INTERACT = booleanPreferencesKey("long_press_interact")
    private val KEY_BUBBLE = booleanPreferencesKey("bubble_enabled")
    private val KEY_THINK_MATCH = booleanPreferencesKey("think_match")
    private val KEY_PET_SCALE = floatPreferencesKey("pet_scale")
    private val KEY_ACTION_INTERVAL = intPreferencesKey("action_interval_sec")
    private val KEY_CUSTOM_INTERACTIONS = stringPreferencesKey("custom_interactions")
    /**
     * 当前启用的宠物包目录名（filesDir/desktop_pets/<dirName>）。
     *
     * 🔴 空值/null 与空串是两件事：
     *    - 键不存在（null）= 用户从没选过 → 用随 APK 内置的包；
     *    - 空串 = 用户显式选了「不用角色包」→ 回落到矢量宠物。
     * 没有这个键之前，导入的包装进来了却永远不会被渲染层读到（只认内置包）。
     */
    private val KEY_PACK_DIR = stringPreferencesKey("pack_dir")

    /** 宠物大小的可选区间：太小看不清，太大会盖住半个屏幕。 */
    const val SCALE_MIN = 0.5f
    const val SCALE_MAX = 1.6f

    /** 待机小动作间隔的区间（秒）。 */
    const val INTERVAL_MIN = 8
    const val INTERVAL_MAX = 180

    data class Prefs(
        val enabled: Boolean = false,
        val shown: Boolean = false,
        val autoRead: Boolean = true,
        val boundSession: String? = null,
        val specName: String = "小墨",
        val specForm: String = "blob",
        val specSize: Float = 88f,
        /** 轻点宠物开始语音对话。关掉后宠物只做动画，不会自己开口。 */
        val tapToTalk: Boolean = true,
        /** 长按宠物弹出互动菜单。关掉后长按不触发（只剩拖动）。 */
        val longPressInteract: Boolean = true,
        /** 状态气泡：思考/工具/生成/回复的文字提示。 */
        val bubbleEnabled: Boolean = true,
        /** AI 思考时同步播思考动画。关掉则保持当前基础动作。 */
        val thinkMatch: Boolean = true,
        /** 宠物显示倍率（相对宠物包声明的尺寸）。 */
        val petScale: Float = 1f,
        /** 待机小动作间隔（秒）。 */
        val actionIntervalSec: Int = 33,
        /** 自定义互动动作（与宠物包内置的合并后进菜单）。 */
        val customInteractions: List<PetPack.Interaction> = emptyList(),
        /** 当前启用的宠物包目录名；null = 还没选过（用内置），"" = 显式不用角色包。 */
        val packDir: String? = null,
    ) {
        val spec: PetSpec get() = PetSpec(
            name = specName,
            form = specForm,
            size = specSize,
            // body/eye/accent 走 PetSpec 默认（Seltran 墨灰配色），不存盘
        )
    }

    /** 设置页 collect 这个 Flow，三处入口自动同步。 */
    fun flow(ctx: Context): Flow<Prefs> = ctx.voicePetDataStore.data.map { p ->
        Prefs(
            enabled = p[KEY_ENABLED] ?: false,
            shown = p[KEY_SHOWN] ?: false,
            autoRead = p[KEY_AUTO_READ] ?: true,
            boundSession = p[KEY_BOUND_SESSION],
            specName = p[KEY_SPEC_NAME] ?: "小墨",
            specForm = p[KEY_SPEC_FORM] ?: "blob",
            specSize = p[KEY_SPEC_SIZE]?.toFloatOrNull() ?: 88f,
            tapToTalk = p[KEY_TAP_TALK] ?: true,
            longPressInteract = p[KEY_LONG_PRESS_INTERACT] ?: true,
            bubbleEnabled = p[KEY_BUBBLE] ?: true,
            thinkMatch = p[KEY_THINK_MATCH] ?: true,
            petScale = (p[KEY_PET_SCALE] ?: 1f).coerceIn(SCALE_MIN, SCALE_MAX),
            actionIntervalSec = (p[KEY_ACTION_INTERVAL] ?: 33).coerceIn(INTERVAL_MIN, INTERVAL_MAX),
            customInteractions = parseInteractions(p[KEY_CUSTOM_INTERACTIONS]),
            packDir = p[KEY_PACK_DIR],
        )
    }

    /** Service 启动时一次性读取。 */
    suspend fun snapshot(ctx: Context): Prefs = flow(ctx).first()

    suspend fun setEnabled(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_ENABLED] = v }
    suspend fun setShown(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_SHOWN] = v }
    suspend fun setAutoRead(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_AUTO_READ] = v }
    suspend fun setTapToTalk(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_TAP_TALK] = v }
    suspend fun setLongPressInteract(ctx: Context, v: Boolean) =
        ctx.voicePetDataStore.edit { it[KEY_LONG_PRESS_INTERACT] = v }
    suspend fun setBubbleEnabled(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_BUBBLE] = v }
    suspend fun setThinkMatch(ctx: Context, v: Boolean) = ctx.voicePetDataStore.edit { it[KEY_THINK_MATCH] = v }
    suspend fun setPetScale(ctx: Context, v: Float) = ctx.voicePetDataStore.edit {
        it[KEY_PET_SCALE] = v.coerceIn(SCALE_MIN, SCALE_MAX)
    }
    suspend fun setActionIntervalSec(ctx: Context, v: Int) = ctx.voicePetDataStore.edit {
        it[KEY_ACTION_INTERVAL] = v.coerceIn(INTERVAL_MIN, INTERVAL_MAX)
    }

    /** null = 清除选择（回到内置包）；空串 = 显式不用角色包。 */
    suspend fun setPackDir(ctx: Context, v: String?) = ctx.voicePetDataStore.edit {
        if (v == null) it.remove(KEY_PACK_DIR) else it[KEY_PACK_DIR] = v
    }

    suspend fun setBoundSession(ctx: Context, v: String?) = ctx.voicePetDataStore.edit {
        if (v == null) it.remove(KEY_BOUND_SESSION) else it[KEY_BOUND_SESSION] = v
    }
    suspend fun setSpec(ctx: Context, spec: PetSpec) = ctx.voicePetDataStore.edit {
        it[KEY_SPEC_NAME] = spec.name
        it[KEY_SPEC_FORM] = spec.form
        it[KEY_SPEC_SIZE] = spec.size.toString()
    }

    // ── 自定义互动动作 ──

    /**
     * 存成 JSON 数组：每项 {id,label,icon,animation,enabled,order}。
     * 不用逗号分隔的文本 —— 互动里出现一个逗号就把整条吃掉，用户没法排查。
     */
    private fun parseInteractions(raw: String?): List<PetPack.Interaction> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val label = o.optString("label").trim()
                if (label.isEmpty()) return@mapNotNull null
                PetPack.Interaction(
                    id = o.optString("id").ifBlank { "custom_$i" },
                    label = label,
                    icon = o.optString("icon", "spark"),
                    animation = o.optString("animation").ifBlank { null },
                    prompt = o.optString("prompt").ifBlank { label },
                    enabled = o.optBoolean("enabled", true),
                    order = o.optInt("order", 1000 + i),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeInteractions(list: List<PetPack.Interaction>): String {
        val arr = JSONArray()
        list.forEachIndexed { i, it ->
            arr.put(
                JSONObject()
                    .put("id", it.id.ifBlank { "custom_$i" })
                    .put("label", it.label)
                    .put("icon", it.icon)
                    .put("animation", it.animation ?: "")
                    .put("prompt", it.prompt)
                    .put("enabled", it.enabled)
                    .put("order", it.order)
            )
        }
        return arr.toString()
    }

    suspend fun setCustomInteractions(ctx: Context, list: List<PetPack.Interaction>) =
        ctx.voicePetDataStore.edit { it[KEY_CUSTOM_INTERACTIONS] = writeInteractions(list) }

    suspend fun addCustomInteraction(ctx: Context, item: PetPack.Interaction) {
        val cur = snapshot(ctx).customInteractions
        setCustomInteractions(ctx, cur + item.copy(order = 1000 + cur.size))
    }

    suspend fun removeCustomInteraction(ctx: Context, id: String) {
        val cur = snapshot(ctx).customInteractions
        setCustomInteractions(ctx, cur.filterNot { it.id == id })
    }
}
