package com.chengyan.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * 内网穿透（纯 Kotlin，零二进制）。
 *
 * 不打包 cloudflared/ngrok，也不依赖任何 Root 工具。三条路按成功率排序：
 *  1. 公网 IPv6：直接从运营商拿到全球单播地址，绑定 :: 即可入站；
 *  2. UPnP IGD：SSDP 发现网关 → SOAP AddPortMapping；
 *  3. NAT-PMP：UDP 5351 向网关申请 TCP 端口映射。
 *
 * 运营商级 NAT（CGNAT）下前两条都可能失败——这种场景必须有外部中转服务器，
 * 本类会如实回报「需要公网中继」，不假装成功。
 */
object NatTraversal {

    data class Mapping(
        val method: String,      // IPV6 | UPNP | NAT-PMP | NONE
        val publicAddress: String,
        val externalPort: Int,
        val detail: String,
    ) {
        val reachableUrl: String get() =
            if (method == "NONE") ""
            else if (method == "IPV6") "http://[$publicAddress]:$externalPort/mcp"
            else "http://$publicAddress:$externalPort/mcp"
    }

    private fun links(ctx: Context): LinkProperties? = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork ?: return null
        cm.getLinkProperties(n)
    }.getOrNull()

    /** 本机内网 IPv4（用于 UPnP 的 NewInternalClient）。 */
    private fun localIPv4(link: LinkProperties?): String =
        link?.linkAddresses?.mapNotNull { it.address as? Inet4Address }
            ?.firstOrNull { !it.isLoopbackAddress }?.hostAddress.orEmpty()

    /** 默认网关 IPv4（NAT-PMP 目标）。 */
    private fun gatewayIPv4(ctx: Context): InetAddress? = runCatching {
        links(ctx)?.routes?.firstOrNull { it.gateway is Inet4Address }?.gateway as? Inet4Address
    }.getOrNull()

    /** 全球单播 IPv6（排除 loopback/link-local/ULA fc00::/7）。 */
    fun publicIPv6(ctx: Context): List<String> {
        val out = mutableListOf<String>()
        val link = links(ctx) ?: return out
        link.linkAddresses.mapNotNull { it.address as? Inet6Address }.forEach { a ->
            val b = a.address
            val global = !a.isLoopbackAddress && !a.isLinkLocalAddress &&
                !a.isAnyLocalAddress && !(b[0] == 0xfc.toByte() || b[0] == 0xfd.toByte())
            if (global) out += "[" + a.hostAddress + "]"
        }
        return out.distinct()
    }

    /** 自动申请映射：IPv6 → UPnP → NAT-PMP。 */
    fun map(ctx: Context, port: Int): Mapping {
        // ① IPv6：地址本身就是公网可达的，只需服务端绑 ::（allowExternal）
        val v6 = publicIPv6(ctx).firstOrNull()
        if (!v6.isNullOrBlank()) {
            return Mapping("IPV6", v6.trim('[', ']'), port,
                "检测到公网 IPv6，服务端需开「允许局域网访问」；运营商防火墙可能仍需放行该端口")
        }
        // ② UPnP IGD
        runCatching { upnpMap(ctx, port) }.getOrNull()?.let { return it }
        // ③ NAT-PMP
        runCatching { natPmpMap(ctx, port) }.getOrNull()?.let { return it }
        return Mapping(
            "NONE", "", port,
            "没有公网 IPv6，UPnP/NAT-PMP 均未成功：多半是运营商级 NAT（CGNAT），" +
                "这种场景必须有外部公网中继，纯本机映射做不到。",
        )
    }

    fun unmap(ctx: Context, port: Int): String = buildString {
        append("UPnP：").append(runCatching { upnpUnmap(ctx, port) }.getOrDefault("失败"))
        append("\nNAT-PMP：").append(runCatching { natPmpUnmap(ctx, port) }.getOrDefault("失败"))
    }

    // ---------- UPnP IGD ----------

    private data class Igd(val controlUrl: String, val serviceType: String)

    private fun discoverIgd(): Igd? {
        val socket = DatagramSocket()
        socket.soTimeout = 2500
        socket.broadcast = true
        val msg = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n"
        val bytes = msg.toByteArray(Charsets.UTF_8)
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("239.255.255.250"), 1900))
        val buf = ByteArray(8192)
        repeat(6) {
            val packet = DatagramPacket(buf, buf.size)
            runCatching { socket.receive(packet) }.onFailure { return@repeat }
            val text = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
            val location = Regex("(?i)LOCATION:\\s*(.+)").find(text)?.groupValues?.get(1)?.trim() ?: return@repeat
            val xml = runCatching { URL(location).readText().take(200_000) }.getOrNull() ?: return@repeat
            val service = Regex("(?is)<service>.*?<serviceType>([^<]*WAN(?:IP|PPP)Connection[^<]*)</serviceType>.*?<controlURL>([^<]*)</controlURL>.*?</service>")
                .find(xml) ?: return@repeat
            val base = URL(location).let { "${it.protocol}://${it.host}:${it.port}" }
            var url = service.groupValues[2].trim()
            if (!url.startsWith("http")) url = base + url
            socket.close()
            return Igd(url, service.groupValues[1].trim())
        }
        socket.close()
        return null
    }

    private fun soap(igd: Igd, action: String, args: String): String {
        val body = "<?xml version=\"1.0\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"${igd.serviceType}\">$args</u:$action></s:Body></s:Envelope>"
        val c = URL(igd.controlUrl).openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 6000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "text/xml; charset=utf-8")
        c.setRequestProperty("SOAPACTION", "\"${igd.serviceType}#$action\"")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (text.contains("<faultstring>", true)) throw IllegalStateException("SOAP fault: $text".take(200))
        return text
    }

    private fun upnpMap(ctx: Context, port: Int): Mapping? {
        val igd = discoverIgd() ?: return null
        val ip = localIPv4(links(ctx))
        if (ip.isBlank()) return null
        val args = "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort>" +
            "<NewProtocol>TCP</NewProtocol><NewInternalPort>$port</NewInternalClient>$ip</NewInternalClient>" +
            "<NewEnabled>1</NewEnabled><NewPortMappingDescription>ChengYan MCP</NewPortMappingDescription>" +
            "<NewLeaseDuration>0</NewLeaseDuration>"
        soap(igd, "AddPortMapping", args)
        val public = DomainManager.publicIp().ifBlank { "网关公网 IP" }
        return Mapping("UPnP", public, port, "已通过 UPnP 映射 TCP $port → $ip:$port（永久租约）")
    }

    private fun upnpUnmap(ctx: Context, port: Int): String {
        val igd = discoverIgd() ?: return "未发现 IGD"
        soap(igd, "DeletePortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort><NewProtocol>TCP</NewProtocol>")
        return "已删除 TCP $port 映射"
    }

    // ---------- NAT-PMP（UDP 5351）----------

    private fun natPmp(ctx: Context, opcode: Byte, payload: ByteArray): ByteArray? {
        val gw = gatewayIPv4(ctx) ?: return null
        val socket = DatagramSocket()
        socket.soTimeout = 2500
        val req = byteArrayOf(0, opcode) + payload
        socket.send(DatagramPacket(req, req.size, InetSocketAddress(gw, 5351)))
        val buf = ByteArray(64)
        val reply = DatagramPacket(buf, buf.size)
        runCatching { socket.receive(reply) }.getOrElse { socket.close(); return null }
        socket.close()
        if (reply.length < 4) return null
        return buf.copyOfRange(0, reply.length)
    }

    private fun natPmpMap(ctx: Context, port: Int): Mapping? {
        // 先查公网地址（opcode 0）
        val pub = natPmp(ctx, 0, ByteArray(0))
        val ipv4 = if (pub != null && pub.size >= 8) {
            "${pub[4].toInt() and 0xFF}.${pub[5].toInt() and 0xFF}.${pub[6].toInt() and 0xFF}.${pub[7].toInt() and 0xFF}"
        } else DomainManager.publicIp()
        if (ipv4.isBlank()) return null
        // 申请映射 TCP（opcode 1）：port(2) + internal(2) + lifetime(4)
        val p = ByteArray(8)
        p[0] = (port shr 8).toByte(); p[1] = port.toByte()
        p[2] = (port shr 8).toByte(); p[3] = port.toByte()
        p[7] = 1 // 1 小时；持续服务可定期续约
        val r = natPmp(ctx, 1, p) ?: return null
        if (r.size < 12) return null
        if ((r[1].toInt() and 0x7F) != 0) return null // 非 success
        return Mapping("NAT-PMP", ipv4, port, "已通过 NAT-PMP 映射 TCP $port（租约 1 小时，需定期续约）")
    }

    private fun natPmpUnmap(ctx: Context, port: Int): String {
        val p = ByteArray(8)
        p[0] = (port shr 8).toByte(); p[1] = port.toByte()
        natPmp(ctx, 1, p)
        return "已发送撤销映射（port=0）"
    }

    /** 本机主动连自己的公网地址，粗略判断端口是否可达（部分路由器不支持 hairpin，仅供参考）。 */
    fun inboundProbe(address: String, port: Int): String = runCatching {
        val s = Socket()
        s.connect(InetSocketAddress(address.trim('[', ']'), port), 2500)
        s.close()
        "从本机连回 $address:$port 成功（hairpin 可用，端口大概率开放）"
    }.getOrElse { "从本机连回失败：${it.message}（也可能是路由器不支持 hairpin，不能据此判定公网不可达）" }
}
