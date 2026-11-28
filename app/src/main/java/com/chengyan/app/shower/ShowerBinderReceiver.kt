package com.chengyan.app.shower

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.ai.assistance.shower.IShowerService
import com.ai.assistance.shower.ShowerBinderContainer
import com.ai.assistance.showerclient.ShowerBinderRegistry

/**
 * 接收 Shower 服务进程通过广播回传的 Binder（移植自 ZorvAI `ShowerBinderReceiver`）。
 *
 * 服务端是 `shower-server.jar` 里独立跑的 `app_process` 进程，它不通过 ServiceManager
 * 注册服务（`Skip ServiceManager.addService by design (Shizuku-style binder handoff)`），
 * 而是把 `IShowerService` 的 Binder 装进 [ShowerBinderContainer] 用广播发回来。
 * 所以这个 Receiver 是**唯一**的握手入口，缺了它客户端永远拿不到服务。
 *
 * ⚠️ action 兼容：jar 内部硬编码的是上游包名 `com.ai.assistance.operit.action.SHOWER_BINDER_READY`
 * （实测扫 jar 的 classes.dex 字符串池只有这一个 ACTION）。ZorvAI 自己 manifest 注册的是
 * `...calw.os.action...`，两边对不上就永远收不到 —— 这里把三个都收，保证任何一边发来都能接。
 */
class ShowerBinderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ACTIONS) return

        val container: ShowerBinderContainer? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_BINDER_CONTAINER, ShowerBinderContainer::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_BINDER_CONTAINER)
        }
        val binder = container?.binder
        val service = binder?.let { IShowerService.Stub.asInterface(it) }
        val alive = service?.asBinder()?.isBinderAlive == true
        Log.d(TAG, "onReceive: action=$action service=$service alive=$alive")
        ShowerBinderRegistry.setService(service)
    }

    companion object {
        private const val TAG = "ShowerBinderReceiver"
        const val EXTRA_BINDER_CONTAINER = "binder_container"

        /** jar 实际发出的（上游 Operit 品牌名，未随去品牌化改动）。 */
        const val ACTION_SHOWER_BINDER_READY_LEGACY = "com.ai.assistance.operit.action.SHOWER_BINDER_READY"

        /** 本 App 自己的（manifest 里注册，便于日后替换成自编译 jar）。 */
        const val ACTION_SHOWER_BINDER_READY = "com.chengyan.app.action.SHOWER_BINDER_READY"

        private val ACTIONS = setOf(
            ACTION_SHOWER_BINDER_READY_LEGACY,
            ACTION_SHOWER_BINDER_READY,
        )
    }
}
