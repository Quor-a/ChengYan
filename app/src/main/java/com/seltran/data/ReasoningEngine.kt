package com.seltran.data

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 思考强度方言引擎（v1.9.51）。
 *
 * ────────────────────────────────────────────────────────────────────────
 * 为什么需要这一层：旧实现只往请求体里塞两种字段 ——
 *   · `enable_thinking: false`（仅通义千问 Qwen3 / 硅基流动 / vLLM 系认）
 *   · `reasoning_effort: low|high`（仅 OpenAI o 系 / GPT-5 / 少数兼容实现认）
 * 而「思考（default）」档位什么字段都不发。结果是：对 20+ 家厂商中的绝大多数，
 * 在 UI 上点思考强度等于什么都没做 —— 这就是「假实现 / 自写 AI 根本不认」的根因。
 *
 * 各家真实参数完全不同，且互不兼容（发错字段要么被静默忽略，要么 400 整条报废）：
 *
 *   厂商 / 模型                      真实参数
 *   ─────────────────────────────────────────────────────────────────
 *   OpenAI o1/o3/o4、GPT-5          reasoning_effort: minimal|low|medium|high
 *   通义千问 Qwen3（百炼/硅基）       enable_thinking: bool + thinking_budget: int
 *   智谱 GLM-4.5/4.6                thinking: { type: enabled|disabled }
 *   豆包 Doubao / Kimi K2 Thinking   thinking: { type: enabled|disabled }
 *   MiniMax M2                      thinking: { type: adaptive|disabled }
 *   Claude（含 OpenAI 兼容网关）      thinking: { type: enabled, budget_tokens: N }
 *   OpenRouter 聚合                 reasoning: { effort: low|medium|high }
 *   DeepSeek reasoner               ★ 官方不支持任何强度参数，思考由模型版本决定
 *   非推理模型（gpt-4o/glm-4/deepseek-chat/qwen-max …）  一律不认
 *
 * 所以本引擎做三件事：
 *   1. [resolve] 三方推断（providerType + 模型名正则 + 端点 URL）给出默认方言；
 *   2. [applyTo] 按方言把档位翻译成**该厂商真正认的字段**写到请求体；
 *   3. [probe] 真发一次极小请求实测端点到底吃哪套 —— 不靠猜。
 *
 * 静态推断一定会有错（厂商在野蛮生长），所以还有两条兜底：
 *   · 用户可在 UI 里「强制方言」覆盖推断；
 *   · 请求若因未知字段 400，调用方用 [matchReject] 识别并自动降级重试。
 */
enum class ReasoningDialect(
    /** UI 徽章上的短名。 */
    val label: String,
    /** 实际下发的字段说明，直接展示给用户看「真的在发什么」。 */
    val wire: String,
) {
    /** reasoning_effort: minimal|low|medium|high —— OpenAI o 系 / GPT-5 / 部分兼容实现。 */
    EFFORT("推理强度", "reasoning_effort"),

    /** enable_thinking: bool（+ thinking_budget: int）—— 通义千问 Qwen3 / 硅基流动 / vLLM。 */
    ENABLE_THINKING("思考开关", "enable_thinking + thinking_budget"),

    /** thinking: { type: enabled|disabled } —— 智谱 GLM-4.5+ / 豆包 / Kimi K2 / MiniMax。 */
    THINKING_OBJECT("思考对象", "thinking.type"),

    /**
     * MiMo v2.6 专用：只认「关」这一个动作。
     * 官方文档只给出 `thinking:{"type":"disabled"}`（关思考）；
     * 开思考 = **不发参数**（服务端默认开 —— 旧版从不下发任何思考参数且实证可用）。
     * `type:"enabled"` 未经证实，发出去有被按「Invalid request parameters」整轮拒收的风险。
     */
    THINKING_OFF_ONLY("思考开关（仅关）", "thinking.type:disabled"),

    /** thinking: { type: enabled, budget_tokens: N } —— Claude（含兼容网关）。 */
    ANTHROPIC("思考预算", "thinking.budget_tokens"),

    /** reasoning: { effort } —— OpenRouter 聚合层。 */
    OPENROUTER("聚合推理", "reasoning.effort"),

    /**
     * 用户自填的 JSON 片段（v1.9.51 兜底）。
     *
     * 自建 / 自创端点把思考参数改名成什么都有可能（`enable_think`、
     * `reasoning.mode`、`extra_body.think_level`…）。标准方言全试完还不行时，
     * 让用户直接写要合并进请求体的 JSON —— 这是唯一能覆盖「任意自写 AI」的通道。
     */
    CUSTOM("自定义", "你填的 JSON"),

    /** 该模型没有可调强度：不下发任何字段，只给结论与建议。 */
    NONE("不可调", "不下发"),
}

