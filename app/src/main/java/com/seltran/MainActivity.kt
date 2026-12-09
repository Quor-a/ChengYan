package com.seltran

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.seltran.data.ChatStore
import com.seltran.data.SettingsStore
import com.seltran.ui.ChatViewModel
import com.seltran.ui.screens.ChatPrefsScreen
import com.seltran.ui.screens.ChatScreen
import com.seltran.ui.screens.SettingsScreen
import com.seltran.ui.screens.TerminalScreen
import com.seltran.ui.theme.SeltranTheme

/** 界面栈节点：根页 chat 永远在栈底，其余逐层压入/弹出。 */
private enum class Route { CHAT, SETTINGS, PREFS, TERMINAL, SHELL, BROWSER, SCHEDULE, WORKFLOW, KALEIDO }

class MainActivity : ComponentActivity() {

    /**
     * 系统 ACTION_VIEW 交进来的链接（把本应用设为**默认浏览器**后，任何 app 里点
     * http/https 链接都会落到这）。放在 Activity 字段而不是 Compose 状态里，
     * 是因为 `onNewIntent` 在组合之外到达，得有个地方先接住。
     */
    private val pendingViewUrl = androidx.compose.runtime.mutableStateOf<String?>(null)

    /** 从 Intent 里取待打开的链接；没有就什么都不做。 */
    private fun consumeViewIntent(intent: android.content.Intent?) {
        val u = intent?.data?.toString()?.takeIf { it.isNotBlank() } ?: return
        pendingViewUrl.value = u
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeViewIntent(intent)
    }

    /**
     * 回前台 / 退后台：悬浮窗的生命周期**不跟着 Activity 走**。
     *
     * 上游 的虚拟屏悬浮窗是 WindowManager 上的系统级窗口，由 Shower 服务进程的画面对应，
     * 建屏后一直存在，直到用户点 ✕（销毁虚拟屏）或 App 进程结束。所以这里不隐藏也不显示，
     * 避免"切回 App 悬浮窗就消失"这种与 上游 不一致的行为。
     */
    override fun onStart() {
        super.onStart()
        // 主动发言：界面在前台时人格说的话直接出现在聊天里，不再额外弹通知打扰。
        com.seltran.data.Proactive.appVisible = true
    }

    /**
     * 退到后台：把虚拟屏画面浮到桌面上（对齐 上游 `VdisplayFloat.show()`）。
     *
     * 这正是用户说的「后台虚拟屏」——AI 在后台操作那块屏，用户随时能看见它在干什么。
     * 开关关闭 / 无悬浮窗权限 / 根本没有虚拟屏时 fail-closed 返回 false，不抛错也不假装显示。
     */
    override fun onStop() {
        super.onStop()
        com.seltran.data.Proactive.appVisible = false
    }

    /**
     * 原生崩溃报告页（不依赖 Compose / 主题 / 任何自定义绘制）。
     *
     * 为什么坚持用原生 View：这一页的用途就是「App 已经坏到起不来」时还能把原因给出来。
     * 只要它自己用到 Compose，就可能和崩溃原因一起挂掉。所以全部是最朴素的
     * ScrollView + TextView + 两个系统按钮。
     */
    private fun buildCrashReportView(report: String): android.view.View {
        val d = resources.displayMetrics.density
        val pad = (14 * d).toInt()

        val tv = android.widget.TextView(this).apply {
            text = "上次启动崩溃了\n────────────\n\n$report"
            textSize = 10f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFF14171A.toInt())
            setPadding(pad, pad, pad, pad)
        }
        val scroll = android.widget.ScrollView(this).apply {
            setBackgroundColor(0xFFF6F7F9.toInt())
            addView(tv)
        }

