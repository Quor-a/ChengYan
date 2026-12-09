package com.seltran.net

import android.content.Context
import android.util.Base64
import android.util.Log
import com.seltran.core.model.SeltranFunctionType
import com.seltran.data.ModelConfig
import com.seltran.data.WorkspaceManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 多模态工具（截图 / 视觉理解 / 图片生成 / 视频生成）。
 *
 * 为什么单独成一组而不是塞进 `phone_*`：
 *  - 「看」和「画」用的是**另一套模型**（功能模型配置），跟手机权限、无障碍、Shizuku 都无关；
 *  - 混在手机能力里，用户勾了手机能力就等于顺手把生图模型也打开了，语义不清。
 *
 * 单独成一个来源 `media`（设置 › 功能选择器里叫「视觉与生成」），可单独勾选。
 */
object MediaTools {

    private const val TAG = "MediaTools"

    /**
     * 本模块认领的工具名。
     *
     * `enable_screen_capture` / `screen_capture_status` 是「看屏」的授权入口与状态查询：
     * 截图有两条通道（MediaProjection 系统授权 / 特权 screencap），绝大多数用户没有
     * Shizuku/Root，只能走前者 —— 但系统授权弹窗必须由 AI 自己发起，否则用户永远
     * 不知道有这个能力（旧版就是这样：授权入口藏在某个开关的长按里，等于没有）。
     */
    private val owned = setOf(
        "screenshot", "vision", "image_gen", "video_gen",
        "enable_screen_capture", "screen_capture_status",
    )