/** 一档思考强度。key 落在 ModelConfig.thinking 里。 */
data class ReasoningLevelDef(
    val key: String,
    val label: String,
    val hint: String,
)

/**
 * 五档。相比旧的四档（off/default/low/high）多了 `medium` ——
 * OpenAI 与 Qwen 的预算都天然有「中」这一档，缺了它高/低之间是断档。
 */
val REASONING_LEVELS: List<ReasoningLevelDef> = listOf(
    ReasoningLevelDef("auto", "自动", "不干预，完全交给端点默认行为"),
    ReasoningLevelDef("off", "关闭", "让它直接回答，跳过思考"),
    ReasoningLevelDef("low", "低", "想得快，适合闲聊、改文案、简单问答"),
    ReasoningLevelDef("medium", "中", "平衡档，日常任务的首选"),
    ReasoningLevelDef("high", "高", "深推理，适合多步计算、复杂重构、疑难排查"),
)

/** 档位 key → 中文名（找不到就原样返回）。 */
fun reasoningLabel(key: String): String =
    REASONING_LEVELS.firstOrNull { it.key == key }?.label ?: key

/**
 * 一次解析的结果 —— UI 直接拿它渲染，不再自己拼字符串猜。
 *
 * @param dialect      最终采用的方言
 * @param detected     静态推断的方言（用于显示「推断为 X，你改成了 Y」）
 * @param forced       用户是否强制指定（优先级最高，压过推断与探测）
 * @param applicable   false = 这套模型/端点没有可调强度，UI 要明确告知而不是假装能调
 * @param uncertain    true = 推断没把握，UI 应提示「建议实测」
 * @param note         给用户看的一句话结论
 * @param level        生效的档位 key
 * @param budget       折算出的思考 token 预算（0 = 该方言不用预算）
 * @param wirePreview  真实会写进请求体的 JSON 片段（无则空串）——「它真的在做事」的证据
 */
data class ReasoningSpec(
    val dialect: ReasoningDialect,
    val detected: ReasoningDialect,
    val forced: Boolean,
    val applicable: Boolean,
    val uncertain: Boolean,
    val note: String,
    val level: String,
    val budget: Int,
    val wirePreview: String,
)

object ReasoningEngine {

    /** 强制方言用的「不覆盖」哨兵值（存进 ModelConfig.forceDialect）。 */
    const val AUTO = "AUTO"

    // ───────────────────────── 模型名正则 ─────────────────────────
    // 模型名比 providerType 更可信：大量用户在「OpenAI 通用」里填任意模型。

