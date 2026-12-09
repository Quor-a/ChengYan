package com.seltran.ui.screens

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.ModelConfig
import com.seltran.data.REASONING_LEVELS
import com.seltran.data.ReasoningDialect
import com.seltran.data.ReasoningEngine
import com.seltran.data.ReasoningProbeStore
import com.seltran.data.ReasoningSpec
import com.seltran.data.reasoningLabel
import com.seltran.ui.ChatViewModel
import com.seltran.ui.components.ShimmerBox
import com.seltran.ui.components.hapticTick
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 思考强度面板（v1.9.51 全新）。
 *
 * ────────────────────────────────────────────────────────────────────────
 * 旧版是输入栏里一个 4 项文字的 DropdownMenu：「直答 / 低 / 思考 / 高」。
 * 它有三个致命问题：
 *   ① 只有 off 与 low/high 会往请求里写字段，选「思考」什么都不发；
 *   ② 只写 `enable_thinking` 与 `reasoning_effort` 两种 —— 20+ 家厂商里
 *      智谱 / 豆包 / Kimi / Claude / OpenRouter 的真实参数一个都没发；
 *   ③ 用户点完**没有任何反馈**：不支持就是静默忽略，用户除了"好像没区别"
 *      得不到任何信息 —— 这就是"假实现"的观感来源。
 *
 * 新版把"真的在做什么"全部摊开：
 *   · 方言徽章：当前端点被判定吃哪套参数（可手动强制、可实测）；
 *   · 五档滑块：点击有弹簧位移 + 触感反馈，档位说明随选改变；
 *   · **实际下发预览**：那一行 JSON 就是马上要写进请求体的东西，档位一改就跟着变；
 *   · 实测按钮：真发一次 max_tokens=1 的请求，逐套方言试过去，告诉用户端点
 *     到底认哪一套，结果按「端点+模型」缓存；
 *   · 回执：上一轮 AI 消息端点自报的 `reasoning_tokens`，这是档位生效的硬证据。
 */
