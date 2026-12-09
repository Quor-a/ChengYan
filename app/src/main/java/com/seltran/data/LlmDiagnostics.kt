package com.seltran.data

import android.content.Context
import android.content.ContentUris
import android.content.ContentValues
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * LLM 请求诊断落地（2026-12-07）。
 * 每次失败追加一行到 Download/seltran_llm_diag.txt：
 * 时间 / URL / 模型 / 请求头名 / HTTP 码 / 错误体。
 * 用户可直接把文件发出来，不必反复 adb 抓日志。
 */
object LlmDiagnostics {
    private val lock = Any()
    private const val NAME = "seltran_llm_diag.txt"

    fun logFailure(
        ctx: Context,
        url: String,
        model: String,
        headerNames: String,
        code: Int,
        body: String,
        reqBody: String = "",
    ) {
        val line = "${SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())} | " +
            "url=$url | model=$model | headers=$headerNames | http=$code | body=${body.replace("\n", " ").take(800)}\n" +
            // req 截断从 2000 放宽到 20000：2000 字符连 messages 段都看不到，
            // 400 真凶（reasoning_content 缺失 / 坏 arguments）全藏在 messages 里。
            (if (reqBody.isNotBlank()) "    req=${reqBody.replace("\n", " ").take(20000)}\n" else "") +
            // 结构化 messages 摘要 + 请求体尾部：即使 req 截断，也能看到每条消息的角色/
            // content 形态/reasoning_content 有无（rc= 空串长度，rc=- 缺字段）/tool_calls 与
            // arguments 合法性（名字后 ! = 坏 JSON）/tool_call_id。
            summarizeMessages(reqBody) + tailOf(reqBody)
        synchronized(lock) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, NAME)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                }
                val resolver = ctx.contentResolver
                // 找已存在的同名文件追加，否则新建
                val existing = resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(NAME), null,
                )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
                val uri = if (existing != null) {
                    ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, existing)
                } else {
                    resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                } ?: return
                resolver.openOutputStream(uri, if (existing != null) "wa" else "w")?.use {
                    it.write(line.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    /**
     * messages 结构摘要：role / content 形态 / reasoning_content 有无与长度 / tool_calls
     * （arguments 合法性，名字后带 ! = 坏 JSON）/ tool_call_id 尾号。
     * 每条一行段落，长对话也能完整落盘 —— 400 真凶（缺 reasoning_content、坏 arguments、
     * 孤儿 tool 结果）一眼可见。
     */
    private fun summarizeMessages(reqBody: String): String {
        if (reqBody.isBlank()) return ""
        return runCatching {
            val root = org.json.JSONObject(reqBody)
            val msgs = root.optJSONArray("messages") ?: return ""
            val sb = StringBuilder("    msgs=")
            for (i in 0 until msgs.length()) {
                val m = msgs.optJSONObject(i) ?: continue
                if (i > 0) sb.append(" | ")
                sb.append(m.optString("role")).append('(')
                when (val c = m.opt("content")) {
                    null, org.json.JSONObject.NULL -> sb.append("c=null")
                    is org.json.JSONArray -> sb.append("c=arr").append(c.length())
                    else -> sb.append("c=").append(c.toString().length)
                }
                sb.append(",rc=").append(if (m.has("reasoning_content")) m.optString("reasoning_content").length else "-")
                m.optJSONArray("tool_calls")?.let { tcs ->
                    sb.append(",tc=")
                    for (j in 0 until tcs.length()) {
                        val tc = tcs.optJSONObject(j) ?: continue
                        val f = tc.optJSONObject("function")
                        val args = f?.optString("arguments") ?: ""
                        val argsOk = args.isBlank() ||
                            runCatching { org.json.JSONObject(args) }.isSuccess ||
                            runCatching { org.json.JSONArray(args) }.isSuccess
                        if (j > 0) sb.append(',')
                        sb.append(f?.optString("name")).append(if (argsOk) "" else "!")
                    }
                }
                if (m.has("tool_call_id")) sb.append(",tid=").append(m.optString("tool_call_id").takeLast(6))
                sb.append(')')
            }
            sb.toString()
        }.getOrElse { "    msgs=<parse-fail ${it.message}>" }
    }

    /** 请求体尾部 3000 字符：messages 末尾（最近几轮 / 回放 tool_calls）永远可见。 */
    private fun tailOf(reqBody: String): String {
        if (reqBody.isBlank()) return ""
        return if (reqBody.length > 3000) "    tail=${reqBody.takeLast(3000).replace("\n", " ")}\n" else ""
    }
}
