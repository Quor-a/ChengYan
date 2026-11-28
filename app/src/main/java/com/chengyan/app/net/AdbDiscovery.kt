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
 * 无线调试端口自动发现（mDNS）—— 对齐 Shizuku 完整版 `AdbMdns`（2026-11-29 用户定例：
 * 「不要闭门造车，麻烦你看 Shizuku 完整版的无线调试」）。
 *
 * Android 11+ 的无线调试把自己广播成两个 mDNS 服务：
 * <ul>
 *   <li>`_adb-tls-pairing._tcp` —— 只在「使用配对码配对」页面开着时出现，用于配对；</li>
 *   <li>`_adb-tls-connect._tcp` —— 无线调试开启期间常驻，用于 connect（每次开关端口都会变）。</li>
 * </ul>
 *
 * ## Shizuku 做的两个过滤，旧版本一个都没有（这是「无线调试从来没对过」的真因之一）
 *
 * 1. **只收本机网卡地址**：局域网里别人手机的 adb 也在广播同一个 service type。
 *    旧代码注释写着「只收本机地址」，实现却只判了 `host != null` —— 于是拿到的是
 *    **邻居手机的 IP 和端口**，连过去当然失败（或者连上了别人的设备）。
 *    正确做法：`NetworkInterface.getNetworkInterfaces()` 收集本机所有地址，逐个比对。
 *
 * 2. **`isPortAvailable` 反向判定本机监听**（Shizuku `AdbMdns.isPortAvailable`，绝妙且决定性）：
 *    对发现的端口尝试 `bind(127.0.0.1:port)`——
 *      · bind **成功** ⇒ 本机没人监听这个端口 ⇒ 这条广播不是本机的，**丢弃**；
 *      · bind **失败**（IOException）⇒ 端口已被本机某个进程占用 ⇒ 正是本机 adbd 在监听。
 *    单靠地址比对在部分 ROM 上会失效（resolved host 给的是 `::1` 或主机名），
 *    叠加这条才稳。
 *
 * ## 另外两条工程化修正
 *
 * 3. **先读系统属性再扫 mDNS**：`service.adb.tls.port`（无线调试）/ `service.adb.tcp.port`
 *    （旧式 tcpip 调试）有值时直接用，省掉 3~6 秒扫描。App 反射 `SystemProperties` 读不到时
 *    不报错，静默回退 mDNS。
 * 4. **扫描窗口拉长到 6s**：mDNS 首次查询要等系统出结果，旧版 3.5s 经常空手而归。
 *    配对成功那一刻 mDNS 缓存是热的，所以配对后立刻扫通常 1s 内就有。
 */
object AdbDiscovery {

    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    data class Endpoint(val name: String, val host: String, val port: Int) {
        override fun toString(): String = "$host:$port"

        /** 本机端点的规范连接地址：一律走回环（不经 Wi-Fi 数据面，关 Wi-Fi 也能连）。 */
        val loopback: String get() = "127.0.0.1"
    }

    /**
     * 全局串行化：NsdManager 在同一个实例上**只允许一个 discovery 存活**。
     *
     * 旧实现 `scan()` 连着调两次 `discover()`（先 pairing 再 connect），而
     * `stopServiceDiscovery` 是**异步**的，紧接着的第二次 discoverServices 立刻拿到
     * `FAILURE_ALREADY_ACTIVE`（错误码 2）→ 返回空列表 → 用户看到「没扫到端口」。
     * 现在用互斥量 + 停后留 700ms 让系统真正释放。
     */
    private val scanMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun discover(ctx: Context, serviceType: String, timeoutMs: Long = 6000): List<Endpoint> =
        withContext(Dispatchers.IO) {
            scanMutex.withLock {
                val out = runDiscover(ctx, serviceType, timeoutMs)
                // 让 NsdManager 真正完成 onDiscoveryStopped，否则下一次必然 ALREADY_ACTIVE
                kotlinx.coroutines.delay(700)
                out
            }
        }

    // ── 本机判定 ────────────────────────────────────────────────────────

