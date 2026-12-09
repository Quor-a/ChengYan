package com.seltran.net

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 工具注册中心（**单一权威**）—— 修 v1.9.40「功能选择器整个架构有问题」。
 *
 * ## 旧架构的三处真凶（全部在这一次收口）
 *
 * 1. **语义双轨**：`Conversation.enabledTools` 存的是**来源 id**（"builtin" / "phone" /
 *    "mcp_exa" / "conn_github"），但 `ChatViewModel.expandSources()` 把它**展开成了工具全名**
 *    再传给 `OpenAiClient.stream(enabledTools=…)`，而 OpenAiClient 里的 `sourceAllows()`
 *    又按**来源 id** 去比对。于是：
 *      - 只选「内置工具」→ allowed={"web_search",…}，`"web_search"` 既不等于 "builtin"
 *        也不以 mcp_/conn_ 开头 → **整张表被清空**；
 *      - 只选「连接器」→ 内置与手机能力全被砍，模型连 ask_user 都没有。
 *    表现正是用户说的「选择了 MCP 和连接器，AI 根本不知道」。
 *
 * 2. **注册不落工具**：`ConnectorRegistry.register()` 只把连接器写进 McpManager 存储，
 *    **从不调用 McpManager.refresh()** 去拉 `tools/list`；`toolsJson` 恒为 "[]"，
 *    `definitionsJson()` 过滤 `toolsJson != "[]"` → 注册完永远是 0 个工具。
 *    表现就是「免登录的连接了根本用不了」。
 *
 * 3. **空集合等于全量**：`expandSources()` 返回空时调用方 `ifEmpty { null }` 兜底成
 *    "全部下发"，于是"选了但没有工具"这种最该报错的状态，被静默变成了另一个行为。
 *
 * ## 新架构
 *
 * - `defs(ctx)` 一次性聚合四个来源的真实工具定义，每条带 `source`（来源 id）。
 * - `allowedNames(ctx, selected)` 是**唯一**把来源 id 翻译成工具白名单的地方；
 *   `selected` 为空 → 返回 null（全量）；非空 → 返回**精确工具名集合**（可能为空集，不再兜底）。
 * - `OpenAiClient` 只做 `allowed.contains(name)` 一件事。
 *
 * 纯 Kotlin，无 Android UI 依赖，可单测。
 */
object ToolCatalog {

    /** 一条已注册的工具定义。 */
    data class Def(val name: String, val source: String, val json: JsonObject)

    /** 选择器里的一条来源。 */
    data class SourceInfo(
        val id: String,
        val name: String,
        /** 分组标题（内置 / 手机 / MCP 服务器 / 连接器）。 */
        val group: String,
        val toolNames: List<String>,
        /** 是否真的能调（已连接且至少有一个工具）。 */
        val ready: Boolean,
        /** 未就绪/出错时的一句话说明。 */
        val detail: String = "",
    ) {
        val count: Int get() = toolNames.size
        val idPrefix: String get() = id.substringBefore('_')
    }

    fun sourceIdOfMcp(serverId: String) = "mcp_$serverId"
    fun sourceIdOfConnector(providerId: String) = "conn_$providerId"

    /**
     * 交互/兜底必需的常驻工具：任何白名单都不裁剪它们。
     *
     * 为什么必须留：`ask_user` 是「关键信息缺失时向用户提问」的唯一通道。如果用户只勾了
     * 一个连接器，模型连提问的通道都没有，只能瞎猜参数或直接放弃——这比多暴露一个
     * 无副作用的工具糟得多。除 ask_user 外不额外放行任何东西（保持"只用了所选的"语义）。
     */
    private val ALWAYS_ALLOWED = setOf("ask_user")