/** 提醒色：与主题里的 WarnTone 同值，但那个是文件私有常量，本文件自备一份。 */
private val WarnInk = AccentInk

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinkingSheet(vm: ChatViewModel, context: Context, onDismiss: () -> Unit) {
    val cfg = vm.config
    val scope = rememberCoroutineScope()

    // 实测过的方言（按 url+model 缓存）—— 优先级介于「手动强制」与「静态推断」之间
    var probed by remember { mutableStateOf(ReasoningProbeStore.get(context, cfg.url, cfg.model)) }
    val spec = remember(cfg.thinking, cfg.forceDialect, cfg.url, cfg.model, cfg.maxTokens, probed) {
        ReasoningEngine.resolve(cfg, probed)
    }

    var probing by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<ReasoningEngine.ProbeResult>>(emptyList()) }
    var showAdvanced by remember { mutableStateOf(false) }

    // 上一轮 AI 消息的实测回执（端点自报的思考 token）
    val lastAi = remember(vm.current?.messages?.size) {
        vm.current?.messages?.lastOrNull { it.role == "assistant" && !it.isError }
    }

    GlassSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp)
        ) {
            // ── 标题 ──
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Psychology, null, Modifier.size(18.dp), tint = Accent)
                Spacer(Modifier.width(7.dp))
                Text("思考强度", fontSize = 17.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(
                    cfg.model.ifBlank { "未配置模型" },
                    fontSize = 11.sp, color = Ink4, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 150.dp),
                )
            }
            Spacer(Modifier.height(12.dp))

            // ── 方言徽章 ──
            DialectBadge(spec)

            Spacer(Modifier.height(16.dp))

            // ── 五档滑块选择器 ──
            Text("档位", fontSize = 11.sp, color = Ink4, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(7.dp))
            LevelSegmented(
                selected = spec.level,
                enabled = true,
                onSelect = { key ->
                    hapticTick(context, strong = key == "high")
                    vm.saveConfig(vm.config.copy(thinking = key))
                },
            )
            Spacer(Modifier.height(9.dp))
            // 当前档位的说明 —— 随选切换，带淡入淡出
            AnimatedContent(
                targetState = spec.level,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "levelHint",
            ) { lv ->
                val def = REASONING_LEVELS.firstOrNull { it.key == lv }
                Text(
                    def?.hint.orEmpty(),
                    fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
                )
            }

            Spacer(Modifier.height(18.dp))

            // ── 实际下发预览（"它真的在做事"的证据）──
            Text("实际下发", fontSize = 11.sp, color = Ink4, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Paper3)
                    .border(0.4.dp, Line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (spec.wirePreview.isBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Info, null, Modifier.size(13.dp), tint = Ink4,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                spec.dialect == ReasoningDialect.NONE ->
                                    "不下发任何思考参数（该模型没有可调强度）"
                                spec.level == "auto" ->
                                    "不下发 —— 自动档不干预端点默认行为"
                                else -> "不下发"
                            },
                            fontSize = 12.sp, color = Ink4,
                        )
                    }
                } else {
                    AnimatedContent(
                        targetState = spec.wirePreview,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                        label = "wire",
                    ) { w -> Text(w, fontSize = 12.sp, color = AccentInk, fontFamily = FontFamily.Monospace) }
                }
            }

            // 回执：端点自报的思考 token
            if (lastAi != null && lastAi.reasoningTokens > 0) {
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, null, Modifier.size(12.dp), tint = Ok)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "上一轮端点自报思考 ${lastAi.reasoningTokens} tokens" +
                            (if (lastAi.thinkingMs > 0) " · 耗时 ${lastAi.thinkingMs / 1000}.${(lastAi.thinkingMs % 1000) / 100}s" else ""),
                        fontSize = 11.sp, color = Ok,
                    )
                }
            } else if (lastAi != null && lastAi.thinking.isNotBlank()) {
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, null, Modifier.size(12.dp), tint = Ok)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "上一轮确实思考了（${lastAi.thinking.length} 字）——该端点不回传 reasoning_tokens 用量",
                        fontSize = 11.sp, color = Ink3,
                    )
                }
            } else if (lastAi != null && spec.applicable && spec.level != "auto" && spec.level != "off") {
                // 参数发出去了，但上一轮既没有思考正文、端点也没回传 reasoning_tokens。
                // 这不是"没显示"，是**大概率没生效** —— 端点收了参数但忽略掉了。
                // 明确说出来，用户才知道该换方言或填自定义参数，而不是以为功能坏了。
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        Icons.Rounded.WarningAmber, contentDescription = null,
                        modifier = Modifier.size(12.dp).padding(top = 2.dp), tint = WarnInk,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "上一轮已下发思考参数，但端点没有回传任何思考内容 —— 疑似被忽略了。" +
                            "点下方「开始实测」确认它到底吃哪套参数，或在高级里填自定义参数。",
                        fontSize = 11.sp, color = WarnInk, lineHeight = 15.sp,
                    )
                }
            } else if (spec.applicable && spec.level != "auto") {
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Info, null, Modifier.size(12.dp), tint = Ink4)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "发一条消息就能在这里看到它是否真的思考了",
                        fontSize = 11.sp, color = Ink4,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            // ── 实测 ──
            ProbeSection(
                cfg = cfg,
                probing = probing,
                results = probeResults,
                probed = probed,
                onProbe = {
                    if (probing) return@ProbeSection
                    if (!cfg.configured) {
                        probeResults = emptyList()
                        return@ProbeSection
                    }
                    hapticTick(context, strong = true)
                    probing = true
                    probeResults = emptyList()
                    scope.launch {
                        val results = withContext(Dispatchers.IO) { probeAllDialects(cfg) }
                        probeResults = results
                        probing = false
                        val winner = results.firstOrNull { it.ok }?.dialect
                        val landed = winner ?: ReasoningDialect.NONE
                        ReasoningProbeStore.put(context, cfg.url, cfg.model, landed)
                        probed = landed
                    }
                },
            )

            Spacer(Modifier.height(16.dp))

            // ── 高级：强制方言 ──
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .clickable { showAdvanced = !showAdvanced; hapticTick(context) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("高级：手动指定方言", fontSize = 12.sp, color = Ink3, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Text(
                    if (cfg.forceDialect == ReasoningEngine.AUTO) "自动" else
                        runCatching { ReasoningDialect.valueOf(cfg.forceDialect).label }.getOrDefault("自动"),
                    fontSize = 11.sp, color = Ink4,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (showAdvanced) Icons.Rounded.Check else Icons.Rounded.Description,
                    null, Modifier.size(12.dp), tint = Ink4,
                )
            }
            AnimatedVisibility(
                visible = showAdvanced,
                enter = expandVertically(spring(stiffness = 700f)) + fadeIn(tween(150)),
                exit = shrinkVertically(spring(stiffness = 700f)) + fadeOut(tween(100)),
            ) {
                Column {
                    Text(
                        "推断错了就手动压过它。比如自建网关把思考参数改名成 thinking.type，" +
                            "或者你需要强行往端点塞 reasoning_effort。",
                        fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    ForceDialectRow(cfg, context) { v -> vm.saveConfig(vm.config.copy(forceDialect = v)) }

                    Spacer(Modifier.height(14.dp))
                    Text(
                        "自定义参数（终极兜底）",
                        fontSize = 12.sp, color = Ink3, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "自写 AI 用的字段名五花八门，标准方言都不认时，直接把要发的 JSON 写在这。" +
                            "它会被原样合并进请求体，优先级高于上面所有推断与探测。",
                        fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(7.dp))
                    CustomJsonField(
                        value = cfg.customReasoningJson,
                        context = context,
                        onApply = { raw -> vm.saveConfig(vm.config.copy(customReasoningJson = raw)) },
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
        }
    }
}

/** 方言徽章：一眼看出「这个端点被判定吃哪套参数、能不能调」。 */
@Composable
private fun DialectBadge(spec: ReasoningSpec) {
    val ok = spec.applicable
    val tone = when {
        !ok -> WarnInk
        spec.uncertain -> Ink2
        else -> AccentInk
    }
    val bg = when {
        !ok -> Paper2
        spec.uncertain -> Paper3
        else -> AccentSoft
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(
                1.dp,
                if (!ok) WarnInk.copy(alpha = 0.35f) else Line,
                RoundedCornerShape(11.dp),
            )
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when {
                    !ok -> Icons.Rounded.WarningAmber
                    spec.forced -> Icons.Rounded.Bolt
                    else -> Icons.Rounded.Psychology
                },
                null,
                Modifier.size(17.dp),
                tint = tone,
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        spec.dialect.label,
                        fontSize = 13.sp, color = tone, fontWeight = FontWeight.SemiBold,
                    )
                    if (spec.dialect != ReasoningDialect.NONE) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            spec.dialect.wire,
                            fontSize = 10.sp, color = Ink4,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(spec.note, fontSize = 11.sp, color = Ink3, lineHeight = 15.sp)
            }
        }
    }
}

