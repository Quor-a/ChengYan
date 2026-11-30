package com.chengyan.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengyan.app.net.DomainManager
import com.chengyan.app.service.McpHttpServerService
import com.chengyan.app.ui.components.*
import com.chengyan.app.ui.theme.Ink3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 域名与远程访问（完整架构 v1）。
 * 本机 MCP 服务 → 局域网域名/端口 → 公网入口（穿透或反代）。
 * 不替用户凭空申请公网域名；没有凭据就明说缺哪一环。
 */
@Composable
fun DomainSettingsScreen(context: Context, onBack: () -> Unit) {
    var cfg by remember { mutableStateOf(DomainManager.load(context)) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(McpHttpServerService.running) }
    var lastMapping by remember { mutableStateOf<com.chengyan.app.net.NatTraversal.Mapping?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsGroupTitle("服务")
        SettingsCard {
            SettingNavRow(
                "MCP HTTP 服务",
                if (running) "运行中 · ${cfg.mcpUrl()}" else "未运行 · 对外暴露本机工具表",
                value = if (running) "停止" else "启动",
            ) {
                val intent = Intent(context, McpHttpServerService::class.java)
                intent.action = if (running) McpHttpServerService.ACTION_STOP else McpHttpServerService.ACTION_START
                runCatching {
                    if (running) context.stopService(intent) else context.startForegroundService(intent)
                }.onFailure { status = "启动失败：${it.message}" }
                running = !running
                hapticTick(context, strong = true)
            }
            SettingDivider()
            SettingNavRow(
                "允许局域网访问",
                "关闭只绑 127.0.0.1；打开绑 0.0.0.0（同网段设备可连）",
                onClick = {
                    cfg = cfg.copy(allowExternal = !cfg.allowExternal)
                    DomainManager.save(context, cfg)
                    status = "已保存；需要重启 MCP 服务才生效"
                },
            )
        }

        SettingsGroupTitle("域名与端口")
        SettingsCard {
            OutlinedField("本机域名（mDNS 风格）", cfg.localName) { cfg = cfg.copy(localName = it); DomainManager.save(context, cfg) }
            OutlinedField("监听端口（1024~65535）", cfg.port.toString()) { s ->
                val n = s.toIntOrNull()
                if (n != null) { cfg = cfg.copy(port = n); DomainManager.save(context, cfg) }
            }
            OutlinedField("公网域名（穿透/反代分配）", cfg.publicDomain) { cfg = cfg.copy(publicDomain = it); DomainManager.save(context, cfg) }
        }

        SettingsGroupTitle("内网穿透")
        SettingsCard {
            val tunnelLabels = listOf("NONE", "CLOUDFLARE", "NGROK", "REVERSE_PROXY")
            val idx = tunnelLabels.indexOf(cfg.tunnelType).coerceAtLeast(0)
            SettingsSegTabs(listOf("无", "Cloudflare", "ngrok", "反代"), idx) { i ->
                cfg = cfg.copy(tunnelType = tunnelLabels[i]); DomainManager.save(context, cfg)
            }
            SettingDivider()
            OutlinedField("穿透凭据 / Token（选填，仅存本机）", cfg.tunnelToken) {
                cfg = cfg.copy(tunnelToken = it); DomainManager.save(context, cfg)
            }
            SettingDivider()
            SettingsHint("澄言负责监听与协议，公网入口需要你自己的 Cloudflare Tunnel / ngrok / 反向代理域名；填好上面即可在 APK 内用 https 域名访问。")
        }

        SettingsGroupTitle("内网穿透（纯 Kotlin，零二进制）")
        SettingsCard {
            SettingActionRow("自动映射端口", "公网 IPv6 → UPnP → NAT-PMP，成功即给出公网地址") {
                scope.launch {
                    status = "正在探测 IPv6 / 网关…"
                    val m = withContext(Dispatchers.IO) {
                        com.chengyan.app.net.NatTraversal.map(context, cfg.port)
                    }
                    lastMapping = m
                    status = "${m.method}：${m.detail}" + if (m.method == "NONE") "" else "\n公网地址：${m.reachableUrl}"
                }
            }
            SettingDivider()
            SettingActionRow("入站探测", "本机连回公网地址，粗测端口是否可达") {
                val m = lastMapping
                if (m == null || m.method == "NONE") status = "还没有成功映射，先点「自动映射端口」"
                else scope.launch {
                    status = withContext(Dispatchers.IO) {
                        com.chengyan.app.net.NatTraversal.inboundProbe(m.publicAddress, m.externalPort)
                    }
                }
            }
            SettingDivider()
            SettingActionRow("撤销映射", "删除刚才创建的 UPnP / NAT-PMP 映射") {
                scope.launch {
                    status = withContext(Dispatchers.IO) {
                        com.chengyan.app.net.NatTraversal.unmap(context, cfg.port)
                    }
                    lastMapping = null
                }
            }
            SettingDivider()
            SettingsHint("不打包 cloudflared/ngrok。运营商级 NAT（CGNAT）下纯本机映射做不到，只能配外部公网中继；这里会如实回报，不会假装成功。")
        }

        SettingsGroupTitle("检测与自测")
        SettingsCard {
            SettingActionRow("本机 MCP 握手自测", "验证 initialize 能否成功") {
                scope.launch {
                    status = "自测中…"
                    status = withContext(Dispatchers.IO) { DomainManager.selfTest(cfg.port) }
                }
            }
            SettingDivider()
            SettingActionRow("公网出口 IP", "只显示当前网络出口，不等于端口已映射") {
                scope.launch {
                    status = "检测中…"
                    status = withContext(Dispatchers.IO) {
                        DomainManager.publicIp().ifBlank { "获取失败（检查网络）" }.let { "公网出口 IP：$it" }
                    }
                }
            }
            SettingDivider()
            SettingActionRow("域名解析检测", "DoH 查询 A 记录，验证域名是否指到正确出口") {
                scope.launch {
                    status = "解析中…"
                    val records = withContext(Dispatchers.IO) { DomainManager.resolve(cfg.publicDomain) }
                    status = if (records.isEmpty()) "没有 A 记录（域名未配置或未生效）" else "A 记录：${records.joinToString("、")}"
                }
            }
            SettingDivider()
            SettingActionRow("复制架构摘要", "本机地址 / 监听 / 公网 / 穿透状态") {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("chengyan-domain", DomainManager.describe(cfg)))
                status = "已复制"
            }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(status, fontSize = 12.sp, color = Ink3)
        }
        Spacer(Modifier.height(24.dp))
    }
}
