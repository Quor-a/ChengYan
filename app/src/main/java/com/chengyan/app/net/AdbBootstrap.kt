package com.chengyan.app.net

import android.content.Context
import com.chengyan.app.ChengYanApp
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * 特权的「starter」—— 把 adb/root 的一次性授权固化成常驻能力。
 *
 * <h3>解决的真实问题</h3>
 * 无线调试的 shell 权限原先是「借来的」：只活在 `AdbManager` 那条 socket 上。
 * 于是出现两个用户天天遇到的坑：
 * <ul>
 *   <li>关掉 Wi-Fi（或无线调试自动关闭）→ socket 断 → 权限立刻没了；</li>
 *   <li>连接端口每次开关都会变 → 下次开 App 全部失效，还得手抄端口重连。</li>
 * </ul>
 * 这里按 Shizuku 的 starter 思路做：**借一次** adb shell，用它拉起
 * {@code shell/ShellServer}（uid=2000 常驻进程），之后所有特权命令走
 * 127.0.0.1 的回环 socket。adb 断掉、Wi-Fi 关掉都不影响；只有手机重启才需要重来一次。
 *
 * <h3>通道优先级</h3>
 * 已被 [PrivilegedShell] 排在最前：它一旦就绪，比 Shizuku 的 newProcess 更快，也不弹授权框。
 */
object AdbBootstrap {

    private const val PREF = "chengyan_bootstrap"
    private const val KEY_TOKEN = "token"
    private const val KEY_PORT = "port"
    private const val KEY_AT = "started_at"

    /** 固定回环端口（仅 127.0.0.1，不对外暴露）。 */
    const val PORT = 38271

    @Volatile private var sock: Socket? = null
    @Volatile private var din: DataInputStream? = null
    @Volatile private var dout: DataOutputStream? = null

    /** 最近一次启动失败原因（UI 直接显示）。 */
    @Volatile var lastError: String = ""
        private set

    private fun token(ctx: Context): String {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val old = sp.getString(KEY_TOKEN, null)
        if (!old.isNullOrBlank()) return old
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val t = bytes.joinToString("") { "%02x".format(it) }
        sp.edit().putString(KEY_TOKEN, t).apply()
        return t
    }

    /** 服务是否存活（握手成功才算真的能用，不信缓存）。 */
    fun alive(): Boolean = runCatching {
        val ctx = ChengYanApp.instance
        ensureConn(ctx).isConnected && din != null
    }.getOrDefault(false)

    fun startedAt(ctx: Context): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong(KEY_AT, 0L)

