package com.seltran.kaleidobox.samples

import com.seltran.kaleidobox.core.util.Json
import org.json.JSONArray
import org.json.JSONObject

/**
 * 给 AI「写插件」用的脚手架生成器。
 * AI 用 kaleido 工具 action=write 时，要么直接给完整 Java 源码 + 清单，要么只给源码与少量字段、
 * 由这里生成标准清单。本对象提供：
 *  - [JAVA_TEMPLATE]：一份可直接编译的 Kotlin/Java 工具包骨架（继承 [com.seltran.kaleidobox.core.engine.KaleidoToolkitBase]，只需实现 invoke），
 *    含 greet + 一个示例 unit，AI 在此基础上填充逻辑；
 *  - [buildManifest]：从 id / 名称 / 入口类 / unit 列表生成合法 kaleido.json。
 * 这样 AI「写插件」不必记忆清单格式，也能产出能在设备内 ecj→d8 编译、DexClassLoader 加载的包。
 */
object PluginScaffold {

    /**
     * 标准 Java 工具包骨架。`<ClassName>` 需替换为 manifest 里 runtime.entry 的末段；
     * 包名随意，但必须和 className（入口类全名）一致。仓库根包建议 `com.seltran.kaleidobox.gen`。
     */
    val JAVA_TEMPLATE = """
    package com.seltran.kaleidobox.gen;

    import com.seltran.kaleidobox.core.engine.InvokeContext;
    import com.seltran.kaleidobox.core.engine.KaleidoToolkitBase;
    import com.seltran.kaleidobox.core.engine.KaleidoAppContext;
    import com.seltran.kaleidobox.core.engine.AppLifecycle;
    import com.seltran.kaleidobox.core.model.KValue;

    /**
     * 工具包入口。清单 runtime.entry 必须写本类的全限定名（含包名）。
     * 继承 KaleidoToolkitBase 而不是 implements KaleidoToolkit —— 基类已实现 attach / onAppLifecycle，
     * 这里只需写 invoke。宿主能力用 host.call("sys.now", KValue.obj()) 取，日志用 host.log("info", tag, msg)。
     */
    public class <ClassName> extends KaleidoToolkitBase {

        // 可选：插件被加载时初始化一次
        @Override
        public void onAttach(com.seltran.kaleidobox.core.engine.ToolkitHost host) {
            host.log("info", "kaleido", "工具包已加载");
        }

        // 可选：插件生命周期（App 范式）
        @Override
        public void onAppLifecycle(AppLifecycle event, KaleidoAppContext ctx) {
            if (event == AppLifecycle.CREATE) {
                ctx.mkdirs();
            }
        }

        @Override
        public KValue invoke(String fn, KValue args, InvokeContext ctx) {
            if ("greet".equals(fn)) {
                return KValue.str("你好，我是 KaleidoBox 工具包：<简述你的工具>");
            }
            if ("run".equals(fn)) {
                // args.get("x") 永远不返回 null（缺键时是 KValue.Null），读值用 asString / asLongOr / asBoolOr
                String input = args.get("input").asString();
                if (input.isEmpty()) {
                    return KValue.err("E_ARGS", "缺少 input");
                }
                return KValue.objOf("ok", true, "echo", input);
            }
            return KValue.err("E_NO_FN", "未知函数: " + fn);
        }
    }
    """.trimIndent()

    /**
     * 由少量字段生成标准 kaleido.json。
     * @param units 每个 unit 的 (名字, 描述)；会自动加上 greet。
     */
    fun buildManifest(
        id: String,
        nameZh: String,
        nameEn: String,
        descZh: String,
        entryClass: String,
        units: List<Pair<String, String>> = emptyList(),
        capabilities: List<String> = emptyList(),
    ): String {
        val manifest = JSONObject().apply {
            put("schema", 1)
            put("id", id.ifBlank { "dev.kaleidobox.gen.plugin" })
            put("version", "1.0.0")
            put("name", JSONObject().put("zh", nameZh.ifBlank { id }).put("en", nameEn.ifBlank { nameZh }))
            put("description", JSONObject().put("zh", descZh).put("en", descZh))
            put("authors", JSONArray().put("Seltran"))
            put("keywords", JSONArray().put("ai").put("gen"))
            put(
                "runtime", JSONArray().put(
                    JSONObject()
                        .put("id", "main")
                        .put("lang", "java")
                        .put("engine", "jvm_dex")
                        .put("entry", entryClass)
                )
            )
            val unitArr = JSONArray()
            unitArr.put(
                JSONObject().put("name", "greet").put("runtime", "main").put("target", "main:greet")
                    .put("title", JSONObject().put("zh", "打招呼")).put("description", "返回工具说明")
            )
            units.forEach { (n, d) ->
                unitArr.put(
                    JSONObject().put("name", n).put("runtime", "main").put("target", "main:$n")
                        .put("title", JSONObject().put("zh", n)).put("description", d)
                        .put("params", JSONObject("{\"type\":\"object\",\"properties\":{}}"))
                )
            }
            put("units", unitArr)
            put("capabilities", JSONArray(capabilities))
            put(
                "sandbox", JSONObject()
                    .put("level", "in_process").put("memoryMb", 32).put("netEgress", "deny")
            )
        }
        return manifest.toString()
    }

    /** 把 `<ClassName>` 占位符替换成真实类名（清单 entry 的末段）。 */
    fun fillTemplate(className: String): String = JAVA_TEMPLATE.replace("<ClassName>", className)
}
