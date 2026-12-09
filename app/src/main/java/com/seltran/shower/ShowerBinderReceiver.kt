package com.seltran.shower

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.ai.assistance.shower.IShowerService
import com.ai.assistance.shower.ShowerBinderContainer
import com.ai.assistance.showerclient.ShowerBinderRegistry

/**
 * 接收 Shower 服务进程通过广播回传的 Binder（移植自 上游 `ShowerBinderReceiver`）。
 *
 * 服务端是 `shower-server.jar` 里独立跑的 `app_process` 进程，它不通过 ServiceManager
 * 注册服务（`Skip ServiceManager.addService by design (Shizuku-style binder handoff)`），
 * 而是把 `IShowerService` 的 Binder 装进 [ShowerBinderContainer] 用广播发回来。
 * 所以这个 Receiver 是**唯一**的握手入口，缺了它客户端永远拿不到服务。
 *
 * ⚠️ action：jar 的 classes.dex 字符串池里只有一个 SHOWER_BINDER_READY，
 * 就是 `com.ai.assistance.operit.action.SHOWER_BINDER_READY`。那是预编译件里的协议常量，
 * 不是品牌，不能跟着改名改（dex 的 string_ids 有排序约束、字节码按索引引用字符串）。
 * 详见 [ACTION_FROM_JAR] 的注释。
 */
class ShowerBinderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ACTIONS) return
        ShowerBinderRegistry.noteReceive()

        val container: ShowerBinderContainer? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_BINDER_CONTAINER, ShowerBinderContainer::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_BINDER_CONTAINER)
        }
        val binder = container?.binder
        val service = binder?.let { IShowerService.Stub.asInterface(it) }
        val alive = service?.asBinder()?.isBinderAlive == true
        Log.d(TAG, "onReceive: action=$action binder=$binder alive=$alive")
        ShowerBinderRegistry.setService(service)
    }

    companion object {
        private const val TAG = "ShowerBinderReceiver"
        const val EXTRA_BINDER_CONTAINER = "binder_container"

        /**
         * jar 实际发出的 action —— **预编译件内部的协议常量，不是品牌**。
         *
         * `shower-server.jar` 是预编译件，语料写在其 dex 的字符串表里；dex 的 string_ids
         * 必须按 UTF-16 排序、且字节码全按索引引用字符串，改一个字符就要重排并重写全部索引
         * （等于重建 dex）。所以只能由接收端去匹配发送端。
         * 上一轮「品牌改名」把这行也替换成了 seltran.*，发送方与接收方差一个字符串，
         * Binder 永远收不到 —— 后台虚拟屏就停在「未创建」。
         */
        const val ACTION_FROM_JAR = "com.ai.assistance.operit.action.SHOWER_BINDER_READY"

        /** 本 App 自己的（manifest 里同样注册，便于日后替换成自编译 jar）。 */
        const val ACTION_SHOWER_BINDER_READY = "com.seltran.action.SHOWER_BINDER_READY"

        private val ACTIONS = setOf(
            ACTION_FROM_JAR,
            ACTION_SHOWER_BINDER_READY,
        )
    }
}
