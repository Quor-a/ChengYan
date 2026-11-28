package com.chengyan.app.net.connector

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 连接器页全局事件桥（完整移植自 ZorvAI QuroConnectorLauncher，去品牌化）。
 *
 * 为什么存在：ChatScreen 方法体逼近 JVM 64KB 上限，不能往里加任何「打开连接器」
 * 的状态/分支。所以连接器页的开关状态放在设置层内部自管理，外部入口
 * （AI 命令、设置项）一律走本桥 open() 通知。
 *
 * 用法：
 * ```
 * ConnectorLauncher.open()                       // 任意线程可调
 * // UI 侧 collect ConnectorLauncher.event 并 consume() 防重复响应
 * ```
 */
object ConnectorLauncher {

    /** 打开请求载荷（保留扩展位：未来可带定位到某个连接器的 id）。 */
    data class OpenRequest(val connectorId: String? = null)

    private val _event = MutableStateFlow<OpenRequest?>(null)

    /** UI 侧 collect 这个流；收到后调 [consume] 防重复响应。 */
    val event: StateFlow<OpenRequest?> = _event

    /** 请求打开连接器页（任意线程可调）。 */
    fun open(connectorId: String? = null) {
        _event.value = OpenRequest(connectorId)
    }

    /** UI 响应后消费，防重组重复打开。 */
    fun consume() {
        _event.value = null
    }
}
