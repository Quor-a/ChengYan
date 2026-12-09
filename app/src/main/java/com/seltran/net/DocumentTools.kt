package com.seltran.net

import android.content.Context
import android.content.ContentValues
import android.provider.MediaStore
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.json.JSONObject
import java.io.File

/**
 * 文档生成工具 —— AI 写「真正的文档文件」，不是把 Markdown 当聊天正文吐出来。
 *
 * 用户裁定：AI 要能写真正的文档（含 Markdown 及主流文档格式），
 * 生成的文档作为**附件**出现在对话里，点开走应用内浏览器（真实排版），可保存。
 *
 * 当前支持的「真正文档格式」：
 * - md / markdown：Markdown 文档，应用内按标题/列表/代码块/表格真实排版；
 * - html：完整 HTML 文档，应用内以文本 + 源码方式呈现（可保存后用浏览器打开）；
 * - txt：纯文本。
 * Office（doc/docx/xls/ppt）需要第三方库，当前不生成，由界面提示user。
 */
object DocumentTools {
    const val WRITE = "write_document"
    private val OWNED = setOf(WRITE)
    fun owns(name: String) = name in OWNED

    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", WRITE)
                put(
                    "description",
                    "生成一份真正的文档文件（Markdown/HTML/TXT），保存为附件供用户点开浏览与保存。" +
                        "当用户要你写文档、报告、方案、笔记、说明书、长文时，用本工具把完整内容写进文档，" +
                        "而不是把整篇 Markdown 直接贴在聊天正文里。聊天正文只回一句「文档已生成」。"
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("filename") {
                            put("type", "string")
                            put("description", "文档文件名（不含扩展名），如「项目方案」")
                        }
                        putJsonObject("format") {
                            put("type", "string")
                            put("description", "文档格式：docx（Word 真正文档）/ xlsx（Excel 表格）/ md / html / txt。" +
                            "用户要「真正的文档」时用 docx/xlsx，不要用 md 冒充。")
                            put("enum", kotlinx.serialization.json.JsonArray(listOf(
                                kotlinx.serialization.json.JsonPrimitive("docx"),
                                kotlinx.serialization.json.JsonPrimitive("xlsx"),
                                kotlinx.serialization.json.JsonPrimitive("md"),
                                kotlinx.serialization.json.JsonPrimitive("html"),
                                kotlinx.serialization.json.JsonPrimitive("txt"),
                            )))
                        }
                        putJsonObject("content") {
                            put("type", "string")
                            put("description", "文档完整内容（Markdown 用 #/列表/表格/代码块；HTML 用完整文档）")
                        }
                    }
                    put("required", kotlinx.serialization.json.JsonArray(listOf(
                        kotlinx.serialization.json.JsonPrimitive("content"),
                    )))
                }
            }
        }
    )

    fun execute(ctx: Context, name: String, args: String): ToolOutcome {
        if (name != WRITE) return ToolOutcome("未知文档工具：$name")
        val jo = runCatching { JSONObject(args.ifBlank { "{}" }) }
            .getOrElse { return ToolOutcome("参数不是合法 JSON：${it.message?.take(60)}") }
        val content = jo.optString("content", "")
        if (content.isBlank()) return ToolOutcome("缺少 content：文档内容不能为空")
        val format = jo.optString("format", "md").ifBlank { "md" }.lowercase()
        val (ext, mime, bytes) = when (format) {
            "docx", "word" -> Triple("docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                buildDocx(content))
            "xlsx", "excel" -> Triple("xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                buildXlsx(jo.optString("sheets", ""), content))
            "html", "htm" -> Triple("html", "text/html", content.toByteArray(Charsets.UTF_8))
            "txt" -> Triple("txt", "text/plain", content.toByteArray(Charsets.UTF_8))
            else -> Triple("md", "text/markdown", content.toByteArray(Charsets.UTF_8))
        }
        val base = jo.optString("filename", "文档").ifBlank { "文档" }
            .replace(Regex("[\\/:*?\"<>|]"), "_").take(60)
        val fileName = "$base.$ext"

        // ① 写 App 私有（供应用内真排版浏览）
        val dir = File(ctx.filesDir, "generated_docs").apply { mkdirs() }
        val file = File(dir, "doc_${System.currentTimeMillis()}_${fileName}")
        runCatching { file.writeBytes(bytes) }
            .onFailure { return ToolOutcome("文档写入失败：${it.message?.take(60)}") }

        // ② 写一份到 Download（用户可直接找到）
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                }
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ctx.contentResolver.openOutputStream(uri ?: return@runCatching)?.use { it.write(bytes) }
        }

        val att = com.seltran.data.Attachment(
            // html 单独给一个 type：附件卡与查看器据此走「网页渲染」而不是「文档源码」。
            // 生成的是给人看的网页，打开看到源码等于没打开。
            type = if (ext == "html") "html" else "file",
            name = fileName,
            mime = mime,
            uri = file.absolutePath,
            size = bytes.size.toLong(),
            text = content,
        )
        return ToolOutcome(
            result = "已生成真正的「$fileName」文档并保存到 Download，附在对话里可点开看排版。",
            attachment = att,
            // 真实产物（绝对路径 + 真实字节）：活动流据此显示「生成 方案.docx · 12.4 KB」，
            // 不然这句文案里只有文件名，界面拿不到体积也没法点开。
            files = listOf(
                com.seltran.data.FileOp(path = file.absolutePath, op = "generate", bytes = bytes.size.toLong())
            ),
        )
    }

    /** 用 Apache POI 把 Markdown 结构写成真正的 Word 文档（标题/段落/列表/代码块）。 */
    private fun buildDocx(markdown: String): ByteArray {
        val doc = org.apache.poi.xwpf.usermodel.XWPFDocument()
        markdown.lines().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.startsWith("# ") -> doc.createParagraph().apply {
                    style = "Heading1"; createRun().setText(line.removePrefix("# "))
                }
                line.startsWith("## ") -> doc.createParagraph().apply {
                    style = "Heading2"; createRun().setText(line.removePrefix("## "))
                }
                line.startsWith("### ") -> doc.createParagraph().apply {
                    style = "Heading3"; createRun().setText(line.removePrefix("### "))
                }
                line.startsWith("- ") || line.startsWith("* ") -> doc.createParagraph().apply {
                    style = "ListBullet"; createRun().setText(line.removePrefix("- ").removePrefix("* "))
                }
                line.matches(Regex("\\d+\\. .*")) -> doc.createParagraph().apply {
                    style = "ListNumber"; createRun().setText(line.substringAfter(". "))
                }
                line.isBlank() -> doc.createParagraph()
                else -> doc.createParagraph().createRun().setText(line)
            }
        }
        val out = java.io.ByteArrayOutputStream()
        doc.write(out); doc.close()
        return out.toByteArray()
    }

    /** 用 Apache POI 生成真正的 Excel 表格：sheets 为 JSON 数组 [{name,rows:[[...]]}]，或把 content 按行切分。 */
    private fun buildXlsx(sheetsJson: String, content: String): ByteArray {
        val wb = org.apache.poi.xssf.usermodel.XSSFWorkbook()
        val arr = runCatching { org.json.JSONArray(sheetsJson.ifBlank { "[]" }) }.getOrNull()
        if (arr != null && arr.length() > 0) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sheet = wb.createSheet(o.optString("name", "Sheet${i + 1}"))
                val rows = o.optJSONArray("rows") ?: continue
                for (r in 0 until rows.length()) {
                    val rowArr = rows.optJSONArray(r) ?: continue
                    val row = sheet.createRow(r)
                    for (c in 0 until rowArr.length()) {
                        row.createCell(c).setCellValue(rowArr.optString(c, ""))
                    }
                }
            }
        } else {
            val sheet = wb.createSheet("文档")
            content.lines().forEachIndexed { r, line ->
                val row = sheet.createRow(r)
                // 支持简单 Markdown 表格（| a | b |）与 TSV
                val cells = if (line.contains("|")) line.trim('|').split("|").map { it.trim() }
                            else line.split("\t")
                cells.forEachIndexed { c, v -> if (!v.startsWith("---")) row.createCell(c).setCellValue(v) }
            }
        }
        val out = java.io.ByteArrayOutputStream()
        wb.write(out); wb.close()
        return out.toByteArray()
    }
}
