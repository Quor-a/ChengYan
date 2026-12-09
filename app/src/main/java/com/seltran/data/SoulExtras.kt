package com.seltran.data

/*
 * 灵魂注入的配套能力 —— 语义移植自 开源上游 SeltranSoulUi / SeltranMemoryRepository / 全局标签池：
 *   · 记忆库：每张灵魂卡的长期记忆条目（标题/内容/标签），注入为该角色的系统提示词补充
 *   · 全局标签池：灵魂卡可从池中选标签；标签池可增删改
 * 存储走 DataStore；实现为Seltran原创。
 */

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull

private val Context.memoryStore by preferencesDataStore(name = "seltran_memories")
private val Context.tagStore by preferencesDataStore(name = "seltran_tags")
private val memJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
private val MEM_KEY = stringPreferencesKey("entries")
private val TAGS_KEY = stringPreferencesKey("tags")

@Serializable
data class SoulMemory(
    val id: String,
    val personaId: String = "",
    val title: String = "",
    val content: String = "",
    val group: String = "",
    val tags: List<String> = emptyList(),
    val updatedAt: Long = 0,
)

/**
 * 记忆能力说明（对照旧版灵魂提示词里的「## 记忆能力」段）。
 *
 * 光把记忆列给模型看是不够的：它不知道自己**能写**。不写这一句，
 * 它每次都会说「我记下来了」其实什么都没存 —— 记忆库永远是空的。
 */
const val MEMORY_CAPABILITY_HINT: String =
    "【记忆能力】你可以用 memory 工具（action=save）主动把值得长期记住的信息存进记忆库：" +
        "用户的偏好、习惯、称呼、双方的约定、踩过的坑。不需要用户明确要求；" +
        "只存以后还用得上的事实，不要存流水账和一次性的任务细节。" +
        "scope 决定存哪一层：persona=当前人格卡私有（默认，别的卡看不到）；" +
        "conversation=只在这个对话框可见；shared=所有对话和人格都看得到的共享记忆。" +
        "已经记过的东西会出现在上面的记忆库里，别重复存。"

class SoulMemoryRepository(private val context: Context) {

    suspend fun loadAll(): List<SoulMemory> =
        context.memoryStore.data.first()[MEM_KEY]?.let {
            runCatching { memJson.decodeFromString<List<SoulMemory>>(it) }.getOrDefault(emptyList())
        } ?: emptyList()

    suspend fun loadForPersona(personaId: String): List<SoulMemory> =
        loadAll().filter { it.personaId == personaId }

    suspend fun add(e: SoulMemory) = save(e)

    suspend fun update(e: SoulMemory) = save(e)

    private suspend fun save(e: SoulMemory) {
        val list = loadAll().filterNot { it.id == e.id } + e
        context.memoryStore.edit { it[MEM_KEY] = memJson.encodeToString(list) }
    }

    suspend fun delete(id: String) {
        context.memoryStore.edit { it[MEM_KEY] = memJson.encodeToString(loadAll().filterNot { it.id == id }) }
    }

    suspend fun deleteForPersona(personaId: String) {
        context.memoryStore.edit { it[MEM_KEY] = memJson.encodeToString(loadAll().filterNot { it.personaId == personaId }) }
    }

    suspend fun search(query: String): List<SoulMemory> =
        loadAll().filter { it.title.contains(query, true) || it.content.contains(query, true) }

    /** 记忆注入片段（上游 记忆库语义：追加在灵魂提示词之后）。 */
    fun injectBlock(entries: List<SoulMemory>): String = if (entries.isEmpty()) "" else buildString {
        appendLine()
        appendLine("【记忆库】（你与用户之间沉淀的长期记忆，回答时可自然引用）")
        entries.forEach { e ->
            val head = if (e.title.isNotBlank()) "${e.title}：" else ""
            appendLine("- $head${e.content}")
        }
    }.trimEnd()

    // ---- 导出 / 导入（JSON，SAF）----
    suspend fun exportJson(): String = memJson.encodeToString(loadAll())

