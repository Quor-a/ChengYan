package com.seltran.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.A2uiParser
import com.seltran.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.seltran.core.SeltranUa

/**
 * A2UI 画布渲染（Compose 原生）——组件树按 id 引用挂到 root，
 * 配色完全走Seltran主题（协议 v1.0「Decoupled Branding」：不携带主题色）。
 */
@Composable
fun A2uiSurface(surface: A2uiParser.Surface, onAction: (label: String, action: org.json.JSONObject) -> Unit) {
    // 面板外壳（v1.9.43）：用户截图里两个 a2ui 面板位置是**一大片空白**，
    // 无法判断「面板渲染了但内容是空的」还是「根本没渲染」。
    // 加一层带边框的容器 + 面板标识，任何情况下都能看见"这里有一个界面面板"。
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(12.dp),
        color = Paper2.copy(alpha = 0.6f),
        border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("界面面板", fontSize = 10.sp, color = Ink4)
                if (surface.surfaceId.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text("· ${surface.surfaceId}", fontSize = 9.sp, color = Ink4.copy(alpha = 0.75f))
                }
            }
            Spacer(Modifier.height(7.dp))
            val rootId = surface.rootId.takeIf { it.isNotBlank() && surface.components.containsKey(it) }
                ?: surface.components.keys.firstOrNull().orEmpty()
            if (rootId.isBlank()) {
                Text("面板里没有可显示的组件", fontSize = 11.sp, color = Ink4)
            } else {
                Surface_(surface, rootId, onAction)
            }
        }
    }
}

@Composable
private fun Surface_(s: A2uiParser.Surface, id: String, onAction: (String, org.json.JSONObject) -> Unit) {
    val c = s.components[id]
    if (c == null) {
        // 引用了一个不存在的组件 id：以前是静默 return（面板上凭空少一块，很难查）。
        // 现在留一行灰字，用户能看出是模型给的 id 对不上，而不是"组件坏了"。
        Text("（缺少组件：$id）", fontSize = 10.sp, color = Ink4)
        return
    }
    val dm = s.dataModel
    when (c.optString("component")) {
        "Column", "Stack", "Vertical" -> ColumnOf(s, c, dm, onAction)
        "Row", "Horizontal" -> RowOf(s, c, dm, onAction)
        "Card" -> CardOf(s, c, dm, onAction)
        "Text" -> TextOf(c, dm)
        "Button" -> ButtonOf(c, dm, onAction)
        "Image" -> ImageOf(c, dm)
        "Icon" -> IconOf(c, dm)
        "Divider", "Separator" -> androidx.compose.material3.HorizontalDivider(color = Line2, modifier = Modifier.padding(vertical = 6.dp))
        "TextField", "Input" -> TextFieldOf(c, dm)
        "CheckBox", "Checkbox" -> CheckBoxOf(c, dm)
        "Switch", "Toggle" -> SwitchOf(c, dm)
        "Slider" -> SliderOf(c, dm)
        "Tabs" -> TabsOf(s, c, dm, onAction)
        "List" -> ListOf(s, c, dm, onAction)
        "Progress" -> ProgressOf(c, dm)
        "Select", "MultipleChoice", "Radio" -> SelectOf(c, dm)
        // 🔴 未知组件不再当文本读（容器没有 text 字段 → 整块空白，视觉上就是"面板是坏的"）：
        //    先当容器把子节点画出来，没子节点才退化成一行提示。
        else -> UnknownOf(s, c, dm, onAction)
    }
}

/** 未知组件兜底：有子节点就当容器，没有就说清是哪个类型没支持（别再交白卷）。 */
@Composable
private fun UnknownOf(
    s: A2uiParser.Surface,
    c: org.json.JSONObject,
    dm: org.json.JSONObject,
    onAction: (String, org.json.JSONObject) -> Unit,
) {
    val hasKids = c.optJSONArray("children") != null ||
        c.optJSONArray("child") != null ||
        c.optString("child").isNotBlank()
    if (hasKids) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ChildList(s, c, dm, onAction)
        }
        return
    }
    val t = A2uiParser.resolve(c.opt("text") ?: c.opt("label") ?: c.opt("title"), dm)
    if (t.isNotBlank()) {
        Text(t, fontSize = 14.sp, color = Ink, lineHeight = 22.sp)
        return
    }
    val kind = c.optString("component").ifBlank { "?" }
    Text("（暂不支持的组件：$kind）", fontSize = 10.5.sp, color = Ink4)
}

/* ---------- GenUI 交互组件（TextField / CheckBox / Tabs / Progress / Select） ---------- */

