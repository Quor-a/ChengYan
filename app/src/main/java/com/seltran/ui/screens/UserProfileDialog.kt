package com.seltran.ui.screens

/*
 * 用户资料编辑弹层 —— 从设置页或对话里点自己的头像进入。
 * 头像选择复制进应用私有目录（与灵魂卡头像同管线）；保存全局生效。
 */

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.data.UserProfile
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import com.seltran.ui.theme.GlassAlertDialog

@Composable
fun UserProfileDialog(
    initial: UserProfile,
    onSave: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial.name) }
    var nickname by remember { mutableStateOf(initial.nickname) }
    var city by remember { mutableStateOf(initial.city) }
    var occupation by remember { mutableStateOf(initial.occupation) }
    var birthday by remember { mutableStateOf(initial.birthday) }
    var preferences by remember { mutableStateOf(initial.preferences.joinToString("、")) }
    var avatarUri by remember { mutableStateOf(initial.avatarUri) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val path = runCatching {
                    val dir = File(ctx.filesDir, "seltran_avatars").apply { mkdirs() }
                    val dst = File(dir, "user_${System.currentTimeMillis()}.jpg")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        dst.outputStream().use { out -> input.copyTo(out) }
                    }
                    dst.absolutePath
                }.getOrNull()
                if (path != null) avatarUri = path
            }
        }
    }

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("用户资料", fontSize = 17.sp) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Box(
                    Modifier.size(72.dp).background(AccentSoft, CircleShape).clickable { imagePicker.launch("image/*") },
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = remember(avatarUri) {
                        if (avatarUri.isBlank()) null
                        else runCatching { android.graphics.BitmapFactory.decodeFile(avatarUri) }.getOrNull()
                    }
                    if (bmp != null) {
                        Image(bmp.asImageBitmap(), "用户头像",
                            Modifier.size(72.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    } else {
                        Text(name.ifBlank { "你" }.take(1), fontSize = 26.sp, color = Accent)
                    }
                    Text("更换", fontSize = 10.sp, color = Ink2,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(16) },
                    label = { Text("用户名称", fontSize = 13.sp, color = Ink4) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = nickname, onValueChange = { nickname = it.take(16) },
                    label = { Text("希望 AI 怎么称呼你", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = city, onValueChange = { city = it.take(24) },
                    label = { Text("所在城市（选填）", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = occupation, onValueChange = { occupation = it.take(32) },
                    label = { Text("职业 / 身份（选填）", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = birthday, onValueChange = { birthday = it.take(24) },
                    label = { Text("生日 / 纪念日（选填）", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = preferences, onValueChange = { preferences = it.take(200) },
                    label = { Text("偏好习惯（用「、」分隔，选填）", fontSize = 13.sp) }, modifier = Modifier.fillMaxWidth())
                if (initial.facts.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("AI 已记住（${initial.facts.size}）：", fontSize = 11.sp, color = Ink2)
                    initial.facts.takeLast(6).forEach { f -> Text("· $f", fontSize = 10.sp, color = Ink4) }
                }
                Spacer(Modifier.height(4.dp))
                Text("留空就是默认：什么都不填时 AI 不会臆造你的信息；填了名字后 AI 会用它称呼你。",
                    fontSize = 10.sp, color = Ink4)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(UserProfile(
                    name = name.trim(), nickname = nickname.trim(), avatarUri = avatarUri,
                    city = city.trim(), occupation = occupation.trim(), birthday = birthday.trim(),
                    preferences = preferences.split(Regex("[、,，]")).map { it.trim() }.filter { it.isNotBlank() },
                    facts = initial.facts,
                )); onDismiss()
            }) {
                Text("保存", color = Accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = Ink2) }
        },
    )
}
