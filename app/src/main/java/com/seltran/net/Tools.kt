package com.seltran.net

import com.seltran.data.LinuxBridge

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 内置可执行工具：模型通过 function calling 调用，客户端本地执行。 */
object Tools {

    /** 供 /chat/completions 的 tools 字段使用。 */
    fun definitionsJson(): kotlinx.serialization.json.JsonArray = buildJsonArray {
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "get_current_time")
                put("description", "获取用户设备当前的日期和时间")
                put("parameters", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "calculator")
                put("description", "精确计算数学表达式，支持 + - * / % ^ 和括号")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("expression", buildJsonObject {
                            put("type", "string")
                            put("description", "数学表达式，如 (3+4)*12/5")
                        })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("expression")) })
                })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "random_number")
                put("description", "生成 [min, max] 范围内的随机整数")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("min", buildJsonObject { put("type", "integer") })
                        put("max", buildJsonObject { put("type", "integer") })
                    })
                    put("required", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("min"))
                        add(kotlinx.serialization.json.JsonPrimitive("max"))
                    })
                })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "web_search")
                put("description", "联网网页搜索，返回带标题/链接/摘要的结果列表。用于查资料、新闻、技术文档、事实核实。中文查询质量最佳；英文查询可用。需要更新或具体网页内容时配合 linux 工具 busybox wget 抓取全文。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("query", buildJsonObject {
                            put("type", "string"); put("description", "搜索关键词（中文或英文）")
                        })
                        put("count", buildJsonObject {
                            put("type", "number"); put("description", "返回条数 1-10，默认 6")
                        })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("query")) })
                })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "ask_user")
                put("description", "向用户提问并等待回答（可视化询问：用户可以点选项或直接输入，答案作为结果回传给你，任务继续；需要展示图表/表格时用 html 参数）。执行任务遇到关键信息缺失、多种方案需要用户拍板、或操作有不可逆风险需要确认时使用——不要瞎猜参数，也不要不问就结束任务。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("question", buildJsonObject { put("type", "string"); put("description", "要问用户的问题（具体、可回答）") })
                        put("choices", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }); put("description", "可选：候选项（用户可点选），如 [\"方案A\",\"方案B\"]") })
                        put("html", buildJsonObject { put("type", "string"); put("description", "可选：富内容 HTML 片段（表格/图表/对比说明等），会显示在提问上方。不要写 <script>、不要引外部资源") })
                        put("kind", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("info")); add(kotlinx.serialization.json.JsonPrimitive("confirm")); add(kotlinx.serialization.json.JsonPrimitive("choose")); add(kotlinx.serialization.json.JsonPrimitive("rich")) }); put("description", "提问形态：info 说明 / confirm 确认 / choose 多选一 / rich 带富内容") })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("question")) })
                })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "linux")
                put("description", "操控手机上的 Linux 运行环境（proot 用户态隔离，无 root）。" +
                    "不要假设发行版、libc 或已装软件：动手前先自检环境——`uname -a`、`cat /etc/os-release`、`which bash python3 wget`，再按实际结果选 shell 语法与包管理器。" +
                    "若缺软件先尝试包管理器安装（需网络）；下载兜底用 busybox `wget`。" +
                    "AI 自主编排长程任务：run 启动后立即返回，用 poll 跟踪输出，用 wait 等退出，restart 硬中断。" +
                    "guest 的 / 即持久工作区（App 私有目录，重启保留）；写文件用 `echo 内容 > /a.txt`，读回用 `cat /a.txt`。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("action", buildJsonObject { put("type", "string"); put("description", "run=启动命令（立即返回）/ poll=查状态与输出 / wait=等退出（限时）/ restart=重建会话 / info=现场自检（so 加载通路、原生窗口、会话句柄、内存）") })
                        put("command", buildJsonObject { put("type", "string"); put("description", "run 时的命令（busybox ash 语法，POSIX 而非 bash），如 `ls /`、`echo hi > a.txt`、`wc -c a.txt`；支持引号包裹参数" ) })
                        put("timeout_secs", buildJsonObject { put("type", "number"); put("description", "wait 的最长等待秒数（默认 60，上限 600）" ) })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("action")) })
                })
            })
        })
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "seltranshell")
                put("description",
                    "SeltranShell：能直接操作 Android 系统本身的 shell（不 fork 进程、不联网）。" +
                    "三档能力，按需选：① action=run 进程内直调 Binder/AIDL（身份=本 App，看到的权限边界是真的，" +
                    "但 signature 级权限必被拒）；② action=exec 借 Shizuku / root / 无线调试 ADB 以 shell(2000) 或 root(0) " +
                    "身份跑真正的 shell 命令（要把事做成时用）；③ action=priv 查提权通道状态 / 补授宿主权限 / 权限自检。" +
                    "run 能读写 sysprop 与 settings 三表、dumpsys 任意服务、transact 任意 binder 方法、反射调 framework、" +
                    "注入 input、改分辨率/亮度/夜间模式、查权限与 AppOps、强停/启停/授权应用、查电池/温度/传感器/存储/网络/显示。" +
                    "与 linux 工具分工：linux 管文件与脚本（Alpine），本工具管 Android 系统本身。" +
                    "判断「设置表能不能写」只用 `diag write`（真写临时键→读回→删除）的实测结果，" +
                    "**不要**用权限位或权限数量推断 —— 实测存在「权限位 GRANTED 但 SettingsProvider 仍拒写」的机型。" +
                    "问「相机/麦克风/悬浮窗这类能力有没有权限」用 `perm faces`（按能力面列声明状态 + AppOps 操作码）；" +
                    "`perm self` 只列 manifest 已声明的权限，未声明 ≠ 被拒绝。" +
                    "遇到 SecurityException / permission denied **不要反复改参数重试**：先 priv channels 看通道，有通道就改用 exec。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("action", buildJsonObject {
                            put("type", "string")
                            put("description",
                                "run=执行引擎命令（默认）/ exec=经提权通道执行 shell 命令 / priv=通道与权限 / " +
                                "help=取某条命令完整用法 / list=列出全部命令")
                        })
                        put("command", buildJsonObject {
                            put("type", "string")
                            put("description",
                                "run：引擎命令行，如 `sysinfo`、`settings get global adb_enabled`、`dumpsys battery`、" +
                                "`diag write`（设置表真实写入测试）、`find battery health`（多关键字 AND）。" +
                                "exec：真正的 shell 命令行，如 `id`、`ls -l /data/local/tmp`、`pm list packages -3`。" +
                                "都支持引号与 `|` 管道、`;` 串联。不要用 watch / propwatch / death（长驻命令，会被拒绝）。")
                        })
                        put("name", buildJsonObject {
                            put("type", "string")
                            put("description",
                                "help 时=命令名（如 settings、binder、cmd）；" +
                                "priv 时=子命令：channels（通道状态）/ grant（补授宿主权限）/ perms（权限现状）/ check（自检）")
                        })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("action")) })
                })
            })
        })
        // ── 记忆：让 AI 自己往记忆库里写──
        // 没有它，「记忆库」只能靠用户手敲；有了它，对话里值得长期记住的事
        // （称呼、偏好、约定、踩过的坑）由它自己沉淀，用户只负责审阅与删改。
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "memory")
                put("description",
                    "记忆库读写。action=save 存一条值得长期记住的事实（用户偏好/称呼/双方约定/踩过的坑），" +
                    "不需要用户明确要求；action=search 检索；action=list 看全部。" +
                    "scope 决定存在哪一层：persona=当前人格卡私有（默认，别的卡看不到）；" +
                    "conversation=只在这个对话框可见；shared=所有对话和人格都看得到的共享记忆。" +
                    "不要存流水账和一次性的任务细节，只存以后还用得上的事实。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("action", buildJsonObject {
                            put("type", "string")
                            put("description", "save=存一条 / search=按关键词查 / list=列出全部")
                        })
                        put("title", buildJsonObject {
                            put("type", "string"); put("description", "save 时的短标题（可空，空则截取正文前 24 字）")
                        })
                        put("content", buildJsonObject {
                            put("type", "string"); put("description", "save 时的内容：一句完整、可独立成立的事实")
                        })
                        put("group", buildJsonObject {
                            put("type", "string"); put("description", "可选分组，如「偏好」「约定」")
                        })
                        put("tags", buildJsonObject {
                            put("type", "array"); put("items", buildJsonObject { put("type", "string") })
                            put("description", "可选标签")
                        })
                        put("query", buildJsonObject {
                            put("type", "string"); put("description", "search 时的关键词")
                        })
                        put("scope", buildJsonObject {
                            put("type", "string")
                            put("description", "记忆层：persona=当前人格卡私有 / conversation=本对话私有 / shared=全局共享。默认 persona")
                            put("enum", buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("persona"))
                                add(kotlinx.serialization.json.JsonPrimitive("conversation"))
                                add(kotlinx.serialization.json.JsonPrimitive("shared"))
                            })
                        })
                    })
                    put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("action")) })
                })
            })
        })
        // 在线更新（v1.0.0）：只查不装。用户问「有没有新版」时模型要能真的去查，
        // 而不是回一句"请到设置里看"。真正下载安装留在关于页（需用户自己确认安装弹窗）。
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "check_app_update")
                put("description", "检查本应用是否有新版本（查询 GitHub Releases）。只读：不下载、不安装，返回版本号、更新说明与下载地址。")
                put("parameters", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) })
            })
        })
        // ── 子 Agent 派发（2026-12-07）────────────────────────────────
        // 派发即返回：调用后可以**立刻结束你的回合**，子 Agent 在后台独立执行；
        // 完成时交付结果会自动写回对话（不会静默丢失）。也可以只把任务的**一部分**
        // 派出去（在 goal 里写清边界），你自己继续做另一部分，最后汇合。
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "delegate_task")
                put("description",
                    "把一个独立子任务派发给后台子 Agent 执行（派发立即返回，不阻塞你）。" +
                    "适合：可并行的独立子任务、耗时的调研/批量处理、你想先结束回合让用户早点看到进展的任务。" +
                    "你可以把整个任务派出去后结束回合，也可以只派一半（goal 里写清楚边界与分工），自己继续做另一半。" +
                    "子 Agent 拥有与你相同的全部工具，完成后把交付结果写回本对话；交付后用户还可以打开它的对话框继续追问。" +
                    "不要把「需要与用户即时来回确认」的活派出去；也不要派与当前任务完全无关的事。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("title", buildJsonObject {
                            put("type", "string"); put("description", "任务短标题（2-8 字，如「调研三家竞品定价」），用于卡片与对话框")
                        })
                        put("goal", buildJsonObject {
                            put("type", "string"); put("description", "完整任务描述：目标、边界（只做哪一部分）、交付要求（完成后输出什么）。写清楚独立可执行")
                        })
                    })
                    put("required", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("goal"))
                    })
                })
            })
        })
    }
    fun execute(name: String, argumentsJson: String): String = runCatching {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val args = json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) as kotlinx.serialization.json.JsonObject
        // 🔴 JsonNull 防御：模型显式传 "param":null 时旧代码会拿到字面量 "null"
        //    （kotlinx 的 JsonNull 是 JsonPrimitive 子类，content == "null"），
        //    工具就把字符串 "null" 当真实参数用。null 一律视为「未传」。
        fun str(key: String) = (args[key] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
        fun num(key: String): Double = (args[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
            ?: (args[key] as? kotlinx.serialization.json.JsonPrimitive)?.let {
                (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
            } ?: 0.0

        when (name) {
            "get_current_time" -> {
                val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss EEE", java.util.Locale.CHINA)
                "当前时间：${f.format(java.util.Date())}（设备时区）"
            }
            "calculator" -> {
                val expr = str("expression") ?: throw IllegalArgumentException("缺少 expression")
                val v = Calculator.eval(expr)
                val fmt = if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
                "计算结果：$expr = $fmt"
            }
            "random_number" -> {
                val min = num("min").toLong(); val max = num("max").toLong()
                "随机数（$min~$max）：${(min..max).random()}"
            }
            "linux" -> LinuxTool.run(str("action") ?: "run", str("command"), num("timeout_secs"))
            // SeltranShell：系统接口 shell（进程内直调 Binder/AIDL）+ 提权通道（Shizuku/root/无线ADB）。
            // 五个动作都要兜住参数缺失 —— 直接把 null 传下去会变成整条工具调用崩掉。
            "seltranshell" -> when (val act = (str("action") ?: "run").lowercase()) {
                "list" -> runCatching {
                    com.seltran.shell.kit.SeltranShellEngine.commandList()
                        .joinToString("\n") { (n, d) -> "  ${n.padEnd(14)} $d" }
                        .ifBlank { "（引擎未就绪：" + com.seltran.shell.kit.SeltranShellEngine.lastInitError + "）" }
                }.getOrElse { "列命令失败：${it.message}" }
                "help" -> {
                    val n = str("name")
                    if (n.isNullOrBlank()) "help 需要 name（命令名），如 name=settings"
                    else com.seltran.shell.kit.SeltranShellEngine.helpFor(n.trim())
                }
                "run" -> {
                    val c = str("command")
                    if (c.isNullOrBlank()) "run 需要 command，如 command=\"sysprop get ro.build.version.release\""
                    else com.seltran.shell.kit.SeltranShellEngine.runForAi(c)
                }
                // 以 shell(2000)/root(0) 身份执行：进程内命令被 uid 拒时的正路
                "exec" -> {
                    val c = str("command")
                    if (c.isNullOrBlank()) "exec 需要 command，如 command=\"id\" 或 command=\"ls -l /data/local/tmp\""
                    else com.seltran.shell.kit.SeltranShellEngine.execPrivilegedForAi(c)
                }
                "priv" -> when (val sub = (str("name") ?: "channels").lowercase()) {
                    "channels", "status" -> com.seltran.shell.kit.SeltranShellEngine.privilegeStatusForAi()
                    "grant" -> com.seltran.shell.kit.SeltranShellEngine.grantHostForAi()
                    "perms", "perm" -> com.seltran.shell.kit.SeltranShellEngine.hostPermissions()
                        .joinToString("\n") { r ->
                            (if (r.granted) "✔ " else "✘ ") + r.short + "  [" + r.how + "]" +
                                if (!r.granted && r.note.isNotBlank()) " — " + r.note else ""
                        }.ifBlank { "未取到权限表（Context 未注入）" }
                    "check" -> com.seltran.shell.kit.SeltranShellEngine.selfCheck()
                        .joinToString("\n") { p ->
                            (if (p.ok) "✔ " else "✘ ") + p.what + if (p.detail.isNotBlank()) " — " + p.detail else ""
                        }.ifBlank { "自检未返回结果" }
                    else -> "未知 priv 子命令：$sub（可用 channels / grant / perms / check）"
                }
                else -> "未知 action：$act（可用 run / exec / priv / help / list）"
            }
            "check_app_update" -> {
                val cur = com.seltran.BuildConfig.VERSION_NAME
                when (val r = kotlinx.coroutines.runBlocking { UpdateChecker.check(cur) }) {
                    is UpdateChecker.Result.UpToDate -> "当前 v${r.current} 已是最新版本。"
                    is UpdateChecker.Result.NoRelease -> "查询成功，但仓库暂无 Release（当前 v${r.current}）。"
                    is UpdateChecker.Result.Failed -> "检查失败：${r.reason}"
                    is UpdateChecker.Result.Available -> buildString {
                        val rel = r.release
                        append("发现新版本 ${rel.tag}（当前 v${r.current}）")
                        if (rel.dateText.isNotBlank()) append("，发布于 ${rel.dateText}")
                        append("\n安装包：${rel.sizeText}")
                        if (rel.apkUrl.isNotBlank()) append("\n下载：${rel.apkUrl}")
                        if (rel.pageUrl.isNotBlank()) append("\n发布页：${rel.pageUrl}")
                        if (rel.notes.isNotBlank()) append("\n\n更新说明：\n" + rel.notes.trim().take(1200))
                        append("\n\n提示用户可在「设置 › 关于 Seltran › 检查更新」里一键下载安装。")
                    }
                }
            }
            "web_search" -> WebSearch.search(
                str("query") ?: throw IllegalArgumentException("缺少 query"),
                (num("count").takeIf { it > 0 } ?: 6.0).toInt()
            )
            "ask_user" -> {
                val el = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson.ifBlank { "{}" })
                }.getOrNull() as? kotlinx.serialization.json.JsonObject
                val choices = (el?.get("choices") as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p !is kotlinx.serialization.json.JsonNull }?.content }
                    ?: emptyList()
                com.seltran.data.AskUserBridge.ask(
                    question = str("question") ?: throw IllegalArgumentException("缺少 question"),
                    choices = choices,
                    html = str("html").orEmpty(),
                    kind = (str("kind") ?: "info").lowercase(),
                )
            }
            "memory" -> when ((str("action") ?: "list").lowercase()) {
                "save" -> com.seltran.data.MemoryBridge.save(
                    title = str("title").orEmpty(),
                    content = str("content").orEmpty(),
                    tags = (runCatching {
                        val el = kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
                            .let { it as? kotlinx.serialization.json.JsonObject }?.get("tags")
                    }.getOrNull() as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p !is kotlinx.serialization.json.JsonNull }?.content }
                        ?: emptyList(),
                    group = str("group").orEmpty(),
                    scope = str("scope").orEmpty().ifBlank { "persona" },
                )
                "search" -> com.seltran.data.MemoryBridge.search(str("query").orEmpty())
                else -> com.seltran.data.MemoryBridge.search("")
            }
            else -> "未知工具：$name"
        }
    }.getOrElse { "工具执行出错：${it.message}" }
}

