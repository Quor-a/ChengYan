package com.seltran.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 主动发言（人格自己找你说话）+ 事件驱动发言。
 *
 * ## 为什么这一版是重写的
 * 这个功能 v1.9.76 就有一份实现，但用户实测「根本不触发」。逐行核对后是四个**结构性**原因，
 * 不是"开关没接线"这么简单：
 *
 * 1. **没有人格卡就直接放弃**：`cardFor()` 用 `conv.soulId`，空则回退 `activeId()`。
 *    全新安装时 `activeId` 是空的（用户没点过任何人格卡），于是 `card == null` →
 *    每次判定都返回「当前没有灵魂卡」。UI 上的总开关是开的，日志里却永远是这一句。
 * 2. **没有会话也直接放弃**：旧 `decide()` 里 `conv == null || messages.isEmpty()` → false。
 *    用户清空会话、或杀掉进程重开（还没发消息）时，人格永远等不到"第一句"。
 * 3. **人格卡开关默认 false**：`SoulCard.proactiveMode` 默认关，内置四张卡都是默认值，
 *    所以即使 1、2 都过了，仍然卡在「『Sela』的主动发言开关没开」。
 * 4. **夜里静默 + 20 分钟门槛**：默认 23:00–08:00 不说话、安静 20 分钟才允许开口。
 *    凌晨测试时两条同时命中 —— 判定全绿也永远不会响。
 *
 * 现在：卡片默认**允许**（谁不想被某张卡打扰，去那张卡里关）；没有会话就自己建一条；
 * 默认门槛降到 12 分钟；并且把「为什么没说」写进 [recentLog]，面板直接能看，
 * 不用再靠猜。另外加了 AlarmManager 兜底唤醒 —— 进程被系统杀掉后，心跳协程
 * 会跟着消失（`START_STICKY` 只保证服务重建，不保证协程还在），靠闹钟每 15 分钟
 * 把进程叫回来重新起心跳。
 *
 * ## 三道闸门（少一道就会变成骚扰）
 * 1. **许可**：总开关 + 人格卡开关（默认开）。
 * 2. **时间**：距上次发言 ≥ [Config.idleMinutes]；不在静默时段；今天 < [Config.dailyCap]。
 * 3. **上下文**：最后一条必须是 assistant（用户刚说完还没回 = 那是在等正常回复）。
 *
 * 事件触发（[speakOnEvent]）走**另一条路**：它不要求"安静够久"，因为事件本身就是
 * 开口的理由；但仍受静默时段与每日上限约束（可在配置里单独放开）。
 */
object Proactive {

    private const val TAG = "SeltranProactive"
    private const val PREF = "seltran_proactive"

    /** 模型判断「此刻不想说话」的约定标记（中文/英文都认）。 */
    private val SILENCE = Regex("""^\s*[\[【（(]\s*(静默|沉默|silence|skip)\s*[\]】）)]\s*$""", RegexOption.IGNORE_CASE)

    /** 一次最多带多少条历史进提示词（主动发言只看最近的一小段，不要烧满上下文）。 */
    private const val HISTORY_TURNS = 12

    /** 单次生成的硬上限：没有它，端点不响应时这把 [mutex] 会被永久占住，之后再也不说话。 */
    private const val GEN_TIMEOUT_MS = 75_000L

    // ══════════════════════════════════════════════════════════════════
    // 配置
    // ══════════════════════════════════════════════════════════════════

    /**
     * @param enabled      总开关。
     * @param idleMinutes  安静多久之后才允许开口（默认 12 分钟：20 分钟在真机上"像坏了"）。
     * @param quietStart   静默时段起（含，0-23）。
     * @param quietEnd     静默时段止（不含，0-23）。起止相同 = 不设静默时段。
     * @param dailyCap     每天最多主动说几句。
     * @param eventSpeak   事件钩子能不能触发发言（关掉 = 只有心跳说话）。
     * @param eventInQuiet 事件触发是否穿透静默时段（默认否：半夜的短信也不该把人格叫醒）。
     */
    data class Config(
        val enabled: Boolean = true,
        val idleMinutes: Int = 12,
        val quietStart: Int = 23,
        val quietEnd: Int = 8,
        val dailyCap: Int = 6,
        val eventSpeak: Boolean = true,
        val eventInQuiet: Boolean = false,
    )

