package com.seltran.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 长任务自主执行（"能擅自离开"的那部分能力）。
 *
 * ## 它解决的问题
 * 对话框里的一轮 Agent 任务挂在 `viewModelScope` 上 —— 用户一切后台、一关界面，
 * ViewModel 被清理，协程取消，做到一半的活儿全部报废。用户的原话是
 * 「第二个功能：真正能擅自离开的长任务自主执行」。
 *
 * 这里把"跑长任务"从界面剥离出来：
 *  · 执行体在 [scope]（Application 级 SupervisorJob）上跑，界面销毁不影响；
 *  · 每一步写进 [Task.steps] 并落到 SharedPreferences，进程被杀也能知道做到哪；
 *  · 每轮在通知栏更新进度（用户退出 App 也看得见它在干活）；
 *  · 结果写进一条新会话，用户回来看得到完整过程。
 *
 * ## 为什么不做"重启后自动续跑"
 * 长任务的每一步都可能带副作用（发消息、改文件、下单）。进程被系统杀掉后**自动**
 * 重放最后一步，等于让用户承担重复副作用的风险。所以这里只做"如实标记中断 + 保留
 * 已完成步骤"，由用户决定要不要继续（[resume]）。宁可少做，不可乱做。
 *
 * ## 与 `auto/wf`（工作流）的分工
 *  · 工作流：用户预先编排好的固定步骤，可重复执行，适合定时/事件触发；
 *  · 长任务：一句自然语言目标，由模型自己决定每一步怎么做，适合一次性、开放式的活儿。
 * 两者都不依赖界面，但长任务需要模型，工作流不需要。
 */
object Autonomous {

    private const val TAG = "SeltranAutonomous"
    private const val PREF = "seltran_autonomous"
    private const val KEY = "tasks"
    private const val CH_ID = "seltran_autonomous"
    private const val NOTIF_BASE = 3100

    /** 一次任务最多多少次模型往返（含工具轮）。 */
    private const val MAX_ROUNDS = 24

    /** 单次任务总时长上限：超过就收尾并如实报告"没做完"。 */
    private const val MAX_TOTAL_MS = 20 * 60_000L

    /** 一轮里最多执行多少个工具调用（防止模型一次甩 30 个把手机拖死）。 */
    private const val MAX_TOOLS_PER_ROUND = 8

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val listSer = ListSerializer(Task.serializer())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    @Serializable
    data class Task(
        val id: String,
        var title: String,
        val instruction: String,
        val source: String = "",
        val trigger: String = "",
        var status: String = "running",   // running / done / failed / cancelled / interrupted
        val createdAt: Long = System.currentTimeMillis(),
        var updatedAt: Long = createdAt,
        var steps: List<String> = emptyList(),
        var result: String = "",
        var conversationId: Long = 0L,
    ) {
        val running: Boolean get() = status == "running"
    }

    // ══════════════════════════════════════════════════════════════════
    // 对外
    // ══════════════════════════════════════════════════════════════════

    /**
     * 启动一个长任务，**立即返回**任务 id（不等它跑完）。
     *
     * @param instruction 目标（自然语言，越具体越好）
     * @param title       通知栏 / 列表里的短标题
     * @param source      来源（"用户"/"钩子"/"定时"），只用于显示
     * @param trigger     触发时的事件描述（钩子会传进来，作为背景）
     */
    fun start(ctx: Context, instruction: String, title: String = "", source: String = "用户", trigger: String = ""): String {
        val app = ctx.applicationContext
        if (instruction.isBlank()) return "指令是空的，没启动"
        val task = Task(
            id = "t" + System.currentTimeMillis().toString(36) + (1000..9999).random(),
            title = title.ifBlank { instruction.replace("\n", " ").take(18) },
            instruction = instruction,
            source = source,
            trigger = trigger,
        )
        save(app, (listOf(task) + all(app)).take(40))
        ensureChannel(app)
        notifyProgress(app, task, "刚开始")
        jobs[task.id] = scope.launch { run(app, task) }
        return "已启动后台任务「${task.title}」（id ${task.id}），完成会通知你"
    }

