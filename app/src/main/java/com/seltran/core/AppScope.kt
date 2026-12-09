package com.seltran.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 进程级作用域（不随界面销毁）。
 *
 * ## 为什么需要它
 * 对话框里的一轮 Agent 任务以前挂在 `viewModelScope` 上 —— 用户一切后台、系统回收
 * Activity，ViewModel 被 `onCleared()` 清理，协程取消，跑到一半的多步任务直接报废。
 * 这正是用户说的「现在所有功能都是被动的，我一切走它就停了」。
 *
 * 现在**回合本身**跑在这里，界面只是"观察者"：界面没了，任务继续；界面回来，
 * 从 ChatStore 读到已经写进去的内容。真正把进程拉住的是 `KeepAliveService`
 * （START_STICKY + 常驻通知 + WAKE_LOCK），这里只负责"不主动取消"。
 *
 * ## 边界
 * · 这里只放**用户已经发起、且必须跑完**的工作（一轮对话/工具链）。
 * · 不要往这里塞定时任务、轮询 —— 那些属于 `Proactive` / `HookEngine` / `Autonomous`，
 *   各自有自己的作用域与生命周期。
 * · 进程被杀时这里的东西也一起消失，能续跑的前提是"已经落盘"，
 *   所以长任务每轮都会 persist（见 ChatViewModel）。
 */
object AppScope {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)

    /** 主线程作用域（改 Compose 状态、调 WebView 必须用它）。 */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch { block() }

    /** IO 作用域（落盘、网络）。 */
    fun io(block: suspend CoroutineScope.() -> Unit): Job =
        scope.launch(Dispatchers.IO) { block() }

    fun isActive(): Boolean = job.isActive
}
