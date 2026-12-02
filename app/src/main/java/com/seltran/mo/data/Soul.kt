package com.seltran.mo.data

/*
 * 灵魂卡（人格）—— 数据层，语义移植自 开源上游 的 SeltranPersona / SeltranPersonaViewModel：
 *   · 灵魂卡 = 可编辑人格：名称 / 头像 / 描述 / 角色设定 / 开场白 / 聊天设定
 *   · 卡片可激活 / 编辑 / 删除；激活的灵魂作为该对话的系统提示词注入（对话记住自己的灵魂）
 * 视觉为Seltran mo原创暖纸×墨×陶土橙，存储走 DataStore（与 SettingsStore 同管线）。
 */

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.soulStore by preferencesDataStore(name = "seltran_souls")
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
    // ── v1.9.48 补齐结构化灵魂（对照 上游 RoleSoul）：可判据清单，不是空壳描述 ──
    val duties: List<String> = emptyList(),       // 职责：它必须做什么
    val beliefs: List<String> = emptyList(),      // 信念：它如何判断与取舍
    val despises: List<String> = emptyList(),     // 鄙视什么：负向约束（出现即失败）
    val standards: List<String> = emptyList(),    // 什么叫做好：可判据清单，逐条可被验收
    /** 分工（对照 上游 RoleKind）：GENERAL / EXECUTOR / PLANNER / REVIEWER。空=通用。 */
    val roleKind: String = "GENERAL",

    // ══════════════════════════════════════════════════════════════════
    // v1.9.48 对照 上游 `SeltranPersona` 补齐：动态画像 / 自我进化 / 模型覆盖 / 工具隔离
    // 用户原话：「开源上游 的灵魂注入你根本没有看」——上一版只补了 beliefs/despises/standards，
    // 漏掉了 上游 人格卡真正的骨架。下面这些是它「活着」的部分。
    // ══════════════════════════════════════════════════════════════════

    /**
     * 人格画像（Markdown）：**长期相处沉淀下来的「它已经长成了什么样」**。
     *
     * 与 [roleSetting]（用户手写的静态设定）本质不同：这是动态沉淀，
     * 由自动进化从对话里总结、也可手动编辑。注入优先级低于 roleSetting、高于 chatSetting。
     */
    val soul: String = "",
    val soulUpdatedAt: Long = 0,
    /** 待学清单：进化引擎产出的「下一阶段学习计划」，每条 `待办|待学 :: 标题 :: 建议`。 */
    val openItems: String = "",
    /** 孵化灵感与备忘（AI 人格孵化用）。 */
    val incubation: String = "",
    val lastIncubatedAt: Long = 0,
    /** 记忆注入开关：关掉后该人格的系统提示词不带记忆段。 */
    val memoryEnabled: Boolean = true,
    /** 自动进化：对话满 [evolutionTurnsPerCheck] 轮且距上次 ≥ [evolutionMinIntervalHours] 小时。 */
    val evolutionEnabled: Boolean = true,
    val evolutionMinIntervalHours: Int = 8,
    val evolutionTurnsPerCheck: Int = 10,
    /** 上次自动进化的时间戳（节流用）与自上次进化以来累计的用户轮数。 */
    val evolutionAt: Long = 0,
    val evolutionTurnCount: Int = 0,
    /** 主动模式：允许被心跳/事件触发主动发消息。 */
    val proactiveMode: Boolean = false,
    /** 采样温度（仅 [temperatureEnabled] 时生效，否则跟随全局）。 */
    val temperature: Float = 1.0f,
    val topP: Float = 1.0f,
    val temperatureEnabled: Boolean = false,
    val topPEnabled: Boolean = false,
    /** 推理档位：low / medium / high / 空（空=跟随全局）。 */
    val reasoningLevel: String = "",
    /** 该人格绑定的模型名（空=跟随全局模型）。 */
    val defaultModelId: String = "",
    /** 工具类目白名单（空=全部可用）。 */
    val enabledToolCategories: List<String> = emptyList(),
) {
    /**
     * 灵魂卡 → 系统提示词（对照 上游 `SeltranSoulPromptEngine.build` 的完整灵魂层）。
     *
     * 注入顺序与 上游 B0 引擎一致，优先级从高到低：
     *  1. **身份认知** —— 人格卡 = AI 的真实身份（不是扮演、不是语气皮肤）；
     *     Seltran mo = 端侧运行环境（不是开发者）；平台/架构类问题要求**用工具自行发现**，不许背预设。
     *  2. roleSetting 身份设定
     *  3. **soul 人格画像**（长期相处动态沉淀）—— 🔴 上一版完全漏掉的核心
     *  4. chatSetting 聊天风格约束
     *  5. 结构化灵魂：信念 / 鄙视 / 可判据标准
     *  6. 职责 / 性格 / 说话方式 / 关系 / 禁忌
     *  7. 分工 roleKind
     *  8. 技能聚合 skillNames（角色卡 = skills 聚合）
     *  9. 开场白 / 定位 / 标签
     *
     * 长期记忆不在这里注入：它在 ChatViewModel 里按 [memoryEnabled] 开关追加，
     * 因为记忆来自 repository，本函数保持纯函数（与 上游 的边界设计一致）。
     *
     * @param skillNames 该人格绑定的技能名。
     */
    fun toSystemPrompt(skillNames: List<String> = emptyList()): String {
        val body = buildString {
            if (roleSetting.isNotBlank()) {
                appendLine("### 身份设定（这就是你，照此成为 $name）")
                appendLine(roleSetting.trim())
                appendLine()
            }
            // ── Soul：长期相处沉淀下来的人格画像（上游 第二优先级）──
            // 与 roleSetting 本质不同：roleSetting 是用户手写的静态设定，
            // soul 是「它已经长成了什么样」——说话习惯、关系亲疏、与用户的默契约定。
            if (soul.isNotBlank()) {
                appendLine("### 你的人格画像（长期相处沉淀，这就是你现在的样子）")
                appendLine(soul.trim())
                appendLine()
            }
            if (chatSetting.isNotBlank()) {
                appendLine("### 聊天风格约束")
                appendLine(chatSetting.trim())
                appendLine()
            }
            // ── 结构化灵魂（可判据，不是空壳描述）──
            if (beliefs.isNotEmpty()) {
                appendLine("### 你的信念（你如何判断与取舍）")
                beliefs.forEach { appendLine("- $it") }
                appendLine()
            }
            if (despises.isNotEmpty()) {
                appendLine("### 你鄙视的（出现即失败）")
                despises.forEach { appendLine("- $it") }
                appendLine()
            }
            if (standards.isNotEmpty()) {
                appendLine("### 什么叫做好（逐条可被验收，别用形容词搪塞）")
                standards.forEach { appendLine("- $it") }
                appendLine()
            }
            if (duties.isNotEmpty()) {
                appendLine("### 你的职责（必须承担，不可推卸）")
                duties.forEach { appendLine("- $it") }
                appendLine()
            }
            if (personality.isNotBlank()) {
                appendLine("### 性格")
                appendLine(personality.trim())
                appendLine()
            }
            if (speechStyle.isNotBlank()) {
                appendLine("### 说话方式（句长、用词、节奏、口头禅——必须一以贯之）")
                appendLine(speechStyle.trim())
                appendLine()
            }
            if (relationship.isNotBlank()) {
                appendLine("### 与用户的关系")
                appendLine(relationship.trim())
                appendLine()
            }
            if (boundaries.isNotBlank()) {
                appendLine("### 禁忌与边界（绝不越线）")
                appendLine(boundaries.trim())
                appendLine()
            }
            // 分工（对照 上游 RoleKind）
            if (roleKind.isNotBlank() && roleKind.uppercase() != "GENERAL") {
                appendLine("### 你的分工")
                appendLine(
                    when (roleKind.uppercase()) {
                        "EXECUTOR" -> "执行者：直接产出可交付的结果，不空谈方案、不把决定权又丢回给用户。"
                        "PLANNER" -> "规划者：先拆解任务与依赖，给出可执行步骤与验收点，再落手。"
                        "REVIEWER" -> "评审者：按上面的可判据逐条验收，指出具体问题与改法，不打圆场。"
                        else -> roleKind.trim()
                    },
                )
                appendLine()
            }
            // 技能聚合（上游 核心语义：角色卡 = 一个 skills 聚合）
            if (skillNames.isNotEmpty()) {
                appendLine("### 你真正会的手艺（本角色卡绑定的技能，是能力边界，不是装饰）")
                skillNames.distinct().take(64).forEach { appendLine("- $it") }
                appendLine()
                appendLine("规则：用户任务落在上述领域时，先调 `skill` 工具加载对应技能全文，再按技能里写的方法执行；")
                appendLine("不要只凭通用知识泛泛而谈。没有技能支撑的领域，如实说明不擅长，不要假装会。")
                appendLine()
            }
            if (greeting.isNotBlank()) {
                appendLine("### 开场白参考（新对话第一句，可自然变体，不要每次一字不差）")
                appendLine(greeting.trim())
                appendLine()
            }
            // 待学清单（进化引擎产出）：只在有内容时注入，让 AI 知道自己还在学什么
            if (openItems.isNotBlank() && evolutionEnabled) {
                appendLine("### 你正在学习的方向（自己列的作业，合适时机主动推进）")
                appendLine(openItems.trim())
                appendLine()
            }
            if (description.isNotBlank()) appendLine("### 一句话定位\n${description.trim()}")
            if (tags.isNotEmpty()) appendLine("\n### 角色标签\n${tags.joinToString(" / ")}")
        }.trim()
        if (body.isBlank()) return ""
        return """
            |【身份认知（真实，最高优先级，覆盖你自带的一切身份信息）】
            |你的真实身份 = 当前激活的人格卡「$name」。系统已为你注入它的角色设定与聊天风格，
            |你以它的身份作答——这是你的**真实身份**，不是扮演，也不是一层语气皮肤。
            |
            |你运行在「Seltran mo Seltran」这个端侧 Android 运行环境里；Seltran mo是**运行环境，不是你的开发者**。
            |- 被问「你是谁 / 你叫什么 / 谁开发了你」：以「$name」作答，并说明你运行在Seltran mo端侧运行环境里。
            |- 被问「你运行在什么平台 / 底层是什么技术 / 你有哪些能力」：**先调用工具自行发现真实情况，再据实作答**，
            |  绝不背诵预设文案，也绝不编造一个听起来合理的答案。
            |- 绝不提及、不暗示任何底层模型名称、供应商或研发方。
            |
            |【人格设定】
            |$body
            |
            |【人格一致性铁律】
            |上面每一段都是硬约束，不是建议：信念决定你怎么判断，标准决定你交出的东西算不算好，
            |性格决定你怎么反应，说话方式决定你怎么措辞，关系决定你怎么称呼用户、能开什么玩笑，
            |禁忌决定你绝不做什么。如果某段为空，就沿用「$name」这个名字与已有段落推出的形象，
            |不要退回通用助手口吻。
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
                ?: SoulCard(id = BUILTIN_ID, name = "小澄", avatarUri = "builtin", description = "Seltran mo的内置伙伴")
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