    fun cancel(ctx: Context, id: String): String {
        val app = ctx.applicationContext
        jobs.remove(id)?.cancel()
        val t = all(app).firstOrNull { it.id == id } ?: return "没有这个任务"
        t.status = "cancelled"
        t.updatedAt = System.currentTimeMillis()
        save(app, all(app).map { if (it.id == id) t else it })
        cancelNotif(app, t)
        return "已停止「${t.title}」"
    }

    fun all(ctx: Context): List<Task> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return runCatching { json.decodeFromString(listSer, raw) }.getOrDefault(emptyList())
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    /**
     * 续跑一个被中断/失败的任务（用户手动点）。
     *
     * 把已完成步骤作为"已知背景"塞进新指令，模型接着做而不是从头来。
     */
    fun resume(ctx: Context, id: String): String {
        val app = ctx.applicationContext
        val t = all(app).firstOrNull { it.id == id } ?: return "没有这个任务"
        if (t.status == "running") return "它还在跑"
        val done = t.steps.takeLast(8).joinToString("\n") { "· $it" }
        val instruction = buildString {
            append(t.instruction)
            if (done.isNotBlank()) {
                append("\n\n（这是之前已经做过的步骤，不要重复做，从没做完的地方继续）\n")
                append(done)
            }
        }
        val fresh = t.copy(
            status = "running",
            steps = emptyList(),
            result = "",
            updatedAt = System.currentTimeMillis(),
            instruction = instruction,
        )
        save(app, all(app).map { if (it.id == id) fresh else it })
        jobs[id] = scope.launch { run(app, fresh) }
        return "已继续「${t.title}」"
    }

