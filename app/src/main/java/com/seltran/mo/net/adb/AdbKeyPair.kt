package com.seltran.mo.net.adb

import android.content.Context
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

/**
 * ADB 主机身份（RSA 2048）（移植自 seltran AdbKeyPair.kt）。
 *
 * 两个必须对的细节（写错就连不上，且报错极不友好）：
 *
 * 1. **签名不是 `SHA256withRSA`**。ADB 的 AUTH 流程要求用
 *    `RSA/ECB/NoPadding` + **手写 PKCS#1 v1.5 填充**去「加密」设备给的 token。
 *    用标准签名 API 会被 adbd 一律拒绝（表现为再回一个 AUTH，也就是「用户没授权」）。
 *
 * 2. **公钥不是 X.509**。Android 直接 dump 了 C 结构体 `RSAPublicKey`：
 *    ```
 *    int      len;       // modulus 的 32 位字数，固定 64
 *    uint32_t n0inv;     // -1 / n[0] mod 2^32
 *    uint32_t n[64];     // modulus，小端字数组
 *    uint32_t rr[64];    // R^2 mod n，R = 2^2048，小端字数组
 *    int      exponent;  // 65537
 *    ```
 *    共 524 字节，Base64 后约 700 字符，AUTH(3) 发送时**末尾要补一个 NUL**。
 *
 * 参考：AOSP `adb_auth_host.cpp`、`android_pubkey.c`；dadb 的 `AdbKeyPair`（Apache-2.0）。
 *
 * 与Seltran mo现有 [AdbKeys] 的关系：**同一份身份**。这里不再独立生成密钥，而是从
 * `filesDir/adb/adbkey`（[AdbKeys] 首次生成并持久化的 PKCS#8 PEM）加载，
 * 公钥 payload / TLS 客户端证书都从同一把私钥推导——保证「配对时写入设备白名单的公钥」
 * 与「连接时签名 / TLS 客户端证书用的私钥」永远是同一对，不产生第二把钥匙。
 */
class AdbKeyPair private constructor(
    private val privateKey: PrivateKey,
    private val publicKey: RSAPublicKey,
    /** AUTH(3) 直接可用的公钥字节（Base64 文本 + 结尾 NUL）。 */
    val publicKeyPayload: ByteArray,
) {

    /**
     * 用私钥「签名」设备下发的 token。
     *
     * 实现等于 PKCS#1 v1.5 填充后做裸 RSA，不是哈希签名 —— token 本身就是待加密的摘要。
     */
    fun signToken(token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        // 先喂填充，再喂 token，拼成完整的一个 256 字节块
        cipher.update(pkcs1Padding(token.size))
        return cipher.doFinal(token)
    }

    private fun pkcs1Padding(tokenLength: Int): ByteArray {
        // SHA-1 的 DigestInfo：30 21 30 09 06 05 2b 0e 03 02 1a 05 00 04 14
        val digestInfo = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        val blockSize = KEY_BYTES
        val padLength = blockSize - tokenLength - 3 - digestInfo.size
        if (padLength < 8) throw IllegalStateException("token 过长（${tokenLength}B），无法构造 PKCS#1 填充")
        val out = ByteArray(blockSize - tokenLength)
        out[0] = 0x00
        out[1] = 0x01
        for (i in 0 until padLength) out[2 + i] = 0xFF.toByte()
        out[2 + padLength] = 0x00
        System.arraycopy(digestInfo, 0, out, 3 + padLength, digestInfo.size)
        return out
    }

    /** TLS 客户端证书 KeyManager（与私钥同对，来自 [AdbKeys.certPem]）。 */
    val keyManagers: Array<javax.net.ssl.KeyManager> by lazy {
        val certPem = AdbKeys.certPem(appContext!!) ?: throw IllegalStateException("ADB 证书缺失")
        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(java.io.ByteArrayInputStream(certPem.toByteArray(Charsets.UTF_8))) as java.security.cert.X509Certificate
        val chain = arrayOf(cert)
        val key = privateKey
        arrayOf<javax.net.ssl.KeyManager>(object : javax.net.ssl.X509KeyManager {
            override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<java.security.Principal>?, socket: java.net.Socket?): String = "adbkey"
            override fun chooseServerAlias(keyType: String?, issuers: Array<java.security.Principal>?, socket: java.net.Socket?): String? = null
            override fun getCertificateChain(alias: String?): Array<java.security.cert.X509Certificate>? = if (alias == "adbkey") chain else null
            override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == "adbkey") key else null
            override fun getClientAliases(keyType: String?, issuers: Array<java.security.Principal>?): Array<String> = arrayOf("adbkey")
            override fun getServerAliases(keyType: String?, issuers: Array<java.security.Principal>?): Array<String>? = null
        })
    }

    companion object {
        private const val KEY_BITS = 2048
        private const val KEY_BYTES = KEY_BITS / 8
        private const val KEY_WORDS = KEY_BYTES / 4

        /** Application context，由 App 启动时注入。 */
        @Volatile
        var appContext: Context? = null

        @Synchronized
        fun loadOrCreate(context: Context): AdbKeyPair {
            appContext = context.applicationContext
            // 与 AdbKeys 同源：ensure 会生成/加载 filesDir/adb/adbkey 的 PKCS#8 私钥
            val privateKey = AdbKeys.privateKey(context)
            val publicKey = derivePublicKey(privateKey)
            val pubText = java.util.Base64.getEncoder().encodeToString(toAndroidPubkey(publicKey))
            return AdbKeyPair(privateKey, publicKey, (pubText + "\u0000").toByteArray(Charsets.UTF_8))
        }

        /** 无 NUL 的公钥行（配对 PeerInfo 用）。 */
        fun publicKeyLine(context: Context): String {
            val kp = loadOrCreate(context)
            return String(kp.publicKeyPayload, Charsets.UTF_8).trimEnd('\u0000')
        }

        private fun derivePublicKey(privateKey: PrivateKey): RSAPublicKey {
            // 从 PKCS#8 的 CRT 参数里取 modulus 与 publicExponent 重新构造公钥，
            // 这样即使 .pub 文件丢失或被换过，也能保证公钥与私钥匹配
            val crt = privateKey as? java.security.interfaces.RSAPrivateCrtKey
                ?: throw IllegalStateException("私钥不是 CRT 格式，无法推导公钥")
            return KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)) as RSAPublicKey
        }

        /** C 结构体 `RSAPublicKey` 的 524 字节小端序列化（Android 专用格式）。 */
        private fun toAndroidPubkey(pubkey: RSAPublicKey): ByteArray {
            val r32 = BigInteger.ZERO.setBit(32)
            var n = pubkey.modulus
            val r = BigInteger.ZERO.setBit(KEY_WORDS * 32)
            var rr = r.modPow(BigInteger.valueOf(2), n)
            val rem32 = n.remainder(r32)
            // n0inv = -1 / n[0] mod 2^32
            val n0inv = rem32.modInverse(r32).negate().mod(r32)

            val wordsN = IntArray(KEY_WORDS)
            val wordsRr = IntArray(KEY_WORDS)
            for (i in 0 until KEY_WORDS) {
                var res = rr.divideAndRemainder(r32)
                rr = res[0]
                wordsRr[i] = res[1].toInt()

                res = n.divideAndRemainder(r32)
                n = res[0]
                wordsN[i] = res[1].toInt()
            }

            val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(KEY_WORDS)
            buf.putInt(n0inv.toInt())
            wordsN.forEach { buf.putInt(it) }
            wordsRr.forEach { buf.putInt(it) }
            buf.putInt(pubkey.publicExponent.toInt())
            return buf.array()
        }
    }
}
