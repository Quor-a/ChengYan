package com.seltran.net

import android.content.Context
import com.seltran.auto.schedule.AutomationScheduler
import com.seltran.auto.schedule.AutomationTask
import com.seltran.auto.schedule.AutomationTaskStore
import com.seltran.auto.wf.data.RunStore
import com.seltran.auto.wf.data.WorkflowRepository
import com.seltran.auto.wf.data.model.Workflow
import com.seltran.auto.wf.executor.WorkflowEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 自动化工具：**定时任务** + **工作流**。
 * 这一组能力的语义：
 *  - 定时：once / recurring（RFC5545 RRULE）/ 结束日期 / 目标会话 / 到点让 AI 真执行；
 *  - 工作流：图引擎（顺序 / 条件 / 多路 / 循环 / 并行 / onError 恢复）+ 变量 + 运行历史。
 * 与浏览器工具一样，这里**不按动作拆工具**：定时任务天然是「一条记录一次创建」，
 * 工作流是「一个 JSON 一次创建 + 一个 id 一次点燃」，所以工具数与能力数一一对应，
 * 不需要 `schedule_create_daily` / `schedule_create_weekly` 这种排列组合。
 * 🔴 与 唯一的实现差异：`task_scheduler` 用 WorkManager 排程
 *    且多数自动化动作（点击/滑动/输入）在后台根本没有可执行环境，属于半残接口。
 *    这里把它接到**同一套 AlarmManager + 任务存储**上，`task_type` 决定动作怎么落地
 *    （AI 指令 / 启动应用 / 截图），语义一样但每条都能真的跑起来。
 */
object AutomationTools {

    const val SCHEDULE_TASK = "schedule_task"
    const val LIST_SCHEDULED = "list_scheduled_tasks"
    const val DELETE_SCHEDULED = "delete_scheduled_task"
    const val TASK_SCHEDULER = "task_scheduler"
    const val WF_CREATE = "wf_create"
    const val WF_TRIGGER = "wf_trigger"
    const val WF_STATUS = "wf_run_status"
    const val WF_RUN = "workflow_run"

    private val OWNED = setOf(
        SCHEDULE_TASK, LIST_SCHEDULED, DELETE_SCHEDULED, TASK_SCHEDULER,
        WF_CREATE, WF_TRIGGER, WF_STATUS, WF_RUN,
    )

    fun owns(name: String): Boolean = name in OWNED

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    // ══════════════════════════════════════════════════════════════
    // 定义
    // ══════════════════════════════════════════════════════════════

