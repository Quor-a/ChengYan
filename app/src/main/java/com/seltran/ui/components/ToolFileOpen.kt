package com.seltran.ui.components

/*
 * 文件产物「怎么打开」的唯一分派点。
 *
 * 以前这段判断散在三处（产物条、详情弹层、附件查看器），每处各写一遍扩展名
 * if-链，结果三处不一致：有的地方 .html 当文本文档打开（看到的是源码），
 * 有的地方 .pptx 点开报「无法加载」。这里收成一份：
 *
 *   · 图片 → 应用内看图（缩放拖动）
 *   · 视频 → 应用内播放
 *   · 网页 → 应用内网页预览（真渲染，不是看源码）
 *   · 文档/PDF/表格/演示/文本/代码 → 应用内文档查看器（mammoth/SheetJS/pdf.js 真排版）
 *   · 压缩包/未知 → 交给系统外部 App（应用内没有解压/万能查看）
 */

import com.seltran.data.Attachment
import java.io.File

enum class FileRoute {
    /** 应用内：图片查看器。 */
    IMAGE,
    /** 应用内：视频播放器。 */
    VIDEO,
    /** 应用内：网页预览（WebView 渲染，不是源码）。 */
    HTML,
    /** 应用内：文档查看器（docx/xlsx/pdf/md/txt…）。 */
    DOCUMENT,
    /** 外部 App（压缩包、未知格式）。 */
    EXTERNAL,
}

fun routeOf(kind: FileKind): FileRoute = when (kind) {
    FileKind.IMAGE -> FileRoute.IMAGE
    FileKind.VIDEO -> FileRoute.VIDEO
    FileKind.HTML -> FileRoute.HTML
    FileKind.ARCHIVE, FileKind.OTHER -> FileRoute.EXTERNAL
    else -> FileRoute.DOCUMENT
}

/** 按钮上的字：一眼知道点了会发生什么。 */
fun routeLabelOf(kind: FileKind): String = when (kind) {
    FileKind.IMAGE -> "看图"
    FileKind.VIDEO -> "播放"
    FileKind.HTML -> "预览网页"
    FileKind.AUDIO -> "播放"
    FileKind.ARCHIVE, FileKind.OTHER -> "外部打开"
    else -> "打开"
}

/**
 * 把真实文件包成一个 [Attachment]，交给 AttachmentViewer 打开。
 *
 * `type` 是 AttachmentViewer 的分派键：image / video / html / 其余=document。
 * 用真实 `file.length()` 而不是文案里的体积 —— 文件被覆盖过时字节会变，
 * 展示的必须是当下的真值。
 */
fun attachmentOf(file: File, kind: FileKind = fileKindOf(file.name)): Attachment = Attachment(
    type = when (kind) {
        FileKind.IMAGE -> "image"
        FileKind.VIDEO -> "video"
        FileKind.HTML -> "html"
        else -> "document"
    },
    name = file.name,
    mime = com.seltran.ui.screens.SeltranDocOpener.guessMime(file.name).let {
        // html 的 mime 有时猜成 octet-stream，这里兜一层，否则文档查看器会当成未知格式
        if (kind == FileKind.HTML) "text/html" else it
    },
    uri = "file://${file.absolutePath}",
    size = file.length(),
)
