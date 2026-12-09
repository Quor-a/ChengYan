package com.seltran.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/** 文档外部打开入口：FileProvider + WPS 优先 + 系统选择器兜底。 */
object SeltranDocOpener {
    private val WPS_PACKAGES = listOf("cn.wps.moffice_eng", "com.kingsoft.wpsoffice")

    fun safeUri(context: Context, file: File): Uri? = runCatching {
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    }.getOrNull()

    fun open(context: Context, file: File): Boolean {
        if (!file.exists()) return false
        val uri = safeUri(context, file) ?: return false
        val mime = guessMime(file.name)
        val pm = context.packageManager
        val wps = WPS_PACKAGES.firstOrNull { runCatching { pm.getPackageInfo(it, 0) }.isSuccess }
        if (wps != null) {
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime); setPackage(wps)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(i) }.onSuccess { return true }
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "打开文档")); true
        }.getOrDefault(false)
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "doc" -> "application/msword"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "md" -> "text/markdown"
            "json" -> "application/json"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }
}
