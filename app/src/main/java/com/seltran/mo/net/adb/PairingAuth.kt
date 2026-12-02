package com.seltran.mo.net.adb

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** HKDF-SHA256(RFC 5869)。salt 为空时按 RFC 用 32 个零字节。（移植自 seltran PairingAuth.kt） */
object Hkdf {
    fun sha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt == null || salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var prev = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            mac.update(prev)
            mac.update(info)
            mac.update(counter.toByte())
            prev = mac.doFinal()
            val n = minOf(prev.size, length - pos)
            System.arraycopy(prev, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }
}

/**
 * 配对通道上的 AES-128-GCM:密钥 = HKDF(SPAKE2 密钥, 无 salt, "adb pairing_auth aes-128-gcm key", 16);
 * 12 字节 nonce 的前 8 字节放各自方向的序号(小端,从 0 起每条消息加一),其余为零;无附加数据,16 字节标签附在密文后。
 */
class PairingCipher(keyMaterial: ByteArray) {
    private val key = SecretKeySpec(Hkdf.sha256(keyMaterial, null, INFO, 16), "AES")
    private var encSeq = 0L
    private var decSeq = 0L

    fun encrypt(plain: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, encSeq++, plain)

    /** 认证失败抛 [javax.crypto.AEADBadTagException]。 */
    fun decrypt(sealed: ByteArray): ByteArray = run(Cipher.DECRYPT_MODE, decSeq, sealed).also { decSeq++ }

    private fun run(mode: Int, seq: Long, data: ByteArray): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) nonce[i] = (seq ushr (8 * i)).toByte()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, key, GCMParameterSpec(128, nonce))
        return c.doFinal(data)
    }

    companion object {
        private val INFO = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII)
    }
}

/**
 * 配对认证:SPAKE2 交换消息,得到密钥后建 [PairingCipher]。名字含结尾的 NUL,与设备端一致。
 *
 * SPAKE2 复用Seltran mo既有的纯 Java 实现 [Spake2]（BoringSSL spake25519 兼容；客户端=Alice
 * 用 "adb pair client"，服务端=Bob 用 "adb pair server"，与 seltran 语义一致）。
 * 与 seltran 的差异仅一处：密码在生成消息时传入（seltran 传构造器），语义不变。
 */
class PairingAuth private constructor(
    private val spake: Spake2,
    /** 我方 SPAKE2 交换消息（32 字节）。 */
    val message: ByteArray,
) {
    private var cipher: PairingCipher? = null

    fun initCipher(theirMessage: ByteArray) {
        check(cipher == null)
        cipher = PairingCipher(spake.processMsg(theirMessage, 64))
    }

    fun encrypt(data: ByteArray) = checkNotNull(cipher).encrypt(data)
    fun decrypt(data: ByteArray) = checkNotNull(cipher).decrypt(data)

    companion object {
        val CLIENT_NAME = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)
        val SERVER_NAME = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)

        fun client(password: ByteArray): PairingAuth {
            val spake = Spake2.newClient()
            return PairingAuth(spake, spake.generateMsg(password))
        }

        fun server(password: ByteArray): PairingAuth {
            val spake = Spake2.newServer()
            return PairingAuth(spake, spake.generateMsg(password))
        }
    }
}