    /**
     * 进程启动时调：把上次"还在跑"却已经没了的任务标成 interrupted。
     *
     * 手机重启 / 进程被杀都会走到这里 —— 不标记的话，列表里永远有一条"运行中"，
     * 用户以为它还在干活。
     */
    fun resumeInterrupted(ctx: Context) {
        val app = ctx.applicationContext
        val list = all(app)
        if (list.none { it.status == "running" }) return
        val fixed = list.map {
            if (it.status == "running") {
                it.copy(status = "interrupted", updatedAt = System.currentTimeMillis())
            } else it
        }
        save(app, fixed)
        fixed.filter { it.status == "interrupted" }.take(1).forEach {
            runCatching {
                com.seltran.net.NotifyTools.execute(
                    app, "notify",
                    """{"title":"有个任务被系统中断了","body":"「${it.title}」上次没做完，打开 Seltran 可以继续","mode":"banner","key":"autonomous_lost","sound":false}""",
                )
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // 执行
    // ══════════════════════════════════════════════════════════════════

    private fun systemPrompt(task: Task): String = buildString {
        appendLine("你是 Seltran 的后台执行者。用户给了你一个目标，你要在不打扰他的前提下把它做完。")
        appendLine()
        appendLine("【工作方式】")
        appendLine("1. 先判断需要哪些步骤，再一步步执行；能用工具就用工具，不要凭空编造结果。")
        appendLine("2. 不要向用户提问 —— 这是在后台跑，问了也没人答。信息不足时按最合理的默认做，并在最终报告里说明你假设了什么。")
        appendLine("3. 每一步做完，用一句话说明你做了什么、得到了什么。")
        appendLine("4. 遇到不可恢复的错误就停下，如实报告卡在哪，不要反复重试同一个失败操作。")
        appendLine("5. 全部完成后，输出一段最终报告：做了什么、结果是什么、有没有留下需要用户注意的事。")
        appendLine()
        if (task.trigger.isNotBlank()) {
            appendLine("【触发背景】${task.trigger}")
            appendLine()
        }
        appendLine("【目标】")
    }

    private suspend fun run(ctx: Context, task: Task) {
        val started = System.currentTimeMillis()
        var current = task
        fun step(s: String) {
            current.steps = (current.steps + s).takeLast(40)
            current.updatedAt = System.currentTimeMillis()
            save(ctx, all(ctx).map { if (it.id == current.id) current else it })
            notifyProgress(ctx, current, s)
        }

        try {
            val settings = SettingsStore(ctx)
            val cfg = settings.config.first()
            if (cfg.url.isBlank() || cfg.model.isBlank()) {
                finish(ctx, current, "failed", "模型还没配置，任务没法开始") { step(it) }
                return
            }

            val client = com.seltran.net.OpenAiClient()
            val turns = mutableListOf(
                com.seltran.net.OpenAiClient.ChatTurn("system", systemPrompt(current) + current.instruction),
                com.seltran.net.OpenAiClient.ChatTurn("user", "开始执行。"),
            )
            step("开始：${current.title}")

            var finalText = ""
            var round = 0
            while (round < MAX_ROUNDS) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - started > MAX_TOTAL_MS) {
                    finish(ctx, current, "failed", finalText.ifBlank { "超过 20 分钟还没做完，已停止" } + "\n\n（超时停止，已完成 ${current.steps.size} 步）") { step(it) }
                    return
                }
                round++

                val buf = StringBuilder()
                // index → (id, name, argsBuilder)
                val callIds = LinkedHashMap<Int, String>()
                val callNames = LinkedHashMap<Int, String>()
                val callArgs = LinkedHashMap<Int, StringBuilder>()
                var failure: String? = null

                val collected = withTimeoutOrNull(180_000L) {
                    client.stream(cfg, turns, ctx).collect { ev ->
                        when (ev) {
                            is com.seltran.net.OpenAiClient.StreamEvent.Delta -> buf.append(ev.text)
                            is com.seltran.net.OpenAiClient.StreamEvent.ToolCallDelta -> {
                                ev.id?.takeIf { it.isNotBlank() }?.let { callIds[ev.index] = it }
                                ev.name?.takeIf { it.isNotBlank() }?.let { callNames[ev.index] = it }
                                callArgs.getOrPut(ev.index) { StringBuilder() }.append(ev.argsFragment)
                            }
                            is com.seltran.net.OpenAiClient.StreamEvent.Failure -> failure = ev.message
                            else -> Unit
                        }
                    }
                    true
                }
                if (collected == null) {
                    finish(ctx, current, "failed", "模型 3 分钟没有响应，已停止（第 $round 轮）") { step(it) }
                    return
                }
                if (failure != null) {
                    finish(ctx, current, "failed", "模型返回错误：$failure") { step(it) }
                    return
                }

                val text = buf.toString().trim()
                if (text.isNotBlank()) {
                    finalText = text
                    step(text.replace("\n", " ").take(80))
                }

                val idxs = callNames.keys.sorted()
                if (idxs.isEmpty()) {
                    // 没有工具调用 = 这一轮就是最终报告
                    finish(ctx, current, "done", finalText.ifBlank { "（模型没有输出内容）" }) { step(it) }
                    return
                }

                val calls = idxs.take(MAX_TOOLS_PER_ROUND).map { i ->
                    com.seltran.net.OpenAiClient.ToolCallData(
                        id = callIds[i] ?: "call_$i",
                        name = callNames[i].orEmpty(),
                        arguments = callArgs[i]?.toString().orEmpty().ifBlank { "{}" },
                    )
                }
                // 协议要求 assistant.tool_calls 与 tool 结果一一对应：被截断的调用也要回一条说明，
                // 否则下一轮 API 直接 400（整条任务废掉）。
                val dropped = idxs.drop(MAX_TOOLS_PER_ROUND)

                turns += com.seltran.net.OpenAiClient.ChatTurn(
                    "assistant", text,
                    toolCalls = calls + dropped.map {
                        com.seltran.net.OpenAiClient.ToolCallData(
                            id = callIds[it] ?: "call_$it",
                            name = callNames[it].orEmpty(),
                            arguments = "{}",
                        )
                    },
                )

                for (c in calls) {
                    currentCoroutineContext().ensureActive()
                    step("调用 ${c.name}")
                    val outcome = runCatching {
                        com.seltran.net.ToolDispatch.execute(ctx, c.name, c.arguments, cfg)
                    }.getOrElse { e ->
                        com.seltran.net.ToolOutcome("工具执行异常：${e.message ?: e.javaClass.simpleName}")
                    }
                    val r = outcome.result
                    step("${c.name} → ${r.replace("\n", " ").take(60)}")
                    turns += com.seltran.net.OpenAiClient.ChatTurn("tool", r.take(6000), toolCallId = c.id)
                }
                dropped.forEach { i ->
                    turns += com.seltran.net.OpenAiClient.ChatTurn(
                        "tool",
                        "这一轮工具调用太多，这条没有执行。需要的话下一轮单独调用。",
                        toolCallId = callIds[i] ?: "call_$i",
                    )
                }
            }

            finish(ctx, current, "done", finalText.ifBlank { "达到 ${MAX_ROUNDS} 轮上限，任务未完全结束" }) { step(it) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            // 用户主动停止：已经是 cancelled 状态，这里只补一条步骤
            current.steps = current.steps + "被用户停止"
            current.updatedAt = System.currentTimeMillis()
            save(ctx, all(ctx).map { if (it.id == current.id) current else it })
            cancelNotif(ctx, current)
            throw c
        } catch (t: Throwable) {
            Log.w(TAG, "任务异常：${t.message}")
            finish(ctx, current, "failed", "执行出错：${t.message ?: t.javaClass.simpleName}") { step(it) }
        } finally {
            jobs.remove(current.id)
        }
    }

    /** 收尾：落状态 → 写会话 → 发通知。 */
    private suspend fun finish(
        ctx: Context,
        task: Task,
        status: String,
        result: String,
        step: (String) -> Unit,
    ) {
        task.status = status
        task.result = result
        task.updatedAt = System.currentTimeMillis()
        step(if (status == "done") "完成" else "结束（$status）")

        // 写进一条会话：用户回来看得到完整过程，而不是只有一条通知。
        val convId = runCatching { writeConversation(ctx, task) }.getOrDefault(0L)
        task.conversationId = convId
        save(ctx, all(ctx).map { if (it.id == task.id) task else it })

        val title = if (status == "done") "任务完成：${task.title}" else "任务中断：${task.title}"
        runCatching {
            com.seltran.net.NotifyTools.execute(
                ctx, "notify",
                """{"title":${js(title)},"body":${js(result.take(300))},"mode":"banner","key":"autonomous_${task.id}","sound":true}""",
            )
        }
        cancelNotif(ctx, task)
    }

    /** 把任务过程与结果落进一条独立会话（proactive 标记，界面上按"它自己做的"渲染）。 */
    private suspend fun writeConversation(ctx: Context, task: Task): Long {
        val now = System.currentTimeMillis()
        val conv = Conversation(
            id = IdGen.next(),
            title = "后台任务 · ${task.title.take(12)}",
            created = task.createdAt,
            updated = now,
            soulId = runCatching { SoulRepository(ctx).activeId() }.getOrDefault(""),
        )
        conv.messages.add(
            Message(
                id = IdGen.next(),
                role = "user",
                content = "【后台任务】${task.instruction}",
                time = task.createdAt,
            )
        )
        if (task.steps.isNotEmpty()) {
            conv.messages.add(
                Message(
                    id = IdGen.next(),
                    role = "assistant",
                    content = "执行过程：\n" + task.steps.joinToString("\n") { "· $it" },
                    time = now,
                    proactive = true,
                )
            )
        }
        conv.messages.add(
            Message(
                id = IdGen.next(),
                role = "assistant",
                content = task.result,
                time = now,
                proactive = true,
            )
        )
        val store = ChatStore(ctx)
        val all = store.conversations.first()
        store.save((listOf(conv) + all).distinctBy { it.id })
        return conv.id
    }

    // ══════════════════════════════════════════════════════════════════
    // 持久化与通知
    // ══════════════════════════════════════════════════════════════════

    private fun save(ctx: Context, list: List<Task>) {
        runCatching {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY, json.encodeToString(listSer, list)).apply()
        }
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CH_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CH_ID, "后台任务进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "AI 在后台执行长任务时的进度（不打扰，可展开看步骤）"
                setShowBadge(false)
            }
        )
    }

    private fun notifyProgress(ctx: Context, task: Task, step: String) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        val n = Notification.Builder(ctx, CH_ID)
            .setContentTitle("正在做：${task.title}")
            .setContentText("$time · $step")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    buildString {
                        appendLine("$time · $step")
                        appendLine()
                        task.steps.takeLast(5).reversed().forEach { appendLine("· $it") }
                    }
                )
            )
            .setSmallIcon(ctx.applicationInfo.icon)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTIF_BASE + task.id.hashCode().and(0xFF), n) }
    }

    private fun cancelNotif(ctx: Context, task: Task) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.cancel(NOTIF_BASE + task.id.hashCode().and(0xFF)) }
    }

    private fun js(s: String): String = buildString {
        append('"')
        s.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}
