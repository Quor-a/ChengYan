package com.chengyan.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
 * 域名与远程连接（v1.9.48 重写）。
 *
 * 上一版用户实测的三个问题：
 *  1. DNS 解析只打 Cloudflare DoH —— 国内经常整段超时，UI 只能显示「无任何记录」，
 *     看起来就是「解析根本不完整」；
 *  2. 只能查不能改 —— 用户要的是「把域名指到本机」，必须能增删改记录；
 *  3. 解析结果是一坨纯文本，看不出「域名到底指没指向我这台机器」。
 *
 * 现在：多 DoH 源兜底（国内优先）+ 分类型结果卡 + 与本机公网 IP 比对
 *      + Cloudflare / DNSPod 记录增删改。
 */
@Composable
fun DomainSettingsScreen(context: Context, onBack: () -> Unit) {
    var cfg by remember { mutableStateOf(DomainManager.load(context)) }
    var running by remember { mutableStateOf(McpHttpServerService.running) }
    var status by remember { mutableStateOf("") }
    var mapping by remember { mutableStateOf<NatTraversal.Mapping?>(null) }
    val scope = rememberCoroutineScope()

    // ── 检测动作的就地结果（v1.9.50）────────────────────────────────
    // 旧实现把所有检测结果都写进同一个 `status`，最后统一显示在页面最底部一行小字里：
    // 点完「自动映射端口」，结果跑到几百像素之外，用户以为按钮没反应。
    // 现在每个动作自带结果区（key = 动作标识），谁跑完谁就地出结果。
    val results = remember { mutableStateMapOf<String, String>() }
    val busyKeys = remember { mutableStateMapOf<String, Boolean>() }
    fun runAction(key: String, block: () -> String) {
        if (busyKeys[key] == true) return
        busyKeys[key] = true
        results.remove(key)
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(block).getOrElse { "执行失败：${it.message}" } }
            results[key] = r
            busyKeys[key] = false
            hapticTick(context)
        }
    }

    // ── DNS 解析状态 ──
    var probeDomain by remember { mutableStateOf(cfg.publicDomain.ifBlank { cfg.localName }) }
    var resolving by remember { mutableStateOf(false) }
    var resolveResult by remember { mutableStateOf<DomainManager.ResolveResult?>(null) }
    var localIp by remember { mutableStateOf("") }

    // ── DNS 记录管理状态 ──
    var records by remember { mutableStateOf<List<DomainManager.ManagedRecord>>(emptyList()) }
    var recBusy by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var fType by remember { mutableStateOf("A") }
    var fName by remember { mutableStateOf(cfg.dnsRecordName.ifBlank { "mcp" }) }
    var fValue by remember { mutableStateOf("") }
    var fTtl by remember { mutableStateOf("600") }

    fun save(next: DomainManager.Config) {
        cfg = next
        DomainManager.save(context, next)
    }

    val providers = listOf("NONE", "CLOUDFLARE", "DNSPOD")
    val providerIdx = providers.indexOf(cfg.dnsProvider.uppercase()).coerceAtLeast(0)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {

        // ══════════════════ 服务状态 ══════════════════
        // 旧版是一行「● MCP 服务未启动 + 启动按钮」，状态点只有 9dp，扫一眼看不出。
        // 现在做成主状态卡：左侧 40dp 状态徽章、右侧主行动；跑起来时直接显示可复制的端点地址。
        SettingsGroupTitle("服务状态")
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (running) Ok.copy(alpha = 0.07f) else Card,
            border = androidx.compose.foundation.BorderStroke(
                1.dp, if (running) Ok.copy(alpha = 0.35f) else Line
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).background(
                        if (running) Ok.copy(alpha = 0.14f) else Paper3, CircleShape,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        null, Modifier.size(20.dp),
                        tint = if (running) Ok else Ink4,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (running) "运行中" else "未启动",
                        fontSize = 16.sp, color = Ink, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (running) cfg.mcpUrl() else "把本机工具表暴露给外部程序调用",
                        fontSize = 11.sp, color = if (running) Ink2 else Ink3,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                SettingsPrimaryButton(if (running) "停止" else "启动", Modifier.width(74.dp)) {
                    val intent = Intent(context, McpHttpServerService::class.java)
                    intent.action =
                        if (running) McpHttpServerService.ACTION_STOP else McpHttpServerService.ACTION_START
                    runCatching {
                        if (running) context.stopService(intent)
                        else context.startForegroundService(intent)
                    }.onFailure { status = "失败：${it.message}" }
                    running = !running
                    hapticTick(context, strong = true)
                }
            }
        }

        // ══════════════════ 连接参数 ══════════════════
        SettingsGroupTitle("连接参数")
        SettingsCard {
            OutlinedField("本机域名", cfg.localName) { save(cfg.copy(localName = it)) }
            OutlinedField("端口（1024~65535）", cfg.port.toString()) { s ->
                s.toIntOrNull()?.let { save(cfg.copy(port = it)) }
            }
            SettingDivider()
            SettingSwitchRow(
                "允许局域网访问", "关 = 仅本机；开 = 同网段设备可连",
                checked = cfg.allowExternal,
                onCheckedChange = { save(cfg.copy(allowExternal = it)); status = "重启服务后生效" },
            )
        }

        // ══════════════════ DNS 解析 ══════════════════
        SettingsGroupTitle("DNS 解析")
        SettingsCard {
            OutlinedField("要解析的域名", probeDomain) { probeDomain = it }
            Spacer(Modifier.height(4.dp))
            SettingsPrimaryButton(
                if (resolving) "解析中…" else "解析全部记录", Modifier.fillMaxWidth(),
            ) {
                if (resolving) return@SettingsPrimaryButton
                resolving = true
                resolveResult = null
                status = ""
                scope.launch {
                    val pair = withContext(Dispatchers.IO) {
                        DomainManager.resolveFullDetailed(probeDomain) to DomainManager.publicIp()
                    }
                    resolveResult = pair.first
                    localIp = pair.second
                    resolving = false
                    hapticTick(context)
                }
            }
            SettingsHint("依次尝试 阿里云 DoH → DNSPod → Cloudflare → Google，任一可用即返回，并标注实际生效的源。")
            resolveResult?.let { r ->
                SettingDivider()
                DnsResultCard(r, localIp)
            }
        }

        // ══════════════════ DNS 记录管理 ══════════════════
        SettingsGroupTitle("DNS 记录管理")
        SettingsCard {
            SettingsSegTabs(listOf("不启用", "Cloudflare", "DNSPod"), providerIdx) { i ->
                save(cfg.copy(dnsProvider = providers[i]))
                records = emptyList()
            }
            SettingDivider()
            when (cfg.dnsProvider.uppercase()) {
                "CLOUDFLARE" -> {
                    OutlinedField("API Token（需 Zone.DNS 编辑权限）", cfg.dnsToken) {
                        save(cfg.copy(dnsToken = it))
                    }
                    OutlinedField("Zone ID", cfg.dnsZoneId) { save(cfg.copy(dnsZoneId = it)) }
                    SettingsHint("Token 与 Zone ID 都在 Cloudflare 控制台获取；只存本机，不上传。")
                }
                "DNSPOD" -> {
                    OutlinedField("Token（格式 ID,TOKEN）", cfg.dnsToken) {
                        save(cfg.copy(dnsToken = it))
                    }
                    OutlinedField("主域名（如 example.com）", cfg.rootDomain()) {
                        save(cfg.copy(dnsDomain = it))
                    }
                    SettingsHint("DNSPod Token 在「账号设置 → 密钥管理」创建；只存本机，不上传。")
                }
                else -> SettingsHint("选择服务商后才能读取/修改解析记录。仅用本页上方的「DNS 解析」做只读查询时可不用配置。")
            }
            if (cfg.dnsProvider != "NONE") {
                SettingDivider()
                SettingActionRow(
                    if (recBusy) "读取中…" else "读取现有记录",
                    "从服务商拉取当前解析，可直接改/删",
                ) {
                    if (recBusy) return@SettingActionRow
                    recBusy = true
                    status = ""
                    scope.launch {
                        status = withContext(Dispatchers.IO) {
                            runCatching { DomainManager.listRecords(cfg) }
                                .map { list -> records = list; "共 ${list.size} 条记录" }
                                .getOrElse { "读取失败：${it.message}" }
                        }
                        recBusy = false
                    }
                }

                // 读取中：骨架条占位（比一片空白更能说明「正在拉取」）
                if (recBusy) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        repeat(3) {
                            ShimmerBox(
                                Modifier.fillMaxWidth().height(38.dp),
                                shape = RoundedCornerShape(10.dp),
                            )
                        }
                    }
                }

                records.forEach { rec ->
                    SettingDivider()
                    DnsRecordRow(
                        rec = rec,
                        onEdit = {
                            editingId = rec.id
                            fType = rec.type
                            fName = rec.name
                            fValue = rec.content
                            fTtl = rec.ttl.toString()
                            status = "正在编辑：${rec.type} ${rec.name}"
                        },
                        onDelete = del@{
                            if (recBusy) return@del
                            recBusy = true
                            scope.launch {
                                status = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (cfg.dnsProvider.uppercase() == "CLOUDFLARE")
                                            DomainManager.cfDeleteRecord(cfg.dnsToken, cfg.dnsZoneId, rec.id)
                                        else
                                            DomainManager.dnspodDeleteRecord(cfg.dnsToken, cfg.rootDomain(), rec.id)
                                    }.map {
                                        records = records.filterNot { it.id == rec.id }
                                        "已删除 ${rec.type} ${rec.name}"
                                    }.getOrElse { "删除失败：${it.message}" }
                                }
                                recBusy = false
                            }
                        },
                    )
                }

                SettingDivider()
                // ── 新增 / 修改表单 ──
                Text(
                    if (editingId != null) "修改记录" else "新增记录",
                    fontSize = 13.sp, color = Ink2, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
                val types = listOf("A", "AAAA", "CNAME", "TXT")
                SettingsSegTabs(types, types.indexOf(fType).coerceAtLeast(0)) { i -> fType = types[i] }
                OutlinedField("主机名（如 mcp 或 @）", fName) { fName = it }
                OutlinedField(
                    when (fType) {
                        "A" -> "指向的 IPv4 地址"
                        "AAAA" -> "指向的 IPv6 地址"
                        "CNAME" -> "指向的目标域名"
                        else -> "文本内容"
                    },
                    fValue,
                ) { fValue = it }
                OutlinedField("TTL（秒，1 = 自动）", fTtl) { fTtl = it }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingsPrimaryButton(
                        if (recBusy) "提交中…" else if (editingId != null) "保存修改" else "新增记录",
                        Modifier.weight(1f),
                    ) {
                        if (recBusy) return@SettingsPrimaryButton
                        recBusy = true
                        status = ""
                        scope.launch {
                            status = withContext(Dispatchers.IO) {
                                runCatching {
                                    val fullName = buildRecordName(fName, cfg)
                                    val ttl = fTtl.toIntOrNull() ?: 600
                                    if (cfg.dnsProvider.uppercase() == "CLOUDFLARE") {
                                        DomainManager.cfUpsertRecord(
                                            cfg.dnsToken, cfg.dnsZoneId, editingId,
                                            fType, fullName, fValue, ttl,
                                        )
                                    } else {
                                        DomainManager.dnspodUpsertRecord(
                                            cfg.dnsToken, cfg.rootDomain(), editingId,
                                            fType, fName, fValue, ttl,
                                        )
                                    }
                                }.map {
                                    val tip = if (editingId != null) "已保存" else "已新增"
                                    editingId = null
                                    records = emptyList()
                                    "$tip：$fType $fName → $fValue（点「读取现有记录」刷新）"
                                }.getOrElse { "提交失败：${it.message}" }
                            }
                            recBusy = false
                            hapticTick(context, strong = true)
                        }
                    }
                    if (editingId != null) {
                        SettingsPrimaryButton("取消编辑", Modifier.width(96.dp)) {
                            editingId = null
                            status = ""
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                SettingsHint("新增前先「读取现有记录」，避免同名冲突；修改时主机名要写成完整域名（如 mcp.example.com）。")
            }
        }

        // ══════════════════ 公网入口 ══════════════════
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

        // ══════════════════ 一键诊断 ══════════════════
        // 用户原话「很多功能不是假实现就是用不了」——真实原因是：五项检测各自为政，
        // 结果全塞到页面底部一行字里，用户点完不知道看哪儿，就判定"没用"。
        // 这里给一个按顺序跑完的入口，把「到底哪一环断了」一句话说清。
        SettingsGroupTitle("一键诊断")
        SettingsCard {
            SettingActionRow(
                title = if (busyKeys["diagnose"] == true) "诊断中…" else "按顺序体检全部环节",
                subtitle = "服务 → 握手 → 出口 IP → 域名解析 → 公网连通，逐项给结论",
            ) {
                if (busyKeys["diagnose"] == true) return@SettingActionRow
                busyKeys["diagnose"] = true
                results.remove("diagnose")
                scope.launch {
                    val lines = mutableListOf<String>()
                    withContext(Dispatchers.IO) {
                        // ① 服务是否在跑（纯本地状态，不花时间）
                        lines += if (McpHttpServerService.running) "✓ 服务：运行中" else "✗ 服务：未启动（先点上面「启动」）"
                        // ② 本机 MCP 握手：验证 initialize 能不能走通
                        val hs = runCatching { DomainManager.selfTest(cfg.port) }.getOrDefault("")
                        lines += if (hs.contains("成功") || hs.contains("initialize") && !hs.contains("失败")) {
                            "✓ 本机握手：$hs"
                        } else "✗ 本机握手：${hs.ifBlank { "无响应" }}"
                        // ③ 公网出口 IP：能取到说明外网通，但不等于端口已开放
                        val ip = runCatching { DomainManager.publicIp() }.getOrDefault("")
                        lines += if (ip.isNotBlank()) "✓ 公网出口：$ip" else "✗ 公网出口：取不到（设备没有外网）"
                        // ④ 域名解析：和他自己的配置比，别只报"有记录"
                        val dom = cfg.publicDomain.ifBlank { probeDomain }
                        if (dom.isNotBlank()) {
                            val rr = runCatching { DomainManager.resolveFullDetailed(dom) }.getOrNull()
                            lines += when {
                                rr == null || !rr.ok -> "✗ 域名 $dom：解析失败 ${rr?.error.orEmpty()}"
                                rr.ips().isEmpty() -> "✗ 域名 $dom：没有 A/AAAA 记录"
                                ip.isNotBlank() && rr.ips().contains(ip) -> "✓ 域名 $dom：指向本机（$ip）"
                                else -> "⚠ 域名 $dom：解析到 ${rr.ips().take(2).joinToString(", ")}，与本机 $ip 不一致"
                            }
                        } else lines += "· 域名：未配置公网域名，跳过"
                        // ⑤ 公网连通性：只有配了域名才有意义
                        if (cfg.publicDomain.isNotBlank()) {
                            val pr = runCatching { DomainManager.probePublicDomain(cfg.publicDomain) }.getOrDefault("")
                            lines += if (pr.contains("成功") || pr.contains("OK")) "✓ 公网入口：$pr"
                            else "✗ 公网入口：${pr.ifBlank { "无响应" }}"
                        } else lines += "· 公网入口：未配置域名，跳过（内网用不需要）"
                    }
                    results["diagnose"] = lines.joinToString("\n")
                    busyKeys["diagnose"] = false
                    hapticTick(context, strong = true)
                }
            }
            results["diagnose"]?.let { r ->
                SettingDivider()
                DomainResultBlock(r)
            }
        }

        // ══════════════════ 穿透与检测 ══════════════════
        SettingsGroupTitle("穿透与检测")
        SettingsCard {
            DomainActionRow(
                icon = Icons.Rounded.Router,
                title = "自动映射端口",
                subtitle = "IPv6 → UPnP → NAT-PMP，能映射就用映射",
                busy = busyKeys["map"] == true,
                result = results["map"],
            ) {
                runAction("map") {
                    val m = NatTraversal.map(context, cfg.port)
                    mapping = m
                    if (m.method == "NONE") "${m.method}：${m.detail}"
                    else "${m.method}：${m.detail}\n${m.reachableUrl}"
                }
            }
            SettingDivider()
            DomainActionRow(
                icon = Icons.Rounded.SettingsEthernet,
                title = "本机握手自测",
                subtitle = "对自己发一次 MCP initialize，验证端点真的能通",
                busy = busyKeys["handshake"] == true,
                result = results["handshake"],
            ) {
                runAction("handshake") { DomainManager.selfTest(cfg.port) }
            }
            SettingDivider()
            DomainActionRow(
                icon = Icons.Rounded.Public,
                title = "查公网出口 IP",
                subtitle = "只说明出口地址，不等于端口已开放",
                busy = busyKeys["ip"] == true,
                result = results["ip"],
            ) {
                runAction("ip") { "公网出口 IP：" + DomainManager.publicIp().ifBlank { "获取失败" } }
            }
            SettingDivider()
            DomainActionRow(
                icon = Icons.Rounded.Language,
                title = "公网域名连通性",
                subtitle = "对 https://域名/mcp 发 MCP 握手",
                busy = busyKeys["public"] == true,
                result = results["public"],
            ) {
                runAction("public") {
                    if (cfg.publicDomain.isBlank()) "还没配置公网域名（上面「公网入口」里填）"
                    else DomainManager.probePublicDomain(cfg.publicDomain)
                }
            }
            if (mapping != null && mapping!!.method != "NONE") {
                SettingDivider()
                DomainActionRow(
                    icon = Icons.Rounded.LinkOff,
                    title = "入站探测 / 撤销映射",
                    subtitle = "连回公网地址粗测，随后撤销本次映射",
                    destructive = true,
                    busy = busyKeys["unmap"] == true,
                    result = results["unmap"],
                ) {
                    runAction("unmap") {
                        val m = mapping!!
                        val probe = NatTraversal.inboundProbe(m.publicAddress, m.externalPort)
                        val unmap = NatTraversal.unmap(context, cfg.port)
                        mapping = null
                        probe + "\n" + unmap
                    }
                }
            }
        }

        // ══════════════════ 架构摘要 ══════════════════
        SettingsGroupTitle("架构摘要")
        SettingsCard {
            SettingNavRow("复制摘要", "本机地址 / 监听 / 公网 / 穿透状态", onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                    as? android.content.ClipboardManager
                cm?.setPrimaryClip(
                    android.content.ClipData.newPlainText(
                        "chengyan-domain", DomainManager.describe(cfg),
                    ),
                )
                status = "已复制"
            })
        }

        if (status.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                status, fontSize = 12.sp,
                color = if (status.contains("失败") || status.contains("拒绝")) Err else Ink3,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 检测动作行：图标 + 标题 + 说明 + 右侧「执行 / 执行中」。
 *
 * 为什么不用现成的 `SettingActionRow`：它只有两行文字，**没有任何可点击暗示**
 * ——用户反馈"这些灰框看着不像按钮，不知道能不能点"。加图标 + 右侧行动标签后
 * 一眼就能认出这是可执行项；跑完的结果显示在它自己下面，而不是页面底部。
 */
@Composable
private fun DomainActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    busy: Boolean,
    result: String?,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = !busy, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(30.dp).background(
                    if (destructive) Err.copy(alpha = 0.09f) else Paper3,
                    RoundedCornerShape(9.dp),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon, null, Modifier.size(16.dp),
                    tint = if (destructive) Err else Ink2,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, fontSize = 14.sp,
                    color = if (busy) Ink3 else if (destructive) Err else Ink,
                )
                Text(
                    subtitle, fontSize = 11.sp, color = Ink4,
                    lineHeight = 15.sp, modifier = Modifier.padding(top = 1.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (busy) "执行中" else "执行",
                fontSize = 11.sp,
                color = if (busy) Ink4 else if (destructive) Err else AccentInk,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .background(
                        if (busy) Paper3 else if (destructive) Err.copy(alpha = 0.09f) else AccentSoft,
                        RoundedCornerShape(7.dp),
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
        result?.takeIf { it.isNotBlank() }?.let { DomainResultBlock(it) }
    }
}

/**
 * 检测结果块：按行首符号上色（✓ 绿 / ✗ 红 / ⚠ 橙 / · 灰）。
 *
 * 纯文本也能一眼分出"过了 / 没过 / 跳过"，不需要额外的成功失败组件。
 */
@Composable
private fun DomainResultBlock(text: String) {
    Column(
        Modifier.fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            .background(Paper3, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val tone = when {
                line.trimStart().startsWith("✓") -> Ok
                line.trimStart().startsWith("✗") -> Err
                line.trimStart().startsWith("⚠") -> WarnTone
                line.contains("失败") || line.contains("拒绝") -> Err
                line.contains("不一致") -> WarnTone
                else -> Ink3
            }
            Text(
                line, fontSize = 11.sp, color = tone, lineHeight = 17.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
        }
    }
}

/** 解析结果卡：源 + 分类型记录 + 与本机公网 IP 的比对结论。 */
@Composable
private fun DnsResultCard(r: DomainManager.ResolveResult, localIp: String) {
    if (!r.ok) {
        Text(
            "解析失败\n${r.error}",
            fontSize = 12.sp, color = Err, lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
        return
    }
    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.domain, fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            Text("来源：${r.source}", fontSize = 10.sp, color = Ink4)
        }
        Spacer(Modifier.height(6.dp))
        if (r.records.isEmpty()) {
            Text("该域名没有任何解析记录（域可能是空的或未生效）", fontSize = 12.sp, color = Ink3)
        } else {
            val order = listOf("A", "AAAA", "CNAME", "MX", "NS", "TXT")
            val grouped = r.records.groupBy { it.type }
            order.forEach { t ->
                val list = grouped[t].orEmpty()
                if (list.isEmpty()) return@forEach
                Text("$t", fontSize = 11.sp, color = Ink4, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
                list.take(6).forEach { rec ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(
                            rec.data, fontSize = 12.sp, color = Ink2,
                            modifier = Modifier.weight(1f),
                        )
                        if (rec.ttl > 0) Text("TTL ${rec.ttl}", fontSize = 10.sp, color = Ink4)
                    }
                }
                if (list.size > 6) {
                    Text("…另有 ${list.size - 6} 条", fontSize = 10.sp, color = Ink4)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val ips = r.ips()
        when {
            ips.isEmpty() ->
                Text("没有 A / AAAA 记录：域名还没指向任何 IP", fontSize = 12.sp, color = WarnTone)
            localIp.isBlank() ->
                Text("已解析到 ${ips.take(3).joinToString(", ")}；取不到本机公网 IP，无法比对", fontSize = 12.sp, color = Ink3)
            ips.any { it == localIp } ->
                Text("✓ 解析包含本机公网 IP（$localIp），域名确实指向这台设备", fontSize = 12.sp, color = Ok)
            else ->
                Text(
                    "⚠ 解析到 ${ips.take(3).joinToString(", ")}，与本机公网 IP（$localIp）不一致：域名指向的不是这台设备",
                    fontSize = 12.sp, color = WarnTone,
                )
        }
    }
}

private val WarnTone = androidx.compose.ui.graphics.Color(0xFFB25A29)

/** 一条可管理的解析记录：类型 + FQDN + 值，右侧改/删。 */
@Composable
private fun DnsRecordRow(
    rec: DomainManager.ManagedRecord,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rec.type, fontSize = 10.sp, color = AccentInk, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .background(AccentSoft, RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    rec.name, fontSize = 12.sp, color = Ink, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (rec.proxied) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "代理", fontSize = 9.sp, color = Ok,
                        modifier = Modifier
                            .background(Ok.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                rec.content, fontSize = 11.sp, color = Ink3, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            "改", fontSize = 12.sp, color = AccentInk,
            modifier = Modifier
                .background(AccentSoft, RoundedCornerShape(7.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp)
                .then(Modifier.clickableNoIndication(onEdit)),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            "删", fontSize = 12.sp, color = Err,
            modifier = Modifier
                .background(Err.copy(alpha = 0.10f), RoundedCornerShape(7.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp)
                .then(Modifier.clickableNoIndication(onDelete)),
        )
    }
}

private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier =
    this.clickable(onClick = onClick)

/** 把用户填的主机名补成完整 FQDN：已含主域则原样，否则拼上主域。 */
private fun buildRecordName(rawName: String, cfg: DomainManager.Config): String {
    val n = rawName.trim()
    if (n.isBlank() || n == "@") return cfg.rootDomain().ifBlank { cfg.publicDomain.trim() }
    val root = cfg.rootDomain().trim()
    if (root.isBlank()) return n
    return if (n.endsWith(root, ignoreCase = true)) n else "$n.$root"
}
