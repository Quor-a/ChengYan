package com.chengyan.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.net.DomainManager
import com.chengyan.app.net.NatTraversal
import com.chengyan.app.service.McpHttpServerService
import com.chengyan.app.ui.components.*
import com.chengyan.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 域名与远程访问：完整但克制的一页。
 * 拓扑一眼看懂：本机 MCP → 端口 → 公网入口（IPv6 / 端口映射 / 反代域名）。
 */
@Composable
fun DomainSettingsScreen(context: Context, onBack: () -> Unit) {
    var cfg by remember { mutableStateOf(DomainManager.load(context)) }
    var running by remember { mutableStateOf(McpHttpServerService.running) }
    var status by remember { mutableStateOf("") }
    var mapping by remember { mutableStateOf<NatTraversal.Mapping?>(null) }
    val scope = rememberCoroutineScope()

    fun save(next: DomainManager.Config) {
        cfg = next
        DomainManager.save(context, next)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsGroupTitle("服务状态")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Box(Modifier.size(9.dp).background(if (running) Ok else Ink4, androidx.compose.foundation.shape.CircleShape))
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (running) "MCP 服务运行中" else "MCP 服务未启动",
                        fontSize = 15.sp, color = Ink, fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (running) cfg.mcpUrl() else "把本机工具表暴露给外部程序调用",
                        fontSize = 11.sp, color = Ink3, maxLines = 1,
                    )
                }
                SettingsPrimaryButton(if (running) "停止" else "启动", Modifier.width(72.dp)) {
                    val intent = Intent(context, McpHttpServerService::class.java)
                    intent.action = if (running) McpHttpServerService.ACTION_STOP else McpHttpServerService.ACTION_START
                    runCatching {
                        if (running) context.stopService(intent) else context.startForegroundService(intent)
                    }.onFailure { status = "失败：${it.message}" }
                    running = !running
                    hapticTick(context, strong = true)
                }
            }
        }

        SettingsGroupTitle("连接参数")
        SettingsCard {
            OutlinedField("本机域名", cfg.localName) { save(cfg.copy(localName = it)) }
            OutlinedField("端口（1024~65535）", cfg.port.toString()) { s ->
                s.toIntOrNull()?.let { save(cfg.copy(port = it)) }
            }
            SettingDivider()
            SettingSwitchRow(
                "允许局域网访问", "关=仅本机；开=同网段设备可连",
                checked = cfg.allowExternal,
                onCheckedChange = { save(cfg.copy(allowExternal = it)); status = "重启服务后生效" },
            )
        }

        SettingsGroupTitle("公网入口")
        SettingsCard {
            val tunnelTypes = listOf("NONE", "IPV6", "TUNNEL", "REVERSE_PROXY")
            SettingsSegTabs(
                listOf("无", "IPv6", "隧道", "反代"),
                tunnelTypes.indexOf(cfg.tunnelType).coerceAtLeast(0),
            ) { i -> save(cfg.copy(tunnelType = tunnelTypes[i])) }
            SettingDivider()
            OutlinedField("公网域名（可选）", cfg.publicDomain) { save(cfg.copy(publicDomain = it)) }
            OutlinedField("隧道凭据（仅存本机）", cfg.tunnelToken) { save(cfg.copy(tunnelToken = it)) }
            SettingDivider()
            SettingsHint("公网入口由你自己的隧道/反代提供；澄言只暴露本机 MCP 端点，不伪造公网域名。")
        }

        SettingsGroupTitle("穿透与检测")
        SettingsCard {
            SettingActionRow("自动映射端口", "IPv6 → UPnP → NAT-PMP") {
                scope.launch {
                    status = "探测中…"
                    val m = withContext(Dispatchers.IO) { NatTraversal.map(context, cfg.port) }
                    mapping = m
                    status = "${m.method}：${m.detail}" + if (m.method == "NONE") "" else "\n${m.reachableUrl}"
                }
            }
            SettingDivider()
            SettingActionRow("本机握手自测", "验证 initialize") {
                scope.launch { status = withContext(Dispatchers.IO) { DomainManager.selfTest(cfg.port) } }
            }
            SettingDivider()
            SettingActionRow("查公网出口 IP", "仅显示出口，不等于端口已开放") {
                scope.launch {
                    status = withContext(Dispatchers.IO) {
                        DomainManager.publicIp().ifBlank { "获取失败" }.let { "公网出口 IP：$it" }
                    }
                }
            }
            SettingDivider()
            SettingActionRow("域名解析检测", "DoH 查 A 记录") {
                scope.launch {
                    val r = withContext(Dispatchers.IO) { DomainManager.resolve(cfg.publicDomain) }
                    status = if (r.isEmpty()) "无 A 记录" else "A 记录：${r.joinToString("、")}"
                }
            }
            if (mapping != null && mapping!!.method != "NONE") {
                SettingDivider()
                SettingActionRow("入站探测 / 撤销映射", "连回公网地址粗测；再点一次撤销") {
                    scope.launch {
                        val m = mapping!!
                        status = withContext(Dispatchers.IO) { NatTraversal.inboundProbe(m.publicAddress, m.externalPort) }
                        status += "\n" + withContext(Dispatchers.IO) { NatTraversal.unmap(context, cfg.port) }
                        mapping = null
                    }
                }
            }
        }

        SettingsGroupTitle("架构摘要")
        SettingsCard {
            SettingNavRow("复制摘要", "本机地址 / 监听 / 公网 / 穿透状态", onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("chengyan-domain", DomainManager.describe(cfg)))
                status = "已复制"
            })
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(status, fontSize = 12.sp, color = Ink3, lineHeight = 17.sp)
        }
        Spacer(Modifier.height(24.dp))
    }
}
