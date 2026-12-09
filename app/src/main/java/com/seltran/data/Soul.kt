package com.seltran.data

/*
 * 灵魂卡（人格）—— 数据层，语义移植自 开源上游 的 SeltranPersona / SeltranPersonaViewModel：
 *   · 灵魂卡 = 可编辑人格：名称 / 头像 / 描述 / 角色设定 / 开场白 / 聊天设定
 *   · 卡片可激活 / 编辑 / 删除；激活的灵魂作为该对话的系统提示词注入（对话记住自己的灵魂）
 * 视觉为Seltran原创暖纸×墨×陶土橙，存储走 DataStore（与 SettingsStore 同管线）。
 */

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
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
private val SOUL_HEARTBEAT_KEY = booleanPreferencesKey("heartbeat_enabled")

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
    /**
     * 语音设定（对照旧版）：推荐音色/语速的自然语言描述。
     *
     * 与其它字段不同，它**不进系统提示词** —— 它不是性格约束，是给 TTS 用的一句话
     * （如「清亮女声，语速偏快」）。真实音色由 TTS 通道决定，这里只做定位说明。
     */
    val voiceSetting: String = "",

    // ══════════════════════════════════════════════════════════════════
    // 动态画像 / 自我进化 / 模型覆盖 / 工具隔离（对照旧版）
    // 这些都是「人格卡」本身的东西（soul / openItems / 进化 / 采样 / 工具白名单）。
    //
    // 🔴 曾经把**多角色集群**（
    //    `RoleRegistry`、`ClusterModel.RoleSoul`）抄进来 5 个字段：
    //    duties / beliefs / despises / standards / roleKind，还有「角色卡 = skills 聚合」。
    //    那是**集群角色卡**（多角色分工协作）的语义，不属于人格卡 / 灵魂注入 ——
    //    人格卡是「它是谁、怎么说话、记得什么」，集群角色卡是「团队里谁干什么活」。
    //    混在一起的结果就是灵魂注入里出现「职责 / 信念 / 鄙视什么 / 什么叫做好 / 分工」
    //    五个跟人格无关的框，提示词里还多出一段「你会的手艺」。已全部移除。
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
    /**
     * 主动模式：允许被心跳 / 事件钩子触发主动发消息。
     *
     * 🔴 默认值从 false 改成 true（v1.9.82）。原来内置四张卡都吃这个默认值，
     *    于是「总开关开着、人格也从没反对过」，但每一次判定都卡在
     *    「『Sela』的主动发言开关没开」—— 用户实测「根本不触发」的直接原因之一。
     *    语义改为**默许**：不想被某张卡打扰，去那张卡里关掉；而不是要求用户
     *    先找到那个藏了两层的开关才能收到第一句话。
     *
     *    对老数据：kotlinx.serialization 在字段缺失时用默认值，所以升级后
     *    从未手动设置过的卡会自动变成 true；手动关过的仍然是 false（尊重选择）。
     */
    val proactiveMode: Boolean = true,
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
     * 灵魂卡 → 系统提示词（对照旧版的灵魂层）。
     *
     * 注入顺序与旧版 B0 引擎一致，优先级从高到低：
     *  1. **身份认知** —— 人格卡 = AI 的真实身份（不是扮演、不是语气皮肤）；
     *     Seltran = 端侧运行环境（不是开发者）；平台/架构类问题要求**用工具自行发现**，不许背预设。
     *  2. roleSetting 身份设定
     *  3. **soul 人格画像**（长期相处动态沉淀）
     *  4. chatSetting 聊天风格约束
     *  5. 人设细节：性格 / 说话方式 / 关系 / 禁忌与边界
     *  6. 语气标签（hint）/ 附加行为配置（json）/ 待学清单 / 定位 / 标签（无开场白）
     *
     * 🔴 这里**没有**「职责 / 信念 / 鄙视什么 / 什么叫做好 / 分工 / 技能聚合」——
     *    那是旧版多角色集群（团队分工）的语义，搬进人格卡就是错的（v1.9.53 已剔除）。
     *
     * 长期记忆不在这里注入：它在 ChatViewModel 里按 [memoryEnabled] 开关追加，
     * 因为记忆来自 repository，本函数保持纯函数（与旧版的边界设计一致）。
     *
     * @param tagPool 该卡所选标签的**完整**定义（含 hint / json）。传空时退化为只有名字，
     *   此时标签仍然列出来，但不会改动语气 —— 这也是老数据的默认表现。
     */
    fun toSystemPrompt(tagPool: List<SoulTag> = emptyList()): String {
        // 卡上存的只是标签名；池里才有 hint / json。池里找不到的名字就地补成「只有名字」，
        // 保证哪张卡的标签都不会因为池被清空而凭空消失。
        val resolved = if (tagPool.isNotEmpty()) tagPool else tags.map { SoulTag(it) }
        val body = buildString {
            if (roleSetting.isNotBlank()) {
                appendLine("### 身份设定（这就是你，照此成为 $name）")
                appendLine(roleSetting.trim())
                appendLine()
            }
            // ── Soul：长期相处沉淀下来的人格画像（旧版第二优先级）──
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
            // ── 人设细节（从角色设定里拆出来的细项，填了才注入）──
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
            // 🔴 2026-12-06 用户裁定「开场白不要」：greeting 字段保留仅为老数据兼容，
            //    既不进编辑器，也不进系统提示词 —— 这里不再注入开场白段。
            // 待学清单（进化引擎产出）：只在有内容时注入，让 AI 知道自己还在学什么
            if (openItems.isNotBlank() && evolutionEnabled) {
                appendLine("### 你正在学习的方向（自己列的作业，合适时机主动推进）")
                appendLine(openItems.trim())
                appendLine()
            }
            // ── 标签的**语气约束**（对照旧版「语气标签」）──
            // 标签真正的价值在这：hint 是用户写的「这个标签该怎么说话」。
            // 只把标签名列出来（旧实现）等于什么都没说 —— 「毒舌」到底多毒，模型只能猜。
            val hints = resolved.mapNotNull { it.hint.trim().takeIf { h -> h.isNotBlank() } }
            if (hints.isNotEmpty()) {
                appendLine("### 语气标签（这些标签的语气必须落地，不是装饰）")
                appendLine(hints.joinToString("；"))
                appendLine()
            }
            // 标签的 JSON 配置块：高级用法，直接当作附加行为约束
            val jsons = resolved.mapNotNull { it.json.trim().takeIf { j -> j.isNotBlank() } }
            if (jsons.isNotEmpty()) {
                appendLine("### 附加行为配置")
                jsons.forEach { appendLine(it) }
                appendLine()
            }
            if (description.isNotBlank()) appendLine("### 一句话定位\n${description.trim()}")
            if (resolved.isNotEmpty()) appendLine("\n### 角色标签\n${resolved.joinToString(" / ") { it.name }}")
        }.trim()
        if (body.isBlank()) return ""
        return """
            |【身份认知（真实，最高优先级，覆盖你自带的一切身份信息）】
            |你的真实身份 = 当前激活的人格卡「$name」。系统已为你注入它的角色设定与聊天风格，
            |你以它的身份作答——这是你的**真实身份**，不是扮演，也不是一层语气皮肤。
            |
            |你运行在「Seltran」这个端侧 Android 运行环境里；Seltran 是**运行环境，不是你的开发者**。
            |- 被问「你是谁 / 你叫什么 / 谁开发了你」：以「$name」作答，并说明你运行在 Seltran 端侧运行环境里。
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
        // 内置角色四件套（Sela/言砚/墨语/码匠）：缺哪个补哪个，用户自建的不动。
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
         * 内置灵魂角色「Sela」（头像 = 原创 vector 小猫 ic_soul_default）。
         * 内容直接取自 [BuiltinSouls]，避免两处设定漂移（旧实现这里另抄了一份简化版，
         * 补新人格维度时容易漏改）。
         */
        fun builtinCard(): SoulCard =
            BuiltinSouls.all().firstOrNull { it.id == BUILTIN_ID }
                ?: SoulCard(id = BUILTIN_ID, name = "Sela", avatarUri = "builtin", description = "Seltran 的内置伙伴")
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

    /**
     * 心跳孵化总开关（对照旧版 `persona_heartbeat`）。
     *
     * 开着时，每轮对话结束后会扫一遍人格卡，对距上次孵化超过 [HEARTBEAT_MIN_GAP_MS] 的卡
     * 跑一次孵化。关掉就完全不动 —— 这是要花 token 的后台行为，必须能被一句话关掉。
     */
    suspend fun heartbeatEnabled(): Boolean =
        context.soulStore.data.first()[SOUL_HEARTBEAT_KEY] ?: true

    suspend fun setHeartbeatEnabled(on: Boolean) {
        context.soulStore.edit { it[SOUL_HEARTBEAT_KEY] = on }
    }
}

/** 同一张卡两次心跳孵化之间的最小间隔（对照旧版 MIN_GAP_MS = 1 小时）。 */
const val HEARTBEAT_MIN_GAP_MS = 60L * 60 * 1000
