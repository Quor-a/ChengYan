package com.chengyan.app.net

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build

/**
 * USB 调试（Android 官方 ADB over USB 的**客户端**实现）——
 * 本机作为 USB Host，用数据线连另一台开了 USB 调试的手机/平板/电视/模拟器，
 * 完成 RSA 授权后就能在那台设备上执行 shell（`adb shell` 等价能力），
 * 即「控制被连接的设备」。
 *
 * <h3>v1.9.39 修掉的三处致命错误（旧实现从未工作过一次）</h3>
 * <ol>
 *   <li>**帧头错位**：adb 的 24 字节头是
 *       `command, arg0, arg1, data_length, data_crc32, magic(=command^0xFFFFFFFF)`，
 *       旧代码多写了一个 arg2，把 data_length / crc / magic 全部挤错一位，
 *       设备端直接丢弃——表现为"无响应"。</li>
 *   <li>**拿不到 remote-id**：`OKAY` 帧的 id 在**帧头 arg0**里，旧 `readFrame` 只返回
 *       (command, payload)，于是 `remoteId` 永远 0，后续 OPEN/WRTE 全部落到空通道，
 *       shell 输出恒为空。</li>
 *   <li>**不申请 USB 权限**：`hasPermission()` 为 false 时直接报错，
 *       而正确做法是 `UsbManager.requestPermission()` 走系统授权弹窗。</li>
 * </ol>
 *
 * <h3>与无线调试的关系</h3>
 * 两者是同一套 ADB 帧协议的不同传输层。这里抽出了 [UsbTransport]，
 * 上层 [shell] / [openStream] 的逻辑与无线侧一一对应，功能完全一致。
 */
object UsbAdbManager {

    private const val ACTION_USB_PERMISSION = "com.chengyan.app.USB_PERMISSION"

    /** 一个已完成的帧。adb 头 6 个 int，全部保留（arg0 就是 remote-id）。 */
    private data class Frame(val command: String, val arg0: Int, val arg1: Int, val data: ByteArray?)

    private var conn: UsbDeviceConnection? = null
    private var ifc: UsbInterface? = null
    private var inEp: UsbEndpoint? = null
    private var outEp: UsbEndpoint? = null
    private var localId: Int = 1
    private var remoteId: Int = 0

    /** 当前连接的目标设备描述（UI 显示"你在控制谁"）。 */
    @Volatile var targetLabel: String = ""
        private set

    @Volatile var connected: Boolean = false
        private set

    /** 上一次 USB 权限请求的结果（null=还没请求过）。 */
    @Volatile private var permGranted: Boolean? = null
    private var permReceiver: BroadcastReceiver? = null

    // ---------- 设备枚举 ----------

    /** 列出所有暴露 adb 接口的 USB 设备（含是否已授权）。 */
    fun devices(ctx: Context): List<String> {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        return um.deviceList.values.filter { findAdbInterface(it) != null }.map {
            val ready = if (um.hasPermission(it)) "已授权" else "待授权"
            "id=${it.deviceId} · ${it.vendorId}:${it.productId} · ${it.productName ?: "USB 设备"} · $ready"
        }
    }

