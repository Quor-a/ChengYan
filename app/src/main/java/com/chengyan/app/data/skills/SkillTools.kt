package com.chengyan.app.data.skills

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * ★ Skills 的 AI 工具 ★（忠实移植自 Zorv AI 的 ClusterSkillMarketTools.kt，适配澄言无集群角色）
 *
 * 把技能库接进 AI 主通道的 5 个工具：
 * - [runSkill] `skill`：按 id/名称加载技能全文（目录 → 全文的按需通道）
 * - [runMarket] `skill_market`：浏览/搜索本地技能库，并列出开源社区源目录
 * - [runHubSearch] `skill_hub_search`：去开源社区（anthropics/skills 等）搜技能
 * - [runHubInstall] `skill_hub_install`：把开源社区的技能装进本地库
 * - [runImport] `skill_import`：把一份外部技能 Markdown 导入本地库（自定义技能沉淀）
 *
 * ⚠ 写工具时踩过的坑（别重犯，来自 Zorv 原注释）：
 *  - `return@runCatching` 写在 `runCatching{}.getOrElse{}` 里会**连 getOrElse 一起跳过** →
 *    早返回一律用 if/else，不靠 label。
 *  - 网络失败/限流一律返回明确中文原因，绝不返回空列表让人误判「开源社区没有」。
 */
object SkillTools {

    // ——————————————————————— 工具定义 ———————————————————————

    /** OpenAI function-calling 风格的工具定义（org.json → kotlinx JsonArray）。 */
    fun definitionsJson(): kotlinx.serialization.json.JsonArray =
        runCatching {
            val el = kotlinx.serialization.json.Json.parseToJsonElement(rawDefinitions().toString())
            el as kotlinx.serialization.json.JsonArray
        }.getOrDefault(kotlinx.serialization.json.buildJsonArray { })