    /**
     * **基础来源**：不进功能选择器、不可取消、始终下发。
     *
     * 用户裁定（截图反馈）：内置工具 / 手机能力 这两组曾经被明确删掉，我又在 v1.9.40 把它们
     * 列回选择器里 —— 它们是这个 App 的基础能力（时间、计算、搜索、提问、短信、日历、文件、
     * 设备控制、截图、看图、生图），不是"可选插件"。所以：选择器只列**可选来源**
     * （MCP 服务器 / 连接器），基础能力不出现、也不需要勾。
     *
     * `media` 是新增的「视觉与生成」组（screenshot / vision / image_gen / video_gen），
     * 同样属于基础能力。
     */
    /**
     * `plugin` 是 v1.9.50 新增的「APK 插件」来源：用户自己装的插件 APK 通过
     * ContentProvider 暴露的工具。它属于基础能力（装了就是要用），不进选择器。
     * `auto` 是 v1.9.74 新增的「自动化」来源：定时任务 + 工作流。
     * 同样属于基础能力 —— 定时到点让 AI 干活是这个 App 的核心卖点，不该被勾选漏掉。
     */
    /**
     * `scriptbox` 是 v1.9.72 新增的「脚本匣引擎」来源（SeltranBox）：自写固定脚本包 .sbox
     * 并运行，附带完整 HTTP / 爬虫 / 抓包 / Shell / 文件能力。属于基础能力 ——
     * 用户/AI 自己写的脚本包，装了就是要跑，不该被勾选漏掉。
     */
    val BASE_SOURCES: Set<String> = setOf(
        "builtin", "phone", "media", "plugin", "voice", "browser", "auto", "kaleido", "scriptbox"
    )

    /** 版本号：任何存储写入都会 ++，缓存据此失效（比比对时间戳可靠）。 */
    @Volatile
    private var generation: Long = 0L
    @Volatile
    private var cacheGen: Long = -1L
    @Volatile
    private var cache: List<Def> = emptyList()

    /** 缓存失效（连接/断开/刷新工具表后调用）。 */
    fun invalidate() {
        generation++
    }

    private fun nameOf(e: kotlinx.serialization.json.JsonElement): String? {
        val o = e as? JsonObject ?: return null
        return ((o["function"] as? JsonObject)?.get("name") as? JsonPrimitive)?.content
    }

    private fun asObj(e: kotlinx.serialization.json.JsonElement): JsonObject? = e as? JsonObject