    private fun findAdbInterface(d: UsbDevice): UsbInterface? {
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            // Google adb 专用接口：class 0xFF / subclass 0x42 / protocol 0x01
            if (itf.interfaceClass == 0xFF && itf.interfaceSubclass == 0x42 && itf.interfaceProtocol == 0x01) return itf
        }
        return null
    }

    private fun epOf(itf: UsbInterface, dir: Int): UsbEndpoint? {
        for (i in 0 until itf.endpointCount) {
            val e = itf.getEndpoint(i)
            if (e.type == UsbConstants.USB_ENDPOINT_XFER_BULK && e.direction == dir) return e
        }
        return null
    }

    // ---------- USB 权限 ----------

    /**
     * 请求 USB 权限（系统会弹「允许访问该 USB 设备」）。
     * 结果异步到达；调用方在弹窗点允许后再调 [connect]。
     */
    @Suppress("UnspecifiedRegisterReceiverFlag")
    fun requestPermission(ctx: Context, deviceId: Int) {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = um.deviceList.values.find { it.deviceId == deviceId } ?: return
        if (um.hasPermission(dev)) {
            permGranted = true
            return
        }
        if (permReceiver == null) {
            permReceiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    if (intent?.action != ACTION_USB_PERMISSION) return
                    @Suppress("DEPRECATION")
                    permGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                }
            }
            val flags = if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0
            runCatching { ctx.registerReceiver(permReceiver, IntentFilter(ACTION_USB_PERMISSION), flags) }
        }
        val pi = PendingIntent.getBroadcast(
            ctx, 0,
            Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        um.requestPermission(dev, pi)
    }

    // ---------- 连接 / 认证 ----------

    /**
     * 连接并认证（阻塞）。
     * 首次连接会在**对方设备**上弹「允许 USB 调试吗」，需在对方设备上点「允许」。
     */
    fun connect(ctx: Context, deviceId: Int): String {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = um.deviceList.values.find { it.deviceId == deviceId } ?: return "未找到该 USB 设备（拔插一下重新扫描）"
        val itf = findAdbInterface(dev) ?: return "该设备没有 adb 接口：请在对方设备打开「开发者选项 › USB 调试」"
        if (!um.hasPermission(dev)) {
            requestPermission(ctx, deviceId)
            return "已弹出系统授权框：点「允许」后**再点一次连接**。（若没弹窗，去系统设置 › 应用 › 特殊权限检查 USB）"
        }
        close()
        val c = um.openDevice(dev) ?: return "打开 USB 设备失败（被其他 adb 程序占用？先在电脑上 adb kill-server）"
        if (!c.claimInterface(itf, true)) {
            c.close()
            return "占用 adb 接口失败：别的进程（如电脑的 adb server）正占着，拔线或 adb kill-server 后重试"
        }
        conn = c; ifc = itf
        inEp = epOf(itf, UsbConstants.USB_DIR_IN)
        outEp = epOf(itf, UsbConstants.USB_DIR_OUT)
        if (inEp == null || outEp == null) {
            close(); return "adb 接口端点异常（设备固件非标准）"
        }
        // CNXN 握手
        send(frame("CNXN", 0x01000001, 4096, adbBanner()))
        var f = readFrame() ?: run { close(); return "对方无响应：USB 调试可能没开，或被电脑 adb 占用" }

        // AUTH 循环：token → 签名 → （设备不认则）发公钥触发对方授权弹窗
        var tries = 0
        while (f.command == "AUTH" && tries < 5) {
            val kind = f.arg0
            if (kind == 1) {                      // AUTH_TOKEN
                val token = f.data ?: ByteArray(0)
                val sig = runCatching { com.chengyan.app.net.adb.AdbKeys.signToken(ctx, token) }.getOrNull()
                if (sig == null) { close(); return "ADB 私钥加载失败" }
                send(frame("AUTH", 2, 0, sig))
            } else if (kind == 3) {               // AUTH_RSAPUBLICKEY：设备要公钥，随后弹授权框
                send(frame("AUTH", 1, 0, com.chengyan.app.net.adb.AdbKeys.publicKeyPayload(ctx)))
            } else if (kind == 0) {
                break
            }
            f = readFrame() ?: run { close(); return "等待对方授权超时：请在**对方设备**上点「允许 USB 调试」" }
            tries++
        }
        if (f.command != "CNXN") {
            close()
            return "认证未通过（${f.command}）：请在对方设备勾选「一律允许」后重连"
        }
        remoteId = f.arg1                       // 设备的 maxdata 在 arg1；会话 remote-id 由 OPEN 的 OKAY 给
        connected = true
        targetLabel = "${dev.productName ?: "USB 设备"} (${dev.vendorId}:${dev.productId})"
        return "USB ADB 已连接：$targetLabel —— 现在可以在这台设备上执行 shell"
    }

    /**
     * 在 USB 连接的设备上执行 shell 命令（阻塞）。
     * 与无线调试完全等价：`shell:<cmd>` 开流 → 收 WRTE → 回 OKAY → CLSE 结束。
     */
    fun shell(cmd: String, timeoutMs: Long = 30_000): String {
        if (!connected) return "ERR: USB ADB 未连接"
        val c = conn ?: return "ERR: USB ADB 未连接"
        val iEp = inEp ?: return "ERR: USB ADB 未连接"
        val myLocal = localId++
        send(frame("OPEN", myLocal, 0, "shell:$cmd".toByteArray(Charsets.UTF_8)))
        val sb = StringBuilder()
        var remote = 0
        // 🔴 这里必须等 OKAY 并取它 arg0 作为 remote-id；直接收发 WRTE 会永远拿不到数据
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = readFrame() ?: break
            when (f.command) {
                "OKAY" -> if (remote == 0) remote = f.arg0
                "WRTE" -> {
                    // 只收属于本通道的数据（arg1 == 本端 local-id）
                    if (f.arg1 == myLocal && f.data != null) sb.append(String(f.data, Charsets.UTF_8))
                    // 回 ACK：OKAY 的 arg0=对端 id, arg1=本端 id
                    send(frame("OKAY", f.arg1, f.arg0, null))
                }
                "CLSE" -> { send(frame("CLSE", f.arg1, f.arg0, null)); return sb.toString() }
                else -> {}
            }
        }
        return if (sb.isEmpty()) "ERR: 命令无回显（timeout=${timeoutMs}ms，对端可能拒绝或通道未建立）" else sb.toString()
    }

    fun close() {
        val c = conn
        if (c != null && ifc != null) runCatching { c.releaseInterface(ifc) }
        runCatching { conn?.close() }
        conn = null; ifc = null; inEp = null; outEp = null
        connected = false; targetLabel = ""
    }

    // ---------- ADB 帧协议（正确版） ----------

    private fun adbBanner(): ByteArray =
        "host::features=shell_v2,cmd,stat_v2,ls_v2".toByteArray(Charsets.UTF_8)

    /**
     * 构造一个 24 字节头 + 负载。
     * 头结构：command / arg0 / arg1 / data_length / data_crc32 / magic(command^0xFFFFFFFF)。
     */
    private fun frame(cmd: String, a0: Int, a1: Int, data: ByteArray?): ByteArray {
        val cb = cmd.toByteArray(Charsets.US_ASCII)
        require(cb.size == 4) { "adb 命令必须是 4 字节：$cmd" }
        val cmdInt = (cb[0].toInt() and 0xff) or ((cb[1].toInt() and 0xff) shl 8) or
            ((cb[2].toInt() and 0xff) shl 16) or ((cb[3].toInt() and 0xff) shl 24)
        val len = data?.size ?: 0
        val crc = if (data != null) java.util.zip.CRC32().apply { update(data) }.value.toInt() else 0
        val hdr = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(cmdInt).putInt(a0).putInt(a1).putInt(len).putInt(crc)
            .putInt(cmdInt xor 0xffffffff.toInt())
            .array()
        return if (len == 0) hdr else hdr + data!!
    }

    private fun send(bytes: ByteArray) {
        val c = conn ?: return
        val ep = outEp ?: return
        var off = 0
        while (off < bytes.size) {
            // 必须用带 offset/length 的重载：copyOfRange 只是副本，写不进设备
            val n = c.bulkTransfer(ep, bytes, off, bytes.size - off, 8000)
            if (n <= 0) return          // 传输失败：上层靠 readFrame 超时退出
            off += n
        }
    }

    /** 读一个完整帧；返回 arg0/arg1（**remote-id 就在 arg0**）。 */
    private fun readFrame(): Frame? {
        val c = conn ?: return null
        val ep = inEp ?: return null
        val hdr = ByteArray(24)
        var off = 0
        while (off < 24) {
            val n = c.bulkTransfer(ep, hdr, off, 24 - off, 10_000)
            if (n <= 0) return null
            off += n
        }
        val cmd = String(hdr, 0, 4, Charsets.US_ASCII)
        val a0 = leInt(hdr, 4)
        val a1 = leInt(hdr, 8)
        val len = leInt(hdr, 12)
        if (len <= 0 || len > 1024 * 1024) return Frame(cmd, a0, a1, null)
        val data = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = c.bulkTransfer(ep, data, got, len - got, 10_000)
            if (n <= 0) return null
            got += n
        }
        return Frame(cmd, a0, a1, data)
    }

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or ((b[off + 3].toInt() and 0xff) shl 24)
}