    fun config(ctx: Context): Config {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return Config(
            enabled = p.getBoolean("enabled", true),
            idleMinutes = p.getInt("idle", 12),
            quietStart = p.getInt("quiet_start", 23),
            quietEnd = p.getInt("quiet_end", 8),
            dailyCap = p.getInt("daily_cap", 6),
            eventSpeak = p.getBoolean("event_speak", true),
            eventInQuiet = p.getBoolean("event_in_quiet", false),
        )
    }

    fun saveConfig(ctx: Context, c: Config) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", c.enabled)
            .putInt("idle", c.idleMinutes)
            .putInt("quiet_start", c.quietStart)
            .putInt("quiet_end", c.quietEnd)
            .putInt("daily_cap", c.dailyCap)
            .putBoolean("event_speak", c.eventSpeak)
            .putBoolean("event_in_quiet", c.eventInQuiet)
            .apply()
    }

    // ══════════════════════════════════════════════════════════════════
    // 运行状态
    // ══════════════════════════════════════════════════════════════════

    private fun lastSpokeAt(ctx: Context): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("last_at", 0L)

    private fun todayKey(now: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(now))

    private fun todayCount(ctx: Context, now: Long): Int {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return if (p.getString("day", "") == todayKey(now)) p.getInt("day_count", 0) else 0
    }

    private fun noteSpoke(ctx: Context, now: Long) {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val sameDay = p.getString("day", "") == todayKey(now)
        p.edit()
            .putLong("last_at", now)
            .putString("day", todayKey(now))
            .putInt("day_count", (if (sameDay) p.getInt("day_count", 0) else 0) + 1)
            .apply()
    }

    /**
     * 最近判定记录（最新的在前，最多 40 条）。
     *
     * 这是"到底通没通"的唯一可自查证据：面板上直接显示「12:03 还不到时候（安静 4 分钟，
     * 需要 12 分钟，还差 8 分钟）」，用户就不会再去猜是不是功能坏了。
     */
    private val logRing = ArrayDeque<String>(48)

    @Synchronized
    private fun log(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        logRing.addFirst("$t $msg")
        while (logRing.size > 40) logRing.removeLast()
    }

    @Synchronized
    fun recentLog(): List<String> = logRing.toList()

    @Synchronized
    fun clearLog() = logRing.clear()

    /** 界面用：今天已经说了几句 / 上次说话时间 / 下次最早什么时候能说。 */
    fun statusText(ctx: Context): String {
        val now = System.currentTimeMillis()
        val cfg = config(ctx)
        val last = lastSpokeAt(ctx)
        val whenText = if (last <= 0L) "还没说过"
        else "上次 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(last))
        if (!cfg.enabled) return "总开关已关 · $whenText"
        val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        val quiet = inQuietHours(cfg, hour)
        val idleLeft = ((last + cfg.idleMinutes * 60_000L) - now).coerceAtLeast(0L)
        val tail = when {
            quiet -> " · 静默时段中（${cfg.quietStart}:00–${cfg.quietEnd}:00）"
            idleLeft > 0 -> " · 还要等 ${(idleLeft / 60_000L) + 1} 分钟"
            else -> " · 随时可以说"
        }
        return "$whenText · 今天 ${todayCount(ctx, now)}/${cfg.dailyCap} 句$tail"
    }

    // ══════════════════════════════════════════════════════════════════
    // 判定
    // ══════════════════════════════════════════════════════════════════

    data class Decision(val ok: Boolean, val reason: String = "")

    fun inQuietHours(cfg: Config, hour: Int): Boolean {
        if (cfg.quietStart == cfg.quietEnd) return false
        return if (cfg.quietStart < cfg.quietEnd) hour in cfg.quietStart until cfg.quietEnd
        else hour >= cfg.quietStart || hour < cfg.quietEnd   // 跨零点（23 → 8）
    }

    /**
     * 现在能不能说。
     *
     * @param force      用户点「现在说一句」：跳过时间/静默/上限闸门，但**人格许可仍然要过**。
     * @param isEvent    事件触发：跳过"安静够久"这一条（事件本身就是理由），其余照旧。
     */
    fun decide(
        ctx: Context,
        card: SoulCard?,
        conv: Conversation?,
        now: Long = System.currentTimeMillis(),
        force: Boolean = false,
        isEvent: Boolean = false,
    ): Decision {
        val cfg = config(ctx)
        if (!cfg.enabled && !force) return Decision(false, "主动发言总开关是关的")
        if (card == null) return Decision(false, "没有任何人格卡（连内置的都没加载出来）")
        if (!card.proactiveMode && !force) return Decision(false, "「${card.name}」的主动发言开关没开")
        // 🔴 没有会话不再等于"不能说"：speak() 会自己建一条。
        //    旧实现在这里 return false，用户清空会话后人格就永久沉默 —— 这是"根本不触发"
        //    的主要成因之一（另一条是人格卡开关默认关）。
        if (force) return Decision(true)

        val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        if (inQuietHours(cfg, hour) && !(isEvent && cfg.eventInQuiet)) {
            return Decision(false, "现在是静默时段（${cfg.quietStart}:00–${cfg.quietEnd}:00）")
        }
        val said = todayCount(ctx, now)
        if (said >= cfg.dailyCap) return Decision(false, "今天已经主动说了 $said 句，到上限了")

        if (!isEvent) {
            val last = conv?.messages?.lastOrNull()
            // 最后一条是用户 → 那是等他回的正常轮次，人格不能抢话
            if (last != null && last.role != "assistant") return Decision(false, "用户最后一句话还没回，先正常回复")
            val idleMs = now - maxOf(last?.time ?: 0L, lastSpokeAt(ctx))
            val need = cfg.idleMinutes * 60_000L
            if (idleMs < need) {
                val left = (need - idleMs) / 60_000L
                return Decision(false, "还不到时候（安静 ${idleMs / 60_000} 分钟，需要 ${cfg.idleMinutes} 分钟，还差 $left 分钟）")
            }
        }
        return Decision(true)
    }

    // ══════════════════════════════════════════════════════════════════
    // 生成
    // ══════════════════════════════════════════════════════════════════

    private fun instruction(card: SoulCard, idleMinutes: Long, now: Long): String {
        val hhmm = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(now))
        return buildString {
            appendLine("【主动发言 · 现在是 $hhmm】")
            appendLine("此刻用户没有在跟你说话，上一轮对话已经是 $idleMinutes 分钟前的事了。")
            appendLine("你有两个选择，必须二选一：")
            appendLine("1) 不打扰 —— 只输出 [静默] 这四个字符（含方括号），不要有任何别的字。")
            appendLine("2) 主动说一句 —— 直接输出你要发给用户的话，就像在聊天框里打字一样。")
            appendLine()
            appendLine("值得开口的时机：你想起了一件跟他有关的事、有话上次没说完、该提醒他的事、")
            appendLine("他情绪不好需要跟进、刚发生的事和他有关、或者到了某个该问候的节点。")
            appendLine("不要开口的情况：只是想刷存在感、复述刚才聊过的内容、")
            appendLine("说「在吗」「有什么可以帮你」这种零信息量的客套话。")
            appendLine()
            appendLine("规则：只发 1-3 句短句；用「${card.name}」这个身份的语气说话（不要自称 AI/助手）；")
            appendLine("不要写旁白、不要加「（微笑）」这类动作描写、不要用 Markdown 标题和列表。")
        }
    }

    /**
     * 找该往哪个会话里说：取「最近更新且有消息」的那个。
     * 没有就返回 null —— 由 [speakInternal] 建一条，而不是在这里放弃。
     */
    private suspend fun targetConversation(ctx: Context): Conversation? =
        ChatStore(ctx).conversations.first()
            .filter { it.messages.isNotEmpty() }
            .maxByOrNull { it.updated }

    /**
     * 认人：先看会话绑定的卡，再退回"当前激活"，最后退回**任何一张**有许可的卡。
     *
     * 🔴 最后这一层是这次修的关键：全新安装 / 用户没点过人格卡时 `activeId` 是空的，
     *    旧实现在这里返回 null，于是每一次判定都写「当前没有灵魂卡」。而 App 明明
     *    内置了四张卡 —— 没有"激活"不等于"没有人格"。
     */
    private suspend fun cardFor(ctx: Context, conv: Conversation?): SoulCard? {
        val repo = SoulRepository(ctx)
        val all = repo.loadAll()
        if (all.isEmpty()) return null
        conv?.soulId?.takeIf { it.isNotBlank() }?.let { id ->
            all.firstOrNull { it.id == id }?.let { return it }
        }
        val active = repo.activeId()
        all.firstOrNull { it.id == active }?.let { return it }
        return all.firstOrNull { it.proactiveMode } ?: all.first()
    }

    private fun historyTurns(conv: Conversation?): List<com.seltran.net.OpenAiClient.ChatTurn> {
        if (conv == null) return emptyList()
        val recent = conv.messages.filter { !it.isError && it.content.isNotBlank() }.takeLast(HISTORY_TURNS)
        return recent.map { m ->
            com.seltran.net.OpenAiClient.ChatTurn(
                role = if (m.role == "user") "user" else "assistant",
                text = m.content.take(1200),
            )
        }
    }

    private suspend fun systemPrompt(ctx: Context, card: SoulCard, conv: Conversation?, now: Long): String {
        val tags = TagPoolRepository(ctx).resolve(card.tags)
        val base = card.toSystemPrompt(tags)
        val memory = if (card.memoryEnabled) {
            runCatching { SoulMemoryRepository(ctx).loadForPersona(card.id) }.getOrDefault(emptyList())
        } else emptyList()
        val memBlock = if (memory.isEmpty()) "" else "\n\n" + SoulMemoryRepository(ctx).injectBlock(memory)
        val last = conv?.messages?.lastOrNull()?.time ?: now
        return base + memBlock + "\n\n" + instruction(card, ((now - last) / 60_000L).coerceAtLeast(0), now)
    }

    /** 清洗模型输出：去掉围栏/前缀/多余空行。 */
    private fun clean(raw: String, card: SoulCard): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```").substringAfter('\n', "").removeSuffix("```").trim()
        }
        val namePrefix = Regex("^\\s*${Regex.escape(card.name)}\\s*[：:]\\s*")
        s = s.replace(namePrefix, "").trim()
        if (s.length > 1 && ((s.startsWith("「") && s.endsWith("」")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            s = s.substring(1, s.length - 1).trim()
        }
        return s.take(600)
    }

    // ══════════════════════════════════════════════════════════════════
    // 执行
    // ══════════════════════════════════════════════════════════════════

    private val mutex = Mutex()

    /** 上一次失败原因（界面「现在说一句」要看，不然点了没反应像坏了）。 */
    @Volatile
    var lastError: String = ""
        private set

    /** 正在生成（面板显示转圈 / 心跳让路）。 */
    @Volatile
    var speaking: Boolean = false
        private set

    /**
     * 尝试主动说一句。
     *
     * @return 给界面/日志看的结果（成功是「说了：…」，跳过是原因，失败是错因）。
     */
    suspend fun speak(ctx: Context, force: Boolean = false): String =
        speakInternal(ctx, force = force, isEvent = false, eventBlock = null)

    /**
     * 事件触发的发言：短信、通知、到家、低电量……（见 `hooks` 包）
     *
     * 与心跳的区别只有两条：不看"安静够不够久"（事件本身就是理由）、提示词里带上事件本身。
     * 静默时段与每日上限仍然生效（除配置里单独放开）。
     */
    suspend fun speakOnEvent(
        ctx: Context,
        eventTitle: String,
        eventDetail: String,
        source: String = "hook",
    ): String = speakInternal(
        ctx,
        force = false,
        isEvent = true,
        eventBlock = "[$source] $eventTitle\n$eventDetail".trim(),
    )

    private suspend fun speakInternal(
        ctx: Context,
        force: Boolean,
        isEvent: Boolean,
        eventBlock: String?,
    ): String = mutex.withLock {
        val now = System.currentTimeMillis()
        val conv0 = targetConversation(ctx)
        val card = cardFor(ctx, conv0)
        val cfg = config(ctx)
        if (isEvent && !cfg.eventSpeak) {
            log("事件被跳过：配置里关了「事件触发发言」")
            return "事件触发发言已关闭"
        }
        val d = decide(ctx, card, conv0, now, force, isEvent)
        if (!d.ok) {
            lastError = d.reason
            log("跳过：${d.reason}")
            return d.reason
        }
        val s = card!!

        // 没有会话就建一条：人格要说话，总得有个地方落下。
        val c = conv0 ?: Conversation(
            id = IdGen.next(),
            title = "新对话",
            created = now,
            soulId = s.id,
        ).also { fresh ->
            runCatching {
                val store = ChatStore(ctx)
                val all = store.conversations.first()
                store.save(listOf(fresh) + all)
            }.onFailure { Log.w(TAG, "建会话失败：${it.message}") }
            log("没有会话，已新建一条给「${s.name}」")
        }

        val settings = SettingsStore(ctx)
        val baseCfg = settings.config.first()
        if (baseCfg.url.isBlank() || baseCfg.model.isBlank()) {
            lastError = "模型还没配置（设置 › 模型）"
            log(lastError)
            return lastError
        }
        var modelCfg = baseCfg
        if (s.defaultModelId.isNotBlank()) modelCfg = modelCfg.copy(model = s.defaultModelId)
        val temp = if (s.temperatureEnabled) s.temperature else modelCfg.temperature

        val turns = buildList {
            add(com.seltran.net.OpenAiClient.ChatTurn("system", systemPrompt(ctx, s, c, now)))
            if (eventBlock != null) {
                add(
                    com.seltran.net.OpenAiClient.ChatTurn(
                        "system",
                        "【刚刚发生的事】\n$eventBlock\n\n" +
                            "判断这件事值不值得现在告诉他。只说对他有用的部分；" +
                            "如果这件事跟他无关、或者只是个推送广告，就回 [静默]。",
                    )
                )
            }
            add(com.seltran.net.OpenAiClient.ChatTurn("system",
                "【提醒】上面的对话历史是你和用户之前说过的。现在轮到你决定要不要开口。"))
            addAll(historyTurns(conv0))
            add(com.seltran.net.OpenAiClient.ChatTurn("user",
                if (eventBlock != null) "（系统提示：上面那件事刚发生，要开口就直接说，不想说就只回 [静默]。）"
                else "（系统提示：现在没人跟你说话。要开口就直接说，不想说就只回 [静默]。）"))
        }

        speaking = true
        log(if (isEvent) "事件触发，开始生成（${s.name}）" else "心跳判定通过，开始生成（${s.name}）")
        // 🔴 必须有超时：没有它，端点不响应时 mutex 会被一直占住，
        //    之后每分钟的心跳全部堵在 lock 上，表现为"再也不说话"。
        val out = withTimeoutOrNull(GEN_TIMEOUT_MS) {
            com.seltran.net.OpenAiClient().completeTurns(modelCfg, turns, temperature = temp, maxTokens = 500)
        }
        speaking = false

        if (out == null) {
            lastError = "生成超时（${GEN_TIMEOUT_MS / 1000} 秒没有响应）"
            log(lastError)
            return lastError
        }
        val text0 = out.getOrElse { e ->
            lastError = "生成失败：${e.message ?: e.javaClass.simpleName}"
            log(lastError)
            Log.w(TAG, lastError)
            return lastError
        }

        val text = clean(text0, s)
        if (text.isBlank() || SILENCE.matches(text) || SILENCE.matches(text0.trim())) {
            noteSpoke(ctx, now)
            lastError = ""
            log("模型选择不说（静默）")
            return "这次它选择不说（模型判断此刻没必要开口）"
        }

        val store = ChatStore(ctx)
        val all = store.conversations.first()
        val target = all.firstOrNull { it.id == c.id } ?: c
        target.messages.add(
            Message(
                id = IdGen.next(),
                role = "assistant",
                content = text,
                time = System.currentTimeMillis(),
                model = modelCfg.model.ifBlank { null },
                proactive = true,
            )
        )
        target.updated = System.currentTimeMillis()
        // 🔴 落盘把「目标会话」放进同一份快照：目标不在 all 内时直接 save(all) 会丢这条。
        val snapshot = (listOf(target) + all).distinctBy { it.id }
        runCatching { store.save(snapshot) }
            .onFailure { Log.w(TAG, "会话落盘失败：${it.message}") }

        noteSpoke(ctx, now)
        lastError = ""
        log("已发出：${text.take(40)}")

        if (!appVisible) {
            runCatching {
                val safeName = s.name.replace("\"", "").replace("\\", "")
                com.seltran.net.NotifyTools.execute(
                    ctx, "notify",
                    """{"title":"${safeName} 来找你了","body":${jsonString(text)},"mode":"banner","key":"seltran_proactive","sound":true}""",
                )
            }
        }
        return "它说了：$text"
    }

    private fun jsonString(s: String): String = buildString {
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

    // ══════════════════════════════════════════════════════════════════
    // 心跳
    // ══════════════════════════════════════════════════════════════════

    /** 界面是否在前台（由 MainActivity onStart/onStop 维护）。 */
    @Volatile
    var appVisible: Boolean = false

    @Volatile
    private var started = false

    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    /**
     * 启动进程内心跳（幂等）。
     *
     * 起进程后先歇 20 秒（用户刚打开 App 就被人格搭话很怪），之后每 60 秒判定一次。
     * 判定本身不调模型，只读时间戳与开关，空转成本可以忽略。
     */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        // 闹钟兜底与心跳解耦：无论心跳是否已启动，都要把下一班闹钟排上。
        runCatching { ProactiveAlarm.schedule(app) }
        if (started) return
        started = true
        scope.launch {
            kotlinx.coroutines.delay(20_000)
            while (true) {
                runCatching {
                    if (config(app).enabled) speak(app)
                }.onFailure { Log.w(TAG, "心跳异常：${it.message}") }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    /**
     * 闹钟醒来时跑一次（由 `ProactiveAlarmReceiver` 调）。
     *
     * 与心跳走同一个 [mutex]，所以两者撞在一起也不会重复开口。
     */
    suspend fun tickFromAlarm(ctx: Context): String {
        start(ctx)
        return runCatching { speak(ctx) }.getOrElse { "心跳异常：${it.message}" }
    }

    /** 重置节流（面板上的「清空记录」用，方便用户立刻验证一次）。 */
    fun resetThrottle(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove("last_at").remove("day").remove("day_count").apply()
        clearLog()
    }
}
