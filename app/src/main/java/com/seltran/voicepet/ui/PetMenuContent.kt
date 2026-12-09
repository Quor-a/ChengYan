package com.seltran.voicepet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.GlassSegTabs
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.FrostCard
import com.seltran.ui.theme.GlassLevel
import com.seltran.ui.theme.GlassDivider
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper2
import com.seltran.voicepet.core.PetPack
import com.seltran.voicepet.core.PetPlacement
import com.seltran.voicepet.core.PetFloat

/**
 * 长按宠物弹出的互动菜单。
 *
 * 内容是**宠物包里声明的** `interactions`（大肥鱼 12 条：打招呼 / 安慰 / 笑话 / 冷知识 /
 * 唱歌 / 开饭 / 睡觉 / 起来 / 余额 / 工作 / 庆祝 / 摸摸头），
 * 不是 App 里另写一套固定按钮 —— 换一个宠物包，菜单就跟着变。
 *
 * 每点一条：播这条声明的动画 → 把这句 prompt 当用户输入交给 LLM → 回复被朗读。
 *
 * 底部顺手放了位置模式切换：桌面上想换「物理 / 漂浮 / 固定」不用每次都进设置页。
 * 菜单是全屏透明层，点空白处关掉；卡片浮在宠物上方（上方放不下就翻到下方）。
 */
@Composable
fun PetMenuContent(
    petName: String,
    interactions: List<PetPack.Interaction>,
    mode: String,
    /** 宠物窗口当前的位置与本体尺寸（px），用于把卡片摆在它旁边。 */
    petX: Int,
    petY: Int,
    bodyW: Int,
    bodyH: Int,
    onInteraction: (PetPack.Interaction) -> Unit,
    onMode: (String) -> Unit,
    onClose: () -> Unit,
) {
    val modeIndex = when (mode) {
        PetFloat.MODE_FREEROAM -> 1
        PetFloat.MODE_PINNED -> 2
        else -> 0
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // 极淡的一层压暗：够把卡片和桌面分开，又不至于像弹窗遮罩那样抢戏
            .background(Color(0x14000000))
            .pressable(onClose, scale = 1f),
    ) {
        val density = LocalDensity.current
        val cardWidth = 252.dp
        val margin = with(density) { 10.dp.roundToPx() }
        val gap = with(density) { 8.dp.roundToPx() }
        val cardWidthPx = with(density) { cardWidth.roundToPx() }
        var measured by remember { mutableStateOf(IntSize.Zero) }
        // 量到真实高度之前先用估算值定位，避免第一次布局时卡片先出现在下方再跳到上方（闪一下）
        val estH = with(density) { ((interactions.chunked(3).size * 40) + 150).dp.roundToPx() }
        val cardH = if (measured.height > 0) measured.height else estH

        val maxWH = constraints.maxWidth
        val maxHH = constraints.maxHeight
        val cx = (petX + bodyW / 2 - cardWidthPx / 2)
            .coerceIn(margin, (maxWH - cardWidthPx - margin).coerceAtLeast(margin))
        val above = petY - cardH - gap
        val cy = if (above >= margin) above
        else (petY + bodyH + gap).coerceIn(margin, (maxHH - cardH - margin).coerceAtLeast(margin))

        FrostCard(
            modifier = Modifier
                .offset(x = with(density) { cx.toDp() }, y = with(density) { cy.toDp() })
                .width(cardWidth)
                .onSizeChanged { measured = it }
                // 卡片自己吃掉点击，别冒泡到外层遮罩把菜单关掉
                .pressable({}, scale = 1f),
            level = GlassLevel.Standard,
            radius = 14.dp,
        ) {
            // 标题：宠物名 + 一句提示
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(petName, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink)
                    Text("选一个互动", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 1.dp))
                }
                Text(
                    "收起",
                    fontSize = 12.sp,
                    color = Ink3,
                    modifier = Modifier.pressable(onClose).padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            GlassDivider(startPadding = 14.dp)

            // 互动网格：三列，纯文字块（不画图标块，避免"AI 味"的彩色小方块）
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                interactions.chunked(3).forEach { rowItems ->
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowItems.forEach { item ->
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Paper2)
                                    .pressable({ onInteraction(item) }, scale = 0.95f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    item.label,
                                    fontSize = 12.sp,
                                    color = Ink2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        // 最后一行不满三列时补空位，别让剩下的格子被拉宽
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            GlassDivider(startPadding = 14.dp)
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text("位置模式", fontSize = 11.sp, color = Ink3, modifier = Modifier.padding(start = 2.dp, bottom = 6.dp))
                GlassSegTabs(
                    labels = listOf("物理活动", "自由漂浮", "固定位置"),
                    index = modeIndex,
                    onChange = { i ->
                        onMode(
                            when (i) {
                                1 -> PetFloat.MODE_FREEROAM
                                2 -> PetFloat.MODE_PINNED
                                else -> PetFloat.MODE_PHYSICS
                            }
                        )
                    },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "物理活动：受重力站在屏幕底部自己散步；漂浮：在屏幕里游走；固定：只跟着手指走。",
                    fontSize = 10.sp,
                    color = Ink4,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, top = 4.dp),
                )
            }
        }
    }
}

/** 位置模式的三个可选项，供设置页复用（与菜单保持同一套文案）。 */
val PET_MODE_LABELS = listOf("物理活动", "自由漂浮", "固定位置")

fun petModeIndexOf(mode: String): Int = when (mode) {
    PetFloat.MODE_FREEROAM -> 1
    PetFloat.MODE_PINNED -> 2
    else -> 0
}

fun petModeAt(index: Int): String = when (index) {
    1 -> PetFloat.MODE_FREEROAM
    2 -> PetFloat.MODE_PINNED
    else -> PetFloat.MODE_PHYSICS
}

/** 读当前持久化的位置模式（设置页与菜单共用）。 */
fun currentPetMode(context: android.content.Context): String = PetPlacement.mode(context)
