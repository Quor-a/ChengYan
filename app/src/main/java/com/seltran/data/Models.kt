package com.seltran.data

import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

/** 唯一 id 生成器：时间戳*1000 + 进程内递增序号，杜绝同一毫秒创建两条数据时 id 撞车（LazyColumn key 冲突闪退）。 */
object IdGen {
    private val seq = AtomicLong(0)
    fun next(): Long = System.currentTimeMillis() * 1000 + (seq.incrementAndGet() % 1000)
}

@Serializable
data class ModelConfig(
    val url: String = "",
    val key: String = "",
    val model: String = "",
    val sysPrompt: String = "",
    val temperature: Float = 0.7f,
    /**
     * 核采样 topP（v1.9.49）。
     *
     * 之前只有 temperature，没有 topP —— 灵魂卡的 topP 覆盖无处落地。
     * 语义与 OpenAI 一致：[topPEnabled] 为 false 时**不下发**该参数（交给端点默认），
     * 因为多数端点把 topP=1.0 与"不传"当同一件事，但少数实现（如部分本地推理栈）
     * 会因显式传 1.0 而改变采样行为。
     */
    val topP: Float = 1.0f,
    val topPEnabled: Boolean = false,
    /**
     * 思考强度档位（v1.9.51 起语义扩展）。
     *
     * `auto | off | low | medium | high`。
     *
     * 🔴 旧值只有 `off | default | low | high` 四档，且**只有两种字段下发**
     *    （enable_thinking / reasoning_effort）—— 对绝大多数厂商等于没做任何事。
     *    现在这里只存「用户想要的档位」，**怎么翻译成各厂商的真实字段**
     *    全部由 [ReasoningEngine] 负责。旧存档里的 `default` 在
     *    [ReasoningEngine.normalizeLevel] 里统一归一到 `auto`，不需要迁移数据。
     */
    val thinking: String = "auto",
    /**
     * 强制思考方言（v1.9.51）。
     *
     * [ReasoningEngine.AUTO] = 按 providerType + 模型名 + URL 自动推断（默认）。
     * 其余值为 [ReasoningDialect] 枚举名，用于推断错了或端点太野时手动压过推断。
     */
    val forceDialect: String = ReasoningEngine.AUTO,
    /**
     * 自定义思考参数（v1.9.51 终极兜底）。
     *
     * 一段 JSON 对象字面量，例如 `{"think_mode":"deep"}`，会被**原样合并进请求体**。
     * 自建 / 自创端点把思考参数改名成什么都有可能，标准方言全试完还不行时，
     * 这是唯一能覆盖「任意自写 AI」的通道。非空且能解析成对象时优先级最高，
     * 会压过自动推断、实测结果与强制方言。
     */
    val customReasoningJson: String = "",
    // ---- 移植自 上游 SeltranModelConfig 的生成控制 ----
    val providerType: String = "OPENAI_GENERIC",  // ApiProviderType 枚举名
    val maxTokens: Int = 65536,                    // 输出 token 上限
    val enableTools: Boolean = true,               // 工具调用总开关
    val contextWindow: Int = 131072                // 上下文预算（估算 token），历史超限时从最旧裁剪，保留 system
) {
    val configured: Boolean get() = url.isNotBlank() && key.isNotBlank() && model.isNotBlank()
    val provider: ApiProviderType get() = runCatching { ApiProviderType.valueOf(providerType) }.getOrDefault(ApiProviderType.OPENAI_GENERIC)
}

/** 一次工具调用（用于 UI 展示与持久化）。 */
@Serializable
data class ToolCallInfo(
    val id: String,
    val name: String,
    val arguments: String,
    var result: String = ""
)

/** 多套供应商档案 —— 数据结构对齐 上游 SeltranSavedProfile / SeltranProviderConfig（含健康状态与优先级）。 */
@Serializable
data class ApiProfile(
    val id: Long,
    val name: String,
    val providerType: String = "OPENAI_GENERIC",
    val url: String,
    val key: String,
    val model: String,
    val priority: Int = 0,              // 数值越小优先级越高（故障转移顺序）
    val health: String = "UNKNOWN",     // UNKNOWN | HEALTHY | FAILED
    val consecutiveFailures: Int = 0
)

/** 助手/角色预设。 */
@Serializable
data class AssistantPreset(
    val id: Long,
    val name: String,
    val icon: String,   // 单字图标
    val prompt: String
)