@Composable
private fun TextFieldOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val label = c.optString("label")
    val path = c.optJSONObject("value")?.optString("@path") ?: ""
    val hint = c.optString("placeholder")
    var text by remember(path) { mutableStateOf(if (path.isNotBlank()) dm.optAsString(path) else c.optString("value")) }
    Column {
        if (label.isNotBlank()) Text(label, fontSize = 12.sp, color = Ink3)
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { text = it; if (path.isNotBlank()) dm.putAtPath(path, it) },
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = Ink),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().background(Color(0xFFE4E6E9), RoundedCornerShape(8.dp)).border(0.4.dp, Line2, RoundedCornerShape(8.dp)).padding(10.dp)) {
                    if (text.isBlank() && hint.isNotBlank()) Text(hint, fontSize = 12.sp, color = Ink4)
                    inner()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CheckBoxOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val label = c.optString("label")
    val path = c.optJSONObject("value")?.optString("@path") ?: ""
    var checked by remember(path) { mutableStateOf(if (path.isNotBlank()) dm.optAsBool(path) else c.optBoolean("value", false)) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { checked = !checked; if (path.isNotBlank()) dm.putAtPath(path, checked) }) {
        androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = { checked = it; if (path.isNotBlank()) dm.putAtPath(path, it) })
        Text(label, fontSize = 14.sp, color = Ink)
    }
}

@Composable
private fun SwitchOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val label = A2uiParser.resolve(c.opt("label") ?: c.opt("text"), dm)
    val path = c.optJSONObject("value")?.optString("@path") ?: ""
    var on by remember(path) {
        mutableStateOf(if (path.isNotBlank()) dm.optAsBool(path) else c.optBoolean("value", false))
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .clickable { on = !on; if (path.isNotBlank()) dm.putAtPath(path, on) }
            .padding(vertical = 2.dp),
    ) {
        Text(label, fontSize = 14.sp, color = Ink, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = on, onCheckedChange = {
            on = it; if (path.isNotBlank()) dm.putAtPath(path, it)
        })
    }
}

@Composable
private fun SliderOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val label = A2uiParser.resolve(c.opt("label") ?: c.opt("text"), dm)
    val path = c.optJSONObject("value")?.optString("@path") ?: ""
    val min = c.optDouble("min", 0.0).toFloat()
    val max = c.optDouble("max", 100.0).toFloat().coerceAtLeast(min + 0.0001f)
    var v by remember(path) {
        mutableStateOf(
            (if (path.isNotBlank()) dm.optAsNum(path) else c.optDouble("value", min.toDouble())).toFloat()
                .coerceIn(min, max),
        )
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (label.isNotBlank()) Text(label, fontSize = 12.sp, color = Ink3, modifier = Modifier.weight(1f))
            Text(if (v % 1f == 0f) v.toInt().toString() else String.format("%.1f", v), fontSize = 12.sp, color = Ink3)
        }
        androidx.compose.material3.Slider(
            value = v,
            onValueChange = { nv -> v = nv; if (path.isNotBlank()) dm.putAtPath(path, nv) },
            valueRange = min..max,
        )
    }
}

/** 图标：宿主没有插件侧图标资源表，按 emoji/名称给一个方块占位，保证布局不塌。 */
@Composable
private fun IconOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val name = A2uiParser.resolve(c.opt("name") ?: c.opt("icon") ?: c.opt("text"), dm)
    if (name.isBlank()) return
    val emoji = mapOf(
        "check" to "\u2713", "close" to "\u2715", "search" to "\uD83D\uDD0D",
        "star" to "\u2605", "warning" to "\u26A0", "info" to "\u2139",
        "settings" to "\u2699", "delete" to "\uD83D\uDDD1",
    )[name.lowercase()] ?: name.take(2)
    Text(emoji, fontSize = 15.sp, color = Ink2)
}

/**
 * 列表组件（协议 List）。
 * 三种写法都认：`children` 引用数组、`children` 内联数组、`items` + `itemTemplate` 数据驱动。
 */
@Composable
private fun ListOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    val inlineItems = c.optJSONArray("items")
    val tpl = c.optString("itemTemplate").ifBlank { c.optString("item") }
    val ordered = c.optBoolean("ordered", false)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (inlineItems != null && inlineItems.length() > 0 && (tpl.isBlank() || s.components[tpl] == null)) {
            for (i in 0 until inlineItems.length()) {
                val o = inlineItems.optJSONObject(i)
                if (o != null) InlineOf(s, o, dm, onAction)
                else Text(((if (ordered) "${i + 1}. " else "· ")) + inlineItems.optString(i), fontSize = 14.sp, color = Ink)
            }
        } else if (tpl.isNotBlank() && inlineItems != null) {
            for (i in 0 until inlineItems.length()) {
                val row = inlineItems.optJSONObject(i) ?: org.json.JSONObject()
                val merged = org.json.JSONObject(dm.toString()).apply { put("item", row); put("index", i) }
                Surface_(s.copy(dataModel = merged), tpl, onAction)
            }
        } else {
            ChildList(s, c, dm, onAction)
        }
    }
}