    /** 全部来源的真实工具定义（内置 + 手机 + 每个 MCP 服务器 + 每个已连接连接器）。 */
    fun defs(ctx: Context?): List<Def> {
        if (ctx != null && cacheGen == generation && cache.isNotEmpty()) return cache
        val out = mutableListOf<Def>()
        runCatching {
            Tools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "builtin", d)
            }
            PhoneTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "phone", d)
            }
            // 系统提醒（通知栏横幅 / 息屏锁屏全屏提醒 + 亮屏）：归到「手机」基础能力组。
            // 「提醒我…」是最高频的对话指令，却被漏在工具表外整整几版 —— 模型只能
            // 嘴上说"好的我会提醒你"，实际什么都没发生。
            NotifyTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "phone", d)
            }
            MediaTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "media", d)
            }
            // 语音服务（v1.9.73）：**整条语音链路只暴露一个工具** `speak`。
            // 朗读 / 多音色 / 停止都走它，不按能力拆成一堆注册项（用户明确要求）。
            VoiceTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "voice", d)
            }
            // 文档生成（md/html/txt）：AI 写真正的文档文件，作为附件出现在对话里。
            DocumentTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "media", d)
            }
            // 主动能力（v1.9.82）：事件钩子 + 后台长任务。
            // 这两个是"AI 能主动做事"的落地通道 —— 用户用嘴说「到家提醒我」，
            // 模型必须真的能建一条规则，而不是嘴上答应。
            HookTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "phone", d)
            }
            // 内置浏览器：整条浏览器能力只暴露一个 `browser` 工具，动作走 actions 数组
            // （用户要求「不管多少个动作，一个工具调用」）。与语音 speak 同一套收口思路。
            BrowserTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "browser", d)
            }
            // 自动化（定时任务 + 工作流）：8 个工具
            // —— schedule_task / list_scheduled_tasks / delete_scheduled_task / task_scheduler
            //    + wf_create / wf_trigger / wf_run_status / workflow_run
            AutomationTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "auto", d)
            }
            // 工具包运行器（KaleidoBox）：一个 kaleidobox 工具，动作走 action 参数。
            // 属于基础能力 —— 装进来的工具包，AI 要能直接调。
            KaleidoBoxTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "kaleido", d)
            }
            // 脚本匣引擎（SeltranBox）：一个 seltranbox 工具，全部动作走 action 参数。
            // 固定脚本包 .sbox 自写 → 打包 → 反复运行；HTTP / 爬虫 / 抓包 / Shell / 文件全开放。
            SeltranBoxTools.definitionsJson().forEach { e ->
                val d = asObj(e) ?: return@forEach
                val n = nameOf(d) ?: return@forEach
                out += Def(n, "scriptbox", d)
            }
            // APK 插件提供的工具（v1.9.50）：只收启用中的插件，停用的彻底不暴露。
            // PluginManager 内部会走 Provider 拉工具表，失败时自动跳过，不会拖垮整表。
            if (ctx != null) {
                com.seltran.data.PluginManager.definitionsJson(ctx).forEach { e ->
                    val d = asObj(e) ?: return@forEach
                    val n = nameOf(d) ?: return@forEach
                    out += Def(n, "plugin", d)
                }
            }
        }
        if (ctx != null) {
            runCatching {
                // 每个 MCP 服务器：用 toolNamesFor 拿到"该服务器实际暴露的全名集合"，
                // 再据此把 definitionsJson 里的定义归到对应来源（顺序/数量天然一致）。
                val bySource = McpManager.loadAll(ctx).associate { s ->
                    sourceIdOfMcp(s.id) to McpManager.toolNamesFor(ctx, s.id).toSet()
                }
                McpManager.definitionsJson(ctx).forEach { d ->
                    val n = nameOf(d) ?: return@forEach
                    val src = bySource.entries.firstOrNull { n in it.value }?.key ?: return@forEach
                    out += Def(n, src, d)
                }
                val connBySource = ConnectorManager.catalog(ctx).associate { p ->
                    sourceIdOfConnector(p.id) to ConnectorManager.toolNamesFor(ctx, p.id).toSet()
                }
                ConnectorManager.definitionsJson(ctx).forEach { d ->
                    val n = nameOf(d) ?: return@forEach
                    val src = connBySource.entries.firstOrNull { n in it.value }?.key ?: return@forEach
                    out += Def(n, src, d)
                }
            }
        }
        // 名称去重：同名保留首个（防两个来源撞名导致端点 400）
        val dedup = out.distinctBy { it.name }
        if (ctx != null) {
            cache = dedup
            cacheGen = generation
        }
        return dedup
    }

    /** 下发给端点的完整 tools 数组（已按白名单过滤）。 */
    fun toolDefsJson(ctx: Context?, selected: List<String>): List<JsonObject> {
        val all = defs(ctx)
        val allowed = allowedNames(ctx, selected)
        return all.filter { it.name in allowed }.map { it.json }
    }

    /**
     * 来源 id 列表 → 工具全名白名单。
     *
     * 语义（用户裁定后）：
     * - **基础能力恒在**（[BASE_SOURCES]：内置 / 手机 / 视觉与生成），不受勾选影响；
     * - `selected` 只影响**可选来源**（MCP 服务器 / 连接器）；
     * - 因此返回值**永不为 null**：不勾任何来源 = 只有基础能力，不会"全量下发"。
     *   这一点和旧实现相反 —— 旧实现空选=全量，用户看到「明明没勾，29 个工具全在」。
     */
    fun allowedNames(ctx: Context?, selected: List<String>): Set<String> {
        val sel = selected.toSet()
        val names = defs(ctx)
            .filter { it.source in BASE_SOURCES || it.source in sel }
            .map { it.name }
            .toMutableSet()
        names += ALWAYS_ALLOWED
        return names
    }

    /** 基础能力工具名（恒下发，供 UI 说明用）。 */
    fun baseToolNames(ctx: Context?): List<String> =
        defs(ctx).filter { it.source in BASE_SOURCES }.map { it.name }

    /**
     * 某个工具名属于哪个来源 id（builtin / phone / media / voice / browser / auto /
     * scriptbox / kaleido / plugin / mcp_xxx / conn_xxx）。
     *
     * 工具调用记录里落一份来源，界面就能在活动行上显示「工具 workspace · 手机」——
     * 出问题时用户第一眼知道该去哪个设置页翻。查不到返回空串（界面会按名字推断）。
     */
    fun sourceOf(ctx: Context?, name: String): String =
        runCatching { defs(ctx).firstOrNull { it.name == name }?.source ?: "" }.getOrDefault("")

    /** 选择器数据源：四个分组，未连接的也列出来（灰显 + 引导）。 */
    fun sources(ctx: Context?): List<SourceInfo> {
        val out = mutableListOf<SourceInfo>()
        runCatching {

            McpManager.loadAll(ctx!!).forEach { s ->
                val names = McpManager.toolNamesFor(ctx, s.id)
                // 从「连接器」页连的官方服务共用 McpManager 存储，id 与 ConnectorCatalog 一致。
                // 这类条目应该回显在「连接器」分组里并用官方展示名 —— 用户在连接器页连的 Exa，
                // 却在"MCP 服务器"组看到一个叫 Exa 的陌生条目，只会以为连接没生效。
                val official = runCatching {
                    com.seltran.net.connector.ConnectorCatalog.byId(s.id)
                }.getOrNull()
                out += SourceInfo(
                    id = sourceIdOfMcp(s.id),
                    name = official?.name ?: s.name,
                    group = if (official != null) "连接器" else "MCP 服务器",
                    toolNames = names,
                    ready = s.enabled && names.isNotEmpty(),
                    detail = when {
                        !s.enabled -> "已在 MCP 服务里停用"
                        names.isNotEmpty() -> official?.desc?.takeIf { it.isNotBlank() } ?: s.url
                        s.lastError.isNotBlank() -> s.lastError
                        else -> "已登记但未拉到工具（去设置 › MCP 服务 点刷新）"
                    },
                )
            }
            ConnectorManager.catalog(ctx).forEach { p ->
                val names = ConnectorManager.toolNamesFor(ctx, p.id)
                val saved = ConnectorManager.loadAll(ctx)[p.id]
                out += SourceInfo(
                    id = sourceIdOfConnector(p.id), name = p.name, group = "连接器",
                    toolNames = names,
                    ready = names.isNotEmpty(),
                    detail = when {
                        names.isNotEmpty() -> p.desc.ifBlank { "已连接" }
                        saved != null && saved.enabled && saved.creds.isEmpty() && p.credentials.any { it.required } ->
                            "缺必填凭据（去设置 › 连接器 重新连接）"
                        saved != null && saved.enabled -> "已连接但无工具"
                        else -> "未连接"
                    },
                )
            }
        }
        return out
    }

    /** 给 system prompt 用：「本轮可用的真实工具清单」。 */
    fun describeSelected(ctx: Context, selected: List<String>): String {
        if (selected.isEmpty()) return ""
        val info = sources(ctx).filter { it.id in selected }
        if (info.isEmpty()) return "（所选来源已不存在，请提示用户在设置里重新连接）"
        return info.joinToString("；") { s ->
            val tools = s.toolNames.joinToString(", ").ifBlank { "（无可用工具）" }
            "「${s.name}」→ $tools"
        }
    }
}