    private fun rawDefinitions(): JSONArray {
        fun fn(name: String, desc: String, params: String): JSONObject = JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", desc)
                put("parameters", JSONObject(params))
            })
        }
        return JSONArray().apply {
            put(fn(
                "skill",
                "按 id 或名称加载一个技能的完整规程（全文）。技能目录（系统提示词里的 Skills Catalog）只有元数据；" +
                    "确定某条技能与本任务相关时，先调本工具加载全文，再按规程执行任务。找不到时返回可用技能列表。",
                """{"type":"object","properties":{"name":{"type":"string","description":"技能 id 或名称（见 Skills Catalog）"}},"required":["name"]}""",
            ))
            put(fn(
                "skill_market",
                "浏览本地可用的技能市场（内置技能库 + 已安装的开源技能）。可按关键词搜索" +
                    "（中文词如「联网」「设计」「写网页」比英文名更可能命中）。" +
                    "返回每个技能的 id、名称、说明、能力关键词、正文长度。" +
                    "本机没有的手艺：用 skill_hub_search 去开源社区找，用 skill_hub_install 装。",
                """{"type":"object","properties":{"query":{"type":"string","description":"搜索关键词，匹配技能名/说明/套件；留空则列出全部"},"limit":{"type":"integer","description":"最多返回条数，默认 40"}}}""",
            ))
            put(fn(
                "skill_hub_search",
                "在开源社区技能源（Anthropic 官方技能集 / Superpowers / Composio 等）里按关键词搜技能目录。" +
                    "返回每个技能的 sourceId 与目录名（dir），之后用 skill_hub_install(sourceId, dir) 安装。",
                """{"type":"object","properties":{"query":{"type":"string","description":"搜索关键词（匹配技能目录名）；留空则列出全部"},"sourceId":{"type":"string","description":"可选：只在指定源里搜（anthropics-skills / obra-superpowers / composio-awesome / composio-docs）"}}}""",
            ))
            put(fn(
                "skill_hub_install",
                "从开源社区技能源安装一个技能到本地技能库（按 sourceId + 目录名）。" +
                    "装完可用 skill 加载全文、skill_market 查到。重复安装同一技能是覆盖而非堆副本。",
                """{"type":"object","properties":{"sourceId":{"type":"string","description":"技能源 id（skill_hub_search 返回）"},"dir":{"type":"string","description":"技能目录名（skill_hub_search 返回）"}},"required":["sourceId","dir"]}""",
            ))
            put(fn(
                "skill_import",
                "把一份外部技能（Markdown，须含 front-matter：--- 换行 name: 技能名 换行 description: 说明 换行 ---）导入本地技能库。" +
                    "用于把开源技能、团队规范、用户自己的手艺沉淀成可复用技能。导入后用 skill 工具即可加载。",
                """{"type":"object","properties":{"markdown":{"type":"string","description":"技能 Markdown 正文，须含 front-matter 的 name"},"overwrite":{"type":"boolean","description":"同名技能是否覆盖，默认 false"}},"required":["markdown"]}""",
            ))
        }
    }

    // ——————————————————————— 执行 ———————————————————————

    fun execute(context: Context, name: String, arguments: String): String = when (name) {
        "skill" -> runSkill(context, arguments)
        "skill_market" -> runMarket(context, arguments)
        "skill_hub_search" -> runHubSearch(context, arguments)
        "skill_hub_install" -> runHubInstall(context, arguments)
        "skill_import" -> runImport(context, arguments)
        else -> err("未知技能工具：$name")
    }

    private fun runSkill(context: Context, arguments: String): String = try {
        val a = JSONObject(arguments.ifBlank { "{}" })
        val key = a.optString("name").trim()
        if (key.isEmpty()) {
            err("缺少 name 参数（技能 id 或名称）")
        } else {
            val hit = SkillStore.findForTool(context, key, "")
            if (hit == null) {
                val all = SkillStore.enabledList(context)
                err(
                    "技能库里没有「$key」。可用技能 ${all.size} 个：" +
                        all.take(30).joinToString("、") { it.name } +
                        if (all.size > 30) " …等。先用 skill_market 查全量。" else ""
                )
            } else {
                JSONObject().apply {
                    put("ok", true)
                    put("id", hit.id)
                    put("name", hit.name)
                    put("suite", hit.suite)
                    put("content", SkillStore.loadedBlock(hit))
                }.toString()
            }
        }
    } catch (e: Throwable) {
        err("加载技能失败：${e.message ?: e.javaClass.simpleName}")
    }

    private val SOURCES_JSON: List<String> by lazy {
        OpenSkillHub.SOURCES.map { src ->
            JSONObject().apply {
                put("id", src.id); put("label", src.label); put("slug", src.slug); put("note", src.note)
            }.toString()
        }
    }

    private fun runMarket(context: Context, arguments: String): String = try {
        val a = JSONObject(arguments.ifBlank { "{}" })
        val query = a.optString("query").trim()
        val limit = a.optInt("limit", 40).coerceIn(1, 200)
        val all = SkillStore.load(context)
        if (all.isEmpty()) {
            err("技能库为空：内置技能播种失败，请到「设置 → Skills」页确认")
        } else {
            var list = all
            if (query.isNotBlank()) {
                val q = query.lowercase()
                list = list.filter {
                    it.name.lowercase().contains(q) ||
                        it.description.lowercase().contains(q) ||
                        it.abilityWords.lowercase().contains(q) ||
                        it.suite.lowercase().contains(q)
                }
                if (list.isEmpty()) {
                    err(
                        "没有匹配「$query」的技能。技能库共 ${all.size} 个，" +
                            "换个关键词（含中文「联网」「设计」「写网页」这类更可能命中），" +
                            "或用 skill_hub_search 去开源社区找。"
                    )
                } else {
                    marketJson(context, all, list, limit)
                }
            } else {
                marketJson(context, all, list, limit)
            }
        }
    } catch (e: Throwable) {
        err("技能市场查询失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun marketJson(
        context: Context,
        all: List<ChengYanSkill>,
        list: List<ChengYanSkill>,
        limit: Int,
    ): String {
        val arr = JSONArray()
        list.sortedBy { it.name }.take(limit).forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("description", s.description.take(160))
                put("abilityWords", s.abilityWords)
                put("suite", s.suite)
                put("form", if (s.callable) "tool+prompt" else "prompt-only")
                put("promptChars", s.prompt.length)
                if (s.dependsOn.isNotEmpty()) put("dependsOn", JSONArray(s.dependsOn))
                if (s.requiresTools.isNotEmpty()) put("requiresTools", JSONArray(s.requiresTools))
            })
        }
        return JSONObject().apply {
            put("ok", true)
            put("total", all.size)
            put("matched", arr.length())
            put("skills", arr)
            // 本机之外还有开源社区。列源目录（不逐个下载正文，否则太慢耗配额）。
            put("openSources", JSONArray(SOURCES_JSON))
            put("openInstalledCount", OpenSkillHub.installedOpenSkills(context).size)
            put("hint", "本机没有的能力：用 skill_hub_search 去开源社区搜，skill_hub_install 下载安装；" +
                "或把技能 Markdown 用 skill_import 直接导入。")
        }.toString()
    }

    private fun runHubSearch(context: Context, arguments: String): String = try {
        val a = JSONObject(arguments.ifBlank { "{}" })
        val query = a.optString("query").trim()
        val sourceId = a.optString("sourceId").trim()
        val hits = runBlocking {
            if (sourceId.isNotBlank()) {
                val r = OpenSkillHub.listSource(context, sourceId)
                if (r.isSuccess) {
                    r.getOrDefault(emptyList()).filter {
                        query.isBlank() || it.dir.lowercase().contains(query.lowercase())
                    }
                } else {
                    emptyList()
                }
            } else {
                OpenSkillHub.searchAll(context, query)
            }
        }
        if (hits.isEmpty()) {
            err(
                "开源社区里没搜到「$query」。可能是：网络不通 / 被限流 / 关键词太生僻。" +
                    "先试 skill_market 看本机已有 ${SkillStore.load(context).size} 个技能，" +
                    "或换个更常见的英文关键词（如 pdf / docx / design / testing）。"
            )
        } else {
            val arr = JSONArray()
            hits.take(60).forEach { h ->
                arr.put(JSONObject().apply {
                    put("sourceId", h.sourceId)
                    put("dir", h.dir)
                    put("installed", OpenSkillHub.isInstalled(context, h))
                })
            }
            JSONObject().apply {
                put("ok", true)
                put("matched", arr.length())
                put("skills", arr)
                put("hint", "用 skill_hub_install(sourceId, dir) 安装；installed=true 表示本机已装过。")
            }.toString()
        }
    } catch (e: Throwable) {
        err("开源技能搜索失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun runHubInstall(context: Context, arguments: String): String = try {
        val a = JSONObject(arguments.ifBlank { "{}" })
        val sourceId = a.optString("sourceId").trim()
        val dir = a.optString("dir").trim()
        if (sourceId.isBlank() || dir.isBlank()) {
            err("缺少 sourceId 或 dir（先用 skill_hub_search 查）")
        } else {
            val r = runBlocking { OpenSkillHub.install(context, sourceId, dir) }
            r.fold({ (sk, existed) ->
                JSONObject().apply {
                    put("ok", true)
                    put("id", sk.id)
                    put("name", sk.name)
                    put("promptChars", sk.prompt.length)
                    put("overwritten", existed)
                    put("message", "技能「${sk.name}」已装进本地技能库（覆盖=$existed）。用 skill 工具即可加载全文。")
                }.toString()
            }, { e ->
                err("安装失败：${e.message ?: e.javaClass.simpleName}")
            })
        }
    } catch (e: Throwable) {
        err("安装技能失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun runImport(context: Context, arguments: String): String = try {
        val a = JSONObject(arguments.ifBlank { "{}" })
        val md = a.optString("markdown").trim()
        if (md.isBlank()) {
            err("缺少 markdown")
        } else {
            val overwrite = a.optBoolean("overwrite", false)
            val fmText = Regex("^---\\s*\\n(.*?)\\n---", RegexOption.DOT_MATCHES_ALL)
                .find(md)?.groupValues?.get(1).orEmpty()
            val name = Regex("^name:\\s*(.+)$", RegexOption.MULTILINE)
                .find(fmText)?.groupValues?.get(1)?.trim().orEmpty()
            if (name.isBlank()) {
                err("无法解析这份技能：正文必须以 front-matter 开头，格式为 ---\\nname: 技能名\\ndescription: 一句话说明\\n---\\n然后是技能正文。")
            } else {
                val clash = SkillStore.byName(context, name)
                if (clash != null && !overwrite) {
                    err("技能「$name」已存在（id=${clash.id}）。要覆盖请加 overwrite=true，或改个名字。")
                } else {
                    val parsed = SkillStore.parseSkillMd(md).firstOrNull()
                    if (parsed == null) {
                        err("SKILL.md 解析不出正文")
                    } else {
                        val id = if (clash != null && overwrite) clash.id else SkillStore.stableId(name)
                        val skill = parsed.copy(id = id, updatedAt = System.currentTimeMillis())
                        SkillStore.addOrUpdate(context, skill)
                        JSONObject().apply {
                            put("ok", true)
                            put("id", skill.id)
                            put("name", skill.name)
                            put("promptChars", skill.prompt.length)
                            put("message", "技能「${skill.name}」已导入本地技能库，之后用 skill 工具加载全文即可。")
                        }.toString()
                    }
                }
            }
        }
    } catch (e: Throwable) {
        err("导入技能失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun err(msg: String): String =
        JSONObject().put("ok", false).put("error", msg).toString()
}