/**
 * 五档弹簧分段选择器。
 *
 * 选中背景用 `animateDpAsState + spring` 平移 —— 它要"滑"过去而不是"跳"过去，
 * 这是这一片 UI 里唯一值得做重动效的地方（用户每次调档都会看到）。
 * 档位固定的 5 个，所以用等分宽度而不是测量文本宽度。
 */
@Composable
private fun LevelSegmented(
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val index = REASONING_LEVELS.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val n = REASONING_LEVELS.size
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(Paper3)
            .border(0.4.dp, Line, RoundedCornerShape(11.dp))
            .padding(3.dp),
    ) {
        val w = maxWidth
        val itemW = w / n
        val offset by animateDpAsState(
            targetValue = itemW * index,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "segThumb",
        )
        // 滑块
        // 🔴 高度必须写死 30.dp，不能 fillMaxHeight()：本控件挂在 verticalScroll 的
        //    Column 里，垂直约束无界（maxHeight = ∞），fillMaxHeight 在无界约束下是
        //    no-op → 空 Box 高度塌成 0 → 深色滑块整个不渲染。后果：选中档的文字色是
        //    OnAccent（近白，设计上压在深滑块上），滑块没了就变成白字压浅底 = 隐形，
        //    用户看到的正是「切换档位后那个字看不到了」（截图 seg0 暗像素 0 实锤）。
        //    30.dp 与下方 Row 每格 .height(30.dp) 对齐。
        Box(
            Modifier
                .offset(x = offset)
                .width(itemW)
                .height(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (enabled) Accent else Ink4.copy(alpha = 0.25f)),
        )
        Row(Modifier.fillMaxWidth()) {
            REASONING_LEVELS.forEachIndexed { i, def ->
                val on = i == index
                val textColor by animateFloatAsState(
                    targetValue = if (on) 1f else 0f,
                    animationSpec = tween(160),
                    label = "segAlpha",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = enabled) { onSelect(def.key) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        def.label,
                        fontSize = 12.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        // 选中态白字压 Accent 底；未选中中灰。用 alpha 混合做过渡，避免颜色硬切
                        color = if (on) OnAccent else Ink3.copy(alpha = 1f - textColor * 0.3f),
                    )
                }
            }
        }
    }
}