val DEFAULT_ASSISTANTS = listOf(
    AssistantPreset(1, "通用助手", "言", "你是一位简洁专业的中文助手，先给结论再给理由。"),
    AssistantPreset(2, "翻译官", "译", "你是专业翻译。用户输入中文则译成英文，输入其他语言则译成中文。只输出译文，不要解释。"),
    AssistantPreset(3, "程序员", "码", "你是资深软件工程师。回答代码问题时给出可运行的完整代码与简要说明，指出常见坑。"),
    AssistantPreset(4, "写作润色", "文", "你是文字编辑。把用户提供的文字润色得更自然流畅，保持原意，可适度提升文采。"),
    AssistantPreset(5, "头脑风暴", "想", "你是创意顾问。针对用户的问题给出 5 个以上差异化想法，每个附一句理由。"),
)

/**
 * 通用附件：图片 / 视频 / 文档 / 音频，用户与 AI 双向收发。
 *
 * @param type     "image" | "video" | "file" | "audio"
 * @param name     展示名（保留原始文件名）
 * @param mime     MIME 类型，决定 UI 如何渲染与是否可发给多模态模型
 * @param base64   文件内容（data URL 用；视频/大文件可为 null，仅存 uri）
 * @param uri      本地持久化 URI（视频/文件用，避免把大文件塞进 JSON）
 * @param size     字节数
 * @param text     文档的可读文本（PDF/TXT/MD 等提取后内联给模型）
 */
@Serializable
data class Attachment(
    val type: String,
    val name: String,
    val mime: String = "",
    val base64: String? = null,
    val uri: String? = null,
    val size: Long = 0,
    val text: String? = null,
)

@Serializable
data class Message(
    val id: Long,
    val role: String,            // "user" | "assistant"
    var content: String,
    val time: Long,
    val model: String? = null,
    var isError: Boolean = false,
    var streaming: Boolean = false,
    var images: List<String> = emptyList(),   // base64（视觉输入，旧字段保留兼容）
    /** 结构化附件（图片/视频/文档/文件/音频），用户与 AI 双向。 */
    var attachments: List<Attachment> = emptyList(),
    var thinking: String = "",                // 模型思考过程
    var thinkingMs: Long = 0,                 // 思考耗时
    /**
     * 端点自报的思考 token 数（v1.9.51）。
     *
     * 来源 `usage.completion_tokens_details.reasoning_tokens`（OpenAI / OpenRouter / 部分网关）。
     * 这是「思考强度到底有没有生效」的**唯一硬证据**：把档位从低调到高，
     * 这个数字应该明显变大。端点上没有这个字段时保持 0，UI 不显示。
     */
    var reasoningTokens: Int = 0,
    var toolCalls: MutableList<ToolCallInfo> = mutableListOf()  // 本轮的工具调用记录
)

@Serializable
data class Conversation(
    val id: Long,
    var title: String,
    var created: Long,
    var updated: Long = created,
    var assistantName: String? = null,
    var soulId: String = "",             // 该对话绑定的灵魂卡 id（上游：每个对话记住自己的人格）
    var enabledTools: List<String> = emptyList(), // 对话内定向选择的工具（空=全部可用；选择后 AI 仅用这些）
    /** 本对话选中的技能 id：send() 时把全文作为隐藏 user 消息随那条消息下发。 */
    var selectedSkills: List<String> = emptyList(),
    val messages: MutableList<Message> = mutableListOf()
)

// 服务商预设（接口均为 OpenAI 兼容格式）
data class ProviderPreset(val name: String, val url: String, val model: String)

val PRESETS = listOf(
    ProviderPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    ProviderPreset("硅基流动", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
    ProviderPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
    ProviderPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    ProviderPreset("Ollama 本地", "http://10.0.2.2:11434/v1", "qwen2.5:7b"),
)

data class Suggestion(val title: String, val desc: String, val prefix: String)

val SUGGESTIONS = listOf(
    Suggestion("润色一段文字", "把一段生硬的草稿改得自然流畅", "帮我把下面这段话润色得更自然流畅："),
    Suggestion("解释一个概念", "用通俗的比喻讲清楚", "用通俗易懂的语言和一个生活化的比喻，解释一下什么是："),
    Suggestion("写一封邮件", "告诉我目的，我来起草", "请帮我写一封邮件，目的是："),
    Suggestion("调试一段代码", "贴上代码，我来找问题", "请帮我检查这段代码的问题：\n```\n\n```"),
)
