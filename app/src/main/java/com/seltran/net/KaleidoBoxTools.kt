package com.seltran.net

import android.content.Context
import com.seltran.kaleido.KaleidoBoot
import com.seltran.kaleidobox.android.KaleidoBoxBridge
import com.seltran.kaleidobox.android.KaleidoBoxHost
import com.seltran.kaleidobox.core.KaleidoRuntime
import com.seltran.kaleidobox.core.model.KValue
import com.seltran.kaleidobox.core.registry.DirectoryPackageSource
import com.seltran.kaleidobox.core.registry.InstallSource
import com.seltran.kaleidobox.core.util.Json
import com.seltran.kaleidobox.samples.KaleidoCatalog
import com.seltran.kaleidobox.samples.PluginScaffold
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.json.JSONObject
import java.io.File

/**
 * 工具包运行器（KaleidoBox）的 AI 入口 —— 一个工具、八个动作。
 * 为什么收成一个而不是八个：和 `browser` / `speak` 同一条规矩（用户裁定
 * 「不管多少个动作，一个工具调用」）。模型一次调用就能"看目录 → 装包 → 看单元 → 调它"，
 * 省 token 也让整段操作有原子语义。
 * 真正的能力解析 / 引擎加载 / 宿主桥接 / 端侧编译都在 `:kaleidobox` 模块里，
 * 这里只是一层薄门面，不新增逻辑。
 */
object KaleidoBoxTools {

    const val TOOL = "kaleidobox"

    fun owns(name: String): Boolean = name == TOOL

