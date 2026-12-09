@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.security.KeyChain
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.GlassLevel
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.frost
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 内置浏览器界面。
 * 设计取向：**它首先是一个浏览器，其次才是"AI 的工具"**。
 * 没有"AI 正在浏览"这类浮夸标语、没有渐变霓虹、没有大圆角卡片墙 ——
 * 顶栏三段式（导航 / 地址 / 标签与菜单）、一条 1.5dp 进度线、正文占满剩余空间，
 * 配色仍用全屏那块玻璃的 Paper/Ink 令牌，跟终端、对话页长在同一张纸上。
 * 渲染用系统 WebView。需要"换环境"的场景
 * —— UA、证书、TLS 策略、HTTP 认证 —— 都收在 ⋮ 里的两个面板，用户和 AI 改的是同一份状态。
 */
@Composable
fun BrowserScreen(onClose: () -> Unit) {

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 进入即挂载：把呈现形态先切成"全屏"，再让内核准备好（顺序反过来会先在小窗位置
    // 出现一帧 WebView，看起来像页面从角落里蹦出来）
    LaunchedEffect(Unit) {
        BrowserHub.screenVisible = true
        BrowserHub.openRequest = false
        BrowserHub.fullRequest = false
        BrowserHub.presence = Presence.FULL
        BrowserHub.ensureReady(context)
    }
    DisposableEffect(Unit) {
        onDispose {
            BrowserHub.screenVisible = false
            // 全屏页离开但形态还停在 FULL（用户按了返回）：WebView 是常驻宿主，
            // 不收起来就会继续盖在聊天页的内容区上。
            if (BrowserHub.presence == Presence.FULL) {
                val t = BrowserHub.activeTab
                val blankStart = t == null || (t.url.startsWith("data:") && t.engine?.canGoBack != true)
                if (blankStart) BrowserHub.dismiss() else BrowserHub.toBubble()
            }
        }
    }

    val tab = BrowserHub.activeTab
    var editingUrl by remember(tab?.key) { mutableStateOf(false) }
    var urlDraft by remember(tab?.key) { mutableStateOf(tab?.url.orEmpty()) }
    var menuOpen by remember { mutableStateOf(false) }
    var tabsOpen by remember { mutableStateOf(false) }
    var certPanel by remember { mutableStateOf(false) }
    var netPanel by remember { mutableStateOf(false) }
    // 开发者工具：null = 关闭；"net"/"console"/"elements"/"storage"/"crawl"/"info" = 打开的栏
    var devTab by remember { mutableStateOf<String?>(null) }

    // 返回键走**层级**：面板 → 菜单 → 地址栏编辑 → 页面历史 → 多标签 → 退出
    // 旧实现完全没有这一层，浏览器里按返回直接把整个浏览器（连同会话）扔了。
    BackHandler {
        when {
            devTab != null -> devTab = null
            certPanel -> certPanel = false
            netPanel -> netPanel = false
            tabsOpen -> tabsOpen = false
            menuOpen -> menuOpen = false
            editingUrl -> editingUrl = false
            BrowserHub.activeEngine?.canGoBack == true -> BrowserHub.activeEngine?.goBack()
            BrowserHub.tabs.size > 1 -> BrowserHub.activeTab?.let { BrowserHub.closeTab(it) }
            else -> onClose()
        }
    }

    // 元素拾取完成 → 自动把开发者工具弹回「元素」栏（拾取前面板被主动收起了）
    LaunchedEffect(BrowserDevTools.pickSerial) {
        if (!BrowserDevTools.awaitingPick) return@LaunchedEffect
        if (BrowserDevTools.picked != null) {
            BrowserDevTools.consumePick()
            devTab = "elements"
        }
    }

    // AI 请求打开某个面板（cert{do:"system"} 会置 panelRequest）
    LaunchedEffect(BrowserHub.panelRequest) {
        when (BrowserHub.panelRequest) {
            "certs" -> { certPanel = true; BrowserHub.panelRequest = null }
            "net" -> { netPanel = true; BrowserHub.panelRequest = null }
            // AI 也能把开发者工具叫出来：debug 时用户能直接看到 AI 抓到了什么
            "dev" -> { devTab = "net"; BrowserHub.panelRequest = null }
            "capture" -> { devTab = "net"; BrowserHub.panelRequest = null }
            "crawl" -> { devTab = "crawl"; BrowserHub.panelRequest = null }
            "console" -> { devTab = "console"; BrowserHub.panelRequest = null }
            "elements" -> { devTab = "elements"; BrowserHub.panelRequest = null }
        }
    }

    // 标题/网址回填与引擎创建都在 BrowserOverlay（它是常驻的），这里只管画外壳。

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {

        // ══ 顶栏 ══
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavIcon(Icons.Rounded.ArrowBack, "后退", tab?.engine?.canGoBack == true) {
                tab?.engine?.goBack()
            }
            NavIcon(Icons.Rounded.ArrowForward, "前进", tab?.engine?.canGoForward == true) {
                tab?.engine?.goForward()
            }

            // 地址栏：聚焦时是输入框，失焦时是"网址"的胶囊；右侧带安全标识
            Box(
                Modifier.weight(1f).height(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .frost(GlassLevel.Standard, 10.dp)
                    .border(0.5.dp, if (editingUrl) Ink.copy(alpha = 0.22f) else Line, RoundedCornerShape(10.dp))
                    .clickable { editingUrl = true; urlDraft = tab?.url.orEmpty() },
                contentAlignment = Alignment.CenterStart,
            ) {
                if (editingUrl) {
                    BasicTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 12.5.sp, color = Ink),
                        cursorBrush = SolidColor(Accent),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = {
                            val target = BrowserAutomation.normalizeUrl(urlDraft)
                            editingUrl = false
                            if (target.isNotBlank()) { tab?.engine?.load(target); tab?.url = target }
                        }),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        decorationBox = { inner ->
                            if (urlDraft.isEmpty()) Text("搜索或输入网址", fontSize = 12.5.sp, color = Ink4)
                            inner()
                        },
                    )
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val secure = tab?.url?.startsWith("https://") == true
                        Icon(
                            if (secure) Icons.Rounded.Lock else Icons.Rounded.Language,
                            null, Modifier.size(11.dp),
                            tint = if (secure) AccentInk.copy(alpha = 0.75f) else Ink4,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            tab?.url?.takeIf { it.isNotBlank() && !it.startsWith("data:") } ?: "搜索或输入网址",
                            fontSize = 12.sp, color = if (tab?.url.isNullOrBlank()) Ink4 else Ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            NavIcon(Icons.Rounded.Refresh, "刷新", true) {
                if (tab?.engine?.loading == true) tab.engine?.stopLoading() else tab?.engine?.reload()
            }
            // 标签数：常驻，显示当前是第几个 / 共几个
            Row(
                Modifier.height(34.dp).padding(horizontal = 6.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Paper3)
                    .clickable { tabsOpen = true }.padding(horizontal = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Tab, null, Modifier.size(13.dp), tint = Ink2)
                if (BrowserHub.tabs.size > 1) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "${BrowserHub.activeIndex + 1}/${BrowserHub.tabs.size}",
                        fontSize = 11.sp, color = Ink2, fontWeight = FontWeight.Medium,
                    )
                }
            }
            Box {
                NavIcon(Icons.Rounded.MoreVert, "更多", true) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("新建标签页", fontSize = 13.sp) }, onClick = {
                        menuOpen = false; BrowserHub.newTab()
                    })
                    DropdownMenuItem(text = { Text("证书与安全", fontSize = 13.sp) }, onClick = {
                        menuOpen = false; certPanel = true
                    }, leadingIcon = { Icon(Icons.Rounded.Lock, null, Modifier.size(15.dp), tint = Ink3) })
                    DropdownMenuItem(text = { Text("网络与数据", fontSize = 13.sp) }, onClick = {
                        menuOpen = false; netPanel = true
                    }, leadingIcon = { Icon(Icons.Rounded.Language, null, Modifier.size(15.dp), tint = Ink3) })
                    DropdownMenuItem(text = { Text("开发者工具", fontSize = 13.sp) }, onClick = {
                        menuOpen = false; devTab = "net"
                    }, leadingIcon = { Icon(Icons.Rounded.BugReport, null, Modifier.size(15.dp), tint = Ink3) })
                    DropdownMenuItem(text = { Text("抓取当前页面", fontSize = 13.sp) }, onClick = {
                        menuOpen = false; devTab = "crawl"
                    }, leadingIcon = { Icon(Icons.Rounded.Download, null, Modifier.size(15.dp), tint = Ink3) })
                    DropdownMenuItem(text = { Text("在系统浏览器打开", fontSize = 13.sp) }, onClick = {
                        menuOpen = false
                        val u = tab?.engine?.url ?: tab?.url
                        if (!u.isNullOrBlank()) runCatching {
                            context.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    })
                    // 设为默认浏览器：点手机里任何 http/https 链接都落回本 App
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (DefaultBrowser.isDefault(context)) "默认浏览器（已启用）" else "设为默认浏览器",
                                fontSize = 13.sp,
                            )
                        },
                        onClick = { menuOpen = false; DefaultBrowser.request(context) },
                        leadingIcon = { Icon(Icons.Rounded.Public, null, Modifier.size(15.dp), tint = Ink3) },
                    )
                    DropdownMenuItem(
                        text = { Text("收成悬浮球", fontSize = 13.sp) },
                        onClick = { menuOpen = false; BrowserHub.toBubble(); onClose() },
                        leadingIcon = { Icon(Icons.Rounded.PictureInPicture, null, Modifier.size(15.dp), tint = Ink3) },
                    )
                    DropdownMenuItem(
                        text = { Text("收成小窗", fontSize = 13.sp) },
                        onClick = { menuOpen = false; BrowserHub.toMini(); onClose() },
                        leadingIcon = { Icon(Icons.Rounded.Tab, null, Modifier.size(15.dp), tint = Ink3) },
                    )
                    DropdownMenuItem(text = { Text("关闭浏览器", fontSize = 13.sp) }, onClick = {
                        menuOpen = false
                        BrowserHub.dismiss()
                        onClose()
                    })
                    DropdownMenuItem(text = { Text("关闭并清空数据", fontSize = 13.sp) }, onClick = {
                        menuOpen = false
                        BrowserHub.dismiss()
                        runCatching {
                            BrowserNet.clearSiteData()
                            BrowserCerts.changePolicy(BrowserCerts.TlsPolicy.PROMPT)
                        }
                        onClose()
                    })
                }
            }
        }

        // ══ 加载进度：1.5dp，只在加载时出现 ══
        val progressTarget = if (tab?.loading == true) (tab?.progress ?: 0.15f).coerceAtLeast(0.08f) else 0f
        val progress by animateFloatAsState(progressTarget, animationSpec = tween(220), label = "browserProgress")
        Box(
            Modifier.height(1.5.dp)
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .background(if (progress > 0.001f) Accent.copy(alpha = 0.55f) else Color.Transparent),
        )

        // ══ TLS 警告条：PROMPT 策略下把决策权交回用户（AI 用 tls allow/deny 也能收尾）══
        val challenge = BrowserCerts.challenges.firstOrNull()
        if (challenge != null) {
            TlsWarningBar(
                host = challenge.host,
                summary = challenge.summary,
                onTrustHost = {
                    BrowserCerts.trustHost(challenge.host)
                    BrowserCerts.challenges.remove(challenge)
                    challenge.proceed()
                },
                onOnce = {
                    BrowserCerts.challenges.remove(challenge)
                    challenge.proceed()
                },
                onDeny = {
                    BrowserCerts.challenges.remove(challenge)
                    challenge.cancel()
                },
            )
        }

        // ══ 内容区 ══
        // 这一块**不挂 WebView**，只把「内容区在窗口里的矩形」报给 BrowserHub：
        // 真正的宿主在 BrowserOverlay，全屏 / 小窗 / 球切换时它只是换个矩形摆过去，
        // 页面一次都不重载。空标签页时才在这里画空态。
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp)) {
            Box(
                Modifier.fillMaxSize()
                    .clip(RoundedCornerShape(12.dp))
                    .onGloballyPositioned { coords ->
                        val b = coords.boundsInWindow()
                        BrowserHub.fullRect = IntRect(
                            b.left.roundToInt(), b.top.roundToInt(),
                            b.right.roundToInt(), b.bottom.roundToInt(),
                        )
                    },
            ) {
                if (tab == null) EmptyBrowser { BrowserHub.newTab() }
            }
        }

        // ══ 底栏：安全状态 + 页面标题 ══
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val policy = BrowserCerts.policy
            Row(
                Modifier.height(28.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (policy == BrowserCerts.TlsPolicy.TRUST_ALL) Paper3 else AccentSoft)
                    .clickable { certPanel = true }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Lock, null, Modifier.size(12.dp),
                    tint = if (policy == BrowserCerts.TlsPolicy.TRUST_ALL) Ink3 else AccentInk,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    buildString {
                        append("TLS ").append(policy.label)
                        val certLabel = BrowserCerts.activeCertId
                            ?.let { id -> BrowserCerts.certs.firstOrNull { it.id == id }?.label }
                            ?: BrowserCerts.systemAlias
                        if (certLabel != null) append("｜").append(certLabel)
                    },
                    fontSize = 10.5.sp,
                    color = if (policy == BrowserCerts.TlsPolicy.TRUST_ALL) Ink3 else AccentInk,
                    fontWeight = FontWeight.Medium,
                )
            }
            // 抓包状态/入口：不占用菜单层级，一眼能看到"现在抓到多少条"
            Row(
                Modifier.height(28.dp).padding(start = 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (BrowserDevTools.capturing) AccentSoft else Paper3)
                    .clickable { devTab = "net" }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (if (BrowserDevTools.capturing) "抓包 " else "抓包关 ") + BrowserDevTools.net.size,
                    fontSize = 10.5.sp,
                    color = if (BrowserDevTools.capturing) AccentInk else Ink3,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                tab?.title.orEmpty(),
                fontSize = 10.5.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp),
            )
        }
    }

    // ══ 标签页面板 ══
    if (tabsOpen) {
        ModalBottomSheet(
            onDismissRequest = { tabsOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Paper2,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("标签页", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    Pill("新建", Icons.Rounded.Add) { tabsOpen = false; BrowserHub.newTab() }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(BrowserHub.tabs.toList(), key = { it.key }) { t ->
                        val active = t === BrowserHub.activeTab
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) AccentSoft else Color.Transparent)
                                .clickable { BrowserHub.select(BrowserHub.tabs.indexOf(t)); tabsOpen = false }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    t.title.ifBlank { "新标签页" }, fontSize = 12.5.sp,
                                    color = if (active) AccentInk else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (t.url.isNotBlank() && !t.url.startsWith("data:")) {
                                    Text(t.url, fontSize = 10.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Icon(
                                Icons.Rounded.Close, "关闭", Modifier.size(15.dp).clickable {
                                    BrowserHub.closeTab(t); if (BrowserHub.tabs.isEmpty()) tabsOpen = false
                                }, tint = Ink4,
                            )
                        }
                    }
                }
            }
        }
    }

    // ══ 证书与安全面板 ══
    if (certPanel) {
        CertPanel(onDismiss = { certPanel = false }, scope = scope)
    }

    // ══ 网络与数据面板 ══
    if (netPanel) {
        NetPanel(onDismiss = { netPanel = false })
    }

    // ══ 开发者工具（抓包 / 控制台 / 元素 / 存储 / 抓取 / 信息）══
    devTab?.let { t ->
        BrowserDevPanel(initialTab = t, onDismiss = { devTab = null })
    }
}

