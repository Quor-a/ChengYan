package com.seltran.voicepet.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 朗读风格推导器（旧版的移植版，摘掉人格层）。
 *
 * 为什么需要它：`LLM 情绪标签` 开关的承诺是「AI 回复带情绪 / 语气」。
 * OpenAI 兼容与小米 MiMo 这类服务商的合成接口有一个**自然语言控制**入口
 * （`instructions` / `user` 消息），把「开心俏皮，语速稍快，带笑意」这类一句话指令发过去，
 * 整段朗读就会按这个基调念。没有这一层，开关打开也只是在提示词里加了几个括号，
 * 朗读听起来和关掉一模一样 —— 用户说的「开关是假的」根因就在这里。
 *
 * 两级策略（永不因网络挂掉而变哑）：
 *   1) 主模型轻量推断：借主对话端点做一次极小 max_tokens 调用（4s 超时）；
 *   2) 关键词启发式：纯离线，按情绪词 + 标点给出合理指令。
 *
 * 结果按文本缓存：同一句重复播报（重播、多音色分段）不会反复请求。
 */
object SpeechStyleDeriver {

    private const val TAG = "SeltranSpeechStyle"

    /** 超时必须短：这段要串在「开始出声之前」，等太久等于把语音拖慢。 */
    private const val DERIVE_TIMEOUT_MS = 3000L

    /**
     * 两次模型推导之间的最小间隔。
     *
     * 为什么要限：一次回复可能被语色路由切成 3~5 段，每段都会 building 一次合成请求。
     * 若每段都去问一次模型，用户会听到「回复来了但半天不响」。
     * 限流后：第一段用模型推导（最像人），同一次播报里后面几段走离线启发式，快且稳定。
     */
    private const val MIN_LLM_INTERVAL_MS = 3000L

    @Volatile private var lastLlmAt = 0L

    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    /** 文本指纹 → 风格指令。小容量，满了整体清空（不值钱的一次性结果）。 */
    private val cache = HashMap<String, String>()

    /**
     * 推导一句朗读指令。
     * @return 空串表示「中性朗读」——调用方应把 styleNL 留空，而不是塞一个默认值进请求。
     */
    suspend fun deriveStyle(ctx: Context, text: String): String = withContext(Dispatchers.IO) {
        val clean = VoiceStyle.strip(text).trim()
        if (clean.isEmpty()) return@withContext ""

        val key = "${clean.length}:${clean.take(48)}"
        synchronized(cache) { cache[key] }?.let { return@withContext it }

        val now = System.currentTimeMillis()
        val allowLlm = now - lastLlmAt > MIN_LLM_INTERVAL_MS
        if (allowLlm) lastLlmAt = now

        val fromLlm = if (allowLlm) runCatching { deriveViaLlm(ctx, clean) }.getOrNull() else null
        val style = fromLlm?.takeIf { it.isNotBlank() } ?: heuristic(clean)

        synchronized(cache) {
            if (cache.size > 64) cache.clear()
            cache[key] = style
        }
        style
    }

    /**
     * 关键词启发式：先匹配到的先生效；全不中再按标点兜底。
     * 顺序是刻意的 —— 「好开心，但是有点累」应该读出开心，不是疲惫。
     */
    private fun heuristic(text: String): String {
        val rules = listOf(
            Regex("哈哈|嘻嘻|嘿嘿|耶|太棒了|好开心|太喜欢|开心|高兴|喜欢|可爱|赞|棒|好耶") to "开心活泼，语速稍快，带笑意",
            Regex("呜呜|呜咽|抽泣|伤心|难过|遗憾|可惜|失落|想哭|心碎") to "悲伤温柔，语速偏慢，带鼻音",
            Regex("气死|可恶|混蛋|愤怒|讨厌|烦死|岂有此理|受不了|滚") to "愤怒急切，语速快，声音略带颤抖",
            Regex("害怕|恐惧|吓人|恐怖|担心|紧张|不安|发抖") to "紧张不安，语速偏快，声音微微发颤",
            Regex("恭喜|庆祝|好消息|太好了|胜利|成功|毕业|中奖") to "兴奋喜悦，语速稍快，充满活力",
            Regex("抱歉|对不起|愧疚|忘了|失误|不好意思|遗憾地") to "愧疚温和，语速偏慢，语气放软",
            Regex("警告|注意|危险|小心|务必|必须|记住|严禁") to "严肃郑重，语速沉稳，语气坚定",
            Regex("累|疲惫|困|想睡|休息|安静|沉默|缓缓") to "慵懒平静，语速放慢，气息轻柔",
            Regex("好奇|为什么|怎么|吗？|如何|什么情况|咋") to "好奇疑惑，语速中等，尾音上扬",
            Regex("爱你|喜欢你|想你|抱抱|亲亲|亲爱") to "温柔甜蜜，语速稍慢，带笑意",
            Regex("急|快一点|赶紧|马上|立刻|来不及") to "急切紧迫，语速快，语气紧凑",
            Regex("慢慢|不急|从容|淡定|冷静") to "从容舒缓，语速放慢，语气平和",
        )
        for ((re, hint) in rules) {
            if (re.containsMatchIn(text)) return hint
        }
        val excl = text.count { it == '！' || it == '!' }
        val q = text.count { it == '？' || it == '?' }
        return when {
            excl >= 2 -> "情绪激动，语速稍快"
            q >= 2 -> "好奇疑惑，语速中等，尾音上扬"
            text.length > 80 -> "平缓叙述，语速中等，自然流畅"
            else -> ""
        }
    }

    /**
     * 借主对话端点做一次极小调用。
     *
     * 为什么不用主模型配置的 temperature / 思考档位：这里只要一句描述，
     * 想得越久越没用，反而拖慢语音首字。所以固定 0.4 + 48 tokens。
     */
    private suspend fun deriveViaLlm(ctx: Context, text: String): String? = runCatching {
        val url = VoicePetCloudCfg.url(ctx).trim().trimEnd('/')
        val key = VoicePetCloudCfg.key(ctx)
        val model = VoicePetCloudCfg.chatModel(ctx)
        if (url.isBlank() || key.isBlank() || model.isBlank()) return null

        val sys = "你是语音导演。下面是一段将要被朗读的 AI 回复。请输出一句不超过 25 字的朗读指令，" +
            "用中文描述它的情绪、语速、语气，例如『开心俏皮，语速稍快，带笑意』或『严肃郑重，语速沉稳』。" +
            "只输出这句指令本身，不要解释、不要引号、不要标点包裹。"
        val body = buildJsonObject {
            put("model", model)
            put("temperature", 0.4)
            put("max_tokens", 48)
            put("stream", false)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", sys) })
                add(buildJsonObject { put("role", "user"); put("content", "待朗读文本：\n$text") })
            }
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url("$url/chat/completions")
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()

        withTimeoutOrNull(DERIVE_TIMEOUT_MS) {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty()
                val content = json.parseToJsonElement(raw).jsonObject["choices"]
                    ?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject?.get("content")
                    ?.jsonPrimitive?.content
                content?.trim()?.lines()?.firstOrNull { it.isNotBlank() }?.take(40)
            }
        }
    }.getOrNull()
}