    fun owns(name: String): Boolean = name in owned

    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun definitionsJson(): kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.buildJsonArray {
        // ---- 截图 ----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "screenshot")
                put("description", "截取手机当前屏幕并把画面直接返回给你看。两条通道自动选择：" +
                    "① 用户已授权「屏幕捕获（媒体投影）」时走投影抓帧，无需特权；" +
                    "② 否则走 Shizuku / 无线调试 / USB / Root 特权通道。" +
                    "两条都不通时会返回明确的通道状态 —— 那时先调 enable_screen_capture 申请授权。" +
                    "看不清界面、要确认操作结果、要读屏幕上的文字时用它；坐标可据此换算。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("note", buildJsonObject { put("type", "string"); put("description", "这次截图是为了看什么（可省略）") })
                    })
                })
            })
        })
        // ---- 屏幕捕获授权（AI 自己发起系统弹窗）----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "enable_screen_capture")
                put("description", "发起「屏幕捕获 / 媒体投影 / 录屏投屏」系统授权，让 AI 真正看到屏幕像素画面。" +
                    "以下情况必须调用：用户说「看懂屏幕 / 截图看下 / 看看现在屏幕 / 分析当前界面」；" +
                    "或你判断需要识别视频、游戏、WebView、图形、相册、第三方 App 界面等特权通道拿不到的内容。" +
                    "调用后系统会弹出授权框（要开始使用 Seltran 录制或投放吗？），请提示用户点「立即开始 / 下一步」。" +
                    "授权成功后立刻可以截图。参数为空 {}。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                })
            })
        })
        // ---- 屏幕捕获状态 ----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "screen_capture_status")
                put("description", "查询当前「看屏」到底走哪条通道、是否可用：屏幕捕获授权是否已开启、" +
                    "特权通道（Shizuku/无线调试/Root）是否就绪。截图失败但不知道原因时先调它。参数为空 {}。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                })
            })
        })
        // ---- 视觉理解 ----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "vision")
                put("description", "让视觉理解模型「看图回答」：图片识别、OCR 读书、界面理解、截图分析、照片内容描述都走它。" +
                    "图片可以来自当前屏幕（source=screen，会走屏幕捕获授权 / 特权通道自动选择）、" +
                    "手机里的文件（source=path）、或网络图片（source=url）。" +
                    "只想「看到画面」不需要额外分析时优先用 screenshot，比 vision 省一次模型调用。" +
                    "使用的模型由「设置 › 功能模型配置 › 视觉理解」决定，未单独配置时跟随主模型（主模型需支持看图）。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("source", buildJsonObject { put("type", "string"); put("description", "screen=截当前屏幕 / path=本地文件 / url=网络图片，默认 screen") })
                        put("path", buildJsonObject { put("type", "string"); put("description", "source=path 时的文件路径（绝对路径或工作区相对路径）") })
                        put("url", buildJsonObject { put("type", "string"); put("description", "source=url 时的图片地址") })
                        put("prompt", buildJsonObject { put("type", "string"); put("description", "要它回答什么，例如「读出这张图里的所有文字」「这个界面在哪个页面」") })
                    })
                    put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("prompt")) })
                })
            })
        })
        // ---- 图片生成 ----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "image_gen")
                put("description", "调用图片生成模型按文字描述画图，生成的图片会保存到工作区并直接显示给用户。" +
                    "模型由「设置 › 功能模型配置 › 图片生成」决定（必须单独配置，主对话模型不用于生图）。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("prompt", buildJsonObject { put("type", "string"); put("description", "画面描述（主体、风格、构图、光线）") })
                        put("size", buildJsonObject { put("type", "string"); put("description", "尺寸，如 1024x1024 / 1536x1024 / 1024x1536，默认 1024x1024") })
                    })
                    put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("prompt")) })
                })
            })
        })
        // ---- 视频生成 ----
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "video_gen")
                put("description", "调用视频生成模型按文字描述生成短视频（mp4 保存到工作区）。" +
                    "模型由「设置 › 功能模型配置 › 视频生成」决定，走 OpenAI 视频协议（建任务→轮询→取文件），通常要几分钟。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("prompt", buildJsonObject { put("type", "string"); put("description", "视频内容描述") })
                        put("seconds", buildJsonObject { put("type", "integer"); put("description", "时长秒数，默认 4") })
                        put("size", buildJsonObject { put("type", "string"); put("description", "分辨率，如 1280x720，默认 1280x720") })
                    })
                    put("required", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("prompt")) })
                })
            })
        })
    }

    /**
     * 执行。
     *
     * @param global 当前主模型配置：功能模型未单独配置时用它兜底。
     */
    suspend fun execute(
        context: Context,
        name: String,
        argsJson: String,
        global: ModelConfig?,
    ): ToolOutcome {
        val args = runCatching {
            json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap())
        }.getOrDefault(JsonObject(emptyMap()))
        fun str(k: String): String? = args[k]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        fun int(k: String, def: Int): Int = args[k]?.jsonPrimitive?.content?.toIntOrNull() ?: def

        return when (name) {
            // ---- 屏幕捕获授权：AI 自己弹系统框 ----
            "enable_screen_capture" -> {
                val ctrl = com.seltran.vision.ScreenCaptureController.shared(context)
                if (ctrl.isRunning) {
                    ToolOutcome("屏幕捕获已经是开启状态（正在抓帧），可以直接调用 screenshot 看屏幕。")
                } else if (com.seltran.vision.ScreenCaptureHost.available() ||
                    com.seltran.vision.MediaProjectionRequester.available
                ) {
                    val asked = com.seltran.vision.MediaProjectionRequester.request()
                    if (asked) {
                        ToolOutcome(
                            "已发起屏幕捕获授权请求，系统弹窗已弹出。\n" +
                                "请提示用户点「立即开始 / 下一步」（可能要再点一次「开始录制 / 共享」）；" +
                                "授权成功后我可以直接看到屏幕画面。\n" +
                                "用户若点了取消，仍可走特权通道（Shizuku / 无线调试 / Root）截图。",
                        )
                    } else {
                        ToolOutcome(
                            "无法弹出授权框：当前没有可用的界面（App 不在前台）。\n" +
                                "请让用户先打开 Seltran 主界面，再说一次「看下屏幕」。",
                        )
                    }
                } else {
                    ToolOutcome(
                        "无法弹出授权框：当前没有可用的界面（App 不在前台 / 界面还没创建）。\n" +
                            "请让用户先打开 Seltran 主界面，再发起。",
                    )
                }
            }

            // ---- 看屏通道状态 ----
            "screen_capture_status" -> ToolOutcome(buildString {
                append("看屏通道状态\n")
                append(MainScreenCapture.describeChannels())
                append("\n\n说明：\n")
                append("- 屏幕捕获授权（媒体投影）：不需要 Shizuku/Root，用户在系统弹窗点「立即开始」即可；\n")
                append("- 特权通道：Shizuku / 无线调试（配对过）/ USB 调试 / Root 任一即可；\n")
                append("- 两条任一可用即可截图；都没有时调 enable_screen_capture 申请授权。")
            })

            "screenshot" -> {
                val bytes = MainScreenCapture.capturePng()
                    ?: return ToolOutcome(
                        "截图失败：两条通道都不可用。\n" + MainScreenCapture.describeChannels() +
                            "\n\n处理建议：调 enable_screen_capture 发起屏幕捕获授权" +
                            "（用户点系统弹窗的「立即开始」就行，不需要 Shizuku / Root）。",
                    )
                val saved = runCatching {
                    WorkspaceManager.writeBytes(context, "screen-${System.currentTimeMillis()}.png", bytes)
                }.getOrNull()
                ToolOutcome(
                    buildString {
                        append("已截取当前屏幕（${bytes.size / 1024} KB）")
                        if (saved != null) append("，已存到 $saved")
                        str("note")?.let { append("\n用途：$it") }
                        append("\n画面见附图。")
                    },
                    Base64.encodeToString(bytes, Base64.NO_WRAP),
                )
            }

            "vision" -> {
                val source = str("source") ?: "screen"
                val prompt = str("prompt") ?: "描述这张图片的内容；如果是界面截图，说明这是什么应用/页面、有哪些可操作元素。"
                val ep = MediaApi.endpoint(context, SeltranFunctionType.IMAGE_RECOGNITION, global)
                if (!ep.ready) {
                    return ToolOutcome(
                        "视觉理解模型未配置。去 设置 › 功能模型配置 › 视觉理解 选一个能看图的模型" +
                            "（跟随主模型要求主模型支持图片输入）。",
                    )
                }
                val bytes: ByteArray? = when (source) {
                    "path" -> {
                        val p = str("path")
                        if (p == null) null else readLocal(context, p)
                    }
                    "url" -> {
                        val u = str("url")
                        if (u == null) null else runCatching { download(u) }.getOrNull()
                    }
                    else -> MainScreenCapture.capturePng()
                }
                if (bytes == null || bytes.isEmpty()) {
                    return ToolOutcome(
                        when (source) {
                            "path" -> "读不到这个文件：${str("path")}（绝对路径或工作区相对路径都要存在）"
                            "url" -> "下载图片失败：${str("url")}"
                            else -> "截屏失败（两条通道都不可用）。" + MainScreenCapture.describeChannels() +
                                " 处理：调 enable_screen_capture 发起屏幕捕获授权。"
                        },
                    )
                }
                runCatching { MediaApi.vision(ep, prompt, bytes, guessMime(bytes)) }
                    .map { ToolOutcome("视觉理解（${ep.model}）：\n$it") }
                    .getOrElse { ToolOutcome("视觉理解失败：${it.message}") }
            }

            "image_gen" -> {
                val prompt = str("prompt") ?: return ToolOutcome("image_gen 需要 prompt")
                val ep = MediaApi.endpoint(context, SeltranFunctionType.IMAGE_GEN, global)
                if (!ep.ready) {
                    return ToolOutcome(
                        "图片生成模型未配置。去 设置 › 功能模型配置 › 图片生成 填 baseUrl / apiKey / 模型名" +
                            "（如 gpt-image-1、dall-e-3 或你网关上的生图模型）。",
                    )
                }
                runCatching { MediaApi.imageGen(ep, prompt, str("size") ?: "1024x1024") }
                    .map { (bytes, size) ->
                        val name = "gen-${System.currentTimeMillis()}.png"
                        val saved = runCatching { WorkspaceManager.writeBytes(context, name, bytes) }.getOrNull()
                        ToolOutcome(
                            "已生成图片（${ep.model} · $size · ${bytes.size / 1024} KB）" +
                                (if (saved != null) "，保存到 $saved" else "") + "。画面见附图。",
                            Base64.encodeToString(bytes, Base64.NO_WRAP),
                        )
                    }
                    .getOrElse { ToolOutcome("生成图片失败：${it.message}") }
            }

            "video_gen" -> {
                val prompt = str("prompt") ?: return ToolOutcome("video_gen 需要 prompt")
                val ep = MediaApi.endpoint(context, SeltranFunctionType.VIDEO_GEN, global)
                if (!ep.ready) {
                    return ToolOutcome(
                        "视频生成模型未配置。去 设置 › 功能模型配置 › 视频生成 填 baseUrl / apiKey / 模型名。",
                    )
                }
                runCatching {
                    MediaApi.videoGen(ep, prompt, int("seconds", 4), str("size") ?: "1280x720")
                }.map { bytes ->
                    // 视频不能当图片塞给模型，改成保存文件 + 告诉用户在哪
                    val dir = File(context.filesDir, "workspace")
                    if (!dir.isDirectory) dir.mkdirs()
                    val f = File(dir, "gen-${System.currentTimeMillis()}.mp4")
                    f.writeBytes(bytes)
                    ToolOutcome(
                        "已生成视频（${ep.model} · ${bytes.size / 1024} KB）\n保存到：${f.absolutePath}\n" +
                            "告诉用户这个路径即可播放；如需转成可分享文件，用 workspace 工具处理。",
                    )
                }.getOrElse { ToolOutcome("生成视频失败：${it.message}") }
            }

            else -> ToolOutcome("未知媒体工具：$name")
        }
    }

    // ---------- 辅助 ----------

    private fun readLocal(context: Context, path: String): ByteArray? = runCatching {
        val abs = File(path)
        if (abs.isAbsolute && abs.isFile) return abs.readBytes()
        val inWs = File(File(context.filesDir, "workspace"), path.trimStart('/'))
        if (inWs.isFile) inWs.readBytes() else null
    }.getOrNull()

    private fun download(url: String): ByteArray {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IllegalStateException("空响应")
        }
    }

    /** 按文件头猜 mime（data URL 要写对，否则部分网关拒收）。 */
    private fun guessMime(b: ByteArray): String = when {
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "image/png"
        b.size > 3 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() -> "image/gif"
        b.size > 12 && b.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> "image/jpeg"
    }
}
