package com.seltran.auto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.auto.wf.data.model.FlowNode
import com.seltran.auto.wf.data.model.NodeType
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import org.json.JSONObject

/**
 * 单节点编辑器 —— 工作流「能在界面里建」的关键。
 * 为什么必须有它：移植过来的工作流引擎有 17 种节点，但界面只能改「名称 / 触发 / 时间」，
 * 节点只能让 AI 用 wf_create 生成或整段粘 JSON —— 用户想手动加一个"发通知"都做不到，
 * 这就是「工作流不完整」。这里把每种节点的**真实参数**（严格对齐 WorkflowEngine
 * 读取的键名）做成表单：选类型 → 填参数 → 连下一节点，保存即可。
 */

/** 参数输入规格：`key` 必须与 WorkflowEngine 里读取的键一致，写错等于填了不生效。 */
private data class ParamSpec(
    val key: String,
    val label: String,
    val hint: String,
    val multiline: Boolean = false,
)

private fun specsOf(type: NodeType): List<ParamSpec> = when (type) {
    NodeType.HTTP -> listOf(
        ParamSpec("url", "请求地址", "https://api.example.com/ping"),
        ParamSpec("method", "方法", "GET / POST / PUT / PATCH"),
        ParamSpec("headers", "请求头（JSON）", "{\"Content-Type\":\"application/json\"}", true),
        ParamSpec("body", "请求体", "可用 \${变量}", true),
        ParamSpec("out", "响应存入变量（可选）", "resp；不填也能用 ${'$'}{last} / ${'$'}{http_body}"),
    )
    NodeType.NOTE -> listOf(ParamSpec("text", "备注内容", "会写进备注与运行日志", true))
    NodeType.WAIT -> listOf(ParamSpec("ms", "等待毫秒", "1500"))
    NodeType.NOTIFY -> listOf(
        ParamSpec("title", "通知标题", "Seltran 工作流"),
        ParamSpec("body", "通知正文", "可用 \${变量}", true),
    )
    NodeType.OPEN_APP -> listOf(ParamSpec("package", "应用包名", "com.example.app"))
    NodeType.BROADCAST -> listOf(
        ParamSpec("action", "广播 action", "com.example.PING"),
        ParamSpec("extras", "附加内容", "key=value;key2=value2"),
        ParamSpec("ordered", "有序广播", "true / false"),
    )
    NodeType.FILE -> listOf(
        ParamSpec("path", "文件路径", "out.txt（应用私有目录下的相对路径）"),
        ParamSpec("mode", "模式", "write / append / read"),
        ParamSpec("content", "写入内容", "可用 \${变量}", true),
        ParamSpec("out", "读到的内容存入变量", "data"),
    )
    NodeType.OPEN_MEDIA, NodeType.PLAY_MEDIA -> listOf(
        ParamSpec("target", "目标", "URL 或应用私有文件路径"),
    )
    NodeType.CAPTURE_PHOTO -> listOf(ParamSpec("path", "保存路径", "captured_photo.jpg"))
    NodeType.AI -> listOf(
        ParamSpec("prompt", "提示词", "要模型做什么，可用 \${变量}", true),
        ParamSpec("system", "系统提示词", "角色 / 语气（可选）", true),
        ParamSpec("temperature", "温度", "0.7"),
        ParamSpec("maxTokens", "最大 token", "2048"),
        ParamSpec("out", "回复存入变量", "summary"),
    )
    NodeType.EXTRACT -> listOf(
        ParamSpec("op", "操作", "regex / json / substring / concat / random"),
        ParamSpec("text", "源文本", "可用 ${'$'}{变量}；留空 = 自动取上一节点结果（http 之后可直接抽正文）", true),
        ParamSpec("pattern", "正则", "stargazers_count[^0-9]+([0-9]+)"),
        ParamSpec("group", "取第几组", "0 = 整段，1 = 第一个括号"),
        ParamSpec("global", "匹配全部", "true / false"),
        ParamSpec("path", "JSON 路径", "data.items.0.name"),
        ParamSpec("start", "截取起点", "0"),
        ParamSpec("len", "截取长度", "0 = 到结尾"),
        ParamSpec("parts", "拼接片段", "a|b|c（竖线分隔）"),
        ParamSpec("sep", "拼分隔符", "\\n"),
        ParamSpec("min", "随机下限", "0"),
        ParamSpec("max", "随机上限", "1000"),
        ParamSpec("out", "结果存入变量", "x"),
    )
    NodeType.EXEC -> listOf(
        ParamSpec("mode", "模式", "tool = 调已注册工具；js = 端侧 JS"),
        ParamSpec("tool", "工具名", "browser / schedule_task / http_request"),
        ParamSpec("args", "工具参数（JSON）", "{}", true),
        ParamSpec("code", "JS 代码", "console.log(...) 的输出即结果", true),
        ParamSpec("out", "结果存入变量", "r"),
    )
    NodeType.CONDITION -> listOf(
        ParamSpec("expr", "条件表达式", "count > 3  或  resp == \"ok\""),
    )
    NodeType.SWITCH -> listOf(ParamSpec("value", "取值", "\${kind}"))
    NodeType.LOOP -> listOf(
        ParamSpec("mode", "模式", "count = 按次数；while = 按条件"),
        ParamSpec("count", "循环次数", "3（mode=count 必填，也可写 times）"),
        ParamSpec("while", "循环条件", "loop < 5（mode=while 必填；\${loop} 是当前轮次）"),
        ParamSpec("max", "最大轮数（保护）", "1000（mode=while 的兜底）"),
    )
    NodeType.PARALLEL -> listOf(ParamSpec("mode", "模式", "并行扇出，子节点写在下方"))
}

