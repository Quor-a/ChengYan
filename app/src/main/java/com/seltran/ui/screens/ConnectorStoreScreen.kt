package com.seltran.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.net.connector.ConnectorCatalog
import com.seltran.net.connector.ConnectorRegistry
import com.seltran.net.connector.McpOAuth
import com.seltran.net.connector.OfficialConnector
import com.seltran.net.connector.SignInType
import java.util.concurrent.ConcurrentHashMap
import com.seltran.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * 连接器商店页（完整移植自 上游 SeltranConnectorScreen，去品牌化、接入Seltran主题）。
 *
 * - 分类浏览：文档与知识 / 效率 / 代码 / 数据 / 设计 / 通信 / 自动化 / 支付 / 生活与出行；
 * - 每个连接器一行：首字图标 + 名称 + 说明 + 授权徽标（OAuth / API Key / 免登录）；
 * - 「连接」动作：OAuth → McpOAuth 浏览器授权；API Key → 弹 Key 输入框；
 *   免登录 → 直接注册。成功后写入 McpManager（真实 MCP 服务器），
 *   AI 经 mcp_ 前缀工具即刻可用；
 * - 与「设置 → MCP 服务」分体共享：连接器连上的服务在那边可见、可停用、可删；
 * - 顶部搜索框按名称/说明过滤。
 *
 * @param embedded true=嵌入设置页（不自带 Scaffold/BackHandler，由外层提供标题栏）；
 *                 false=独立页（自带 Scaffold + 返回键处理）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorStoreScreen(
    onClose: () -> Unit,
    onOpenMcpSettings: () -> Unit = {},
    embedded: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // 「已连接」以**注册表事实**为准，而不是只看 prefs 标记：
    // 旧版本 create 时只写标记不建 MCP 服务器（或建了但 toolsJson 恒 "[]"），
    // 于是 UI 说"已连接"、AI 一个工具都看不到 —— 用户的原话就是「连了根本用不了」。
    fun liveConnected(): Set<String> {
        val mcp = com.seltran.net.McpManager.loadAll(ctx).associateBy { it.id }
        return ConnectorCatalog.connectedIds(ctx).filter { id ->
            val m = mcp[id]
            m != null && m.enabled && m.toolsJson != "[]" && m.toolsJson.isNotBlank()
        }.toSet()
    }

    var connected by remember { mutableStateOf(liveConnected()) }
    var query by remember { mutableStateOf("") }
    var busyId by remember { mutableStateOf<String?>(null) }

    // 进页面时对账自愈：标记存在但注册表缺工具 → 后台补一次真握手（最多 3 个，避免长时间）。
    LaunchedEffect(Unit) {
        val mcp = com.seltran.net.McpManager.loadAll(ctx).associateBy { it.id }
        val stale = ConnectorCatalog.connectedIds(ctx)
            .filter { id -> mcp[id]?.let { it.toolsJson == "[]" || it.toolsJson.isBlank() } ?: true }
            .mapNotNull { id -> ConnectorCatalog.byId(id) }
            .take(3)
        if (stale.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            stale.forEach { c ->
                runCatching {
                    val reg = mcp[c.id]
                    if (reg == null) ConnectorRegistry.register(ctx, c, "")
                    else com.seltran.net.McpManager.refresh(ctx, reg)
                }
            }
        }
        connected = liveConnected()
    }

    var pendingKeyConnector by remember { mutableStateOf<OfficialConnector?>(null) }
    var oauthPending by remember { mutableStateOf<OfficialConnector?>(null) }
    var oauthCallback by remember { mutableStateOf("") }
    var oauthBusy by remember { mutableStateOf(false) }
    // 设备码授权（GitHub 这类不支持动态注册的服务走这条）：
    // 显示 user_code → 用户去浏览器输 → 这边轮询兑换
    var devicePending by remember { mutableStateOf<OfficialConnector?>(null) }
    var deviceAuth by remember { mutableStateOf<McpOAuth.DeviceAuth?>(null) }

    if (!embedded) BackHandler { onClose() }

    val body: @Composable (PaddingValues) -> Unit = { pad ->
        val q = query.trim().lowercase()
        Column(Modifier.fillMaxSize().padding(pad)) {
            Row(
                Modifier
                    .padding(horizontal = if (embedded) 0.dp else 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Card)
                    .border(0.4.dp, Line, RoundedCornerShape(28.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Search, null, Modifier.size(18.dp), tint = Ink3)
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = Ink),
                    cursorBrush = SolidColor(Accent),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) Text("搜索连接器…", fontSize = 14.sp, color = Ink3)
                            inner()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = if (embedded) 0.dp else 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        "官方 MCP 服务目录：连接后 AI 可直接调用该服务的真实工具。已连接的服务可在「MCP 服务」里停用或删除。",
                        fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                    )
                }

                ConnectorCatalog.categories.forEach { cat ->
                    val list = ConnectorCatalog.inCategory(cat.id)
                        .filter { c ->
                            q.isBlank() || c.name.lowercase().contains(q) ||
                                c.desc.lowercase().contains(q) ||
                                // id 也参与匹配：拼 "github" / "gh" / "cloudflare" 这类
                                // 英文标识时一定能搜到，不受中文描述影响
                                c.id.lowercase().contains(q)
                        }
                    if (list.isEmpty()) return@forEach

                    item(key = "cat_${cat.id}") {
                        Text(cat.label, fontSize = 12.sp, color = Ink3, modifier = Modifier.padding(top = 6.dp))
                    }
                    items(list.size, key = { i -> list[i].id }) { i ->
                        val c = list[i]
                        ConnectorRow(
                            connector = c,
                            connected = connected.contains(c.id),
                            busy = busyId == c.id,
                            onConnect = {
                                scope.launch {
                                    when (c.signIn) {
                                        SignInType.OAUTH -> {
                                            busyId = c.id
                                            // begin() 自己选路：
                                            //   有动态注册        → 浏览器授权码 + PKCE（老路）
                                            //   无动态注册但有预置 client_id → 设备码授权（GitHub 走这条）
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    // 作用域必须按连接器传：GitHub 不认 OIDC 的
                                                    // openid/profile/email，会回 invalid_scope。
                                                    McpOAuth.begin(
                                                        ctx, c.id, c.mcpUrl, c.oauthClientId, c.oauthScope,
                                                    )
                                                }
                                            }.onSuccess { started ->
                                                busyId = null
                                                when (started) {
                                                    is McpOAuth.BeginResult.AuthCode -> {
                                                        oauthPending = c
                                                        oauthBusy = false
                                                        runCatching {
                                                            ctx.startActivity(
                                                                Intent(Intent.ACTION_VIEW, Uri.parse(started.urls.authorizeUrl))
                                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                            )
                                                        }.onFailure { e ->
                                                            Toast.makeText(ctx, "无法打开浏览器：${e.message}", Toast.LENGTH_LONG).show()
                                                        }
                                                    }
                                                    is McpOAuth.BeginResult.Device -> {
                                                        devicePending = c
                                                        deviceAuth = started.auth
                                                        // 直接把验证页拉起来，用户只需输屏幕上这串码
                                                        runCatching {
                                                            val u = started.auth.verificationUriComplete
                                                                .ifBlank { started.auth.verificationUri }
                                                            ctx.startActivity(
                                                                Intent(Intent.ACTION_VIEW, Uri.parse(u))
                                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                            )
                                                        }
                                                    }
                                                }
                                            }.onFailure { e ->
                                                busyId = null
                                                if (c.apiKeyHint.isNotBlank()) {
                                                    // 该服务除了 OAuth 还接受令牌直连：别让用户卡在
                                                    // 「授权失败」这四个字上，直接把令牌入口递过去。
                                                    pendingKeyConnector = c
                                                    Toast.makeText(
                                                        ctx,
                                                        "OAuth 授权没走通（${e.message}）\n可以改用 Personal Access Token 连接",
                                                        Toast.LENGTH_LONG,
                                                    ).show()
                                                } else {
                                                    Toast.makeText(ctx, "授权失败：${e.message}", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                        SignInType.API_KEY -> pendingKeyConnector = c
                                        SignInType.NONE -> {
                                            busyId = c.id
                                            // 🔴 v1.9.40：注册必须做真握手（initialize + tools/list），
                                            //    所以切 IO 线程；旧代码只写存储不拉工具表 → 连接成功却 0 工具。
                                            val r = withContext(Dispatchers.IO) {
                                                ConnectorRegistry.register(ctx, c, token = "")
                                            }
                                            if (r.ok && r.toolCount > 0) ConnectorCatalog.setConnected(ctx, c.id, true)
                                            connected = liveConnected()
                                            busyId = null
                                            Toast.makeText(
                                                ctx, r.message(c.name),
                                                if (r.ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                                            ).show()
                                        }
                                    }
                                }
                            },
                            onDisconnect = {
                                ConnectorRegistry.unregister(ctx, c.id)
                                ConnectorCatalog.setConnected(ctx, c.id, false)
                                connected = liveConnected()
                                Toast.makeText(ctx, "${c.name} 已断开", Toast.LENGTH_SHORT).show()
                            },
                            // 非空 apiKeyHint = 该服务除了 OAuth 还接受令牌直连（如 GitHub）。
                            // OAuth 被组织策略挡住的人靠这条路才连得上，否则只会看到「授权失败」。
                            onConnectWithKey = if (c.apiKeyHint.isNotBlank()) {
                                { pendingKeyConnector = c }
                            } else null,
                        )
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }

    if (embedded) {
        body(PaddingValues(0.dp))
    } else {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("连接器", fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "关闭", tint = Ink) }
                    },
                    actions = {
                        TextButton(onClick = onOpenMcpSettings) {
                            Text("管理（${connected.size}）", fontSize = 12.sp, color = AccentInk)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
            },
        ) { pad -> body(pad) }
    }

    // API Key 输入弹窗
    pendingKeyConnector?.let { c ->
        var key by remember(c.id) { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { pendingKeyConnector = null },
            title = { Text("连接 ${c.name}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        when {
                            c.apiKeyHint.isNotBlank() ->
                                "用访问令牌直连 ${c.name}（OAuth 的替代方式）。\n" +
                                    "到 ${c.apiKeyHint} 生成一个 token（勾选所需的读/写权限）后粘贴到下面；" +
                                    "它会被当作 Bearer 令牌使用，权限等同于你在该网站上授予的范围。"
                            c.docDomain.isNotBlank() -> "该服务需要 API Key（Bearer）。到 ${c.docDomain} 创建 Key 后粘贴："
                            else -> "该服务需要 API Key（Bearer）。到其开放平台创建 Key 后粘贴："
                        },
                        fontSize = 12.sp, color = Ink2, lineHeight = 17.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        placeholder = { Text("粘贴 API Key", fontSize = 13.sp) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = key.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busyId = c.id
                            val r = withContext(Dispatchers.IO) {
                                ConnectorRegistry.register(ctx, c, token = key.trim())
                            }
                            if (r.ok && r.toolCount > 0) ConnectorCatalog.setConnected(ctx, c.id, true)
                            connected = liveConnected()
                            busyId = null
                            pendingKeyConnector = null
                            Toast.makeText(
                                ctx, r.message(c.name),
                                if (r.ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                ) { Text("连接") }
            },
            dismissButton = { TextButton(onClick = { pendingKeyConnector = null }) { Text("取消") } },
        )
    }

    // OAuth 第二阶段：浏览器授权后粘贴回调 URL → 兑换 token → 注册
    oauthPending?.let { c ->
        GlassAlertDialog(
            onDismissRequest = { if (!oauthBusy) { oauthPending = null; oauthCallback = "" } },
            title = { Text("授权 ${c.name}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        "浏览器登录成功后，即使页面报错也请复制地址栏完整 URL（以 localhost:41893 开头）粘贴到下面：",
                        fontSize = 12.sp, color = Ink2,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = oauthCallback,
                        onValueChange = { oauthCallback = it },
                        placeholder = { Text("http://localhost:41893/callback?code=…", fontSize = 13.sp) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !oauthBusy && oauthCallback.isNotBlank(),
                    onClick = {
                        oauthBusy = true
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val access = McpOAuth.completeOAuth(ctx, oauthCallback)
                                val r = ConnectorRegistry.register(ctx, c, token = access)
                                r
                            }.fold({ r ->
                                withContext(Dispatchers.Main) {
                                    if (r.ok && r.toolCount > 0) ConnectorCatalog.setConnected(ctx, c.id, true)
                                    oauthBusy = false; oauthPending = null; oauthCallback = ""
                                    connected = liveConnected()
                                    Toast.makeText(
                                        ctx, r.message(c.name),
                                        if (r.ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }, { e ->
                                withContext(Dispatchers.Main) {
                                    oauthBusy = false
                                    Toast.makeText(ctx, "兑换失败：${e.message}", Toast.LENGTH_LONG).show()
                                }
                            })
                        }
                    },
                ) { Text(if (oauthBusy) "兑换中…" else "完成授权") }
            },
            dismissButton = {
                TextButton(onClick = { oauthPending = null; oauthCallback = "" }) { Text("取消") }
            },
        )
    }

    // 设备码授权第二阶段：屏幕上这串码 → 用户去浏览器输 → 这边按 interval 自动轮询兑换
    devicePending?.let { c ->
        val auth = deviceAuth
        if (auth == null) {
            devicePending = null
        } else {
            // 轮询：拿到 token 就注册连接器并关掉
            androidx.compose.runtime.LaunchedEffect(c.id, auth.deviceCode) {
                var interval = (auth.intervalSec * 1000L).coerceIn(1500L, 15000L)
                while (true) {
                    kotlinx.coroutines.delay(interval)
                    // 状态化返回：pending 继续转，denied/expired/error 立刻把原因说出来，
                    // 不再「转到超时才提示过期」（旧实现把四种情况都当成 false）。
                    val st = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { McpOAuth.pollDeviceToken(ctx) }.getOrDefault("pending")
                    }
                    when {
                        st == "ok" -> Unit              // 往下走，去注册
                        st == "pending" -> {
                            if (System.currentTimeMillis() > auth.expiresAt) {
                                Toast.makeText(ctx, "设备码已过期，请重新点「连接」", Toast.LENGTH_LONG).show()
                                devicePending = null; deviceAuth = null
                                break
                            }
                            continue
                        }
                        st == "slow_down" -> { interval = (interval + 5000L).coerceAtMost(30000L); continue }
                        st == "expired" -> {
                            Toast.makeText(ctx, "设备码已过期，请重新点「连接」", Toast.LENGTH_LONG).show()
                            devicePending = null; deviceAuth = null
                            break
                        }
                        st == "denied" -> {
                            Toast.makeText(ctx, "你在授权页拒绝了本次授权", Toast.LENGTH_LONG).show()
                            devicePending = null; deviceAuth = null
                            break
                        }
                        else -> {
                            val why = st.removePrefix("error:").ifBlank { "未知原因" }
                            Toast.makeText(ctx, "授权失败：$why", Toast.LENGTH_LONG).show()
                            devicePending = null; deviceAuth = null
                            break
                        }
                    }
                    val access = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { McpOAuth.tokenOf(ctx, c.id)?.accessToken }.getOrNull()
                    }
                    if (access.isNullOrBlank()) {
                        Toast.makeText(ctx, "已授权，但没取到 token", Toast.LENGTH_LONG).show()
                        devicePending = null; deviceAuth = null
                        break
                    }
                    val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { ConnectorRegistry.register(ctx, c, token = access) }.getOrNull()
                    }
                    if (r != null && r.ok && r.toolCount > 0) {
                        ConnectorCatalog.setConnected(ctx, c.id, true)
                        Toast.makeText(ctx, r.message(c.name), Toast.LENGTH_SHORT).show()
                    } else {
                        // 授权成功但握手失败（GitHub 常见：账号没有 Copilot 席位 /
                        // 组织策略挡住远程 MCP）——token 是真的，只是这个端点不认。
                        // 有 PAT 通道的连接器直接把令牌入口递过去，别让用户卡在死路上。
                        if (c.apiKeyHint.isNotBlank()) pendingKeyConnector = c
                        Toast.makeText(
                            ctx,
                            (r?.message(c.name) ?: "连接失败：没能建立 MCP 会话") +
                                if (c.apiKeyHint.isNotBlank()) "\n可以改用 Personal Access Token 连接" else "",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    connected = liveConnected()
                    devicePending = null; deviceAuth = null
                    break
                }
            }
            GlassAlertDialog(
                onDismissRequest = { devicePending = null; deviceAuth = null },
                title = { Text("授权 ${c.name}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column {
                        Text("在打开的浏览器页面里输入这串验证码：", fontSize = 12.sp, color = Ink2)
                        Spacer(Modifier.height(12.dp))
                        Surface(color = Paper3, shape = RoundedCornerShape(10.dp)) {
                            Text(
                                auth.userCode,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 4.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Ink,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("网页地址：${auth.verificationUri}", fontSize = 11.sp, color = Ink3)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "授权完成后这边会自动连上，不用再手动粘贴任何东西。",
                            fontSize = 11.sp, color = Ink3,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(auth.verificationUriComplete.ifBlank { auth.verificationUri }),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Text("重新打开验证页") }
                },
                dismissButton = {
                    TextButton(onClick = { devicePending = null; deviceAuth = null }) { Text("取消") }
                },
            )
        }
    }
}

/** 内置连接器官方图标：构建期已下载到 assets/connector_icons/<id>.png，离线可用。 */
private object ConnectorIconCache {
    // 🔴 崩溃修复（用户真机报 ConcurrentHashMap.putVal NPE）：
    //   ConcurrentHashMap 不允许 null value，解码失败时 put(id, null) 直接 NPE 崩主线程。
    //   改成普通 HashMap + @Synchronized；成功的才进 cache，失败的进 failed 避免反复读文件。
    //   另加两道防护：空 id 直接返回（否则会去开 "connector_icons/.png"）；
    //   两段式解码（inJustDecodeBounds + inSampleSize），40dp 图标不需要原图，避免大图标 OOM。
    private val cache = HashMap<String, android.graphics.Bitmap>()
    private val failed = HashSet<String>()

    @Synchronized
    fun get(ctx: android.content.Context, id: String): android.graphics.Bitmap? {
        val key = id.trim()
        if (key.isEmpty()) return null
        if (failed.contains(key)) return null
        cache[key]?.let { return it }
        val bmp = runCatching {
            val path = "connector_icons/$key.png"
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.assets.open(path).use {
                android.graphics.BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outWidth / sample > 192) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            ctx.assets.open(path).use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull()
        if (bmp != null) cache[key] = bmp else failed.add(key)
        return bmp
    }
}

@Composable
private fun ConnectorIcon(id: String, name: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<android.graphics.Bitmap?>(initialValue = null, id) {
        value = withContext(Dispatchers.IO) { ConnectorIconCache.get(ctx, id) }
    }
    Box(
        Modifier.size(40.dp).background(Card, RoundedCornerShape(10.dp))
            .border(0.4.dp, Line2, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) Image(bmp!!.asImageBitmap(), name, Modifier.fillMaxSize())
        else Text(name.firstOrNull()?.uppercase() ?: "?", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = AccentInk)
    }
}

/** 单行连接器：首字图标 + 名称 + 说明 + 授权徽标 + 连接/断开按钮。 */
@Composable
private fun ConnectorRow(
    connector: OfficialConnector,
    connected: Boolean,
    busy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    /** 非空时额外显示「Token」小按钮（OAuth 走不通的人走令牌直连）。 */
    onConnectWithKey: (() -> Unit)? = null,
) {
    Surface(shape = RoundedCornerShape(12.dp), color = Card, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ConnectorIcon(connector.id, connector.name)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(connector.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Ink)
                    Spacer(Modifier.width(6.dp))
                    val badgeColor = when (connector.signIn) {
                        SignInType.OAUTH -> Color(0xFF8B5CF6)
                        SignInType.API_KEY -> Color(0xFFF59E0B)
                        SignInType.NONE -> Color(0xFF10B981)
                    }
                    Text(
                        connector.signInLabel, fontSize = 9.sp, color = badgeColor, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.border(0.4.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
                Text(connector.desc, fontSize = 11.sp, color = Ink3, lineHeight = 15.sp)
            }
            Spacer(Modifier.width(8.dp))
            if (busy) {
                Text("连接中…", fontSize = 12.sp, color = AccentInk)
            } else if (connected) {
                TextButton(onClick = onDisconnect) { Text("断开", fontSize = 12.sp, color = Err) }
            } else {
                if (onConnectWithKey != null) {
                    TextButton(onClick = onConnectWithKey, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text("Token", fontSize = 11.sp, color = Ink3)
                    }
                }
                TextButton(onClick = onConnect) {
                    Text("连接", fontSize = 12.sp, color = AccentInk, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
