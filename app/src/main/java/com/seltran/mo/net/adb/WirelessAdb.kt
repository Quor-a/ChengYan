package com.seltran.mo.net.adb

import android.content.Context
import android.util.Log

/**
 * 无线调试（Android 11+）门面（移植自 seltran SeltranAdbWireless.kt）：
 * **配对码配对 + TLS 连接 + 交互式 shell / 命令执行**。
 *
 *  - [AdbPairing]：TLS 1.3 → 导出 64B keying material（label `adb-label\0`）→ 口令 = 配对码 + 导出密钥
 *    → SPAKE2 → AES-GCM 互换 PeerInfo（我们发 adb 公钥，设备回 GUID）
 *  - [AdbConnection]：TLS 通道上跑标准 ADB 协议，**多流复用**——除一次性 `exec` 外，
 *    还能 [openInteractiveShell] 打开持续存活的交互式 shell 流（写一行命令、持续读输出）
 *  - [NsdAdbServiceFinder]：用系统 mDNS 找 `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp` 的端口
 *
 * 与「USB Host 直连」的关系：USB 走 [com.seltran.mo.net.UsbAdbManager]（保留不动）；
 * 这条是**加密 + 免数据线**，也是 Android 11+ 官方唯一支持的方式。
 *
 * seltran 版的「扫本机端口 + 多路候选」编排依赖其 mika 包内部类（未随移植件提供），
 * 这里保留其语义的可达子集：mDNS 发现（配对/连接）→ 上次成功端口缓存 → 用户手填 IP:端口。
 * 连接地址仍以用户手填的 IP:端口为第一优先（Seltran mo UI 即按此设计）。
 */
object WirelessAdb {

    private const val TAG = "WirelessAdb"
    private const val LOOPBACK = "127.0.0.1"

    /** mDNS 的等待上限（系统 mDNS 通常 300ms 内回报；等一下是给「同时公布多条」留收齐时间）。 */
    private const val MDNS_TIMEOUT_MS = 3_000L

    @Volatile
    private var connection: AdbConnection? = null

    @Volatile
    private var paired: Boolean = false

    val isConnected: Boolean get() = connection?.isClosed == false
    val isPaired: Boolean get() = paired

    // ═══════════════ 保活：端口记忆 + 自动重连 ═══════════════
    //
    // 配对与连接可走 127.0.0.1 回环（本机操控自己时），连接本身不依赖 wifi 的 IP。
    // 会断的是 mDNS 发现——关 wifi/切数据/开关飞行模式后 mDNS 找不到端口，
    // 但 adbd 进程往往还在、端口也没变。于是「记住上次成功的端口 → 直接用它重连」
    // 就能把连接救回来。

    private const val PREFS = "seltran_adb_wireless"
    private const val KEY_PORT = "last_connect_port"
    private const val KEY_HOST = "last_connect_host"
    private const val KEY_PAIRED = "paired"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 记住成功的连接地址（Android 11+ 端口是随机的，但一次会话内基本稳定）。 */
    private fun remember(ctx: Context, host: String, port: Int) {
        runCatching {
            prefs(ctx).edit().putString(KEY_HOST, host).putInt(KEY_PORT, port).putBoolean(KEY_PAIRED, true).apply()
        }
    }

    fun lastConnectHost(ctx: Context): String = runCatching { prefs(ctx).getString(KEY_HOST, LOOPBACK) }.getOrDefault(LOOPBACK) ?: LOOPBACK

    /** 上次成功连接用过的端口；没有返回 -1。 */
    fun lastConnectPort(ctx: Context): Int = runCatching { prefs(ctx).getInt(KEY_PORT, -1) }.getOrDefault(-1)

    /** 清除端口记忆（配对被撤销 / 系统重置了无线调试时用）。 */
    fun forgetPort(ctx: Context) {
        runCatching { prefs(ctx).edit().remove(KEY_PORT).apply() }
    }

    // ═══════════════ 发现 ═══════════════

