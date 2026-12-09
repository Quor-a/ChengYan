package com.seltran.auto

import android.content.Context

/**
 * 自动化模块（定时任务 + 工作流）的**唯一初始化入口**。
 * 为什么要有它：这套东西有两个"被系统叫醒"的入口 —— 闹钟广播、开机广播。
 * 那时 `Application.onCreate` 可能已经跑过、也可能没跑（进程刚被拉起），
 * 各个 Repository 的 `lateinit file` 还是空的。所以：
 * - `Application.onCreate` 调 [init]，正常情况一次到位；
 * - 每个 Receiver 在动手前也调 [init]（幂等），保证「进程没跑过就收到广播」时不会
 *   在 `WorkflowRepository.getAll()` 上抛 `UninitializedPropertyAccessException`。
 */
object AutomationBoot {

    @Volatile
    private var initialized = false
    private val lock = Any()

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            runCatching { com.seltran.auto.wf.data.WorkflowRepository.init(c) }
            runCatching { com.seltran.auto.wf.data.NotesRepository.init(c) }
            runCatching { com.seltran.auto.wf.data.RunStore.init(c) }
            runCatching { com.seltran.auto.wf.executor.WorkflowEngine.init(c) }
            runCatching { com.seltran.auto.wf.platform.Device.ensureChannel(c) }
            // 定时任务：渠道 + 重新排程（进程重启后闹钟全丢，必须重排）
            runCatching { com.seltran.auto.schedule.AutomationScheduler.ensureChannel(c) }
            runCatching { com.seltran.auto.schedule.AutomationScheduler.scheduleAll(c) }
            // 工作流的定时/事件触发
            runCatching {
                val te = com.seltran.auto.wf.trigger.TriggerEngine
                te.ensureInit(c)
                te.armAll()
            }
            // 首次启动播种示例模板（按固定 id 合并，重复调用幂等）
            runCatching {
                if (com.seltran.auto.wf.data.WorkflowRepository.getAll().none { it.id.startsWith("tpl-") }) {
                    com.seltran.auto.wf.data.model.Templates.seed()
                }
            }
            initialized = true
        }
    }
}