@Composable
private fun TabsOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    // 没有 tabs 数组就别装作是标签页 —— 直接把它当容器画（否则整块消失）
    val tabs = c.optJSONArray("tabs") ?: run {
        Column(Modifier.fillMaxWidth()) { ChildList(s, c, dm, onAction) }
        return
    }
    var sel by remember { mutableStateOf(0) }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (0 until tabs.length()).forEach { i ->
                val t = tabs.optJSONObject(i) ?: return@forEach
                Text(
                    t.optString("label"),
                    fontSize = 13.sp,
                    color = if (i == sel) AccentInk else Ink3,
                    fontWeight = if (i == sel) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.clickable { sel = i }.background(if (i == sel) AccentSoft else Color(0xFFF2F3F5), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        val t = tabs.optJSONObject(sel)
        val childId = t?.optString("child") ?: t?.optString("content")
        val inline = t?.optJSONObject("child") ?: t?.optJSONObject("content")
        when {
            inline != null -> InlineOf(s, inline, dm, onAction)
            !childId.isNullOrBlank() -> Surface_(s, childId, onAction)
        }
    }
}

@Composable
private fun ProgressOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val path = c.optJSONObject("value")?.optString("@path") ?: ""
    val v = ((if (path.isNotBlank()) dm.optAsNum(path) else c.optDouble("value", 0.0)) / (c.optDouble("max", 100.0))).toFloat().coerceIn(0f, 1f)
    Column {
        if (c.optString("label").isNotBlank()) Text(c.optString("label"), fontSize = 12.sp, color = Ink3)
        Box(Modifier.fillMaxWidth().height(6.dp).background(Paper3, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(v).height(6.dp).background(Accent, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
private fun SelectOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val options = c.optJSONArray("options") ?: return
    var sel by remember { mutableStateOf(c.optInt("value", 0)) }
    Column {
        if (c.optString("label").isNotBlank()) Text(c.optString("label"), fontSize = 12.sp, color = Ink3)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0 until options.length()).forEach { i ->
                val o = options.optString(i)
                Text(
                    o, fontSize = 12.sp,
                    color = if (i == sel) AccentInk else Ink2,
                    modifier = Modifier.clickable { sel = i }.background(if (i == sel) AccentSoft else Color(0xFFF2F3F5), RoundedCornerShape(7.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

private val ArrangementH: Map<String, Arrangement.Horizontal> = mapOf(
    "start" to Arrangement.Start, "center" to Arrangement.Center,
    "end" to Arrangement.End, "between" to Arrangement.SpaceBetween,
)

@Composable
private fun ColumnOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = when (c.optString("align")) {
            "center" -> Alignment.CenterHorizontally
            "end" -> Alignment.End
            else -> Alignment.Start
        },
        verticalArrangement = Arrangement.spacedBy(c.optInt("gap", 8).dp),
    ) {
        ChildList(s, c, dm, onAction)
    }
}

@Composable
private fun RowOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = ArrangementH[c.optString("justify")] ?: Arrangement.Start,
        verticalAlignment = when (c.optString("align")) {
            "center" -> Alignment.CenterVertically
            "end" -> Alignment.Bottom
            else -> Alignment.Top
        },
    ) {
        ChildList(s, c, dm, onAction)
    }
}

@Composable
private fun ChildList(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    val children = c.optJSONArray("children") ?: c.optJSONArray("child")
    if (children != null) {
        for (i in 0 until children.length()) {
            val ref = children.optString(i)
            // child 直接内嵌对象（ChildList 也允许内联组件）
            val inline = children.optJSONObject(i)
            if (inline != null) {
                InlineOf(s, inline, dm, onAction)
            } else if (ref.isNotBlank()) {
                Surface_(s, ref, onAction)
            }
        }
    }
}

@Composable
private fun InlineOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    val cid = c.optString("id").ifBlank { "__inline__" + Integer.toHexString(c.hashCode()) }
    c.put("id", cid)
    val merged = java.util.LinkedHashMap(s.components); merged[cid] = c
    Surface_(s.copy(components = merged), cid, onAction)
}

@Composable
private fun CardOf(s: A2uiParser.Surface, c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(12.dp),
        color = Paper2,
        border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // 🔴 以前只认单数 child：协议里写成 children 数组的卡片 → 卡壳是空的
            if (c.optJSONArray("children") != null || c.optJSONArray("child") != null) {
                ChildList(s, c, dm, onAction)
            } else {
                val child = c.optString("child")
                if (child.isNotBlank()) Surface_(s, child, onAction)
            }
            val title = A2uiParser.resolve(c.opt("title") ?: c.opt("heading"), dm)
            if (title.isNotBlank() && c.optJSONArray("children") == null) {
                Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            }
        }
    }
}

@Composable
private fun TextOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val raw = c.opt("text") ?: c.opt("label") ?: c.opt("title") ?: ""
    val text = A2uiParser.resolve(raw, dm)
    if (text.isBlank()) return
    val style = when (c.optString("variant", "body")) {
        "h1" -> MaterialTheme.typography.titleLarge
        "h2" -> MaterialTheme.typography.titleMedium
        "h3" -> MaterialTheme.typography.titleSmall
        "caption" -> MaterialTheme.typography.labelSmall
        else -> MaterialTheme.typography.bodyMedium
    }
    val weight = when (c.optString("weight", "")) {
        "bold" -> FontWeight.Bold
        "semibold" -> FontWeight.SemiBold
        "light" -> FontWeight.Light
        else -> null
    }
    Text(text, style = style, fontWeight = weight ?: if (c.optString("variant").startsWith("h")) FontWeight.SemiBold else null,
        color = Ink, lineHeight = 22.sp)
}

@Composable
private fun ButtonOf(c: org.json.JSONObject, dm: org.json.JSONObject, onAction: (String, org.json.JSONObject) -> Unit) {
    val label = A2uiParser.resolve(c.opt("label") ?: c.opt("text"), dm).ifBlank { "操作" }
    val action = c.optJSONObject("action") ?: org.json.JSONObject()
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(10.dp),
        color = AccentInk,
        modifier = Modifier.padding(vertical = 4.dp).clickable { onAction(label, action) },
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Paper,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp))
    }
}

