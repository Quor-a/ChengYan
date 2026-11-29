package com.chengyan.app.data

import android.content.Context
import java.io.File

/**
 * Skills 完整架构：每个 skill = filesDir/skills/<id>/SKILL.md（frontmatter name/desc + 正文）。
 * 启用的 skill 内容注入系统提示词，AI 按其规程执行对应类型任务；目录里还可放 scripts/ 由终端直接运行。
 */
object SkillManager {

    data class Skill(
        val id: String,
        val name: String,
        val desc: String,
        val body: String,
        val enabled: Boolean,
        val hasScripts: Boolean,
        val scripts: List<File> = emptyList(),
    )

    private const val PREF = "skills"

    fun root(ctx: Context) = File(ctx.filesDir, "skills").apply { mkdirs() }

    /** 某个技能的脚本目录；导入 ZIP 时把 scripts/ 落到这里。 */
    fun scriptDir(ctx: Context, id: String): File = File(root(ctx), id).let { File(it, "scripts") }

    fun list(ctx: Context): List<Skill> {
        val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return root(ctx).listFiles()?.filter { it.isDirectory }?.mapNotNull { d ->
            val md = File(d, "SKILL.md")
            if (!md.isFile) return@mapNotNull null
            val text = runCatching { md.readText(Charsets.UTF_8) }.getOrDefault("")
            val (front, body) = splitFront(text)
            val scriptFiles = File(d, "scripts").listFiles()?.filter { it.isFile }.orEmpty()
            Skill(
                id = d.name,
                name = front["name"]?.takeIf { it.isNotBlank() } ?: d.name,
                // front 的值已由 splitFront→unescapeYaml 正确还原，不可再 trim 引号，
                // 否则以引号开头/结尾的正常描述会被二次剥离。
                desc = front["description"] ?: front["desc"] ?: "",
                body = body,
                enabled = prefs.getBoolean("en_" + d.name, true),
                hasScripts = scriptFiles.isNotEmpty(),
                scripts = scriptFiles,
            )
        }?.sortedBy { it.name } ?: emptyList()
    }

    fun get(ctx: Context, id: String): Skill? = list(ctx).find { it.id == id }

    /** 新建/覆盖：id 即目录名。返回错误信息，null=成功。 */
    fun save(ctx: Context, id: String, name: String, desc: String, body: String): String? {
        val sid = id.trim().replace(Regex("[^a-zA-Z0-9_\\u4e00-\\u9fa5-]"), "-").take(48)
        if (sid.isBlank()) return "名称无效"
        val d = File(root(ctx), sid)
        if (!d.isDirectory) d.mkdirs()
        File(d, "SKILL.md").writeText(
            "---\nname: $name\ndesc: $desc\n---\n\n$body\n", Charsets.UTF_8
        )
        return null
    }

    fun delete(ctx: Context, id: String): Boolean = File(root(ctx), id).deleteRecursively()

    /**
     * 从一份完整 SKILL.md 文本导入技能（市场下载 / 本地导入的统一入口）。
     *
     * 与 [save] 的区别：save 是手写三字段重新拼装；import 保留原文（frontmatter + 完整文档排版），
     * 只从 frontmatter 读 name/description 用于列表与提示词，正文原样落盘 —— 这正是"能力导入"的核心。
     *
     * @param preferredId 目录名候选；为空时用 frontmatter.name，再退化为 import-<时间戳>
     * @return 安装后的 skill id，失败抛异常由调用方捕获
     */
    fun importSkillMd(ctx: Context, mdText: String, preferredId: String = ""): String {
        val (front, _) = splitFront(mdText)
        val name = front["name"]?.takeIf { it.isNotBlank() } ?: preferredId
        val base = (preferredId.ifBlank { name }).ifBlank { "import-${System.currentTimeMillis()}" }
        val sid = base.trim().replace(Regex("[^a-zA-Z0-9_\u4e00-\u9fa5-]"), "-").take(48)
        if (sid.isBlank()) throw IllegalArgumentException("技能名称无效或缺失")
        val d = File(root(ctx), sid)
        if (!d.isDirectory && !d.mkdirs()) throw IllegalStateException("无法创建技能目录")
        File(d, "SKILL.md").writeText(mdText.removePrefix("\uFEFF"), Charsets.UTF_8)
        return sid
    }

