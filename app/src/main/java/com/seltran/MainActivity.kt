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
private enum class Route { CHAT, SETTINGS, PREFS, TERMINAL, SHELL }

class MainActivity : ComponentActivity() {

    /**
     * 回前台 / 退后台：悬浮窗的生命周期**不跟着 Activity 走**。
     *
     * 上游 的虚拟屏悬浮窗是 WindowManager 上的系统级窗口，由 Shower 服务进程的画面对应，
     * 建屏后一直存在，直到用户点 ✕（销毁虚拟屏）或 App 进程结束。所以这里不隐藏也不显示，
     * 避免"切回 App 悬浮窗就消失"这种与 上游 不一致的行为。
     */
    override fun onStart() {
        super.onStart()
    }

    /**
     * 退到后台：把虚拟屏画面浮到桌面上（对齐 上游 `VdisplayFloat.show()`）。
     *
     * 这正是用户说的「后台虚拟屏」——AI 在后台操作那块屏，用户随时能看见它在干什么。
     * 开关关闭 / 无悬浮窗权限 / 根本没有虚拟屏时 fail-closed 返回 false，不抛错也不假装显示。
     */
    override fun onStop() {
        super.onStop()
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

                val vm: ChatViewModel = viewModel(factory = ChatViewModelFactory(appContext, settings, chats))
                com.seltran.data.LinuxBridge.init(appContext)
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
                            if (forward) {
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
                            Route.PREFS -> ChatPrefsScreen(
                                config = vm.config,
                                vm = vm,
                                onSave = { vm.saveConfig(it) },
                                onBack = { pop() }
                            )
                            Route.SETTINGS -> SettingsScreen(
                                config = vm.config,
                                vm = vm,
                                onSave = { vm.saveConfig(it) },
                                onBack = { pop() },
                                onOpenPrefs = { push(Route.PREFS) }
                            )
                            Route.CHAT -> ChatScreen(
                                vm,
                                onOpenSettings = { push(Route.SETTINGS) },
                                onOpenPrefs = { push(Route.PREFS) },
                                onOpenTerminal = { push(Route.TERMINAL) },
                                onOpenSeltranShell = { push(Route.SHELL) }
                            )
                        }
                    }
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
