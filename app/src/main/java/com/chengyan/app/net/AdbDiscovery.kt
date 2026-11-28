package com.chengyan.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 无线调试端口自动发现（mDNS）—— 免掉「手抄配对端口 / 连接端口」这一步。
 *
 * Android 11+ 的无线调试会把自己广播成两个 mDNS 服务：
 * <ul>
 *   <li>`_adb-tls-pairing._tcp` —— 打开「使用配对码配对」页面时才出现，端口用于配对；</li>
 *   <li>`_adb-tls-connect._tcp` —— 无线调试开启期间常驻，端口用于 connect（每次开关会变）。</li>
 * </ul>
 * 官方 `adb pair` / `adb connect` 就是先靠 mDNS 找到这两个端口；本机自连同理，
 * 只是把「电脑扫描」换成「手机自己扫描」。
 */
object AdbDiscovery {

    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    data class Endpoint(val name: String, val host: String, val port: Int) {
        override fun toString(): String = "$host:$port"
    }

    /**
     * 扫描指定类型的服务（阻塞到超时，需后台线程）。
     * 同一端口去重；优先返回 IPv4 字面地址（部分 ROM 只给主机名，连不上）。
     */
    suspend fun discover(ctx: Context, serviceType: String, timeoutMs: Long = 4000): List<Endpoint> =
        withContext(Dispatchers.IO) {
            val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return@withContext emptyList()
            val found = LinkedHashMap<Int, Endpoint>()
            var listener: NsdManager.DiscoveryListener? = null

            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Unit> { cont ->
                    listener = object : NsdManager.DiscoveryListener {
                        override fun onStartDiscoveryFailed(t: String?, e: Int) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onStopDiscoveryFailed(t: String?, e: Int) {}

                        override fun onDiscoveryStarted(t: String?) {}

                        override fun onDiscoveryStopped(t: String?) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onServiceFound(info: NsdServiceInfo) {
                            // resolve 才是真正的 host:port；这里必须用另一个 listener
                            runCatching {
                                nsd.resolveService(info, object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(i: NsdServiceInfo?, e: Int) {}
                                    override fun onServiceResolved(i: NsdServiceInfo) {
                                        val h = i.host?.hostAddress ?: return
                                        if (i.port > 0) found[i.port] = Endpoint(i.serviceName ?: "", h, i.port)
                                    }
                                })
                            }
                        }

                        override fun onServiceLost(info: NsdServiceInfo) {}
                    }
                    runCatching {
                        @Suppress("DEPRECATION")
                        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                    }.onFailure { if (cont.isActive) cont.resume(Unit) }
                }
            }
            runCatching { listener?.let { nsd.stopServiceDiscovery(it) } }
            found.values.toList()
        }

    /** 一次拿齐配对端口与连接端口（配对页开着时才有 pairing 端口）。 */
    suspend fun scan(ctx: Context): Pair<List<Endpoint>, List<Endpoint>> {
        val pairing = runCatching { discover(ctx, PAIRING, 3500) }.getOrDefault(emptyList())
        val connect = runCatching { discover(ctx, CONNECT, 3500) }.getOrDefault(emptyList())
        return pairing to connect
    }
}
