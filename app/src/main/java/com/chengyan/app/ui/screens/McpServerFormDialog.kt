package com.chengyan.app.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.net.McpManager
import com.chengyan.app.ui.theme.Accent
import com.chengyan.app.ui.theme.Ink2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import com.chengyan.app.ui.theme.GlassAlertDialog

/** 添加 / 编辑 MCP 服务器共用表单。initial=null 为新增，否则预填现有配置。 */
@Composable
fun McpServerFormDialog(
    context: Context,
    initial: McpManager.Connector?,
    onSave: (name: String, url: String, headerName: String, headerValue: String, avatarPath: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var url by remember { mutableStateOf(initial?.url ?: "") }
    var apiKey by remember { mutableStateOf("") }
    var hName by remember { mutableStateOf(initial?.headerName ?: "") }
    var hValue by remember { mutableStateOf(initial?.headerValue ?: "") }
    var avatarPath by remember { mutableStateOf(initial?.avatarPath ?: "") }
    val scope = rememberCoroutineScope()

    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            val path = runCatching {
                val dir = File(context.filesDir, "mcp_avatars").apply { mkdirs() }
                val dst = File(dir, "mcp_${System.currentTimeMillis()}.png")
                context.contentResolver.openInputStream(uri)?.use { input -> dst.outputStream().use { input.copyTo(it) } }
                dst.absolutePath
            }.getOrNull()
            if (path != null) avatarPath = path
        }
    }

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加 MCP 服务器" else "编辑 MCP 服务器", fontSize = 16.sp) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("头像（选填）", fontSize = 12.sp, color = Ink2, modifier = Modifier.weight(1f))
                    TextButton(onClick = { pickAvatar.launch("image/*") }) { Text(if (avatarPath.isBlank()) "选择图片" else "更换", fontSize = 12.sp, color = Accent) }
                    if (avatarPath.isNotBlank()) TextButton(onClick = { avatarPath = "" }) { Text("清除", fontSize = 12.sp, color = Ink2) }
                }
                McpField("名称", name) { name = it }
                McpField("URL（如 https://…/mcp）", url) { url = it }
                McpField(
                    if (initial == null) "API Key（可选，自动作 Bearer）" else "新 API Key（留空则沿用现有鉴权头）",
                    apiKey,
                ) { apiKey = it }
                McpField("自定义鉴权头名（可选，优先于 API Key）", hName) { hName = it }
                McpField("自定义鉴权头值（可选）", hValue) { hValue = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank() || url.isBlank()) return@TextButton
                var hn = hName.trim(); var hv = hValue.trim()
                if (apiKey.isNotBlank()) {
                    if (hn.isBlank()) hn = "Authorization"
                    if (hv.isBlank()) hv = "Bearer ${apiKey.trim()}"
                }
                onSave(name.trim(), url.trim(), hn, hv, avatarPath)
            }) { Text("保存", color = Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Ink2) } },
    )
}
