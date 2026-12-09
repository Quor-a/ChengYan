package com.seltran.browser

import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * 内置浏览器的**抓取引擎**（列表页 → 详情/字段 → 翻页）。
 *
 * ## 为什么不直接用 SeltranBox 的 crawler
 *
 * 脚本匣的 crawler 是"HTTP + jsoup"路线：拿 HTML 字符串解析。它对静态页够用，
 * 但抓不到**登录态 / 懒加载 / JS 渲染**的站点——而这正是内置浏览器的强项：
 * 它跑在真实的 WebView 里，Cookie、证书、UA、页面脚本全都和用户看到的一致。
 *
 * 所以这里是一条**驱动真实页面**的抓取线：同一个引擎、同一份会话，
 * 用 CSS 选择器在 DOM 上取字段，翻页就是点那个"下一页"按钮。
 *
 * ## 设计约束
 *
 * - 一次抓取只在**当前标签**上跑，用户看得见它在翻页（不是偷偷发请求）；
 * - 每页之间有 `delayMs` 间隔，不把站点打挂；
 * - 有页数 / 条数 / 无新数据三重上限，永远不会"一直翻下去"；
 * - 字段支持 `selector` + `attr`：`attr=href/src/...` 取属性，空 = 取可见文字，
 *   `html` 取 innerHTML，`outerHTML` 取整段；`href/src` 自动转绝对地址。
 */
object BrowserCrawler {

    data class Field(val name: String, val selector: String = "", val attr: String = "")

    data class Recipe(
        val url: String = "",
        val itemSelector: String = "",
        val listSelector: String = "",
        val fields: List<Field> = emptyList(),
        val nextSelector: String = "",
        val maxPages: Int = 1,
        val maxItems: Int = 200,
        val delayMs: Long = 700,
        val scrollTimes: Int = 0,
        val waitSelector: String = "",
    ) {
        fun validate(): String? = when {
            itemSelector.isBlank() -> "缺少条目选择器（item），例如 .result-item"
            fields.isEmpty() -> "缺少字段（fields），例如 title=h3 / link=a@href"
            maxPages !in 1..50 -> "pages 需在 1..50"
            maxItems !in 1..2000 -> "limit 需在 1..2000"
            else -> null
        }
    }

    data class Row(val page: Int, val url: String, val values: Map<String, String>)

    data class Result(
        val rows: List<Row>,
        val pages: Int,
        val stopReason: String,
        val ms: Long,
    ) {
        fun toJson(): String = buildString {
            append("{\"ok\":true,\"rows\":").append(rows.size)
            append(",\"pages\":").append(pages)
            append(",\"stop\":").append(JsKit.q(stopReason))
            append(",\"ms\":").append(ms)
            append(",\"data\":[")
            rows.forEachIndexed { i, r ->
                if (i > 0) append(',')
                append('{')
                var first = true
                r.values.forEach { (k, v) ->
                    if (!first) append(',')
                    first = false
                    append(JsKit.q(k)).append(':').append(JsKit.q(v))
                }
                append('}')
            }
            append("]}")
        }

        /** 给模型看的表格（前 [limit] 行），比纯 JSON 省 token。 */
        fun table(limit: Int = 30): String {
            if (rows.isEmpty()) return "没有抓到任何条目"
            val cols = rows.first().values.keys.toList()
            val sb = StringBuilder()
            sb.append(cols.joinToString(" | ")).append('\n')
            rows.take(limit).forEach { r ->
                sb.append(cols.joinToString(" | ") { (r.values[it] ?: "").replace("\n", " ").take(80) }).append('\n')
            }
            if (rows.size > limit) sb.append("…（还有 ${rows.size - limit} 条，完整数据在 JSON 里）")
            return sb.toString()
        }

        fun toCsv(): String {
            if (rows.isEmpty()) return ""
            val cols = rows.first().values.keys.toList()
            fun esc(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
            return buildString {
                append(cols.joinToString(",") { esc(it) }).append("\r\n")
                rows.forEach { r ->
                    append(cols.joinToString(",") { esc(r.values[it] ?: "") }).append("\r\n")
                }
            }
        }
    }

    /**
     * 跑一次抓取。
     * @param onStep 每页回调一句进度（UI/工具回报用）
     */
    suspend fun run(
        engine: BrowserEngine,
        recipe: Recipe,
        onStep: (String) -> Unit = {},
    ): Result {
        val t0 = System.currentTimeMillis()
        recipe.validate()?.let { return Result(emptyList(), 0, it, 0) }

        val rows = ArrayList<Row>()
        val seen = HashSet<String>()
        var pages = 0
        var stop = "达到页数上限（${recipe.maxPages}）"

        if (recipe.url.isNotBlank()) {
            engine.load(BrowserAutomation.normalizeUrl(recipe.url))
            engine.awaitIdle(30_000)
        }
        if (recipe.waitSelector.isNotBlank()) {
            waitFor(engine, recipe.waitSelector, 12_000)
        }

        while (pages < recipe.maxPages && rows.size < recipe.maxItems) {
            pages++
            onStep("第 $pages 页：抽取中")
            // 懒加载列表：先滚到底几次，让内容都进 DOM
            repeat(recipe.scrollTimes.coerceIn(0, 10)) {
                engine.eval(JsKit.scrollBy(1400))
                delay(420)
            }
            val raw = engine.eval(extractScript(recipe, recipe.maxItems - rows.size))
            val parsed = parse(raw)
            if (parsed == null) {
                stop = "第 $pages 页抽取失败（页面可能未就绪或选择器不合法）"
                break
            }
            if (parsed.rows.isEmpty()) {
                stop = if (pages == 1) "没有匹配到条目：检查 item 选择器是否写对" else "第 $pages 页没有新条目，停止"
                break
            }
            var added = 0
            parsed.rows.forEach { r ->
                val key = r.values.values.joinToString("\u0001")
                if (key.isBlank()) return@forEach
                if (seen.add(key)) {
                    rows.add(Row(pages, parsed.url, r.values))
                    added++
                }
            }
            onStep("第 $pages 页：$added 条（累计 ${rows.size}）")
            if (added == 0) { stop = "没有新增条目（已到末尾或重复页）"; break }
            if (rows.size >= recipe.maxItems) { stop = "达到条数上限（${recipe.maxItems}）"; break }
            if (recipe.nextSelector.isBlank()) { stop = "单页模式（没给下一页选择器）"; break }

            // 翻页：先点，再等页面静下来
            val before = engine.url
            val hit = JsKit.unquote(engine.eval(JsKit.clickSelector(recipe.nextSelector)))
            if (!hit.contains("\"ok\":true")) {
                stop = "找不到下一页按钮（${recipe.nextSelector}），可能已到最后一页"
                break
            }
            val settled = engine.settle(12_000)
            delay(recipe.delayMs)
            // 点完既没跳转、URL 也没变，说明"下一页"是禁用状态或需要登录
            if (settled.url.isNotBlank() && settled.url.trimEnd('/') == before.trimEnd('/') && !settled.ok) {
                stop = "翻页没有生效（${settled.reason}）"
                break
            }
            if (recipe.waitSelector.isNotBlank()) waitFor(engine, recipe.waitSelector, 8_000)
        }

        if (rows.isEmpty() && stop.startsWith("达到页数上限")) stop = "没有抓到数据"
        return Result(rows, pages, stop, System.currentTimeMillis() - t0)
    }

    private suspend fun waitFor(engine: BrowserEngine, sel: String, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val r = JsKit.unquote(engine.eval(JsKit.existsSelector(sel)))
            if (r.contains("true")) return
            delay(180)
        }
    }

