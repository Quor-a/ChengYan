package com.chengyan.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import com.chengyan.app.data.ChatStore
import com.chengyan.app.data.SettingsStore
import com.chengyan.app.ui.ChatViewModel
import com.chengyan.app.ui.screens.ChatPrefsScreen
import com.chengyan.app.ui.screens.ChatScreen
import com.chengyan.app.ui.screens.SettingsScreen
import com.chengyan.app.ui.screens.TerminalScreen
import com.chengyan.app.ui.theme.ChengYanTheme

/** 界面栈节点：根页 chat 永远在栈底，其余逐层压入/弹出。 */
private enum class Route { CHAT, SETTINGS, PREFS, TERMINAL }

class MainActivity : ComponentActivity() {

    /**
     * 回前台：虚拟屏悬浮窗让位（对齐 ZorvAI `VdisplayFloat.hide()`）。
     *
     * 为什么放在 onStart 而不是 onResume：虚拟屏浮窗是**系统级**窗口，回前台后用户看的是
     * App 自己的界面，浮窗压在上面会挡住对话。设置页里要看画面有自己的查看器。
     * pinned（用户手动「立即显示」）时 [VScreenFloat.hide] 内部直接返回，不会误隐。
     */
    override fun onStart() {
        super.onStart()
        runCatching { com.chengyan.app.net.VScreenFloat.hide() }
    }

    /**
     * 退到后台：把虚拟屏画面浮到桌面上（对齐 ZorvAI `VdisplayFloat.show()`）。
     *
     * 这正是用户说的「后台虚拟屏」——AI 在后台操作那块屏，用户随时能看见它在干什么。
     * 开关关闭 / 无悬浮窗权限 / 根本没有虚拟屏时 fail-closed 返回 false，不抛错也不假装显示。
     */
    override fun onStop() {
        runCatching { com.chengyan.app.net.VScreenFloat.show(this) }
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 🔴 onDestroy 在转屏/深色模式/窗口尺寸变化（Activity 重建）时也会触发：
        //    无 isFinishing 判断会把正在跑的终端会话整组 SIGKILL。
        if (!isFinishing) return
        // 真退出：先摘掉悬浮窗（WindowManager 里残留 overlay 会泄漏到桌面）
        runCatching { com.chengyan.app.net.VScreenFloat.destroy() }
        // App 退出：整组强杀 proot/ash + 孤儿清扫，杜绝终端运行时进程泄漏（load 累积根因）。
        // destroyForcibly 阻塞最多 3s，放后台线程避免阻塞主线程销毁流程。
        java.util.concurrent.Executors.newSingleThreadExecutor().execute {
            runCatching { com.chengyan.app.data.LinuxBridge.shutdown() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = SettingsStore(this)
        val chats = ChatStore(this)
        val appContext = applicationContext
        setContent {
            ChengYanTheme {
                // 单一界面栈：系统返回键 / 返回手势只 pop 一层，绝不直接 finish Activity。
                // 旧实现用三个独立 boolean 且无 BackHandler → 返回直接回桌面（严重 bug）。
                val backStack = remember { mutableStateListOf(Route.CHAT) }
                val current = backStack.last()

                fun push(route: Route) {
                    if (backStack.last() != route) backStack.add(route)
                }
                fun pop() {
                    // 栈底 CHAT 不再弹出：在根页按返回才交给系统退出。
                    if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                    else finish()
                }

                // BackHandler 注册在栈根。对话框/DropdownMenu/ModalBottomSheet 会注册
                // 更靠近焦点的 BackHandler 并先消费返回键关掉自己，不会触发这里的 pop。
                BackHandler { pop() }

                val vm: ChatViewModel = viewModel(factory = ChatViewModelFactory(appContext, settings, chats))
                com.chengyan.app.data.LinuxBridge.init(appContext)

                when (current) {
                    Route.TERMINAL -> TerminalScreen(onBack = { pop() })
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
                        onOpenTerminal = { push(Route.TERMINAL) }
                    )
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
