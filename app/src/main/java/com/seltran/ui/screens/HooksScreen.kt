package com.seltran.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.Autonomous
import com.seltran.hooks.HookEngine
import com.seltran.hooks.HookKind
import com.seltran.hooks.HookRule
import com.seltran.hooks.HookStore
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Card
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line2
import com.seltran.ui.theme.Paper2
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主动能力页：事件钩子 + 后台长任务。
 *
 * 这两个是同一件事的两面：
 *  · **钩子**决定"什么时候该动"（短信、通知、位置、电量、网络、屏幕、时间、应用）；
 *  · **长任务**决定"动起来之后怎么把事情做完"（脱离界面在后台跑，完成后把结果落进会话）。
 *
 * 页面结构按用户能自查的顺序排：先看"权限够不够"（不够就算配了也不会响）→
 * 再看"规则有没有在工作"（触发记录）→ 最后才是新建规则。
 */
@Composable
fun HooksContent() {
    val ctx = LocalContext.current
    var rules by remember { mutableStateOf(HookStore.all(ctx)) }
    var events by remember { mutableStateOf(HookStore.events(ctx)) }
    var status by remember { mutableStateOf(HookEngine.status(ctx)) }
    var autoTasks by remember { mutableStateOf(Autonomous.all(ctx)) }
    var formOpen by remember { mutableStateOf(false) }
    var editId by remember { mutableStateOf<String?>(null) }
    var toast by remember { mutableStateOf("") }

    fun refresh() {
        rules = HookStore.all(ctx)
        events = HookStore.events(ctx)
        status = HookEngine.status(ctx)
        autoTasks = Autonomous.all(ctx)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {

        // ── 一、权限 ─────────────────────────────────────────────
        GroupTitle("先让手机允许它听见")
        SettingsCardBox {
            PermRow(
                title = "通知监听",
                desc = "收到通知时能读到应用名、标题和正文（由系统授权，随时可收回）",
                ok = status.notification,
                action = "去开启",
            ) {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { toast = "打不开通知设置：${it.message}" }
            }
            DividerLine()
            PermRow(
                title = "短信权限",
                desc = "收到短信时读取发件人与正文，用于「重要短信念给我听」这类规则",
                ok = status.sms,
                action = "授权",
            ) {
                permLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
            }
            DividerLine()
            PermRow(
                title = "定位",
                desc = "到达 / 离开某个地点时触发（只用被动 + 基站定位，不常开 GPS）",
                ok = status.location,
                action = "授权",
            ) {
                permLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    )
                )
            }
            DividerLine()
            PermRow(
                title = "无障碍服务",
                desc = "读取当前打开的应用，用于「打开某个应用时提醒我」",
                ok = status.accessibility,
                action = "去开启",
            ) {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { toast = "打不开无障碍设置：${it.message}" }
            }
            DividerLine()
            PermRow(
                title = "关闭电池优化",
                desc = "不关的话，息屏一段时间后系统会冻结本应用，钩子和长任务都会停",
                ok = status.batteryOptIgnored,
                action = "去关闭",
            ) {
                runCatching {
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                }.onFailure {
                    // 部分 ROM 没有这个 action，退回电池优化列表
                    runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }
        }
        Hint(
            "当前状态：" + HookEngine.statusText(ctx) + "。缺哪一项，上面那一行就是红的。\n" +
                "位置规则想在息屏后继续生效，还需要在系统设置里把本应用的定位权限改成「始终允许」" +
                "（Android 10+ 不允许应用自己申请后台定位，只能你去设）。"
        )

        // ── 二、规则 ─────────────────────────────────────────────
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupTitle("事件钩子", Modifier.weight(1f), topPad = 0.dp)
            Row(
                Modifier
                    .background(Accent, RoundedCornerShape(9.dp))
                    .clickable {
                        editId = null
                        formOpen = !formOpen
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(14.dp), tint = Color.White)
                Spacer(Modifier.width(4.dp))
                Text("新建", fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
            }
        }
        Hint("规则在后台常驻：满足条件就执行，不需要你打开 App。每条都有冷却时间，不会刷屏。")

        if (rules.isEmpty() && !formOpen) {
            EmptyBox("还没有规则。\n先点右上角「新建」，或者直接跟 AI 说「到家提醒我拿快递」。")
        }

        rules.forEach { r ->
            RuleRow(
                rule = r,
                onToggle = { on ->
                    HookStore.setEnabled(ctx, r.id, on)
                    HookEngine.refresh(ctx)
                    refresh()
                },
                onDelete = {
                    HookStore.remove(ctx, r.id)
                    HookEngine.refresh(ctx)
                    refresh()
                },
                onTest = {
                    toast = HookEngine.test(ctx, r)
                    refresh()
                },
                onEdit = {
                    editId = r.id
                    formOpen = true
                },
            )
        }

        if (formOpen) {
            val editing = editId?.let { id -> rules.firstOrNull { it.id == id } }
            RuleForm(
                initial = editing,
                onCancel = { formOpen = false; editId = null },
                onSave = { rule ->
                    if (editing == null) HookStore.add(ctx, rule) else HookStore.update(ctx, rule)
                    HookEngine.refresh(ctx)
                    formOpen = false
                    editId = null
                    refresh()
                    toast = "已保存「${rule.name.ifBlank { HookKind.label(rule.kind) }}」"
                },
            )
        }

        // ── 三、触发记录 ─────────────────────────────────────────
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupTitle("最近触发", Modifier.weight(1f), topPad = 0.dp)
            if (events.isNotEmpty()) {
                Text(
                    "清空",
                    fontSize = 12.sp,
                    color = Ink3,
                    modifier = Modifier.clickable {
                        HookStore.clearEvents(ctx)
                        refresh()
                    }.padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        if (events.isEmpty()) {
            EmptyBox("还没有触发过。\n配好规则后，可以点规则右边的「测试」立刻验证一次。")
        } else {
            SettingsCardBox {
                events.take(12).forEachIndexed { i, e ->
                    if (i > 0) DividerLine()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                e.ruleName.ifBlank { HookKind.label(e.kind) },
                                fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(e.at)),
                                fontSize = 10.5.sp, color = Ink4,
                            )
                        }
                        Text(e.detail, fontSize = 11.5.sp, color = Ink3, modifier = Modifier.padding(top = 2.dp))
                        Text(
                            e.result,
                            fontSize = 11.sp,
                            color = if (e.result.contains("失败") || e.result.contains("跳过")) Err else Ink2,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }

        // ── 四、后台长任务 ───────────────────────────────────────
        GroupTitle("后台长任务")
        Hint("让它在后台把一件开放式的事做完：切走、锁屏、关掉界面都不影响，进度在通知栏，结果会写成一条对话。")
        if (autoTasks.isEmpty()) {
            EmptyBox("还没有跑过后台任务。\n在对话框里说「这件事你直接做完，中间不用问我」就会走这条路。")
        } else {
            SettingsCardBox {
                autoTasks.take(8).forEachIndexed { i, t ->
                    if (i > 0) DividerLine()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                t.title,
                                fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                Modifier
                                    .background(statusColor(t.status).copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(statusLabel(t.status), fontSize = 10.sp, color = statusColor(t.status))
                            }
                        }
                        Text(
                            t.steps.lastOrNull()?.take(60) ?: t.result.take(60).ifBlank { "（还没开始）" },
                            fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 3.dp),
                        )
                        if (t.status == "running" || t.status == "interrupted" || t.status == "failed") {
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (t.status == "running") {
                                    SmallBtn("停止", Err) {
                                        toast = Autonomous.cancel(ctx, t.id)
                                        refresh()
                                    }
                                } else {
                                    SmallBtn("继续", AccentInk) {
                                        toast = Autonomous.resume(ctx, t.id)
                                        refresh()
                                    }
                                }
                                if (t.status != "running") {
                                    SmallBtn("移除", Ink3) {
                                        Autonomous.clear(ctx)
                                        refresh()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (toast.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth().padding(top = 14.dp)
                    .background(AccentSoft, RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                Text(toast, fontSize = 12.sp, color = AccentInk, lineHeight = 17.sp)
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

private fun statusLabel(s: String): String = when (s) {
    "running" -> "运行中"
    "done" -> "已完成"
    "failed" -> "失败"
    "cancelled" -> "已停止"
    "interrupted" -> "被中断"
    else -> s
}

private fun statusColor(s: String): Color = when (s) {
    "running" -> Accent
    "done" -> Color(0xFF3E6B3A)
    "failed" -> Err
    "interrupted" -> Color(0xFF8A5A2B)
    else -> Ink3
}

// ══════════════════════════════════════════════════════════════════
// 规则行
// ══════════════════════════════════════════════════════════════════

@Composable
private fun RuleRow(
    rule: HookRule,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(Card, RoundedCornerShape(12.dp))
            .border(0.5.dp, Line2, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(15.dp), tint = if (rule.enabled) Accent else Ink4)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f).clickable { onEdit() }) {
                Text(
                    rule.name.ifBlank { HookKind.label(rule.kind) },
                    fontSize = 13.5.sp, color = if (rule.enabled) Ink else Ink3, fontWeight = FontWeight.Medium,
                )
                Text(rule.summary(), fontSize = 11.sp, color = Ink3, lineHeight = 15.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.size(width = 40.dp, height = 24.dp),
            )
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("触发 ${rule.fireCount} 次", fontSize = 10.5.sp, color = Ink4, modifier = Modifier.weight(1f))
            Text(
                "测试",
                fontSize = 11.5.sp, color = AccentInk,
                modifier = Modifier.clickable { onTest() }.padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Icon(
                Icons.Rounded.Delete, "删除", Modifier.size(15.dp).clickable { onDelete() },
                tint = Ink4,
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════════
// 新建 / 编辑表单
// ══════════════════════════════════════════════════════════════════

@Composable
private fun RuleForm(
    initial: HookRule?,
    onCancel: () -> Unit,
    onSave: (HookRule) -> Unit,
) {
    var kind by remember { mutableStateOf(initial?.kind ?: HookKind.SMS) }
    var match by remember { mutableStateOf(initial?.match.orEmpty()) }
    var action by remember { mutableStateOf(initial?.action ?: "speak") }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var payload by remember { mutableStateOf(initial?.payload.orEmpty()) }
    var cooldown by remember { mutableStateOf((initial?.cooldownMin ?: 30).toString()) }
    var allowQuiet by remember { mutableStateOf(initial?.allowQuiet ?: false) }

    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp)
            .background(Paper2, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(
            if (initial == null) "新建规则" else "编辑规则",
            fontSize = 13.5.sp, color = Ink, fontWeight = FontWeight.SemiBold,
        )

        FieldLabel("什么时候")
        // 15 种太多了，排成 3 列，小屏也能点
        HookKind.ALL.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { k ->
                    Chip(
                        text = HookKind.label(k),
                        on = k == kind,
                        modifier = Modifier.weight(1f),
                    ) { kind = k }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        FieldLabel("什么条件")
        Input(
            value = match,
            onChange = { match = it },
            hint = HookKind.matchHint(kind),
            keyboardType = if (kind == HookKind.BATTERY_LOW) KeyboardType.Number else KeyboardType.Text,
        )

        FieldLabel("做什么")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("让我说一句", action == "speak", Modifier.weight(1f)) { action = "speak" }
            Chip("发通知", action == "notify", Modifier.weight(1f)) { action = "notify" }
            Chip("后台执行", action == "prompt", Modifier.weight(1f)) { action = "prompt" }
        }

        FieldLabel("规则名（通知标题 / 列表里显示）")
        Input(name, { name = it }, "如：重要短信", KeyboardType.Text)

        if (action == "prompt") {
            FieldLabel("后台要做什么（一句话目标）")
            Input(payload, { payload = it }, "如：把这条短信里的时间和地点整理成一条提醒", KeyboardType.Text)
        }
        if (action == "notify") {
            FieldLabel("通知正文")
            Input(payload, { payload = it }, "如：记得带伞，今天下午有雨", KeyboardType.Text)
        }

        FieldLabel("冷却（分钟，两次触发之间至少隔多久）")
        Input(cooldown, { cooldown = it.filter { c -> c.isDigit() } }, "30", KeyboardType.Number)

        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).clickable { allowQuiet = !allowQuiet },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(
                checked = allowQuiet,
                onCheckedChange = { allowQuiet = it },
                modifier = Modifier.size(width = 40.dp, height = 24.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("半夜也触发", fontSize = 12.sp, color = Ink)
                Text("默认遵守人格的静默时段（23:00–08:00）", fontSize = 10.5.sp, color = Ink4)
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
            Text(
                "取消", fontSize = 12.5.sp, color = Ink3,
                modifier = Modifier.clickable { onCancel() }.padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.background(Accent, RoundedCornerShape(9.dp))
                    .clickable {
                        val r = HookRule(
                            id = initial?.id ?: ("h" + System.currentTimeMillis().toString(36)),
                            name = name.trim(),
                            enabled = initial?.enabled ?: true,
                            kind = kind,
                            match = match.trim(),
                            action = action,
                            payload = payload.trim(),
                            cooldownMin = cooldown.toIntOrNull()?.coerceIn(0, 1440) ?: 30,
                            allowQuiet = allowQuiet,
                            lastFired = initial?.lastFired ?: 0L,
                            fireCount = initial?.fireCount ?: 0,
                            note = initial?.note.orEmpty(),
                        )
                        onSave(r)
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text("保存", fontSize = 12.5.sp, color = Color.White, fontWeight = FontWeight.Medium)
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════
// 小零件
// ══════════════════════════════════════════════════════════════════

@Composable
private fun GroupTitle(text: String, modifier: Modifier = Modifier, topPad: androidx.compose.ui.unit.Dp = 18.dp) {
    Text(
        text,
        fontFamily = FontFamily.Serif,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink,
        modifier = modifier.padding(top = topPad, bottom = 6.dp),
    )
}

@Composable
private fun SettingsCardBox(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Card, RoundedCornerShape(12.dp))
            .border(0.5.dp, Line2, RoundedCornerShape(12.dp)),
    ) { content() }
}

@Composable
private fun DividerLine() {
    Box(Modifier.fillMaxWidth().height(0.6.dp).background(Line2))
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 11.sp, color = Ink3, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun EmptyBox(text: String) {
    Box(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(Paper2, RoundedCornerShape(12.dp)).padding(14.dp)
    ) {
        Text(text, fontSize = 11.5.sp, color = Ink3, lineHeight = 17.sp)
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
}

@Composable
private fun Chip(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .background(if (on) Accent else Card, RoundedCornerShape(8.dp))
            .border(0.5.dp, if (on) Accent else Line2, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 11.sp,
            color = if (on) Color.White else Ink2,
            fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun SmallBtn(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.background(color.copy(alpha = 0.10f), RoundedCornerShape(7.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(text, fontSize = 11.sp, color = color)
    }
}

@Composable
private fun Input(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    keyboardType: KeyboardType,
) {
    Box(
        Modifier.fillMaxWidth()
            .background(Card, RoundedCornerShape(9.dp))
            .border(0.5.dp, Line2, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        if (value.isEmpty()) {
            Text(hint, fontSize = 11.5.sp, color = Ink4, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = TextStyle(fontSize = 12.5.sp, color = Ink),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
    }
}

@Composable
private fun PermRow(
    title: String,
    desc: String,
    ok: Boolean,
    action: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(7.dp)
                .background(if (ok) Color(0xFF3E6B3A) else Err, CircleShape)
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
            Text(desc, fontSize = 10.5.sp, color = Ink3, lineHeight = 14.sp, modifier = Modifier.padding(top = 1.dp))
        }
        if (!ok) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.background(AccentSoft, RoundedCornerShape(7.dp))
                    .clickable { onClick() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text(action, fontSize = 11.sp, color = AccentInk, fontWeight = FontWeight.Medium)
            }
        } else {
            Text("已就绪", fontSize = 10.5.sp, color = Ink4)
        }
    }
}