    /** o1 / o3 / o4 / o5 及其 mini / pro / preview；GPT-5 全系。 */
    private val RX_O_SERIES = Regex(
        """(^|[/:_.-])o[1-9](\b|[-_.]|mini|pro|preview)|gpt-?5""",
        RegexOption.IGNORE_CASE,
    )
    /** 通义千问会思考的型号：qwen3 全系、qwq、带 thinking 后缀的。 */
    private val RX_QWEN_THINK = Regex("""qwen-?3|qwq|qwen.*thinking""", RegexOption.IGNORE_CASE)
    /** 智谱会思考的型号：glm-4.5 / 4.6 / 4.7+、glm-z1。 */
    private val RX_GLM_THINK = Regex("""glm-?4[.\-][5-9]|glm-?z1|glm-?5""", RegexOption.IGNORE_CASE)
    /** 豆包思考型号：doubao-seed / doubao-1.6-thinking / doubao-pro-thinking。 */
    private val RX_DOUBAO_THINK = Regex("""doubao.*(seed|thinking|1[.-]6)""", RegexOption.IGNORE_CASE)
    /** Kimi K2 Thinking 系。 */
    private val RX_KIMI_THINK = Regex("""k[12][-_.]?thinking|kimi.*thinking""", RegexOption.IGNORE_CASE)
    /** MiniMax M1 / M2（M2 默认思考，可用 adaptive 调）。 */
    private val RX_MINIMAX_THINK = Regex("""minimax-?m[12]|minimax.*thinking""", RegexOption.IGNORE_CASE)
    /** DeepSeek 推理模型：官方明确不支持强度参数。 */
    private val RX_DEEPSEEK_REASONER = Regex("""deepseek-?(reasoner|r1)|deepseek.*think""", RegexOption.IGNORE_CASE)
    /** Claude 全系。 */
    private val RX_CLAUDE = Regex("""claude|sonnet|opus|haiku""", RegexOption.IGNORE_CASE)
    /** Gemini 全系。 */
    private val RX_GEMINI = Regex("""gemini""", RegexOption.IGNORE_CASE)

    /**
     * 明确不支持思考强度的「非推理」型号 —— 命中就直接 NONE，
     * 避免把 reasoning_effort 发给一个压根不认识的端点（严格校验的会 400）。
     */
    private val RX_NON_REASONING = Regex(
        """gpt-4o|gpt-4\.1|gpt-4-turbo|gpt-3\.5|glm-?4(\.0)?$|glm-?4-|chatglm|deepseek-chat|deepseek-v[0-9]|qwen-(max|plus|turbo|long)|qwen[12](?!\d)|moonshot-v1|baichuan|mistral-(small|medium|large)|codestral|mixtral""",
        RegexOption.IGNORE_CASE,
    )

    // ───────────────────────── 档位 → 方言参数 ─────────────────────────

    /**
     * reasoning_effort 的取值。
     *
     * 🔴 o 系无法真正「关闭」思考，最低只能到 `minimal`（GPT-5 / o3+ 支持）；
     *    o1 只认 low/medium/high，传 minimal 会 400 —— 所以真实场景里
     *    「关闭」这一档在 EFFORT 方言下是**降级近似**，UI 文案要如实写。
     */
    private fun effortOf(level: String): String? = when (level) {
        "off" -> "minimal"
        "low" -> "low"
        "medium" -> "medium"
        "high" -> "high"
        else -> null   // auto：不下发
    }

    /**
     * 思考 token 预算折算。
     *
     * 各厂商语义略不同但数量级一致（Qwen thinking_budget / Claude budget_tokens），
     * 所以统一用一套折算表。Claude 的硬约束是 `1024 <= budget_tokens < max_tokens`，
     * 这里统一夹到 `maxTokens - 1024`，避免「预算大于输出上限」被端点直接 400。
     */
    private fun budgetOf(level: String, maxTokens: Int): Int {
        val raw = when (level) {
            "low" -> 1024
            "medium" -> 4096
            "high" -> 16384
            else -> 0
        }
        if (raw <= 0) return 0
        val cap = (maxTokens - 1024).coerceAtLeast(1024)
        return raw.coerceAtMost(cap)
    }

    // ───────────────────────── 推断 ─────────────────────────

    /**
     * 静态推断该端点吃哪套方言。
     *
     * 判定顺序：**模型名 > providerType > URL**。
     * 理由：模型名决定模型支持什么，provider 只是决定了谁在转发；
     * 同一个 SiliconFlow 账号下，Qwen3 要 enable_thinking，DeepSeek-R1 啥都不认。
     */
    private fun detect(model: String, url: String, provider: ApiProviderType): Triple<ReasoningDialect, Boolean, String> {
        val m = model.trim()
        val u = url.lowercase()

        // ① 明确的「不可调」先拦掉，别让后面的推理模型规则误伤
        if (RX_DEEPSEEK_REASONER.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.NONE, false,
                "DeepSeek 推理模型官方不支持强度参数，思考长短由模型版本决定",
            )
        }

