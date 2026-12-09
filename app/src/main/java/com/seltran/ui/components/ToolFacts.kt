package com.seltran.ui.components

/*
 * 工具调用「事实提取」—— 把一次工具调用拆成可直接展示的结构化事实：
 *   · 调的是哪个工具、属于哪个模块（内置 / 手机 / 语音 / 脚本匣 / MCP / 连接器…）
 *   · 这个工具有没有界面产物（卡片 / 询问 / 图片 / 子任务卡 / 语音 / 浏览器 / 文档 / 截图）
 *   · 执行的功能（动词化，不是工具名）
 *   · 涉及哪些文件：每个文件做了什么（写入/追加/读取/删除/新建目录/列出/下载/生成）、
 *     多少字节、能不能点开、是图片还是文档还是网页
 *   · 写入几个、删除几个、一共写了多少字节 —— 可数的真数字
 *   · 请求类工具的方法 + URL、关键指标（状态码 / 耗时 / 条数 / 退出码）
 *
 * 三条硬规矩（都是踩过的坑）：
 *
 * 1. **结构化优先，文本兜底。**
 *    工具执行时能拿到真实字节数（ByteArray.size / File.length()），把它随
 *    `ToolCallInfo.filesJson` 一起落盘；文本里那点「已写入 x（120 字符）」只当兜底。
 *    老消息没有 filesJson → 走文本解析，展示不会因为升级而变空。
 *
 * 2. **操作类型必须看 action，不能看工具名。**
 *    旧实现按工具名猜类别（`phone_files` / `workspace` → 一律「读取文件」），于是
 *    写了 3 个文件，汇总行说的是「读取了 3 个文件」。现在一律由 action 决定 op。
 *
 * 3. **宁可少一条事实，也不编。**
 *    认不出就不加；解析失败永远返回可用对象，绝不抛异常。
 */

import com.seltran.data.FileOp
import org.json.JSONArray
import org.json.JSONObject

/* ==================== 文件种类 ==================== */

/** 文件种类 —— 决定图标、决定用哪个打开器、决定「能不能在应用内看」。 */
enum class FileKind(val label: String) {
    IMAGE("图片"),
    VIDEO("视频"),
    AUDIO("音频"),
    PDF("PDF"),
    DOC("文档"),
    SHEET("表格"),
    SLIDE("演示"),
    HTML("网页"),
    TEXT("文本"),
    CODE("代码"),
    ARCHIVE("压缩包"),
    OTHER("文件");

    val media: Boolean get() = this == IMAGE || this == VIDEO || this == AUDIO

    /** 应用内能否直接看（走 AttachmentViewer / 网页预览），否则只能交给外部 App。 */
    val viewableInApp: Boolean
        get() = this != ARCHIVE && this != OTHER
}

fun fileKindOf(pathOrName: String): FileKind {
    val ext = pathOrName.substringAfterLast('/', "").substringAfterLast('.', "")
        .substringBefore('?').lowercase()
    return when (ext) {
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg", "ico" -> FileKind.IMAGE
        "mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v" -> FileKind.VIDEO
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" -> FileKind.AUDIO
        "pdf" -> FileKind.PDF
        "doc", "docx", "rtf", "odt", "pages" -> FileKind.DOC
        "xls", "xlsx", "csv", "tsv", "ods", "numbers" -> FileKind.SHEET
        "ppt", "pptx", "odp", "key" -> FileKind.SLIDE
        "html", "htm", "xhtml", "mhtml" -> FileKind.HTML
        "md", "markdown", "txt", "log", "ini", "conf", "yaml", "yml", "toml" -> FileKind.TEXT
        "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "css", "scss", "json", "xml",
        "sh", "c", "h", "cpp", "hpp", "go", "rs", "swift", "sql", "gradle" -> FileKind.CODE
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk", "sbox" -> FileKind.ARCHIVE
        else -> FileKind.OTHER
    }
}

/** 人类可读体积。0 / 负数 → 空串（不知道就别编一个 0 B 出来）。 */
fun humanBytes(n: Long): String {
    if (n <= 0L) return ""
    if (n < 1024) return "$n B"
    val kb = n / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}

/* ==================== 工具有没有界面 ==================== */

/**
 * 一次调用会**在对话里长出什么界面**。
 *
 * 这是用户问的「调用的工具有没有组件 / UI / 界面」：同一个工具名下面，
 * `ask_user` 会弹询问卡、`image_gen` 出图、`delegate_task` 生成子 Agent 卡，
 * 而 `calculator` 什么都不长。活动行据此挂一个小徽标，一眼能看出「这次有东西可看」。
 */
