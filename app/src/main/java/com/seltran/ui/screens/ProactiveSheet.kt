@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

/**
 * 主动发言设置（人格自己找你说话）。
 *
 * 为什么单独做一个弹层：开口频率、静默时段、每日上限这三件事**必须能调**。
 * 写死成「每 20 分钟、半夜也说、一天六句」，用户第二次就会把这个功能关掉 ——
 * 那和"开关不接线"没有本质区别。这里同时给一个「现在说一句」的按钮：
 * 用户不用等 20 分钟才知道到底通没通。
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.Proactive
import com.seltran.ui.components.GlassSwitch
import com.seltran.ui.theme.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun ProactiveSettingsSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var cfg by remember { mutableStateOf(Proactive.config(ctx)) }
    var status by remember { mutableStateOf(Proactive.statusText(ctx)) }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 当前人格 + 它的「主动发言」开关状态：不写出来，用户点了「现在说一句」被拒
    // 却不知道为什么（那个开关在灵魂卡编辑器里，离这里有两层）。
    var personaLine by remember { mutableStateOf("") }
    // 打开面板时把"当前这张卡"留下来：卡片开关没开时，这里要能一键打开，
    // 而不是让用户去灵魂卡编辑器里找那个开关。
    var currentCard by remember { mutableStateOf<com.seltran.data.SoulCard?>(null) }
    var logLine by remember { mutableStateOf(listOf<String>()) }
    LaunchedEffect(Unit) {
        val repo = com.seltran.data.SoulRepository(ctx)
        val id = com.seltran.data.ChatStore(ctx).conversations.first()
            .filter { it.messages.isNotEmpty() }
            .maxByOrNull { it.updated }?.soulId?.ifBlank { repo.activeId() }
            ?: repo.activeId()
        val card = repo.loadAll().firstOrNull { it.id == id }
        currentCard = card
        personaLine = if (card == null) "当前没有人格卡，先选一张"
        else "当前人格：${card.name} · 主动发言" + if (card.proactiveMode) "已开" else "未开"
        logLine = Proactive.recentLog()
    }

    fun apply(next: Proactive.Config) {
        cfg = next
        Proactive.saveConfig(ctx, next)
        status = Proactive.statusText(ctx)
    }

    GlassSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 22.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("主动发言", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    Text(
                        "没人跟它说话的时候，人格可以自己找你",
                        fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                TextButton(onClick = onDismiss) { Text("完成", fontSize = 13.sp, color = AccentInk) }
            }

            ProactiveDivider()
            if (personaLine.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                    Text(personaLine, fontSize = 11.5.sp, color = Ink3, modifier = Modifier.weight(1f))
                    val card = currentCard
                    if (card != null && !card.proactiveMode) {
                        Box(
                            Modifier
                                .background(AccentSoft, RoundedCornerShape(8.dp))
                                .clickable {
                                    scope.launch {
                                        runCatching {
                                            com.seltran.data.SoulRepository(ctx)
                                                .save(card.copy(proactiveMode = true))
                                        }
                                        currentCard = card.copy(proactiveMode = true)
                                        personaLine = "当前人格：${card.name} · 主动发言已开"
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text("允许它开口", fontSize = 11.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            // ── 总开关 ──
            Row(
                Modifier.fillMaxWidth().clickable { apply(cfg.copy(enabled = !cfg.enabled)) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(16.dp), tint = Accent)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("允许主动找我", fontSize = 13.5.sp, color = Ink, fontWeight = FontWeight.Medium)
                    Text(
                        "关掉后所有人格都不会主动开口（每张卡的开关仍然保留）",
                        fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    )
                }
                GlassSwitch(checked = cfg.enabled, onCheckedChange = { apply(cfg.copy(enabled = it)) })
            }

            // ── 安静多久后才允许开口 ──
            SectionLabel("安静多久之后才开口")
            ChipRow(
                options = listOf(5 to "5 分钟", 10 to "10 分钟", 20 to "20 分钟", 30 to "半小时", 60 to "1 小时"),
                selected = cfg.idleMinutes,
                onPick = { apply(cfg.copy(idleMinutes = it)) },
            )
            Text(
                "太短会抢话：最后一条还是你说的话、它还没回，就不算\"安静\"。",
                fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 4.dp),
            )

            // ── 静默时段 ──
            SectionLabel("静默时段（这段时间绝不打扰）")
            Row(verticalAlignment = Alignment.CenterVertically) {
                HourStepper(
                    label = "从",
                    hour = cfg.quietStart,
                    onChange = { apply(cfg.copy(quietStart = it)) },
                )
                Spacer(Modifier.width(10.dp))
                HourStepper(
                    label = "到",
                    hour = cfg.quietEnd,
                    onChange = { apply(cfg.copy(quietEnd = it)) },
                )
            }
            Text(
                if (cfg.quietStart == cfg.quietEnd) "起止相同 = 不设静默时段（半夜也会说话）"
                else "跨零点自动处理：${cfg.quietStart}:00 到次日 ${cfg.quietEnd}:00",
                fontSize = 11.sp,
                color = if (cfg.quietStart == cfg.quietEnd) Err else Ink4,
                modifier = Modifier.padding(top = 4.dp),
            )

            // ── 每日上限 ──
            SectionLabel("每天最多说几句")
            ChipRow(
                options = listOf(2 to "2 句", 4 to "4 句", 6 to "6 句", 10 to "10 句"),
                selected = cfg.dailyCap,
                onPick = { apply(cfg.copy(dailyCap = it)) },
            )

            ProactiveDivider()
            // ── 事件触发（钩子触发一句话）──
            Row(
                Modifier.fillMaxWidth().clickable { apply(cfg.copy(eventSpeak = !cfg.eventSpeak)) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(16.dp), tint = Accent)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("有事发生时也开口", fontSize = 13.5.sp, color = Ink, fontWeight = FontWeight.Medium)
                    Text(
                        "短信、通知、到家、低电量等事件可直接触发一句话（规则在 设置 › 主动能力）",
                        fontSize = 11.sp, color = Ink4, lineHeight = 15.sp,
                    )
                }
                GlassSwitch(checked = cfg.eventSpeak, onCheckedChange = { apply(cfg.copy(eventSpeak = it)) })
            }
            Row(
                Modifier.fillMaxWidth().clickable { apply(cfg.copy(eventInQuiet = !cfg.eventInQuiet)) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(26.dp))
                Column(Modifier.weight(1f)) {
                    Text("重要事件穿透静默时段", fontSize = 12.5.sp, color = Ink2)
                    Text("默认不穿透：半夜的推送不该把你叫醒", fontSize = 10.5.sp, color = Ink4)
                }
                GlassSwitch(checked = cfg.eventInQuiet, onCheckedChange = { apply(cfg.copy(eventInQuiet = it)) })
            }

            ProactiveDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Timer, null, Modifier.size(14.dp), tint = Ink4)
                Spacer(Modifier.width(8.dp))
                Text(status, fontSize = 11.5.sp, color = Ink3)
            }

            // ── 立刻试一句 ──
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth()
                    .background(AccentSoft, RoundedCornerShape(12.dp))
                    .clickable(enabled = !busy) {
                        busy = true
                        result = ""
                        scope.launch {
                            val r = runCatching { Proactive.speak(ctx, force = true) }
                                .getOrElse { "出错：${it.message ?: it.javaClass.simpleName}" }
                            result = r
                            status = Proactive.statusText(ctx)
                            busy = false
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = AccentInk,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在让它开口…", fontSize = 13.sp, color = AccentInk)
                } else {
                    Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(16.dp), tint = Accent)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("现在说一句", fontSize = 13.5.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                        Text("跳过时间限制立刻生成一条（人格的开关仍要开着）", fontSize = 11.sp, color = Ink3)
                    }
                }
            }
            if (result.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Paper2,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    Text(
                        result,
                        fontSize = 12.sp, color = Ink2, lineHeight = 18.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            // ── 最近判定（"到底通没通"的自查证据）────────────────────
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("最近判定", fontSize = 12.sp, color = Ink4, modifier = Modifier.weight(1f))
                Text(
                    "刷新",
                    fontSize = 11.sp, color = AccentInk,
                    modifier = Modifier.clickable { logLine = Proactive.recentLog() }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
                // 用户想立刻验证时不必等 12 分钟
                Text(
                    "重置计时",
                    fontSize = 11.sp, color = Ink3,
                    modifier = Modifier.clickable {
                        Proactive.resetThrottle(ctx)
                        status = Proactive.statusText(ctx)
                        logLine = Proactive.recentLog()
                        result = "已重置节流：下一次心跳就会重新判定"
                    }.padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
            if (logLine.isEmpty()) {
                Text(
                    "进程刚起，还没跑过判定。心跳每 60 秒判定一次，闹钟每 15 分钟兜底一次。",
                    fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Paper2,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    Column(Modifier.padding(10.dp)) {
                        logLine.take(8).forEach { line ->
                            Text(line, fontSize = 10.5.sp, color = Ink3, lineHeight = 15.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProactiveDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(0.6.dp).background(Line2))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, fontSize = 12.sp, color = Ink4,
        modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
    )
}

/** 一排可选胶囊（单选）。 */
@Composable
private fun ChipRow(options: List<Pair<Int, String>>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier
                    .background(if (on) Accent else Paper2, RoundedCornerShape(9.dp))
                    .clickable { onPick(value) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    label,
                    fontSize = 12.sp,
                    color = if (on) OnAccent else Ink2,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/** 小时步进（0-23），用 ± 而不是输入框：小屏上敲数字比点两下慢。 */
@Composable
private fun HourStepper(label: String, hour: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier
            .background(Paper2, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 11.sp, color = Ink4)
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Rounded.Remove, null,
            Modifier.size(16.dp).clickable { onChange((hour + 23) % 24) },
            tint = Ink2,
        )
        Text(
            "%02d:00".format(hour),
            fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Icon(
            Icons.Rounded.Add, null,
            Modifier.size(16.dp).clickable { onChange((hour + 1) % 24) },
            tint = Ink2,
        )
    }
}
