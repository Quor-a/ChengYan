package com.seltran.net

import android.content.Context
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.json.JSONObject

/**
 * 语音服务工具 —— **整个语音服务只注册这一个工具**。
 *
 * ## 为什么只有一个
 *
 * 用户裁定（原话）：「整个语音服务只需要一个工具调用，包括所有语音服务的调用，
 * 不要分开一个一个注册」。所以这里不按能力拆（不出 tts_speak / tts_stop / tts_voice /
 * stt_transcribe 一堆），而是把语音服务对外的那一条动作通道收成 `speak` 一个工具：
 *
 * - **朗读**：`speak(text="…")` —— 走当前播放源（系统 TTS / 云端 TTS / MiMo），
 *   合成与播放完全交给 [com.seltran.voicepet.core.TtsHolder]，工具本身不关心引擎；
 * - **多音色（语色路由）**：`speak(text="…", voice="晓晓（女）")` —— 每次调用独立合成、
 *   按调用顺序串行播放，所以「多次调用」就是多音色演绎。**音色不是文本标签**，
 *   提示词侧见 [com.seltran.voicepet.core.VoiceStyle.systemHintVoiceColor]；
 * - **中断**：`speak(action="stop")` —— 停止当前播报并清空队列。
 * 实现说明只在「合并粒度」：把 stop 拆成独立的 `stop_speak` 工具
 * 这里按用户要求合成一个工具（`action` 区分），对模型来说仍然是一次注册、一个入口。
 *
 * ## 与「自动朗读」的关系
 *
 * 完全解耦：无论用户开没开自动朗读，模型都可以主动调用本工具发声（唱歌/讲故事/分角色读）。
 * 反过来，本轮如果模型用过本工具，会置位
 * [com.seltran.voicepet.core.TtsHolder.speakToolFiredThisTurn]，调用方据此让「自动朗读」
 * 让位，避免同一段话被念两遍、或顺序错乱。
 */
object VoiceTools {

    /** 唯一的语音工具名。任何语音能力都走它，不新增第二个。 */
    const val SPEAK = "speak"

    /** 本模块拥有的工具名集合（供 [ToolDispatch] 判定，不做前缀猜测）。 */
    private val OWNED = setOf(SPEAK)

    fun owns(name: String): Boolean = name in OWNED

