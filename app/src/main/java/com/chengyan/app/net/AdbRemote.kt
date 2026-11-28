package com.chengyan.app.net

import android.content.Context
import com.chengyan.app.ChengYanApp
import com.chengyan.app.net.adb.AdbClient
import com.chengyan.app.net.adb.AdbKeys
import com.chengyan.app.net.adb.AdbPairClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 远程设备 ADB 连接池 —— 「控制**被连接的**设备」。
 *
 * 与 [AdbManager] 的分工：
 * · [AdbManager]   = 连**本机自己**的无线调试端口，把权限固化给本 App（starter）；
 * · [AdbRemote]    = 连**局域网里另一台**开了无线调试的手机/平板/电视/模拟器，
 *                    用同一套 ADB 协议在对方设备上执行 shell、装应用、启 Activity。
 *
 * 两者共用同一份 ADB 密钥（[AdbKeys]）与同一个 [AdbClient] 实现，
 * 差别只是目标地址与是否做权限固化（远程设备**不**固化，也不该固化——那是别人的设备）。
 *
 * 使用前提：对方设备打开「开发者选项 › 无线调试」，然后用 [pair] 配一次对（6 位码），
 * 之后 [connect] 即可；同一个局域网内也可直接用 USB 数据线走 [UsbAdbManager]。
 */
object AdbRemote {

    private const val PREF = "adb_remote_targets"

    data class Target(val label: String, val host: String, val port: Int, val note: String = "")

    private val pool = LinkedHashMap<String, AdbClient>()

    private fun key(host: String, port: Int) = "$host:$port"

    /** 已建立的远程连接。 */
    fun connectedTargets(): List<String> = synchronized(pool) { pool.keys.toList() }

    /** 记住连过的目标，下次可一键重连。 */
    fun remember(ctx: Context, t: Target) {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val old = sp.getStringSet("list", emptySet())?.toMutableSet() ?: mutableSetOf()
        old.add("${t.label}|${t.host}|${t.port}")
        sp.edit().putStringSet("list", old).apply()
    }

    fun knownTargets(ctx: Context): List<Target> =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getStringSet("list", emptySet())
            .orEmpty().mapNotNull { s ->
                val p = s.split("|")
                if (p.size >= 3) Target(p[0], p[1], p[2].toIntOrNull() ?: 0) else null
            }.filter { it.port > 0 }

    /**
     * 配对**远程**设备（对方开发者选项 › 无线调试 › 使用配对码配对设备，读它屏幕上的端口与 6 位码）。
     */
    suspend fun pair(ctx: Context, host: String, pairPort: Int, code: String, label: String = ""): String =
        withContext(Dispatchers.IO) {
            val r = AdbPairClient.pair(host, pairPort, code)
            if (r.ok) {
                remember(ctx, Target(label.ifBlank { host }, host, 0))
                "已与 $host 配对成功。接着用对方的「无线调试」连接端口调 connect（或让对方设备把端口给你）。"
            } else "配对失败：${r.message}"
        }

    /** 连接远程设备的无线调试端口（TLS + 客户端证书，与 adb connect 等价）。 */
    suspend fun connect(ctx: Context, host: String, port: Int, label: String = ""): String =
        withContext(Dispatchers.IO) {
            runCatching {
                val k = key(host, port)
                synchronized(pool) { pool[k] }?.let { return@withContext "已连接（复用）$k" }
                val pk = AdbKeys.privateKey(ctx)
                val c = AdbClient()
                c.tls = true
                c.setClientCert(pk, AdbKeys.certPem(ctx))
                c.connect(host, port, pk)
                synchronized(pool) { pool[k] = c }
                remember(ctx, Target(label.ifBlank { host }, host, port))
                "已连接远程设备 $host:$port —— 可以在这台设备上执行 shell（adb_shell shell + target=\"$host:$port\"）"
            }.getOrElse { "连接失败：${it.message}（对方端口每次开关无线调试都会变）" }
        }

    /**
     * 在远程设备上执行 shell。
     * @param target null/空 = 最近一条连接；`host:port` = 指定目标
     */
    suspend fun shell(cmd: String, target: String? = null): String = withContext(Dispatchers.IO) {
        val c = synchronized(pool) {
            if (target.isNullOrBlank()) pool.values.lastOrNull()
            else pool[target]
        } ?: return@withContext "ERR: 没有已连接的远程设备（先 adb_remote connect host/port）"
        runCatching { c.shell(cmd) }.getOrElse { "ERR: 远程执行失败（连接已断，请重连）：${it.message}" }
    }

    fun disconnect(target: String? = null) {
        synchronized(pool) {
            if (target.isNullOrBlank()) {
                pool.values.forEach { runCatching { it.close() } }
                pool.clear()
            } else {
                pool.remove(target)?.let { runCatching { it.close() } }
            }
        }
    }

    /** 供 system prompt / 工具回显的一行摘要。 */
    fun describe(): String {
        val list = connectedTargets()
        return if (list.isEmpty()) "未连接任何远程设备" else "已连接远程设备：" + list.joinToString()
    }
}