        val btnCopy = android.widget.Button(this).apply {
            text = "复制崩溃信息"
            setOnClickListener {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("seltran-crash", report))
                android.widget.Toast.makeText(
                    this@MainActivity, "已复制，可直接粘贴发出",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        val btnClear = android.widget.Button(this).apply {
            text = "清除并进入 App"
            setOnClickListener {
                com.seltran.core.CrashCatcher.clear(this@MainActivity)
                recreate()
            }
        }
        val path = android.widget.TextView(this).apply {
            text = "文件路径：" + com.seltran.core.CrashCatcher.hintPath(this@MainActivity)
            textSize = 9f
            setTextColor(0xFF6B7280.toInt())
            setPadding(pad, 0, pad, (6 * d).toInt())
        }
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(
                btnCopy,
                android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                btnClear,
                android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(0xFFF6F7F9.toInt())
            addView(bar)
            addView(path)
            addView(
                scroll,
                android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
                ),
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 浏览器侧先摘掉 Activity 引用：转屏重建时新实例会在 onCreate 里重新挂上，
        // 留着一个已销毁的 Activity 去起证书选择器会直接崩。
        runCatching { com.seltran.browser.BrowserHost.detach() }
        // 🔴 onDestroy 在转屏/深色模式/窗口尺寸变化（Activity 重建）时也会触发：
        //    无 isFinishing 判断会把正在跑的终端会话整组 SIGKILL。
        if (!isFinishing) return
        // 真退出：先摘掉悬浮窗（WindowManager 里残留 overlay 会泄漏到桌面）
        runCatching { com.seltran.lib.ui.common.displays.VirtualDisplayOverlay.hideAll() }
        // App 退出：整组强杀 proot/ash + 孤儿清扫，杜绝终端运行时进程泄漏（load 累积根因）。
        // destroyForcibly 阻塞最多 3s，放后台线程避免阻塞主线程销毁流程。
        java.util.concurrent.Executors.newSingleThreadExecutor().execute {
            runCatching { com.seltran.data.LinuxBridge.shutdown() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 默认浏览器 / 外部分享进来的链接，先接住，等界面组合好后交给内置浏览器。
        consumeViewIntent(intent)
        // 🔴 通知权限必须在启动期申请（Android 13+ 的 POST_NOTIFICATIONS 是运行时权限）。
        //    旧版只有「ADB 配对」页里藏了一个申请入口，用户没去过那一页就永远拿不到，
        //    NotifyTools 只会在 hasPostNotification() 处返回「发不出去」——
        //    表现就是「系统弹窗/息屏提醒根本没做出来」。这里一次性申请，
        //    被拒也不阻塞启动（仍可在系统设置里打开），且系统弹窗走悬浮窗不依赖它。
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                requestPermissions(
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    0x4E01,
                )
            }
        }
        // 🔴 首次启动自动把「提醒三权限」补齐。
        //
        // 这三枚（通知 / 显示在其他应用上层 / 全屏提醒）都是「用户不去设置里翻三层菜单
        // 就开不了」的特殊权限，而 AI 的「提醒我…」缺了它们等于没有 —— 旧版就是这样：
        // 工具调用成功、返回值写着「已发出」，屏幕上一片安静。
        // 本应用手里有 shell 通道（Shizuku / 无线调试 / USB / root），能直接 grant，
        // 就没必要让用户自己去翻菜单。
        //
        // 只做一次：之后用户主动关掉的权限不再偷偷打开（那是他自己的决定），
        // 只在「设置 › 权限 › 提醒权限」里标红并给一键开启按钮。
        runCatching {
            val sp = getSharedPreferences("seltran_boot", MODE_PRIVATE)
            if (!sp.getBoolean("auto_notify_perm_done", false)) {
                val appCtx = applicationContext
                Thread {
                    // 延迟 3 秒：别和首屏渲染抢 CPU，也避开 Activity 还在初始化时动权限
                    runCatching { Thread.sleep(3000L) }
                    val missing = runCatching { com.seltran.net.NotifyPermission.missing(appCtx) }
                        .getOrDefault(emptyList())
                    if (missing.isNotEmpty()) {
                        runCatching { com.seltran.net.NotifyPermission.ensure(appCtx) }
                    }
                    sp.edit().putBoolean("auto_notify_perm_done", true).apply()
                }.apply { isDaemon = true }.start()
            }
        }

        // 🔴 全屏绘制（edge-to-edge）。
        //    不这么做的话，状态栏/导航栏是**系统画的一块纯色**（themes.xml 里的 colors/paper），
        //    而内容区是「同色 + 磨砂颗粒」——两者在屏幕上下各形成一道硬接缝：
        //    一条平得像塑料的边，下面是带砂的面。用户看到的"两块东西"有一半来自这条缝。
        //    改成全屏后，颗粒一直铺到屏幕最上/最下沿，整块玻璃是**一整片连续的面**。
        //    TopAppBar / Scaffold 各自会吃掉系统栏 inset，所以内容不会被顶到条下面。
        runCatching {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                @Suppress("DEPRECATION")
                window.isNavigationBarContrastEnforced = false
            }
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                // 浅雾灰底 → 系统图标必须用深色，否则浅字浅底看不见
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        }
        // 内置浏览器的证书仓库与网络设置：进程启动即加载，AI 工具调用时不必等界面打开。
        // BrowserHost 挂 Activity 是因为"系统证书选择器 / 文件选择"必须有它，工具跑在 app 上下文里拿不到。
        runCatching {
            com.seltran.browser.BrowserCerts.init(applicationContext)
            com.seltran.browser.BrowserNet.init(applicationContext)
            com.seltran.browser.BrowserHost.attach(this)
        }
        // 屏幕捕获（MediaProjection / 媒体投影）授权宿主：AI 想"看懂屏幕"时由工具层
        // 触发系统授权弹窗（就是那个「要开始使用 Seltran 录制或投放吗？」的框）。
        // 必须在 onCreate 里注册 launcher（STARTED 之后注册会被框架拒绝）。
        runCatching { com.seltran.vision.ScreenCaptureHost.attach(this) }

        val settings = SettingsStore(this)
        val chats = ChatStore(this)
        val appContext = applicationContext
        setContent {
            SeltranTheme {
                // 磨砂底：**整屏就是那块玻璃本身**，不是"背景 + 上面一层玻璃"。
                // 只在最外层画一次单色底 + 一次颗粒（盖在全部内容之上），
                // 所有页面的 Scaffold 必须透明才能长在这块玻璃里。
                com.seltran.ui.theme.AppBackdrop {
                    // 单一界面栈：系统返回键 / 返回手势只 pop 一层，绝不直接 finish Activity。
                    // 旧实现用三个独立 boolean 且无 BackHandler → 返回直接回桌面（严重 bug）。
                    val backStack = remember { mutableStateListOf(Route.CHAT) }
                    val current = backStack.last()

                // 转场方向：前进往里推，返回往后退。旧实现没有任何转场，
                // 页面是"啪"地换掉的 —— 用户说的"缺打开/返回界面的互交感"就是它。
                var forward by remember { mutableStateOf(true) }
                // 启动浮层：本次进程第一次组合时出现一次。
                var veil by remember { mutableStateOf(true) }

                fun push(route: Route) {
                    if (backStack.last() != route) {
                        forward = true
                        backStack.add(route)
                    }
                }
                fun pop() {
                    // 栈底 CHAT 不再弹出：在根页按返回才交给系统退出。
                    if (backStack.size > 1) {
                        forward = false
                        backStack.removeAt(backStack.lastIndex)
                    } else finish()
                }

                // BackHandler 注册在栈根。对话框/DropdownMenu/ModalBottomSheet 会注册
                // 更靠近焦点的 BackHandler 并先消费返回键关掉自己，不会触发这里的 pop。
                BackHandler { pop() }

                // AI 主动唤起内置浏览器：
                //   openRequest  —— browser 工具要一个能跑自动化的会话（压栈成全屏页）
                //   fullRequest  —— 用户在悬浮球/小窗上点了「全屏」
                // 🔴 压栈后必须把标志清掉：不清就会每 180ms 再压一层，用户按返回刚退出又被弹回来。
                LaunchedEffect(Unit) {
                    while (true) {
                        if (com.seltran.browser.BrowserHub.openRequest) {
                            com.seltran.browser.BrowserHub.openRequest = false
                            if (backStack.last() != Route.BROWSER) push(Route.BROWSER)
                        }
                        if (com.seltran.browser.BrowserHub.fullRequest) {
                            com.seltran.browser.BrowserHub.fullRequest = false
                            if (backStack.last() != Route.BROWSER) push(Route.BROWSER)
                        }
                        kotlinx.coroutines.delay(180)
                    }
                }

                // 系统 ACTION_VIEW（默认浏览器 / 外部链接）→ 内置浏览器。
                // openUrl 会置 openRequest，上面那条轮询负责把 BROWSER 页压栈。
                LaunchedEffect(pendingViewUrl.value) {
                    val u = pendingViewUrl.value
                    if (u != null) {
                        pendingViewUrl.value = null
                        com.seltran.browser.BrowserHub.openUrl(u)
                    }
                }

                val vm: ChatViewModel = viewModel(factory = ChatViewModelFactory(appContext, settings, chats))
                com.seltran.data.LinuxBridge.init(appContext)
                // 对话框「搜索来源」（网页搜索 / 内置浏览器 / 不搜索）的持久化状态
                com.seltran.data.SearchSource.init(appContext)
                // SeltranShell 引擎持有 applicationContext：工具分发入口没有 Context 参数，
                // 沿用 LinuxBridge 的既有约定，启动时注入一次。
                com.seltran.shell.kit.SeltranShellEngine.init(appContext)

                // 转场只做两件事：**位移一小段 + 淡入淡出**。
                // 不做全屏左右推（那是桌面 App 的语法，手机上读起来像"翻页"），
                // 位移只占屏宽 1/9，看的时候是"这一层浮上来"，不是"换了一张纸"。
                val ease = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
                Box(Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = current,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            // 浏览器页只做淡入淡出：它里面的 WebView 由常驻的悬浮层承载，
                            // 整页左右推会让那块画布和外壳错位，看起来像"页面在飘"。
                            if (initialState == Route.BROWSER || targetState == Route.BROWSER) {
                                fadeIn(tween(200, easing = ease)) togetherWith fadeOut(tween(160))
                            } else if (forward) {
                                (slideInHorizontally(tween(280, easing = ease)) { it / 9 } +
                                    fadeIn(tween(240, easing = ease))) togetherWith
                                    (slideOutHorizontally(tween(200)) { -it / 28 } +
                                        fadeOut(tween(160)))
                            } else {
                                (slideInHorizontally(tween(280, easing = ease)) { -it / 28 } +
                                    fadeIn(tween(240, easing = ease))) togetherWith
                                    (slideOutHorizontally(tween(240, easing = ease)) { it / 9 } +
                                        fadeOut(tween(180)))
                            }
                        },
                        label = "route",
                    ) { route ->
                        when (route) {
                            Route.TERMINAL -> TerminalScreen(onBack = { pop() })
                            Route.SHELL -> com.seltran.ui.screens.SeltranShellScreen(onBack = { pop() })
                            // 内置浏览器（系统 WebView 渲染 + 证书/网络能力）：用户可手动进，AI 也能通过
                            // browser 工具把它唤起并驱动 —— 同一实例，AI 操作的就是用户看到的页面。
                            Route.BROWSER -> com.seltran.browser.BrowserScreen(onClose = { pop() })
                            // 定时任务：到点提醒，带指令的任务直接在会话里让 AI 执行
                            Route.SCHEDULE -> com.seltran.auto.ui.ScheduleScreen(onClose = { pop() })
                            // 工作流：多节点图，可定时/事件触发，AI 也能 wf_create 生成
                            Route.WORKFLOW -> com.seltran.auto.ui.WorkflowScreen(onClose = { pop() })
                            // 工具箱：工具包运行器（插件 = 一个 App，AI 也能直接调它们的单元）
                            Route.KALEIDO -> com.seltran.kaleido.KaleidoHomeScreen(onClose = { pop() })
                            Route.PREFS -> ChatPrefsScreen(
                                config = vm.config,
                                vm = vm,
                                onSave = { vm.saveConfig(it) },
                                onBack = { pop() }
                            )
                            Route.SETTINGS -> SettingsScreen(
                                vm = vm,
                                onBack = { pop() },
                                onOpenPrefs = { push(Route.PREFS) }
                            )
                            Route.CHAT -> ChatScreen(
                                vm,
                                onOpenSettings = { push(Route.SETTINGS) },
                                onOpenPrefs = { push(Route.PREFS) },
                                onOpenTerminal = { push(Route.TERMINAL) },
                                onOpenSeltranShell = { push(Route.SHELL) },
                                onOpenBrowser = { push(Route.BROWSER) },
                                onOpenSchedule = { push(Route.SCHEDULE) },
                                onOpenWorkflow = { push(Route.WORKFLOW) },
                                onOpenKaleido = { push(Route.KALEIDO) },
                            )
                        }
                    }
                    // 浏览器悬浮层：全屏页 / 小窗 / 悬浮球共用的那**唯一一份** WebView 宿主，
                    // 摆在全界面最上层（在任何路由页面之上，因此收成球时聊天页照常可用）。
                    com.seltran.browser.BrowserOverlay()
                    // 启动浮层压在最上层，退场后自己摘掉
                    if (veil) {
                        com.seltran.ui.components.LaunchVeil { veil = false }
                    }
                }
                }
            }
        }
    }
}

class ChatViewModelFactory(
    private val appContext: android.content.Context,
    private val settings: SettingsStore,
    private val chats: ChatStore,
) : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        ChatViewModel(appContext, settings, chats) as T
}
