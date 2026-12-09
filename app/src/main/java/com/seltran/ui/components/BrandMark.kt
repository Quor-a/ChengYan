package com.seltran.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.seltran.R

/**
 * 应用内品牌标记 —— 与桌面图标同一只猫，**不带任何底板**。
 *
 * ## 为什么去掉了那层渐变底
 * 旧实现给这张图垫了一个圆角方块（`#F4F5F6→#DDDFE2` 渐变 + 0.5dp 描边），
 * 那是照着「桌面图标有底色」去还原的。结果是：应用内每次出现这只猫，都像一个
 * 贴上去的 App 图标块 —— 深色界面里更明显（一块亮方块 + 白描边）。
 * 用户裁定「软件内用到的图标全部必须无背景」，所以这里只保留 `brand_cat` 本体
 * 自带透明通道，边缘已由 `scripts/make_icons.py` 做过连通扩散去背。
 *
 * 🔴 桌面图标仍然是**有底**的：那是 Android 自适应图标规范，前景 PNG 必须配
 *    `ic_launcher_background`，由 launcher 用圆形/方圆遮罩裁切。两者不是一回事：
 *    · 桌面  → `ic_launcher_foreground`（60% 安全区）+ 背景层
 *    · 应用内 → `brand_cat`（92% 占满）+ 无背景
 *
 * 🔴 不要再给它加 `.background(...)` / `.border(...)` / `.shadow(...)`。
 *    任何"容器感"都会让它重新变成一个图标块。
 */
@Composable
fun SeltranMark(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.brand_cat),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
