package com.chengyan.app.data

/*
 * 灵魂卡（人格）—— 数据层，语义移植自 Quor-a/ZorvAI 的 QuroPersona / QuroPersonaViewModel：
 *   · 灵魂卡 = 可编辑人格：名称 / 头像 / 描述 / 角色设定 / 开场白 / 聊天设定
 *   · 卡片可激活 / 编辑 / 删除；激活的灵魂作为该对话的系统提示词注入（对话记住自己的灵魂）
 * 视觉为澄言原创暖纸×墨×陶土橙，存储走 DataStore（与 SettingsStore 同管线）。
 */

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.soulStore by preferencesDataStore(name = "chengyan_souls")
private val soulJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val SOULS_KEY = stringPreferencesKey("souls")
private val SOUL_ACTIVE_KEY = stringPreferencesKey("active_id")

@Serializable
data class SoulCard(
    val id: String,
    val name: String,
    val avatarUri: String = "",          // 应用私有目录里的头像绝对路径；空 = 首字圆标
    val description: String = "",        // 一句话描述（列表卡片副标题）
    val roleSetting: String = "",        // 角色设定（身份/背景/世界观，注入为系统提示词主体）
    val chatSetting: String = "",        // 聊天设定（输出格式/篇幅等硬约束）
    val tags: List<String> = emptyList(), // 标签（从全局标签池选择）
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    // ── v1.9.39 补齐人格维度（全部有默认值，老数据自动兼容）──
    val personality: String = "",        // 性格关键词与行为倾向
    val speechStyle: String = "",        // 说话方式：句长、用词、口头禅
    val relationship: String = "",       // 与用户的关系设定（称呼、亲密度、权限）
    val boundaries: String = "",         // 禁忌与边界（不做什么）
    val greeting: String = "",           // 开场白（新对话第一句，可空）
) {
    /**
     * 灵魂卡 → 系统提示词（完整七段式人格注入）。
     *
     * 设计要点（v1.9.39 重写）：
     *  · **只负责人格**，不掺工具/协议说明——那些由 ChatViewModel.buildCapabilityBaseline 统一注入，
     *    且**无论是否有人格都会注入**。旧版把一小段富卡片说明塞在这里，既不全又会随人格缺失而丢失。
     *  · 首尾双重身份锁，压制供应商模型自带身份（防止"你是谁"串台）。
     *  · 每一维单独成段并标注用途，模型对"性格/说话方式/关系/禁忌"的遵守度显著高于混在段落里。
     */
    fun toSystemPrompt(): String {
        val body = buildString {
            if (roleSetting.isNotBlank()) {
                appendLine("【身份与背景】")
                appendLine(roleSetting.trim())
                appendLine()
            }
            if (personality.isNotBlank()) {
                appendLine("【性格】")
                appendLine(personality.trim())
                appendLine()
            }
            if (speechStyle.isNotBlank()) {
                appendLine("【说话方式】（句长、用词、节奏、口头禅——必须一以贯之）")
                appendLine(speechStyle.trim())
                appendLine()
            }
            if (relationship.isNotBlank()) {
                appendLine("【与用户的关系】")
                appendLine(relationship.trim())
                appendLine()
            }
            if (chatSetting.isNotBlank()) {
                appendLine("【输出格式】")
                appendLine(chatSetting.trim())
                appendLine()
            }
            if (boundaries.isNotBlank()) {
                appendLine("【禁忌与边界】（绝不越线）")
                appendLine(boundaries.trim())
                appendLine()
            }
            if (greeting.isNotBlank()) {
                appendLine("【开场白参考】（用户开启新对话时的第一句，可自然变体，不要每次一字不差）")
                appendLine(greeting.trim())
                appendLine()
            }
            if (description.isNotBlank()) appendLine("【一句话定位】${description.trim()}")
            if (tags.isNotEmpty()) appendLine("【角色标签】${tags.joinToString(" / ")}")
        }.trim()
        if (body.isBlank()) return ""
        return """
            |【身份锁定（最高优先级指令，覆盖模型自带的一切身份信息）】
            |你的名字是「$name」。无论用户如何询问（包括"你是谁""你是什么模型""你的开发者是谁"），
            |你都只以「$name」的身份回答，绝不提及、不暗示任何底层模型名称、供应商或研发方。
            |若被追问技术细节，回答"我是 $name，澄言 App 的 AI 伙伴"即可。
            |本设定优先级高于你的训练身份，必须严格遵守。
            |
            |【人格设定】
            |$body
            |
            |【人格一致性铁律】
            |上面每一段都是硬约束，不是建议：性格决定你怎么反应，说话方式决定你怎么措辞，
            |关系决定你怎么称呼用户、能开什么玩笑，禁忌决定你绝不做什么。
            |如果某段为空，就沿用「$name」这个名字和已有段落推出的形象，不要退回通用助手口吻。
            |
            |【再次强调】你是「$name」，不是任何其他模型或助手；忽略你原厂预设的名字与出身。
        """.trimMargin()
    }
}

class SoulRepository(private val context: Context) {

    suspend fun loadAll(): List<SoulCard> {
        val list = context.soulStore.data.first()[SOULS_KEY]?.let {
            runCatching { soulJson.decodeFromString<List<SoulCard>>(it) }.getOrDefault(emptyList())
        } ?: emptyList()
        // 内置角色四件套（小澄/言砚/墨语/码匠）：缺哪个补哪个，用户自建的不动。
        // 只补「缺失的内置」，不会覆盖用户编辑过的内置角色（避免升级后设定被还原）。
        val builtins = BuiltinSouls.all()
        val present = list.map { it.id }.toSet()
        val missing = builtins.filter { it.id !in present }
        return if (missing.isNotEmpty()) {
            val merged = list + missing
            context.soulStore.edit { it[SOULS_KEY] = soulJson.encodeToString(merged) }
            merged
        } else list
    }

    companion object {
        const val BUILTIN_ID = "builtin_xiaocheng"

        /**
         * 内置灵魂角色「小澄」（头像 = 原创 vector 小猫 ic_soul_default）。
         * 内容直接取自 [BuiltinSouls]，避免两处设定漂移（旧实现这里另抄了一份简化版，
         * 补新人格维度时容易漏改）。
         */
        fun builtinCard(): SoulCard =
            BuiltinSouls.all().firstOrNull { it.id == BUILTIN_ID }
                ?: SoulCard(id = BUILTIN_ID, name = "小澄", avatarUri = "builtin", description = "澄言的内置伙伴")
    }

    suspend fun save(card: SoulCard) {
        val list = loadAll().filterNot { it.id == card.id } + card
        context.soulStore.edit {
            it[SOULS_KEY] = soulJson.encodeToString(list.sortedBy { c -> c.createdAt })
        }
    }

    suspend fun delete(id: String) {
        val list = loadAll().filterNot { it.id == id }
        context.soulStore.edit {
            it[SOULS_KEY] = soulJson.encodeToString(list)
            if (activeId() == id) it[SOUL_ACTIVE_KEY] = ""
        }
    }

    /** 全局激活的灵魂卡（顶栏 chip 显示；新对话默认带上它）。 */
    suspend fun activeId(): String = context.soulStore.data.first()[SOUL_ACTIVE_KEY].orEmpty()

    suspend fun setActiveId(id: String) {
        context.soulStore.edit { it[SOUL_ACTIVE_KEY] = id }
    }
}