    /** 返回解析出的条目数；按 id 去重合并（导入优先）。 */
    suspend fun mergeImport(text: String): Int {
        val imported = runCatching { memJson.decodeFromString<List<SoulMemory>>(text) }.getOrNull() ?: return 0
        if (imported.isEmpty()) return 0
        val merged = (imported + loadAll()).distinctBy { it.id }
        context.memoryStore.edit { it[MEM_KEY] = memJson.encodeToString(merged) }
        return imported.size
    }
}

/**
 * 结构化标签（对照旧版）。
 *
 * 它不只是一个名字 —— 名字只是给人看的：
 * - [description] 解释这个标签是什么意思（如「元气」= 性格开朗、充满正能量）；
 * - [hint] **进系统提示词**，作为语气/行为约束（如「说话活泼、多用感叹号和 emoji」）；
 * - [json] 用户自定义的结构化配置块，也**进系统提示词**（高级用法，如 `{"tone":"playful"}`）。
 *
 * 🔴 旧实现把标签做成 `List<String>`，只把名字拼成一行「角色标签：元气 / 毒舌」——
 *    AI 根本不知道「毒舌」该怎么落地，标签退化成了装饰。旧版的标签是会改语气的东西。
 */
@Serializable
data class SoulTag(
    val name: String,
    val description: String = "",
    val hint: String = "",
    val json: String = "",
)

/** 全局标签池（灵魂卡从池里选标签；池可增删改）。 */
class TagPoolRepository(private val context: Context) {

    /**
     * 宽容解析：老数据是 `["元气","毒舌"]`，新数据是 `[{"name":"元气","hint":"..."}]`，
     * 还可能混着写。逐项判断类型，字符串当「只有名字的标签」，对象当完整标签。
     */
    private fun parseTags(raw: String): List<SoulTag> {
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw) }.getOrNull()
        val arr = root as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val lenient = Json { ignoreUnknownKeys = true }
        return arr.mapNotNull { el ->
            when (el) {
                is kotlinx.serialization.json.JsonPrimitive ->
                    el.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { SoulTag(it) }
                is kotlinx.serialization.json.JsonObject ->
                    runCatching { lenient.decodeFromJsonElement(SoulTag.serializer(), el) }.getOrNull()
                else -> null
            }
        }.filter { it.name.isNotBlank() }.distinctBy { it.name }
    }

    suspend fun loadTags(): List<SoulTag> =
        context.tagStore.data.first()[TAGS_KEY]?.let { parseTags(it) } ?: emptyList()

    /** 只要名字（卡片 chips 等处用）。 */
    suspend fun loadAll(): List<String> = loadTags().map { it.name }

    /** 按名字取出完整标签（提示词注入用）。 */
    suspend fun resolve(names: Collection<String>): List<SoulTag> {
        if (names.isEmpty()) return emptyList()
        val all = loadTags()
        // 池里被删掉的标签也要能注入：名字在卡上就至少给个「只有名字」的标签
        return names.map { n -> all.firstOrNull { it.name == n } ?: SoulTag(n) }
    }

    suspend fun saveAll(tags: List<SoulTag>) {
        context.tagStore.edit { it[TAGS_KEY] = memJson.encodeToString(tags.distinctBy { t -> t.name }) }
    }

    /** 新增或按名字覆盖。 */
    suspend fun upsert(tag: SoulTag) {
        val name = tag.name.trim()
        if (name.isBlank()) return
        val list = loadTags()
        val idx = list.indexOfFirst { it.name == name }
        saveAll(if (idx >= 0) list.toMutableList().also { it[idx] = tag.copy(name = name) } else list + tag.copy(name = name))
    }

    suspend fun add(name: String) {
        val n = name.trim()
        if (n.isNotBlank()) upsert(SoulTag(n))
    }

    suspend fun remove(name: String) = saveAll(loadTags().filterNot { it.name == name })

    /** 改名。同时返回旧名，方便调用方更新灵魂卡上的引用。 */
    suspend fun rename(old: String, new: String) {
        val n = new.trim()
        if (n.isBlank() || n == old) return
        val src = loadTags().firstOrNull { it.name == old } ?: return
        saveAll(loadTags().filterNot { it.name == old } + src.copy(name = n))
    }
}