enum class ToolUiKind(val label: String, val hint: String) {
    NONE("", ""),
    CARD("卡片", "在对话里渲染结构化卡片"),
    ASK("询问", "弹出可视化询问卡，等你点选或输入"),
    IMAGE("图片", "产出图片，可直接点开看大图"),
    VIDEO("视频", "产出视频，可直接播放"),
    SUBAGENT("子任务", "生成子 Agent 卡，可进去看它的执行过程"),
    VOICE("语音", "走语音通道播报，不占正文"),
    BROWSER("浏览器", "在内置浏览器里打开页面"),
    DOC("文档", "产出文档文件，可点开看真实排版"),
    SHOT("截图", "抓取屏幕画面，图会回到对话里"),
}

fun toolUiKindOf(toolName: String): ToolUiKind = when (toolName.trim()) {
    "ask_user" -> ToolUiKind.ASK
    "delegate_task" -> ToolUiKind.SUBAGENT
    "image_gen", "vision" -> ToolUiKind.IMAGE
    "video_gen" -> ToolUiKind.VIDEO
    "speak" -> ToolUiKind.VOICE
    "browser" -> ToolUiKind.BROWSER
    "write_document" -> ToolUiKind.DOC
    "screenshot", "enable_screen_capture", "phone_screen" -> ToolUiKind.SHOT
    else -> ToolUiKind.NONE
}

/* ==================== 工具属于哪个模块 ==================== */

/**
 * 工具来源的中文名。
 *
 * `sourceId` 来自 `ToolCallInfo.source`（新记录由 `ToolCatalog` 落盘）；
 * 老记录没有它，就按工具名推断 —— 推断结果和 ToolCatalog 的注册分组保持一致，
 * 否则同一条工具在两处显示成两个来源，用户只会更困惑。
 */
fun toolSourceLabel(toolName: String, sourceId: String = ""): String {
    // 少数工具在注册表里挂在「视觉」组（write_document 跟 image_gen 同一来源），
    // 但用户看到的应该是「文档」——这一层按名字纠正，比改注册表安全。
    when (toolName.trim()) {
        "write_document" -> return "文档"
        "speak" -> return "语音"
    }
    val id = sourceId.ifBlank {
        when {
            toolName.startsWith("phone_") -> "phone"
            toolName.startsWith("mcp_") -> "mcp"
            toolName.startsWith("conn_") -> "conn"
            toolName == "speak" -> "voice"
            toolName == "browser" -> "browser"
            toolName == "seltranbox" || toolName == "SeltranBox" -> "scriptbox"
            toolName == "kaleidobox" -> "kaleido"
            toolName in setOf(
                "screenshot", "vision", "image_gen", "video_gen",
                "write_document", "enable_screen_capture", "screen_capture_status",
            ) -> "media"
            toolName in setOf(
                "schedule_task", "list_scheduled_tasks", "delete_scheduled_task",
                "task_scheduler", "workflow_run", "wf_create", "wf_trigger", "wf_run_status",
            ) -> "auto"
            else -> "builtin"
        }
    }
    return when {
        id.startsWith("mcp_") || id == "mcp" -> "MCP"
        id.startsWith("conn_") || id == "conn" -> "连接器"
        id == "phone" -> "手机"
        id == "media" -> "视觉"
        id == "voice" -> "语音"
        id == "browser" -> "浏览器"
        id == "auto" -> "自动化"
        id == "scriptbox" -> "脚本匣"
        id == "kaleido" -> "工具包"
        id == "plugin" -> "插件"
        else -> "内置"
    }
}

/* ==================== 事实模型 ==================== */

/** 一个涉及的文件。 */
data class FileFact(
    /** 展示用路径（原样，不美化）。 */
    val path: String,
    /** 做了什么（中文，直接上屏）：写入 / 追加 / 读取 / 删除 / 新建目录 / 列出 / 下载 / 生成 */
    val op: String,
    /** 机器可判的操作键：write / append / read / delete / mkdir / list / move / download / generate / other */
    val opKey: String = "other",
    /** 文件种类（决定图标与打开方式）。 */
    val kind: FileKind = fileKindOf(path),
    /** 真实字节数；未知 = 0。 */
    val bytes: Long = 0,
    /** 文本字符数；未知 = 0。 */
    val chars: Long = 0,
    /** 是否能解析为本机真实文件（可点击打开）。 */
    val openable: Boolean = true,
    /** 是否目录。 */
    val dir: Boolean = false,
) {
    /** 体积标签："12.3 KB" / "345 字符" / ""。两者都有就都标（写入工具两者是不同的事实）。 */
    val sizeLabel: String
        get() = when {
            bytes > 0 && chars > 0 -> "${humanBytes(bytes)} / $chars 字符"
            bytes > 0 -> humanBytes(bytes)
            chars > 0 -> "$chars 字符"
            else -> ""
        }
}

