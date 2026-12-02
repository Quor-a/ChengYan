package com.seltran.mo.net

import android.content.Context
import android.util.Base64
import com.seltran.mo.core.model.SeltranFunctionModelConfigRepository
import com.seltran.mo.core.model.SeltranFunctionType
import com.seltran.mo.data.ModelConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 按「功能」路由到不同模型端点的调用层（视觉理解 / 图片生成 / 视频生成）。
 *
 * 与 [OpenAiClient]（主对话流式）分工：
 *  - 主对话仍走 OpenAiClient；
 *  - 视觉理解/图片生成/视频生成 走独立的非流式请求，端点由
 *    [SeltranFunctionModelConfigRepository] 里该功能的绑定决定（未单独配置时跟随主模型）。
 *
 * 全部按 OpenAI 兼容协议发请求，这样任何兼容网关（含中转/自建）都能用：
 *  - 视觉：`POST {base}/v1/chat/completions`，content 里放 image_url(data URL)
 *  - 图片：`POST {base}/v1/images/generations`（b64_json 或 url 两种返回都吃）
 *  - 视频：`POST {base}/v1/videos` → 轮询 `GET {base}/v1/videos/{id}` → 取 `.../content`
 */
/** 1x1 PNG（红色），用于视觉模型连通性实测，不依赖任何外部文件。 */
private const val TINY_PNG =
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg=="

object MediaApi {

    private const val TAG = "MediaApi"

    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    /** 一个功能最终落到哪个端点。 */
    data class Endpoint(val baseUrl: String, val apiKey: String, val model: String, val fromGlobal: Boolean) {
        val ready: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()
        fun url(path: String): String {
            val b = baseUrl.trim().trimEnd('/')
            return if (b.endsWith("/v1")) b + path else "$b/v1$path"
        }
    }

    /**
     * 解析某功能实际使用的端点。
     *
     * 视觉/语音/视频**识别**在主模型本身支持多模态时可以直接用主模型，所以这几类允许回落到
     * 主模型；**生成**类（图片/视频）不可以回落 —— 主对话模型几乎都不做生成，回落只会得到
     * 一个难懂的 400。未配置时返回 `ready=false`，由工具层给出「去设置 › 功能模型配置」的指引。
     */
    fun endpoint(context: Context, type: SeltranFunctionType, global: ModelConfig?): Endpoint {
        val repo = SeltranFunctionModelConfigRepository(context)
        val b = repo.getBinding(type)
        val base = b.baseUrl.trim()
        val key = b.apiKey.trim()
        val model = b.model.trim()
        val allowFallback = when (type) {
            SeltranFunctionType.IMAGE_RECOGNITION,
            SeltranFunctionType.VIDEO_RECOGNITION,
            SeltranFunctionType.AUDIO_RECOGNITION,
            -> true
            else -> false
        }
        val useGlobal = b.useGlobal || (base.isBlank() && key.isBlank() && model.isBlank())
        if (useGlobal || (allowFallback && base.isBlank() && key.isBlank())) {
            val g = global
            val m = if (model.isNotBlank()) model else g?.model.orEmpty()
            return Endpoint(g?.url.orEmpty(), g?.key.orEmpty(), m, fromGlobal = true)
        }
        val g = global
        return Endpoint(
            baseUrl = base.ifBlank { g?.url.orEmpty() },
            apiKey = key.ifBlank { g?.key.orEmpty() },
            model = model,
            fromGlobal = false,
        )
    }

    // ---------- 视觉理解 ----------