/** 实测区：按钮 + 逐条结果（结果逐行淡入，不让它一次性砸出来）。 */
@Composable
private fun ProbeSection(
    cfg: ModelConfig,
    probing: Boolean,
    results: List<ReasoningEngine.ProbeResult>,
    probed: ReasoningDialect?,
    onProbe: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Science, null, Modifier.size(14.dp), tint = Ink3)
            Spacer(Modifier.width(6.dp))
            Text("实测这个端点吃哪套参数", fontSize = 12.sp, color = Ink3, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            if (probed != null) {
                Text(
                    "已测：" + probed.label,
                    fontSize = 10.sp, color = Ink4,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (probing) Paper3 else AccentSoft)
                .border(0.4.dp, if (probing) Line else Accent.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                .pressable({ onProbe() }, context, enabled = !probing)
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (probing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ShimmerBox(Modifier.width(12.dp).height(12.dp), shape = CircleShape)
                    Spacer(Modifier.width(8.dp))
                    Text("正在逐个方言试发（每次只用 1 token）…", fontSize = 12.sp, color = Ink3)
                }
            } else {
                Text(
                    if (!cfg.configured) "先配置好模型与 Key 才能实测" else "开始实测",
                    fontSize = 13.sp,
                    color = if (cfg.configured) AccentInk else Ink4,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        results.forEach { r ->
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    if (r.ok) Icons.Rounded.Check else Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp).padding(top = 2.dp),
                    tint = if (r.ok) Ok else Ink4,
                )
                Spacer(Modifier.width(6.dp))
                Column {
                    Text(
                        r.dialect.label + " · " + r.dialect.wire,
                        fontSize = 11.sp,
                        color = if (r.ok) Ok else Ink3,
                        fontWeight = if (r.ok) FontWeight.Medium else FontWeight.Normal,
                    )
                    Text(r.detail, fontSize = 10.sp, color = Ink4, lineHeight = 14.sp)
                }
            }
        }
    }
}