    /** 找配对服务端口（`_adb-tls-pairing._tcp`）。配对对话框必须开着。 */
    fun findPairingPorts(context: Context, timeoutMs: Long = MDNS_TIMEOUT_MS): List<Int> = runCatching {
        NsdAdbServiceFinder(context).findPorts(AdbServiceTypes.PAIRING, timeoutMs)
    }.getOrElse {
        Log.w(TAG, "findPairingPorts 失败: ${it.message}")
        emptyList()
    }

    /** 找连接服务端口（`_adb-tls-connect._tcp`）。无线调试开着就有。 */
    fun findConnectPorts(context: Context, timeoutMs: Long = MDNS_TIMEOUT_MS): List<Int> = runCatching {
        NsdAdbServiceFinder(context).findPorts(AdbServiceTypes.CONNECT, timeoutMs)
    }.getOrElse {
        Log.w(TAG, "findConnectPorts 失败: ${it.message}")
        emptyList()
    }

    // ═══════════════ 配对 / 连接 ═══════════════

    /**
     * 用配对码配对。
     *
     * @param host 目标地址（操控本机时用 127.0.0.1，或 mDNS 发现/用户手填的 IP）
     * @param port 配对端口（「使用配对码配对设备」弹窗里显示的 IP:端口）；传 null 则自动 mDNS 发现
     * @param code 设备「无线调试 → 使用配对码配对设备」弹窗里的 6 位数字
     */
    fun pair(context: Context, host: String?, port: Int?, code: String, timeoutMs: Int = 15_000): String {
        val cleanCode = code.trim()
        if (cleanCode.isEmpty()) return "缺少配对码（6 位数字）"

        val h = host?.takeIf { it.isNotBlank() } ?: LOOPBACK
        val target = port
            ?: findPairingPorts(context).firstOrNull()
            ?: return "没找到配对服务端口。请确认：\n" +
                "1) 已在「开发者选项 → 无线调试」里打开「使用配对码配对设备」弹窗（它会很快关闭）；\n" +
                "2) 手机与目标在同一网络。\n" +
                "→ 也可以手动填配对 IP:端口再试。"

        return runCatching {
            val peer = AdbPairing(AdbTls(context)).pair(h, target, cleanCode, timeoutMs)
            paired = true
            prefs(context).edit().putBoolean(KEY_PAIRED, true).apply()
            "✅ 配对成功（$h:$target）；设备回报 type=${peer.type} data=${peer.data.take(40)}"
        }.getOrElse { t ->
            paired = false
            "❌ 配对失败（$h:$target）：${t.message}\n" +
                "常见原因：配对码输错/已过期；配对弹窗已关闭；端口不是配对的端口。\n" +
                "→ 重新打开「使用配对码配对设备」，拿新码再试一次。"
        }
    }

    /**
     * 建立无线调试连接（TLS）。
     *
     * @param host 目标 IP；操控本机时 127.0.0.1
     * @param port 连接端口（无线调试主页面显示的端口）
     */
    fun connect(context: Context, host: String? = null, port: Int? = null, timeoutMs: Int = 10_000): String {
        if (isConnected) return "已连接（${connection?.transportName}）"

        val h = host?.takeIf { it.isNotBlank() }
            ?: lastConnectHost(context)
        val p = port?.takeIf { it > 0 }
            ?: lastConnectPort(context).takeIf { it > 0 }
            ?: findConnectPorts(context).firstOrNull()
            ?: return "❌ 缺少连接端口。请手填「无线调试」主页面显示的 IP:端口，或确认无线调试已开（mDNS 自动发现）。"

        return runCatching {
            val conn = AdbConnection.openWireless(h, p, AdbKeyPair.loadOrCreate(context), timeoutMs)
            connection = conn
            // 记住地址：关 wifi / 切网络后 mDNS 会失效，靠它把连接救回来（见 ensureConnected）
            remember(context, h, p)
            "✅ 已连接无线调试（$h:$p features=${conn.deviceFeatures.takeIf { it.isNotEmpty() } ?: "-"}）"
        }.getOrElse { t ->
            if (t is AdbAuthException) {
                "❌ 连接被设备拒绝（钥匙不被认）：${t.message}\n" +
                    "→ 重新配对一次（系统设置里「撤销 USB 调试授权」也会清掉无线配对）。"
            } else {
                "❌ 连接失败：${t.message}\n" +
                    "→ 确认「开发者选项 → 无线调试」还开着；端口每次开关无线调试都会变，需重抄主页面显示的端口。"
            }
        }
    }

