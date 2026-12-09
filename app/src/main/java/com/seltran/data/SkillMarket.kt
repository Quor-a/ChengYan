package com.seltran.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.seltran.core.SeltranUa

/**
 * Skills 市场（Seltran独立自研，不依赖任何第三方项目）。
 *
 * 模型：源 = 一个返回 JSON 索引的 URL；索引列出可安装的技能（name/desc/下载地址）。
 * 内置「开源社区」「社区镜像」两个默认源，用户可增删改自定义镜像（指向自己的索引）。
 *
 * 索引协议（GET <源URL> → JSON）：
 * ```json
 * [
 *   {"id":"code-review","name":"代码审查","desc":"...","skillMdUrl":"https://.../SKILL.md"},
 *   {"id":"x","name":"X","desc":"...","zipUrl":"https://.../x.zip"}
 * ]
 * ```
 * 也接受包裹形式 {"skills":[...]}。skillMdUrl 与 zipUrl 二选一；下载后交给
 * [SkillManager.importSkillMd] / [SkillManager.importSkillZip] 原样安装。
 *
 * 纯 Kotlin + SharedPreferences + HttpURLConnection，无额外依赖。
 */
object SkillMarket {

    data class Source(val id: String, val name: String, val url: String, val builtin: Boolean = false)
    data class Entry(
        val id: String,
        val name: String,
        /** 中文名（已知技能才有；没有就显示 name）。 */
        val zhName: String = "",
        val desc: String,
        val skillMdUrl: String = "",
        val zipUrl: String = "",
        val sourceId: String,
    ) {
        val displayName: String get() = zhName.ifBlank { name }
    }

    private const val PREF = "seltran_skill_market"
    private const val KEY_SOURCES = "sources"

    /** 内置源：开源社区（GitHub 仓库目录）与社区镜像（jsDelivr 同源），都返回真实可浏览的索引。 */
    val builtinSources: List<Source> = listOf(
        Source(
            "community", "开源社区（GitHub · anthropics/skills）",
            "https://api.github.com/repos/anthropics/skills/contents/skills", true,
        ),
        Source(
            "mirror", "社区镜像（jsDelivr · anthropics/skills）",
            "https://data.jsdelivr.com/v1/packages/gh/anthropics/skills@main?structure=flat", true,
        ),
        // 第二个真实仓库：obra/superpowers 的 skills/ 目录（工程流程类技能，长期维护）
        Source(
            "superpowers", "开源社区（GitHub · obra/superpowers）",
            "https://api.github.com/repos/obra/superpowers/contents/skills", true,
        ),
        Source(
            "superpowers_mirror", "社区镜像（jsDelivr · obra/superpowers）",
            "https://data.jsdelivr.com/v1/packages/gh/obra/superpowers@main?structure=flat", true,
        ),
    )

