package com.seltran.data.skills

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Skills 体系（忠实移植自 开源上游 的 SeltranSkill.kt，包名改为 com.seltran）。
 *
 * 用户自定义「技能 / SKILL」数据模型。
 * 与插件运行时、系统级能力模块互相独立：
 * - 技能更轻量：本质是一段「工作指令 + 简介」。
 * - 不做 UI 渲染、不跑 JS、不需要权限；技能生效路径：
 *   1. 用户在对话框选中 → 全文随那一条消息发给 AI（attachedBlock）；
 *   2. AI 从目录里发现相关技能 → 调 `skill` 工具 → 全文作为 tool result 进当轮。
 */
data class SeltranSkill(
    val id: String,
    val name: String,
    val description: String = "",
    /** 技能中文简介（优先于 description 在技能选择界面展示）。 */
    val descriptionZh: String = "",
    /** 技能指令正文：注入系统提示词，作为 AI 的额外行为约束 / 能力说明。 */
    val prompt: String = "",
    /**
     * 是否留在技能库列表里（归档位），**不再决定 AI 能不能用**。
     * 技能的生效路径只有：用户选中随消息发送 / AI 调 skill 工具加载。此字段仅保留给导入/导出兼容。
     */
    val enabled: Boolean = true,
    /** 触发关键词（可选，仅作说明/自动匹配用）。 */
    val trigger: String = "",
    val updatedAt: Long = 0L,
    /** function calling 参数 Schema（JSON-Schema 字符串），AI 调用此技能工具时按此填参。 */
    val parametersJson: String = DEFAULT_SKILL_PARAMS,
    /** 是否注册为可被 AI tool_calls 调用的函数（false=仅注入目录，不可被调用）。 */
    val callable: Boolean = true,
    /** 是否常驻目录（true=默认进目录；false=仅在触发词命中时按需注入）。 */
    val alwaysOn: Boolean = true,
    /** 套件分组 id（空串 = 未分组/通用）。技能页按套件折叠展示。 */
    val suite: String = "",
    /** 依赖声明：依赖的技能 id 或名称（逗号分隔写在 SKILL.md front-matter `dependsOn:`）。 */
    val dependsOn: List<String> = emptyList(),
    /** 执行这门技能需要的宿主工具名（front-matter `requires-tools:` / `requiresTools:`）。 */
    val requiresTools: List<String> = emptyList(),
    /** 能力关键词（front-matter `abilityWords:`，市场按分工匹配用）。 */
    val abilityWords: String = "",
    /**
     * 来源校验状态（历史字段，仅用于展示来源徽标）："unknown" / "verified" / "failed" / "unsigned"。
     */
    val signState: String = "unknown",
    /** 技能归属的灵魂卡 id。空 = 全局共享。 */
    val personaId: String = "",
) {
    /** 导出为应用内 JSON 格式（与 parseSkillJson 互为反向，可被本 App 重新导入）。 */
    fun toExportJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("description", description)
        if (descriptionZh.isNotBlank()) put("description_zh", descriptionZh)
        put("prompt", prompt); put("enabled", enabled); put("trigger", trigger)
        put("updatedAt", updatedAt); put("parametersJson", parametersJson)
        put("callable", callable); put("alwaysOn", alwaysOn)
        if (suite.isNotBlank()) put("suite", suite)
        if (dependsOn.isNotEmpty()) put("dependsOn", JSONArray(dependsOn))
        if (requiresTools.isNotEmpty()) put("requiresTools", JSONArray(requiresTools))
        if (abilityWords.isNotBlank()) put("abilityWords", abilityWords)
        if (signState != "unknown") put("signState", signState)
        if (personaId.isNotBlank()) put("personaId", personaId)
    }

    /** 导出为开放标准 SKILL.md 文本（与 anthropics/skills 等生态兼容）。 */
    fun toSkillMd(): String = buildString {
        appendLine("---")
        appendLine("name: $name")
        if (description.isNotBlank()) appendLine("description: $description")
        if (descriptionZh.isNotBlank()) appendLine("description_zh: $descriptionZh")
        if (trigger.isNotBlank()) appendLine("trigger: $trigger")
        if (abilityWords.isNotBlank()) appendLine("abilityWords: $abilityWords")
        if (dependsOn.isNotEmpty()) appendLine("dependsOn: ${dependsOn.joinToString(",")}")
        if (requiresTools.isNotEmpty()) appendLine("requires-tools: ${requiresTools.joinToString(",")}")
        appendLine("---")
        appendLine()
        appendLine(prompt)
    }

    /** 本技能作为 function-calling 工具时的合法名称（永远满足 ^[a-zA-Z0-9_-]+$）。 */
    fun toolName(): String = SeltranSkill.toolNameOf(name)

    fun toToolSpecJson(): JSONObject = JSONObject().apply {
        put("name", toolName())
        put("description", description.ifBlank { "用户技能：$name" })
        put("parameters", runCatching { JSONObject(parametersJson) }.getOrDefault(JSONObject(DEFAULT_SKILL_PARAMS)))
    }

    companion object {
        private const val SKILL_PREFIX = "skill__"

        /**
         * 把任意技能名净化成合法的 function-calling 工具名片段。
         *
         * 关键语义（来自 开源上游 对 issue #10 的修复）：不能「把非法字符替换成 -」就完事 ——
         * 全中文技能名会全部坍缩成同一个 `skill`，被去重到只剩一个且没有任何日志。
         * 一旦净化过程发生信息丢失，就追加**原名哈希尾缀**把唯一性找回来；
         * 同时把总长压进 [MAX_TOOL_NAME_LEN] 字符内（OpenAI function name 上限 64）。
         *
         * 性质（反向查找依赖前两条，请勿破坏）：
         * - **确定性**：同一技能名永远得到同一工具名；
         * - **幂等**：对已是合法名的输入返回自身。
         */
        fun sanitizeToolName(raw: String): String {
            val base = raw.removePrefix(SKILL_PREFIX)
            val maxLen = MAX_TOOL_NAME_LEN - SKILL_PREFIX.length
            val cleaned = base.map { c ->
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-') c else '-'
            }.joinToString("").replace(Regex("-+"), "-").trim('-')
            val shortHash = sha1hex(raw).take(8)
            return when {
                cleaned.isEmpty() -> "skill-$shortHash"
                cleaned != base || cleaned.length > maxLen ->
                    cleaned.take((maxLen - 9).coerceAtLeast(1)).trim('-') + "-$shortHash"
                else -> cleaned
            }
        }

        /** 由技能名生成与工具一一对应的合法工具名（带 skill__ 前缀）。 */
        fun toolNameOf(raw: String): String = SKILL_PREFIX + sanitizeToolName(raw)

        /** 工具规格 JSON → 技能（"技能转换"的反向：工具 → 技能）。 */
        fun fromToolSpec(json: String): SeltranSkill? {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            var name = o.optString("name", "").trim()
            if (name.isEmpty()) return null
            name = name.removePrefix("skill__")
            if (name.isEmpty()) return null
            val paramsObj = o.optJSONObject("parameters")
            val parametersJson = if (paramsObj != null) paramsObj.toString() else o.optString("parametersJson", DEFAULT_SKILL_PARAMS)
            return SeltranSkill(
                id = UUID.randomUUID().toString(),
                name = name,
                description = o.optString("description", "").trim(),
                prompt = o.optString("prompt", "").trim(),
                enabled = o.optBoolean("enabled", true),
                trigger = o.optString("trigger", "").trim(),
                parametersJson = parametersJson.ifBlank { DEFAULT_SKILL_PARAMS },
                callable = o.optBoolean("callable", true),
                alwaysOn = o.optBoolean("alwaysOn", true),
                suite = o.optString("suite", "").trim(),
                signState = o.optString("signState", "unknown").trim(),
                personaId = o.optString("personaId", "").trim(),
                updatedAt = System.currentTimeMillis(),
            )
        }

        fun sha1hex(s: String): String {
            val d = java.security.MessageDigest.getInstance("SHA-1")
            val bytes = d.digest(s.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** OpenAI function name 上限（skill__ 前缀长度参与总长预算）。 */
        const val MAX_TOOL_NAME_LEN = 64
    }
}

/** 技能默认参数 Schema（function calling 用）：技能作为可被调用工具时，模型传入的入参。 */
const val DEFAULT_SKILL_PARAMS =
    """{"type":"object","properties":{"input":{"type":"string","description":"用户希望按此技能处理的输入内容"}}}"""

/**
 * 套件（Suite）元数据：技能按业务域归并成「套件」，技能页按套件折叠展示。
 * 不在 [LABELS] 里的套件回退为 id 本身；空串 "" 表示「未分组/通用」，始终排最后。
 */
object SeltranSkillSuites {
    val ORDER: List<String> = listOf(
        "seltran", "design-studio", "cloudflare", "douyin-tiktok", "edgeone", "github", "deploy",
        "frontend-design", "humanizer", "search", "weather", "music",
        "ai-news", "document", "ppt-mindmap", "agent", "memory",
        "code", "self", "wxa", "ima", "qq-bot", "contract", "docker", "patent",
        "general",
    )
    val LABELS: Map<String, String> = mapOf(
        "seltran" to "Seltran 内置规程",
        "design-studio" to "设计 / 美术套件",
        "cloudflare" to "Cloudflare 套件",
        "douyin-tiktok" to "抖音 / TikTok 套件",
        "edgeone" to "EdgeOne 套件",
        "github" to "GitHub 套件",
        "deploy" to "部署 / 托管套件",
        "frontend-design" to "前端 / 设计套件",
        "humanizer" to "去 AI 味 / 润色套件",
        "search" to "搜索 / 资讯套件",
        "weather" to "天气套件",
        "music" to "音乐套件",
        "ai-news" to "AI 资讯套件",
        "document" to "公文 / 文档套件",
        "ppt-mindmap" to "PPT / 脑图套件",
        "agent" to "智能体 / 人格套件",
        "memory" to "记忆管理套件",
        "code" to "代码 / 工程套件",
        "self" to "数字分身套件",
        "wxa" to "小程序 AI 套件",
        "ima" to "IMA 知识库套件",
        "qq-bot" to "QQ 机器人套件",
        "contract" to "合同审查套件",
        "docker" to "Docker 套件",
        "patent" to "专利套件",
        "general" to "通用 / 未分组",
    )

    fun label(suite: String): String =
        if (suite.isBlank()) LABELS["general"] ?: "通用 / 未分组" else LABELS[suite] ?: suite

    /** 把技能列表按套件分组，返回 (套件id, 该套件技能列表) 的有序列表。 */
    fun group(list: List<SeltranSkill>): List<Pair<String, List<SeltranSkill>>> {
        val bySuite = list.groupBy { it.suite.ifBlank { "general" } }
        val ordered = ORDER.filter { it in bySuite }.map { it to bySuite.getValue(it) }
        val rest = bySuite.keys.filter { it !in ORDER }.sorted().map { it to bySuite.getValue(it) }
        return ordered + rest
    }
}



/** 技能持久化（SharedPreferences，JSON 数组）。 */
object SkillStore {
    private const val PREFS = "seltran_skills"
    private const val KEY = "skills"

    /** 一次性清理守卫：早期版本随包写入的上游方法论技能已经删过了。 */
    private const val KEY_BUILTIN_V1 = "builtin_seltran_skills_v1"

    /**
     * 已废弃的上游套件名（随包 14 条「集群方法论」技能）。
     * 老版本已把它们写进 prefs 并持久化，只换 assets 是删不掉的，播种前必须整批清掉。
     */
    private const val SUITE_LEGACY_UPSTREAM = "cluster-v2"

    /** 旧版文件式 SkillManager（filesDir/skills/）一次性迁移守卫。 */
    private const val KEY_LEGACY_MIGRATED = "legacy_fileskills_migrated_v1"

    /**
     * 按幂等 id 去重：保留首次出现，丢弃后续重复项。
     * 技能页 LazyColumn 用 skill.id 作 key，重复 key 直接抛 IllegalArgumentException 崩进程，
     * 所以对读出数据做兜底去重，让任何残留重复都无法抵达 UI。
     */
    private fun dedupeById(list: List<SeltranSkill>): List<SeltranSkill> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<SeltranSkill>()
        for (s in list) {
            if (s.id in seen) continue
            seen.add(s.id)
            out.add(s)
        }
        return out
    }

    private fun fromJson(o: JSONObject) = SeltranSkill(
        id = o.optString("id", UUID.randomUUID().toString()),
        name = o.optString("name", ""),
        description = o.optString("description", ""),
        descriptionZh = o.optString("description_zh", ""),
        prompt = o.optString("prompt", ""),
        enabled = o.optBoolean("enabled", true),
        trigger = o.optString("trigger", ""),
        updatedAt = o.optLong("updatedAt", 0L),
        parametersJson = o.optString("parametersJson", DEFAULT_SKILL_PARAMS),
        callable = o.optBoolean("callable", true),
        alwaysOn = o.optBoolean("alwaysOn", true),
        suite = o.optString("suite", ""),
        dependsOn = o.optJSONArray("dependsOn")?.let { a -> (0 until a.length()).mapNotNull { k -> a.optString(k, "").ifBlank { null } } } ?: emptyList(),
        requiresTools = o.optJSONArray("requiresTools")?.let { a -> (0 until a.length()).mapNotNull { k -> a.optString(k, "").ifBlank { null } } } ?: emptyList(),
        abilityWords = o.optString("abilityWords", ""),
        signState = o.optString("signState", "unknown").takeIf { it.isNotBlank() } ?: "unknown",
        personaId = o.optString("personaId", ""),
    )

    /**
     * 不再随包播种任何内置技能 —— 能力只有一个来源：**技能市场安装 / 本地导入**。
     *
     * 历史：早期版本随包塞了 14 条上游方法论技能（review / role-forge / skill-fetch /
     * strategy / ui-design …），那是上游产品专有的东西，还带「CAPABILITY 阶段补救动作」这类
     * 只对上游成立的说法。它们被写进 prefs 后会一直留在「已安装」里，所以这里做一次性清理：
     * 把 suite 命中上游套件的条目删掉，之后不再新增。
     *
     * 换包名/升级都不会把用户从市场装的技能清掉（它们的 suite 不是上游套件名）。
     */
    fun purgeLegacyBuiltinSkills(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BUILTIN_V1, false)) return
        prefs.edit().putBoolean(KEY_BUILTIN_V1, true).apply()
        runCatching {
            val before = loadRaw(context)
            val after = before.filterNot { it.suite == SUITE_LEGACY_UPSTREAM }
            if (after.size != before.size) save(context, after)
        }
    }

    /** 一次性迁移：把旧版文件式 SkillManager（filesDir/skills 下各技能目录的 SKILL.md）导入新技能库。 */
    fun migrateLegacyFileSkills(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_LEGACY_MIGRATED, false)) return
        prefs.edit().putBoolean(KEY_LEGACY_MIGRATED, true).apply()
        runCatching {
            val legacy = com.seltran.data.SkillManager.list(context)
            if (legacy.isEmpty()) return@runCatching
            val list = loadRaw(context).toMutableList()
            var added = 0
            for (s in legacy) {
                if (s.body.isBlank()) continue
                val id = "legacy_" + SeltranSkill.sha1hex(s.id)
                if (list.any { it.id == id || it.name == s.name }) continue
                list.add(
                    SeltranSkill(
                        id = id,
                        name = s.name,
                        description = s.desc,
                        prompt = s.body,
                        enabled = s.enabled,
                        suite = "general",
                        signState = "unknown",
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                added++
            }
            if (added > 0) save(context, list)
        }
    }

    /** 旧版文件式技能是否已迁移进新库（迁移后系统提示词不再走旧 promptInjection，避免正文重复注入）。 */
    fun legacyMigrated(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LEGACY_MIGRATED, false)

    /** 仅读存储、不触发播种/迁移。 */
    private fun loadRaw(context: Context): List<SeltranSkill> {
        val out = mutableListOf<SeltranSkill>()
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(fromJson(o))
            }
        }
        return dedupeById(out).sortedBy { it.name }
    }

    fun load(context: Context): List<SeltranSkill> {
        purgeLegacyBuiltinSkills(context)
        migrateLegacyFileSkills(context)
        return loadRaw(context)
    }

    /** 文件式技能（`filesDir/skills/<dir>/SKILL.md`）在统一列表里的 id 前缀，避免与 prefs id 撞键。 */
    const val FS_PREFIX = "fs_"

    /**
     * 统一技能列表 = SharedPreferences 库 + 文件式库。
     *
     * 🔴 「功能选择器里看不到已经下载的技能」的真因就在这里：
     *    设置 › Skills 那一页是 [com.seltran.ui.screens.SkillSheet]，它整套走的是
     *    [com.seltran.data.SkillManager]（**filesDir/skills 文件存储**）+ 文件式市场；
     *    而功能选择器读的是 [load]（**SharedPreferences**）。两套存储互不相通 ——
     *    用户在设置里下载/导入多少个技能，选择器永远读到空列表。
     *    一次性迁移 [migrateLegacyFileSkills] 救不了：它带 flag，
     *    早前版本已经把 flag 置 true，之后新下载的技能再也不会被迁移。
     *
     *    所以这里不迁移、直接双读合并：同名以 prefs 为准（市场装的描述更完整）。
     */
    fun loadAll(context: Context): List<SeltranSkill> {
        val prefs = load(context)
        val files = runCatching {
            com.seltran.data.SkillManager.list(context).mapNotNull { s ->
                if (s.body.isBlank()) return@mapNotNull null
                SeltranSkill(
                    id = FS_PREFIX + s.id,
                    name = s.name,
                    description = s.desc,
                    prompt = s.body,
                    enabled = s.enabled,
                    suite = "local",
                )
            }
        }.getOrDefault(emptyList())
        val prefsNames = prefs.map { it.name }.toHashSet()
        return dedupeById(prefs + files.filter { it.name !in prefsNames }).sortedBy { it.name }
    }

    /**
     * 从 GitHub 导入技能：仓库链接或 /tree/<分支>/<路径>。
     * 下载 zipball → 内存解压 → 扫描所有 SKILL.md（subPath 过滤）→ parseSkillMd 逐个入库。
     * 同名技能已存在则覆盖更新（保留原 id 与 enabled），否则新增。
     * 返回 Pair(新增数, 更新数)；网络/解析异常向上抛由 UI Toast。
     */
    fun importFromGitHub(context: Context, url: String, personaId: String): Pair<Int, Int> {
        val m = Regex("^https?://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)(?:/tree/([^/]+)((?:/[^/]+)*))?$")
            .find(url.trim()) ?: throw IllegalArgumentException("无法识别的 GitHub 链接：支持仓库链接或 /tree/<分支>/<路径>")
        val owner = m.groupValues[1]
        val repo = m.groupValues[2].removeSuffix(".git")
        val ref = m.groupValues[3].ifBlank { "main" }
        val subPath = m.groupValues[4].trimStart('/').trimEnd('/')

        val zipUrl = "https://codeload.github.com/$owner/$repo/zip/refs/heads/$ref"
        val conn = (java.net.URL(zipUrl).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            instanceFollowRedirects = true
        }
        val bytes = if (conn.responseCode in 200..299) {
            conn.inputStream.use { it.readBytes() }
        } else {
            // main 不存在时试 master（老仓库）
            val fallback = "https://codeload.github.com/$owner/$repo/zip/refs/heads/master"
            val c2 = (java.net.URL(fallback).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
            }
            if (c2.responseCode !in 200..299) throw java.io.IOException("GitHub 下载失败 HTTP ${conn.responseCode}")
            c2.inputStream.use { it.readBytes() }
        }

        return importZipBytes(context, bytes, personaId, subPath, requireSkill = true)
    }

    /**
     * 技能包/ZIP 导入核心：扫描压缩包内全部 SKILL.md 逐个入库（同名覆盖）。
     * @return Pair(新增技能数, 更新技能数)
     */
    fun importZipBytes(context: Context, bytes: ByteArray, personaId: String, subPath: String = "", requireSkill: Boolean = false): Pair<Int, Int> {
        val entries = LinkedHashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                if (!e.isDirectory) entries[e.name] = zin.readBytes()
                zin.closeEntry()
            }
        }
        val rootPrefix = entries.keys.map { it.substringBefore('/') }.minByOrNull { it.length } ?: ""
        val skillMdPaths = entries.keys.filter {
            (it.endsWith("/SKILL.md") || it == "SKILL.md")
        }.filter { p ->
            val rel = p.removePrefix("$rootPrefix/").removeSuffix("SKILL.md").trimEnd('/')
            subPath.isBlank() || rel == subPath || rel.startsWith("$subPath/")
        }
        if (skillMdPaths.isEmpty() && requireSkill) throw java.io.IOException("压缩包内没找到 SKILL.md（分支/路径不对？）")
        val existing = load(context).toMutableList()
        var added = 0
        var updated = 0
        for (p in skillMdPaths) {
            val md = String(entries[p] ?: continue, Charsets.UTF_8)
            val parsed = parseSkillMd(md).firstOrNull() ?: continue
            val idx = existing.indexOfFirst { it.name == parsed.name }
            if (idx >= 0) {
                existing[idx] = parsed.copy(id = existing[idx].id, enabled = existing[idx].enabled)
                updated++
            } else {
                existing.add(parsed.copy(personaId = personaId))
                added++
            }
        }
        if (added + updated > 0) save(context, existing)
        return added to updated
    }

    /** 从本地 ZIP/.skill 包导入（文件选择器路径）。 */
    fun importSkillPackage(context: Context, bytes: ByteArray, personaId: String): Pair<Int, Int> =
        importZipBytes(context, bytes, personaId, "", requireSkill = false)

    fun save(context: Context, list: List<SeltranSkill>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { s ->
                arr.put(JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("description", s.description)
                    if (s.descriptionZh.isNotBlank()) put("description_zh", s.descriptionZh)
                    put("prompt", s.prompt)
                    put("enabled", s.enabled)
                    put("trigger", s.trigger)
                    put("updatedAt", s.updatedAt)
                    put("parametersJson", s.parametersJson)
                    put("callable", s.callable)
                    put("alwaysOn", s.alwaysOn)
                    if (s.suite.isNotBlank()) put("suite", s.suite)
                    if (s.dependsOn.isNotEmpty()) put("dependsOn", JSONArray(s.dependsOn))
                    if (s.requiresTools.isNotEmpty()) put("requiresTools", JSONArray(s.requiresTools))
                    if (s.abilityWords.isNotBlank()) put("abilityWords", s.abilityWords)
                    if (s.signState != "unknown") put("signState", s.signState)
                    if (s.personaId.isNotBlank()) put("personaId", s.personaId)
                })
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, arr.toString()).apply()
        }
    }

    fun addOrUpdate(context: Context, skill: SeltranSkill) {
        val list = load(context).toMutableList()
        val idx = list.indexOfFirst { it.id == skill.id }
        if (idx >= 0) list[idx] = skill else list.add(skill)
        save(context, list)
    }

    fun remove(context: Context, id: String) {
        save(context, load(context).filter { it.id != id })
    }

    /** 库内可用技能（含指令正文）。 */
    fun enabledList(context: Context): List<SeltranSkill> =
        load(context).filter { it.enabled && it.prompt.isNotBlank() }

    /** 注册为 function-calling 工具的技能（与「随消息发送」是两条独立通道）。 */
    fun callableList(context: Context): List<SeltranSkill> =
        load(context).filter { it.enabled && it.callable && it.prompt.isNotBlank() }

    /** 按灵魂卡隔离过滤：只保留全局技能或归属该 personaId 的技能。 */
    fun scopedTo(list: List<SeltranSkill>, personaId: String): List<SeltranSkill> =
        list.filter { it.personaId.isBlank() || it.personaId == personaId }

    /** 当前灵魂卡可见的库内技能（拼元数据目录用）。personaId 为空=仅全局技能。 */
    fun enabledListFor(context: Context, personaId: String): List<SeltranSkill> =
        scopedTo(enabledList(context), personaId)

    /**
     * Skills Catalog：只注入元数据，每条一行、最多 64 条、描述超 240 字符截断。
     * 技能全文有两条下发路径，都不依赖「开关」：
     *  1. 用户在对话框选中 → attachedBlock 生成全文，作为隐藏 user 消息随那条消息发送（优先）；
     *  2. AI 自行在目录里发现相关技能 → 调 skill 工具 → 全文作为 tool result 进当轮。
     */
    fun skillsCatalog(context: Context, personaId: String): String {
        val skills = enabledListFor(context, personaId)
            .filter { it.name.isNotBlank() || it.description.isNotBlank() }
            .take(64)
        if (skills.isEmpty()) return ""
        val header = "## Skills Catalog\n" +
            "Only skill metadata is listed here. When a skill is relevant, call tool `skill` with `name` set to its id " +
            "to load its full instructions before solving the task.（技能目录：按需调 `skill` 工具加载全文，不要凭目录臆测内容）\n" +
            "If the user explicitly attached skills to their message, those full instructions are sent with that message " +
            "and take priority over this catalog.（用户为某条消息选中的技能会随该消息下发全文，优先级高于本目录）"
        val lines = skills.map { s ->
            val id = s.id.ifBlank { s.name }
            val name = s.name.ifBlank { id }
            val desc = s.description.ifBlank { "（no description）" }
                .let { if (it.length > 240) it.take(240) + "..." else it }
            "- [id=$id] $name: $desc"
        }.sorted()
        val overflow = enabledListFor(context, personaId).size - skills.size
        val more = if (overflow > 0)
            "\n$overflow more skills are available but not listed here. If none of the listed skills fits, " +
                "ask the user to pick the exact skill from the Skills screen — its full instructions " +
                "can then be loaded with the `skill` tool.（让用户到「设置 → Skills」里确认技能存在，再用 skill 工具加载）"
        else ""
        return header + "\n" + lines.joinToString("\n") + more
    }

    /** skill 工具执行：按 id 或名称在技能库中匹配，找不到返回提示。 */
    fun findForTool(context: Context, idOrName: String, personaId: String): SeltranSkill? {
        val key = idOrName.trim()
        if (key.isEmpty()) return null
        val enabled = enabledListFor(context, personaId)
        return enabled.firstOrNull { it.id.equals(key, ignoreCase = true) }
            ?: enabled.firstOrNull { it.name.equals(key, ignoreCase = true) }
            ?: enabled.firstOrNull { it.name.contains(key, ignoreCase = true) }
    }

    /** 按轮加载块：`skill` 工具的 tool result —— 全文 + 补充说明。 */
    fun loadedBlock(skill: SeltranSkill): String =
        buildString {
            append("## Skill loaded for this turn: ").append(skill.name).append('\n')
            append(skill.prompt)
            if (skill.trigger.isNotBlank()) {
                append("\n\nTrigger words（用户消息命中这些词时也应优先使用本技能）: ").append(skill.trigger)
            }
        }

    /** 隐藏消息固定前缀：发送链路靠它清掉上一轮的附加技能块。 */
    const val ATTACHED_MARKER = "[用户为本条消息附加了技能]"

    /** 按 id 取回用户为本次消息选中的技能（去重）。用户显式选中就是最高优先级。 */
    fun byIds(context: Context, ids: List<String>, personaId: String = ""): List<SeltranSkill> {
        if (ids.isEmpty()) return emptyList()
        val want = ids.toSet()
        // 必须走 loadAll：选中项可能来自文件式库（fs_ 前缀），用 load() 会解析不到、
        // attachedBlock 拼出空串，用户勾了技能却等于没勾。
        return scopedTo(loadAll(context).filter { it.id in want && it.prompt.isNotBlank() }, personaId)
    }

    /** 「选择 → 发给 AI → AI 使用」这条链路的载荷：技能全文（隐藏 user 消息）。 */
    fun attachedBlock(skills: List<SeltranSkill>): String {
        val list = skills.filter { it.prompt.isNotBlank() }
        if (list.isEmpty()) return ""
        return buildString {
            append(ATTACHED_MARKER).append('\n')
            append("用户为**紧随其后的这一条消息**明确选择了 ${list.size} 个技能。").append('\n')
            append("这些不是背景资料，而是你本轮必须执行的工作指令：\n")
            append("1. 直接按下面每个技能的步骤、约束与输出格式完成本条请求；不要只复述技能内容，也不要说「我没有加载该技能」。\n")
            append("2. 多个技能冲突时按列出顺序优先；与用户本条消息冲突时，以用户本条消息为准。\n")
            append("3. 这些技能只对这一条消息生效，之后的对话不要继续沿用。\n")
            append("4. 全文已经在下面给出，不要再调用 skill 工具重复加载它们。\n")
            list.forEachIndexed { i, s ->
                append('\n').append("### 技能 ").append(i + 1).append("：").append(s.name).append('\n')
                append(s.prompt.trim()).append('\n')
            }
            append('\n').append(ATTACHED_END_MARKER)
        }
    }

    /** 附加块的结尾定界串：剥离时必须靠它定位，不能在块内按首个空行切（块内本身就有空行）。 */
    const val ATTACHED_END_MARKER = "（以上技能仅对本条消息生效；现在请处理用户的下一条消息。）"

    /**
     * 从一段文本里剥掉技能附加块，只留用户原文。
     *
     * 用于两处：
     * 1. 历史回放 —— 技能只对那一条消息生效，不能每轮重复注入；
     * 2. **界面显示** —— 早期版本把技能全文直接拼进了 user 消息并落库，
     *    对话框里会整篇显示出来（用户报的「选技能后内容直接发到对话框」）。
     *    老消息无法追溯，只能显示时剥掉。
     */
    fun stripAttached(text: String): String {
        if (!text.contains(ATTACHED_MARKER)) return text
        val end = text.indexOf(ATTACHED_END_MARKER)
        if (end < 0) {
            // 块被截断/老格式：退回按首个空行切，至少别把整块继续发给模型
            val i = text.indexOf("\n\n")
            return if (i > 0) text.substring(i + 2) else text
        }
        var p = end + ATTACHED_END_MARKER.length
        while (p < text.length && (text[p] == '\n' || text[p] == '\r' || text[p] == ' ')) p++
        return text.substring(p)
    }

    /** 按触发词匹配技能（用于 send 的按需预注入）。 */
    fun matchTriggerSkills(userText: String, context: Context): List<SeltranSkill> {
        val t = userText.lowercase()
        return load(context).filter { s ->
            s.trigger.split(",", "，").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                .any { t.contains(it) }
        }
    }

    /** 稳定 id：seltran_<sha1(name)[:12]>（导入外部技能包时用作去重键）。 */
    fun stableId(name: String): String = "seltran_" + SeltranSkill.sha1hex(name).take(12)

    /** 按名称精确查技能。 */
    fun byName(context: Context, name: String): SeltranSkill? =
        load(context).firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /**
     * 从开放标准 SKILL.md 文本解析技能（与 anthropics/skills、agentskills 等生态兼容）。
     * 返回 0~1 个技能（一段标准 SKILL.md 含一个技能）。解析失败返回空列表。
     */
    fun parseSkillMd(md: String): List<SeltranSkill> {
        val text = md.trim()
        if (text.isEmpty()) return emptyList()
        val fmMatch = Regex("^---\\s*\\n(.*?)\\n---\\s*\\n?", RegexOption.DOT_MATCHES_ALL).find(text)
        val (frontmatter, body) = if (fmMatch != null) {
            fmMatch.groupValues[1] to text.removeRange(fmMatch.range)
        } else {
            "" to text
        }
        val name = Regex("^name:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim()
            ?: Regex("^name:\\s*(.+)$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.trim()
            ?: return emptyList()
        val description = Regex("^description:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim() ?: ""
        val descriptionZh = Regex("^description_zh:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim() ?: ""
        val trigger = Regex("^trigger:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim()
            ?: name
        val dependsOn = Regex("^dependsOn:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim()
            ?.split(",", "，")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val requiresTools = (Regex("^requires-tools:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim()
            ?: Regex("^requiresTools:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim())
            ?.split(",", "，")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val abilityWords = Regex("^abilityWords:\\s*(.+)$", RegexOption.MULTILINE).find(frontmatter)?.groupValues?.get(1)?.trim() ?: ""
        val prompt = body.trim().ifBlank { return emptyList() }
        return listOf(
            SeltranSkill(
                id = UUID.randomUUID().toString(),
                name = name,
                description = description,
                descriptionZh = descriptionZh,
                trigger = trigger,
                prompt = prompt,
                enabled = true,
                updatedAt = System.currentTimeMillis(),
                callable = true,
                // 从开源导入的技能默认非常驻：不污染全局系统提示词
                alwaysOn = false,
                dependsOn = dependsOn,
                requiresTools = requiresTools,
                abilityWords = abilityWords,
            )
        )
    }
}
