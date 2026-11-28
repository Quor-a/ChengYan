package com.chengyan.app.net

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * USB 调试（Android 官方 USB 传输的 ADB 协议，与无线调试同一套 CNXN/AUTH/OPEN/WRTE 帧）：
 * 手机插电脑那种「USB 调试」反过来用——本机作为 USB Host 连接另一台开了 USB 调试的
 * 手机/平板/电视/模拟器，完成 RSA 授权后即可 shell 控制（与无线调试功能一模一样）。
 * 接口识别：class 0xFF / subclass 0x42 / protocol 0x01（Google adb 专用接口）。
 */
object UsbAdbManager {

    private var conn: UsbDeviceConnection? = null
    private var ifc: UsbInterface? = null
    private var inEp: UsbEndpoint? = null
    private var outEp: UsbEndpoint? = null
    private var localId: Int = 1
    private var remoteId: Int = 0
    @Volatile var connected: Boolean = false
        private set

    /** 枚举当前已插的、暴露 adb 接口的 USB 设备。 */
    fun devices(ctx: Context): List<String> {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        return um.deviceList.values.filter { findAdbInterface(it) != null }.map { "${it.vendorId}:${it.productId} ${it.deviceId}" }
    }

    private fun findAdbInterface(d: UsbDevice): UsbInterface? {
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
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

    /** 连接（阻塞；设备会弹 USB 调试授权框，用户允许后本机公钥入白名单）。 */
    fun connect(ctx: Context, deviceId: Int): String {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = um.deviceList.values.find { it.deviceId == deviceId } ?: return "未找到该 USB 设备"
        val itf = findAdbInterface(dev) ?: return "该设备未暴露 adb 接口（未开 USB 调试？）"
        if (!um.hasPermission(dev)) return "USB 权限未授予：请在弹窗中允许，或到系统设置授予"
        close()
        val c = um.openDevice(dev) ?: return "打开 USB 设备失败"
        if (!c.claimInterface(itf, true)) { c.close(); return "占用 adb 接口失败（被其他进程占用？）" }
        conn = c; ifc = itf
        inEp = epOf(itf, UsbConstants.USB_DIR_IN); outEp = epOf(itf, UsbConstants.USB_DIR_OUT)
        if (inEp == null || outEp == null) { close(); return "adb 接口端点异常" }

        // CNXN 握手（与无线 ADB 相同帧）
        send(c, outEp!!, frame("CNXN", 0x01000001, 4096, 256, adbFeaturePayload()))
        val buf = ByteArray(16384)
        var first = readFrame(c, inEp!!, buf) ?: run { close(); return "无响应（设备端 USB 调试未开？）" }
        if (!first.first.startsWith("CNXN")) { close(); return "握手异常：${first.first}" }
        // AUTH（RSA 签名挑战；本机公钥首连需设备端授权）
        var auth = first
        var tries = 0
        while (auth.first.startsWith("AUTH") && tries < 4) {
            val token = auth.second?.clone() ?: ByteArray(0)
            val sig = com.chengyan.app.net.adb.AdbKeys.signToken(ctx, token)
            send(c, outEp!!, frame("AUTH", 2, 0, 0, sig))
            auth = readFrame(c, inEp!!, buf) ?: run { close(); return "认证无响应（在设备上点允许 USB 调试）" }
            if (auth.first.startsWith("AUTH") && tries == 2) {
                // 第三轮：发公钥（设备弹授权框）
                val key = com.chengyan.app.net.adb.AdbKeys.publicKeyPayload(ctx)
                send(c, outEp!!, frame("AUTH", 1, 0, 0, key))
                auth = readFrame(c, inEp!!, buf) ?: run { close(); return "等待设备授权超时（在设备上点允许 USB 调试）" }
            }
            tries++
        }
        if (!auth.first.startsWith("CNXN")) { close(); return "认证失败（设备拒绝了本机公钥）" }
        remoteId = 0
        connected = true
        return "USB ADB 已连接（${dev.vendorId}:${dev.productId}）"
    }

    /** 在 USB 连接上执行 shell 命令。 */
    fun shell(cmd: String, timeoutMs: Long = 30_000): String {
        if (!connected) return "ERR: USB ADB 未连接"
        val c = conn ?: return "ERR: USB ADB 未连接"
        val iEp = inEp ?: return "ERR: USB ADB 未连接"
        val oEp = outEp!!
        send(c, oEp, frame("OPEN", localId++, 0, 0, "shell:$cmd".toByteArray(Charsets.UTF_8)))
        val buf = ByteArray(16384)
        val sb = StringBuilder()
        var local = 0
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMs) {
            val (cmdS, payload) = readFrame(c, iEp, buf) ?: break
            when (cmdS) {
                "OKAY" -> { if (local == 0) { local = payload?.let { leInt(it, 0) } ?: 0 } }
                "WRTE" -> {
                    if (local != 0 && payload != null) sb.append(String(payload, Charsets.UTF_8))
                    send(c, oEp, frame("OKAY", local, remoteId, 0, null))
                }
                "CLSE" -> break
                else -> {}
            }
            if (cmdS == "CLSE") break
        }
        return sb.toString()
    }

    fun close() {
        val c = conn
        if (c != null && ifc != null) runCatching { c.releaseInterface(ifc) }
        runCatching { conn?.close() }
        conn = null; ifc = null; connected = false
    }

    // ---------- 帧协议（与 AdbClient.kt 相同格式，USB 传输版） ----------

    private fun adbFeaturePayload(): ByteArray = ByteArray(8) // version/features payload（本机不支持 push 特性，安全 0）

    private fun frame(cmd: String, a0: Int, a1: Int, a2: Int, data: ByteArray?): ByteArray {
        val cb = cmd.toByteArray(Charsets.US_ASCII)
        val cmdInt = (cb[0].toInt() and 0xff) or ((cb[1].toInt() and 0xff) shl 8) or ((cb[2].toInt() and 0xff) shl 16) or ((cb[3].toInt() and 0xff) shl 24)
        val len = data?.size ?: 0
        val crc = java.util.zip.CRC32().apply { data?.let { update(it) } }.value.toInt()
        val hdr = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(cmdInt).putInt(a0).putInt(a1).putInt(a2).putInt(len).putInt(crc).array()
        return hdr + (data ?: ByteArray(0))
    }

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8) or ((b[off + 2].toInt() and 0xff) shl 16) or ((b[off + 3].toInt() and 0xff) shl 24)

    private fun send(c: UsbDeviceConnection, ep: UsbEndpoint, data: ByteArray) {
        c.bulkTransfer(ep, data, data.size, 8000)
    }

    private fun readFrame(c: UsbDeviceConnection, ep: UsbEndpoint, buf: ByteArray): Pair<String, ByteArray?>? {
        var got = c.bulkTransfer(ep, buf, 24, 10000)
        if (got < 24) return null
        val cmd = String(buf, 0, 4, Charsets.US_ASCII)
        val len = leInt(buf, 12)
        if (len <= 0) return cmd to null
        val data = ByteArray(len)
        var total = 0
        while (total < len) {
            got = c.bulkTransfer(ep, data, total, minOf(len - total, 16384), 10000)
            if (got <= 0) return null
            total += got
        }
        return cmd to data
    }
}