// ════════════════════════════════════════════════════════════════════
// TLS 警告条
// ════════════════════════════════════════════════════════════════════

@Composable
private fun TlsWarningBar(
    host: String,
    summary: String,
    onTrustHost: () -> Unit,
    onOnce: () -> Unit,
    onDeny: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Paper3)
            .border(0.5.dp, Ink.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(13.dp), tint = Ink2)
            Spacer(Modifier.width(6.dp))
            Text(
                "证书不受信任：$host", fontSize = 11.5.sp, color = Ink,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(summary, fontSize = 10.5.sp, color = Ink3, modifier = Modifier.padding(start = 19.dp, top = 2.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Spacer(Modifier.weight(1f))
            SmallBtn("拒绝", accent = false, onClick = onDeny)
            SmallBtn("仅本次继续", accent = false, onClick = onOnce)
            SmallBtn("信任此主机", accent = true, onClick = onTrustHost)
        }
    }
}

@Composable
private fun SmallBtn(text: String, accent: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(26.dp).clip(RoundedCornerShape(8.dp))
            .background(if (accent) AccentSoft else Paper2)
            .border(0.5.dp, Line, RoundedCornerShape(8.dp))
            .clickable { onClick() }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 10.5.sp, color = if (accent) AccentInk else Ink2, fontWeight = FontWeight.Medium)
    }
}