    fun clear(ctx: Context) {
        runCatching { sock?.close() }
        sock = null; din = null; dout = null
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY_AT).apply()
    }

    private fun ensureConn(ctx: Context): Socket {
        sock?.let { if (it.isConnected && !it.isClosed) return it }
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", PORT), 800)
        s.tcpNoDelay = true
        val o = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        val i = DataInputStream(BufferedInputStream(s.getInputStream()))
        o.writeUTF(token(ctx)); o.flush()
        val ack = i.readUTF()
        if (ack != "OK") { runCatching { s.close() }; throw IllegalStateException("starter 拒绝握手：$ack") }
        sock = s; din = i; dout = o
        return s
    }

    /**
     * 通过已就绪的 adb / root 通道把常驻服务拉起来（幂等：已在跑直接返回）。
     * @return 空串=成功，否则失败原因。
     */
    fun ensureStarted(ctx: Context, force: Boolean = false): String {
        if (!force && alive()) return ""
        return runCatching {
            val apk = ctx.applicationInfo.sourceDir
            val tk = token(ctx)
            // 启动命令对齐 Shizuku starter 的 USER_SERVICE_CMD_FORMAT：
            //   CLASSPATH='<apk>' app_process <parent-dir> --nice-name='<名字>' <主类> <参数>
            // `--nice-name` 必须在 `/system/bin` **之后**——放在之前会被 app_process 当成
            // 无法识别的 VM 选项直接退出（旧 VdHelper 命令就是这个错，一句日志都没有）。
            // 同时把 stderr 写进 /data/local/tmp 的日志，失败时能看真实原因，不再 2>/dev/null 吞掉。
            val log = "/data/local/tmp/chengyan_starter.log"
            val launch = listOf(
                "rm -f $log",
                "( CLASSPATH='$apk' app_process /system/bin --nice-name='chengyan_sh' " +
                    "com.chengyan.app.shell.ShellServer $PORT $tk > $log 2>&1 < /dev/null & )",
                "sleep 1",
                "grep -c . $log >/dev/null 2>&1 && cat $log",
                "echo __CY_STARTED__",
            ).joinToString("; ")

            fun viaRoot(): Boolean {
                if (!RootBridge.available()) return false
                runCatching { RootBridge.exec(launch, 20_000) }.getOrNull() ?: return false
                return waitAlive(3)
            }

            fun viaWireless(): Boolean {
                if (!runCatching { AdbManager.connected() }.getOrDefault(false)) return false
                kotlinx.coroutines.runBlocking { AdbManager.shell(ctx, launch) }
                return waitAlive(4)
            }

            fun viaUsb(): Boolean {
                if (!UsbAdbManager.connected) return false
                runCatching { UsbAdbManager.shell(launch, 25_000) }.getOrNull() ?: return false
                return waitAlive(4)
            }

            val ok = viaRoot() || viaWireless() || viaUsb()
            if (ok) {
                lastError = ""
                ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_AT, System.currentTimeMillis()).putInt(KEY_PORT, PORT).apply()
                ""
            } else {
                lastError = "没能拉起常驻特权服务：需要先用「ADB 调试」连上（或本机已 root）。" +
                    "连上之后这里会自动固化，之后关 Wi-Fi 也不影响。"
                lastError
            }
        }.getOrElse {
            lastError = "拉取常驻服务异常：${it.javaClass.simpleName}: ${it.message ?: ""}"
            lastError
        }
    }

    /** 启动后轮询握手，给 app_process 一点冷启动时间。 */
    private fun waitAlive(tries: Int): Boolean {
        repeat(tries) {
            Thread.sleep(700)
            // 每次都要新建连接，旧的半开 socket 不能复用
            runCatching { sock?.close() }; sock = null; din = null; dout = null
            if (alive()) return true
        }
        return false
    }

    /**
     * 在常驻服务上执行命令（阻塞，需后台线程）。
     * 返回值与 adb shell 一致：命令输出 + 末尾 `[__CY_EXIT__]n`。
     *
     * ⚠️ 会抛异常 —— 只能在确定调用方有 try/catch 的地方用。UI 一律用 [execSafe]。
     */
    fun exec(cmd: String, @Suppress("UNUSED_PARAMETER") timeoutMs: Long = 30_000): String {
        val ctx = ChengYanApp.instance
        var attempt = 0
        var last: Throwable? = null
        while (attempt++ < 2) {
            try {
                ensureConn(ctx)
                val o = dout ?: throw IllegalStateException("未连接 starter")
                val i = din ?: throw IllegalStateException("未连接 starter")
                val body = cmd.toByteArray(Charsets.UTF_8)
                synchronized(this) {
                    o.writeInt(body.size)
                    o.write(body)
                    o.flush()
                    val len = i.readInt()
                    if (len < 0 || len > 600 * 1024) throw IllegalStateException("starter 响应异常（len=$len）")
                    val buf = ByteArray(len)
                    i.readFully(buf)
                    return String(buf, Charsets.UTF_8)
                }
            } catch (t: Throwable) {
                last = t
                runCatching { sock?.close() }
                sock = null; din = null; dout = null
                // 第二次前尝试重连（服务可能被系统回收，重启一次）
                if (attempt == 1) ensureStarted(ctx, force = true)
            }
        }
        throw IllegalStateException("常驻特权服务不可用：${last?.message ?: "未知"}", last)
    }

    /**
     * UI 安全执行：任何异常都转成人话返回，**绝不抛出**。
     *
     * 用户实测的崩溃点就在这：点「测试命令」时 starter 没起来（ECONNREFUSED），
     * [exec] 抛 IllegalStateException，而 Compose 的 launch 协程里没人接住 →
     * FATAL EXCEPTION，整个 App 直接闪退。提示「常驻特权服务不可用」是信息，崩溃不是。
     */
    fun execSafe(cmd: String, timeoutMs: Long = 30_000): String =
        runCatching { exec(cmd, timeoutMs) }.getOrElse {
            "命令失败：${it.message ?: it.javaClass.simpleName}"
        }

    /** 从 starter 的返回值里取退出码（没有标记时按 0 处理）。 */
    fun exitCodeOf(out: String): Int =
        Regex("\\[__CY_EXIT__](-?\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 去掉退出码标记，得到干净输出。 */
    fun stripExit(out: String): String = out.replace(Regex("\\n?\\[__CY_EXIT__]-?\\d+"), "").trimEnd()

    /** UI 摘要。 */
    fun describe(ctx: Context): String {
        if (alive()) {
            val at = startedAt(ctx)
            val mins = if (at > 0) (System.currentTimeMillis() - at) / 60_000 else 0
            return "常驻特权已生效（uid 2000 · 已 ${mins} 分钟）——关 Wi-Fi / 断 adb 都还有权限"
        }
        return lastError.ifBlank { "未启动：先在「ADB 调试」里连上，再点「固化权限」" }
    }
}