    /**
     * 工具定义（OpenAI tools 数组格式）。
     *
     * `action` 用 enum 而不是让模型传空 text 来停止：模型对 enum 的遵循率远高于
     * 「text 留空表示停止」这种隐式约定，后者还容易把停止误判成漏参数。
     */
    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", SPEAK)
                put(
                    "description",
                    "独立的 AI 语音播报通道，与「自动朗读」开关完全解耦：无论用户是否开启自动朗读，" +
                        "你都应主动用本工具发出语音（如用户让你唱歌、讲故事、朗诵、分角色读等）；" +
                        "可多次调用，按调用顺序依次播放。" +
                        "\n\n【多角色/多音色读法（重要）】需要不同角色用不同声音时，把整段拆成「每个角色一句/一段」，" +
                        "对每一句【单独调用一次本工具】并设 voice 参数（取自系统提供的音色清单的真实音色名或 id）。" +
                        "例如：悟空台词 → speak(\"俺老孙来也！\", voice=\"苏打（男）\")；" +
                        "旁白 → speak(\"师徒继续西行\", voice=\"晓晓（女）\")。" +
                        "每次调用独立合成、按调用顺序串行播放，自然形成多音色演绎。" +
                        "\n【情绪】情绪标签（如 (开心)）仍按原样写在 text 里（标签在文本中），不要写进 voice。" +
                        "\n【voice 省略】省略 voice 则该句用默认音色。" +
                        "\n【停止】用户说「别念了」「停下」「闭嘴」时，用 action=\"stop\"，不要传 text。"
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            put(
                                "description",
                                "say=朗读 text（默认）；stop=立即停止当前播报并清空待播队列"
                            )
                            put("enum", kotlinx.serialization.json.JsonArray(
                                listOf(
                                    kotlinx.serialization.json.JsonPrimitive("say"),
                                    kotlinx.serialization.json.JsonPrimitive("stop"),
                                )
                            ))
                        }
                        putJsonObject("text") {
                            put("type", "string")
                            put("description", "要朗读的文本（可含情绪标签如 (开心)，按原样写入）；action=say 时必填")
                        }
                        putJsonObject("voice") {
                            put("type", "string")
                            put(
                                "description",
                                "本句音色：从系统提供的音色清单选真实音色名或 id（每条带语言标注）；" +
                                    "不同角色设不同 voice，分多次调用本工具实现多音色。省略则用默认音色"
                            )
                        }
                        putJsonObject("lang") {
                            put("type", "string")
                            put("description", "本句语言，如 zh-CN / en-US；省略则用当前设置")
                        }
                    }
                    put("required", kotlinx.serialization.json.JsonArray(emptyList()))
                }
            }
        }
    )

    /**
     * 执行一次语音调用。
     *
     * 一律**立即返回**：合成+播放可能长达几十秒（整首歌），
     * 同步等它播完会把工具循环卡死且无法取消。
     * 所以这里只负责「发起」，真正的串行播报由 TtsHolder 的队列保证。
     */
    fun execute(ctx: Context, name: String, args: String): ToolOutcome {
        if (name != SPEAK) return ToolOutcome("未知语音工具：$name")
        val jo = runCatching { JSONObject(args.ifBlank { "{}" }) }
            .getOrElse { return ToolOutcome("参数不是合法 JSON：${it.message?.take(60)}") }

        val action = jo.optString("action", "say").ifBlank { "say" }.lowercase()

        if (action == "stop") {
            runCatching { com.seltran.voicepet.core.TtsHolder.stop() }
            return ToolOutcome("已停止朗读")
        }

        val text = jo.optString("text", "").trim()
        if (text.isEmpty()) return ToolOutcome("缺少 text 参数（action=say 时必须给出要朗读的文本）")

        // lang 只覆盖语言，不动其它参数；空串视为不指定
        jo.optString("lang", "").takeIf { it.isNotBlank() }?.let {
            runCatching { com.seltran.voicepet.core.TtsPrefs.setLanguage(ctx, it) }
        }

        // voice 参数 → 真实 voice id。
        // 只有云端 / MiMo 才有「音色清单」可言；本地系统朗读由 TtsPrefs.getVoice 决定，
        // 传一个云端 id 进去只会让引擎找不 voice 而回落到默认音。所以本地源直接不解析。
        val rawVoice = jo.optString("voice", "").takeIf { it.isNotBlank() }
        val voiceId = rawVoice?.let { v ->
            runCatching {
                val src = com.seltran.voicepet.core.TtsPrefs.getSource(ctx)
                val cloudLike = src == com.seltran.voicepet.core.TtsPrefs.SOURCE_CLOUD ||
                    src == com.seltran.voicepet.core.TtsPrefs.SOURCE_MIMO
                if (!cloudLike) null
                else {
                    val pid = if (src == com.seltran.voicepet.core.TtsPrefs.SOURCE_MIMO) "mimo"
                    else com.seltran.voicepet.core.TtsProviderPrefs.getProvider(ctx)
                    val def = com.seltran.voicepet.core.TtsProviders.byId(pid)
                    val cfg = com.seltran.voicepet.core.TtsProviderPrefs.getConfig(ctx, pid)
                    def?.let { com.seltran.voicepet.core.CloudTtsCatalog.voiceColorToVoice(it, cfg, v) }
                    // 解析不到就原样透传：自由文本服务商（OpenAI 兼容网关）就是靠字面 voice id
                        ?: v
                }
            }.getOrNull()
        }

        com.seltran.voicepet.core.TtsHolder.prepare(ctx)
        val queued = com.seltran.voicepet.core.TtsHolder.speakAsync(text = text, voice = voiceId)
        if (!queued) return ToolOutcome("TTS 未就绪（缺少上下文），已跳过朗读")

        // 标记「本轮模型主动播报过」→ 自动朗读让位，避免双重朗读 / 顺序错乱
        com.seltran.voicepet.core.TtsHolder.speakToolFiredThisTurn = true

        return ToolOutcome(
            "已请求朗读（后台播放中）" + if (voiceId != null) "（音色=$voiceId）" else ""
        )
    }
}
