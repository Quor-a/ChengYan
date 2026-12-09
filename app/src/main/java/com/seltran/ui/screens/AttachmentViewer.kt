@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

/*
 * 附件应用内浏览器（2026-12-07 用户裁定）：
 *  - 不再走「手机打开 / 应用内打开」二选一 —— 点附件一律在应用内看；
 *  - 图片：大图浏览 + 保存到相册；
 *  - 视频：应用内 VideoView 播放 + 保存到相册；
 *  - 文档：PDF 用 Android 原生 PdfRenderer 逐页真实排版；MD/TXT 用 MarkdownText 排版；
 *    其它格式显示 Attachment 里提取的文本；所有文档都能保存到 Download。
 * 视觉为 Seltran 原创暖纸×墨×陶土橙。
 */

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.seltran.data.Attachment
import com.seltran.ui.components.MarkdownText
import com.seltran.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 应用内附件浏览器入口。 */
@Composable
fun AttachmentViewer(a: Attachment, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onDismiss)
    com.seltran.ui.theme.DialogWindowTheme()
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = Paper) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(a.name, fontSize = 15.sp, maxLines = 1) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2)
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            scope.launch(Dispatchers.IO) { saveAttachment(ctx, a) }
                        }) {
                            Icon(Icons.Rounded.Download, "保存", tint = Ink2)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Paper),
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (a.type) {
                        "image" -> ImageViewerView(a)
                        "video" -> VideoViewerView(a)
                        "html" -> HtmlPageView(a)
                        else -> DocumentViewerView(a)
                    }
                }
            }
        }
    }
}

/* ---------------- 图片：缩放 + 拖动 ---------------- */
@Composable
private fun ImageViewerView(a: Attachment) {
    val bmp: Bitmap? = remember(a.uri, a.base64) {
        a.uri?.let {
            runCatching { android.graphics.BitmapFactory.decodeStream(File(it.removePrefix("file://")).inputStream()) }.getOrNull()
        } ?: a.base64?.let { com.seltran.data.AttachmentStore.decodeBase64Bitmap(it) }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF111214))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(0.5f, 6f)
                    offsetX += pan.x
                    offsetY += pan.y
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = a.name,
                modifier = Modifier.fillMaxWidth().graphicsLayer(
                    scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY,
                ),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text("图片无法加载", color = Color.White)
        }
    }
}

