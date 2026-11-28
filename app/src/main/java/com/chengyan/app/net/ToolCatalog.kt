package com.chengyan.app.net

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
        val allowed = allowedNames(ctx, selected) ?: return all.map { it.json }
        return all.filter { it.name in allowed }.map { it.json }
    }

    /**
     * 来源 id 列表 → 工具全名白名单。
     *
     * - `selected` 为空 → **null**（全量，符合"不选=全部可用"）。
     * - 非空 → 精确集合；**选了个没连上的来源就返回空集**，让上层如实告知
     *   "该来源没有可用工具"，而不是静默退回全量（旧 bug #3）。
     */
    fun allowedNames(ctx: Context?, selected: List<String>): Set<String>? {
        if (selected.isEmpty()) return null
        val sel = selected.toSet()
        val names = defs(ctx).filter { it.source in sel }.map { it.name }.toMutableSet()
        names += ALWAYS_ALLOWED
        return names
    }

    /** 选择器数据源：四个分组，未连接的也列出来（灰显 + 引导）。 */
    fun sources(ctx: Context): List<SourceInfo> {
        val out = mutableListOf<SourceInfo>()
        runCatching {
            val builtin = Tools.definitionsJson().mapNotNull { nameOf(it) }
            out += SourceInfo("builtin", "内置工具", "内置能力", builtin, builtin.isNotEmpty(),
                if (builtin.isEmpty()) "无内置工具" else "时间/计算/联网搜索/提问通道")
            val phone = PhoneTools.definitionsJson().mapNotNull { nameOf(it) }
            out += SourceInfo("phone", "手机能力", "内置能力", phone, phone.isNotEmpty(),
                if (phone.isEmpty()) "无手机工具" else "短信/联系人/日历/文件/设备控制")

            McpManager.loadAll(ctx).forEach { s ->
                val names = McpManager.toolNamesFor(ctx, s.id)
                // 从「连接器」页连的官方服务共用 McpManager 存储，id 与 ConnectorCatalog 一致。
                // 这类条目应该回显在「连接器」分组里并用官方展示名 —— 用户在连接器页连的 Exa，
                // 却在"MCP 服务器"组看到一个叫 Exa 的陌生条目，只会以为连接没生效。
                val official = runCatching {
                    com.chengyan.app.net.connector.ConnectorCatalog.byId(s.id)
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
