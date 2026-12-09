package com.seltran.data

/*
 * 记忆桥 —— 让 AI 自己往记忆库里写字。
 *
 * ## 为什么需要它
 * 记忆库有了、提示词注入了，但**写入端只有用户的手**：他得点「记忆库 → +」一条条敲。
 * 旧版的语义是反过来的 —— AI 在对话里发现值得长期记住的事（偏好、称呼、约定、踩过的坑）
 * 就自己存下来（`memory(action=save)`），用户只在记忆库里审阅与删改。
 *
 * ## 为什么不直接在工具里 new Repository
 * `Tools.execute(name, argsJson)` 不是 suspend、也没有 Context（它跑在工具分发的最内层）。
 * 这里用与 `AskUserBridge` 同一套做法：Application 启动时 [init] 注入 Context，
 * 工具实现里用 [runBlocking] 落到 IO 线程写 DataStore。
 * 写入是几条 JSON 的整表覆写，毫秒级，不需要为它改造整个工具链路。
 *
 * ## 三层记忆作用域（2026-12-06 用户裁定）
 * 1. **人格私有**（scope=persona）：personaId = 灵魂卡 id，A 卡记的东西 B 卡看不到；
 * 2. **对话私有**（scope=conversation）：personaId = "conv_<对话id>"，只在这一个对话框里注入；
 * 3. **共享**（scope=shared）：personaId = [SHARED_ID]，所有对话、所有人格都看得到（侧栏「共享记忆」入口）。
 *
 * 每轮对话开始前由 ChatViewModel 把 [personaId] / [conversationId] 设成当前上下文，
 * 工具里带 scope 时按 scope 决定落在哪一层（默认 persona，保持老行为）。
 */
object MemoryBridge {

    /** 共享记忆的作用域 id（所有人格 / 对话都能读到）。 */
    const val SHARED_ID = "__shared__"

    /** 对话私有记忆的 personaId 前缀。 */
    private const val CONV_PREFIX = "conv_"

    @Volatile private var appContext: android.content.Context? = null

    /** 当前对话绑定的人格卡 id（空 = 未绑定人格）。 */
    @Volatile var personaId: String = ""

    /** 当前对话 id（空 = 还没进对话）。 */
    @Volatile var conversationId: String = ""

    fun init(ctx: android.content.Context) {
        appContext = ctx.applicationContext
    }

    private fun repo(): SoulMemoryRepository? = appContext?.let { SoulMemoryRepository(it) }

    /** scope → 实际写入的 personaId。 */
    private fun scopeId(scope: String): String = when (scope.lowercase()) {
        "shared" -> SHARED_ID
        "conversation", "conv" -> if (conversationId.isBlank()) "" else "$CONV_PREFIX$conversationId"
        else -> personaId
    }

    /** 存一条记忆。scope: persona(默认) / conversation / shared。 */
    fun save(title: String, content: String, tags: List<String> = emptyList(), group: String = "", scope: String = "persona"): String {
        val body = content.trim()
        if (body.isBlank()) return "未保存：内容为空"
        val r = repo() ?: return "未保存：记忆库未初始化"
        val target = scopeId(scope)
        if (target.isBlank() && scope.lowercase() == "conversation") return "未保存：当前不在对话中"
        return runCatching {
            val entry = SoulMemory(
                id = java.util.UUID.randomUUID().toString(),
                personaId = target,
                title = title.trim().ifBlank { body.take(24) },
                content = body,
                group = group.trim().ifBlank {
                    when (scope.lowercase()) {
                        "shared" -> "共享记忆"
                        "conversation", "conv" -> "本对话记忆"
                        else -> ""
                    }
                },
                tags = tags.map { it.trim() }.filter { it.isNotBlank() },
                updatedAt = System.currentTimeMillis(),
            )
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { r.add(entry) }
            val where = when (scope.lowercase()) {
                "shared" -> "共享记忆库"
                "conversation", "conv" -> "本对话记忆"
                else -> "当前人格卡记忆库"
            }
            "已记住（$where）：${entry.title}"
        }.getOrElse { "保存失败：${it.message}" }
    }

    /** 在三层记忆里检索（给模型自己查「我记过什么」用）。 */
    fun search(query: String): String {
        val r = repo() ?: return "记忆库未初始化"
        val q = query.trim()
        return runCatching {
            val all = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                if (q.isBlank()) r.loadAll() else r.search(q)
            }
            // 只列当前上下文能看到的：共享 + 本人格 + 本对话
            val convId = if (conversationId.isBlank()) "" else "$CONV_PREFIX$conversationId"
            val visible = all.filter { it.personaId == SHARED_ID || it.personaId == personaId || it.personaId == convId }
            if (visible.isEmpty()) "（没有匹配的记忆）"
            else visible.takeLast(20).joinToString("\n") { e ->
                val tag = when (e.personaId) {
                    SHARED_ID -> "共享"
                    convId -> "本对话"
                    else -> "人格"
                }
                "- [$tag]${if (e.title.isNotBlank()) "[${e.title}] " else ""}${e.content}"
            }
        }.getOrElse { "检索失败：${it.message}" }
    }
}
