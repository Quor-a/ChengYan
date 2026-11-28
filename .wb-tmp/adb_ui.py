# -*- coding: utf-8 -*-
"""把设置页「ADB 调试 · 无线」重写为完整流程：
mDNS 自动发现端口 → 配对 → 自动连接 → 权限固化（关网仍可用）→ 远程设备控制。
"""
import io

P = "app/src/main/java/com/chengyan/app/ui/screens/AppSettingsScreen.kt"
s = io.open(P, encoding="utf-8").read()

START = "@Composable\nprivate fun WirelessAdbSection(context: android.content.Context) {"
END = "/* ==================== 后台虚拟屏（Shizuku / ADB 双通道） ==================== */"
i = s.index(START)
j = s.index(END)
print("替换区间字符:", i, "->", j)

NEW = '''@Composable
private fun WirelessAdbSection(context: android.content.Context) {
    var tick by remember { mutableStateOf(0) }
    val st = remember(tick) { com.chengyan.app.net.AdbManager.state(context) }
    val scope = rememberCoroutineScope()
    var pairHost by remember { mutableStateOf(st.host ?: "") }
    var pairPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var connHost by remember { mutableStateOf(st.host ?: "") }
    var connPort by remember { mutableStateOf(st.port.takeIf { it > 0 }?.toString() ?: "") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 常驻特权（starter）状态：真正的「关网也有权限」就是它
    var bootAlive by remember { mutableStateOf(false) }
    var bootDesc by remember { mutableStateOf("检测中…") }
    // 远程设备（控制别人）
    var remoteHost by remember { mutableStateOf("") }
    var remotePort by remember { mutableStateOf("") }
    var remoteCmd by remember { mutableStateOf("getprop ro.product.model") }
    var remoteMsg by remember { mutableStateOf("") }

    suspend fun refreshBoot() {
        bootAlive = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.chengyan.app.net.AdbBootstrap.alive() }.getOrDefault(false)
        }
        bootDesc = com.chengyan.app.net.AdbBootstrap.describe(context)
    }
    androidx.compose.runtime.LaunchedEffect(tick) { refreshBoot() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ── ① 常驻特权状态（本页最重要的一块：它决定「关网后还有没有权限」）──
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = if (bootAlive) AccentSoft else Paper2,
            border = androidx.compose.foundation.BorderStroke(1.dp, if (bootAlive) Accent.copy(alpha = 0.4f) else Line2),
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (bootAlive) "●" else "○", fontSize = 12.sp, color = if (bootAlive) Ok else Ink4)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (bootAlive) "常驻特权已生效" else "常驻特权未启动",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(bootDesc, fontSize = 11.sp, color = Ink3, lineHeight = 16.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.chengyan.app.net.AdbBootstrap.ensureStarted(context, force = true)
                                }.ifBlank { "已固化：之后关 Wi-Fi / 关无线调试 / 拔线都还有权限，直到手机重启。" }
                                busy = false; tick++
                            }
                        },
                    ) { Text("固化权限", color = AccentInk) }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.chengyan.app.net.AdbBootstrap.exec("id -u; getprop ro.build.version.release")
                            }.let { com.chengyan.app.net.AdbBootstrap.stripExit(it).let { o -> "root? 实际 uid=" + o.lines().joinToString(" / ") } }
                            busy = false; tick++
                        }
                    }) { Text("测试命令", color = AccentInk) }
                    TextButton(enabled = !busy && bootAlive, onClick = {
                        com.chengyan.app.net.AdbBootstrap.clear(context); tick++
                    }) { Text("断开常驻", color = Ink4) }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "「常驻特权」是本 App 的 starter：借一次 adb shell，拉起一个 uid 2000 的常驻进程，" +
                "之后所有特权命令走回环 socket —— 断开 Wi-Fi、关掉无线调试、拔掉数据线都**不影响**，只有手机重启才需要重新固化一次。" +
                "（这也是 Shizuku 的做法。）",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )

        Spacer(Modifier.height(14.dp))
        // ── ② 一键：扫描 + 连接（免手抄端口）──
        Text("步骤一：配对（一次性，需要 6 位码）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(
            "手机开发者选项 → 无线调试 → 点「使用配对码配对设备」，那个页面会显示 IP、端口和 6 位码。" +
                "先点「自动扫描」把地址端口填好，你只需要敲 6 位码。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val (pairing, connect) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.chengyan.app.net.AdbDiscovery.scan(context)
                    }
                    val p = pairing.firstOrNull()
                    if (p != null) { pairHost = p.host; pairPort = p.port.toString() }
                    val c = connect.firstOrNull()
                    if (c != null) { connHost = c.host; connPort = c.port.toString() }
                    msg = if (p != null || c != null)
                        "已发现：" + (p?.let { "配对 ${it}" } ?: "无配对端口（配对页要开着）") +
                            "；" + (c?.let { "连接 ${it}" } ?: "无连接端口")
                    else "没扫到端口：确认「无线调试」页打开着、且手机 Wi-Fi 已连接（mDNS 需要）"
                    busy = false
                }
            }) { Text("自动扫描端口", color = AccentInk) }
        }
        OutlinedField("配对地址（如 192.168.1.5）", pairHost) { pairHost = it }
        OutlinedField("配对端口", pairPort) { pairPort = it }
        OutlinedField("6 位配对码", code) { code = it }
        TextButton(
            enabled = !busy && pairHost.isNotBlank() && pairPort.isNotBlank() && code.length == 6,
            onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.pair(context, pairHost.trim(), pairPort.trim().toIntOrNull() ?: 0, code.trim())
                    busy = false; tick++
                }
            },
        ) { Text(if (busy) "处理中…" else "配对（成功后自动连接 + 自动固化）", color = AccentInk) }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(10.dp))
        Text("步骤二：连接（端口每次开关无线调试都会变，点下面一键）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.autoConnect(context, connHost.ifBlank { null })
                    busy = false; tick++
                }
            }) { Text("扫描并连接", color = AccentInk) }
            TextButton(enabled = !busy && connHost.isNotBlank() && connPort.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    msg = com.chengyan.app.net.AdbManager.connect(context, connHost.trim(), connPort.trim().toIntOrNull() ?: 0)
                    busy = false; tick++
                }
            }) { Text("用手填地址连接", color = AccentInk) }
        }
        OutlinedField("连接地址（可留空，自动填）", connHost) { connHost = it }
        OutlinedField("连接端口（可留空，自动扫描）", connPort) { connPort = it }
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                msg = com.chengyan.app.net.PrivilegedShell.exec("echo ok uid=$(id -u) rel=$(getprop ro.build.version.release)")
                busy = false
            }
        }) { Text("测试特权命令", color = AccentInk) }

        if (st.paired) Text(
            "已配对 · 公钥指纹 ${com.chengyan.app.net.adb.AdbKeys.fingerprint(context)}",
            fontSize = 11.sp, color = Ok, modifier = Modifier.padding(top = 8.dp),
        )
        if (msg.isNotBlank()) Text(msg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))

        // ── ③ 控制局域网里的另一台设备（无线）──
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = Line2)
        Spacer(Modifier.height(12.dp))
        Text("控制另一台设备（同一局域网）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(
            "对方设备也要开「无线调试」。先在那台设备上点「使用配对码配对设备」，把它的 IP / 配对端口 / 6 位码填这里配对；" +
                "之后填它的连接端口点连接，就能在它上面执行 shell、启应用、查电量和型号。",
            fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
        )
        OutlinedField("对方 IP", remoteHost) { remoteHost = it }
        OutlinedField("对方连接端口", remotePort) { remotePort = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = !busy && remoteHost.isNotBlank() && remotePort.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    remoteMsg = com.chengyan.app.net.AdbRemote.connect(context, remoteHost.trim(), remotePort.trim().toIntOrNull() ?: 0)
                    busy = false
                }
            }) { Text("连接对方", color = AccentInk) }
            TextButton(enabled = !busy && remoteHost.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    remoteMsg = com.chengyan.app.net.AdbRemote.shell(remoteCmd)
                    busy = false
                }
            }) { Text("在对方执行", color = AccentInk) }
            TextButton(enabled = !busy, onClick = {
                com.chengyan.app.net.AdbRemote.disconnect()
                remoteMsg = "已断开全部远程设备"
            }) { Text("断开", color = Ink4) }
        }
        OutlinedField("要在对方执行的命令", remoteCmd) { remoteCmd = it }
        val remotes = remember(remoteMsg, tick) { com.chengyan.app.net.AdbRemote.connectedTargets() }
        if (remotes.isNotEmpty()) Text("已连远程：" + remotes.joinToString(), fontSize = 11.sp, color = Ok)
        if (remoteMsg.isNotBlank()) Text(remoteMsg, fontSize = 12.sp, color = Ink2, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))

        Spacer(Modifier.height(24.dp))
    }
}

'''

s = s[:i] + NEW + s[j:]
io.open(P, "w", encoding="utf-8").write(s)
print("WirelessAdbSection 已重写")