        // ② 会思考的具体型号
        if (RX_O_SERIES.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.EFFORT, false,
                "OpenAI 推理系，用 reasoning_effort 调档",
            )
        }
        if (RX_QWEN_THINK.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.ENABLE_THINKING, false,
                "通义千问思考系，用 enable_thinking + thinking_budget 调档",
            )
        }
        if (RX_GLM_THINK.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.THINKING_OBJECT, false,
                "智谱 GLM 思考系，用 thinking.type 开关",
            )
        }
        if (RX_DOUBAO_THINK.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.THINKING_OBJECT, false,
                "豆包思考系，用 thinking.type 开关",
            )
        }
        if (RX_KIMI_THINK.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.THINKING_OBJECT, false,
                "Kimi Thinking 系，用 thinking.type 开关",
            )
        }
        if (RX_MINIMAX_THINK.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.THINKING_OBJECT, false,
                "MiniMax 思考系，用 thinking.type 开关",
            )
        }
        if (RX_CLAUDE.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.ANTHROPIC, false,
                "Claude 系，用 thinking.budget_tokens 控思考预算",
            )
        }
        if (RX_GEMINI.containsMatchIn(m)) {
            // Gemini 的 thinkingConfig 只在自己的 generateContent 协议里，
            // OpenAI 兼容端点通常不透传 → 不发，避免 400。
            return Triple(
                ReasoningDialect.NONE, false,
                "Gemini 的思考预算只在原生协议暴露，OpenAI 兼容端点不透传",
            )
        }

        // ③ 明确不认强度参数的非推理型号
        if (RX_NON_REASONING.containsMatchIn(m)) {
            return Triple(
                ReasoningDialect.NONE, true,
                "这是非推理型号，本身没有思考过程可调；想思考请换成带 thinking 的型号",
            )
        }

        // ④ 按 provider 兜底
        return when (provider) {
            ApiProviderType.OPENROUTER, ApiProviderType.FOUR_ROUTER ->
                Triple(ReasoningDialect.OPENROUTER, false, "聚合网关，用 reasoning.effort 调档")
            ApiProviderType.OPENAI, ApiProviderType.OPENAI_GENERIC ->
                Triple(ReasoningDialect.EFFORT, true, "按 OpenAI 协议推断用 reasoning_effort，建议实测确认")
            ApiProviderType.ALIYUN, ApiProviderType.SILICONFLOW ->
                Triple(ReasoningDialect.ENABLE_THINKING, true, "按通义/硅基协议推断用 enable_thinking，建议实测确认")
            ApiProviderType.MIMO ->
                // 🔴 MiMo v2.6（2026-10 起）：深度思考**默认开启**，开关就是 thinking:{type:enabled|disabled}
                //（v2.5 时代「不认 thinking 对象、发了会 400」的结论已随 v2.5 下线过期）。
                // 思考开启时 temperature/top_p 被端点固定 1.0/0.95 不可自定义，
                // 抑制下发由 OpenAiClient 的 mimoThinkOff 判定负责。
                Triple(
                    ReasoningDialect.THINKING_OBJECT, false,
                    "MiMo v2.6 用 thinking.type 开关深度思考；开启时温度/采样由端点固定为 1.0/0.95",
                )
            ApiProviderType.ZHIPU, ApiProviderType.DOUBAO, ApiProviderType.MOONSHOT ->
                Triple(ReasoningDialect.THINKING_OBJECT, true, "按国内厂商协议推断用 thinking.type，建议实测确认")
            ApiProviderType.DEEPSEEK ->
                Triple(ReasoningDialect.NONE, false, "DeepSeek 非推理型号没有思考过程可调")
            // 本地栈（Ollama / LM Studio / llama.cpp）：thinking 参数各有各的实现，
            // 发了容易 400，默认不发，让用户实测后再强开。
            ApiProviderType.OLLAMA, ApiProviderType.LMSTUDIO,
            ApiProviderType.OPENAI_LOCAL -> Triple(
                ReasoningDialect.NONE, true,
                "本地推理栈的思考参数实现不一，默认不发；可点「检测」实测后强制开启",
            )
            else -> Triple(ReasoningDialect.EFFORT, true, "未识别的端点，先按 reasoning_effort 试，建议实测确认")
        }
    }

    /**
     * 解析出本次请求要用的思考规格。
     *
     * @param cfg           当前模型配置（含 thinking 档位与 forceDialect 强制方言）
     * @param probedDialect 之前实测确认过的方言（优先级：强制 > 实测 > 推断）
     */
    fun resolve(cfg: ModelConfig, probedDialect: ReasoningDialect? = null): ReasoningSpec {
        val (detected, uncertain, note) = detect(cfg.model, cfg.url, cfg.provider)
        // ── 自定义 JSON 优先级最高（v1.9.51）──
        // 用户填了合法 JSON 就说明他明确知道自己的端点要什么，任何推断/探测都让位。
        // 填错（非法 JSON）不静默吞掉，如实报给 UI，同时回落到正常推断。
        val customObj = parseCustom(cfg.customReasoningJson)
        val customRaw = cfg.customReasoningJson.trim()
        val forcedDialect = cfg.forceDialect
            .takeIf { it.isNotBlank() && it != AUTO }
            ?.let { runCatching { ReasoningDialect.valueOf(it) }.getOrNull() }
        // MiMo 忽略旧 probed 缓存（老版本可能把错误方言持久化）；用户显式 force / 自定义 JSON 仍尊重。
        // v2.6 走 THINKING_OFF_ONLY：只发 thinking:{"type":"disabled"}（关），
        // 开思考 = 不发参数（默认即开）。`type:"enabled"` 未被官方文档证实，
        // 发出去曾被按 400「Invalid request parameters」整轮拒收。
        val isMimo = cfg.url.contains("xiaomimimo.com", true) || cfg.provider == ApiProviderType.MIMO
        val dialect = when {
            // 🔴 MiMo 硬约束（官方文档唯一参数是 thinking:{type:"enabled"|"disabled"}）：
            //    诊断实锤 custom/forced 把通义的 enable_thinking:false 发给 MiMo →
            //    400 "Invalid request parameters"。MiMo 上外来方言一律不采用，
            //    只有自定义 JSON 自己带了 "thinking" 键才尊重 CUSTOM。
            isMimo -> if (customObj != null && customObj.containsKey("thinking")) {
                ReasoningDialect.CUSTOM
            } else {
                ReasoningDialect.THINKING_OFF_ONLY
            }
            customObj != null -> ReasoningDialect.CUSTOM
            forcedDialect != null -> forcedDialect
            probedDialect != null -> probedDialect
            else -> detected
        }
        // 档位：MiMo 上把自定义 JSON 的「关思考」意图（enable_thinking:false / thinking.type=disabled）
        // 翻译成 off，让它真正落到 thinking:{"type":"disabled"}，而不是跟着被丢掉。
        val level = if (isMimo && customObj != null) {
            val et = customObj["enable_thinking"] as? kotlinx.serialization.json.JsonPrimitive
            val tt = (customObj["thinking"] as? kotlinx.serialization.json.JsonObject)
                ?.get("type") as? kotlinx.serialization.json.JsonPrimitive
            when {
                et?.content == "false" -> "off"
                tt?.content == "disabled" -> "off"
                else -> normalizeLevel(cfg.thinking)
            }
        } else {
            normalizeLevel(cfg.thinking)
        }
        val budget = budgetOf(level, cfg.maxTokens)
        val applicable = dialect != ReasoningDialect.NONE

        val finalNote = when {
            customObj != null && isMimo && !customObj.containsKey("thinking") ->
                "MiMo 只认 thinking.type 参数，你填的自定义字段已忽略（避免 400）"
            customObj != null -> "使用你填写的自定义参数（共 ${customObj.size} 个字段），档位选择不再生效"
            customRaw.isNotEmpty() && customObj == null ->
                "自定义参数不是合法的 JSON 对象，已忽略并回落到自动推断"
            isMimo && forcedDialect != null ->
                "MiMo 只认 thinking.type 参数，手动指定的方言已忽略（避免 400）"
            forcedDialect != null -> "你手动指定了方言「${dialect.label}」，按它下发"
            probedDialect != null -> "已实测确认端点吃「${dialect.label}」"
            !applicable -> note
            uncertain -> "$note（推断，未实测）"
            else -> note
        }

        return ReasoningSpec(
            dialect = dialect,
            detected = detected,
            forced = forcedDialect != null,
            applicable = applicable,
            uncertain = uncertain && forcedDialect == null && probedDialect == null && customObj == null,
            note = finalNote,
            level = level,
            budget = budget,
            wirePreview = if (customObj != null) customRaw.replace(Regex("\\s+"), " ")
            else previewOf(dialect, level, budget),
        )
    }

    /**
     * 解析用户自填的思考参数。
     *
     * 只接受 **JSON 对象**（要合并进请求体），数组/标量没有意义。
     * 解析失败返回 null（由调用方回落到方言推断），不抛异常 ——
     * 用户边打字边保存的过程中必然是非法状态，不能因此崩或清空配置。
     */
    fun parseCustom(raw: String): kotlinx.serialization.json.JsonObject? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        return runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(t) as? kotlinx.serialization.json.JsonObject
        }.getOrNull()
    }

    /** 旧配置里存的是 `default`，新语义是 `auto`；其余非法值一律归 auto。 */
    fun normalizeLevel(raw: String): String = when (raw.trim().lowercase()) {
        "default", "auto" -> "auto"
        "off" -> "off"
        "low" -> "low"
        "medium", "mid" -> "medium"
        "high" -> "high"
        else -> "auto"
    }

    /** 把档位翻译成「真实会写进请求体的 JSON 片段」，UI 直接展示。 */
    fun previewOf(dialect: ReasoningDialect, level: String, budget: Int): String = when (dialect) {
        ReasoningDialect.NONE -> ""
        ReasoningDialect.EFFORT -> effortOf(level)?.let { """{"reasoning_effort":"$it"}""" } ?: ""
        ReasoningDialect.ENABLE_THINKING -> when {
            level == "auto" -> ""
            level == "off" -> """{"enable_thinking":false}"""
            budget > 0 -> """{"enable_thinking":true,"thinking_budget":$budget}"""
            else -> """{"enable_thinking":true}"""
        }
        ReasoningDialect.THINKING_OBJECT -> when (level) {
            "auto" -> ""
            "off" -> """{"thinking":{"type":"disabled"}}"""
            else -> """{"thinking":{"type":"enabled"}}"""
        }
        ReasoningDialect.THINKING_OFF_ONLY -> when (level) {
            "off" -> """{"thinking":{"type":"disabled"}}"""
            else -> "" // 开思考 = 不发参数（服务端默认开）
        }
        ReasoningDialect.ANTHROPIC -> when {
            level == "auto" || level == "off" -> """{"thinking":{"type":"disabled"}}"""
            budget > 0 -> """{"thinking":{"type":"enabled","budget_tokens":$budget}}"""
            else -> """{"thinking":{"type":"enabled"}}"""
        }
        ReasoningDialect.OPENROUTER -> effortOf(level)?.let { """{"reasoning":{"effort":"$it"}}""" } ?: ""

        // 自定义：resolve 里已直接用用户原文作 wirePreview，这里走不到
        ReasoningDialect.CUSTOM -> ""
    }

    /**
     * 把思考参数写进请求体。**唯一写入点** —— 别在别处再手写这些字段。
     *
     * @param maxTokens 输出上限，用于夹住 Anthropic 的 budget_tokens 硬约束
     */
    fun applyTo(body: JsonObjectBuilder, spec: ReasoningSpec, maxTokens: Int) {
        val level = spec.level
        // 自动档 = 完全不干预，一个字段都不加。
        // 但自定义参数例外：用户填了就是要发，与档位无关。
        if (level == "auto" && spec.dialect != ReasoningDialect.CUSTOM) return

        when (spec.dialect) {
            ReasoningDialect.NONE -> Unit

            ReasoningDialect.EFFORT -> effortOf(level)?.let { body.put("reasoning_effort", it) }

            ReasoningDialect.ENABLE_THINKING -> {
                if (level == "off") {
                    body.put("enable_thinking", false)
                } else {
                    body.put("enable_thinking", true)
                    val b = spec.budget
                    if (b > 0) body.put("thinking_budget", b)
                }
            }

            ReasoningDialect.THINKING_OBJECT -> {
                body.put("thinking", buildJsonObject {
                    put("type", if (level == "off") "disabled" else "enabled")
                })
            }

            // MiMo v2.6：只发 documented 的「关」；开思考 = 不发参数（默认即开）。
            ReasoningDialect.THINKING_OFF_ONLY -> {
                if (level == "off") {
                    body.put("thinking", buildJsonObject { put("type", "disabled") })
                }
            }

            ReasoningDialect.ANTHROPIC -> {
                if (level == "off") {
                    // Claude 支持显式关闭；部分网关只认 enabled，靠调用方 400 自愈兜底。
                    body.put("thinking", buildJsonObject { put("type", "disabled") })
                } else {
                    val cap = (maxTokens - 1024).coerceAtLeast(1024)
                    val b = spec.budget.coerceIn(1024, cap)
                    body.put("thinking", buildJsonObject {
                        put("type", "enabled")
                        put("budget_tokens", b)
                    })
                }
            }

            ReasoningDialect.OPENROUTER -> effortOf(level)?.let { e ->
                body.put("reasoning", buildJsonObject { put("effort", e) })
            }

            // 自定义 JSON：逐个字段并进请求体。
            // 这是唯一能覆盖「自写 AI 用了自创字段名」的通道 ——
            // 用户填 {"think_mode":"deep"} 就真的会把它发出去。
            ReasoningDialect.CUSTOM -> {
                parseCustom(spec.wirePreview)?.forEach { (k, v) -> body.put(k, v) }
            }
        }
    }

    // ───────────────────────── 400 自愈 ─────────────────────────

    /** 端点错误信息里出现这些词，通常就是「不认识这个字段」。 */
    private val RX_REJECT = Regex(
        """unknown|unrecognized|unsupported|invalid|unexpected|not allowed|extra fields|additional propert|不允许|不支持|未知""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 判断这次失败是不是「思考参数字段被拒」。
     *
     * 用于自动降级：把方言记成 NONE 后再重试一次，用户拿到的是正常回复而不是报错。
     * 保守 —— 只有错误文本同时命中「字段名」与「拒绝语气」才认定，
     * 免得把限流 / 余额不足误判成不支持。
     */
    fun matchReject(errorText: String, spec: ReasoningSpec): Boolean {
        if (spec.dialect == ReasoningDialect.NONE || spec.level == "auto") return false
        val t = errorText
        val fieldHit = when (spec.dialect) {
            ReasoningDialect.EFFORT -> t.contains("reasoning_effort", true)
            ReasoningDialect.ENABLE_THINKING ->
                t.contains("enable_thinking", true) || t.contains("thinking_budget", true)
            ReasoningDialect.THINKING_OBJECT, ReasoningDialect.ANTHROPIC,
            ReasoningDialect.THINKING_OFF_ONLY -> t.contains("thinking", true)
            ReasoningDialect.OPENROUTER -> t.contains("reasoning", true)
            // 自定义 JSON 也可能被端点拒；字段名未知，只能看拒绝语气
            ReasoningDialect.CUSTOM -> true
            ReasoningDialect.NONE -> false
        }
        // 字段名没被点名时，也接受「未知字段」的通用说法（有些网关不回显字段名）
        return fieldHit || RX_REJECT.containsMatchIn(t)
    }

    // ───────────────────────── 实测探测 ─────────────────────────

    /** 一次探测的结果。 */
    data class ProbeResult(
        val dialect: ReasoningDialect,
        val ok: Boolean,
        val detail: String,
    )

    /** 探测用的最小对话体（1 token 输出，几乎不花额度）。 */
    fun probePayload(model: String, dialect: ReasoningDialect, maxTokens: Int): String {
        val budget = budgetOf("low", maxTokens)
        val thinkingPart = when (dialect) {
            ReasoningDialect.NONE -> ""
            ReasoningDialect.EFFORT -> ""","reasoning_effort":"low""""
            ReasoningDialect.ENABLE_THINKING -> ""","enable_thinking":true,"thinking_budget":$budget"""
            ReasoningDialect.THINKING_OBJECT -> ""","thinking":{"type":"enabled"}"""
            ReasoningDialect.THINKING_OFF_ONLY -> ""","thinking":{"type":"disabled"}"""
            ReasoningDialect.ANTHROPIC -> ""","thinking":{"type":"enabled","budget_tokens":$budget}"""
            ReasoningDialect.OPENROUTER -> ""","reasoning":{"effort":"low"}"""
            // 自定义参数不参与自动实测（它由用户填，没有"试哪一套"的问题）
            ReasoningDialect.CUSTOM -> ""
        }
        val escaped = model.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"model":"$escaped","stream":false,"max_tokens":1,"messages":[{"role":"user","content":"hi"}]$thinkingPart}"""
    }

    /**
     * 值得实测的方言顺序（NONE 不测 —— 那是「什么都不发」的对照基线，永远 200）。
     * 顺序按「最可能命中」排，UI 第一项成功即可停。
     */
    val PROBE_ORDER: List<ReasoningDialect> = listOf(
        ReasoningDialect.EFFORT,
        ReasoningDialect.ENABLE_THINKING,
        ReasoningDialect.THINKING_OBJECT,
        ReasoningDialect.ANTHROPIC,
        ReasoningDialect.OPENROUTER,
    )

    /**
     * 从 HTTP 状态码与响应体判断某个方言是否被接受。
     *
     * 200/201 → 支持；400/422 → 看是否字段被拒；404 → 端点地址不对（不是方言问题）；
     * 401/403 → 认证问题（判断不了）；429/5xx → 服务端问题（判断不了）。
     */
    fun interpretProbe(dialect: ReasoningDialect, code: Int, body: String): ProbeResult {
        val snippet = body.take(180).replace(Regex("\\s+"), " ").trim()
        return when {
            code in 200..299 -> ProbeResult(dialect, true, "端点接受 ${dialect.label} 参数")
            code == 404 -> ProbeResult(
                dialect, false,
                "接口不存在（404）—— 请先检查 Base URL 是否以 /v1 结尾，与思考参数无关",
            )
            code == 401 || code == 403 -> ProbeResult(
                dialect, false, "认证失败（$code）—— 先修好 API Key 再测思考方言",
            )
            code == 429 -> ProbeResult(dialect, false, "限流（429）—— 稍后重试，判断不了")
            code in 500..599 -> ProbeResult(dialect, false, "服务端错误（$code）—— 判断不了")
            else -> {
                val rejected = RX_REJECT.containsMatchIn(body)
                ProbeResult(
                    dialect, false,
                    if (rejected) "端点拒绝该参数（$code）：$snippet"
                    else "失败（$code）：$snippet",
                )
            }
        }
    }
}

