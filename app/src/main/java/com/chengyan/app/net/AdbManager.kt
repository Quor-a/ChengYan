package com.chengyan.app.net

import android.content.Context
import com.chengyan.app.net.adb.AdbClient
import com.chengyan.app.net.adb.AdbKeys
import com.chengyan.app.net.adb.AdbPairClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.PrivateKey

/**
 * 无线调试 ADB（Android 11+ 官方协议）—— 完整流程实现。
 *
 * <h3>官方流程（`adb pair` → `adb connect`）</h3>
 * 1. 手机开发者选项开「无线调试」；
 * 2. 点「使用配对码配对设备」→ 出现 6 位码 + 端口。配对走 **mDNS 广播的 pairing 端口**，
 *    协议是 TLS1.3 + SPAKE2（把 6 位码当共享口令），成功后设备把本机证书公钥写进 adb_keys；
 * 3. 再用 **connect 端口**建 TLS 连接（客户端证书认证），之后就是普通 adb 帧协议（OPEN/WRTE/OKAY）。
 *
 * <h3>v1.9.39 修掉的三处硬伤（旧版本无线调试从来没真正跑通过）</h3>
 * <ul>
 *   <li>**没设客户端证书**：`AdbClient` 的 `tls` 分支要靠 `setClientCert` 提供证书，
 *       旧 `connect()` 只传了私钥 → TLS 握手必然失败（表现为"连接失败"）。</li>
 *   <li>**没开 tls 标志**：无线调试的连接端口是 TLS 端口，明文 CNXN 会被设备要求 STLS，
 *       旧代码 `tls` 默认 false，绕不过去。</li>
 *   <li>**只认用户手填的局域网 IP**：Wi-Fi 一关就连不上。现在先试给定地址，
 *       再自动回退 `127.0.0.1`（本机自连，不经过 Wi-Fi 网络层）。</li>
 * </ul>
 *
 * <h3>「关掉网络权限还在」</h3>
 * 真正让权限活下来的是 [AdbBootstrap]：连上后立刻借 shell 身份拉起常驻进程，
 * 之后所有命令走回环 socket，adb 断开 / Wi-Fi 关闭都不影响，直到手机重启。
 * 所以 [connect] 成功后会**自动固化**。
 */
object AdbManager {

    private const val PREF = "adb_wireless"

    data class State(
        val paired: Boolean,
        val host: String?,
        val port: Int,
        val lastError: String?,
        val bootstrapped: Boolean = false,
    )

    @Volatile private var client: AdbClient? = null

    fun state(ctx: Context): State {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return State(
            paired = p.getBoolean("paired", false),
            host = p.getString("host", null),
            port = p.getInt("port", 0),
            lastError = p.getString("err", null),
            // 🔴 这里绝不做 TCP 握手：state() 可能在主线程/组合期被调用，
            //    800ms 的回环 connect 足以造成卡顿。只读缓存时间戳，真正的存活判定由
            //    PrivilegedShell.statuses() 在 IO 线程里做。
            bootstrapped = AdbBootstrap.startedAt(ctx) > 0,
        )
    }

