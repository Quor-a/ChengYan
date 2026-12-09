package com.seltran.data

import android.content.Context
import android.net.Uri
import android.os.Bundle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * APK 插件架构（v1.9.50 重写）—— 插件 = 独立安装的普通 APK。
 *
 * ## 旧实现的问题
 * 只有一个 meta-data 标记 + launch：插件能做的唯一事情是「被 AI 帮你点开」。
 * 那不是插件架构，那是个快捷方式列表。用户要的「APK 插件」是**能以新工具的形式
 * 扩展 AI 能力**的东西。
 *
 * ## 新契约（三层，插件可只实现第一层）
 *
 * 1. **声明层（必需）** —— 在插件 APK 的 `<application>` 里声明：
 *    ```xml
 *    <meta-data android:name="com.seltran.plugin" android:value="插件显示名"/>
 *    <meta-data android:name="com.seltran.plugin.desc" android:value="一句话说明（可选）"/>
 *    ```
 *    有第一行即被识别为Seltran插件。
 *
 * 2. **能力层（可选，让插件给 AI 提供工具）** —— 再声明一个 Provider 的 authority：
 *    ```xml
 *    <meta-data android:name="com.seltran.plugin.provider" android:value="com.example.demo.seltran"/>
 *    <provider android:name=".SeltranPluginProvider"
 *              android:authorities="com.example.demo.seltran"
 *              android:exported="true"/>
 *    ```
 *    Seltran通过 `ContentResolver.call()` 跨进程同步调用它（**这是整套架构的关键**：
 *    APK 之间无法直接加载类，ContentProvider.call 是唯一无需 root、无需共享
 *    进程、能同步拿到返回值的标准通道）。
 *
 *    Provider 需实现两个方法：
 *    - `call("list_tools", null, null)` → 返回 Bundle，键 `tools` 为 JSON 数组：
 *      `[{"name":"demo_echo","description":"回显输入","parameters":{"type":"object","properties":{...}}}]`
 *    - `call("invoke", <工具名>, Bundle 含 "args"=参数 JSON 字符串)` → 返回 Bundle，键 `result` 为字符串
 *
 * 3. **启动层（可选）** —— 有 launcher Activity 就能被 AI 直接拉起。
 *
 * ## 工具命名
 * 插件工具统一为 `plugin_<包名去点>_<工具名>`（如 `plugin_com_example_demo_demo_echo`）。
 * 前缀存在的理由：不同插件可能有同名工具，撞名会让端点直接 400；带上前缀既能避撞，
 * 又能从工具名反查是哪个插件提供的（[pluginPkgOf]）。
 *
 * ## 启用状态
 * 装在手机上的插件默认启用；用户在插件页关掉后写进 SharedPreferences，
 * 关掉的插件**不再向 AI 暴露任何工具**（但元数据仍可读，便于 UI 显示"已停用"）。
 */
object PluginManager {

    const val META_KEY = "com.seltran.plugin"
    const val META_DESC = "com.seltran.plugin.desc"
    const val META_PROVIDER = "com.seltran.plugin.provider"

    private const val PREF = "seltran_plugins"
    private const val PREFIX = "plugin_"

    /** 插件通过 [list_tools] 声明的一个工具。 */
    data class Tool(
        val name: String,
        val description: String,
        /** 原样透传的 parameters JSON 对象（OpenAI function calling 的 parameters 字段）。 */
        val parametersJson: String,
    )

    /** 一个已安装插件。 */
    data class Plugin(
        val pkg: String,
        val name: String,
        val version: String,
        val desc: String,
        /** Provider authority；空 = 该插件只声明了身份，没有能力层。 */
        val authority: String,
        val launchIntent: android.content.Intent?,
        val enabled: Boolean,
        val tools: List<Tool> = emptyList(),
        /** 拉工具表失败时的一句话原因（无 Provider / 未响应 / 返回格式不对）。 */
        val error: String = "",
    ) {
        val hasBridge: Boolean get() = authority.isNotBlank()
        val toolCount: Int get() = tools.size
    }

    private val json = Json { ignoreUnknownKeys = true }

