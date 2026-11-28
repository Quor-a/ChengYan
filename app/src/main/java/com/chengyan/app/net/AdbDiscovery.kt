package com.chengyan.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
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
    /**
     * 全局串行化：NsdManager 在同一个实例上**只允许一个 discovery 存活**。
     *
     * 旧实现 `scan()` 里连着调两次 `discover()`（先 pairing 再 connect），第一次
     * `stopServiceDiscovery` 是**异步**的，紧接着的第二次 discoverServices 会立刻拿到
     * `FAILURE_ALREADY_ACTIVE`（错误码 2）→ 直接返回空列表 → 用户看到「没扫到端口」。
     * 这就是「无线调试老是闭门造车」里最典型的一条：不是协议不对，是扫描互相打架。
     * 现在用互斥量 + 停后留 700ms 让系统真正释放。
     */
    private val scanMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun discover(ctx: Context, serviceType: String, timeoutMs: Long = 4000): List<Endpoint> =
        withContext(Dispatchers.IO) {
            scanMutex.withLock {
                val out = runDiscover(ctx, serviceType, timeoutMs)
                // 让 NsdManager 真正完成 onDiscoveryStopped，否则下一次必然 ALREADY_ACTIVE
                kotlinx.coroutines.delay(700)
                out
            }
        }

    private suspend fun runDiscover(ctx: Context, serviceType: String, timeoutMs: Long): List<Endpoint> {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return emptyList()
        val found = LinkedHashMap<Int, Endpoint>()
        // 🔴 resolve 也要串行：部分 ROM（Android 12/13 的 NsdManagerService）同一时刻只接受
        //    一个活跃 resolve，并发 resolve 后面的全部 onResolveFailed(3)。
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        lateinit var pump: () -> Unit
        pump = {
            if (!resolving && pending.isNotEmpty()) {
                val info = pending.removeFirst()
                resolving = true
                runCatching {
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo?, e: Int) {
                            resolving = false
                            pump()
                        }

                        override fun onServiceResolved(i: NsdServiceInfo) {
                            resolving = false
                            val h = i.host?.hostAddress
                            // 只收本机地址（无线调试端口只在本机有意义；局域网里可能有别人的手机）
                            if (!h.isNullOrBlank() && i.port > 0) {
                                found[i.port] = Endpoint(i.serviceName ?: "", h, i.port)
                            }
                            pump()
                        }
                    })
                }.onFailure { resolving = false }
            }
        }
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
                        pending.addLast(info)
                        pump()
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {}
                }
                runCatching {
                    nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                }.onFailure { if (cont.isActive) cont.resume(Unit) }
            }
        }
        runCatching { listener?.let { nsd.stopServiceDiscovery(it) } }
        return found.values.toList()
    }

    /** 一次拿齐配对端口与连接端口（配对页开着时才有 pairing 端口）。 */
    suspend fun scan(ctx: Context): Pair<List<Endpoint>, List<Endpoint>> {
        val pairing = runCatching { discover(ctx, PAIRING, 3500) }.getOrDefault(emptyList())
        val connect = runCatching { discover(ctx, CONNECT, 3500) }.getOrDefault(emptyList())
        return pairing to connect
    }
}
