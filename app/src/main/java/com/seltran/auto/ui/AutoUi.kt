package com.seltran.auto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.GlassLevel
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.frost

/**
 * 自动化两个页面（定时任务 / 工作流）共用的 Seltran 风格小部件。
 * 为什么单开一个文件：这两个页面都是「一列卡片 + 一个编辑弹层」，
 * 如果各写各的输入框/胶囊，很容易出现「同一页里两套圆角、两种边框透明度」——
 * 那正是用户说的"AI 廉价感"。所有视觉常量从这里出。
 */

/** 页面级卡片：白面 + 极细边 + 11dp 圆角（与浏览器/设置页同一套）。 */
@Composable
fun AutoCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .frost(GlassLevel.Standard, 11.dp)
            .border(0.5.dp, Line, RoundedCornerShape(11.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
    ) { content() }
}

/** 小标题（分区眉题）。 */
@Composable
fun AutoLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(bottom = 6.dp),
        fontSize = 11.sp,
        color = Ink3,
        fontWeight = FontWeight.Medium,
    )
}

/** 单行/多行输入框，样式与对话框输入槽一致。 */
@Composable
fun AutoField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minHeight: Dp = 38.dp,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    Box(
        modifier
            .fillMaxWidth()
            // 多行框要能"长高"但也要有底线：只给 heightIn，别写死高度
            .then(if (singleLine) Modifier.height(minHeight) else Modifier.heightIn(min = minHeight))
            .clip(RoundedCornerShape(10.dp))
            .background(Paper2)
            .border(0.5.dp, Line, RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = if (singleLine) 10.dp else 10.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, fontSize = 13.sp, color = Ink4)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            textStyle = TextStyle(fontSize = 13.sp, color = Ink, lineHeight = 19.sp),
            cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = if (singleLine) ImeAction.Done else ImeAction.Default),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 分段胶囊（单选用）。 */
@Composable
fun AutoChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) AccentSoft else Paper2)
            .border(0.5.dp, if (selected) Ink.copy(alpha = 0.18f) else Line, RoundedCornerShape(9.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = if (selected) AccentInk else Ink2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 纯图标方钮（顶栏/卡片右侧用）。 */
@Composable
fun AutoIconBtn(
    icon: ImageVector,
    label: String,
    size: Dp = 30.dp,
    tint: Color = Ink2,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(size * 0.62f), tint = if (enabled) tint else Ink4.copy(alpha = 0.5f))
    }
}

/** 主按钮（深色实底）。 */
@Composable
fun AutoMainBtn(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) Accent else Accent.copy(alpha = 0.25f))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
    }
}

/** 次按钮（描边）。 */
@Composable
fun AutoGhostBtn(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Paper3)
            .border(0.5.dp, Ink.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Medium)
    }
}

/** 一行 key-value 的弱化说明。 */
@Composable
fun AutoMeta(text: String, modifier: Modifier = Modifier, color: Color = Ink3) {
    Text(text, modifier = modifier, fontSize = 11.5.sp, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** 页面空态。 */
@Composable
fun AutoEmpty(icon: ImageVector, title: String, hint: String) {
    Column(
        Modifier.fillMaxWidth().padding(top = 90.dp, start = 32.dp, end = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(15.dp)).background(Paper2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(26.dp), tint = Ink4)
        }
        Text(
            title,
            Modifier.padding(top = 14.dp),
            fontSize = 14.sp,
            color = Ink2,
            fontWeight = FontWeight.Medium,
        )
        Text(
            hint,
            Modifier.padding(top = 6.dp),
            fontSize = 12.sp,
            color = Ink3,
            lineHeight = 18.sp,
        )
    }
}

/** 一行右侧带图标的小动作条（卡片底部用）。 */
@Composable
fun AutoRowActions(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