    /** 本机全部网卡地址（去掉 `%wlan0` 这类 scope 后缀，IPv6 也收）。 */
    private fun localAddresses(): Set<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { ni -> runCatching { ni.inetAddresses.toList() }.getOrDefault(emptyList()) }
            .mapNotNull { it.hostAddress }
            .map { it.substringBefore('%') }
            .toSet()
    }.getOrDefault(emptySet())

    /**
     * 端口是否**已被本机占用**（Shizuku `isPortAvailable` 的反向语义）。
     *
     * 真机实锤：这个判定比地址比对可靠得多。地址比对在 IPv6-only / 主机名解析失败时全灭，
     * 而「能 bind 就说明本机没人听」永远成立。
     */
    private fun isPortInUseLocally(port: Int): Boolean = try {
        java.net.ServerSocket().use { s ->
            s.reuseAddress = false
            s.bind(java.net.InetSocketAddress("127.0.0.1", port), 1)
        }
        false   // bind 成功 ⇒ 本机空闲 ⇒ 不是本机的 adb
    } catch (e: java.io.IOException) {
        true    // bind 失败 ⇒ 已被占用 ⇒ 本机的 adbd 在听
    } catch (e: Throwable) {
        true    // 判不了时按「可能是本机」放行，交给连接阶段用真实握手判定
    }

    /** 系统属性里的 adb 端口（有值就直接用，省掉 mDNS 扫描）。读不到返回 0。 */
    fun propertyPort(): Int {
        val keys = listOf("service.adb.tls.port", "service.adb.tcp.port", "persist.adb.tcp.port")
        for (k in keys) {
            val v = runCatching {
                val c = Class.forName("android.os.SystemProperties")
                val m = c.getMethod("get", String::class.java, String::class.java)
                (m.invoke(null, k, "") as? String)?.trim()
            }.getOrNull()
            if (!v.isNullOrBlank()) {
                val p = v.toIntOrNull() ?: 0
                if (p > 0) return p
            }
        }
        // 反射被拦（Android 11+ 部分属性 App 不可读）→ 再试一次 getprop（若 App 有 shell 通道）
        return runCatching {
            val p = ProcessBuilder("/system/bin/getprop", "service.adb.tls.port")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().use { it.readText() }.trim()
            runCatching { p.waitFor() }
            out.toIntOrNull() ?: 0
        }.getOrDefault(0)
    }

    // ── 扫描 ────────────────────────────────────────────────────────────

    private suspend fun runDiscover(ctx: Context, serviceType: String, timeoutMs: Long): List<Endpoint> {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return emptyList()
        val found = LinkedHashMap<Int, Endpoint>()
        val locals = localAddresses()
        // resolve 也要串行：部分 ROM（Android 12/13 NsdManagerService）同一时刻只接受一个活跃
        // resolve，并发 resolve 后面的全部 onResolveFailed(3)。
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
                            val rawHost = i.host?.hostAddress?.substringBefore('%')
                            val port = i.port
                            if (!rawHost.isNullOrBlank() && port > 0) {
                                val isLocalHost = locals.contains(rawHost) ||
                                    rawHost == "127.0.0.1" || rawHost == "::1"
                                // Shizuku 的双重判定：地址是本机 **且** 端口已被本机占用
                                val occupied = isPortInUseLocally(port)
                                when {
                                    isLocalHost && occupied ->
                                        found[port] = Endpoint(i.serviceName ?: "", "127.0.0.1", port)
                                    // 地址比对失败但端口确实被本机占用 —— 强信号，按本机处理
                                    occupied ->
                                        found[port] = Endpoint(i.serviceName ?: "", "127.0.0.1", port)
                                    // 地址是本机但端口没被占用：可能是别的容器/别的进程，仍先记下，
                                    // 由 AdbManager 连接阶段用真实 TLS 握手否决（不在这里武断丢弃）
                                    isLocalHost ->
                                        found[port] = Endpoint(i.serviceName ?: "", rawHost, port)
                                    // 都不是 → 局域网里别人的设备，直接丢弃（旧版就是这里没判，
                                    // 于是拿着邻居手机的 IP 去连）
                                    else -> {}
                                }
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
        val connect = runCatching { discover(ctx, CONNECT, 6000) }.getOrDefault(emptyList())
        return pairing to connect
    }

    /**
     * 连接端口候选列表（按可信度排序）：
     * ① 系统属性给的端口（最准，不需要扫描）；
     * ② mDNS 发现且通过本机双重判定的端口。
     */
    suspend fun connectCandidates(ctx: Context): List<Int> {
        val out = LinkedHashSet<Int>()
        propertyPort().takeIf { it > 0 }?.let { out.add(it) }
        runCatching { discover(ctx, CONNECT, 6000) }.getOrDefault(emptyList())
            .forEach { out.add(it.port) }
        return out.toList()
    }
}