@Composable
private fun ImageOf(c: org.json.JSONObject, dm: org.json.JSONObject) {
    val url = A2uiParser.resolve(c.opt("url") ?: c.opt("src"), dm)
    if (url.isBlank()) return
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        failed = false
        runCatching {
            bmp = withContext(Dispatchers.IO) {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", SeltranUa.value)
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (opts.outWidth / sample > 1024) sample *= 2
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.onFailure { failed = true }
    }
    val b = bmp
    if (b != null) {
        Image(b.asImageBitmap(), "A2UI 图片",
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.FillWidth)
    } else if (failed) {
        Text("图片加载失败", fontSize = 11.sp, color = Ink4)
    } else {
        Box(Modifier.fillMaxWidth().height(120.dp).background(Paper3, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) { Text("加载中…", fontSize = 11.sp, color = Ink4) }
    }
}

/* ---------- JSONObject 点路径助手（@path 绑定用） ---------- */

private fun org.json.JSONObject.optAsString(path: String): String = runCatching {
    var cur: Any = this
    path.split('/').filter { it.isNotBlank() }.forEach { seg ->
        cur = if (cur is org.json.JSONObject) (cur as org.json.JSONObject).opt(seg) ?: "" else ""
    }
    cur.toString()
}.getOrDefault("")

private fun org.json.JSONObject.optAsBool(path: String): Boolean = runCatching {
    var cur: Any? = this
    path.split('/').filter { it.isNotBlank() }.forEach { seg ->
        cur = (cur as? org.json.JSONObject)?.opt(seg)
    }
    when (val v = cur) { is Boolean -> v; is String -> v == "true"; is Int -> v != 0; else -> false }
}.getOrDefault(false)

private fun org.json.JSONObject.optAsNum(path: String): Double = runCatching {
    var cur: Any = this
    path.split('/').filter { it.isNotBlank() }.forEach { seg ->
        cur = if (cur is org.json.JSONObject) (cur as org.json.JSONObject).opt(seg) ?: 0 else 0
    }
    when (cur) { is Number -> (cur as Number).toDouble(); is String -> (cur as String).toDoubleOrNull() ?: 0.0; else -> 0.0 }
}.getOrDefault(0.0)

/** 按点路径写入 dataModel（中间节点不存在则自动建）。 */
private fun org.json.JSONObject.putAtPath(path: String, value: Any) {
    val segs = path.split('/').filter { it.isNotBlank() }
    if (segs.isEmpty()) return
    var cur = this
    segs.dropLast(1).forEach { seg ->
        runCatching {
            if (!cur.has(seg) || cur.get(seg) !is org.json.JSONObject) cur.put(seg, org.json.JSONObject())
        }
        cur = cur.optJSONObject(seg) ?: return
    }
    cur.put(segs.last(), value)
}