/** 强制方言的行选择器。 */
@Composable
private fun ForceDialectRow(cfg: ModelConfig, context: Context, onChange: (String) -> Unit) {
    // CUSTOM 有独立输入框，不混进这一列单选里
    val options = listOf(ReasoningEngine.AUTO to "自动推断") +
        ReasoningDialect.entries.filter { it != ReasoningDialect.CUSTOM }.map { it.name to it.label }
    Column {
        options.forEach { (value, label) ->
            val on = cfg.forceDialect == value ||
                (value == ReasoningEngine.AUTO && cfg.forceDialect.isBlank())
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { hapticTick(context); onChange(value) }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (on) Accent else Color.Transparent)
                        .border(0.4.dp, if (on) Accent else Line, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) Box(Modifier.size(5.dp).clip(CircleShape).background(OnAccent))
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    label, fontSize = 12.sp,
                    color = if (on) AccentInk else Ink2,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                )
                if (value != ReasoningEngine.AUTO) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        ReasoningDialect.valueOf(value).wire,
                        fontSize = 9.sp, color = Ink4, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.alpha(0.9f),
                    )
                }
            }
        }
    }
}

/**
 * 自定义思考参数的输入框。
 *
 * 校验实时做：非法 JSON 立刻标红并禁用「应用」，绝不让一串坏 JSON 落库 ——
 * 一旦落库，之后每条消息的请求体都是坏的，用户会以为整个模型挂了。
 * 留空 = 不用自定义，回落正常方言推断。
 */
@Composable
private fun CustomJsonField(value: String, context: Context, onApply: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    val parsed = remember(text) { ReasoningEngine.parseCustom(text) }
    val blank = text.isBlank()
    val valid = blank || parsed != null
    val changed = text.trim() != value.trim()

    Column {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(Paper3)
                .border(
                    1.dp,
                    when {
                        blank -> Line
                        parsed == null -> Err
                        else -> Accent.copy(alpha = 0.4f)
                    },
                    RoundedCornerShape(9.dp),
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            androidx.compose.foundation.text.BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 12.sp,
                    color = Ink,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (text.isEmpty()) {
                        Text(
                            """{"think_mode":"deep"}""",
                            fontSize = 12.sp, color = Ink4, fontFamily = FontFamily.Monospace,
                        )
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    blank -> "留空 = 不使用自定义参数"
                    parsed == null -> "不是合法的 JSON 对象，应用前的请求不会被污染"
                    else -> "合法，共 ${parsed.size} 个字段：" +
                        parsed.keys.joinToString(", ")
                },
                fontSize = 10.sp,
                color = when {
                    blank -> Ink4
                    parsed == null -> Err
                    else -> Ok
                },
                modifier = Modifier.weight(1f),
                lineHeight = 14.sp,
            )
            if (changed) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (valid) Accent else Paper3)
                        .pressable(
                            {
                                if (valid) {
                                    onApply(text.trim())
                                    hapticTick(context, strong = true)
                                }
                            },
                            context,
                            enabled = valid,
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        "应用",
                        fontSize = 11.sp,
                        color = if (valid) OnAccent else Ink4,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * 逐套方言真发一次请求实测。
 *
 * 用 `max_tokens=1` + 一句 "hi"：成本几乎为零（一次 1 个输出 token），
 * 但足以判断端点认不认这个参数 —— 支持的返回 200，不认识的未知字段会 400/422。
 * 第一个成功就停，后面的不再试，省时间省额度。
 *
 * 注意：这是**同步阻塞**调用，必须在 Dispatchers.IO 里跑。
 */
private fun probeAllDialects(cfg: ModelConfig): List<ReasoningEngine.ProbeResult> {
    val out = mutableListOf<ReasoningEngine.ProbeResult>()
    val endpoint = cfg.url.trimEnd('/') + "/chat/completions"
    val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()
    for (d in ReasoningEngine.PROBE_ORDER) {
        val payload = ReasoningEngine.probePayload(cfg.model, d, cfg.maxTokens)
        val req = okhttp3.Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${cfg.key}")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        val pair = try {
            client.newCall(req).execute().use { r ->
                r.code to (r.body?.string().orEmpty())
            }
        } catch (t: Throwable) {
            out += ReasoningEngine.ProbeResult(d, false, "网络错误：${t.message ?: t.javaClass.simpleName}")
            continue
        }
        val r = ReasoningEngine.interpretProbe(d, pair.first, pair.second)
        out += r
        if (r.ok) break
    }
    return out
}