/* ---------------- 视频：应用内播放 ---------------- */
@Composable
private fun VideoViewerView(a: Attachment) {
    val uri = a.uri ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("视频文件已丢失") }
        return
    }
    AndroidView(
        factory = { c ->
            VideoView(c).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setVideoURI(Uri.parse(uri))
                setOnErrorListener { _, _, _ -> true }
                setOnPreparedListener { mp ->
                    mp.isLooping = false
                    start()
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/* ---------------- 网页：真渲染，不是看源码 ---------------- */

/**
 * HTML 产物预览。
 *
 * 为什么不直接用内置浏览器打开 file:// —— `ChromiumEngine` 里
 * `allowFileAccess = false`（安全默认），file:// 会被拒。这里改成把文件内容读成
 * 字符串后 `loadDataWithBaseURL` 注入渲染：不放开全局文件访问，也能看到真实排版，
 * 且页面拿到一个假的 https 源，CDN 上的 css/js 仍然加载得动。
 *
 * AI 生成的单文件 HTML（自带内联样式）就是为这条路写的；引用了同目录图片的
 * 多文件站点会缺图，那种情况本来该走「外部打开」。
 */
@Composable
private fun HtmlPageView(a: Attachment) {
    val path = a.uri?.removePrefix("file://")
    // 读盘 + 解码都是 IO：放到 IO 线程，别在主线程上卡住第一帧
    var html by remember(path) { mutableStateOf<String?>(null) }
    var err by remember(path) { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path ?: throw IllegalStateException("没有文件路径"))
                if (!f.exists()) throw IllegalStateException("文件不存在")
                // 4MB 上限：再大就不是「预览」而是打开一个站点了，交给外部浏览器
                if (f.length() > 4L * 1024 * 1024) throw IllegalStateException("文件超过 4MB，请外部打开")
                f.readText()
            }.onSuccess { html = it }
                .onFailure { err = it.message ?: it.javaClass.simpleName }
        }
    }
    val content = html
    when {
        err != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("无法预览：$err", color = Ink3, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text("可以点右上角「保存」后用浏览器打开", color = Ink4, fontSize = 11.sp)
            }
        }
        content == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = AccentInk, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        }
        else -> AndroidView(
            factory = { c ->
                android.webkit.WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.javaScriptEnabled = false          // 预览只读：不跑脚本
                    settings.loadsImagesAutomatically = true
                    settings.blockNetworkImage = false
                    webViewClient = android.webkit.WebViewClient()
                    loadDataWithBaseURL("https://seltran.local/", content, "text/html", "utf-8", null)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/* ---------------- 文档：PDF 真排版 / Markdown 排版 / 文本 ---------------- */
@Composable
private fun DocumentViewerView(a: Attachment) {
    val ctx = LocalContext.current
    // 🔴 真正的文档能力：本地文件（docx/xlsx/pptx/pdf/md/txt…）走 SeltranDocumentViewer，
    //    内置 mammoth/SheetJS/pdf.js 渲染**真实排版**，不是纯文本抽取。
    val realFile = a.uri?.removePrefix("file://")?.let { java.io.File(it) }
    if (realFile != null && realFile.exists() &&
        isSupported(realFile.name)
    ) {
        SeltranDocumentViewer(
            file = realFile,
            onClose = {},      // 外层 AttachmentViewer 的返回键已处理，这里不再叠一层关闭
            onExternal = {
                SeltranDocOpener.open(ctx, realFile)
            },
            readOnly = true,
        )
        return
    }
    val isPdf = a.mime.equals("application/pdf", true) || a.name.endsWith(".pdf", true)
    if (isPdf && a.uri != null) {
        PdfViewerView(a.uri!!)
        return
    }
    // MD / 纯文本：用 MarkdownText 渲染真实排版（标题/列表/代码块/表格）
    val isMarkdown = a.name.endsWith(".md", true) || a.name.endsWith(".markdown", true) ||
        a.mime.contains("markdown")
    val body = a.text.orEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (body.isBlank()) {
            Text("这个文件没有可显示的文本内容。\n点右上角下载保存。", fontSize = 13.sp, color = Ink3)
            return@Column
        }
        // text 里可能带【文档：…】头和 ``` 代码围栏，MarkdownText 会原样显示；这里按原样渲染即可。
        if (isMarkdown) {
            MarkdownText(body)
        } else {
            Text(body, fontSize = 13.sp, color = Ink, lineHeight = 20.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

/** PDF 用 Android 原生 PdfRenderer 逐页渲染成位图（真排版，不是文本抽取）。 */
@Composable
private fun PdfViewerView(uriStr: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uriStr) {
        pages = withContext(Dispatchers.IO) {
            runCatching {
                val path = uriStr.removePrefix("file://")
                val fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                val out = mutableListOf<Bitmap>()
                for (i in 0 until renderer.pageCount) {
                    val page = renderer.openPage(i)
                    val bmp = Bitmap.createBitmap(
                        (page.width * 1.5f).toInt().coerceAtLeast(1),
                        (page.height * 1.5f).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888,
                    )
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out += bmp
                    page.close()
                }
                renderer.close()
                fd.close()
                out
            }.getOrElse {
                err = "PDF 渲染失败：${it.message?.take(60)}"
                emptyList()
            }
        }
    }
    if (err != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(err!!, fontSize = 13.sp, color = Err)
        }
        return
    }
    if (pages.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Accent)
        }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        pages.forEach { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PDF 页",
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
            )
        }
    }
}

/* ---------------- 保存：图片/视频→相册，文档→Download ---------------- */
private suspend fun saveAttachment(ctx: android.content.Context, a: Attachment) {
    val src: File = a.uri?.removePrefix("file://")?.let { File(it) } ?: run {
        // 只有 base64 的图片：先落地成临时文件
        val b64 = a.base64 ?: return
        val bmp = com.seltran.data.AttachmentStore.decodeBase64Bitmap(b64)
        val tmp = File(ctx.cacheDir, "save_${System.currentTimeMillis()}.jpg")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        tmp
    }
    if (!src.exists()) return
    val mime = a.mime.ifBlank { "application/octet-stream" }
    val isMedia = mime.startsWith("image/") || mime.startsWith("video/")
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, a.name.ifBlank { "attachment_${System.currentTimeMillis()}" })
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (isMedia) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH,
                    if (mime.startsWith("video/")) android.os.Environment.DIRECTORY_MOVIES
                    else android.os.Environment.DIRECTORY_PICTURES)
            }
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
    }
    val collection = when {
        mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
    }
    val dest = ctx.contentResolver.insert(collection, values) ?: return
    ctx.contentResolver.openOutputStream(dest)?.use { out ->
        src.inputStream().use { it.copyTo(out) }
    }
    withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(ctx, "已保存到${if (isMedia) "相册" else " Download"}", android.widget.Toast.LENGTH_SHORT).show()
    }
}
