package com.seltran.net

import com.seltran.data.Autonomous
import com.seltran.hooks.HookEngine
import com.seltran.hooks.HookKind
import com.seltran.hooks.HookRule
import com.seltran.hooks.HookStore
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主动能力工具箱：`hooks`（事件钩子）+ `background_task`（后台长任务）。
 *
 * ## 为什么要给模型这两个工具
 * 用户说「把所有能让 AI 主动做的都做出来」，而"主动"这件事**用户是用嘴说的**：
 * 「到家提醒我拿快递」「电量低于 20% 就提醒我」「重要短信念给我听」。
 * 如果这些只能靠用户在设置页里手动配，模型永远是个被动应答器 ——
 * 它听懂了需求，却没有落地的动作。这两个工具就是那个动作。
 *
 * ## 为什么不拆成一堆工具
 * 沿用 `browser` 的结论：一次调用、一串动作、一次返回。钩子只有五个操作
 * （list/add/remove/toggle/log），没必要注册五个函数名把工具表撑大。
 */
object HookTools {

    const val HOOKS = "hooks"
    const val TASK = "background_task"

    private val OWNED = setOf(HOOKS, TASK)

    fun owns(name: String): Boolean = name in OWNED

    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", HOOKS)
                put(
                    "description",
                    "管理**事件钩子**：让 AI 在用户没问它的时候，因为手机上发生了某件事而主动做事。" +
                        "\n\n用户说「到家提醒我」「电量低了告诉我」「收到某人的消息就念给我」「每天早上八点总结通知」时用它，" +
                        "**不要**只是嘴上答应 —— 答应了却没有规则，等于什么都没做。" +
                        "\n\n【动作】" +
                        "\n· list：列出所有规则（含 id、启用状态、触发次数）。改/删之前先 list 拿 id。" +
                        "\n· add：新建。参数 kind + match + action，可选 name / payload / cooldown_min / allow_quiet。" +
                        "\n· remove{id} / toggle{id,enabled}：删除 / 启停。" +
                        "\n· log：最近触发记录（用户问「它到底有没有在工作」时看这个）。" +
                        "\n· status：各项权限是否就绪（没开通知监听的话，通知类规则永远不会触发，要如实告诉用户）。" +
                        "\n· test{id}：立刻触发一次，用来验证。" +
                        "\n\n【kind 与 match】" +
                        "\nsms=收到短信，match 是关键词（多个用 | 分隔，空=全部）；" +
                        "\nnotification=收到通知，match 是关键词；" +
                        "\nlocation_enter / location_exit=进入/离开某地，match 是「纬度,经度,半径米」；" +
                        "\nbattery_low=电量低，match 是阈值（如 20）；" +
                        "\ncharging / unplugged=插上/拔掉充电器；" +
                        "\nnetwork_wifi=连上 WiFi，match 可填 SSID；network_mobile=切移动数据；network_offline=断网；" +
                        "\nscreen_on / screen_off / unlock=亮屏/灭屏/解锁；" +
                        "\ntime=每天某个时刻，match 是「HH:mm」或「HH:mm-HH:mm」；" +
                        "\napp_foreground=打开某个应用，match 是包名（空=任意）。" +
                        "\n\n【action】" +
                        "\nspeak=让人格基于这件事主动说一句（默认，最自然）；" +
                        "\nnotify=直接发通知，payload 是正文；" +
                        "\nprompt=把 payload 当目标交给后台长任务执行（适合「看到这条短信就整理成提醒」这类要动手的）。" +
                        "\n\n【注意】" +
                        "\n· 位置类规则需要用户先授权定位；应用类需要开无障碍。加完要检查 status 并告知用户还差哪一项。" +
                        "\n· 冷却默认 30 分钟，别设成 0（会刷屏）。" +
                        "\n· 用户没说地点坐标时，先问一句具体位置，或者用 location_enter + 让他自己在设置里补坐标。",
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            put("enum", kotlinx.serialization.json.buildJsonArray {
                                listOf("list", "add", "remove", "toggle", "log", "status", "test").forEach {
                                    add(JsonPrimitive(it))
                                }
                            })
                            put("description", "要做什么")
                        }
                        putJsonObject("id") { put("type", "string"); put("description", "规则 id（remove/toggle/test 用）") }
                        putJsonObject("kind") { put("type", "string"); put("description", "事件类型，见上表") }
                        putJsonObject("match") { put("type", "string"); put("description", "条件，按 kind 解释") }
                        putJsonObject("act") { put("type", "string"); put("description", "speak / notify / prompt，默认 speak") }
                        putJsonObject("name") { put("type", "string"); put("description", "规则名（也是通知标题）") }
                        putJsonObject("payload") { put("type", "string"); put("description", "notify 的正文 / prompt 的目标") }
                        putJsonObject("cooldown_min") { put("type", "number"); put("description", "冷却分钟，默认 30") }
                        putJsonObject("allow_quiet") { put("type", "boolean"); put("description", "是否半夜也触发，默认 false") }
                        putJsonObject("enabled") { put("type", "boolean"); put("description", "toggle 用") }
                    }
                    put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("action")) })
                }
            }
        },
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", TASK)
                put(
                    "description",
                    "**后台长任务**：把一件需要很多步、可能很久的事交给后台执行，用户切走/锁屏/关界面都不会中断，" +
                        "进度显示在通知栏，做完会写成一条新对话并通知。" +
                        "\n\n什么时候用：用户说「你直接做完，中间不用问我」「可能要跑一会儿」「帮我把这些文件全整理一遍」。" +
                        "\n什么时候**不要**用：一两步就能答完的事（直接做就行）；需要用户中途确认的事（用 ask_user 或普通对话）。" +
                        "\n\n【动作】" +
                        "\n· start{instruction,title}：启动。instruction 要写清目标、范围、完成标准（后台没人可问，信息越全越好）。" +
                        "\n· list：正在跑/跑过的任务与状态。" +
                        "\n· cancel{id} / resume{id}：停止 / 继续（被系统中断或失败后）。" +
                        "\n· result{id}：看某个任务的结果。",
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            put("enum", kotlinx.serialization.json.buildJsonArray {
                                listOf("start", "list", "cancel", "resume", "result").forEach { add(JsonPrimitive(it)) }
                            })
                        }
                        putJsonObject("instruction") { put("type", "string"); put("description", "目标，写清范围与完成标准") }
                        putJsonObject("title") { put("type", "string"); put("description", "短标题，通知栏显示") }
                        putJsonObject("id") { put("type", "string"); put("description", "任务 id") }
                    }
                    put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("action")) })
                }
            }
        },
    )

    fun execute(ctx: android.content.Context, name: String, argsJson: String): String {
        val args = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject
        }.getOrNull() ?: JsonObject(emptyMap())

        // 🔴 用 lambda 而不是局部 fun：局部函数**不能当值传递**（Kotlin 只允许 `::fn` 或 lambda），
        //    写成 `fun str(...)` 再传给 hooks(...) 会得到 "Function invocation expected"。
        val str: (String) -> String = { k -> args[k]?.jsonPrimitive?.content.orEmpty() }
        val bool: (String, Boolean) -> Boolean = { k, d ->
            args[k]?.jsonPrimitive?.content?.let { it.equals("true", true) } ?: d
        }
        val int: (String, Int) -> Int = { k, d ->
            args[k]?.jsonPrimitive?.content?.toIntOrNull() ?: d
        }

        return if (name == TASK) task(ctx, str("action").ifBlank { "list" }, str, str("id"))
        else hooks(ctx, str("action").ifBlank { "list" }, str, bool, int)
    }

    // ── 钩子 ────────────────────────────────────────────────────

    private fun hooks(
        ctx: android.content.Context,
        action: String,
        str: (String) -> String,
        bool: (String, Boolean) -> Boolean,
        int: (String, Int) -> Int,
    ): String {
        return when (action) {
        "list" -> {
            val list = HookStore.all(ctx)
            if (list.isEmpty()) "还没有任何事件钩子。可以用 action=add 建一条。"
            else buildString {
                appendLine("现有 ${list.size} 条钩子：")
                list.forEach {
                    appendLine("· [${it.id}] ${if (it.enabled) "启用" else "停用"}｜${it.name.ifBlank { HookKind.label(it.kind) }}")
                    appendLine("   ${it.summary()}（已触发 ${it.fireCount} 次）")
                }
            }
        }

        "add" -> {
            val kind = str("kind")
            if (kind !in HookKind.ALL) {
                return "kind 不合法：$kind。可用：" + HookKind.ALL.joinToString("、")
            }
            val act = str("act").ifBlank { "speak" }.let { if (it == "action") "speak" else it }
            if (act !in listOf("speak", "notify", "prompt")) return "act 只能是 speak / notify / prompt"
            if (act == "prompt" && str("payload").isBlank()) return "act=prompt 时必须给 payload（后台要做什么）"
            val rule = HookRule(
                id = "h" + System.currentTimeMillis().toString(36),
                name = str("name").ifBlank { HookKind.label(kind) },
                enabled = true,
                kind = kind,
                match = str("match").trim(),
                action = act,
                payload = str("payload").trim(),
                cooldownMin = int("cooldown_min", 30).coerceIn(2, 1440),
                allowQuiet = bool("allow_quiet", false),
            )
            HookStore.add(ctx, rule)
            HookEngine.refresh(ctx)
            val ok = HookEngine.available(ctx, kind)
            buildString {
                appendLine("已创建：「${rule.name}」— ${rule.summary()}")
                appendLine("冷却 ${rule.cooldownMin} 分钟，${if (rule.allowQuiet) "半夜也触发" else "遵守静默时段"}。")
                if (!ok) {
                    append("⚠ 但这台手机上这类事件现在还收不到：${missingHint(ctx, kind)}。请让用户在设置›主动能力里开启。")
                } else {
                    append("这一类事件的权限已就绪，会立即生效。")
                }
            }
        }

        "remove" -> {
            val id = str("id")
            if (HookStore.all(ctx).none { it.id == id }) return "没有 id=$id 的钩子"
            HookStore.remove(ctx, id)
            HookEngine.refresh(ctx)
            "已删除 $id"
        }

        "toggle" -> {
            val id = str("id")
            if (HookStore.all(ctx).none { it.id == id }) return "没有 id=$id 的钩子"
            HookStore.setEnabled(ctx, id, bool("enabled", true))
            HookEngine.refresh(ctx)
            "已${if (bool("enabled", true)) "启用" else "停用"} $id"
        }

        "log" -> {
            val ev = HookStore.events(ctx)
            if (ev.isEmpty()) "还没有触发记录。"
            else buildString {
                appendLine("最近触发（${ev.size} 条）：")
                ev.take(12).forEach {
                    val t = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(it.at))
                    appendLine("· $t ${it.ruleName.ifBlank { HookKind.label(it.kind) }} — ${it.detail.take(50)} → ${it.result.take(60)}")
                }
            }
        }

        "status" -> {
            val s = HookEngine.status(ctx)
            buildString {
                appendLine("钩子权限：${HookEngine.statusText(ctx)}")
                appendLine("· 通知监听：" + if (s.notification) "已开" else "未开（通知类规则不会触发）")
                appendLine("· 短信权限：" + if (s.sms) "已给" else "未给")
                appendLine("· 定位：" + if (s.location) "已给" else "未给")
                appendLine("· 无障碍：" + if (s.accessibility) "已开" else "未开（应用类规则不会触发）")
                appendLine("· 电池优化：" + if (s.batteryOptIgnored) "已忽略" else "未忽略（息屏后可能被冻结）")
                append("规则数：${HookStore.all(ctx).size}")
            }
        }

        "test" -> {
            val r = HookStore.all(ctx).firstOrNull { it.id == str("id") }
                ?: return "没有 id=${str("id")} 的钩子（先 list）"
            HookEngine.test(ctx, r)
            "已触发「${r.name.ifBlank { HookKind.label(r.kind) }}」，稍等看记录或通知"
        }

        else -> "未知 action：$action（可用 list/add/remove/toggle/log/status/test）"
        }
    }

    private fun missingHint(ctx: android.content.Context, kind: String): String = when (kind) {
        HookKind.NOTIFICATION -> "需要「通知使用权」"
        HookKind.SMS -> "需要短信权限"
        HookKind.LOCATION_ENTER, HookKind.LOCATION_EXIT -> "需要定位权限"
        HookKind.APP_FOREGROUND -> "需要开启无障碍服务"
        else -> "权限不足"
    }

    // ── 长任务 ──────────────────────────────────────────────────

    private fun task(
        ctx: android.content.Context,
        action: String,
        str: (String) -> String,
        id: String,
    ): String {
        return when (action) {
        "start" -> {
            val ins = str("instruction")
            if (ins.isBlank()) return "instruction 是空的"
            Autonomous.start(ctx, ins, str("title").ifBlank { ins.take(16) }, "AI", "")
        }

        "list" -> {
            val list = Autonomous.all(ctx)
            if (list.isEmpty()) "还没有后台任务。"
            else buildString {
                appendLine("后台任务 ${list.size} 个：")
                list.take(10).forEach {
                    appendLine("· [${it.id}] ${it.title}｜${it.status}｜${it.steps.size} 步")
                    it.steps.lastOrNull()?.let { s -> appendLine("   $s") }
                }
            }
        }

        "cancel" -> Autonomous.cancel(ctx, id)

        "resume" -> Autonomous.resume(ctx, id)

        "result" -> {
            val t = Autonomous.all(ctx).firstOrNull { it.id == id } ?: return "没有 id=$id 的任务"
            buildString {
                appendLine("【${t.title}】${t.status}")
                appendLine("目标：${t.instruction.take(200)}")
                if (t.steps.isNotEmpty()) {
                    appendLine("过程：")
                    t.steps.forEach { appendLine("· ${it.take(120)}") }
                }
                appendLine("结果：")
                append(t.result.ifBlank { "（还没有结果）" })
            }
        }

        else -> "未知 action：$action（可用 start/list/cancel/resume/result）"
        }
    }
}