/** 一次工具调用的结构化事实。 */
data class ToolFacts(
    val toolName: String,
    /** 执行的功能，如「写入文件」「联网搜索」「截取屏幕」。 */
    val verb: String,
    /** 来源中文名：内置 / 手机 / 语音 / 脚本匣 / MCP / 连接器… */
    val source: String = "内置",
    /** 这次调用会长出什么界面。 */
    val uiKind: ToolUiKind = ToolUiKind.NONE,
    /** 参数键值（已按可读顺序排好，值做过截断）。 */
    val params: List<Pair<String, String>> = emptyList(),
    /** 涉及的文件。 */
    val files: List<FileFact> = emptyList(),
    /** 请求类工具："GET https://example.com" */
    val requestLine: String = "",
    /** 关键指标：状态 / 耗时 / 字节 / 条数 … */
    val metrics: List<Pair<String, String>> = emptyList(),
    /** 图片产物（base64 或 uri）。 */
    val images: List<String> = emptyList(),
) {
    /* ---- 可数的事实：用户问的「写入了几个、删了几个、写了多少」 ---- */

    val written: Int get() = files.count { it.opKey == "write" }
    val appended: Int get() = files.count { it.opKey == "append" }
    val deleted: Int get() = files.count { it.opKey == "delete" }
    val readCount: Int get() = files.count { it.opKey == "read" }
    val madeDirs: Int get() = files.count { it.opKey == "mkdir" }
    val downloaded: Int get() = files.count { it.opKey == "download" }
    val generated: Int get() = files.count { it.opKey == "generate" }

    /** 写入的总字节数（只算真的有字节的写入）。 */
    val bytesWritten: Long get() = files.filter { it.opKey == "write" || it.opKey == "generate" || it.opKey == "download" }.sumOf { it.bytes }

    /** 写入 / 删除 / 读取… 的计数行，例如「写入 2 · 删除 1 · 共 24.3 KB」。空 = 没有文件动作。 */
    val countLine: String
        get() = buildList {
            if (written > 0) add("写入 $written")
            if (appended > 0) add("追加 $appended")
            if (generated > 0) add("生成 $generated")
            if (downloaded > 0) add("下载 $downloaded")
            if (deleted > 0) add("删除 $deleted")
            if (readCount > 0) add("读取 $readCount")
            if (madeDirs > 0) add("新建目录 $madeDirs")
            if (bytesWritten > 0) add("共 ${humanBytes(bytesWritten)}")
        }.joinToString(" · ")

    /** 活动流收起态的副行：一行讲清「干了什么、涉及谁、多少」。 */
    val summaryLine: String
        get() = buildList {
            if (requestLine.isNotBlank()) add(requestLine)
            if (files.isNotEmpty()) {
                files.take(2).forEach { f ->
                    add(
                        buildString {
                            append(f.op).append(' ').append(shortPath(f.path))
                            if (f.sizeLabel.isNotBlank()) append(" · ").append(f.sizeLabel)
                        }
                    )
                }
                if (files.size > 2) {
                    val c = countLine
                    add("等 ${files.size} 个文件" + if (c.isNotBlank()) "（$c）" else "")
                }
            } else {
                countLine.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            metrics.take(if (files.isEmpty()) 3 else 1).forEach { (k, v) -> add("$k $v") }
        }.joinToString(" · ")

    /** 是否值得在详情里单独开「涉及文件」区块。 */
    val hasFiles: Boolean get() = files.isNotEmpty()

    /** 是否值得单独开「请求」区块。 */
    val hasRequest: Boolean get() = requestLine.isNotBlank()

    /** 是否有界面产物（决定详情里要不要开「界面」区块）。 */
    val hasUi: Boolean get() = uiKind != ToolUiKind.NONE
}

private fun shortPath(p: String): String {
    if (p.length <= 34) return p
    return "…" + p.takeLast(26)
}

/* ==================== 值截断（详情里不能被一个 8000 字符的参数刷屏） ==================== */

private const val VALUE_MAX = 220

private fun clipValue(v: String): String {
    val one = v.replace("\r", "").replace("\n", " ⏎ ").trim()
    return if (one.length > VALUE_MAX) one.take(VALUE_MAX) + " …（共 ${one.length} 字符）" else one
}

/* ==================== 操作类型（唯一权威：action，不是工具名） ==================== */

/**
 * `action` 参数 → 操作键。
 *
 * 为什么必须这么判：`workspace` / `phone_files` / `seltranbox` 都是「一个工具多动作」，
 * 按名字给类别只能一刀切成「文件」，写和删就分不开了 —— 这正是旧版汇总行
 * 「写入了 3 个文件」显示成「读取了 3 个文件」的原因。
 */
fun actionOpOf(toolName: String, argsJson: String): String {
    val o = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrNull()
    val action = (o?.optString("action")?.takeIf { it.isNotBlank() }
        ?: o?.optString("op")?.takeIf { it.isNotBlank() }
        ?: o?.optString("do")?.takeIf { it.isNotBlank() }
        ?: "").lowercase()
    val n = toolName.trim()

    // 只有「文件类工具」的 action 才代表文件操作。
    // 🔴 反例（真踩过）：`memory` 的 action 也叫 save —— 若不加这道闸，一次
    //    「记住这件事」会被判成 write，汇总行于是显示「写入了 1 个文件」，
    //    可它根本没碰文件系统。名字不像文件工具的一律按 other 处理。
    val fileCapable = n == "workspace" || n == "phone_files" || n.endsWith("_files") ||
        n == "seltranbox" || n == "SeltranBox" || n == "write_document" ||
        n == "browser" || n == "kaleidobox"

    // 脚本匣：action 直接是 files.write / files.read / …
    if (action.startsWith("files.")) {
        return when (action.removePrefix("files.")) {
            "write", "writebinary" -> if (o?.optString("append") == "true") "append" else "write"
            "read", "readbinary", "info" -> "read"
            "delete" -> "delete"
            "mkdir" -> "mkdir"
            "list" -> "list"
            "move" -> "move"
            else -> "other"
        }
    }
    if (n == "write_document") return "generate"
    if (!fileCapable) return "other"

    val a = when (action) {
        "save_downloads", "app_write", "save", "create" -> "write"
        "app_read", "cat", "load" -> "read"
        "rm", "remove" -> "delete"
        "ls" -> "list"
        "rename" -> "move"
        else -> action
    }
    if (a in setOf("write", "append", "read", "delete", "mkdir", "list", "move", "download", "generate")) return a
    if (n == "browser" && a == "download") return "download"
    // 有 content 的「写」是绝大多数写文件工具的通用形状
    if (o != null && o.has("content") && !o.isNull("content")) return "write"
    return "other"
}

/** 操作键 → 中文标签（直接上屏）。 */
fun opLabelOf(opKey: String): String = when (opKey) {
    "write" -> "写入"
    "append" -> "追加"
    "read" -> "读取"
    "delete" -> "删除"
    "mkdir" -> "新建目录"
    "list" -> "列出"
    "move" -> "移动"
    "download" -> "下载"
    "generate" -> "生成"
    else -> "涉及"
}

/* ==================== 动词化：工具名 + 参数 →「执行的功能」 ==================== */

/** 已知工具 → 功能描述。没命中就退回「调用工具」。 */
fun toolVerbOf(toolName: String, argsJson: String): String {
    val o = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrNull()
    val action = o?.optString("action")?.takeIf { it.isNotBlank() }
        ?: o?.optString("op")?.takeIf { it.isNotBlank() }
        ?: ""
    val n = toolName.trim()
    val a = action.lowercase()
    val op = actionOpOf(toolName, argsJson)

    // 明确动作优先（同一工具的不同动作干的事完全不同）
    if (n == "workspace" || n == "phone_files" || n.endsWith("_files")) {
        return when (op) {
            "write" -> "写入文件"
            "append" -> "追加写入文件"
            "read" -> "读取文件"
            "delete" -> "删除文件"
            "list" -> "列出文件"
            "move" -> "移动文件"
            "mkdir" -> "创建目录"
            else -> "文件操作"
        }
    }
    return when {
        n == "web_search" -> "联网搜索"
        n == "browser" -> when (a) {
            "open", "" -> "打开网页"
            "click" -> "点击页面元素"
            "type", "press" -> "页面输入"
            "read" -> "读取网页内容"
            "links" -> "提取网页链接"
            "forms" -> "读取网页表单"
            "js" -> "执行页面脚本"
            "screenshot" -> "截取网页画面"
            "download" -> "下载文件"
            "scroll" -> "滚动页面"
            "back", "forward", "reload" -> "浏览器导航"
            "tab" -> "管理标签页"
            "net" -> "查网络状态"
            else -> "浏览器操作"
        }
        n == "screenshot" -> "截取屏幕"
        n == "image_gen" -> "生成图片"
        n == "video_gen" -> "生成视频"
        n == "speak" -> "语音朗读"
        n == "notify" -> "发送通知"
        n == "write_document" -> "生成文档"
        n == "memory" -> when (a) {
            "search" -> "搜索记忆"
            "add", "save", "write" -> "写入记忆"
            "delete", "remove" -> "删除记忆"
            "list" -> "列出记忆"
            else -> "记忆操作"
        }
        n == "calculator" -> "数值计算"
        n == "get_current_time" -> "获取时间"
        n == "random_number" -> "生成随机数"
        n == "ask_user" -> "向你提问"
        n == "delegate_task" -> "委派子任务"
        n == "linux" || n == "seltranshell" || n == "adb_shell" -> when (a) {
            "exec", "run", "shell", "" -> "运行命令"
            "poll", "wait" -> "跟踪命令输出"
            "info" -> "环境自检"
            else -> "终端操作"
        }
        n.startsWith("phone_") -> when {
            n.contains("contact") -> "读写联系人"
            n.contains("sms") -> "收发短信"
            n.contains("call") -> "通话记录"
            n.contains("calendar") -> "读写日历"
            n.contains("alarm") -> "设置提醒"
            n.contains("media") -> "读取媒体"
            n.contains("apps") -> "操作应用"
            n.contains("location") -> "获取定位"
            n.contains("screen") -> "读取屏幕"
            else -> "操作手机"
        }
        n == "seltranbox" || n == "SeltranBox" -> when {
            a == "exec" || a == "run" -> "运行脚本包"
            a == "pack" || a == "build" -> "打包脚本包"
            a == "http" || a == "fetch" -> "发起网络请求"
            a == "crawl" -> "队列爬取"
            a == "capture" -> "抓包"
            a.startsWith("files.") -> opLabelOf(op) + "文件"
            a == "status" -> "查询引擎状态"
            else -> "脚本匣操作"
        }
        n.startsWith("conn_") -> "调用连接器"
        n.startsWith("mcp_") -> "调用 MCP 工具"
        n == "ui" || n == "ui_widget" || n == "ui_card" -> "展示界面卡片"
        else -> if (a.isNotBlank()) "$n·$a" else "调用工具"
    }
}

/* ==================== 参数展开（最多两层，超出只报条数） ==================== */

private fun flattenParams(o: JSONObject, prefix: String = "", depth: Int = 0, out: MutableList<Pair<String, String>>) {
    val keys = o.keys().asSequence().toList()
    for (k in keys) {
        val key = if (prefix.isEmpty()) k else "$prefix.$k"
        when (val v = o.opt(k)) {
            null, JSONObject.NULL -> out.add(key to "null")
            is JSONObject -> if (depth < 1) flattenParams(v, key, depth + 1, out)
            else out.add(key to "{…${v.length()} 项}")
            is JSONArray -> {
                val n = v.length()
                val head = (0 until minOf(n, 3)).joinToString(", ") { i ->
                    when (val e = v.opt(i)) {
                        is JSONObject -> "{…}"
                        is JSONArray -> "[…]"
                        null, JSONObject.NULL -> "null"
                        else -> clipValue(e.toString())
                    }
                }
                out.add(key to (if (n > 3) "[$head, …共 $n 项]" else "[$head]"))
            }
            else -> out.add(key to clipValue(v.toString()))
        }
    }
}

/* ==================== 文件事实 ==================== */

private val RE_WRITE_CHARS = Regex("""已写入\s+(.+?)（([\d,.]+)\s*字符）""")
private val RE_WORKSPACE = Regex("""应用工作区\s*/(\S+?)（([\d,.]+)\s*(B|KB|MB|GB)）""")
private val RE_SAVE_TO = Regex("""(?:保存到|已存到|已保存到|写入到)\s*[：:]?\s*([^\n（]+?)（([\d,.]+)\s*(B|KB|MB|GB)）""")
private val RE_SIZE_ONLY = Regex("""^(.+?)（([\d,.]+)\s*(B|KB|MB|GB)[^）]*）""", RegexOption.MULTILINE)
/** `name.png（12 KB，位于所选工作区）` —— writeBytes 在 SAF 模式下的落盘说明。 */
private val RE_SIZE_WS = Regex("""^(\S+?)（([\d,.]+)\s*(B|KB|MB|GB)[^）]*位于所选工作区）""", RegexOption.MULTILINE)
private val RE_DELETE = Regex("""(?:已删除|删除成功)[：:]?\s*(\S+)""")
private val RE_GEN_DOC = Regex("""已生成真正的「([^」]+)」""")
private val RE_MKDIR = Regex("""已创建目录\s+(\S+)""")
private val RE_LIST_HEAD = Regex("""工作区\[[^\]]*\]/(\S*)：""")
/** 列目录结果里的子目录行：`[目录] gen`。 */
private val RE_DIR_ITEM = Regex("""\[目录\]\s*(\S+)""")

private val EXT_RE = Regex("""\.[A-Za-z0-9]{1,8}$""")

/**
 * 这串东西看起来是不是一个路径。
 *
 * 旧实现要求必须以 `/` 开头，于是 `已删除 reports/a.md`、SAF 模式下的
 * `已写入 方案.md（120 字符）` 全被判成「不是路径」直接丢掉 —— 删除计数永远是 0。
 * 现在的判据放宽到：绝对路径 / 已知 URI / 多段相对路径 / 带扩展名的文件名。
 *
 * 目录（mkdir / list）例外：`reports`、`gen` 这种纯名字没有 `/` 也没有扩展名，
 * 但它确实是本次操作的对象 —— 对这两种 op 只要求「不像一句中文」。
 */
private fun looksLikePath(s: String, opKey: String = ""): Boolean {
    val p = s.trim()
    if (p.isBlank() || p.contains('\n')) return false
    if (p.startsWith("/") || p.startsWith("file://") || p.startsWith("content://")) return true
    if (p.startsWith("应用工作区")) return true
    if (p.contains('/')) return true
    if (opKey == "mkdir" || opKey == "list") {
        // 目录名：不含空格、不是一段带标点的句子
        return p.length <= 200 && p.none { it in " 。，；：！？" }
    }
    return EXT_RE.containsMatchIn(p) && !p.contains(' ')
}

private fun parseSize(num: String, unit: String): Long {
    val v = num.replace(",", "").toDoubleOrNull() ?: return 0
    return when (unit.uppercase()) {
        "GB" -> (v * 1024 * 1024 * 1024).toLong()
        "MB" -> (v * 1024 * 1024).toLong()
        "KB" -> (v * 1024).toLong()
        else -> v.toLong()
    }
}

/** 把结构化 FileOp 转成展示事实（权威路径：真实字节、真实操作）。 */
private fun fromStructured(ops: List<FileOp>): List<FileFact> = ops.map { o ->
    FileFact(
        path = o.path,
        op = opLabelOf(o.op),
        opKey = o.op,
        kind = fileKindOf(o.path),
        bytes = o.bytes,
        chars = o.chars,
        dir = o.dir,
    )
}

private fun addFile(
    out: MutableList<FileFact>,
    path: String,
    opKey: String,
    bytes: Long = 0,
    chars: Long = 0,
    dir: Boolean = false,
) {
    val p = path.trim().trimEnd('、', '，', ',', '。', '；', ';')
    if (p.isBlank() || !looksLikePath(p, opKey)) return
    val exist = out.indexOfFirst { normPath(it.path) == normPath(p) }
    if (exist >= 0) {
        // 同一个文件第二次出现：保留更「重」的操作（删除 > 写入 > 读取），并补上体积
        val old = out[exist]
        val rank = mapOf("delete" to 4, "append" to 3, "write" to 3, "generate" to 3, "mkdir" to 2, "read" to 1)
        val better = (rank[opKey] ?: 0) > (rank[old.opKey] ?: 0)
        out[exist] = old.copy(
            op = if (better) opLabelOf(opKey) else old.op,
            opKey = if (better) opKey else old.opKey,
            bytes = maxOf(old.bytes, bytes),
            chars = maxOf(old.chars, chars),
            dir = old.dir || dir,
        )
        return
    }
    out.add(FileFact(path = p, op = opLabelOf(opKey), opKey = opKey,
        kind = fileKindOf(p), bytes = bytes, chars = chars, dir = dir))
}

private fun normPath(p: String): String =
    p.removePrefix("file://").removePrefix("应用工作区 /").removePrefix("应用工作区/").trim()

/**
 * 工具结果本身是 JSON 的（脚本匣、MCP、连接器常见）。
 * 只认 `path` + `bytes` 这种明确形状，其余一律不猜。
 */
private fun addJsonResult(out: MutableList<FileFact>, result: String, defaultOp: String) {
    val t = result.trim()
    if (!t.startsWith("{") && !t.startsWith("[")) return
    val root = runCatching { if (t.startsWith("[")) JSONArray(t) else JSONObject(t) }.getOrNull() ?: return
    when (root) {
        is JSONObject -> {
            val p = root.optString("path").ifBlank { root.optString("file") }
            if (p.isNotBlank() && root.optBoolean("ok", true)) {
                val hasText = root.has("text") || root.has("base64")
                val op = if (hasText) "read" else defaultOp
                addFile(out, p, op, bytes = root.optLong("bytes", 0L))
            }
            // 常见的集合键：out / files / items / entries
            for (k in listOf("out", "files", "items", "entries")) {
                val arr = root.optJSONArray(k) ?: continue
                for (i in 0 until arr.length()) {
                    when (val e = arr.opt(i)) {
                        is JSONObject -> addFile(out, e.optString("path").ifBlank { e.optString("file") },
                            defaultOp, bytes = e.optLong("bytes", 0L))
                        is String -> addFile(out, e, defaultOp)
                    }
                }
            }
        }
        is JSONArray -> for (i in 0 until root.length()) {
            val e = root.optJSONObject(i) ?: continue
            addFile(out, e.optString("path").ifBlank { e.optString("file") },
                defaultOp, bytes = e.optLong("bytes", 0L))
        }
    }
}

private fun extractFiles(
    toolName: String,
    argsJson: String,
    result: String,
    structured: List<FileOp>,
): List<FileFact> {
    val out = mutableListOf<FileFact>()
    // ① 结构化事实（工具自己报的真值）——最高优先级
    fromStructured(structured).forEach { f ->
        if (f.path.isNotBlank()) out.add(f)
    }

    val defaultOp = actionOpOf(toolName, argsJson)

    // ② 参数里的路径（工具入参最可靠；结构化已覆盖的会被 addFile 合并补体积）
    val o = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrNull()
    if (o != null) {
        val contentChars = o.optString("content").length.toLong()
            .takeIf { it > 0 } ?: o.optString("data").length.toLong().takeIf { it > 0 }
        for (k in listOf("path", "file_path", "filepath", "filename", "file", "dir", "directory", "dest", "src", "to", "from", "out")) {
            o.optString(k).takeIf { it.isNotBlank() }?.let { addFile(out, it, defaultOp, chars = contentChars ?: 0) }
        }
        for (k in listOf("paths", "files", "items")) {
            val arr = o.optJSONArray(k) ?: continue
            for (i in 0 until arr.length()) {
                when (val e = arr.opt(i)) {
                    is JSONObject -> addFile(out, e.optString("path").ifBlank { e.optString("file") }, defaultOp)
                    is String -> addFile(out, e, defaultOp)
                }
            }
        }
    }

    // 🔴 读文件的结果**就是文件内容本身**，不能当「工具执行输出」再解析一遍：
    //    读一篇写着「已删除 xxx」的 markdown，会被误记成「删了一个文件」；
    //    读一个带 "path" 字段的配置文件，会被误记成「写了那个路径」。
    //    读类调用只认结构化事实与入参路径，正文一律不看。
    if (result.isNotBlank() && defaultOp != "read") {
        // ③ 结果是 JSON：抓 path + bytes（脚本匣 / MCP / 连接器）
        addJsonResult(out, result, defaultOp)

        // ④ 结果里的落盘说明（这是产物的真实出处）
        RE_WRITE_CHARS.findAll(result).forEach { m ->
            addFile(out, m.groupValues[1], "write", chars = m.groupValues[2].replace(",", "").toLongOrNull() ?: 0)
        }
        RE_WORKSPACE.findAll(result).forEach { m ->
            addFile(out, "应用工作区 /${m.groupValues[1]}", "write",
                bytes = parseSize(m.groupValues[2], m.groupValues[3]))
        }
        RE_SAVE_TO.findAll(result).forEach { m ->
            addFile(out, m.groupValues[1], "write", bytes = parseSize(m.groupValues[2], m.groupValues[3]))
        }
        RE_GEN_DOC.findAll(result).forEach { m -> addFile(out, m.groupValues[1], "generate") }
        RE_SIZE_WS.findAll(result).forEach { m ->
            addFile(out, m.groupValues[1], "write", bytes = parseSize(m.groupValues[2], m.groupValues[3]))
        }
        RE_DELETE.findAll(result).forEach { m -> addFile(out, m.groupValues[1], "delete") }
        RE_MKDIR.findAll(result).forEach { m -> addFile(out, m.groupValues[1], "mkdir") }
        // list 结果：「工作区[名]/dir：」+ 每行「name（123 B）」/「[目录] name」
        if (RE_LIST_HEAD.containsMatchIn(result)) {
            RE_LIST_HEAD.findAll(result).forEach { m ->
                if (m.groupValues[1].isNotBlank()) addFile(out, m.groupValues[1], "list", dir = true)
            }
            RE_SIZE_ONLY.findAll(result).forEach { m ->
                addFile(out, m.groupValues[1].removePrefix("[目录] ").trim(), "list",
                    bytes = parseSize(m.groupValues[2], m.groupValues[3]))
            }
            RE_DIR_ITEM.findAll(result).forEach { m -> addFile(out, m.groupValues[1], "list", dir = true) }
        }
    }
    return out
}

/* ==================== 请求行 / 指标 ==================== */

private fun extractRequest(o: JSONObject?): String {
    if (o == null) return ""
    val url = o.optString("url").ifBlank { o.optString("uri").ifBlank { o.optString("link") } }
        .takeIf { it.isNotBlank() } ?: return ""
    val method = o.optString("method").ifBlank { o.optString("verb") }.uppercase().ifBlank { "GET" }
    return "$method $url"
}

private fun extractMetrics(o: JSONObject?, result: String): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    fun num(vararg keys: String): String? = keys.firstOrNull { o?.has(it) == true }?.let { k ->
        o?.opt(k)?.toString()?.takeIf { it.isNotBlank() && it != "null" }
    }
    num("status", "status_code", "code")?.let { out.add("状态" to it) }
    num("elapsedMs", "elapsed_ms", "durationMs", "time_ms")?.let { out.add("耗时" to "${it}ms") }
    num("bytes", "size", "byteLength")?.let { raw ->
        val label = raw.toLongOrNull()?.let { humanBytes(it) }
        if (!label.isNullOrBlank()) out.add("体积" to label) else out.add("字节" to raw)
    }
    num("count", "total", "results", "n")?.let { out.add("条数" to it) }
    num("exitCode", "exit_code", "returncode", "rc")?.let { out.add("退出码" to it) }
    if (out.isEmpty()) {
        // 从结果文本兜底：HTTP 200 / 退出码 0 / 共 N 条
        Regex("""\bHTTP[/\s]?(\d{3})\b""", RegexOption.IGNORE_CASE).find(result)?.let { out.add("状态" to it.groupValues[1]) }
        Regex("""退出码\s*[：:]?\s*(\d+)""").find(result)?.let { out.add("退出码" to it.groupValues[1]) }
        Regex("""(?:共|找到|返回|收到)\s*(\d+)\s*条""").find(result)?.let { out.add("条数" to it.groupValues[1]) }
    }
    return out
}

