package com.seltran.data

/**
 * 云模型厂商注册表 —— 移植自 Seltran（开源上游）的 ApiProviderType / ApiProviderConfigCollect。
 *
 * 🔴 2026-12-07 修「内置服务商不接线」：
 * 本枚举原来只有 23 个值，是 core.model.ApiProviderType（35 值）的真子集，
 * 而 ModelConfig.providerType 存的是 core.model 的枚举名 —— 百度/讯飞/Anthropic/Google/
 * 百灵/OpenCode Go/MNN/llama.cpp/Responses 系等 12 个名字 valueOf 直接失败，
 * 静默回退 OPENAI_GENERIC，服务商相关的请求分支（ReasoningEngine ④ 兜底、MiMo 协议等）
 * 全部失效 = 「内置了不接线，也不给用」。
 * 现在名字集合与 core.model.ApiProviderType 逐一对齐（顺序也一致），valueOf 永不失败。
 * detectFromUrl 主机表与 core.model.ApiProviderConfigs.detectProviderFromUrl 对齐。
 */
enum class ApiProviderType(val label: String) {
    OPENAI("OpenAI"),
    OPENAI_RESPONSES("OpenAI Responses"),
    OPENAI_RESPONSES_GENERIC("OpenAI Responses 通用（自定义端点）"),
    OPENAI_GENERIC("OpenAI 通用（自定义端点）"),
    ANTHROPIC("Anthropic Claude"),
    ANTHROPIC_GENERIC("Anthropic 通用（自定义端点）"),
    GOOGLE("Google Gemini"),
    GEMINI_GENERIC("Gemini 通用（自定义端点）"),
    BAIDU("百度 文心一言"),
    ALIYUN("阿里云 通义千问"),
    XUNFEI("讯飞 星火认知"),
    ZHIPU("智谱 GLM"),
    BAICHUAN("百川"),
    MOONSHOT("月之暗面 Kimi"),
    MIMO("小米 MiMo"),
    DEEPSEEK("DeepSeek"),
    MISTRAL("Mistral"),
    SILICONFLOW("硅基流动"),
    IFLOW("iFlow"),
    OPENROUTER("OpenRouter"),
    FOUR_ROUTER("4Router"),
    NOUS_PORTAL("Nous Portal"),
    INFINIAI("无问芯穹"),
    ALIPAY_BAILING("支付宝百灵"),
    DOUBAO("豆包（火山）"),
    NVIDIA("NVIDIA NIM"),
    LMSTUDIO("LM Studio（本地）"),
    OLLAMA("Ollama（本地）"),
    OPENAI_LOCAL("OpenAI 兼容（本地）"),
    MNN("MNN 本地引擎"),
    LLAMA_CPP("llama.cpp 本地引擎"),
    PPINFRA("派欧云"),
    NOVITA("Novita AI"),
    OPENCODE_GO("OpenCode Go"),
    OTHER("其他（自定义）");

    companion object {
        /** 根据 URL 自动识别服务商 —— 主机表与 core.model.ApiProviderConfigs.detectProviderFromUrl 对齐。 */
        fun detectFromUrl(url: String): ApiProviderType {
            val u = url.lowercase()
            return when {
                u.contains("api.openai.com") -> OPENAI
                u.contains("api.anthropic.com") -> ANTHROPIC
                u.contains("generativelanguage.googleapis.com") -> GOOGLE
                u.contains("api.deepseek.com") -> DEEPSEEK
                u.contains("aip.baidubce.com") -> BAIDU
                u.contains("dashscope.aliyuncs.com") -> ALIYUN
                u.contains("spark-api-open.xf-yun.com") -> XUNFEI
                u.contains("open.bigmodel.cn") || u.contains("api.z.ai") -> ZHIPU
                u.contains("api.baichuan-ai.com") -> BAICHUAN
                u.contains("api.moonshot.cn") || u.contains("api.moonshot.ai") || u.contains("api.kimi.com") -> MOONSHOT
                // 🔴 认整个 xiaomimimo.com 域（与 core.model.ApiProviderConfigs 对齐）：
                //    只认 "api.xiaomimimo.com" 会漏掉 Token Plan 端点
                //    token-plan-cn.xiaomimimo.com → 被当成 OPENAI_GENERIC，MiMo 协议分支全失效。
                u.contains("xiaomimimo.com") -> MIMO
                u.contains("codestral.mistral.ai") -> MISTRAL
                u.contains("api.siliconflow.cn") -> SILICONFLOW
                u.contains("apis.iflow.cn") -> IFLOW
                u.contains("openrouter.ai") -> OPENROUTER
                u.contains("4router.net") -> FOUR_ROUTER
                u.contains("inference-api.nousresearch.com") -> NOUS_PORTAL
                u.contains("cloud.infini-ai.com") -> INFINIAI
                u.contains("api.tbox.cn") -> ALIPAY_BAILING
                u.contains("ark.cn-beijing.volces.com") -> DOUBAO
                u.contains("integrate.api.nvidia.com") -> NVIDIA
                u.contains("lmstudio") || u.contains("localhost:1234") || u.contains("127.0.0.1:1234") -> LMSTUDIO
                u.contains("localhost:11434") || u.contains("127.0.0.1:11434") -> OLLAMA
                u.contains("api.ppinfra.com") -> PPINFRA
                u.contains("api.novita.ai") -> NOVITA
                u.contains("opencode.ai") -> OPENCODE_GO
                u.contains("localhost:8000") || u.contains("127.0.0.1:8000") -> OPENAI_LOCAL
                else -> OPENAI_GENERIC
            }
        }
    }
}