// ════════════════════════════════════════════════════════════════════
// 证书与安全面板
// ════════════════════════════════════════════════════════════════════

@Composable
private fun CertPanel(onDismiss: () -> Unit, scope: kotlinx.coroutines.CoroutineScope) {
    val context = LocalContext.current
    var pendingP12 by remember { mutableStateOf<ByteArray?>(null) }
    var p12Name by remember { mutableStateOf("") }
    var askPassword by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()?.let { bytes ->
            pendingP12 = bytes
            p12Name = uri.lastPathSegment?.substringAfterLast('/') ?: "cert.p12"
            password = ""
            askPassword = true
        } ?: run { notice = "读不到这个文件" }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper2,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 22.dp)
                .heightIn(max = 620.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("证书与安全", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Pill("选择系统证书", Icons.Rounded.Lock) {
                    val act = context.findActivity()
                    if (act == null) {
                        notice = "当前没有可用的界面上下文"
                    } else {
                        runCatching {
                            KeyChain.choosePrivateKeyAlias(act, { alias ->
                                BrowserCerts.selectSystem(alias)
                                BrowserHub.tabs.forEach { it.engine?.applyNetSettings() }
                                notice = if (alias == null) "已取消选择" else "已选用系统证书：$alias"
                            }, null, null, null, -1, BrowserCerts.systemAlias)
                        }.onFailure { notice = "系统选择器打不开：${it.message}" }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            SectionLabel("服务器证书校验")
            SegRow(
                options = BrowserCerts.TlsPolicy.entries.map { it.wire to it.label },
                selected = BrowserCerts.policy.wire,
            ) { wire ->
                BrowserCerts.changePolicy(BrowserCerts.TlsPolicy.of(wire))
            }
            Text(
                BrowserCerts.policy.detail,
                fontSize = 10.5.sp, color = Ink4, modifier = Modifier.padding(top = 5.dp),
            )

            if (BrowserCerts.trustedHosts.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                SectionLabel("已信任的主机")
                BrowserCerts.trustedHosts.toList().forEach { h ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(8.dp)).background(Paper3).padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(h, fontSize = 11.5.sp, color = Ink2, modifier = Modifier.weight(1f), maxLines = 1)
                        Icon(
                            Icons.Rounded.Close, "取消信任", Modifier.size(13.dp)
                                .clickable { BrowserCerts.untrustHost(h) }, tint = Ink4,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("客户端证书（mTLS）", modifier = Modifier.weight(1f))
                Pill("导入 PKCS12", Icons.Rounded.Add) {
                    picker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                }
            }

            Spacer(Modifier.height(6.dp))
            if (BrowserCerts.certs.isEmpty() && BrowserCerts.systemAlias == null) {
                Text(
                    "还没有证书。导入 .p12/.pfx 后即可用于要求客户端证书的站点；也可以直接用系统证书。",
                    fontSize = 10.5.sp, color = Ink4,
                )
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                items(BrowserCerts.certs.toList(), key = { it.id }) { c ->
                    val active = c.id == BrowserCerts.activeCertId
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) AccentSoft else Paper3)
                            .clickable { BrowserCerts.select(c.id); BrowserHub.tabs.forEach { it.engine?.applyNetSettings() } }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.label, fontSize = 12.sp, color = if (active) AccentInk else Ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                BrowserCerts.shortName(c.subject) + "｜到期 " + BrowserCerts.fmt(c.notAfter) +
                                    if (c.expired()) "（已过期）" else "",
                                fontSize = 9.5.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            Icons.Rounded.Close, "删除", Modifier.size(14.dp)
                                .clickable { BrowserCerts.remove(c.id); notice = "已删除「${c.label}」" }, tint = Ink4,
                        )
                    }
                }
                BrowserCerts.systemAlias?.let { alias ->
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(10.dp)).background(Paper3)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("系统证书", fontSize = 12.sp, color = Ink)
                                Text(alias, fontSize = 9.5.sp, color = Ink4, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(
                                Icons.Rounded.Close, "停用", Modifier.size(14.dp)
                                    .clickable { BrowserCerts.selectSystem(null); notice = "已停用系统证书" }, tint = Ink4,
                            )
                        }
                    }
                }
            }

            if (notice.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(notice, fontSize = 10.5.sp, color = Ink3)
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallBtn("停用客户端证书", accent = false) {
                    BrowserCerts.select(null)
                    BrowserHub.tabs.forEach { it.engine?.applyNetSettings() }
                    notice = "已停用客户端证书"
                }
                Spacer(Modifier.weight(1f))
                SmallBtn("完成", accent = true) { onDismiss() }
            }
        }
    }

    // PKCS12 口令输入（导入必须解密私钥，口令是必需的）
    if (askPassword) {
        AlertDialog(
            onDismissRequest = { askPassword = false; pendingP12 = null },
            containerColor = Paper2,
            title = { Text("PKCS12 口令", fontSize = 14.sp, color = Ink) },
            text = {
                Column {
                    Text("$p12Name 需要口令才能读出私钥（没有口令就直接留空）。", fontSize = 11.sp, color = Ink3)
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(9.dp))
                            .background(Paper3).padding(horizontal = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = TextStyle(fontSize = 12.5.sp, color = Ink),
                            cursorBrush = SolidColor(Accent),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                if (password.isEmpty()) Text("口令（可留空）", fontSize = 12.sp, color = Ink4)
                                inner()
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val bytes = pendingP12
                    askPassword = false
                    if (bytes != null) {
                        val r = BrowserCerts.importP12(
                            p12Name.substringBeforeLast('.').ifBlank { "导入的证书" }, bytes, password,
                        )
                        notice = r.fold(
                            onSuccess = { "已导入并启用「${it.label}」，到期 ${BrowserCerts.fmt(it.notAfter)}" },
                            onFailure = { "导入失败：${it.message}" },
                        )
                        BrowserHub.tabs.forEach { it.engine?.applyNetSettings() }
                    }
                    pendingP12 = null
                    password = ""
                }) { Text("导入", fontSize = 12.sp, color = AccentInk) }
            },
            dismissButton = {
                TextButton(onClick = { askPassword = false; pendingP12 = null; password = "" }) {
                    Text("取消", fontSize = 12.sp, color = Ink3)
                }
            },
        )
    }
}