/**
 * 单工具 `linux`：完整操控内置 Linux（busybox + ARM64 二进制翻译引擎，进程内无 root 运行）。
 * AI 自主编排长程任务：action=run 启动命令立即返回（不阻塞长任务）→ poll 轮询输出与状态
 * → wait 等退出（限时）→ restart 硬中断重来。没有内置固定流程。
 */
object LinuxTool {

    private const val POLL_MS = 150L
    private const val MAX_OUTPUT_CHARS = 8000

    fun run(action: String, command: String?, timeoutSecs: Double?): String {
        return try {
            when (action) {
                "run" -> {
                    val cmd = command?.trim().takeUnless { it.isNullOrEmpty() }
                        ?: return "错误：run 需要 command（busybox 命令，如 `ls /rootfs`、`cat 文件`）"
                    val task = LinuxBridge.run(cmd)
                    when {
                        task == -3L -> "会话忙：上一个命令还在跑。先 poll 看状态，或 wait 等退出。"
                        // 失败必须带全文原因：只回一个 -10 等于让模型瞎猜（真机事故教训）。
                        task < 0 -> "启动失败（task=$task）\n" +
                            LinuxBridge.lastError.ifBlank { "（无详细原因，改用 action=info 看现场）" }
                        else -> {
                            // 短命令通常 <1s：等退出再返回（上限 5s），长任务立即返回让 AI poll
                            val deadline = System.currentTimeMillis() + 5000
                            var s = LinuxBridge.poll()
                            while (s.busy && System.currentTimeMillis() < deadline) {
                                Thread.sleep(100)
                                s = LinuxBridge.poll()
                            }
                            format(task, s)
                        }
                    }
                }
                "poll" -> {
                    val s = LinuxBridge.poll()
                    if (!s.busy && s.exit == null) "会话空闲：还没有任务在跑。"
                    else format(0, s)
                }
                "wait" -> {
                    val timeout = ((timeoutSecs ?: 60.0).coerceIn(1.0, 600.0) * 1000).toLong()
                    val deadline = System.currentTimeMillis() + timeout
                    var s = LinuxBridge.poll()
                    while (s.busy && System.currentTimeMillis() < deadline) {
                        Thread.sleep(POLL_MS)
                        s = LinuxBridge.poll()
                    }
                    if (s.busy) "仍在运行（等待超时 ${timeout / 1000}s）。继续用 poll 跟踪。" else format(0, s)
                }
                "restart" -> if (LinuxBridge.restart()) "会话已重建（硬中断，一切清空）。"
                    else "重建失败\n" + LinuxBridge.lastError.ifBlank { "（无详细原因，改用 action=info 看现场）" }
                // 现场自检：so 加载通路 / 原生窗口 / 会话句柄 / 内存。真机出问题时先跑这个。
                "info", "diag" -> LinuxBridge.diag()
                else -> "未知 action：$action（可用：run / poll / wait / restart / info）"
            }
        } catch (e: Throwable) {
            val st = if (e is OutOfMemoryError || e is StackOverflowError)
                "\n" + e.stackTraceToString().take(3000) + "\n" + LinuxBridge.diagHeap() else ""
            "linux 工具出错：${e::class.simpleName} ${e.message}$st"
        }
    }

