package com.seltran.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.seltran.data.AipDoc
import com.seltran.data.VisualFences
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.CodeBg
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Ok
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.Warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.seltran.core.SeltranUa

/**
 * AIP 文档排版（Seltran 版，重新设计，不是Canvas）。
 * 排版语言取"**一页纸**"而不是"一堆卡片"：
 *  - 同一个信封只画一张纸（细描边 + 纸面色 + 14dp 圆角），块与块之间用留白和发丝线分隔，
 *    不再给每个块套色块 —— 那会把文档读成一堆互不相干的组件；
 *  - 标题层级只靠字号 / 字重 / 上留白区分（19 / 15.5 / 14sp），不用背景色块；
 *  - 表格、代码、引用、提示各有一套克制的样式：发丝线、等宽字、左侧 2dp 竖条；
 *  - 图表用 Canvas 直接画（柱 / 线 / 饼），零依赖、亮暗都成立。
 * 三种呈现：
 *  1. [AipDocView] 内联在消息里（限高 520dp，超出内部滚动）；
 *  2. [AipDocDialog] 全屏阅读（整页滚动，顶部标题栏 + 关闭）；
 *  3. 解析失败围栏原样保留 → Markdown 代码块兜底（不会白屏）。
 */
@Composable
fun AipDocView(
    doc: AipDoc.Doc,
    modifier: Modifier = Modifier,
    onExpand: (() -> Unit)? = null,
    maxHeightDp: Int = 520,
) {
    val accent = VisualFences.parseColor(doc.accent)?.let { Color(it) } ?: AccentInk
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Paper3)
            .border(0.5.dp, Line, RoundedCornerShape(14.dp)),
    ) {
        // 纸头
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 13.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                if (doc.title.isNotBlank()) {
                    Text(
                        doc.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                        lineHeight = 23.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                val sub = listOf(doc.subtitle, doc.author).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        sub, fontSize = 11.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (onExpand != null) {
                Text(
                    "全屏",
                    fontSize = 11.sp, color = Ink3,
                    modifier = Modifier.clickable { onExpand() }.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.6.dp).background(accent.copy(alpha = 0.55f)))
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeightDp.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
        ) {
            doc.blocks.forEachIndexed { i, b ->
                BlockView(b, accent, isLast = i == doc.blocks.lastIndex)
            }
        }
    }
}

/** 全屏阅读：整页滚动，纸面铺满，顶栏只有标题与关闭。 */
@Composable
fun AipDocDialog(doc: AipDoc.Doc, onClose: () -> Unit) {
    val accent = VisualFences.parseColor(doc.accent)?.let { Color(it) } ?: AccentInk
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Paper)
                .border(0.5.dp, Line, RoundedCornerShape(16.dp)),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        doc.title.ifBlank { "文档" },
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val sub = listOf(doc.subtitle, doc.author).filter { it.isNotBlank() }.joinToString(" · ")
                    if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = Ink4)
                }
                Box(
                    Modifier.clip(RoundedCornerShape(9.dp)).background(Paper3)
                        .border(0.5.dp, Line, RoundedCornerShape(9.dp))
                        .clickable { onClose() }.padding(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("关闭", fontSize = 12.sp, color = Ink2) }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp).height(1.6.dp).background(accent.copy(alpha = 0.5f)))
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 28.dp),
            ) {
                doc.blocks.forEachIndexed { i, b ->
                    BlockView(b, accent, isLast = i == doc.blocks.lastIndex)
                }
            }
        }
    }
}

/* ══════════════ 块渲染 ══════════════ */