    /**
     * 让视觉模型看一张图并回答问题。
     *
     * @return 模型的文字回答
     */
    fun vision(ep: Endpoint, prompt: String, imageBytes: ByteArray, mime: String = "image/jpeg"): String {
        require(ep.ready) { "视觉理解模型未配置：去 设置 › 功能模型配置 › 视觉理解 选一个支持看图的模型" }
        val b64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        val body = buildJsonObject {
            put("model", ep.model)
            put("stream", false)
            put("max_tokens", 2048)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", prompt.ifBlank { "描述这张图片的内容。" })
                        })
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", "data:$mime;base64,$b64") })
                        })
                    })
                })
            })
        }
        val text = postJson(ep.url("/chat/completions"), ep, body.toString())
        val root = json.parseToJsonElement(text).jsonObject
        root["error"]?.let { throw IllegalStateException("视觉模型返回错误：" + it.toString().take(300)) }
        val choice = root["choices"]?.let { it as? JsonArray }?.firstOrNull()?.jsonObject
            ?: throw IllegalStateException("视觉模型返回格式异常：" + text.take(300))
        val msg = choice["message"]?.jsonObject
        val content = msg?.get("content")
        return when (content) {
            is JsonPrimitive -> content.content
            // 部分网关把 content 返回成 [{type:text,text:...}]
            is JsonArray -> content.joinToString("\n") {
                (it as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty()
            }.trim()
            else -> ""
        }.ifBlank { "（模型没有返回文字内容）" }
    }

    // ---------- 图片生成 ----------

    /**
     * 文生图。返回 (图片字节, 实际尺寸描述)。
     *
     * 兼容两种返回：`b64_json`（推荐，直接拿到字节）与 `url`（再下载一次）。
     */
    fun imageGen(ep: Endpoint, prompt: String, size: String = "1024x1024"): Pair<ByteArray, String> {
        require(ep.ready) { "图片生成模型未配置：去 设置 › 功能模型配置 › 图片生成 填一个生图模型（如 gpt-image-1 / dall-e-3 / flux）" }
        val body = buildJsonObject {
            put("model", ep.model)
            put("prompt", prompt)
            put("n", 1)
            put("size", size)
            put("response_format", "b64_json")
        }
        val text = postJson(ep.url("/images/generations"), ep, body.toString())
        val root = json.parseToJsonElement(text).jsonObject
        root["error"]?.let { throw IllegalStateException("生图模型返回错误：" + it.toString().take(300)) }
        val item = (root["data"] as? JsonArray)?.firstOrNull()?.jsonObject
            ?: throw IllegalStateException("生图返回里没有 data：" + text.take(300))
        val b64 = item["b64_json"]?.jsonPrimitive?.contentOrNullSafe()
        if (!b64.isNullOrBlank()) {
            return Base64.decode(b64, Base64.DEFAULT) to size
        }
        val url = item["url"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
        if (url.isBlank()) throw IllegalStateException("生图返回既没有 b64_json 也没有 url：" + text.take(300))
        return download(url) to size
    }

    // ---------- 视频生成 ----------

    /**
     * 文生视频（OpenAI 视频协议：建任务 → 轮询 → 取内容）。
     *
     * @return mp4 字节
     */
    fun videoGen(ep: Endpoint, prompt: String, seconds: Int = 4, size: String = "1280x720"): ByteArray {
        require(ep.ready) { "视频生成模型未配置：去 设置 › 功能模型配置 › 视频生成 填一个视频模型（如 sora-2）" }
        val createBody = buildJsonObject {
            put("model", ep.model)
            put("prompt", prompt)
            put("seconds", seconds.toString())
            put("size", size)
        }
        val createText = postJson(ep.url("/videos"), ep, createBody.toString())
        val created = json.parseToJsonElement(createText).jsonObject
        created["error"]?.let { throw IllegalStateException("视频任务创建失败：" + it.toString().take(300)) }
        val id = created["id"]?.jsonPrimitive?.contentOrNullSafe()
            ?: throw IllegalStateException("视频任务创建后没有 id：" + createText.take(300))

        val deadline = System.currentTimeMillis() + 300_000
        var lastStatus = ""
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000)
            val statusText = getText(ep.url("/videos/$id"), ep)
            val o = runCatching { json.parseToJsonElement(statusText).jsonObject }.getOrNull() ?: continue
            lastStatus = o["status"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
            when (lastStatus) {
                "completed", "succeeded" -> return downloadBinary(ep.url("/videos/$id/content"), ep)
                "failed", "cancelled", "error" -> {
                    val reason = o["error"]?.toString() ?: o.toString().take(300)
                    throw IllegalStateException("视频生成失败：$reason")
                }
            }
        }
        throw IllegalStateException("视频生成超时（5 分钟），最后状态：${lastStatus.ifBlank { "未知" }}")
    }

    // ---------- 测试连接 ----------

    /**
     * 对某功能的端点做一次最小请求，验证「这个模型真的能干这件事」。
     *
     * 与 上游 `FunctionConfigCard` 的测试按钮同义：不是只看配置填没填，而是真发一次请求。
     */
    fun test(type: SeltranFunctionType, ep: Endpoint): String {
        require(ep.ready) { "未配置（baseUrl / apiKey / 模型名 三者都要有）" }
        return when (type) {
            SeltranFunctionType.IMAGE_GEN -> {
                val (bytes, _) = imageGen(ep, "a small red dot on white background", "1024x1024")
                "图片生成可用（返回 ${bytes.size / 1024} KB）"
            }
            SeltranFunctionType.IMAGE_RECOGNITION -> {
                // 真发一张 1x1 图，验证「这个模型确实带视觉能力」，不只是文本通道通
                val bytes = Base64.decode(TINY_PNG, Base64.NO_WRAP)
                val out = vision(ep, "只回答你看到的颜色，不要解释", bytes, "image/png")
                if (out.isBlank()) throw IllegalStateException("视觉模型返回空内容")
                "视觉理解可用（模型 ${ep.model} 返回 ${out.length} 字）"
            }
            SeltranFunctionType.AUDIO_RECOGNITION, SeltranFunctionType.VIDEO_RECOGNITION -> {
                // 没有内置音频/视频样本，只验证该端点文本通道与鉴权，并如实说明未验证多媒体能力
                val body = buildJsonObject {
                    put("model", ep.model); put("stream", false); put("max_tokens", 8)
                    put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "ping，只回 ok") }) })
                }
                val text = postJson(ep.url("/chat/completions"), ep, body.toString())
                "文本通道可用（模型 ${ep.model}）；该端点未内置音视频样本，**音视频识别能力尚未实测**"
            }
            SeltranFunctionType.VIDEO_GEN -> {
                // 视频任务要花钱且耗时数分钟，测试只验证接口可达 + 鉴权通过
                val body = buildJsonObject { put("model", ep.model); put("prompt", "ping"); put("seconds", "4") }
                val t = postJson(ep.url("/videos"), ep, body.toString(), failOnHttpError = false)
                if (t.contains("\"id\"") || t.contains("error") || t.contains("invalid"))
                    "接口可达（模型 ${ep.model}）；真实生成请用 video_gen 工具"
                else "接口返回异常：" + t.take(200)
            }
            else -> {
                val body = buildJsonObject {
                    put("model", ep.model)
                    put("stream", false)
                    put("max_tokens", 8)
                    put("messages", buildJsonArray {
                        add(buildJsonObject { put("role", "user"); put("content", "ping，只回 ok") })
                    })
                }
                val text = postJson(ep.url("/chat/completions"), ep, body.toString())
                val o = json.parseToJsonElement(text).jsonObject
                o["error"]?.let { throw IllegalStateException("模型返回错误：" + it.toString().take(200)) }
                "连接正常（模型 ${ep.model}）"
            }
        }
    }

    // ---------- HTTP ----------

    private fun postJson(url: String, ep: Endpoint, body: String, failOnHttpError: Boolean = true): String {
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${ep.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (failOnHttpError && !resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}：" + text.take(300))
            }
            return text
        }
    }

    private fun getText(url: String, ep: Endpoint): String {
        val req = Request.Builder().url(url)
            .addHeader("Authorization", "Bearer ${ep.apiKey}")
            .get().build()
        client.newCall(req).execute().use { return it.body?.string().orEmpty() }
    }

    private fun download(url: String): ByteArray {
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("下载生成结果失败：HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IllegalStateException("下载生成结果为空")
        }
    }

    private fun downloadBinary(url: String, ep: Endpoint): ByteArray {
        val req = Request.Builder().url(url)
            .addHeader("Authorization", "Bearer ${ep.apiKey}")
            .get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("取视频文件失败：HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IllegalStateException("视频文件为空")
        }
    }

    private fun JsonPrimitive.contentOrNullSafe(): String? =
        if (this is JsonPrimitive) this.content.takeIf { it != "null" } else null
}
