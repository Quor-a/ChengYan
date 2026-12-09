package com.seltran.kaleidobox.samples

import com.seltran.kaleidobox.core.engine.InvokeContext
import com.seltran.kaleidobox.core.engine.KaleidoToolkit
import com.seltran.kaleidobox.core.engine.ToolkitHost
import com.seltran.kaleidobox.core.model.KValue
import com.seltran.kaleidobox.core.ui.*
import com.seltran.kaleidobox.core.util.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 真能力插件：APK 逆向（完整 app）。
 * 走宿主的 [app.apk.list] / [app.apk.info] / [app.apk.pull] / [app.apk.dex]
 * （均基于 Android PackageManager + ZipFile），实现一个完整的 APK 分析器：
 *   应用列表（关键字过滤 / 系统应用开关 / 打开即加载）→
 *   应用详情（版本 / 体积 / 安装更新时间 / targetSdk / minSdk / 源码路径）→
 *   四大组件 / 权限 / 签名 → 拉取 APK 到私有目录 → 列出内部 DEX → 一键导出。
 */
class ApkToolToolkit : KaleidoToolkit {

    private var host: ToolkitHost? = null

    override fun attach(host: ToolkitHost) { this.host = host }

    override fun invoke(fn: String, args: KValue, ctx: InvokeContext): KValue = when (fn) {
        "about_apk" -> KValue.Str("APK 逆向：列应用、查组件/权限/签名/体积/版本、拉取 APK、列内部 DEX。")
        "render" -> KValue.Str(Json.write(UiCodec.encode(buildUi(args))))
        "onAction" -> handleAction(args)
        else -> KValue.fail("E_NO_FN", "未知函数: $fn")
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(args: KValue): UiNode {
        val state = SamplesUi.readState(args)
        val tab = (state["tab"] as? String) ?: "list"
        val filter = (state["filter"] as? String) ?: ""
        val withSystem = (state["withSystem"] as? String) == "1"
        val selected = (state["selected"] as? String) ?: ""
        // 打开即自动加载应用列表（不依赖用户先点"刷新"），否则首屏是空的、像坏了。
        var apps = strMaps(state, "apps")
        if (apps.isEmpty()) apps = fetchApps(filter, withSystem)
        val info = (state["info"] as? Map<*, *>)?.mapKeys { it.key.toString() } ?: emptyMap<String, Any?>()
        val dexList = strMaps(state, "dexList")
        val pulled = (state["pulled"] as? String) ?: ""
        // 逆向页的输出：标题 + 逐行文本（清单 XML / 文件结构 / DEX 字符串 / 证书）
        val revTitle = (state["revTitle"] as? String) ?: ""
        val revLines = (state["revLines"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        val sortMode = ((state["sort"] as? String).orEmpty().ifBlank { "size" })
        val sortLabel = when (sortMode) {
            "name" -> "名称"
            "system" -> "系统优先"
            else -> "体积"
        }

        val content = buildList<UiNode> {
            // 顶部分段：两页并列，横排紧凑胶囊（不再各占半行大药丸）
            add(
                SamplesUi.segments(
                    "tab",
                    listOf(
                        "tab_list" to "应用列表",
                        "tab_detail" to "应用详情",
                        "tab_rev" to "逆向分析",
                    ),
                    when (tab) {
                        "rev" -> "tab_rev"
                        "detail" -> "tab_detail"
                        else -> "tab_list"
                    },
                )
            )
            when {
                tab == "list" -> addAll(listTab(state, apps, filter, withSystem, sortMode, sortLabel))
                tab == "rev" && selected.isNotEmpty() -> addAll(
                    revTab(selected, revTitle, revLines, info)
                )
                tab == "rev" -> {
                    add(SamplesUi.hint("rev_non", "逆向分析要先选一个应用。"))
                    add(SamplesUi.secondary("back", "去应用列表"))
                }
                selected.isNotEmpty() -> addAll(
                    detailTab(selected, info, apps, dexList, pulled)
                )
                else -> {
                    add(SamplesUi.hint("e", "还没有选择应用。回「应用列表」点一个应用即可进入详情。"))
                    add(SamplesUi.secondary("back", "去应用列表"))
                }
            }
        }
        return SamplesUi.scrollPage("root", content = content)
    }

    // ---- 应用列表 ----

    private fun listTab(
        state: Map<String, Any?>,
        apps: List<Map<String, String>>,
        filter: String,
        withSystem: Boolean,
        sortMode: String,
        sortLabel: String,
    ): List<UiNode> = buildList {
        add(
            SamplesUi.field(
                "filter", "搜索包名 / 应用名", Bound.Ref("filter"), Action.of("filter"),
                singleLine = true, minH = 52, gap = 8,
            )
        )
        // 工具动作一律进同一条横滚工具条，绝不竖排
        add(
            SamplesUi.chipRow(
                "tools",
                listOf(
                    SamplesUi.chip("sort", "排序 · $sortLabel"),
                    SamplesUi.chip("withSystem", "系统应用 · " + (if (withSystem) "开" else "关"), on = withSystem),
                    SamplesUi.chip("refresh", "刷新"),
                    SamplesUi.chip("exportList", "导出列表", gap = 0),
                ),
            )
        )
        val shownApps = when (sortMode) {
            "name" -> apps.sortedBy { it["label"].orEmpty().lowercase() }
            "system" -> apps.sortedWith(
                compareByDescending<Map<String, String>> { it["system"] == "true" }
                    .thenByDescending { it["size"]?.toLongOrNull() ?: 0L }
            )
            else -> apps.sortedByDescending { it["size"]?.toLongOrNull() ?: 0L }
        }
        add(
            SamplesUi.caption(
                "count",
                "共 ${apps.size} 个" + if (filter.isBlank()) "" else " · 关键字「$filter」" +
                    " · 显示 ${shownApps.size} 个",
            )
        )
        if (shownApps.isEmpty()) {
            add(SamplesUi.hint("empty", "没有匹配的应用。清空关键字，或把「系统应用」打开。"))
        }
        // 列表用"行"，不是按钮：一行一个应用，左侧名称+包名/版本，右侧体积，整行可点进详情
        shownApps.take(120).forEach { app ->
            val pkg = app["pkg"].orEmpty()
            if (pkg.isEmpty()) return@forEach
            val label = app["label"]?.ifBlank { pkg } ?: pkg
            val ver = app["versionName"].orEmpty()
            val size = fmtSize(app["size"]?.toLongOrNull() ?: 0L)
            val sysTag = if (app["system"] == "true") " · 系统应用" else ""
            add(
                SamplesUi.rowItem(
                    "app_$pkg",
                    title = label,
                    sub = "$pkg · v$ver$sysTag",
                    right = size,
                    action = Action.of("select", "pkg" to pkg, "label" to label),
                )
            )
        }
        if (shownApps.size > 120) {
            add(SamplesUi.hint("more", "只显示前 120 个（共 ${shownApps.size} 个）。用搜索缩小范围更省事。"))
        }
    }

    // ---- 应用详情 ----

    private fun detailTab(
        selected: String,
        info: Map<String, Any?>,
        apps: List<Map<String, String>>,
        dexList: List<Map<String, String>>,
        pulled: String,
    ): List<UiNode> = buildList {
        val sel = apps.firstOrNull { it["pkg"] == selected } ?: emptyMap()
        val name = info["label"]?.toString() ?: sel["label"] ?: selected
        val pkg = info["pkg"]?.toString() ?: selected
        val verName = info["versionName"]?.toString() ?: sel["versionName"] ?: "-"

        // 抬头：一行大标题 + 一行包名/版本，比一堆 Field 行更像"应用详情页"
        add(
            UiNode.Box(
                "head",
                modifier = Mod(
                    width = Size.Fill, background = SamplesUi.C.surface, cornerRadius = 12,
                    padding = Edges.all(14), margin = Edges(0, 0, 0, 10),
                ),
                children = listOf(
                    UiNode.Column(
                        "head_c",
                        children = listOf(
                            UiNode.Text("head_t", Bound.Lit(name), TypeStyle.TITLE, color = SamplesUi.C.ink, maxLines = 1),
                            UiNode.Text(
                                "head_s", Bound.Lit("$pkg · v$verName"), TypeStyle.CAPTION,
                                color = SamplesUi.C.ink3, maxLines = 1,
                                modifier = Mod(padding = Edges(0, 3, 0, 0)),
                            ),
                        ),
                    )
                ),
            )
        )

        val rows = listOf(
            "版本名" to verName,
            "版本号" to (sel["versionCode"] ?: "-"),
            "APK 体积" to fmtSize(sel["size"]?.toLongOrNull() ?: 0L),
            "targetSdk" to (sel["targetSdk"]?.takeIf { it != "0" } ?: "-"),
            "minSdk" to (sel["minSdk"]?.takeIf { it != "0" } ?: "-"),
            "UID" to (sel["uid"] ?: "-"),
            "安装时间" to fmtTime(sel["installTime"]),
            "更新时间" to fmtTime(sel["updateTime"]),
            "源码路径" to (info["sourceDir"]?.toString() ?: sel["sourceDir"] ?: "-"),
        )
        add(SamplesUi.caption("sec_base", "基本信息"))
        add(SamplesUi.infoCard("ic", rows))

        val act = (info["activities"] as? List<*>) ?: emptyList<Any?>()
        val svc = (info["services"] as? List<*>) ?: emptyList<Any?>()
        val rcv = (info["receivers"] as? List<*>) ?: emptyList<Any?>()
        val prv = (info["providers"] as? List<*>) ?: emptyList<Any?>()
        val perms = (info["permissions"] as? List<*>) ?: emptyList<Any?>()
        val sigs = (info["signatures"] as? List<*>) ?: emptyList<Any?>()
        add(
            SamplesUi.caption(
                "sum",
                "活动 ${act.size} · 服务 ${svc.size} · 接收器 ${rcv.size} · 提供者 ${prv.size} · 权限 ${perms.size} · 签名 ${sigs.size}",
                top = 2,
            )
        )
        val lines = buildList<String> {
            act.map { it.toString() }.forEach { add("Activity: $it") }
            svc.map { it.toString() }.forEach { add("Service: $it") }
            rcv.map { it.toString() }.forEach { add("Receiver: $it") }
            prv.map { it.toString() }.forEach { add("Provider: $it") }
            perms.map { it.toString() }.forEach { add("Perm: $it") }
            sigs.map { it.toString() }.forEach { add("Sig: $it") }
        }
        add(SamplesUi.codeBlock("comp", lines, "（无组件信息，可能清单解析受限）", label = "组件 / 权限 / 签名", minH = 240))

        if (dexList.isNotEmpty()) {
            add(SamplesUi.caption("dl", "DEX 文件 ${dexList.size} 个"))
            add(
                SamplesUi.codeBlock(
                    "dex", dexList.map { "· ${it["name"]}  (${fmtSize(it["size"]?.toLongOrNull() ?: 0L)})" },
                    "（没有列出 DEX）", minH = 110,
                )
            )
        }
        if (pulled.isNotEmpty()) {
            add(SamplesUi.codeBlock("pulled", listOf(pulled), "", label = "已拉取到", minH = 56))
        }

        add(SamplesUi.caption("sec_act", "操作", top = 2))
        add(
            SamplesUi.chipRow(
                "acts",
                listOf(
                    SamplesUi.chip("tab_rev", "逆向分析", on = true),
                    SamplesUi.chip("pull", "拉取 APK"),
                    SamplesUi.chip("dex", "列内部 DEX"),
                    SamplesUi.chip("openApp", "打开应用", gap = 0),
                ),
                bottom = 6,
            )
        )
        add(
            SamplesUi.chipRow(
                "copies",
                listOf(
                    SamplesUi.chip("copyPerms", "复制权限"),
                    SamplesUi.chip("copyAll", "复制全部信息"),
                    SamplesUi.chip("copyPath", "复制 APK 路径", gap = 0),
                ),
            )
        )
        add(SamplesUi.link("back", "← 返回应用列表"))
    }

    // ---- 逆向分析 ----

    private fun revTab(
        selected: String,
        title: String,
        lines: List<String>,
        info: Map<String, Any?>,
    ): List<UiNode> = buildList {
        val name = info["label"]?.toString() ?: selected
        add(SamplesUi.section("rvh", "逆向分析 · $name"))
        add(SamplesUi.caption("rvp", selected))
        add(
            SamplesUi.chipRow(
                "rv_tools",
                listOf(
                    SamplesUi.chip("revManifest", "清单原文", on = title == "清单原文"),
                    SamplesUi.chip("revZip", "文件结构", on = title == "文件结构"),
                    SamplesUi.chip("revStrings", "DEX 字符串", on = title == "DEX 字符串"),
                    SamplesUi.chip("revCert", "签名证书", on = title == "签名证书"),
                    SamplesUi.chip("tab_detail", "返回详情", gap = 0),
                ),
            )
        )
        if (lines.isEmpty()) {
            add(
                SamplesUi.hint(
                    "rv_empty",
                    "选上面任一项开始解析：\n" +
                        "· 清单原文 —— AndroidManifest.xml 从二进制解成可读 XML（组件/权限/intent-filter 全在里面）\n" +
                        "· 文件结构 —— dex / so / res / assets / META-INF 分组与体积，顺带提示是否加固\n" +
                        "· DEX 字符串 —— 从 DEX 字节里捞类名、字段、提示文案、URL\n" +
                        "· 签名证书 —— 主体 / 签发者 / 序列号 / 有效期 / SHA-256",
                )
            )
        } else {
            add(SamplesUi.codeBlock("rv_body", lines, "", label = title, minH = 430))
            add(
                SamplesUi.chipRow(
                    "rv_acts",
                    listOf(
                        SamplesUi.chip("copyRev", "复制结果"),
                        SamplesUi.chip("exportRev", "导出为文本到剪贴板", gap = 0),
                    ),
                )
            )
        }
    }

    // ---------------------------------------------------------------- 行为

    private fun handleAction(args: KValue): KValue {
        val obj = (args as? KValue.Obj)?.value ?: emptyMap()
        val state = SamplesUi.readState(args)
        val actionId = obj["actionId"]?.asString() ?: ""
        val payload = (obj["payload"] as? KValue.Obj)?.value ?: emptyMap()
        var tab = (state["tab"] as? String) ?: "list"
        var filter = (state["filter"] as? String) ?: ""
        var sort = (state["sort"] as? String) ?: "size"
        var withSystem = (state["withSystem"] as? String) == "1"
        var selected = (state["selected"] as? String) ?: ""
        var apps = strMaps(state, "apps").toMutableList()
        var info = (state["info"] as? Map<*, *>)?.mapKeys { it.key.toString() } ?: emptyMap<String, Any?>()
        var dexList = strMaps(state, "dexList").toMutableList()
        var pulled = (state["pulled"] as? String) ?: ""
        var revTitle = (state["revTitle"] as? String) ?: ""
        var revLines = (state["revLines"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()

        when (actionId) {
            "tab_list" -> { tab = "list"; selected = "" }
            "tab_detail" -> tab = if (selected.isNotEmpty()) "detail" else "list"
            "tab_rev" -> tab = if (selected.isNotEmpty()) "rev" else "list"
            // -- 逆向四件套：全部走宿主的只读解析能力 --
            "revManifest" -> {
                val r = host?.call("app.apk.axml", KValue.obj("pkg" to selected)) ?: KValue.Null
                revTitle = "清单原文"
                val text = (r as? KValue.Obj)?.value?.get("text")?.asString().orEmpty()
                revLines = if (text.isNotBlank()) text.lines().take(700)
                else listOf("解析失败：" + errText(r))
            }
            "revZip" -> {
                val r = host?.call("app.apk.zip", KValue.obj("pkg" to selected)) ?: KValue.Null
                revTitle = "文件结构"
                revLines = if (r is KValue.Obj) zipLines(r) else listOf("读取失败：" + errText(r))
            }
            "revStrings" -> {
                val r = host?.call(
                    "app.apk.strings",
                    KValue.obj("pkg" to selected, "limit" to KValue.I64(300L)),
                ) ?: KValue.Null
                revTitle = "DEX 字符串"
                revLines = ((r as? KValue.Arr)?.value?.mapNotNull { it.asString() } ?: emptyList())
                    .ifEmpty { listOf("没读到字符串：" + errText(r)) }
            }
            "revCert" -> {
                val r = host?.call("app.apk.cert", KValue.obj("pkg" to selected)) ?: KValue.Null
                revTitle = "签名证书"
                val box = (r as? KValue.Obj)?.value
                revLines = if (box == null) {
                    listOf("读取失败：" + errText(r))
                } else {
                    buildList {
                        add("多重签名：${if ((box["multiSigner"] as? KValue.Bool)?.value == true) "是" else "否"}")
                        add("APK Signature Scheme v1（jar 签名）：${if ((box["v1"] as? KValue.Bool)?.value == true) "有" else "无"}")
                        val certs = (box["certs"] as? KValue.Arr)?.value ?: emptyList()
                        certs.forEachIndexed { i, c ->
                            add("")
                            add("— 证书 ${i + 1} —")
                            val m = (c as? KValue.Obj)?.value ?: return@forEachIndexed
                            listOf("subject", "issuer", "serial", "notBefore", "notAfter", "sigAlg", "pubKey", "sha256", "sha1")
                                .forEach { k -> m[k]?.asString()?.let { v -> add("$k: $v") } }
                        }
                        if (certs.isEmpty()) add("（没有证书信息）")
                    }
                }
            }
            "copyRev" -> {
                host?.call("ui.clipboard", KValue.obj("text" to revLines.joinToString("\n")))
                host?.call("ui.toast", KValue.obj("text" to "已复制 ${revLines.size} 行"))
            }
            "exportRev" -> {
                val head = "# $revTitle · $selected\n"
                host?.call("ui.clipboard", KValue.obj("text" to head + revLines.joinToString("\n")))
                host?.call("ui.toast", KValue.obj("text" to "已导出到剪贴板"))
            }
            "filter" -> filter = payload["value"]?.asString() ?: ""
            "withSystem" -> { withSystem = !withSystem; apps = fetchApps(filter, withSystem).toMutableList() }
            "refresh" -> apps = fetchApps(filter, withSystem).toMutableList()
            "select" -> {
                selected = payload["pkg"]?.asString() ?: ""
                val r = host?.call("app.apk.info", KValue.obj("pkg" to selected)) ?: KValue.Null
                info = (r as? KValue.Obj)?.value?.mapValues { v -> kvToAny(v.value) } ?: emptyMap()
                dexList = mutableListOf()
                pulled = ""
                tab = "detail"
            }
            "pull" -> {
                if (selected.isNotEmpty()) {
                    val r = host?.call("app.apk.pull", KValue.obj("pkg" to selected)) ?: KValue.Null
                    val msg = when (r) {
                        is KValue.Obj -> "已拉取：${r.value["name"]?.asString()}（${fmtSize(r.value["size"]?.asLongOr() ?: 0L)}）"
                        is KValue.Err -> "[${r.code}] ${r.message}"
                        else -> "（无响应）"
                    }
                    pulled = when (r) {
                        is KValue.Obj -> r.value["absPath"]?.asString() ?: msg
                        else -> msg
                    }
                    host?.call("ui.toast", KValue.obj("text" to msg))
                }
            }
            "dex" -> {
                if (selected.isNotEmpty()) {
                    val r = host?.call("app.apk.dex", KValue.obj("pkg" to selected)) ?: KValue.Null
                    dexList = (r as? KValue.Arr)?.value?.mapNotNull { objToMap(it) }?.toMutableList() ?: mutableListOf()
                    host?.call("ui.toast", KValue.obj("text" to "DEX 共 ${dexList.size} 个"))
                }
            }
            "copyPerms" -> {
                val perms = (info["permissions"] as? List<*>)?.joinToString("\n") { it.toString() } ?: "（无权限）"
                host?.call("ui.clipboard", KValue.obj("text" to perms))
                host?.call("ui.toast", KValue.obj("text" to "权限已复制"))
            }
            "copyAll" -> {
                val sel = apps.firstOrNull { it["pkg"] == selected } ?: emptyMap()
                val sb = StringBuilder()
                sb.appendLine("包名: $selected")
                sb.appendLine("版本: ${sel["versionName"] ?: "-"} (${sel["versionCode"] ?: "-"})")
                sb.appendLine("体积: ${fmtSize(sel["size"]?.toLongOrNull() ?: 0L)}")
                sb.appendLine("targetSdk: ${sel["targetSdk"] ?: "-"}  minSdk: ${sel["minSdk"] ?: "-"}")
                sb.appendLine("路径: ${info["sourceDir"] ?: sel["sourceDir"] ?: "-"}")
                (info["permissions"] as? List<*>)?.forEach { sb.appendLine("Perm: $it") }
                host?.call("ui.clipboard", KValue.obj("text" to sb.toString()))
                host?.call("ui.toast", KValue.obj("text" to "信息已复制"))
            }
            "sort" -> sort = when (sort) {
                "size" -> "name"; "name" -> "system"; else -> "size"
            }
            "exportList" -> {
                // 把当前列表导成文本进剪贴板：排查/汇报时能直接贴出去
                val text = buildString {
                    appendLine("应用列表 · 共 ${apps.size} 个（过滤：${filter.ifBlank { "无" }}）")
                    apps.forEach { r ->
                        appendLine(
                            r["label"].orEmpty() + " | " + r["pkg"].orEmpty() + " | v" +
                                r["versionName"].orEmpty() + " | " +
                                fmtSize(r["size"]?.toLongOrNull() ?: 0L)
                        )
                    }
                }
                host?.call("ui.clipboard", KValue.obj("text" to text))
                host?.call("ui.toast", KValue.obj("text" to "已导出 ${apps.size} 条"))
            }
            "openApp" -> {
                val pkg = selected.ifBlank { payload["pkg"]?.asString() ?: "" }
                val appCtx = host?.appContext
                if (pkg.isBlank()) {
                    host?.call("ui.toast", KValue.obj("text" to "先选一个应用"))
                } else if (appCtx == null) {
                    host?.call("ui.toast", KValue.obj("text" to "宿主没给应用上下文，打不开"))
                } else {
                    val ok = runCatching {
                        val it = appCtx.hostContext.packageManager.getLaunchIntentForPackage(pkg)
                            ?: throw IllegalStateException("没有启动入口（纯服务/系统组件）")
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        appCtx.hostContext.startActivity(it)
                    }.isSuccess
                    host?.call("ui.toast", KValue.obj("text" to if (ok) "已打开 $pkg" else "打不开 $pkg"))
                }
            }
            "copyPath" -> {
                val path = pulled.ifBlank {
                    val sel = apps.firstOrNull { it["pkg"] == selected }
                    (info["sourceDir"]?.toString() ?: sel?.get("sourceDir") ?: "")
                }
                host?.call("ui.clipboard", KValue.obj("text" to path))
                host?.call("ui.toast", KValue.obj("text" to if (path.isBlank()) "没有可用路径" else "路径已复制"))
            }
            "back" -> { tab = "list"; selected = "" }
        }
        return KValue.obj(
            "tab" to tab, "filter" to filter, "sort" to sort,
            "withSystem" to (if (withSystem) "1" else "0"),
            "selected" to selected, "apps" to apps, "info" to info,
            "dexList" to dexList, "pulled" to pulled,
            "revTitle" to revTitle, "revLines" to revLines,
        )
    }

    // ---------------------------------------------------------------- 工具

    private fun fetchApps(filter: String, withSystem: Boolean): List<Map<String, String>> {
        val r = host?.call(
            "app.apk.list",
            KValue.obj("filter" to filter, "withSystem" to KValue.Bool(withSystem)),
        ) ?: KValue.Null
        return (r as? KValue.Arr)?.value?.mapNotNull { objToMap(it) } ?: emptyList()
    }

    private fun strMaps(state: Map<String, Any?>, key: String): List<Map<String, String>> {
        val v = state[key]
        return (v as? List<*>)?.mapNotNull { it as? Map<*, *> }
            ?.map { m -> m.mapKeys { it.key.toString() }.mapValues { it.value?.toString() ?: "" } }
            ?: emptyList()
    }

    private fun objToMap(kv: KValue): Map<String, String>? {
        val o = (kv as? KValue.Obj) ?: return null
        return o.value.mapValues { it.value.asString() }
    }

    private fun kvToAny(kv: KValue): Any? = when (kv) {
        is KValue.Obj -> kv.value.mapValues { kvToAny(it.value) }
        is KValue.Arr -> kv.value.map { kvToAny(it) }
        is KValue.Str -> kv.value
        is KValue.I64 -> kv.value
        is KValue.F64 -> kv.value
        is KValue.Bool -> kv.value
        is KValue.Null -> null
        else -> kv.asString()
    }

    /** 错误对象 → 一句人话。 */
    private fun errText(r: KValue): String = when (r) {
        is KValue.Err -> "[${r.code}] ${r.message}"
        KValue.Null -> "宿主没响应"
        else -> r.asString().take(200)
    }

    /** 文件结构 → 逐行文本（每组一段，只列大头，避免几百行灌满）。 */
    private fun zipLines(r: KValue.Obj): List<String> {
        val box = r.value
        val groups = (box["groups"] as? KValue.Obj)?.value ?: emptyMap()
        val total = (box["total"] as? KValue.I64)?.value ?: 0L
        val count = (box["count"] as? KValue.I64)?.value ?: 0L
        val labels = mapOf(
            "dex" to "DEX（代码）",
            "so" to "SO（原生库）",
            "res" to "res（资源）",
            "assets" to "assets（资产）",
            "meta" to "META-INF（签名/清单）",
            "other" to "其他",
        )
        return buildList {
            add("共 $count 个文件 · 解压后 ${fmtSize(total)}")
            val hint = box["hint"]?.asString().orEmpty()
            if (hint.isNotBlank()) add("⚠ $hint")
            listOf("dex", "so", "res", "assets", "meta", "other").forEach { key ->
                val arr = (groups[key] as? KValue.Arr)?.value ?: emptyList()
                if (arr.isEmpty()) return@forEach
                val sum = arr.sumOf { ((it as? KValue.Obj)?.value?.get("size") as? KValue.I64)?.value ?: 0L }
                add("")
                add("【${labels[key] ?: key}】${arr.size} 个 · ${fmtSize(sum)}")
                arr.take(45).forEach { item ->
                    val m = (item as? KValue.Obj)?.value ?: return@forEach
                    val n = m["name"]?.asString().orEmpty()
                    val sz = (m["size"] as? KValue.I64)?.value ?: 0L
                    add("  $n    ${fmtSize(sz)}")
                }
                if (arr.size > 45) add("  … 还有 ${arr.size - 45} 个（导出后看全量）")
            }
        }
    }

    private fun fmtSize(b: Long): String = when {
        b <= 0 -> "-"
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
        else -> "%.2f MB".format(b / 1024.0 / 1024.0)
    }

    private fun fmtTime(s: String?): String {
        val ms = s?.toLongOrNull() ?: 0L
        if (ms <= 0) return "-"
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
        }.getOrDefault("-")
    }
}