/**
 * 实测结果缓存 —— 按「端点 + 模型」记住这个组合到底吃哪套思考方言。
 *
 * 为什么必须缓存：静态推断按厂商写死规则，但同一个厂商下不同模型、同一模型走不同网关，
 * 方言都可能不一样。用户点一次「检测」，结果要能落到下次启动，否则每次重启又回到猜。
 *
 * key 用 `url|model`：换端点或换模型自然失效，不会串味。
 */
object ReasoningProbeStore {
    private const val PREF = "seltran_reasoning_probe"

    fun key(url: String, model: String): String =
        url.trim().trimEnd('/').lowercase() + "|" + model.trim().lowercase()

    private fun prefs(app: android.content.Context) =
        app.applicationContext.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)

    /** 取出之前实测确认过的方言；没测过或值非法返回 null（= 回落到静态推断）。 */
    fun get(app: android.content.Context, url: String, model: String): ReasoningDialect? {
        val raw = prefs(app).getString(key(url, model), null) ?: return null
        if (raw == "NONE") return ReasoningDialect.NONE
        return runCatching { ReasoningDialect.valueOf(raw) }.getOrNull()
    }

    fun put(app: android.content.Context, url: String, model: String, dialect: ReasoningDialect) {
        prefs(app).edit().putString(key(url, model), dialect.name).apply()
    }

    /** 清掉该组合的实测记录（自动降级时用：说明之前的假设是错的）。 */
    fun clear(app: android.content.Context, url: String, model: String) {
        prefs(app).edit().remove(key(url, model)).apply()
    }
}
