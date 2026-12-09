@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

/*
 * 对话设置页（Seltran自有功能，视觉沿用 上游 SeltranSettingsComponents 的编辑排版风组件）：
 * 用户资料 / 思考强度 / 测试连接 / 备份与恢复。（系统提示词已删：人格统一走灵魂注入）
 * 与「模型配置」（上游 移植）分离，避免混排。
 */

import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.ModelConfig
import com.seltran.net.OpenAiClient
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatPrefsScreen(
    config: ModelConfig,
    vm: com.seltran.ui.ChatViewModel,
    onSave: (ModelConfig) -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    vm.restoreBackup(it.readBytes().toString(Charsets.UTF_8))
                }
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("外观与对话", fontWeight = FontWeight.SemiBold, fontSize = 19.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Ink2) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp)
        ) {
            // ====== 01 对话 ======
            // 系统提示词已删除（用户裁定：多余——人格统一走「灵魂注入」）
            ChapterLabel("01", "对话")
            var showUserProfile by remember { mutableStateOf(false) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable { showUserProfile = true }.padding(12.dp)
            ) {
                val upBmp = remember(vm.userProfile.avatarUri) {
                    if (vm.userProfile.avatarUri.isBlank()) null
                    else runCatching { android.graphics.BitmapFactory.decodeFile(vm.userProfile.avatarUri) }.getOrNull()
                }
                Box(Modifier.size(34.dp).background(AccentSoft, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (upBmp != null) {
                        androidx.compose.foundation.Image(upBmp.asImageBitmap(), "用户头像",
                            Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    } else Text(vm.userProfile.name.ifBlank { "你" }.take(1), fontSize = 14.sp, color = AccentInk)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("用户资料", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
                    Text(vm.userProfile.name.ifBlank { "设置你的名字和头像，对话中全局显示" },
                        fontSize = 11.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Filled.ChevronRight, null, Modifier.size(16.dp), tint = Ink4)
            }
            Spacer(Modifier.height(12.dp))
            if (showUserProfile) {
                com.seltran.ui.screens.UserProfileDialog(
                    initial = vm.userProfile,
                    onSave = { vm.updateUserProfile(it) },
                    onDismiss = { showUserProfile = false },
                )
            }
            // 思考强度已移到对话输入框（本轮行为，随发随改，不埋在设置里）
            Spacer(Modifier.height(8.dp))

            // 保存（陶土色块）
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Accent)
                    .clickable {
                        onSave(config)
                        onBack()
                    }
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("保存配置", fontSize = 15.sp, color = OnAccent, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(22.dp))

            // ====== 02 测试连接 ======
            ChapterLabel("02", "测试连接")
            // 旧版这里是一个 0.4dp 描边的大按钮孤零零杵着（截图点名）：现在做成设置行形态，
            // 左侧标题、右侧「测试」标签，点整行即测；结果就地贴在下面。
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Paper2,
                modifier = Modifier.fillMaxWidth().then(
                    Modifier.pressable({
                        if (testing) return@pressable
                        if (config.url.isBlank() || config.model.isBlank()) {
                            testResult = false to "请先在模型配置中完成接入点设置"
                            return@pressable
                        }
                        testing = true; testResult = null
                        scope.launch {
                            val client = OpenAiClient()
                            testResult = client.test(config)
                                .fold({ true to "✓ $it" }, { false to "✗ ${it.message ?: "连接失败"}" })
                            testing = false
                        }
                    }, scale = 0.988f)
                ),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("测试当前接入点", fontSize = 15.sp, color = Ink, modifier = Modifier.weight(1f))
                    Text(
                        if (testing) "测试中" else "测试",
                        fontSize = 12.sp,
                        color = if (testing) Ink4 else AccentInk,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .background(if (testing) Paper3 else AccentSoft, RoundedCornerShape(7.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            testResult?.let { (ok, msg) ->
                Spacer(Modifier.height(8.dp))
                InfoBox(msg, tone = if (ok) Ok else Err)
            }
            Spacer(Modifier.height(18.dp))

            // ====== 03 备份与恢复 ======
            ChapterLabel("03", "备份与恢复")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        val json = vm.backupAll()
                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(android.content.Intent.EXTRA_TEXT, json)
                            putExtra(android.content.Intent.EXTRA_SUBJECT, "Seltran 备份")
                        }
                        context.startActivity(android.content.Intent.createChooser(intent, "导出备份"))
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2)
                ) { Text("导出全部对话") }
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(0.4.dp, Line2),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink2)
                ) { Text("从文件恢复") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/* ---------- 分组标题：与设置其余页面同一套，无衬线、无序号、无装饰线 ---------- */

@Composable
private fun ChapterLabel(num: String, title: String, sub: String = "") {
    SettingsGroupTitle(if (sub.isBlank()) title else "$title · $sub")
}

@Composable
private fun InfoBox(text: String, tone: Color = AccentInk) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(AccentSoft).padding(12.dp),
    ) {
        Text(text, fontSize = 13.sp, color = tone, lineHeight = 18.sp)
    }
}