    private fun format(task: Long, s: LinuxBridge.State): String {
        val head = if (task > 0) "任务 $task 已启动。" else ""
        // 措辞很重要：「已退出」会让人以为会话死了，其实只是上一条命令跑完了。
        val status = if (s.busy) "状态：运行中" else "状态：空闲（上一条命令 exit code=${s.exit}）"
        // 终端序列（颜色/光标控制等）对模型无意义，剥离后再给文本
        val text = stripAnsi(s.output)
        val body = when {
            text.isNotBlank() ->
                if (text.length > MAX_OUTPUT_CHARS) "…[截断，仅显示末尾 ${MAX_OUTPUT_CHARS} 字符]\n" + text.takeLast(MAX_OUTPUT_CHARS)
                else text
            s.outputLen > 0 -> "（输出缓冲有 ${s.outputLen} 字节，但解不出可显示文本——可能全是控制序列/二进制；终端页可见）"
            else -> "（无输出；命令可能只做了重定向/副作用，exit code=${s.exit}）"
        }
        return "[ch-linux build v1.9.11 | ${com.seltran.data.NativeLib.summary()}]\n$head\n$status\n输出（stdout 与 stderr 合并）:\n$body"
    }

    /** 剥离 ANSI/VT100 转义序列：CSI 序列、OSC 及其他 ESC 引导的控制序列。 */
    private fun stripAnsi(s: String): String = s
        .replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), "")   // CSI（颜色、光标等）
        .replace(Regex("\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)"), "") // OSC
        .replace(Regex("\u001B[@-_]"), "")                    // 其余单字符转义
        .replace("\r", "")
}