    // ────────────────────────── 启用状态 ──────────────────────────

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context, pkg: String): Boolean = prefs(ctx).getBoolean("on_$pkg", true)

    fun setEnabled(ctx: Context, pkg: String, on: Boolean) {
        prefs(ctx).edit().putBoolean("on_$pkg", on).apply()
    }

    // ────────────────────────── 扫描 ──────────────────────────

    /**
     * 已安装插件列表。
     *
     * @param loadTools true 时会逐个走 Provider 拉工具表。Provider 调用是跨进程的，
     *   必须在后台线程调用（UI 层用 remember + Dispatchers.IO）。
     */
    fun list(ctx: Context, loadTools: Boolean = true): List<Plugin> {
        val pm = ctx.packageManager
        val out = mutableListOf<Plugin>()
        val pkgs = runCatching {
            pm.getInstalledPackages(android.content.pm.PackageManager.GET_META_DATA)
        }.getOrDefault(emptyList())
        for (p in pkgs) {
            val ai = p.applicationInfo ?: continue
            val meta = ai.metaData ?: continue
            if (!meta.containsKey(META_KEY)) continue
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(p.packageName)
            val name = meta.getString(META_KEY)?.takeIf { it.isNotBlank() } ?: label
            val desc = meta.getString(META_DESC).orEmpty()
            val authority = meta.getString(META_PROVIDER).orEmpty()
            var tools = emptyList<Tool>()
            var err = ""
            if (loadTools && authority.isNotBlank()) {
                val r = fetchTools(ctx, authority)
                tools = r.first
                err = r.second
            } else if (loadTools) {
                err = "未声明能力 Provider（只支持被拉起）"
            }
            out += Plugin(
                pkg = p.packageName,
                name = name,
                version = p.versionName.orEmpty(),
                desc = desc,
                authority = authority,
                launchIntent = runCatching { pm.getLaunchIntentForPackage(p.packageName) }.getOrNull(),
                enabled = isEnabled(ctx, p.packageName),
                tools = tools,
                error = err,
            )
        }
        return out.sortedBy { it.name }
    }

    /** 只返回启用中的插件（工具暴露用）。 */
    fun listEnabled(ctx: Context): List<Plugin> = list(ctx, loadTools = true).filter { it.enabled }

    // ────────────────────────── Provider 调用 ──────────────────────────

    private fun callProvider(
        ctx: Context,
        authority: String,
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? = runCatching {
        ctx.contentResolver.call(Uri.parse("content://$authority"), method, arg, extras)
    }.getOrNull()

    /** 拉某插件的工具表。返回 (工具列表, 错误说明)。 */
    fun fetchTools(ctx: Context, authority: String): Pair<List<Tool>, String> {
        if (authority.isBlank()) return emptyList<Tool>() to "未声明能力 Provider"
        val b = callProvider(ctx, authority, "list_tools", null, null)
            ?: return emptyList<Tool>() to "Provider 无响应（未安装/未导出/实现缺失）"
        val raw = b.getString("tools").orEmpty()
        if (raw.isBlank()) return emptyList<Tool>() to "Provider 返回空工具表"
        return runCatching {
            val arr = json.parseToJsonElement(raw) as JsonArray
            val tools = arr.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val n = (o["name"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (n.isBlank()) return@mapNotNull null
                val d = (o["description"] as? JsonPrimitive)?.content.orEmpty()
                val params = (o["parameters"] as? JsonObject)?.toString()
                    ?: """{"type":"object","properties":{}}"""
                Tool(n, d, params)
            }
            tools to ""
        }.getOrElse { emptyList<Tool>() to "工具表 JSON 解析失败：${it.message}" }
    }

    /**
     * 调用插件的某个工具。
     *
     * 🔴 跨进程同步调用会阻塞，**绝不能在主线程调**（由 ChatViewModel 在 Dispatchers.Default 跑）。
     */
    fun callTool(ctx: Context, pkg: String, toolName: String, argsJson: String): String {
        val p = list(ctx, loadTools = false).firstOrNull { it.pkg == pkg }
            ?: return "插件 $pkg 未安装"
        if (!p.enabled) return "插件「${p.name}」已停用（在 设置 › 插件 里开启）"
        if (p.authority.isBlank()) return "插件「${p.name}」没有能力 Provider，只能被拉起"
        val extras = Bundle().apply { putString("args", argsJson) }
        val b = callProvider(ctx, p.authority, "invoke", toolName, extras)
            ?: return "插件「${p.name}」调用 $toolName 无响应"
        val r = b.getString("result")
        return if (r.isNullOrBlank()) "插件「${p.name}」执行 $toolName 未返回内容" else r
    }

    // ────────────────────────── 工具注册（供 ToolCatalog 聚合） ──────────────────────────

    /** 包名 → 安全工具名片段。 */
    private fun sanitize(s: String) = s.replace(Regex("[^A-Za-z0-9]"), "_")

    /** 插件工具全名前缀。 */
    fun prefixOf(pkg: String) = "$PREFIX${sanitize(pkg)}_"

    /** 是否为本模块声明的插件工具。 */
    fun owns(name: String) = name.startsWith(PREFIX)

    /** 从工具全名反查插件包名（用于分发；找不到返回空）。 */
    fun pluginPkgOf(ctx: Context, toolName: String): String {
        if (!owns(toolName)) return ""
        return list(ctx, loadTools = false)
            .firstOrNull { toolName.startsWith(prefixOf(it.pkg)) }?.pkg.orEmpty()
    }

    /**
     * 全部启用插件的工具定义（OpenAI function calling 格式）。
     *
     * 名称统一加插件前缀，避免跨插件撞名导致端点 400。
     */
    fun definitionsJson(ctx: Context): JsonArray = buildJsonArray {
        listEnabled(ctx).forEach { p ->
            val prefix = prefixOf(p.pkg)
            p.tools.forEach { t ->
                add(buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", prefix + sanitize(t.name))
                        put("description", "［插件·${p.name}］${t.description}")
                        put(
                            "parameters",
                            runCatching { json.parseToJsonElement(t.parametersJson) }
                                .getOrDefault(buildJsonObject {
                                    put("type", "object")
                                    put("properties", buildJsonObject {})
                                }),
                        )
                    })
                })
            }
        }
    }

    /** 执行插件工具（工具名 → 插件 → 原始工具名）。 */
    fun execute(ctx: Context, toolName: String, argsJson: String): String {
        val pkg = pluginPkgOf(ctx, toolName)
        if (pkg.isBlank()) return "未找到提供 $toolName 的插件（可能已卸载/停用）"
        val raw = toolName.removePrefix(prefixOf(pkg))
        // 回到插件声明的原始工具名：插件侧按自己的名字实现，不认识我们的前缀
        val origin = list(ctx, loadTools = true)
            .firstOrNull { it.pkg == pkg }
            ?.tools?.firstOrNull { sanitize(it.name) == raw }?.name
            ?: raw
        return callTool(ctx, pkg, origin, argsJson)
    }

    // ────────────────────────── 安装 / 卸载 / 启动 ──────────────────────────

    /** 走系统安装器安装一个 APK（用户需在系统弹窗确认）。 */
    fun install(ctx: Context, apkUri: Uri): String = runCatching {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(intent)
        "已交给系统安装器，确认后自动出现在列表"
    }.getOrElse { "安装失败：${it.message}" }

    /** 跳系统卸载确认页。 */
    fun uninstall(ctx: Context, pkg: String): String = runCatching {
        val intent = android.content.Intent(
            android.content.Intent.ACTION_DELETE, Uri.parse("package:$pkg"),
        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        "已打开系统卸载确认"
    }.getOrElse { "卸载失败：${it.message}" }

    /** 拉起插件入口 Activity。 */
    fun launch(ctx: Context, pkg: String): String {
        val p = list(ctx, loadTools = false).find { it.pkg == pkg }
            ?: return "未找到插件 $pkg（可能未安装）"
        if (!p.enabled) return "插件「${p.name}」已停用，先在插件页开启"
        val intent = p.launchIntent ?: return "插件「${p.name}」没有可启动的入口 Activity"
        runCatching {
            ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { return "启动失败：${it.message}" }
        return "已启动插件「${p.name}」"
    }

    /** 契约说明文本（插件页展示 + 复制给开发者用）。 */
    fun contractDoc(): String = """
        ［Seltran APK 插件契约］
        插件是独立安装的普通 APK，三层能力按需实现。

        ① 声明层（必需）—— AndroidManifest 的 <application> 内：
           <meta-data android:name="com.seltran.plugin" android:value="插件显示名"/>
           <meta-data android:name="com.seltran.plugin.desc" android:value="一句话说明"/>

        ② 能力层（可选，让 AI 能调用插件）：
           <meta-data android:name="com.seltran.plugin.provider" android:value="com.example.demo.seltran"/>
           <provider android:name=".SeltranPluginProvider"
                     android:authorities="com.example.demo.seltran"
                     android:exported="true"/>

           Provider 实现 ContentProvider.call()：
           · "list_tools" → Bundle.putString("tools", JSON 数组)
             元素格式：{"name":"demo_echo","description":"回显输入",
                        "parameters":{"type":"object","properties":{"text":{"type":"string"}}}}
           · "invoke"（arg = 工具原名，extras 含 "args" = 参数 JSON）
             → Bundle.putString("result", 字符串结果)

        ③ 启动层（可选）：有 launcher Activity 即可被 AI 直接拉起。

        工具对 AI 暴露为 plugin_<包名去点>_<工具名>；用户可在插件页停用，停用后不暴露任何工具。
    """.trimIndent()
}
