package com.seltran.mo.net.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 用系统 mDNS（NsdManager）找 adbd 公布的服务端口（移植自 seltran 的 NsdAdbServiceFinder）。
 * 同一服务可能查到好几条（关了又开无线调试后，旧记录可能还留在 mDNS 里，新的改名带上序号），
 * 全部交出，先查到的在前，由调用方挨个试。
 */
class NsdAdbServiceFinder(private val context: Context) {

    /** 找本机 adbd 公布的服务端口;找不到(超时)返回空列表。 */
    fun findPorts(serviceType: String, timeoutMs: Long): List<Int> {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return emptyList()
        val found = CopyOnWriteArrayList<Int>()
        val latch = CountDownLatch(1)

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                // 只收 adb 的 TLS 服务类型；端口在 resolve 后才有
                if (!serviceInfo.serviceType.contains(serviceType.removePrefix("."))) return
                val resolveListener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val p = info.port
                        if (p in 1..65535 && !found.contains(p)) found.add(p)
                    }
                }
                runCatching { nsd.resolveService(serviceInfo, resolveListener) }
            }
        }

        return try {
            runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
                .onFailure { latch.countDown() }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            runCatching { nsd.stopServiceDiscovery(listener) }
            found.toList()
        } catch (t: Throwable) {
            Log.w(TAG, "mDNS 查找失败: ${t.message}")
            emptyList()
        }
    }

    companion object {
        private const val TAG = "NsdAdbServiceFinder"
    }
}