    /**
     * 从 ZIP 流导入完整技能包（SKILL.md 在根或单层子目录，连同 scripts/ 一起解包）。
     * 只解出 SKILL.md 与 scripts/ 下的文件，忽略其余，防止恶意路径穿越。
     */
    fun importSkillZip(ctx: Context, zipBytes: ByteArray, preferredId: String = ""): String {
        val baseDir = File(ctx.cacheDir, "skill_unzip_${System.currentTimeMillis()}").apply { mkdirs() }
        var skillMd: File? = null
        var sourceDir: File? = null
        try {
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/')
                    // 路径穿越防护：拒绝 .. 与绝对路径
                    if (!entry.isDirectory && !name.startsWith("/") && !name.contains("..")) {
                        val fileName = name.substringAfterLast('/')
                        if (fileName.equals("SKILL.md", true)) {
                            val out = File(baseDir, "SKILL.md")
                            out.outputStream().use { zis.copyTo(it) }
                            skillMd = out
                            sourceDir = baseDir
                        }
                    }
                    // scripts/ 下的文件（ZIP 内可能是 scripts/xxx 或 <dir>/scripts/xxx）
                    if (!entry.isDirectory && name.contains("scripts/") && !name.contains("..") && !name.startsWith("/")) {
                        val rel = name.substring(name.indexOf("scripts/"))
                        val out = File(baseDir, rel)
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zis.copyTo(it) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            val md = skillMd ?: throw IllegalArgumentException("ZIP 内没有 SKILL.md")
            val id = importSkillMd(ctx, md.readText(Charsets.UTF_8), preferredId)
            val srcScripts = sourceDir?.let { File(it, "scripts") }
            if (srcScripts?.isDirectory == true) {
                val dst = scriptDir(ctx, id).apply { mkdirs() }
                srcScripts.listFiles()?.filter { it.isFile }?.forEach { it.copyTo(File(dst, it.name), true) }
            }
            return id
        } finally {
            runCatching { baseDir.deleteRecursively() }
        }
    }

    fun setEnabled(ctx: Context, id: String, on: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("en_$id", on).apply()
    }

    /** 已启用 skills 的注入文本（系统提示词用；总长上限，超出按顺序截断）。 */
    fun promptInjection(ctx: Context, budget: Int = 6000): String {
        val on = list(ctx).filter { it.enabled }
        if (on.isEmpty()) return ""
        val sb = StringBuilder("【Skills 工作规程】以下是用户配置的技能规程，匹配当前任务时严格照做：\n")
        for (s in on) {
            val block = "\n## ${s.name}" + (if (s.desc.isNotBlank()) " — ${s.desc}" else "") + "\n" + s.body.trim() + "\n"
            if (sb.length + block.length > budget) { sb.append("\n（更多技能超出预算未注入）"); break }
            sb.append(block)
        }
        return sb.toString()
    }

    /**
     * 解析 SKILL.md 的 frontmatter。
     * 规则：首行（允许 UTF-8 BOM）必须是独占一行的 `---`；结束分隔符也必须独占一行；
     * 正文从结束分隔符的下一行开始。任一不满足则视为无 frontmatter，全文当正文。
     */
    private fun splitFront(text: String): Pair<Map<String, String>, String> {
        val clean = text.removePrefix("\uFEFF")
        val lines = clean.split('\n', limit = 2)
        if (lines.isEmpty() || lines[0].trim() != "---") return emptyMap<String, String>() to clean
        val rest = lines.getOrNull(1) ?: return emptyMap<String, String>() to ""
        // 找独占一行的结束分隔符（允许行尾空白）
        var cut = -1
        var offset = 0
        val restLines = rest.split('\n')
        for (line in restLines) {
            if (line.trim() == "---") { cut = offset; break }
            offset += line.length + 1
        }
        if (cut < 0) return emptyMap<String, String>() to clean
        val frontRaw = rest.substring(0, cut)
        val body = rest.substring(cut).let { s ->
            val nl = s.indexOf('\n')
            if (nl >= 0) s.substring(nl + 1) else ""
        }
        val front = mutableMapOf<String, String>()
        frontRaw.lineSequence().forEach { l ->
            val i = l.indexOf(':')
            if (i > 0) {
                val k = l.substring(0, i).trim().lowercase()
                if (k.isNotBlank()) front[k] = unescapeYaml(l.substring(i + 1).trim())
            }
        }
        return front to body
    }

    /** YAML 值转义：用双引号包裹并转义内部引号与反斜杠。 */
    private fun escYaml(v: String): String =
        "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

    /**
     * YAML 值反转义 —— 与 [escYaml] 严格互逆（QA 回归修复）。
     * - 双引号包裹：去首尾引号，先还原 `\"`→`"`，再还原 `\\`→`\`（顺序不能反，否则 `\\"` 会错）；
     * - 单引号包裹：按 YAML 语义保留反斜杠字面量，只去首尾引号；
     * - 裸值：原样返回（兼容历史未加引号的 SKILL.md）。
     */
    private fun unescapeYaml(raw: String): String {
        val v = raw.trim()
        if (v.length >= 2 && v.first() == '"' && v.last() == '"') {
            return v.substring(1, v.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        if (v.length >= 2 && v.first() == '\'' && v.last() == '\'') {
            return v.substring(1, v.length - 1)
        }
        return v
    }
}