/** 递归下降算术表达式求值（+ - * / % ^ 和括号），无外部依赖。 */
object Calculator {
    fun eval(expr: String): Double {
        val s = expr.replace(Regex("\\s+"), "")
        val p = Parser(s)
        val v = p.parseExpr()
        if (p.pos < s.length) throw IllegalArgumentException("无法解析的表达式：$expr")
        return v
    }

    private class Parser(val s: String) {
        var pos = 0
        fun peek() = if (pos < s.length) s[pos] else '\u0000'

        fun parseExpr(): Double {
            var v = parseTerm()
            while (peek() == '+' || peek() == '-') {
                val op = s[pos++]; val r = parseTerm()
                v = if (op == '+') v + r else v - r
            }
            return v
        }

        fun parseTerm(): Double {
            var v = parsePow()
            while (peek() == '*' || peek() == '/' || peek() == '%') {
                val op = s[pos++]; val r = parsePow()
                v = when (op) { '*' -> v * r; '/' -> v / r; else -> v % r }
            }
            return v
        }

        fun parsePow(): Double {
            val base = parseUnary()
            if (peek() == '^') { pos++; val e = parsePow(); return Math.pow(base, e) }
            return base
        }

        fun parseUnary(): Double {
            if (peek() == '-') { pos++; return -parseUnary() }
            if (peek() == '+') { pos++; return parseUnary() }
            return parseAtom()
        }

        fun parseAtom(): Double {
            if (peek() == '(') {
                pos++
                val v = parseExpr()
                if (peek() != ')') throw IllegalArgumentException("缺少右括号")
                pos++
                return v
            }
            val start = pos
            while (peek().isDigit() || peek() == '.') pos++
            if (start == pos) throw IllegalArgumentException("位置 $pos 处无法解析")
            return s.substring(start, pos).toDouble()
        }
    }
}