// ════════════════════════════════════════════════════════════════════
// 网络与数据面板
// ════════════════════════════════════════════════════════════════════

@Composable
private fun NetPanel(onDismiss: () -> Unit) {
    var notice by remember { mutableStateOf("") }
    var customUa by remember { mutableStateOf(BrowserNet.customUa) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper2,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 22.dp)
                .heightIn(max = 620.dp),
        ) {
            Text("网络与数据", fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(12.dp))

            SectionLabel("浏览器标识（UA）")
            SegRow(
                options = BrowserNet.UaMode.entries.map { it.wire to it.label },
                selected = BrowserNet.uaMode.wire,
            ) { wire ->
                BrowserNet.setUa(BrowserNet.UaMode.of(wire), customUa)
                BrowserHub.activeEngine?.reload()
                notice = "UA 已切换到 ${BrowserNet.uaMode.label}，页面已重载"
            }
            Text(
                BrowserNet.uaMode.detail,
                fontSize = 10.5.sp, color = Ink4, modifier = Modifier.padding(top = 5.dp),
            )
            if (BrowserNet.uaMode == BrowserNet.UaMode.CUSTOM) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 34.dp).clip(RoundedCornerShape(9.dp))
                        .background(Paper3).padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    BasicTextField(
                        value = customUa,
                        onValueChange = { customUa = it },
                        textStyle = TextStyle(fontSize = 11.5.sp, color = Ink),
                        cursorBrush = SolidColor(Accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            if (customUa.isEmpty()) Text("粘贴自定义 UA", fontSize = 11.5.sp, color = Ink4)
                            inner()
                        },
                    )
                }
                Spacer(Modifier.height(6.dp))
                SmallBtn("应用自定义 UA", accent = true) {
                    BrowserNet.setUa(BrowserNet.UaMode.CUSTOM, customUa)
                    BrowserHub.activeEngine?.reload()
                    notice = "已应用自定义 UA"
                }
            }

            Spacer(Modifier.height(14.dp))
            SectionLabel("Cookie 与缓存")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallBtn("清 Cookie", accent = false) {
                    BrowserNet.clearCookies(); notice = "已清空 Cookie"
                }
                SmallBtn("清缓存", accent = false) {
                    BrowserNet.clearCache(); notice = "已清空缓存"
                }
                SmallBtn("清站点数据", accent = false) {
                    BrowserNet.clearSiteData(); notice = "已清 Cookie + 缓存"
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("允许第三方 Cookie", fontSize = 11.5.sp, color = Ink2)
                Spacer(Modifier.width(8.dp))
                SmallBtn(
                    if (BrowserNet.thirdPartyCookies) "已允许" else "已禁止",
                    accent = BrowserNet.thirdPartyCookies,
                ) {
                    BrowserNet.allowThirdPartyCookies(!BrowserNet.thirdPartyCookies)
                    notice = if (BrowserNet.thirdPartyCookies) "已允许第三方 Cookie" else "已禁止第三方 Cookie"
                }
            }

            Spacer(Modifier.height(14.dp))
            SectionLabel("HTTP 认证凭据")
            if (BrowserNet.httpAuths.isEmpty()) {
                Text("没有保存的凭据。内网站点要求 Basic 认证时，AI 会用 auth 动作写入。", fontSize = 10.5.sp, color = Ink4)
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 130.dp)) {
                    items(BrowserNet.httpAuths.toList(), key = { it.host }) { h ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(8.dp)).background(Paper3)
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${h.host} → ${h.user}", fontSize = 11.sp, color = Ink2,
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                Icons.Rounded.Close, "删除", Modifier.size(13.dp)
                                    .clickable { BrowserNet.removeAuth(h.host) }, tint = Ink4,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            SectionLabel("下载")
            if (BrowserHub.downloads.isEmpty()) {
                Text("还没有下载记录。页面里点下载会自动交给系统下载器。", fontSize = 10.5.sp, color = Ink4)
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                    items(BrowserHub.downloads.take(8).toList(), key = { it.id }) { d ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(8.dp)).background(Paper3)
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                d.fileName, fontSize = 11.sp, color = Ink2,
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(BrowserNet.downloadState(d.id), fontSize = 10.sp, color = Ink4)
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(BrowserNet.netInfo(), fontSize = 10.5.sp, color = Ink4)

            if (notice.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(notice, fontSize = 10.5.sp, color = Ink3)
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                SmallBtn("完成", accent = true) { onDismiss() }
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════
// 小组件
// ════════════════════════════════════════════════════════════════════

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 11.sp, color = Ink3, fontWeight = FontWeight.Medium, modifier = modifier)
}

@Composable
private fun SegRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(9.dp)).background(Paper3)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (wire, label) ->
            val on = wire == selected
            Box(
                Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (on) Paper2 else Color.Transparent)
                    .clickable { onSelect(wire) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontSize = 11.sp,
                    color = if (on) AccentInk else Ink3,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun Pill(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.height(30.dp).clip(RoundedCornerShape(9.dp)).background(Paper3)
            .clickable { onClick() }.padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(13.dp), tint = Ink2)
        Spacer(Modifier.width(3.dp))
        Text(text, fontSize = 11.sp, color = Ink2)
    }
}

