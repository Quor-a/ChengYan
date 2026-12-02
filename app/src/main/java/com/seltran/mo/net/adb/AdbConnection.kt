package com.seltran.mo.net.adb

import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * ADB 传输层抽象（对应 adbd 的一个 transport）。
 * USB Host 直连走 [com.seltran.mo.net.UsbAdbManager]（保留不动）；
 * 无线调试走 [TlsAdbTransport]（明文 CNXN → STLS → 同一 socket 升级 TLS 1.3）。
 */
interface AdbTransport : Closeable {
    val input: InputStream
    val output: OutputStream
    val name: String
}

/**
 * 无线调试 TLS 传输：明文 CNXN 触发 STLS，同一 socket 上升级 TLS（带客户端证书）。
 *
 * 升级完成后设备会**主动**发 CNXN（授权在证书验证阶段完成，客户端不能再回发 CNXN，
 * 否则设备会再次回 STLS 导致死锁）。因此 [TlsAdbTransport.open] 直接把设备这条 CNXN
 * 读出来交给上层，[AdbConnection] 用 [AdbConnection.connectTls] 接手，跳过重复握手。
 */
class TlsAdbTransport(
    private val host: String,
    private val port: Int,
    private val keyManagers: Array<javax.net.ssl.KeyManager>?,
    connectTimeoutMs: Int = 8_000,
) : AdbTransport {

    private val socket: Socket

    override lateinit var input: InputStream
        private set
    override lateinit var output: OutputStream
        private set

    /** TLS 升级后设备主动发来的 CNXN（含 maxPayload / features）。 */
    lateinit var deviceCnxn: AdbMessage
        private set

    /** TLS socket 的读超时（connectTls 探测 AUTH 时临时调短，避免空等 30s）。 */
    fun setSoTimeout(ms: Int) {
        runCatching { socket.soTimeout = ms }
    }

    override val name: String get() = "tls:$host:$port"

    init {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
        raw.soTimeout = 30_000
        var sock: Socket = raw
        try {
            val reader = AdbMessageReader(raw.getInputStream())
            val writer = AdbMessageWriter(raw.getOutputStream())
            writer.connect()

            val first = reader.read()
            if (first.command != AdbProtocol.CMD_STLS) {
                throw AdbConnectException("无线调试端口未响应 STLS（端口不对？）：${first.name}")
            }
            writer.stls(first.arg0)

            val sc = javax.net.ssl.SSLContext.getInstance("TLS")
            sc.init(keyManagers, arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
                override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {}
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
            }), java.security.SecureRandom())
            val tls = sc.socketFactory.createSocket(raw, host, port, true) as javax.net.ssl.SSLSocket
            tls.useClientMode = true
            tls.soTimeout = 30_000
            tls.startHandshake()
            sock = tls

            input = tls.getInputStream()
            output = tls.getOutputStream()
            socket = tls

            // 设备主动发 CNXN；读出来交给 AdbConnection.connectTls
            deviceCnxn = AdbMessageReader(input).read()
            if (deviceCnxn.command != AdbProtocol.CMD_CNXN) {
                throw AdbConnectException("TLS 升级后未收到 CNXN：${deviceCnxn.name}")
            }
        } catch (t: Throwable) {
            runCatching { sock.close() }
            throw t
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

/**
 * 一条 ADB 连接（移植自 seltran AdbConnection.kt）。
 *
 * 职责：
 *  - 握手：CNXN → AUTH（RSA）→ CNXN（TLS 路径下握手在 transport 内完成，见 connectTls）
 *  - 多流复用：一条连接上并发多条 stream（交互式 shell / sync / tcp）
 *  - 消息分发：OKAY / WRTE / CLSE 路由到对应 stream
 *
 * **协议节流硬约束**：WRTE 之后必须等到 OKAY 才能发下一个 WRTE。违反会被 adbd 直接 CLSE。
 * 这里用每条 stream 一个 [Semaphore] 实现，写操作天然串行。
 */
class AdbConnection(
    private val transport: AdbTransport,
    private val keyPair: AdbKeyPair?,
) : Closeable {

    private val reader = AdbMessageReader(transport.input)
    private val writer = AdbMessageWriter(transport.output)

    private val streams = HashMap<Int, AdbStream>()
    private val streamsLock = Any()
    private val nextLocalId = AtomicInteger(1)

    @Volatile
    private var closed = false

    private var readThread: Thread? = null

    /** 设备声明的 features（决定能不能用 shell v2、stat_v2 等）。 */
    var deviceFeatures: Set<String> = emptySet()
        private set

    /** 协商后的最大 payload。 */
    var maxPayload: Int = 4096
        private set

    val transportName: String get() = transport.name

    val isClosed: Boolean get() = closed

    /**
     * 完成握手与认证，然后启动读线程（明文 AUTH 路径）。
     *
     * @throws AdbAuthException 设备要求认证但我们没有密钥，或用户没在设备上点「允许」
     */
    fun connect() {
        writer.connect()

        var done = false
        var authRounds = 0
        while (!done) {
            val msg = try {
                reader.read()
            } catch (t: Throwable) {
                throw AdbConnectException("握手失败（读报文出错）：${t.message}", t)
            }

            when (msg.command) {
                AdbProtocol.CMD_CNXN -> {
                    maxPayload = minOf(msg.arg1.takeIf { it > 0 } ?: 4096, AdbProtocol.MAX_PAYLOAD)
                    deviceFeatures = parseFeatures(msg.payload)
                    Log.i(TAG, "已连接 ${transport.name} maxPayload=$maxPayload features=$deviceFeatures")
                    done = true
                }

                AdbProtocol.CMD_AUTH -> {
                    authRounds++
                    if (authRounds > 3) {
                        throw AdbAuthException(
                            "设备反复要求认证，已放弃。请在手机上确认已勾选「始终允许来自这台计算机的调试」后再试。"
                        )
                    }
                    authRounds = performAuth(msg, authRounds)
                    if (authRounds < 0) done = true
                }

                else -> throw AdbConnectException("握手收到意外报文：${msg.name}")
            }
        }

        startReadLoop()
    }

    /**
     * TLS 路径：握手与授权已在 [TlsAdbTransport] 的证书验证阶段完成，
     * 设备的 CNXN 已由 transport 读出，这里直接采纳并启动读线程。
     * 若设备仍回 AUTH（公钥未被信任），走与 [connect] 相同的 AUTH 循环。
     */
    fun connectTls(preCnxn: AdbMessage) {
        maxPayload = minOf(preCnxn.arg1.takeIf { it > 0 } ?: 4096, AdbProtocol.MAX_PAYLOAD)
        deviceFeatures = parseFeatures(preCnxn.payload)

        // 保险：个别 ROM 证书信任后仍发 AUTH TOKEN，照常应对。
        // 探测读超时调短（正常路径设备不会再发任何东西，不能空等满 30s）。
        val tlsTransport = transport as? TlsAdbTransport
        tlsTransport?.setSoTimeout(3_000)
        val maybeAuth = try {
            reader.read()
        } catch (_: java.net.SocketTimeoutException) {
            null
        } finally {
            tlsTransport?.setSoTimeout(30_000)
        }
        if (maybeAuth != null && maybeAuth.command == AdbProtocol.CMD_AUTH) {
            val r = performAuth(maybeAuth, 1)
            if (r >= 0) throw AdbAuthException("TLS 连接被设备拒绝（钥匙不被认），请重新配对")
        } else if (maybeAuth != null && maybeAuth.command != AdbProtocol.CMD_CNXN) {
            throw AdbConnectException("TLS 握手后收到意外报文：${maybeAuth.name}")
        }

        Log.i(TAG, "已连接(TLS) ${transport.name} maxPayload=$maxPayload features=$deviceFeatures")
        startReadLoop()
    }

    /**
     * 处理一轮 AUTH，返回下一轮计数；若已认证通过返回 -1。
     *
     * 流程（与 AOSP adb_auth_host.cpp 一致）：
     * 1. 收到 AUTH(TOKEN) → 用私钥签 token，回 AUTH(SIGNATURE)
     * 2. 设备还不认识我们 → 再收 AUTH(TOKEN) → 回 AUTH(RSAPUBLICKEY)，设备弹「允许调试」
     * 3. 用户点允许 → 收 CNXN；用户拒绝 → 再收 AUTH
     */
    private fun performAuth(tokenMsg: AdbMessage, round: Int): Int {
        val key = keyPair ?: throw AdbAuthException("设备要求认证，但本地没有 ADB 密钥")
        if (tokenMsg.arg0 != AdbProtocol.AUTH_TOKEN) {
            throw AdbProtocolException("不支持的 AUTH 类型：${tokenMsg.arg0}")
        }

        val signature = key.signToken(tokenMsg.payload)
        writer.auth(AdbProtocol.AUTH_SIGNATURE, signature)

        var msg = reader.read()
        if (msg.command == AdbProtocol.CMD_CNXN) {
            maxPayload = minOf(msg.arg1.takeIf { it > 0 } ?: 4096, AdbProtocol.MAX_PAYLOAD)
            deviceFeatures = parseFeatures(msg.payload)
            return -1
        }

        if (msg.command != AdbProtocol.CMD_AUTH) {
            throw AdbConnectException("认证过程中收到意外报文：${msg.name}")
        }

        writer.auth(AdbProtocol.AUTH_RSAPUBLICKEY, key.publicKeyPayload)
        Log.i(TAG, "已上报公钥，等待设备端确认（请在手机上点「允许」）")

        msg = reader.read()
        if (msg.command == AdbProtocol.CMD_CNXN) {
            maxPayload = minOf(msg.arg1.takeIf { it > 0 } ?: 4096, AdbProtocol.MAX_PAYLOAD)
            deviceFeatures = parseFeatures(msg.payload)
            return -1
        }

        if (msg.command == AdbProtocol.CMD_AUTH) {
            throw AdbAuthException(
                "设备拒绝了这台主机的公钥。请重新配对（系统设置里「撤销 USB 调试授权」也会清掉无线配对）。"
            )
        }

        throw AdbConnectException("认证后收到意外报文：${msg.name}")
    }

    private fun parseFeatures(payload: ByteArray): Set<String> {
        // 形如 device::ro.product.name=xxx;features=shell_v2,cmd,stat_v2
        val text = String(payload, Charsets.UTF_8).trimEnd('\u0000')
        val features = text.substringAfter("features=", "")
        if (features.isBlank()) return emptySet()
        return features.substringBefore(';').split(',').filter { it.isNotBlank() }.toSet()
    }

    private fun startReadLoop() {
        val t = Thread({
            try {
                while (!closed) {
                    val msg = reader.read()
                    dispatch(msg)
                }
            } catch (t: Throwable) {
                if (!closed) Log.w(TAG, "读线程结束：${t.message}")
            } finally {
                failAllStreams()
                close()
            }
        }, "adb-read-${transport.name}")
        t.isDaemon = true
        t.start()
        readThread = t
    }

    private fun dispatch(msg: AdbMessage) {
        when (msg.command) {
            AdbProtocol.CMD_OKAY -> {
                // 对方 OKAY(local=对方id, remote=我们id)
                findStream(msg.arg1)?.onOkay(msg.arg0)
            }

            AdbProtocol.CMD_WRTE -> {
                val stream = findStream(msg.arg1)
                stream?.onData(msg.payload)
                // 无论 stream 是否还在，都要回 OKAY，否则对方会卡住
                writer.okay(msg.arg1, msg.arg0)
            }

            AdbProtocol.CMD_CLSE -> {
                findStream(msg.arg1)?.onRemoteClose(msg.arg0)
                synchronized(streamsLock) { streams.remove(msg.arg1) }
            }

            else -> Log.d(TAG, "忽略报文：${msg.name}")
        }
    }

    private fun findStream(localId: Int): AdbStream? = synchronized(streamsLock) { streams[localId] }

    /**
     * 打开一条到指定服务的流（如交互式 `shell:`、`shell:ls`、`sync:`、`tcp:8080`）。
     *
     * @throws AdbConnectException 服务打不开
     */
    fun open(destination: String, timeoutMs: Long = 10_000): AdbStream {
        if (closed) throw AdbConnectException("连接已关闭")
        val localId = nextLocalId.getAndIncrement()
        val stream = AdbStream(localId, this, destination)
        synchronized(streamsLock) { streams[localId] = stream }

        writer.open(localId, destination)

        if (!stream.awaitOpen(timeoutMs)) {
            synchronized(streamsLock) { streams.remove(localId) }
            throw AdbConnectException("打开服务失败（超时）：$destination")
        }
        if (!stream.isOpen) {
            synchronized(streamsLock) { streams.remove(localId) }
            throw AdbConnectException("设备拒绝打开服务：$destination")
        }
        return stream
    }

    /** 打开一条持续存活的交互式 shell 流（不带命令，stdin/stdout 由调用方读写）。 */
    fun openInteractiveShell(timeoutMs: Long = 10_000): AdbStream = open("shell:", timeoutMs)

    /** 一次性执行命令并取回全部输出。 */
    fun exec(command: String, timeoutMs: Long = 60_000): String {
        val stream = open("shell:$command")
        try {
            return String(stream.readAll(timeoutMs), Charsets.UTF_8)
        } finally {
            stream.close()
        }
    }

    internal fun sendWrite(localId: Int, remoteId: Int, data: ByteArray) {
        writer.writeStream(localId, remoteId, data)
    }

    internal fun sendClose(localId: Int, remoteId: Int) {
        runCatching { writer.close(localId, remoteId) }
    }

    internal fun removeStream(localId: Int) {
        synchronized(streamsLock) { streams.remove(localId) }
    }

    private fun failAllStreams() {
        val all = synchronized(streamsLock) {
            val copy = streams.values.toList()
            streams.clear()
            copy
        }
        all.forEach { runCatching { it.onRemoteClose(0) } }
    }

    override fun close() {
        if (closed) return
        closed = true
        failAllStreams()
        runCatching { transport.close() }
        readThread?.interrupt()
    }

    companion object {
        private const val TAG = "AdbConnection"

        /** 无线调试入口：TLS 传输 + 交互式多流连接。阻塞，IO 线程调用。 */
        fun openWireless(host: String, port: Int, keyPair: AdbKeyPair, timeoutMs: Int = 10_000): AdbConnection {
            val transport = TlsAdbTransport(host, port, keyPair.keyManagers, timeoutMs)
            val conn = AdbConnection(transport, keyPair)
            try {
                conn.connectTls(transport.deviceCnxn)
            } catch (t: Throwable) {
                runCatching { conn.close() }
                throw t
            }
            return conn
        }
    }
}

/**
 * 一条服务流（移植自 seltran AdbStream）。
 *
 * 数据流模型：读线程把 WRTE 的 payload 塞进 [queue]，调用方从 queue 取；
 * 写侧用 [writePermit] 做 OKAY 节流。交互式 shell 即「持续 open 的流」：
 * 向 [write] 写入命令行，从 [read] 持续读输出。
 */
class AdbStream internal constructor(
    val localId: Int,
    private val connection: AdbConnection,
    val destination: String,
) {

    private val openLatch = CountDownLatch(1)
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val writePermit = Semaphore(1, true)

    /** 对方的流 id，收到第一个 OKAY 后才有值。 */
    @Volatile
    var remoteId: Int = 0
        private set

    @Volatile
    var isOpen: Boolean = false
        private set

    @Volatile
    private var remoteClosed = false

    private var openFailed = false

    internal fun onOkay(remote: Int) {
        if (remoteId == 0) remoteId = remote
        if (!isOpen) {
            isOpen = true
            openLatch.countDown()
        }
        runCatching { writePermit.release() }
    }

    internal fun onData(data: ByteArray) {
        if (data.isNotEmpty()) queue.offer(data)
    }

    internal fun onRemoteClose(remote: Int) {
        if (remote > 0 && remoteId == 0) remoteId = remote
        remoteClosed = true
        openFailed = !isOpen
        openLatch.countDown()
        runCatching { writePermit.release() }
    }

    internal fun awaitOpen(timeoutMs: Long): Boolean {
        val ok = openLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return ok && isOpen
    }

    /** 阻塞读一块数据；对端关闭且无剩余数据时返回 null。 */
    fun read(timeoutMs: Long = 30_000): ByteArray? {
        if (remoteClosed && queue.isEmpty()) return null
        val chunk = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
        if (chunk != null) return chunk
        return if (remoteClosed) null else ByteArray(0)
    }

    /** 读到对端关闭为止，把全部数据拼起来（带总超时）。 */
    fun readAll(timeoutMs: Long = 60_000): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val chunk = try {
                read(remaining)
            } catch (_: InterruptedException) {
                break
            } ?: break
            if (chunk.isNotEmpty()) out.write(chunk)
            if (remoteClosed && queue.isEmpty()) break
        }
        return out.toByteArray()
    }

    /** 写数据（自动按 maxPayload 分块，并在每块后等 OKAY）。 */
    fun write(data: ByteArray) {
        if (!isOpen) throw IOException("流未打开：$destination")
        val chunkSize = connection.maxPayload.coerceAtLeast(1024)
        var offset = 0
        while (offset < data.size) {
            if (remoteClosed) throw IOException("对端已关闭流：$destination")
            val size = minOf(chunkSize, data.size - offset)
            val chunk = data.copyOfRange(offset, offset + size)
            // 节流：等上一次写被 OKAY
            if (!writePermit.tryAcquire(10, TimeUnit.SECONDS)) {
                throw IOException("等待 OKAY 超时：$destination")
            }
            connection.sendWrite(localId, remoteId, chunk)
            offset += size
        }
    }

    /** 便捷写文本（自动补换行，交互式 shell 用）。 */
    fun writeLine(line: String) = write((line.trimEnd('\n') + "\n").toByteArray(Charsets.UTF_8))

    fun close() {
        if (remoteClosed) return
        remoteClosed = true
        connection.sendClose(localId, remoteId)
        connection.removeStream(localId)
    }
}