    fun definitionsJson(): List<JsonElement> = listOf(
        fn(
            SCHEDULE_TASK,
            "创建一条定时任务/自动化提醒。到点会发通知；若给了 prompt，还会**真的在会话里让 AI 执行这条指令**，" +
                "执行完补发「已完成」通知。用户说「每天早上 8 点提醒我…」「明天下午 3 点帮我查…」就用它。\n" +
                "两种排法：\n" +
                "· 一次性：scheduleType=\"once\" + scheduledAt=\"2026-07-27 09:30\"\n" +
                "· 重复：scheduleType=\"recurring\" + rrule=\"FREQ=DAILY\" / \"FREQ=WEEKLY;BYDAY=MO,WE,FR\" / " +
                "\"FREQ=MONTHLY;BYMONTHDAY=1\" / \"FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1\"，可加 INTERVAL=2\n" +
                "可选 endAt=\"2026-08-01\" 到这天后自动停止重复。\n" +
                "只给了旧的 hour/minute/repeatType 时会被自动换算成 rrule（老调用方式仍然能用）。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("title") { put("type", "string"); put("description", "任务标题（用户一眼能认出的名字）") }
                    putJsonObject("prompt") {
                        put("type", "string")
                        put("description", "到点写进会话、交给 AI 执行的指令；留空则只发通知")
                    }
                    putJsonObject("scheduleType") {
                        put("type", "string")
                        putJsonArray("enum") { add(JsonPrimitive("once")); add(JsonPrimitive("recurring")) }
                        put("description", "once=仅一次，recurring=重复")
                    }
                    putJsonObject("scheduledAt") {
                        put("type", "string")
                        put("description", "本地时间 yyyy-MM-dd HH:mm；once 必填，recurring 可作起始锚点")
                    }
                    putJsonObject("rrule") {
                        put("type", "string")
                        put("description", "RFC5545 重复规则，如 FREQ=DAILY / FREQ=WEEKLY;BYDAY=MO,WE,FR")
                    }
                    putJsonObject("endAt") {
                        put("type", "string")
                        put("description", "重复任务结束日期 yyyy-MM-dd（可选，留空=永久重复）")
                    }
                    putJsonObject("cwds") {
                        put("type", "string")
                        put("description", "目标会话 id（可选，留空=当前/最近会话）")
                    }
                    putJsonObject("autoNew") {
                        put("type", "boolean")
                        put("description", "true=每次触发自动新建独立会话（与 cwds 二选一）")
                    }
                    putJsonObject("time") {
                        put("type", "string")
                        put("description", "重复任务的触发时刻 HH:mm（如 08:00）。不填默认 08:00；" +
                            "写成 0-23 的 hour 也可以。用户说「每天 8 点」「每周一 9 点半」时一定要给")
                    }
                    putJsonObject("hour") { put("type", "integer"); put("description", "小时 0-23（重复任务的时刻；旧式兼容）") }
                    putJsonObject("minute") { put("type", "integer"); put("description", "分钟 0-59（旧式兼容）") }
                    putJsonObject("repeatType") {
                        put("type", "string")
                        put("description", "旧式重复类型 ONCE/DAILY/WEEKLY/BIWEEKLY/MONTHLY/YEARLY（兼容用）")
                    }
                    putJsonObject("dayOfWeek") { put("type", "integer"); put("description", "周几 1-7（旧式 WEEKLY 用）") }
                    putJsonObject("dayOfMonth") { put("type", "integer"); put("description", "几号 1-31（旧式用）") }
                    putJsonObject("month") { put("type", "integer"); put("description", "几月 1-12（旧式用）") }
                }
                putJsonArray("required") { add(JsonPrimitive("title")) }
            },
        ),
        fn(
            LIST_SCHEDULED,
            "列出所有定时任务（含启用状态、重复规则、下次触发时间、任务 id）。改/删任务前先用它拿 id。",
            buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        ),
        fn(
            DELETE_SCHEDULED,
            "删除一条定时任务并取消它的闹钟。参数 {id}（id 从 list_scheduled_tasks 拿）。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("id") { put("type", "string"); put("description", "要删除的任务 id") }
                }
                putJsonArray("required") { add(JsonPrimitive("id")) }
            },
        ),
        fn(
            TASK_SCHEDULER,
            "定时任务调度器（任务级管理：启停、暂停、恢复、查看状态）。\n" +
                "action：start/stop（总开关）、status（统计）、create（建任务）、cancel（删）、" +
                "pause（暂停=停排但保留）、resume（恢复）、list/list_running/list_pending。\n" +
                "create 时 task_type 决定到点做什么：AI=把 instruction 交给 AI 执行；" +
                "APP_LAUNCH=直接启动 package 指定的应用；SCREENSHOT=让 AI 截图保存；CUSTOM 同 AI。\n" +
                "schedule_type：once（delay_ms 后一次）/ recurring（interval_ms 或 cron_expression 重复）。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("action") { put("type", "string"); put("description", "start|stop|status|create|cancel|pause|resume|list|list_running|list_pending") }
                    putJsonObject("task_name") { put("type", "string"); put("description", "任务名称（create 必填）") }
                    putJsonObject("task_type") { put("type", "string"); put("description", "AI|APP_LAUNCH|SCREENSHOT|UI_AUTOMATION|DATA_EXTRACTION|CUSTOM") }
                    putJsonObject("instruction") { put("type", "string"); put("description", "task_type=AI/CUSTOM 时到点要执行的指令") }
                    putJsonObject("package") { put("type", "string"); put("description", "task_type=APP_LAUNCH 时要启动的应用包名") }
                    putJsonObject("schedule_type") { put("type", "string"); put("description", "once|recurring|cron") }
                    putJsonObject("delay_ms") { put("type", "integer"); put("description", "once：多少毫秒后执行（默认 60000）") }
                    putJsonObject("interval_ms") { put("type", "integer"); put("description", "recurring：间隔毫秒（默认 3600000）") }
                    putJsonObject("cron_expression") { put("type", "string"); put("description", "cron：分 时 日 月 周（5 段）") }
                    putJsonObject("task_id") { put("type", "string"); put("description", "cancel/pause/resume 用") }
                }
                putJsonArray("required") { add(JsonPrimitive("action")) }
            },
        ),
        fn(
            WF_CREATE,
            "创建（同名覆盖）一个工作流。参数 json 为工作流定义，结构：" +
                "{name, trigger(manual|time|event), schedule, enabled, variables:[{name,default}], start, " +
                "nodes:[{id,type,params,next,onError,branches,children}]}。\n" +
                "参数既可平铺在节点上，也可收进 params 对象（两种都认）。参数里用 ${'$'}{变量名} 引变量，" +
                "运行中还自动有 ${'$'}{last}（上一节点结果）、${'$'}{http_body}、${'$'}{http_status}。\n" +
                "【动作节点】\n" +
                "· http{url,method,headers,body,out?}：跑完自动写 ${'$'}{last}/${'$'}{http_body}/${'$'}{http_status}，" +
                "写 out 可再存个别名。4xx/5xx 的正文也能读到。\n" +
                "· note{text} / wait{ms} / open_app{package} / broadcast{action,extras,ordered} / " +
                "notify{title,body} / file{path,mode,content,out?}\n" +
                "· open_media{target} / play_media{target} / capture_photo{path}\n" +
                "· ai{prompt,system?,temperature?,maxTokens?,out?}：用对话页同一份模型配置，回复写 out 与 ${'$'}{last}。\n" +
                "· extract{op:regex|json|substring|concat|random, text?, pattern|path|start|len|parts|sep|min|max, out?}：" +
                "text 留空时**自动取上一节点结果**（http 之后可直接抽正文）；op=regex 必须给 pattern。\n" +
                "· exec{mode:js|tool, tool?, args?, code?, out?}：tool 调已注册工具（如 browser），js 走端侧沙箱。\n" +
                "【控制流节点：连线写错就不干活，务必照下面写】\n" +
                "· condition{expr}：branches{\"true\":\"<id>\",\"false\":\"<id>\"}。\n" +
                "· switch{value}：branches{\"某个取值\":\"<id>\",\"default\":\"<id>\"}。\n" +
                "· loop{mode:\"count\"|\"while\", count:N（count 模式必填，别名 times）, while:\"表达式\"（while 模式必填，用 ${'$'}{loop} 表示当前轮次，如 loop < 5）, max?:N}：" +
                "循环体用 branches{\"body\":\"<首节点id>\"} 或 children:[\"<首节点id>\"]，退出用 branches{\"exit\":\"<id>\"} 或 next；" +
                "循环体末节点可以不写 next。**只写 next 不写 branches.body 等于没有循环体**，运行会报错中止。\n" +
                "· parallel{children:[\"<id>\",\"<id>\"]}：并发扇出，汇聚看 next。\n" +
                "终点节点不要写 next（写 null 会被当成字符串 \"null\"，宁可整个字段不写）。\n" +
                "trigger：manual=只能手动/AI 点燃；time=schedule 写 \"daily:08:30\" 或 \"interval:30m\" 或 \"cron:30 8 * * *\"；" +
                "event=schedule 写 boot/user_present/screen_on/screen_off/connectivity。\n" +
                "返回工作流 id（wf_<name>），之后用 wf_trigger 跑。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("json") { put("type", "string"); put("description", "工作流定义 JSON 字符串") }
                }
                putJsonArray("required") { add(JsonPrimitive("json")) }
            },
        ),
        fn(
            WF_TRIGGER,
            "点燃（异步执行）一个已存在的工作流，返回 runId；用 wf_run_status 查进度与日志。参数 id 或 name 二选一。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("id") { put("type", "string"); put("description", "工作流 id（wf_<name>）") }
                    putJsonObject("name") { put("type", "string"); put("description", "工作流名（按名找 id）") }
                }
            },
        ),
        fn(
            WF_STATUS,
            "查询某次工作流运行的实时状态与日志尾部。参数 runId（wf_trigger 返回值）。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("runId") { put("type", "string"); put("description", "运行 id") }
                }
                putJsonArray("required") { add(JsonPrimitive("runId")) }
            },
        ),
        fn(
            WF_RUN,
            "**多步工具编排**：把多个已注册工具串成一条流水线，支持变量、条件、循环、遍历、超时与错误处理。" +
                "参数 {\"vars\":{初始变量},\"steps\":[...]}。\n" +
                "· 工具步：{tool, args(可用 {{var}}/{{last}}/{{i}}/{{item}}), save_as, " +
                "if_contains, if_not_contains, if_eq:\"var==值\", if_ne, repeat:N(1-50), " +
                "for_each:[...]或\"{{var}}\", timeout_ms(≤300000), on_error:\"continue|abort\"}\n" +
                "· 赋值步：{set:\"变量名\", value:\"支持 {{占位符}}\"}\n" +
                "· 抽值步：{extract:regex|json|substring|concat|random, from, pattern, path, start, end, value, length, save_as}\n" +
                "例：先用 web_search 搜索，再用 browser 打开第一条结果，最后把正文存进变量。",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("vars") { put("type", "object"); put("description", "初始变量表（可选）") }
                    putJsonObject("steps") { put("type", "array"); put("description", "步骤数组"); put("items", buildJsonObject { put("type", "object") }) }
                }
                putJsonArray("required") { add(JsonPrimitive("steps")) }
            },
        ),
    )

    /** 快速组一条 function 定义（省掉每处重复的 type/function 包装）。 */
    private fun fn(name: String, desc: String, parameters: kotlinx.serialization.json.JsonObject): JsonElement =
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", name)
                put("description", desc)
                put("parameters", parameters)
            }
        }

    // ══════════════════════════════════════════════════════════════
    // 执行
    // ══════════════════════════════════════════════════════════════

    suspend fun execute(ctx: Context, name: String, argumentsJson: String): ToolOutcome {
        com.seltran.auto.AutomationBoot.init(ctx)
        val out = when (name) {
            SCHEDULE_TASK -> scheduleTask(ctx, argumentsJson)
            LIST_SCHEDULED -> listScheduled(ctx)
            DELETE_SCHEDULED -> deleteScheduled(ctx, argumentsJson)
            TASK_SCHEDULER -> taskScheduler(ctx, argumentsJson)
            WF_CREATE -> wfCreate(argumentsJson)
            WF_TRIGGER -> wfTrigger(argumentsJson)
            WF_STATUS -> wfStatus(argumentsJson)
            WF_RUN -> workflowRun(ctx, argumentsJson)
            else -> "未知自动化工具：$name"
        }
        return ToolOutcome(out)
    }

    // ── 定时任务 ──────────────────────────────────────────────

    private fun scheduleTask(ctx: Context, argumentsJson: String): String {
        val jo = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val title = jo.optString("title", "")
        if (title.isBlank()) return "title 不能为空"
        val scheduleType = jo.optString(
            "scheduleType",
            if (jo.optString("rrule", "").isNotBlank()) "recurring" else "once",
        ).lowercase()
        val content = jo.optString("prompt", jo.optString("content", ""))
        val cwds = jo.optString("cwds", "").trim()
        val autoNew = jo.optBoolean("autoNew", false)

        // rrule：优先用新字段；否则用旧式 hour/minute/repeatType 换算
        val rrule = jo.optString("rrule", "").trim().ifBlank {
            val rt = jo.optString("repeatType", "")
            if (rt.isNotBlank()) {
                AutomationScheduler.rruleFromLegacy(
                    jo.optInt("hour", 8), jo.optInt("minute", 0), rt,
                    jo.optInt("dayOfWeek", 1), jo.optInt("dayOfMonth", 1), jo.optInt("month", 1),
                )
            } else ""
        }

        // scheduledAt：优先用新字段；否则按类型兜底构造
        val scheduledAt = jo.optString("scheduledAt", "").trim().ifBlank {
            if (scheduleType == "once") {
                val h = jo.optInt("hour", -1)
                val m = jo.optInt("minute", -1)
                if (h in 0..23 && m in 0..59) {
                    val c = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, h)
                        set(Calendar.MINUTE, m)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    fmt.format(Date(c.timeInMillis))
                } else ""
            } else {
                // 🔴 重复任务也必须带时刻：RRULE 只说"多久一次"，"几点"由锚点承载。
                //    之前这里直接写"现在"，于是「每天早上 8 点提醒我」会被建成
                //    "在你说话的那一刻每天重复" —— 闹钟永远不在 8 点响。
                val h = jo.optString("time", "").substringBefore(":").toIntOrNull()
                    ?: jo.optInt("hour", -1)
                val m = jo.optString("time", "").substringAfter(":", "").toIntOrNull()
                    ?: jo.optInt("minute", -1)
                val c = Calendar.getInstance()
                if (h in 0..23) c.set(Calendar.HOUR_OF_DAY, h)
                if (m in 0..59) c.set(Calendar.MINUTE, m)
                c.set(Calendar.SECOND, 0)
                c.set(Calendar.MILLISECOND, 0)
                fmt.format(Date(c.timeInMillis))
            }
        }

        if (scheduleType == "once" && scheduledAt.isBlank()) {
            return "scheduleType=once 时必须提供 scheduledAt（或 hour/minute）"
        }

        val task = AutomationTask(
            id = UUID.randomUUID().toString(),
            title = title,
            content = content,
            scheduleType = scheduleType,
            scheduledAt = scheduledAt,
            rrule = rrule,
            cwds = cwds,
            autoNew = autoNew,
            enabled = true,
            endAt = if (scheduleType == "recurring") jo.optString("endAt", "").trim() else "",
        )
        AutomationTaskStore.addOrUpdate(ctx, task)
        AutomationScheduler.ensureChannel(ctx)
        AutomationScheduler.schedule(ctx, task)
        val next = AutomationScheduler.nextTriggerTime(task)
        val nextStr = next?.let { fmt.format(Date(it)) } ?: "（无法计算，请检查时间格式）"
        val ruleStr = if (scheduleType == "once") "一次性 @ $scheduledAt"
        else (AutomationScheduler.humanRrule(rrule).takeIf { it.isNotBlank() } ?: rrule) +
            scheduledAt.substringAfter(" ", "").takeIf { it.contains(":") }?.let { " $it" }.orEmpty()
        return "已创建定时任务「$title」（$ruleStr，下次触发 $nextStr${if (content.isNotBlank()) "，到点会让 AI 执行指令" else "，只发通知"}）"
    }

    private fun listScheduled(ctx: Context): String {
        val tasks = AutomationTaskStore.load(ctx)
        if (tasks.isEmpty()) return "当前没有定时任务"
        val sb = StringBuilder("定时任务列表（共 ${tasks.size} 条）：\n")
        tasks.forEachIndexed { i, t ->
            sb.append("${i + 1}. [${if (t.enabled) "启用" else "暂停"}] ${t.title}")
            if (t.scheduleType == "once") sb.append(" · 一次性 @ ${t.scheduledAt}")
            else sb.append(" · ${AutomationScheduler.humanRrule(t.rrule).takeIf { it.isNotBlank() } ?: t.rrule}")
            val next = AutomationScheduler.nextTriggerTime(t)
            if (next != null) sb.append(" · 下次 ${fmt.format(Date(next))}")
            if (t.content.isNotBlank()) sb.append(" | 指令:${t.content}")
            if (t.cwds.isNotBlank()) sb.append(" | 会话:${t.cwds}")
            if (t.autoNew) sb.append(" | 每次新建会话")
            sb.append(" | id=${t.id}\n")
        }
        return sb.toString()
    }

    private fun deleteScheduled(ctx: Context, argumentsJson: String): String {
        val jo = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val id = jo.optString("id", "")
        if (id.isBlank()) return "id 不能为空"
        val tasks = AutomationTaskStore.load(ctx)
        val task = tasks.find { it.id == id } ?: return "未找到 id=$id 的任务"
        AutomationScheduler.cancel(ctx, id)
        AutomationTaskStore.remove(ctx, id)
        return "已删除定时任务「${task.title}」"
    }

    /**
     * 调度器管理（`task_scheduler`）。
     * 与 [scheduleTask] 共用同一份存储与同一套 AlarmManager，所以这里建的任务
     * 在「定时任务」界面里同样能看到、能编辑、能暂停 —— 两套入口不会各存一份。
     */
    private fun taskScheduler(ctx: Context, argumentsJson: String): String {
        val jo = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val action = jo.optString("action", "status")
        return when (action) {
            "start" -> {
                AutomationScheduler.scheduleAll(ctx)
                "任务调度器已启动（已按存储重排全部启用任务）"
            }
            "stop" -> {
                AutomationTaskStore.load(ctx).forEach { AutomationScheduler.cancel(ctx, it.id) }
                "任务调度器已停止（全部闹钟已取消，任务记录保留；resume 可恢复）"
            }
            "status" -> {
                val list = AutomationTaskStore.load(ctx)
                buildString {
                    append("任务调度器状态:\n")
                    append("启用任务: ${list.count { it.enabled }}\n")
                    append("暂停任务: ${list.count { !it.enabled }}\n")
                    append("一次性: ${list.count { it.scheduleType == "once" }}\n")
                    append("重复: ${list.count { it.scheduleType != "once" }}\n")
                    val withContent = list.count { it.content.isNotBlank() }
                    append("会触发 AI 执行的任务: $withContent")
                }
            }
            "create" -> {
                val taskName = jo.optString("task_name", "").ifBlank { "新任务" }
                val taskType = jo.optString("task_type", "AI").uppercase()
                val scheduleType = jo.optString("schedule_type", "once").lowercase()
                val pkg = jo.optString("package", "").trim()
                val instruction = jo.optString("instruction", "").trim()
                // 动作落地：三种真实可执行的目标
                val content = when (taskType) {
                    "APP_LAUNCH" -> if (pkg.isBlank()) "" else
                        "帮我启动应用 $pkg（包名）。启动失败就告诉我为什么。"
                    "SCREENSHOT" -> "截一张当前屏幕并保存，然后告诉我存到哪了。"
                    "AI", "CUSTOM", "UI_AUTOMATION", "DATA_EXTRACTION" ->
                        instruction.ifBlank { "执行任务：$taskName" }
                    else -> instruction
                }
                val (st, at, rr) = when (scheduleType) {
                    "recurring" -> {
                        val iv = jo.optLong("interval_ms", 3_600_000L).coerceAtLeast(60_000L)
                        val mins = (iv / 60_000L).toInt().coerceAtLeast(1)
                        // 统一折成 RRULE：能整除一天就是每天，否则按「每 N 天」近似并在结果里说明
                        if (mins >= 1440 && mins % 1440 == 0) Triple("recurring", "", "FREQ=DAILY;INTERVAL=${mins / 1440}")
                        else if (mins < 1440) Triple("recurring", "", "FREQ=MINUTELY;INTERVAL=$mins")
                        else Triple("recurring", "", "FREQ=DAILY")
                    }
                    "cron" -> {
                        val cron = jo.optString("cron_expression", "0 * * * *").trim()
                        Triple("recurring", "", cronToRrule(cron))
                    }
                    else -> {
                        val delay = jo.optLong("delay_ms", 60_000L).coerceAtLeast(1_000L)
                        Triple("once", fmt.format(Date(System.currentTimeMillis() + delay)), "")
                    }
                }
                val task = AutomationTask(
                    id = UUID.randomUUID().toString(),
                    title = taskName,
                    content = content,
                    scheduleType = st,
                    scheduledAt = at,
                    rrule = rr,
                    enabled = true,
                )
                AutomationTaskStore.addOrUpdate(ctx, task)
                AutomationScheduler.ensureChannel(ctx)
                AutomationScheduler.schedule(ctx, task)
                val next = AutomationScheduler.nextTriggerTime(task)
                val when_ = next?.let { fmt.format(Date(it)) } ?: "（无法计算）"
                "任务创建成功。id=${task.id}\n名称=$taskName 类型=$taskType 调度=$scheduleType\n" +
                    "规则=${if (st == "once") "一次性 @ $at" else AutomationScheduler.humanRrule(rr)}\n下次执行=$when_"
            }
            "cancel" -> {
                val id = jo.optString("task_id", "")
                if (id.isBlank()) return "task_id 不能为空"
                val t = AutomationTaskStore.load(ctx).find { it.id == id } ?: return "任务不存在: $id"
                AutomationScheduler.cancel(ctx, id)
                AutomationTaskStore.remove(ctx, id)
                "任务已取消并删除：${t.title}"
            }
            "pause" -> {
                val id = jo.optString("task_id", "")
                if (id.isBlank()) return "task_id 不能为空"
                val t = AutomationTaskStore.load(ctx).find { it.id == id } ?: return "任务不存在: $id"
                AutomationTaskStore.addOrUpdate(ctx, t.copy(enabled = false))
                AutomationScheduler.cancel(ctx, id)
                "任务已暂停：${t.title}（记录保留，resume 可恢复）"
            }
            "resume" -> {
                val id = jo.optString("task_id", "")
                if (id.isBlank()) return "task_id 不能为空"
                val t = AutomationTaskStore.load(ctx).find { it.id == id } ?: return "任务不存在: $id"
                val on = t.copy(enabled = true)
                AutomationTaskStore.addOrUpdate(ctx, on)
                AutomationScheduler.schedule(ctx, on)
                "任务已恢复：${on.title}"
            }
            "list", "list_pending", "list_running" -> {
                val list = AutomationTaskStore.load(ctx).let {
                    if (action == "list_pending") it.filter { t -> t.enabled } else it
                }
                if (list.isEmpty()) "没有任务" else buildString {
                    append("任务列表（${list.size}）：\n")
                    list.forEachIndexed { i, t ->
                        append("${i + 1}. ${t.title}｜${if (t.enabled) "启用" else "暂停"}｜")
                        append(if (t.scheduleType == "once") "一次性 ${t.scheduledAt}" else AutomationScheduler.humanRrule(t.rrule))
                        append("｜id=${t.id}\n")
                    }
                }
            }
            else -> "未知操作: $action"
        }
    }

    /** 5 段 cron → 尽量等价的 RRULE（分 时 日 月 周）。 */
    private fun cronToRrule(cron: String): String {
        val f = cron.split(Regex("\\s+"))
        if (f.size != 5) return "FREQ=HOURLY"
        val (min, hour, dom, _mon, dow) = f
        val stepMin = min.removePrefix("*/").toIntOrNull()?.takeIf { min.startsWith("*/") }
        // 周字段最常用：把 0/7=周日 的写法换成 BYDAY
        val days = dow.split(",").mapNotNull { it.trim().toIntOrNull() }
            .mapNotNull {
                when (it % 7) {
                    0 -> "SU"; 1 -> "MO"; 2 -> "TU"; 3 -> "WE"; 4 -> "TH"; 5 -> "FR"; else -> "SA"
                }
            }
        if (dow != "*" && dow != "?" && days.isNotEmpty()) {
            return "FREQ=WEEKLY;BYDAY=${days.joinToString(",")}"
        }
        if (dom != "*" && dom != "?") return "FREQ=MONTHLY;BYMONTHDAY=$dom"
        if (stepMin != null) return if (stepMin >= 60) "FREQ=HOURLY;INTERVAL=${stepMin / 60}" else "FREQ=MINUTELY;INTERVAL=$stepMin"
        if (hour != "*" && min != "*") {
            // 固定时刻 → 每天同一时刻（锚点由 scheduledAt/当前时间定）
            return "FREQ=DAILY"
        }
        return "FREQ=DAILY"
    }

    // ── 工作流 ──────────────────────────────────────────────

    private fun wfCreate(argumentsJson: String): String {
        return try {
            val arg = JSONObject(argumentsJson)
            val raw = arg.optString("json").takeIf { it.isNotBlank() } ?: argumentsJson
            val o = JSONObject(raw)
            val name = o.optString("name").ifBlank { arg.optString("name").ifBlank { "untitled" } }
            val id = o.optString("id").ifBlank { "wf_$name" }
            o.put("id", id)
            o.put("name", name)
            val wf = Workflow.fromJson(o)
            WorkflowRepository.upsert(wf)
            "已创建工作流 id=$id name=${wf.name} 节点数=${wf.nodes.size} 起始节点=${wf.start}"
        } catch (e: Exception) {
            "wf_create 失败: ${e.message}"
        }
    }

    private fun wfTrigger(argumentsJson: String): String {
        return try {
            val arg = JSONObject(argumentsJson)
            val wfId = when {
                arg.optString("id").isNotBlank() -> arg.optString("id")
                arg.optString("name").isNotBlank() -> {
                    val n = arg.optString("name")
                    WorkflowRepository.getAll().firstOrNull { it.name == n }?.id ?: "wf_$n"
                }
                else -> ""
            }.takeIf { it.isNotBlank() } ?: return "wf_trigger 失败：缺少 id 或 name"
            val wf = WorkflowRepository.get(wfId)
                ?: return "wf_trigger 失败：找不到工作流 $wfId（请先用 wf_create 创建）"
            if (!wf.enabled) return "wf_trigger 失败：工作流 $wfId 已停用"
            val runId = WorkflowEngine.run(wfId, emptyMap())
            "已点燃工作流 $wfId，runId=$runId（用 wf_run_status 查询进度与结果）"
        } catch (e: Exception) {
            "wf_trigger 失败: ${e.message}"
        }
    }

    private fun wfStatus(argumentsJson: String): String {
        return try {
            val arg = JSONObject(argumentsJson)
            val runId = arg.optString("runId").takeIf { it.isNotBlank() }
                ?: return "wf_run_status 失败：缺少 runId"
            val rec = RunStore.get(runId)
                ?: return "wf_run_status 失败：找不到运行记录 $runId（runId 错误或记录已被清理）"
            val tail = rec.log.lines().filter { it.isNotBlank() }.takeLast(15).joinToString("\n")
            "工作流「${rec.wfName}」运行状态=${rec.status}\n${if (tail.isBlank()) "(暂无日志)" else tail}"
        } catch (e: Exception) {
            "wf_run_status 失败: ${e.message}"
        }
    }

    /**
     * 多步工具编排（`workflow_run`）。
     * 与「工作流图画布」是两条不同的东西，别混：
     * - 这里 = 一条**线性的**步骤流水线，用占位符传值，适合「搜→开→读→存」这种一次成型的活；
     * - 画布 = 有分支/循环/并行的图，适合长期跑、能定时触发的流程。
     */
    private suspend fun workflowRun(ctx: Context, argumentsJson: String): String {
        val jo = runCatching { JSONObject(argumentsJson) }.getOrElse { JSONObject() }
        val steps = jo.optJSONArray("steps") ?: return "缺少 steps 数组"
        val vars = mutableMapOf<String, String>()
        jo.optJSONObject("vars")?.let { v -> v.keys().forEach { vars[it] = v.optString(it) } }
        val sb = StringBuilder()
        var last = ""
        var overallOk = true
        val placeholder = Regex("""\{\{(\w+)\}\}""")
        val cfg = runCatching {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.seltran.data.SettingsStore(ctx).config.first()
            }
        }.getOrNull()

        fun resolve(template: String, item: String = "", idx: Int = -1): String =
            placeholder.replace(template) { m ->
                when (val k = m.groupValues[1]) {
                    "last" -> last
                    "i" -> if (idx >= 0) idx.toString() else ""
                    "item" -> item
                    else -> vars[k] ?: ""
                }
            }

        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue

            // 赋值步
            if (step.has("set")) {
                val key = step.optString("set")
                val value = resolve(step.optString("value", ""))
                vars[key] = value
                sb.append("步骤${i + 1} [set $key = ${value.take(200)}]\n")
                continue
            }

            // 抽值步
            if (step.has("extract")) {
                val mode = step.optString("extract")
                val src = resolve(step.optString("from", "{{last}}"))
                val saveAs = step.optString("save_as", "")
                val out = when (mode) {
                    "regex" -> {
                        val m = runCatching {
                            Regex(step.optString("pattern", ""), setOf(RegexOption.DOT_MATCHES_ALL)).find(src)
                        }.getOrNull()
                        m?.groupValues?.let { if (it.size > 1) it[1] else it.getOrNull(0) ?: "" } ?: ""
                    }
                    "json" -> runCatching {
                        var cur: Any? = JSONObject(src)
                        step.optString("path", "").split('.').filter { it.isNotBlank() }.forEach { k ->
                            val c: Any? = cur
                            cur = when (c) {
                                is JSONObject -> c.opt(k)
                                is JSONArray -> c.opt(k.toIntOrNull() ?: 0)
                                else -> null
                            }
                        }
                        cur?.toString() ?: ""
                    }.getOrDefault("")
                    "substring" -> {
                        val start = step.optInt("start", 0).coerceAtLeast(0).coerceAtMost(src.length)
                        val end = step.optInt("end", -1)
                        if (end in start..src.length) src.substring(start, end) else src.substring(start)
                    }
                    "concat" -> resolve(step.optString("value", ""))
                    "random" -> {
                        val len = step.optInt("length", 8).coerceIn(1, 64)
                        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
                        (1..len).joinToString("") { chars.random().toString() }
                    }
                    else -> ""
                }
                if (saveAs.isNotBlank()) vars[saveAs] = out
                last = out
                sb.append("步骤${i + 1} [extract $mode${if (saveAs.isNotBlank()) " → $saveAs" else ""}]：${out.take(300)}\n")
                continue
            }

            val toolName = step.optString("tool", "")

            // 条件跳过
            val ifc = step.optString("if_contains", "")
            val ifnc = step.optString("if_not_contains", "")
            if (ifc.isNotBlank() && !last.contains(ifc)) {
                sb.append("步骤${i + 1} [$toolName] 跳过（last 不含「$ifc」）\n"); continue
            }
            if (ifnc.isNotBlank() && last.contains(ifnc)) {
                sb.append("步骤${i + 1} [$toolName] 跳过（last 含「$ifnc」）\n"); continue
            }
            val ifeq = step.optString("if_eq", "")
            if (ifeq.isNotBlank()) {
                val parts = ifeq.split("==", limit = 2)
                val vk = (parts.getOrNull(0) ?: "").trim()
                val vv = (parts.getOrNull(1) ?: "").trim()
                if (vars[vk]?.trim() != vv) {
                    sb.append("步骤${i + 1} [$toolName] 跳过（{{$vk}}≠$vv）\n"); continue
                }
            }
            val ifne = step.optString("if_ne", "")
            if (ifne.isNotBlank()) {
                val parts = ifne.split("!=", limit = 2)
                val vk = (parts.getOrNull(0) ?: "").trim()
                val vv = (parts.getOrNull(1) ?: "").trim()
                if (vars[vk]?.trim() == vv) {
                    sb.append("步骤${i + 1} [$toolName] 跳过（{{$vk}}==$vv）\n"); continue
                }
            }

            if (!ToolCatalog.defs(ctx).any { it.name == toolName }) {
                sb.append("步骤${i + 1} 未知工具：$toolName\n"); overallOk = false; continue
            }

            val argsTemplate = step.optJSONObject("args")?.toString() ?: "{}"
            val saveAs = step.optString("save_as", "")
            val timeout = step.optInt("timeout_ms", 0).coerceIn(0, 300000)
            val onError = step.optString("on_error", "continue")
            val rep = step.optInt("repeat", 1).coerceIn(1, 50)

            // 遍历集：for_each 优先，否则按 repeat 固定次数
            val forEachRaw = step.opt("for_each")
            val items: List<String> = when {
                forEachRaw is JSONArray -> (0 until forEachRaw.length()).map { forEachRaw.optString(it) }
                forEachRaw is String && forEachRaw.startsWith("{{") -> {
                    val vn = forEachRaw.removeSurrounding("{{", "}}").trim()
                    vars[vn]?.let { runCatching { JSONArray(it) }.getOrNull() }
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
                }
                forEachRaw is String ->
                    runCatching { JSONArray(forEachRaw) }.getOrNull()
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: listOf(forEachRaw)
                else -> emptyList()
            }

            var stepOut = ""
            val iterCount = if (items.isNotEmpty()) items.size else rep
            var aborted = false
            for (r in 0 until iterCount) {
                val item = if (items.isNotEmpty()) items[r] else ""
                val args = resolve(argsTemplate, item = item, idx = r)
                stepOut = callTool(ctx, toolName, args, timeout, cfg)
                last = stepOut
                if (stepOut.startsWith("❌")) {
                    sb.append(
                        "❌ 步骤${i + 1} [$toolName]${if (items.isNotEmpty()) " item$r" else if (rep > 1) " #$r" else ""} " +
                            "失败：${stepOut.take(500)}\n",
                    )
                    overallOk = false
                    if (onError == "abort") {
                        aborted = true; break
                    }
                }
            }
            if (aborted) {
                sb.append("工作流在步骤${i + 1} 中止（on_error=abort）\n"); overallOk = false; break
            }
            if (saveAs.isNotBlank()) vars[saveAs] = stepOut
            sb.append(
                "✅ 步骤${i + 1} [$toolName]${if (items.isNotEmpty()) " ×${items.size}" else if (rep > 1) " ×$rep" else ""}" +
                    "${if (saveAs.isNotBlank()) " → $saveAs" else ""}：\n${stepOut.take(4000)}\n\n",
            )
        }

        sb.insert(0, if (overallOk) "工作流完成（共 ${steps.length()} 步）\n\n" else "工作流存在失败步骤\n\n")
        if (vars.isNotEmpty()) {
            sb.append("\n最终变量：\n")
            vars.forEach { (k, v) -> sb.append("  $k = ${v.take(300)}\n") }
        }
        return sb.toString().trim()
    }

    /** 带超时地同步调用工具（超时用独立线程 + join 实现，best-effort）。 */
    private suspend fun callTool(
        ctx: Context,
        name: String,
        args: String,
        timeoutMs: Int,
        cfg: com.seltran.data.ModelConfig?,
    ): String {
        if (timeoutMs <= 0) {
            return runCatching { ToolDispatch.execute(ctx, name, args, cfg).result }
                .getOrElse { "❌ 执行异常：${it.message}" }
        }
        val result = AtomicReference("")
        val done = AtomicBoolean(false)
        val t = Thread {
            runCatching {
                kotlinx.coroutines.runBlocking { ToolDispatch.execute(ctx, name, args, cfg).result }
            }.onFailure { result.set("❌ 执行异常：${it.message}") }
            done.set(true)
        }
        t.start()
        t.join(timeoutMs.toLong())
        return if (done.get()) result.get() else "❌ 步骤超时（>${timeoutMs}ms）"
    }
}
