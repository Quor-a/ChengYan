package com.chengyan.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.ui.theme.*
import com.chengyan.app.ui.components.pressable

/**
 * 设置板块的统一视觉组件（澄言自研）。
 *
 * 设计取向：**分组卡片 + 细线分隔**，标题一行、说明能省则省，
 * 不用药丸按钮、不用彩色图标块、不用大段解释文字 —— 那些是「AI 味」的主要来源。
 * 全部设置子页共用这一套，改样式只改这里。
 */

/** 分组标题：小字、留白多、不描边。 */
@Composable
fun SettingsGroupTitle(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = Ink3,
        letterSpacing = 0.4.sp,
        modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp),
    )
}

/** 一个分组的容器卡片：圆角 14、1dp 描边、Card 底色。 */
@Composable
fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Card,
        border = BorderStroke(1.dp, Line),
    ) {
        Column(Modifier.padding(vertical = 2.dp), content = content)
    }
}

/** 行与行之间的细线（左右留白，与标题对齐）。 */
@Composable
fun SettingDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 14.dp),
        thickness = 0.7.dp,
        color = Line,
    )
}

/**
 * 可点击的导航行：标题 + 可选说明 + 右侧值 + ›。
 * 说明只在真有必要时传（一行为限），别写句子。
 */
@Composable
fun SettingNavRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().pressable(onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = Ink)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle, fontSize = 11.sp, color = Ink3,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Text(value, fontSize = 12.sp, color = Ink3, maxLines = 1)
            Spacer(Modifier.width(4.dp))
        }
        Text("›", fontSize = 17.sp, color = Ink4)
    }
}

/** 开关行。 */
@Composable
fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (enabled) Modifier.pressable({ onCheckedChange(!checked) }, scale = 0.985f) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = if (enabled) Ink else Ink3)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 11.sp, color = Ink3, maxLines = 2, modifier = Modifier.padding(top = 1.dp))
            }
        }
        Switch(
            checked = checked, onCheckedChange = onCheckedChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Card,
                checkedTrackColor = Accent,
                uncheckedThumbColor = Card,
                uncheckedTrackColor = Line2,
                uncheckedBorderColor = Line2,
            ),
            modifier = Modifier.height(26.dp),
        )
    }
}

/** 触发动作的行（无右侧箭头），destructive 时标题用红。 */
@Composable
fun SettingActionRow(
    title: String,
    subtitle: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().pressable(onClick).padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Text(title, fontSize = 15.sp, color = if (destructive) Err else Ink)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

/**
 * 分段控件（替代满屏药丸按钮）：一条底槽 + 选中格的实心块。
 * 尺寸固定 34dp，字 13sp，最多 4 项。
 */
@Composable
fun SettingsSegTabs(
    labels: List<String>,
    index: Int,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier.fillMaxWidth().background(Line.copy(alpha = 0.45f), RoundedCornerShape(10.dp)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val on = i == index
            Box(
                Modifier.weight(1f).height(30.dp)
                    .background(if (on) Card else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
                    .pressable({ onChange(i) }, scale = 0.96f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    color = if (on) Ink else Ink3,
                )
            }
        }
    }
}

/** 页面顶部的一句说明：小字灰、最多两行。不要再写段落。 */
@Composable
fun SettingsHint(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        color = Ink4,
        lineHeight = 15.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 8.dp),
    )
}

/** 主要动作按钮（实心，单行文字），不再用 44dp 描边大按钮。 */
@Composable
fun SettingsPrimaryButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(42.dp)
            .background(Accent, RoundedCornerShape(11.dp))
            .pressable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Paper)
    }
}