private fun extractImages(argsJson: String, result: String): List<String> {
    val out = mutableListOf<String>()
    val o = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrNull()
    o?.optString("image")?.takeIf { it.length > 40 }?.let { out.add(it) }
    o?.optString("image_base64")?.takeIf { it.isNotBlank() }?.let { out.add(it) }
    o?.optJSONArray("images")?.let { arr ->
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
    }
    // 结果里的图片路径
    Regex("""(/(?:data|storage|sdcard|mnt|system|vendor|opt|home|tmp|cache)[^\s（）()，,。"'；;：:]*)""")
        .findAll(result).forEach { m ->
            if (fileKindOf(m.value) == FileKind.IMAGE && !out.contains(m.value)) out.add(m.value)
        }
    return out.take(8)
}

/* ==================== 入口 ==================== */

/** 结果里带结构化界面围栏（ui-card / a2ui / visual-*）→ 这次调用确实长了界面。 */
private fun resultHasCard(result: String): Boolean =
    result.contains("```ui-card") || result.contains("```a2ui") ||
        result.contains("```visual-card") || result.contains("```visual-popup") ||
        result.contains("```visual-ask") || result.contains("```aip")

/**
 * 提取一次工具调用的结构化事实。永远不抛异常。
 *
 * @param structuredJson 工具落盘的 `ToolCallInfo.filesJson`（FileOp 数组），
 *                       有就优先用（真实字节），没有就从 [result] 文本里抠。
 */
