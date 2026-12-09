package com.seltran.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Seltran Linux 桥（兼容层）：对外 API 保持不变（终端 UI 与 linux 工具都依赖它），
 * 内部切到 [TtyBridge] —— proot 承载自己交叉编译的 aarch64 用户空间。
 */
object LinuxBridge {

    data class State(
        val busy: Boolean = false,
        val exit: Int? = null,
        val output: String = "",
        val outputLen: Int = 0,
    )

    private val _flow = MutableStateFlow(State())
    val stateFlow: StateFlow<State> get() = _flow

    val lastError: String get() = TtyBridge.lastError

    private var appCtx: android.content.Context? = null

    fun init(appContext: android.content.Context) {
        appCtx = appContext.applicationContext
        TtyBridge.init(appContext)
    }

    /** 供 NativeLib 诊断 nativeLibraryDir 用。 */
    fun appContext(): android.content.Context? = appCtx

    fun ensure(): Long = TtyBridge.ensure()

    fun run(cmd: String): Long = TtyBridge.run(cmd)

    /** poll 同时刷新 Compose 可观察的 StateFlow。
     *  🔴 只在内容真变化时更新：每 150ms 无条件发新 State 会让 Compose 反复重组，
     *  终端空闲时也在刷，真机触摸即 ANR。State 是 data class，equals 会比较 output 全文，
     *  但 output 相同 + busy/exit 相同时直接跳过，避免大字符串比较之外的重组开销。 */
    fun poll(): State {
        val p = TtyBridge.poll()
        val prev = _flow.value
        // 🔴 先做引用相等（可见缓存未变时是同一 String 实例，零成本），
        //    避免每 150ms 对最长 384KB 的输出做全文 equals。
        if (prev.busy == p.busy && prev.exit == p.exit &&
            prev.outputLen == p.outputLen &&
            (prev.output === p.output || prev.output == p.output)) {
            return prev
        }
        val s = State(p.busy, p.exit, p.output, p.outputLen)
        _flow.value = s
        return s
    }

    fun current(): State = poll()

    fun restart(): Boolean = TtyBridge.restart().also { poll() }

    /** App 退出回收：强杀终端运行时进程组 + 孤儿清扫（MainActivity.onDestroy 调用）。 */
    fun shutdown() = TtyBridge.shutdown()

    /** ^C：真 PTY 线路规程发 SIGINT 给前台进程组（比整机重建更正确）。 */
    fun interrupt() = TtyBridge.interrupt()

    fun diag(): String = TtyBridge.diag()

    fun diagHeap(): String = "heap diagnostics n/a (proot runtime)"

    fun nativeLastError(): String = TtyBridge.lastError

    fun nativeLogTail(max: Int = 8192): String = "native log n/a (proot runtime)"

    fun nativeInfo(): String = TtyBridge.diag()
}