private val typeGroups: List<Pair<String, List<NodeType>>> = listOf(
    "动作" to listOf(
        NodeType.NOTIFY, NodeType.HTTP, NodeType.WAIT, NodeType.NOTE,
        NodeType.FILE, NodeType.OPEN_APP, NodeType.BROADCAST,
    ),
    "媒体" to listOf(NodeType.OPEN_MEDIA, NodeType.PLAY_MEDIA, NodeType.CAPTURE_PHOTO),
    "智能" to listOf(NodeType.AI, NodeType.EXTRACT, NodeType.EXEC),
    "流程" to listOf(NodeType.CONDITION, NodeType.SWITCH, NodeType.LOOP, NodeType.PARALLEL),
)

private fun typeLabel(type: NodeType): String = when (type) {
    NodeType.NOTIFY -> "通知"
    NodeType.HTTP -> "HTTP"
    NodeType.WAIT -> "延时"
    NodeType.NOTE -> "备注"
    NodeType.FILE -> "文件"
    NodeType.OPEN_APP -> "启应用"
    NodeType.BROADCAST -> "广播"
    NodeType.OPEN_MEDIA -> "查看媒体"
    NodeType.PLAY_MEDIA -> "播放媒体"
    NodeType.CAPTURE_PHOTO -> "拍照"
    NodeType.AI -> "AI 推理"
    NodeType.EXTRACT -> "数据抽取"
    NodeType.EXEC -> "调工具/JS"
    NodeType.CONDITION -> "条件"
    NodeType.SWITCH -> "多路分支"
    NodeType.LOOP -> "循环"
    NodeType.PARALLEL -> "并行"
}

/**
 * @param initial 编辑已有节点时传它；新增传 null
 * @param allIds 已存在的节点 id（用于分支/下一节点的下拉提示）
 * @param autoId 新增节点时建议使用的 id（如 n3）
 */