@Composable
private fun BlockView(b: AipDoc.Block, accent: Color, isLast: Boolean) {
    when (b) {
        is AipDoc.Block.Heading -> {
            Text(
                b.text,
                fontSize = when (b.level) { 1 -> 18.sp; 2 -> 15.5.sp; else -> 14.sp },
                fontWeight = if (b.level <= 2) FontWeight.SemiBold else FontWeight.Medium,
                color = Ink,
                lineHeight = 25.sp,
                modifier = Modifier.padding(top = if (b.level == 1) 12.dp else 10.dp, bottom = 5.dp),
            )
        }
        is AipDoc.Block.Section -> {
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(3.dp).height(14.dp).background(accent, RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(8.dp))
                Text(b.title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            }
        }
        is AipDoc.Block.Paragraph -> {
            Text(
                b.text, fontSize = 13.5.sp, color = Ink2, lineHeight = 23.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        is AipDoc.Block.ListB -> {
            Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                b.items.forEachIndexed { idx, s ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            if (b.ordered) "${idx + 1}." else "·",
                            fontSize = 13.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(20.dp),
                        )
                        Text(s, fontSize = 13.5.sp, color = Ink2, lineHeight = 22.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        is AipDoc.Block.Table -> {
            val cols = maxOf(b.headers.size, b.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
            Column(
                Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(9.dp)).border(0.5.dp, Line, RoundedCornerShape(9.dp)),
            ) {
                if (b.headers.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().background(Paper2)) {
                        b.headers.forEachIndexed { i, h ->
                            Text(
                                h, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 7.dp),
                                maxLines = 2,
                            )
                        }
                        repeat(cols - b.headers.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                b.rows.forEachIndexed { ri, row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { cell ->
                            Text(
                                cell, fontSize = 12.sp, color = Ink2,
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                    if (ri != b.rows.lastIndex) {
                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Line))
                    }
                }
            }
        }
        is AipDoc.Block.Code -> {
            Column(
                Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(10.dp)).background(CodeBg),
            ) {
                b.lang.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it.uppercase(), fontSize = 9.5.sp, color = Ink4,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(start = 12.dp, top = 7.dp),
                    )
                }
                Text(
                    b.code, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 18.sp,
                    color = Ink2,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()).padding(12.dp),
                )
            }
        }
        is AipDoc.Block.Quote -> {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Box(Modifier.width(2.dp).heightIn(min = 18.dp).background(Ink.copy(alpha = 0.22f)))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(b.text, fontSize = 13.sp, color = Ink3, lineHeight = 22.sp)
                    if (b.cite.isNotBlank()) {
                        Text("— ${b.cite}", fontSize = 11.sp, color = Ink4, modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
        }
        is AipDoc.Block.Callout -> {
            val toneColor = when (b.tone.lowercase()) {
                "warn", "warning" -> Warn
                "err", "error", "danger" -> Err
                "ok", "success", "tip" -> Ok
                else -> accent
            }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(9.dp)).background(Paper2),
            ) {
                Box(Modifier.width(3.dp).heightIn(min = 20.dp).background(toneColor))
                Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
                    if (b.title.isNotBlank()) {
                        Text(b.title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    }
                    if (b.text.isNotBlank()) {
                        Text(b.text, fontSize = 12.5.sp, color = Ink2, lineHeight = 20.sp)
                    }
                }
            }
        }
        is AipDoc.Block.Divider -> {
            Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(0.5.dp).background(Line))
        }
        is AipDoc.Block.Image -> {
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                AipImage(b.ref)
                if (b.caption.isNotBlank()) {
                    Text(
                        b.caption, fontSize = 11.sp, color = Ink4,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
        }
        is AipDoc.Block.Chart -> AipChart(b, accent)
        is AipDoc.Block.Steps -> {
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                b.items.forEachIndexed { idx, s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Box(
                            Modifier.size(18.dp).clip(RoundedCornerShape(9.dp))
                                .background(if (idx == 0) accent else Paper2),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${idx + 1}", fontSize = 10.sp, color = if (idx == 0) Color.White else Ink3,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.width(9.dp))
                        Text(s, fontSize = 13.sp, color = Ink2, lineHeight = 21.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        is AipDoc.Block.Timeline -> {
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                b.items.forEachIndexed { idx, it ->
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.width(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(accent))
                            if (idx != b.items.lastIndex) {
                                Box(Modifier.width(1.dp).height(34.dp).background(Ink.copy(alpha = 0.14f)))
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 6.dp, bottom = 8.dp)) {
                            if (it.time.isNotBlank()) {
                                Text(it.time, fontSize = 10.5.sp, color = Ink4, fontFamily = FontFamily.Monospace)
                            }
                            if (it.title.isNotBlank()) {
                                Text(it.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Ink)
                            }
                            if (it.text.isNotBlank()) {
                                Text(it.text, fontSize = 12.5.sp, color = Ink2, lineHeight = 20.sp)
                            }
                        }
                    }
                }
            }
        }
        is AipDoc.Block.Html -> {
            Box(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                VisualHtmlBody(b.html, accent, modifier = Modifier.fillMaxWidth())
            }
        }
        is AipDoc.Block.Fallback -> {
            Text(
                b.text, fontSize = 12.sp, color = Ink3, lineHeight = 20.sp,
                fontFamily = if (b.type == "unknown" || b.text.trimStart().startsWith("{"))
                    FontFamily.Monospace else FontFamily.Default,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
    }
    if (!isLast && b is AipDoc.Block.Fallback) Spacer(Modifier.height(2.dp))
}

/* ══════════════ 图表 ══════════════ */

@Composable
private fun AipChart(b: AipDoc.Block.Chart, accent: Color) {
    val palette = listOf(
        accent, Color(0xFF4F6BFF), Color(0xFF18B89A), Color(0xFFFF9A4C),
        Color(0xFFFF5F6D), Color(0xFF8E7BEF),
    )
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        if (b.title.isNotBlank()) {
            Text(b.title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = Ink)
            Spacer(Modifier.height(6.dp))
        }
        val type = b.chartType.lowercase()
        if (type == "pie" || type == "donut" || type == "ring") {
            val values = b.series.firstOrNull()?.values ?: emptyList()
            val total = values.sum().takeIf { it > 0 } ?: 1.0
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(108.dp)) {
                    var start = -90f
                    values.forEachIndexed { i, v ->
                        val sweep = (v / total * 360.0).toFloat()
                        drawArc(
                            color = palette[i % palette.size],
                            startAngle = start, sweepAngle = sweep - 1.5f,
                            useCenter = false,
                            style = Stroke(width = 18f, cap = androidx.compose.ui.graphics.StrokeCap.Butt),
                            size = Size(size.width - 20f, size.height - 20f),
                            topLeft = Offset(10f, 10f),
                        )
                        start += sweep
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    values.forEachIndexed { i, v ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 1.dp)) {
                            Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(palette[i % palette.size]))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                b.labels.getOrNull(i) ?: "项${i + 1}",
                                fontSize = 11.5.sp, color = Ink2, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (v % 1.0 == 0.0) v.toLong().toString() else v.toString(),
                                fontSize = 11.5.sp, color = Ink3, fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        } else {
            val isLine = type == "line" || type == "area"
            val maxV = (b.series.flatMap { it.values }.maxOrNull() ?: 1.0).takeIf { it > 0 } ?: 1.0
            Canvas(Modifier.fillMaxWidth().height(140.dp)) {
                val n = b.series.maxOfOrNull { it.values.size } ?: 0
                if (n == 0) return@Canvas
                val gap = if (isLine) 0f else size.width / (n * 2f)
                // 基线
                drawLine(Ink.copy(alpha = 0.12f), Offset(0f, size.height), Offset(size.width, size.height), 1f)
                b.series.forEachIndexed { si, s ->
                    val color = palette[si % palette.size]
                    if (isLine) {
                        var prev: Offset? = null
                        s.values.forEachIndexed { i, v ->
                            val x = if (n == 1) size.width / 2 else size.width * i / (n - 1)
                            val y = size.height - (v / maxV * (size.height - 8f)).toFloat() - 4f
                            prev?.let { drawLine(color, it, Offset(x, y), 2.4f) }
                            drawCircle(color, radius = 2.6f, center = Offset(x, y))
                            prev = Offset(x, y)
                        }
                    } else {
                        val slot = size.width / n
                        val w = (slot * 0.52f).coerceAtLeast(3f)
                        s.values.forEachIndexed { i, v ->
                            val h = (v / maxV * (size.height - 10f)).toFloat()
                            val left = slot * i + (slot - w) / 2f + (si - b.series.size / 2f) * (w * 0.18f)
                            drawRect(
                                color = color.copy(alpha = if (b.series.size > 1) 0.85f else 0.9f),
                                topLeft = Offset(left, size.height - h - 2f),
                                size = Size(w, h),
                            )
                        }
                    }
                }
            }
            // X 轴标签
            if (b.labels.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    b.labels.forEach { l ->
                        Text(
                            l, fontSize = 9.5.sp, color = Ink4, maxLines = 1,
                            modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
            if (b.series.size > 1) {
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    b.series.forEachIndexed { i, s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(palette[i % palette.size]))
                            Spacer(Modifier.width(4.dp))
                            Text(s.name, fontSize = 10.5.sp, color = Ink3, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/* ══════════════ 图片 ══════════════ */

@Composable
private fun AipImage(ref: String) {
    if (ref.isBlank()) return
    var bmp by remember(ref) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(ref) { mutableStateOf(false) }
    LaunchedEffect(ref) {
        failed = false
        if (ref.startsWith("http", true)) {
            runCatching {
                bmp = withContext(Dispatchers.IO) {
                    val conn = java.net.URL(ref).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 6000; conn.readTimeout = 12000
                    conn.setRequestProperty("User-Agent", SeltranUa.value)
                    val bytes = conn.inputStream.use { it.readBytes() }
                    conn.disconnect()
                    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    var sample = 1
                    while (opts.outWidth / sample > 1080) sample *= 2
                    android.graphics.BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
            }.onFailure { failed = true }
        } else {
            failed = true
        }
    }
    val b = bmp
    when {
        b != null -> Image(
            b.asImageBitmap(), "文档图片",
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.FillWidth,
        )
        failed -> Text("图片无法加载：${ref.take(60)}", fontSize = 10.5.sp, color = Ink4)
        else -> Box(
            Modifier.fillMaxWidth().height(110.dp).background(Paper2, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("图片加载中…", fontSize = 10.5.sp, color = Ink4) }
    }
}
