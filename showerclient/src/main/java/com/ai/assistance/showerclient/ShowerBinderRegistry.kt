package com.ai.assistance.showerclient

import android.os.IBinder
import com.ai.assistance.shower.IShowerService

/**
 * Global registry for the active Shower Binder service.
 *
 * Host apps should update this from their broadcast receiver when the
 * Shower server process publishes a new Binder.
 */
object ShowerBinderRegistry {

    private const val TAG = "ShowerBinderRegistry"

    @Volatile
    private var service: IShowerService? = null

    /**
     * 收到握手广播的次数（诊断用）。
     *
     * 0 = 服务端发出的广播根本没有到达接收端（action 不匹配 / 被系统拦）；
     * >0 但 hasAliveService()=false = 广播到了，但里面的 Binder 已经死了。
     * 这两类失败的修法完全不同，所以必须能分开看到。
     */
    @Volatile
    var receiveCount: Int = 0
        private set

    fun noteReceive() {
        receiveCount++
        ShowerLog.d(TAG, "handoff broadcast received, count=$receiveCount")
    }

    fun setService(newService: IShowerService?) {
        service = newService
        val alive = newService?.asBinder()?.isBinderAlive == true
        ShowerLog.d(TAG, "setService: service=$newService alive=$alive")
    }

    fun getService(): IShowerService? = service

    fun hasAliveService(): Boolean {
        val binder: IBinder? = service?.asBinder()
        val alive = binder?.isBinderAlive == true
        ShowerLog.d(TAG, "hasAliveService: binder=$binder alive=$alive")
        return alive
    }
}