    private data class Page(val url: String, val rows: List<Row>)

    private fun parse(raw: String?): Page? {
        val body = JsKit.unquote(raw)
        if (body.isBlank()) return null
        return runCatching {
            val o = JSONObject(body)
            val arr = o.optJSONArray("rows") ?: JSONArray()
            val list = ArrayList<Row>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val map = LinkedHashMap<String, String>()
                item.keys().forEach { k -> map[k] = item.optString(k) }
                if (map.values.any { it.isNotBlank() }) list.add(Row(0, o.optString("url"), map))
            }
            Page(o.optString("url"), list)
        }.getOrNull()
    }

    /** 生成自包含的抽取脚本（最后一句是表达式）。 */
    private fun extractScript(recipe: Recipe, remaining: Int): String {
        val fields = JSONArray()
        recipe.fields.forEach { f ->
            fields.put(JSONObject().put("name", f.name).put("selector", f.selector).put("attr", f.attr))
        }
        return """
            (function(){
              var itemSel = ${JsKit.q(recipe.itemSelector)};
              var listSel = ${JsKit.q(recipe.listSelector)};
              var fields = $fields;
              var limit = ${remaining.coerceAtLeast(1)};
              var scopes = [];
              if (listSel) {
                var ls = document.querySelectorAll(listSel);
                for (var i = 0; i < ls.length; i++) scopes.push(ls[i]);
              } else scopes.push(document);
              var items = [], seenEl = [];
              for (var s = 0; s < scopes.length; s++) {
                var found = scopes[s].querySelectorAll(itemSel);
                for (var j = 0; j < found.length; j++) {
                  if (seenEl.indexOf(found[j]) < 0) { seenEl.push(found[j]); items.push(found[j]); }
                }
              }
              var out = [];
              for (var k = 0; k < items.length && out.length < limit; k++) {
                var el = items[k], row = {}, any = false;
                for (var f = 0; f < fields.length; f++) {
                  var spec = fields[f], target = null;
                  try { target = spec.selector ? el.querySelector(spec.selector) : el; } catch(e) { target = null; }
                  var v = '';
                  if (target) {
                    var a = (spec.attr || '').toLowerCase();
                    if (a === 'html') v = target.innerHTML || '';
                    else if (a === 'outerhtml') v = target.outerHTML || '';
                    else if (a === 'text' || a === '') v = (target.innerText || target.textContent || '').trim();
                    else v = target.getAttribute(spec.attr) || '';
                    if ((a === 'href' || a === 'src') && v) {
                      try { v = new URL(v, location.href).href; } catch(e) {}
                    }
                  }
                  v = String(v).replace(/\s+/g, ' ').trim().slice(0, 2000);
                  row[spec.name] = v;
                  if (v) any = true;
                }
                if (any) out.push(row);
              }
              return JSON.stringify({url: location.href, rows: out});
            })()
        """.trimIndent()
    }

    /** 把 `title=h3` / `link=a@href` 这样的多行文本解析成字段列表（面板输入用）。 */
    fun parseFields(text: String): List<Field> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() && it.contains('=') }
        .map { line ->
            val name = line.substringBefore('=').trim()
            val rest = line.substringAfter('=').trim()
            val sel = rest.substringBefore('@').trim()
            val attr = if (rest.contains('@')) rest.substringAfter('@').trim() else ""
            Field(name, sel, attr)
        }
        .filter { it.name.isNotBlank() }
        .toList()
}