@Composable
private fun NavIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(16.dp), tint = if (enabled) Ink2 else Ink4.copy(alpha = 0.5f))
    }
}

@Composable
private fun EmptyBrowser(onNewTab: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("没有打开的页面", fontSize = 13.sp, color = Ink3)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.height(32.dp).clip(RoundedCornerShape(9.dp)).background(Paper3)
                .clickable { onNewTab() }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Add, null, Modifier.size(13.dp), tint = Ink2)
            Spacer(Modifier.width(4.dp))
            Text("新建标签页", fontSize = 12.sp, color = Ink2)
        }
    }
}

/** 从 Compose 的 Context 往上找 Activity（系统证书选择器必须有它）。 */
private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 起始页。
 * 空标签页直接 `about:blank` 会让"新窗口"看起来像坏了 —— 这里给一张和 App 同色的起始页：
 * 一个搜索框 + 几条常用入口。整页是内联 HTML，不发任何网络请求，秒开。
 */
internal object StartPage {
    fun url(): String = "data:text/html;charset=utf-8;base64," +
        android.util.Base64.encodeToString(html().toByteArray(), android.util.Base64.NO_WRAP)

    private fun html(): String = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
          html,body{margin:0;height:100%;background:#ECEDEF;color:#17191C;
            font-family:-apple-system,'PingFang SC','Noto Sans SC',system-ui,sans-serif;}
          .wrap{display:flex;flex-direction:column;align-items:center;justify-content:center;height:100%;gap:18px;padding:0 26px;}
          .brand{font-size:13px;letter-spacing:2px;color:#6E737B;}
          form{width:100%;max-width:520px;display:flex;gap:8px;}
          input{flex:1;height:42px;border:0.5px solid rgba(0,0,0,0.10);border-radius:12px;
            background:#F2F3F5;padding:0 14px;font-size:14px;color:#17191C;outline:none;}
          input::placeholder{color:#9BA1A9;}
          button{height:42px;padding:0 18px;border:0;border-radius:12px;background:#17191C;color:#F2F3F5;font-size:13px;}
          .quick{display:flex;gap:8px;flex-wrap:wrap;justify-content:center;max-width:520px;}
          .quick a{font-size:12px;color:#3C3F45;text-decoration:none;padding:7px 12px;
            border-radius:9px;background:#F2F3F5;border:0.5px solid rgba(0,0,0,0.06);}
        </style></head><body><div class="wrap">
          <div class="brand">SELTRAN</div>
          <form onsubmit="location.href='https://www.bing.com/search?q='+encodeURIComponent(this.q.value);return false;">
            <input name="q" placeholder="搜索或输入网址" autocomplete="off">
            <button type="submit">搜索</button>
          </form>
          <div class="quick">
            <a href="https://www.bing.com">Bing</a>
            <a href="https://github.com">GitHub</a>
            <a href="https://developer.mozilla.org">MDN</a>
            <a href="https://stackoverflow.com">Stack Overflow</a>
            <a href="https://news.ycombinator.com">Hacker News</a>
          </div>
        </div></body></html>
    """.trimIndent()
}