    /**
     * 已知技能的中文名（slug → 中文名）。
     *
     * 只列能一眼对应的，**不猜**：猜错比没有更糟。简介一律从 SKILL.md 的 frontmatter 现取
     * （见 [enrich]），这样任何自定义镜像里的陌生技能也能显示「这是什么」。
     */
    private val ZH_NAMES: Map<String, String> = mapOf(
        "pdf" to "PDF 处理",
        "docx" to "Word 文档",
        "pptx" to "PPT 演示",
        "xlsx" to "Excel 表格",
        "frontend-design" to "前端设计",
        "mcp-builder" to "MCP 服务开发",
        "skill-creator" to "技能编写",
        "webapp-testing" to "Web 应用测试",
        "theme-factory" to "主题生成",
        "algorithmic-art" to "算法艺术画",
        "canvas-design" to "画布设计",
        "brand-guidelines" to "品牌规范",
        "doc-coauthoring" to "文档协作撰写",
        "internal-comms" to "内部沟通文案",
        "claude-api" to "Claude API 用法",
        "slack-gif-creator" to "Slack GIF 制作",
        "web-artifacts-builder" to "网页作品构建",
        "academy-guide" to "教学指南",
        "discernment-nudge" to "判断力提示",
        "brainstorming" to "头脑风暴",
        "writing-plans" to "写实施计划",
        "executing-plans" to "执行实施计划",
        "test-driven-development" to "测试驱动开发",
        "systematic-debugging" to "系统化排障",
        "requesting-code-review" to "发起代码评审",
        "receiving-code-review" to "处理评审意见",
        "verification-before-completion" to "完工前验证",
        "using-git-worktrees" to "Git worktree 用法",
        "subagent-driven-development" to "子代理驱动开发",
        "dispatching-parallel-agents" to "并行代理调度",
        "finishing-a-development-branch" to "收尾开发分支",
        "writing-skills" to "编写技能",
        "using-superpowers" to "超能力使用说明",
        "diagnosing-superpowers" to "诊断超能力",
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 全部源 = 内置 + 用户自定义（自定义可覆盖同 id 内置源的 URL）。 */
    fun sources(ctx: Context): List<Source> {
        val custom = runCatching {
            val arr = JSONArray(prefs(ctx).getString(KEY_SOURCES, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                if (id.isBlank() || o.optString("url").isBlank()) null
                else Source(id, o.optString("name", id), o.optString("url"), o.optBoolean("builtin", false))
            }
        }.getOrDefault(emptyList())
        val byId = (builtinSources + custom).associateBy { it.id }
        return byId.values.toList().sortedBy { it.name }
    }

    fun addSource(ctx: Context, name: String, url: String): String? {
        if (name.isBlank() || url.isBlank()) return "名称与 URL 不能为空"
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "URL 必须以 http(s) 开头"
        val id = "custom_" + System.currentTimeMillis()
        val all = sources(ctx).filter { !it.builtin } + Source(id, name.trim(), url.trim())
        saveCustom(ctx, all)
        return null
    }

    fun removeSource(ctx: Context, id: String) {
        saveCustom(ctx, sources(ctx).filter { !it.builtin && it.id != id })
    }

    /** 修改任意源（含内置）的 URL —— 内置源改 URL 后会作为自定义覆盖项持久化。 */
    fun setSourceUrl(ctx: Context, id: String, url: String): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "URL 必须以 http(s) 开头"
        val all = sources(ctx).filter { !it.builtin } .toMutableList()
        val existing = all.firstOrNull { it.id == id }
        if (existing != null) all[all.indexOf(existing)] = existing.copy(url = url.trim())
        else {
            val builtin = builtinSources.firstOrNull { it.id == id } ?: return "源不存在"
            all += builtin.copy(url = url.trim(), builtin = true)
        }
        saveCustom(ctx, all)
        return null
    }

    private fun saveCustom(ctx: Context, list: List<Source>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("builtin", it.builtin)) }
        prefs(ctx).edit().putString(KEY_SOURCES, arr.toString()).apply()
    }

    // ---------- 索引拉取与安装 ----------

    /**
     * 拉取单个源的索引（阻塞，需后台线程调用）。支持三种索引形态，自动识别：
     *
     * 1. **通用 JSON 索引**（自定义镜像最常用）：`[{id,name,desc,skillMdUrl|url|zipUrl}]`，
     *    也接受 `{"skills":[…]}` 包裹；
     * 2. **GitHub 目录**（`api.github.com/repos/<o>/<r>/contents/<path>`）：把子目录当作技能，
     *    SKILL.md 走 raw 直链，形如 `https://raw.githubusercontent.com/<o>/<r>/<ref>/<path>/SKILL.md`；
     * 3. **jsDelivr 扁平文件表**（`data.jsdelivr.com/v1/packages/gh/<o>/<r>@<ref>?structure=flat`）：
     *    按 `<dir>/SKILL.md` 归组，SKILL.md 走 cdn.jsdelivr.net 直链（国内可达性好）。
     *
     * 这样"开源社区 / 镜像"是真的能列出东西的，而不是指向一个不存在的 index.json。
     */
    fun fetch(ctx: Context, source: Source): List<Entry> {
        val url = source.url
        val text = httpGet(url)
        if (text.isBlank()) throw IllegalStateException("源返回空内容（可能被墙或该地址不存在）")
        return when {
            url.contains("api.github.com/repos/") -> parseGitHubContents(url, text, source.id)
            url.contains("data.jsdelivr.com/") -> parseJsDelivr(url, text, source.id)
            else -> parseGenericIndex(text, source.id)
        }
    }

    private fun parseGenericIndex(text: String, sourceId: String): List<Entry> {
        val arr = runCatching {
            val o = JSONObject(text)
            o.optJSONArray("skills") ?: JSONArray()
        }.getOrElse { runCatching { JSONArray(text) }.getOrDefault(JSONArray()) }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { o.optString("name") }
            if (id.isBlank()) return@mapNotNull null
            Entry(
                id = id,
                name = o.optString("name", id),
                zhName = o.optString("zhName", ZH_NAMES[id].orEmpty()),
                desc = o.optString("desc", o.optString("description", "")),
                skillMdUrl = o.optString("skillMdUrl", o.optString("url", "")),
                zipUrl = o.optString("zipUrl", ""),
                sourceId = sourceId,
            )
        }
    }

    /** GitHub contents API → 子目录即技能。 */
    private fun parseGitHubContents(url: String, text: String, sourceId: String): List<Entry> {
        // 从 URL 反推 raw 前缀：/repos/{owner}/{repo}/contents/{path}?ref=x
        val m = Regex("/repos/([^/]+)/([^/]+)/contents/?(.*)$").find(url.substringBefore('?'))
            ?: return emptyList()
        val owner = m.groupValues[1]
        val repo = m.groupValues[2]
        val path = m.groupValues[3].trim('/')
        val ref = Regex("[?&]ref=([^&]+)").find(url)?.groupValues?.get(1)
            ?: "main"
        val rawBase = "https://raw.githubusercontent.com/$owner/$repo/$ref" +
            (if (path.isEmpty()) "" else "/$path")
        val arr = runCatching { JSONArray(text) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("type") != "dir") return@mapNotNull null
            val name = o.optString("name")
            if (name.isBlank() || name.startsWith(".")) return@mapNotNull null
            Entry(
                id = name,
                name = name,
                zhName = ZH_NAMES[name].orEmpty(),
                desc = "GitHub · $owner/$repo",
                skillMdUrl = "$rawBase/$name/SKILL.md",
                sourceId = sourceId,
            )
        }
    }

    /** jsDelivr 扁平文件表 → 按 `<dir>/SKILL.md` 归组。 */
    private fun parseJsDelivr(url: String, text: String, sourceId: String): List<Entry> {
        val m = Regex("/packages/gh/([^/@]+)/([^@]+)@([^?]+)").find(url)
            ?: return emptyList()
        val owner = m.groupValues[1]
        val repo = m.groupValues[2]
        val ref = m.groupValues[3]
        val files = runCatching { JSONObject(text).optJSONArray("files") }.getOrNull() ?: return emptyList()
        val out = LinkedHashMap<String, Entry>()
        for (i in 0 until files.length()) {
            val n = files.optJSONObject(i)?.optString("name").orEmpty()
            if (!n.endsWith("/SKILL.md")) continue
            val dir = n.removeSuffix("/SKILL.md").trim('/')
            if (dir.isBlank()) continue
            val id = dir.substringAfterLast('/')
            if (out.containsKey(id)) continue
            out[id] = Entry(
                id = id,
                name = id,
                zhName = ZH_NAMES[id].orEmpty(),
                desc = "镜像 · $owner/$repo",
                skillMdUrl = "https://cdn.jsdelivr.net/gh/$owner/$repo@$ref/$dir/SKILL.md",
                sourceId = sourceId,
            )
        }
        return out.values.toList()
    }

    /**
     * 给索引条目补「这是什么」：从各自 SKILL.md 的 YAML frontmatter 现取 name/description。
     *
     * 用户原话：「没有下载的 Skills 只有名字根本不知道是什么 Skills」。
     * 索引本身（GitHub 目录 / jsDelivr 文件表）只给 slug，简介只能进 SKILL.md 里拿。
     * 并发拉前 [limit] 条，失败就保留原样，不因个别失败整段失败。
     */
    fun enrich(ctx: Context, entries: List<Entry>, limit: Int = 40): List<Entry> {
        val targets = entries.take(limit).filter {
            it.desc.startsWith("GitHub ·") || it.desc.startsWith("镜像 ·") || it.desc.isBlank()
        }
        if (targets.isEmpty()) return entries
        val filled = java.util.concurrent.ConcurrentHashMap<String, String>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        try {
            targets.forEach { e ->
                val url = e.skillMdUrl
                if (url.isBlank()) return@forEach
                pool.execute {
                    runCatching {
                        val head = httpGet(url).take(4000)
                        frontmatterDescription(head)?.let { filled[e.id] = it }
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(25, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: Exception) {
            runCatching { pool.shutdownNow() }
        }
        return entries.map { e ->
            val d = filled[e.id] ?: return@map e
            e.copy(desc = d)
        }
    }

    /** 解析 SKILL.md frontmatter 的 description（没有就取第一段正文，最多 120 字）。 */
    private fun frontmatterDescription(md: String): String? {
        val text = md.replace("\r\n", "\n")
        if (text.startsWith("---")) {
            val end = text.indexOf("\n---", 3)
            if (end > 0) {
                val fm = text.substring(3, end)
                Regex("(?m)^description\\s*:\\s*(.+)$").find(fm)?.let { m ->
                    val v = m.groupValues[1].trim().trim('"').trim('\'')
                    if (v.isNotBlank()) return v.take(120)
                }
                Regex("(?m)^name\\s*:\\s*(.+)$").find(fm)?.let { m ->
                    val v = m.groupValues[1].trim()
                    if (v.isNotBlank()) return v.take(60)
                }
            }
        }
        return text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("---") && it.length > 6 }
            ?.take(120)
    }

    /** 安装市场条目：下载 SKILL.md 或 ZIP，交给 SkillManager 原样导入。返回 skill id。 */
    fun install(ctx: Context, entry: Entry): String {
        if (entry.zipUrl.isNotBlank()) {
            val bytes = httpBytes(entry.zipUrl)
            return SkillManager.importSkillZip(ctx, bytes, entry.id)
        }
        if (entry.skillMdUrl.isNotBlank()) {
            val md = httpGet(entry.skillMdUrl)
            return SkillManager.importSkillMd(ctx, md, entry.id)
        }
        throw IllegalArgumentException("该条目没有可用的下载地址")
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("User-Agent", "${SeltranUa.value} SkillMarket")
            instanceFollowRedirects = true
        }

    private fun httpGet(url: String): String = open(url).let { c ->
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    private fun httpBytes(url: String): ByteArray = open(url).let { c ->
        (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.use { it.readBytes() } ?: throw IllegalStateException("下载失败：$url")
    }
}