@Composable
fun NodeEditorDialog(
    initial: FlowNode?,
    allIds: List<String>,
    autoId: String,
    onDismiss: () -> Unit,
    onSave: (FlowNode) -> Unit,
) {
    var type by remember { mutableStateOf(initial?.type ?: NodeType.NOTIFY) }
    val params = remember { mutableStateMapOf<String, String>() }
    val branches = remember { mutableStateMapOf<String, String>() }
    var nodeId by remember { mutableStateOf(initial?.id ?: autoId) }
    var next by remember { mutableStateOf(initial?.next.orEmpty()) }
    var onError by remember { mutableStateOf(initial?.onError.orEmpty()) }
    var children by remember { mutableStateOf(initial?.children.orEmpty().joinToString(",")) }
    var newKey by remember { mutableStateOf("") }
    var newVal by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        initial?.params?.forEach { (k, v) -> params[k] = v }
        initial?.branches?.forEach { (k, v) -> branches[k] = v }
    }

    val specs = specsOf(type)
    // 不在规格里的参数 = 用户自定义（或从 JSON 导入的），单独列出来，别把它们的值吞掉
    val extras = params.keys.filter { k -> specs.none { it.key == k } }.sorted()

    fun build(): FlowNode = FlowNode(
        id = nodeId.trim().ifBlank { autoId },
        type = type,
        params = params.filterValues { it.isNotBlank() },
        next = next.trim().ifBlank { null },
        onError = onError.trim().ifBlank { null },
        branches = branches.filterValues { it.isNotBlank() },
        children = children.split(",").map { it.trim() }.filter { it.isNotEmpty() },
    )

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoIconBtn(Icons.Rounded.ArrowBack, "取消", size = 34.dp) { onDismiss() }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        if (initial == null) "添加节点" else "编辑节点 ${initial.id}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                    )
                    AutoMeta("${typeLabel(type)} · id=$nodeId", color = Ink3)
                }
                AutoMainBtn("保存") { onSave(build()) }
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // ── 类型 ────────────────────────────────────────────────
                typeGroups.forEach { (group, types) ->
                    Column {
                        AutoLabel(group)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(types, key = { it.value }) { t ->
                                AutoChip(typeLabel(t), type == t) { type = t }
                            }
                        }
                    }
                }

                Column {
                    AutoLabel("节点 id（用于连线，保持唯一）")
                    AutoField(nodeId, { nodeId = it }, autoId)
                    if (allIds.isNotEmpty()) {
                        AutoMeta("现有节点：" + allIds.joinToString("、"), Modifier.padding(top = 5.dp), color = Ink4)
                    }
                }

                // ── 参数 ────────────────────────────────────────────────
                Column {
                    AutoLabel("参数（留空即不传）")
                    specs.forEach { sp ->
                        Column(Modifier.padding(bottom = 9.dp)) {
                            AutoMeta(sp.label, color = Ink2)
                            AutoField(
                                params[sp.key].orEmpty(),
                                { params[sp.key] = it },
                                sp.hint,
                                Modifier.padding(top = 3.dp),
                                singleLine = !sp.multiline,
                                minHeight = if (sp.multiline) 74.dp else 38.dp,
                            )
                        }
                    }
                    if (extras.isNotEmpty()) {
                        AutoMeta("自定义参数", Modifier.padding(top = 4.dp), color = Ink2)
                        extras.forEach { k ->
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(k, Modifier.width(78.dp), fontSize = 11.sp, color = Ink3)
                                AutoField(
                                    params[k].orEmpty(),
                                    { params[k] = it },
                                    "",
                                    Modifier.weight(1f),
                                )
                                AutoChip("删", false) { params.remove(k) }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AutoField(newKey, { newKey = it }, "参数名", Modifier.weight(1f))
                        AutoField(newVal, { newVal = it }, "值", Modifier.weight(1f))
                        AutoChip("添加", false) {
                            val k = newKey.trim()
                            if (k.isNotEmpty()) {
                                params[k] = newVal
                                newKey = ""
                                newVal = ""
                            }
                        }
                    }
                }

                // ── 连线 ────────────────────────────────────────────────
                Column {
                    AutoLabel("下一步（留空=流程结束）")
                    AutoField(next, { next = it }, "下一节点 id，如 n2")
                }

                when (type) {
                    NodeType.CONDITION -> Column {
                        AutoLabel("分支")
                        AutoField(branches["true"].orEmpty(), { branches["true"] = it }, "条件成立 → 节点 id")
                        AutoField(
                            branches["false"].orEmpty(),
                            { branches["false"] = it },
                            "条件不成立 → 节点 id",
                            Modifier.padding(top = 6.dp),
                        )
                    }
                    NodeType.SWITCH -> Column {
                        AutoLabel("分支（值 = 节点 id）")
                        listOf("default").plus(branches.keys.filter { it != "default" }).forEach { key ->
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(key, Modifier.width(70.dp), fontSize = 11.sp, color = Ink3)
                                AutoField(
                                    branches[key].orEmpty(),
                                    { branches[key] = it },
                                    "节点 id",
                                    Modifier.weight(1f),
                                )
                            }
                        }
                        AutoMeta(
                            "想加更多分支：在下面「自定义分支」里填一个取值，它会跟着 value 匹配。",
                            Modifier.padding(top = 6.dp),
                            color = Ink4,
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AutoField(newKey, { newKey = it }, "取值", Modifier.weight(1f))
                            AutoField(newVal, { newVal = it }, "节点 id", Modifier.weight(1f))
                            AutoChip("添加分支", false) {
                                val k = newKey.trim()
                                if (k.isNotEmpty()) {
                                    branches[k] = newVal
                                    newKey = ""
                                    newVal = ""
                                }
                            }
                        }
                    }
                    NodeType.LOOP -> Column {
                        AutoLabel("循环体 / 退出")
                        AutoField(branches["body"].orEmpty(), { branches["body"] = it }, "循环体首节点 id")
                        AutoField(
                            branches["exit"].orEmpty(),
                            { branches["exit"] = it },
                            "退出后去哪个节点",
                            Modifier.padding(top = 6.dp),
                        )
                        AutoMeta(
                            "只填下面的「下一节点」而不填循环体 = 没有循环体，运行会直接报错中止。",
                            Modifier.padding(top = 6.dp),
                            color = Ink4,
                        )
                    }
                    NodeType.PARALLEL -> Column {
                        AutoLabel("并行子节点（逗号分隔）")
                        AutoField(children, { children = it }, "n2,n3")
                    }
                    else -> Unit
                }

                if (type != NodeType.PARALLEL) {
                    Column {
                        AutoLabel("失败时跳转（可选）")
                        AutoField(onError, { onError = it }, "出错跳到这里，留空=中止流程")
                    }
                }

                // ── 预览：保存后写进存储的就是这段 JSON ──
                Column {
                    AutoLabel("将写入的节点 JSON")
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 240.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Paper3)
                            .padding(10.dp),
                    ) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(
                                runCatching { build().toJson().toString(2) }.getOrDefault("{}"),
                                fontSize = 11.sp,
                                color = Ink2,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.padding(bottom = 6.dp))
            }
        }
    }
}

