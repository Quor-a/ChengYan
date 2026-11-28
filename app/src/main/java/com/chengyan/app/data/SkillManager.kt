package com.chengyan.app.data

import android.content.Context
import java.io.File

/**
 * Skills 工作规程（澄言独立自研实现，不依赖任何第三方项目）。
 *
 * 每个 skill = filesDir/skills/<id>/SKILL.md（YAML 风格 frontmatter + Markdown 正文）：
 * ```
 * ---
 * name: 代码审查
 * description: 按团队规范审查代码
 * ---
 * # 规程正文
 * ...
 * ```
 * - frontmatter 支持 name / description（兼容简写 desc），值可带引号；
 * - 启用的 skill 正文注入系统提示词，AI 匹配任务时严格照做；
 * - skills/<id>/scripts/ 下可放脚本，由终端工具（linux 工具）直接运行；
 *   启用规程注入时会把脚本绝对路径一并告知 AI，方便其调用。
 *
 * 所有解析均为纯 Kotlin，无外部依赖，可单测。
 */
object SkillManager {

    data class Skill(
        val id: String,
        val name: String,
        val desc: String,
        val body: String,
        val enabled: Boolean,
        val scripts: List<File>,
    ) {
        val hasScripts: Boolean get() = scripts.isNotEmpty()
    }

    private const val PREF = "skills"

    /** 技能根目录（filesDir/skills），不存在则创建。 */
    fun root(ctx: Context): File = File(ctx.filesDir, "skills").apply { mkdirs() }

    /** 列出全部技能（按名称排序）。frontmatter 损坏时降级：name=目录名，body=原文。 */
    fun list(ctx: Context): List<Skill> {
        val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return root(ctx).listFiles()?.filter { it.isDirectory }?.mapNotNull { d ->
            val md = File(d, "SKILL.md")
            if (!md.isFile) return@mapNotNull null
            val text = runCatching { md.readText(Charsets.UTF_8) }.getOrDefault("")
            val (front, body) = splitFront(text)
            val scriptsDir = File(d, "scripts")
            val scripts = if (scriptsDir.isDirectory)
                scriptsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
            else emptyList()
            Skill(
                id = d.name,
                name = front["name"]?.takeIf { it.isNotBlank() } ?: d.name,
                desc = (front["description"] ?: front["desc"] ?: "").trim('"', '\''),
                body = body,
                enabled = prefs.getBoolean("en_${d.name}", true),
                scripts = scripts,
            )
        }?.sortedBy { it.name } ?: emptyList()
    }

    fun get(ctx: Context, id: String): Skill? = list(ctx).find { it.id == id }

    /**
     * 新建/覆盖一个技能：id 即目录名（已做安全清洗）。返回错误信息，null=成功。
     * frontmatter 字段值统一加引号 escape，防止值内的冒号/换行破坏 YAML 结构。
     */
    fun save(ctx: Context, id: String, name: String, desc: String, body: String): String? {
        val sid = id.trim().replace(Regex("[^a-zA-Z0-9_\u4e00-\u9fa5-]"), "-").take(48)
        if (sid.isBlank()) return "名称无效"
        val d = File(root(ctx), sid)
        if (!d.isDirectory && !d.mkdirs()) return "无法创建技能目录"
        val safeName = escYaml(name.ifBlank { sid })
        val safeDesc = escYaml(desc)
        val content = "---\nname: $safeName\ndescription: $safeDesc\n---\n\n${body.trim()}\n"
        return runCatching { File(d, "SKILL.md").writeText(content, Charsets.UTF_8) }
            .exceptionOrNull()?.let { "写入失败：${it.message}" }
    }

    fun delete(ctx: Context, id: String): Boolean = runCatching {
        File(root(ctx), id).deleteRecursively()
    }.getOrDefault(false)

    fun setEnabled(ctx: Context, id: String, on: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("en_$id", on).apply()
    }

    fun scriptDir(ctx: Context, id: String): File = File(File(root(ctx), id), "scripts")

    /**
     * 已启用技能的注入文本（系统提示词用；总长上限，超出按顺序截断）。
     * 每个技能若有 scripts/，把脚本绝对路径写入提示词，便于 AI 用终端工具执行。
     */
    fun promptInjection(ctx: Context, budget: Int = 6000): String {
        val on = list(ctx).filter { it.enabled }
        if (on.isEmpty()) return ""
        val sb = StringBuilder("【Skills 工作规程】以下是用户配置的技能规程，匹配当前任务时严格照做：\n")
        for (s in on) {
            val descLine = if (s.desc.isNotBlank()) " — ${s.desc}" else ""
            val scriptLine = if (s.hasScripts)
                "\n可用脚本（用终端工具执行）：\n" + s.scripts.joinToString("\n") { "  - ${it.absolutePath}" }
            else ""
            val block = "\n## ${s.name}$descLine\n${s.body.trim()}$scriptLine\n"
            if (sb.length + block.length > budget) {
                sb.append("\n（更多技能超出预算未注入）")
                break
            }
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
                if (k.isNotBlank()) front[k] = l.substring(i + 1).trim().trim('"', '\'')
            }
        }
        return front to body
    }

    /** YAML 值转义：用双引号包裹并转义内部引号与反斜杠。 */
    private fun escYaml(v: String): String =
        "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""
}