    fun definitionsJson(): List<JsonElement> = listOf(
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", TOOL)
                put(
                    "description",
                    "工具包运行器：以进程内 JVM/Dex 引擎运行工具包（插件 = 一个 App，有界面也有可调用单元）。" +
                        "支持「AI 写 Java 源码 → 端侧 ecj→d8 编译 → 装上直接跑」。\n" +
                        "动作：\n" +
                        "· list：列出已装工具包暴露的单元（这些单元同时也作为 AI 工具出现，可直接调）。\n" +
                        "· catalog：看工具包目录（内置真插件：AI 助手/终端/设备信息/剪贴板/联网请求/APK 逆向/WebUI/世界书）。\n" +
                        "· install：从目录装一个，参数 id（catalog 里的 id）。\n" +
                        "· install_file / install_url：装本地 .zip 包（path）或从链接装（url）。\n" +
                        "· write：写 Java 源码 → 端侧编译成 dex → 安装。参数 source / className（= public 类名全名）。\n" +
                        "· invoke：调单元，参数 name（unit 名或 pkgId:unit）+ args（JSON）。\n" +
                        "· uninstall：卸包，参数 id。\n" +
                        "Java 单元骨架（写源码照此实现，只 import KaleidoToolkit / ToolkitHost / InvokeContext / KValue）：\n" +
                        PluginScaffold.JAVA_TEMPLATE,
                )
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("action") {
                            put("type", "string")
                            put("description", "list / catalog / install / install_file / install_url / write / invoke / uninstall")
                            putJsonArray("enum") {
                                listOf("list", "catalog", "install", "install_file", "install_url", "write", "invoke", "uninstall")
                                    .forEach { add(JsonPrimitive(it)) }
                            }
                        }
                        putJsonObject("id") { put("type", "string"); put("description", "install / uninstall 的包 id") }
                        putJsonObject("name") { put("type", "string"); put("description", "invoke 的单元名（或 pkgId:unit）") }
                        putJsonObject("args") { put("type", "string"); put("description", "invoke 的 JSON 参数，默认 {}") }
                        putJsonObject("dir") { put("type", "string"); put("description", "install 时的工具包目录（须含 kaleido.json）") }
                        putJsonObject("path") { put("type", "string"); put("description", "install_file 的 .zip 绝对路径") }
                        putJsonObject("url") { put("type", "string"); put("description", "install_url 的下载地址") }
                        putJsonObject("source") { put("type", "string"); put("description", "write 的完整 Java 源码") }
                        putJsonObject("className") { put("type", "string"); put("description", "write 的入口类全名（= 源码 public 类名）") }
                        putJsonObject("pkgName") { put("type", "string"); put("description", "write 的包展示名") }
                        putJsonObject("desc") { put("type", "string"); put("description", "write 的包描述") }
                        putJsonObject("units") { put("type", "string"); put("description", "write 的单元名，逗号分隔") }
                        putJsonObject("trusted") { put("type", "boolean"); put("description", "install 时是否预授危险能力") }
                    }
                    putJsonArray("required") { add(JsonPrimitive("action")) }
                }
            }
        },
    )

    fun execute(ctx: Context, name: String, argsJson: String): String {
        if (!KaleidoBoot.ensure(ctx)) {
            return "工具包运行器尚未就绪（初始化失败），请稍后重试或打开「工具箱」页看一眼状态。"
        }
        val a = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        val action = a.optString("action", "").trim().lowercase()
        return try {
            when (action) {
                "list" -> doList()
                "catalog" -> doCatalog()
                "install" -> doInstall(ctx, a)
                "install_file" -> {
                    val path = a.optString("path").trim()
                    if (path.isEmpty()) "install_file 需要 path（.zip 绝对路径）"
                    else {
                        val f = File(path)
                        if (!f.isFile) "包不存在：$path"
                        else claim(KaleidoBoxBridge.installZip(ctx, f), "已安装")
                    }
                }
                "install_url" -> {
                    val url = a.optString("url").trim()
                    if (url.isEmpty()) "install_url 需要 url"
                    else claim(KaleidoBoxBridge.installUrl(ctx, url), "已安装")
                }
                "write" -> doWrite(ctx, a)
                "invoke" -> doInvoke(a)
                "uninstall" -> {
                    val id = a.optString("id").ifBlank { a.optString("pkgId") }.trim()
                    if (id.isEmpty()) "uninstall 需要 id"
                    else claim(KaleidoBoxBridge.uninstall(id), "已卸载 $id")
                }
                else -> "未知 action：'$action'（支持 list / catalog / install / install_file / install_url / write / invoke / uninstall）"
            }
        } catch (e: Throwable) {
            "工具包运行器执行失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun doList(): String {
        val schemas = KaleidoBoxHost.get().runtime.toolSchemas()
        if (schemas.isEmpty()) {
            return "当前没有已装工具包暴露的单元。先用 catalog 看目录，install 一个再 list。"
        }
        return "已装单元（${schemas.size}）：\n" + Json.write(schemas)
    }

    private fun doCatalog(): String {
        val entries = KaleidoCatalog.entries
        val arr = entries.map { e ->
            mapOf(
                "id" to e.id,
                "name" to e.displayName,
                "type" to e.kind.name,
                "desc" to e.descZh,
            )
        }
        return "工具包目录（${entries.size} 个，BUILTIN=已编入安装包 / SRC=设备内编译）：\n" + Json.write(arr)
    }

    private fun doInstall(ctx: Context, a: JSONObject): String {
        val id = a.optString("id").ifBlank { a.optString("name") }.trim()
        if (id.isEmpty()) return "install 需要 id（先 catalog 看有哪些）"
        // 目录里的内置包走 KaleidoBoxBridge（含端侧编译分支）；也允许直接给目录路径
        val out = if (KaleidoCatalog.find(id) != null) {
            KaleidoBoxBridge.installCatalogEntry(ctx, id)
        } else {
            val dir = a.optString("dir").trim()
            if (dir.isEmpty()) return "目录里没有 $id；若装自有包请给 dir（含 kaleido.json 的目录）"
            val root = File(dir)
            if (!root.isDirectory || !File(root, "kaleido.json").exists()) {
                return "不是合法工具包：$dir（需含 kaleido.json）"
            }
            runCatching {
                val rec = KaleidoBoxHost.get().runtime.install(
                    DirectoryPackageSource(root),
                    KaleidoRuntime.InstallOptions(
                        trusted = a.optBoolean("trusted", false),
                        source = InstallSource.SIDELOAD,
                    ),
                )
                KValue.obj("ok" to true, "id" to rec.id, "version" to rec.version.toString())
            }.getOrElse { KValue.fail("E_INSTALL", it.message ?: it.javaClass.simpleName) }
        }
        return claim(out, "已安装")
    }

    private fun doWrite(ctx: Context, a: JSONObject): String {
        val source = a.optString("source").trim()
        if (source.isEmpty()) return "write 需要 source（完整 Java 源码）"
        val className = a.optString("className").trim()
        if (className.isEmpty()) return "write 需要 className（入口类全名，= 源码 public 类名）"
        val manifest = a.optString("manifest").takeIf { it.isNotBlank() } ?: run {
            val id = a.optString("id").ifBlank { "dev.seltran.gen.plugin" }.trim()
            val nameZh = a.optString("pkgName").ifBlank { id }.trim()
            val desc = a.optString("desc").ifBlank { "AI 生成的工具包" }.trim()
            val units = a.optString("units").split(",").map { it.trim() }
                .filter { it.isNotBlank() }.map { it to "AI 生成的单元" }
            PluginScaffold.buildManifest(id, nameZh, nameZh, desc, className, units)
        }
        val out = KaleidoBoxBridge.writeAndInstall(ctx, source, className, manifest, a.optString("id"))
        if (out is KValue.Obj && out.value["ok"]?.asBoolOr() == true) {
            val log = out.value["log"]?.asString().orEmpty()
            return "已编译并安装：${out.value["id"]?.asString()}@${out.value["version"]?.asString()}" +
                "（dex ${out.value["dexSize"]?.asString() ?: "?"} 字节）\n$log"
        }
        return "编译/安装失败：${out.asString()}"
    }

    private fun doInvoke(a: JSONObject): String {
        val unit = a.optString("name").trim()
        if (unit.isEmpty()) return "invoke 需要 name（单元名或 pkgId:unit）"
        val raw = a.optString("args").ifBlank { "{}" }
        val kArgs = runCatching { Json.toK(Json.parse(raw)) }
            .getOrElse { KValue.obj("__error" to "args 不是合法 JSON") }
        return when (val out = KaleidoBoxHost.get().runtime.invokeUnit(unit, kArgs)) {
            is KValue.Err -> "调用失败 [${out.code}] ${out.message}"
            else -> runCatching { Json.write(Json.fromK(out)) }
                .getOrDefault("调用成功：${out.asString()}")
        }
    }

    /** 把 KValue 统一翻译成一句给模型看的话。 */
    private fun claim(out: KValue, okPrefix: String): String =
        if (out is KValue.Obj && out.value["ok"]?.asBoolOr() == true) {
            "$okPrefix：${out.value["id"]?.asString().orEmpty()}@${out.value["version"]?.asString().orEmpty()}"
        } else {
            "失败：${out.asString().take(300)}"
        }
}