    private fun saveErr(ctx: Context, msg: String?) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("err", msg).apply()
    }

    /**
     * 无线调试配对（开发者选项 → 无线调试 → 使用配对码配对设备）。
     *
     * 🔴 先连 `127.0.0.1`，再退用户填的局域网 IP：
     *   配对端口和连接端口一样，都是**本机 adbd** 在监听。官方 `adb pair 192.168.x.x:port`
     *   是从电脑连才需要局域网 IP；手机自连走回环最短、且关 Wi-Fi 也成立。
     *   这样用户真正需要手输的**只有 6 位配对码**，地址端口交给 mDNS。
     *
     * 阻塞，后台线程调用。配对成功后自动扫描 connect 端口并连接、自动固化权限。
     */
    suspend fun pair(ctx: Context, host: String, pairPort: Int, code: String): String = withContext(Dispatchers.IO) {
        if (pairPort <= 0) return@withContext "配对失败：端口无效（点「自动扫描端口」，配对页要开着）"
        if (code.trim().length != 6) return@withContext "配对失败：配对码是 6 位数字"
        val candidates = buildList {
            add("127.0.0.1")
            host.trim().takeIf { it.isNotBlank() && it != "127.0.0.1" }?.let { add(it) }
        }
        var lastErr = ""
        for (h in candidates) {
            val r = runCatching { AdbPairClient.pair(h, pairPort, code.trim()) }
                .getOrElse { AdbPairClient.Result(false, it.message ?: it.javaClass.simpleName) }
            if (!r.ok) { lastErr = "$h:$pairPort → ${r.message}"; continue }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putBoolean("paired", true).putString("host", "127.0.0.1").putInt("port", 0)
                .putString("err", null).apply()
            val auto = autoConnect(ctx, null)
            return@withContext "配对成功（公钥已入白名单，指纹 ${AdbKeys.fingerprint(ctx)}）\n$auto"
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("err", lastErr).apply()
        "配对失败：$lastErr\n" +
            "常见原因：配对码已过期（重开配对弹窗换一个）、配对弹窗已关掉、端口抄错。"
    }

    /**
     * 扫描 mDNS / 读系统属性拿 connect 端口 → 一律连本机回环（对齐 Shizuku）。
     *
     * 🔴 为什么不再把 `preferHost`（用户在界面填的局域网 IP）当主选：
     *   无线调试的 adbd 就在**本机**，走 `127.0.0.1` 是最短路径，而且**关掉 Wi-Fi 也仍然连得通**
     *   （回环不经无线数据面）。用户填 IP 只在「控制另一台被连接的设备」时才需要，
     *   那条路由 [AdbRemote] 单独负责，不能混在这条自连链路里。
     */
    suspend fun autoConnect(ctx: Context, preferHost: String? = null): String = withContext(Dispatchers.IO) {
        val ports = runCatching { AdbDiscovery.connectCandidates(ctx) }.getOrDefault(emptyList())
        if (ports.isEmpty()) {
            saveErr(ctx, "没扫到无线调试连接端口")
            return@withContext "但没扫到「连接」端口。确认三件事：\n" +
                "① 开发者选项里的「无线调试」总开关是**开着**的（不是只点开了配对弹窗）；\n" +
                "② 手机连着 Wi-Fi（mDNS 广播需要网络栈，回环连接本身不需要）；\n" +
                "③ 或在下面手填端口点「连接」（端口在无线调试页里能看到）。"
        }
        val tried = mutableListOf<String>()
        for (port in ports) {
            // 先回环（本机自连，最稳、关 Wi-Fi 也在），失败再退用户给的局域网地址
            val candidates = buildList {
                add("127.0.0.1" to port)
                preferHost?.takeIf { it.isNotBlank() && it != "127.0.0.1" }?.let { add(it to port) }
            }
            for ((h, pt) in candidates) {
                val msg = connect(ctx, h, pt)
                tried += "$h:$pt → $msg"
                if (!msg.startsWith("连接失败")) {
                    val boot = AdbBootstrap.ensureStarted(ctx)
                    return@withContext msg + if (boot.isBlank())
                        "\n已在后台固化权限（uid 2000 常驻）——现在关 Wi-Fi / 关无线调试，权限依然在，直到手机重启。"
                    else "\n（权限固化未成功：$boot）"
                }
            }
        }
        "自动连接失败（候选端口 ${ports.joinToString(",")}）：\n" + tried.joinToString("\n")
    }

    /** 连接 adb 端口（TLS + 客户端证书），成功后自动固化权限。 */
    suspend fun connect(ctx: Context, host: String, port: Int): String = withContext(Dispatchers.IO) {
        runCatching {
            client?.close(); client = null
            val key: PrivateKey = AdbKeys.privateKey(ctx)
            val c = AdbClient()
            // 🔴 关键：无线调试连接端口必须 TLS + 客户端证书，缺一不可
            c.tls = true
            c.setClientCert(key, AdbKeys.certPem(ctx))
            c.connect(host, port, key)
            client = c
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putBoolean("paired", true).putString("host", host).putInt("port", port).putString("err", null).apply()
            "已连接 $host:$port"
        }.getOrElse {
            saveErr(ctx, it.message)
            "连接失败：${it.message}（端口可能已变——重开无线调试后重新扫描）"
        }
    }

    /**
     * 执行 shell 命令。
     * 路径优先级：常驻 starter（关网仍可用）→ 现有 adb 连接 → 按保存地址自动重连。
     */
    suspend fun shell(ctx: Context, cmd: String): String = withContext(Dispatchers.IO) {
        // ① 常驻特权服务（最优先：不依赖当前 adb 连接是否还活着）
        if (AdbBootstrap.alive()) {
            runCatching { return@withContext AdbBootstrap.stripExit(AdbBootstrap.exec(cmd)) }
        }
        val st = state(ctx)
        if (!st.paired) return@withContext "ERR: 未配对/连接（设置 › ADB 调试 › 无线调试）"
        runCatching { client?.shell(cmd) }.getOrNull()?.let { return@withContext it }
        // 断线重连一次
        val host = st.host
        if (host.isNullOrBlank() || st.port <= 0)
            return@withContext "ERR: 已配对但未连接——在「ADB 调试」里点「扫描并连接」"
        runCatching {
            client?.close(); client = null
            val key = AdbKeys.privateKey(ctx)
            val c = AdbClient()
            c.tls = true
            c.setClientCert(key, AdbKeys.certPem(ctx))
            c.connect(host, st.port, key)
            client = c
            c.shell(cmd)
        }.getOrElse { "ERR: ADB 连接失败（端口可能已变，请重新扫描连接）：" + it.message }
    }

    fun connected(): Boolean = runCatching {
        client != null || AdbBootstrap.alive()
    }.getOrDefault(false)

    fun disconnect(ctx: Context) {
        runCatching { client?.close() }
        client = null
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt("port", 0).apply()
    }
}
