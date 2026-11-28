# -*- coding: utf-8 -*-
"""USB 直连段重写：设备 id 解析、USB 权限申请、控制对方设备执行命令。"""
import io

P = "app/src/main/java/com/chengyan/app/ui/screens/AppSettingsScreen.kt"
s = io.open(P, encoding="utf-8").read()

START = "private fun UsbAdbSection(context: android.content.Context) {"
END = "/* ==================== 插件（声明式 APK 插件） ==================== */"
i = s.index(START)
j = s.index(END)

NEW = '''private fun UsbAdbSection(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var devs by remember { mutableStateOf(listOf<String>()) }
    var cmd by remember { mutableStateOf("getprop ro.product.model; dumpsys battery | head -3") }
    var out by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }

    suspend fun scan() {
        devs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.chengyan.app.net.UsbAdbManager.devices(context)
        }
    }
    androidx.compose.runtime.LaunchedEffect(tick) { scan() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "用数据线（OTG）把本机连到**另一台**开了「USB 调试」的设备：手机、平板、电视盒子、车机、模拟器都行。" +
                "同一套 ADB 协议，能力与电脑上的 adb 一样 —— 可以在这台设备上执行 shell、启应用、查电量 / 型号 / 存储。",
            fontSize = 12.sp, color = Ink3, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = { busy = true; scope.launch { scan(); busy = false } }) {
                Text("重新扫描", color = AccentInk)
            }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    devs.forEach { d -> Regex("id=(\\\\d+)").find(d)?.groupValues?.get(1)?.toIntOrNull()?.let {
                        com.chengyan.app.net.UsbAdbManager.requestPermission(context, it)
                    } }
                    busy = false
                    msg = "已为所有 adb 设备发起 USB 授权请求：在系统弹窗点「允许」后，再点设备连接。"
                }
            }) { Text("申请 USB 权限", color = AccentInk) }
        }

        if (devs.isEmpty()) {
            Text(
                "未发现 adb 设备。检查：① 对方设备已打开「开发者选项 › USB 调试」；" +
                    "② 数据线支持数据传输（很多充电线只有电源线）；③ 本机 OTG 已开启；④ 电脑上的 adb server 正占着该设备时会互斥。",
                fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
            )
        }
        devs.forEach { d ->
            val id = Regex("id=(\\\\d+)").find(d)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            SettingsRow(d, "点这里连接这台设备（对方会弹「允许 USB 调试」，点允许）") {
                if (id < 0) { msg = "设备 id 解析失败：$d"; return@SettingsRow }
                busy = true
                scope.launch {
                    msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val r = com.chengyan.app.net.UsbAdbManager.connect(context, id)
                        // 首次没权限时，connect 会发起系统授权，这里顺手再连一次给用户省一步
                        if (r.contains("已弹出系统授权框")) {
                            kotlinx.coroutines.delay(1200)
                            com.chengyan.app.net.UsbAdbManager.connect(context, id)
                        } else r
                    }
                    busy = false
                }
            }
        }

        if (com.chengyan.app.net.UsbAdbManager.connected) {
            Spacer(Modifier.height(10.dp))
            Surface(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = AccentSoft,
                border = androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.35f)),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("● 正在控制：" + com.chengyan.app.net.UsbAdbManager.targetLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text("下面所有命令都在这台被连接的设备上执行，不是本机", fontSize = 11.sp, color = Ink3)
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedField("要在这台设备上执行的命令", cmd) { cmd = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.chengyan.app.net.UsbAdbManager.shell(cmd)
                        }
                        busy = false
                    }
                }) { Text("执行", color = AccentInk) }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.chengyan.app.net.UsbAdbManager.shell("dumpsys battery | grep -E 'level|status'; getprop ro.product.model; getprop ro.build.version.release")
                        }
                        busy = false
                    }
                }) { Text("查电量/型号/系统", color = AccentInk) }
                TextButton(onClick = { com.chengyan.app.net.UsbAdbManager.close(); out = ""; msg = "已断开" }) {
                    Text("断开", color = Ink4)
                }
            }
            if (out.isNotBlank()) {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = Paper3) {
                    Text(out, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 11.sp,
                        color = Ink2, lineHeight = 16.sp,
                        modifier = Modifier.padding(10.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()))
                }
            }
        }

        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = Line2)
        Text(
            "也可以直接对 AI 说：「用数据线连的那台设备打开计算器」「查一下被连接设备的电量」——" +
                "对应工具 adb_shell 的 devices / usb_connect / usb_shell。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}

'''

s = s[:i] + NEW + s[j:]
io.open(P, "w", encoding="utf-8").write(s)
print("UsbAdbSection 已重写")