fun extractToolFacts(
    toolName: String,
    argsJson: String,
    result: String,
    structuredJson: String = "",
): ToolFacts = runCatching {
    val o = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrNull()
    val params = mutableListOf<Pair<String, String>>()
    if (o != null) flattenParams(o, out = params)
    // 工具本身没有固定界面，但结果里塞了卡片围栏 —— 也算「有组件」，
    // 否则用户看到正文里多出一张卡片，活动行却说这次什么都没产出。
    val ui = toolUiKindOf(toolName).let { k ->
        if (k == ToolUiKind.NONE && resultHasCard(result)) ToolUiKind.CARD else k
    }
    ToolFacts(
        toolName = toolName,
        verb = toolVerbOf(toolName, argsJson),
        source = toolSourceLabel(toolName),
        uiKind = ui,
        params = params,
        files = extractFiles(toolName, argsJson, result, parseStructured(structuredJson)),
        requestLine = extractRequest(o),
        metrics = extractMetrics(o, result),
        images = extractImages(argsJson, result),
    )
}.getOrElse {
    ToolFacts(toolName = toolName, verb = "调用工具")
}

/** `filesJson` → FileOp 列表。坏数据一律当空（老记录 / 手改过的存储都不能崩界面）。 */
fun parseStructured(json: String): List<FileOp> {
    if (json.isBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("path")
                if (p.isBlank()) continue
                add(
                    FileOp(
                        path = p,
                        op = o.optString("op", "other").ifBlank { "other" },
                        bytes = o.optLong("bytes", 0L),
                        chars = o.optLong("chars", 0L),
                        dir = o.optBoolean("dir", false),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}

/** `List<FileOp>` → JSON（落盘用，紧凑、字段固定）。 */
fun encodeStructured(ops: List<FileOp>): String {
    if (ops.isEmpty()) return ""
    return runCatching {
        val arr = JSONArray()
        ops.forEach { o ->
            arr.put(
                JSONObject()
                    .put("path", o.path)
                    .put("op", o.op)
                    .put("bytes", o.bytes)
                    .put("chars", o.chars)
                    .put("dir", o.dir)
            )
        }
        arr.toString()
    }.getOrDefault("")
}