    /** **保活入口**：需要跑命令/查状态时先调它，不要直接假设连接还活着。 */
    fun ensureConnected(context: Context): Boolean {
        if (isConnected) return true
        val h = lastConnectHost(context)
        val p = lastConnectPort(context)
        if (p <= 0) return false
        return runCatching {
            connection = AdbConnection.openWireless(h, p, AdbKeyPair.loadOrCreate(context))
            true
        }.getOrElse {
            Log.w(TAG, "ensureConnected 失败：${it.message}")
            false
        }
    }

    /** 心跳：连接还在但可能已经半死（对端 adbd 挂了），发一条轻量命令探活。 */
    fun heartbeat(context: Context): Boolean {
        if (!isConnected) return ensureConnected(context)
        return runCatching {
            exec("echo ok", timeoutMs = 3_000).contains("ok")
        }.getOrDefault(false).also { alive ->
            if (!alive) {
                Log.w(TAG, "heartbeat 失败 → 丢弃旧连接，等下次 ensureConnected 重连")
                runCatching { connection?.close() }
                connection = null
            }
        }
    }

    /** 在已建立的无线调试连接上执行一条命令（一次性 exec）。 */
    fun exec(command: String, timeoutMs: Long = 60_000): String {
        if (command.isBlank()) return "缺少 command"
        val conn = connection ?: return "还没建立无线调试连接（先 pair，再 connect）"
        return runCatching { conn.exec(command, timeoutMs) }
            .getOrElse { "执行失败：${it.message}" }
    }

    /**
     * 打开**交互式 shell 流**（持续存活，非一次性 exec）：向流写命令行、持续读输出。
     * 返回 null 表示连接不可用。用完记得 [closeInteractiveShell]。
     */
    fun openInteractiveShell(context: Context): AdbStream? {
        if (!ensureConnected(context)) return null
        return runCatching {
            connection?.openInteractiveShell()
        }.getOrNull()
    }

    @Volatile
    private var interactiveShell: AdbStream? = null

    /** 复用的交互式 shell（首次调用时打开，断线后下次自动重开）。 */
    fun sharedInteractiveShell(context: Context): AdbStream? {
        val s = interactiveShell
        if (s != null && s.isOpen && connection?.isClosed == false) return s
        runCatching { s?.close() }
        val fresh = openInteractiveShell(context)
        interactiveShell = fresh
        return fresh
    }

    fun closeInteractiveShell() {
        runCatching { interactiveShell?.close() }
        interactiveShell = null
    }

    fun disconnect() {
        closeInteractiveShell()
        runCatching { connection?.close() }
        connection = null
    }

    /** 解除配对：删掉本地密钥（设备侧的授权记录要在系统设置里撤销）。 */
    fun forget(context: Context) {
        disconnect()
        forgetPort(context)
        runCatching { prefs(context).edit().putBoolean(KEY_PAIRED, false).apply() }
        paired = false
        Log.i(TAG, "已清除本地配对身份与端口记忆")
    }

    /** 状态摘要（给工具/UI 用）。 */
    fun status(context: Context): String = buildString {
        appendLine("无线调试连接：${if (isConnected) "✅ 已连接" else "❌ 未连接"}")
        appendLine("配对状态：${if (paired || prefs(context).getBoolean(KEY_PAIRED, false)) "✅ 已配对" else "未配对"}")
        val ports = findConnectPorts(context)
        appendLine(
            "连接服务端口（mDNS）：" +
                if (ports.isEmpty()) "未发现（无线调试可能没开；可手填端口）" else ports.joinToString(),
        )
        lastConnectPort(context).takeIf { it > 0 }?.let { appendLine("上次成功地址：${lastConnectHost(context)}:$it") }
        append("密钥身份：${runCatching { AdbKeys.fingerprint(context) }.getOrElse { "读取失败" }}")
    }.trim()
}