/** 节点一句话摘要（列表里用）。 */
fun nodeSummary(node: FlowNode): String {
    val p = node.params
    val key = when (node.type) {
        NodeType.NOTIFY -> p["title"] ?: p["body"]
        NodeType.HTTP -> listOfNotNull(p["method"], p["url"]).joinToString(" ")
        NodeType.WAIT -> p["ms"]?.let { "${it}ms" }
        NodeType.NOTE -> p["text"]
        NodeType.FILE -> listOfNotNull(p["mode"], p["path"]).joinToString(" ")
        NodeType.OPEN_APP -> p["package"]
        NodeType.BROADCAST -> p["action"]
        NodeType.OPEN_MEDIA, NodeType.PLAY_MEDIA -> p["target"]
        NodeType.CAPTURE_PHOTO -> p["path"]
        NodeType.AI -> p["prompt"]
        NodeType.EXTRACT -> listOfNotNull(p["op"], p["out"]?.let { "→$it" }).joinToString(" ")
        NodeType.EXEC -> listOfNotNull(p["mode"], p["tool"] ?: p["code"]?.take(12)).joinToString(" ")
        NodeType.CONDITION -> p["expr"]
        NodeType.SWITCH -> p["value"]
        NodeType.LOOP -> listOfNotNull(p["mode"], p["count"] ?: p["while"]).joinToString(" ")
        NodeType.PARALLEL -> "${node.children.size} 路并行"
    }.orEmpty()
    return key.replace("\n", " ").take(46)
}

/** 节点 JSON 的精简预览（避免整段 JSON 撑爆卡片）。 */
fun nodeParamPreview(node: FlowNode): String = runCatching {
    JSONObject(node.toJson().toString()).let { o ->
        o.remove("id")
        o.remove("type")
        o.toString()
    }
}.getOrDefault("")
