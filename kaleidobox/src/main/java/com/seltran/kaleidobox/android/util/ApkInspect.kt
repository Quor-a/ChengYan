package com.seltran.kaleidobox.android.util

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

/**
 * APK 静态分析：纯 JVM 实现，不依赖 aapt / apktool，装了就能在手机上跑。
 *
 * 三件事：
 *  1. [manifestText] —— 把 AndroidManifest.xml 从**二进制 AXML** 解成可读 XML 文本；
 *  2. [dexStrings]   —— 从 DEX 里捞可读字符串（类名/字段名/提示文案/URL），逆向时最先看的就是它；
 *  3. [zipGroups]    —— 按 dex / so / res / assets / META-INF 分组统计压缩包内容。
 *
 * AXML 的格式（AOSP resource 格式）：
 * ```
 * chunk: type(u16) headerSize(u16) size(u32) payload
 * 0x0003 XML      —— 文件头，size = 整个文件
 * 0x0001 StringPool
 * 0x0102 StartElement：lineNumber(u32) comment(u32) ns(u32) name(u32)
 *                      attrStart(u16) attrSize(u16) attrCount(u16) idIdx(u16) classIdx(u16) styleIdx(u16)
 *                      每个属性 20 字节：ns(u32) name(u32) rawValue(u32) size(u16) res0(u8) type(u8) data(u32)
 * 0x0103 EndElement
 * ```
 * 值类型：0x03 字符串池下标、0x10 十进制整数、0x11 十六进制、0x12 布尔、0x01 资源引用、
 * 0x04 float、0x05 尺寸。取不到 rawValue 时退回 typed data —— 与 aapt dump xmltree 的口径一致。
 */
object ApkInspect {

    private const val T_XML = 0x0003
    private const val T_STRING_POOL = 0x0001
    private const val T_START_NS = 0x0100
    private const val T_END_NS = 0x0101
    private const val T_START_EL = 0x0102
    private const val T_END_EL = 0x0103

    // ------------------------------------------------------------ 清单

    /** 解出 AndroidManifest.xml 的可读 XML；失败返回 null（不是 APK / 清单被加固）。 */
    fun manifestText(apkPath: String): String? = runCatching {
        ZipFile(apkPath).use { zf ->
            val entry = zf.getEntry("AndroidManifest.xml") ?: return@runCatching null
            val bytes = zf.getInputStream(entry).use { it.readBytes() }
            decodeAxml(bytes)
        }
    }.getOrNull()

    private fun decodeAxml(src: ByteArray): String {
        if (src.size < 12) return ""
        val buf = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        if ((buf.getShort(0).toInt() and 0xFFFF) != T_XML) return ""
        var strings: List<String> = emptyList()
        val out = StringBuilder()
        val stack = ArrayDeque<String>()
        var pos = 8
        while (pos + 8 <= src.size) {
            val cType = buf.getShort(pos).toInt() and 0xFFFF
            val cHeader = buf.getShort(pos + 2).toInt() and 0xFFFF
            val cSize = buf.getInt(pos + 4)
            if (cSize <= 8 || pos + cSize > src.size) break
            when (cType) {
                T_STRING_POOL -> strings = readStringPool(buf, pos, cHeader, cSize)
                T_START_EL -> {
                    if (pos + 32 <= src.size) {
                        val nameIdx = buf.getInt(pos + 20)
                        val attrStart = buf.getShort(pos + 24).toInt() and 0xFFFF
                        val attrSize = buf.getShort(pos + 26).toInt() and 0xFFFF
                        val attrCount = buf.getShort(pos + 28).toInt() and 0xFFFF
                        val tag = strings.getOrNull(nameIdx).orEmpty().ifBlank { "?" }
                        val sb = StringBuilder()
                        sb.append("  ".repeat(stack.size)).append('<').append(tag)
                        val base = pos + 16 + attrStart
                        for (i in 0 until attrCount) {
                            val a = base + i * (if (attrSize > 0) attrSize else 20)
                            if (a + 20 > src.size) break
                            val attrName = strings.getOrNull(buf.getInt(a + 4)).orEmpty()
                            val rawIdx = buf.getInt(a + 8)
                            val dataType = buf.get(a + 15).toInt() and 0xFF
                            val data = buf.getInt(a + 16)
                            val value = when {
                                rawIdx >= 0 -> strings.getOrNull(rawIdx).orEmpty()
                                dataType == 0x03 -> strings.getOrNull(data).orEmpty()
                                dataType == 0x12 -> if (data != 0) "true" else "false"
                                dataType == 0x10 -> data.toString()
                                dataType == 0x11 -> "0x%08x".format(data)
                                dataType == 0x01 -> "@0x%08x".format(data)
                                dataType == 0x04 -> java.lang.Float.intBitsToFloat(data).toString()
                                else -> data.toString()
                            }
                            if (attrName.isNotBlank()) {
                                sb.append(' ').append(attrName).append("=\"").append(value).append('"')
                            }
                        }
                        sb.append('>')
                        out.appendLine(sb)
                        stack.addLast(tag)
                    }
                }
                T_END_EL -> {
                    if (pos + 24 <= src.size) {
                        val nameIdx = buf.getInt(pos + 20)
                        val tag = strings.getOrNull(nameIdx).orEmpty()
                        if (stack.isNotEmpty()) stack.removeLast()
                        out.appendLine("  ".repeat(stack.size) + "</" + tag.ifBlank { "?" } + ">")
                    }
                }
                T_START_NS, T_END_NS -> Unit
            }
            pos += cSize
        }
        return out.toString()
    }

    private fun readStringPool(buf: ByteBuffer, pos: Int, headerSize: Int, chunkSize: Int): List<String> {
        val count = buf.getInt(pos + 8)
        if (count <= 0 || count > 200_000) return emptyList()
        val flags = buf.getInt(pos + 16)
        val stringsStart = buf.getInt(pos + 20)
        val utf8 = (flags and 0x100) != 0
        val limit = pos + chunkSize
        val offsetsBase = pos + headerSize
        val out = ArrayList<String>(count)
        for (i in 0 until count) {
            val offPos = offsetsBase + i * 4
            if (offPos + 4 > limit) break
            var p = pos + stringsStart + buf.getInt(offPos)
            if (p < 0 || p >= limit) { out.add(""); continue }
            runCatching {
                if (utf8) {
                    var len = buf.get(p).toInt() and 0xFF
                    p += 1
                    if (len and 0x80 != 0) {
                        len = ((len and 0x7F) shl 8) or (buf.get(p).toInt() and 0xFF)
                        p += 1
                    }
                    var bytes = buf.get(p).toInt() and 0xFF
                    p += 1
                    if (bytes and 0x80 != 0) {
                        bytes = ((bytes and 0x7F) shl 8) or (buf.get(p).toInt() and 0xFF)
                        p += 1
                    }
                    if (bytes < 0 || p + bytes > limit) { out.add(""); return@runCatching }
                    val arr = ByteArray(bytes) { buf.get(p + it) }
                    out.add(String(arr, Charsets.UTF_8))
                } else {
                    var len = buf.getShort(p).toInt() and 0xFFFF
                    p += 2
                    if (len and 0x8000 != 0) {
                        len = ((len and 0x7FFF) shl 16) or (buf.getShort(p).toInt() and 0xFFFF)
                        p += 2
                    }
                    if (len < 0 || p + len * 2 > limit) { out.add(""); return@runCatching }
                    val chars = CharArray(len) {
                        buf.getShort(p + it * 2).toInt().toChar()
                    }
                    out.add(String(chars))
                }
            }.onFailure { out.add("") }
        }
        return out
    }

    // ------------------------------------------------------------ DEX 字符串

    /**
     * 从各 DEX 里捞可读字符串。
     *
     * DEX 的字符串表是 MUTF-8、以 uleb128 长度前缀开头，逐条解析要处理变长整数；
     * 逆向到「想知道里面写了什么」这一步时，直接按可打印字符切段更稳、更快，
     * 也不会因为个别畸形字节整包失败。类名（Lcom/xx/yy;）与中文提示都会照原样出来。
     */
    fun dexStrings(apkPath: String, cap: Int = 400): List<String> = runCatching {
        val found = LinkedHashSet<String>()
        ZipFile(apkPath).use { zf ->
            val dex = zf.entries().toList().filter { it.name.endsWith(".dex") }.sortedBy { it.name }
            for (e in dex) {
                if (found.size >= cap) break
                val bytes = zf.getInputStream(e).use { it.readBytes() }
                val run = java.io.ByteArrayOutputStream()
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    // 可打印 ASCII 或 UTF-8 多字节（0x80..0xFF）都算「字符串的一部分」，
                    // 整段一起按 UTF-8 解 —— 逐字节转 Char 会把中文变成乱码。
                    if (v in 0x20..0x7E || v >= 0x80) {
                        run.write(v)
                    } else {
                        if (run.size() >= 6) addCandidate(found, run.toByteArray(), cap)
                        run.reset()
                    }
                    if (found.size >= cap) break
                }
                if (run.size() >= 6) addCandidate(found, run.toByteArray(), cap)
            }
        }
        found.toList()
    }.getOrDefault(emptyList())

    private fun addCandidate(set: MutableSet<String>, bytes: ByteArray, cap: Int) {
        if (set.size >= cap) return
        val s = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()?.trim() ?: return
        // 非法 UTF-8 会被替换成 U+FFFD，这种串没有阅读价值，直接丢
        if (s.length < 6 || s.contains('\uFFFD')) return
        set.add(s)
    }

    // ------------------------------------------------------------ 压缩包结构

    /** 分组统计：dex / so / res / assets / META-INF / 其他，按未压缩体积降序。 */
    fun zipGroups(apkPath: String): Map<String, List<Triple<String, Long, Long>>> = runCatching {
        val groups = linkedMapOf(
            "dex" to mutableListOf<Triple<String, Long, Long>>(),
            "so" to mutableListOf<Triple<String, Long, Long>>(),
            "res" to mutableListOf<Triple<String, Long, Long>>(),
            "assets" to mutableListOf<Triple<String, Long, Long>>(),
            "meta" to mutableListOf<Triple<String, Long, Long>>(),
            "other" to mutableListOf<Triple<String, Long, Long>>(),
        )
        ZipFile(apkPath).use { zf ->
            zf.entries().toList().filter { !it.isDirectory }.forEach { e ->
                val n = e.name
                val item = Triple(n, e.size, e.compressedSize)
                val key = when {
                    n.endsWith(".dex") -> "dex"
                    n.endsWith(".so") -> "so"
                    n.startsWith("res/") -> "res"
                    n.startsWith("assets/") -> "assets"
                    n.startsWith("META-INF/") -> "meta"
                    else -> "other"
                }
                groups.getValue(key).add(item)
            }
        }
        groups.mapValues { (_, v) -> v.sortedByDescending { it.second } }
    }.getOrDefault(emptyMap())

    /** 是否有 v1 签名（META-INF 下的 .RSA / .DSA / .EC 三选一）。 */
    fun hasV1Signature(apkPath: String): Boolean = runCatching {
        ZipFile(apkPath).use { zf ->
            zf.entries().toList().any {
                val n = it.name.uppercase()
                n.startsWith("META-INF/") && (n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))
            }
        }
    }.getOrDefault(false)

    // ------------------------------------------------------------ 证书

    /** 签名证书明细：主体/签发者/序列号/有效期/指纹/算法。 */
    fun certInfo(signatureBytes: List<ByteArray>): List<Map<String, String>> {
        val cf = CertificateFactory.getInstance("X.509")
        return signatureBytes.mapNotNull { bytes ->
            runCatching {
                val c = cf.generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
                mapOf(
                    "subject" to c.subjectDN.name,
                    "issuer" to c.issuerDN.name,
                    "serial" to c.serialNumber.toString(16),
                    "notBefore" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                        .format(c.notBefore),
                    "notAfter" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                        .format(c.notAfter),
                    "sigAlg" to c.sigAlgName,
                    "pubKey" to c.publicKey.algorithm,
                    "sha256" to MessageDigest.getInstance("SHA-256").digest(bytes).toHex(),
                    "sha1" to MessageDigest.getInstance("SHA-1").digest(bytes).toHex(),
                )
            }.getOrNull()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

    /** 粗略判断是否有加固/保护（DEX 只有一两个且很小、或 assets 里有常见加固包名）。 */
    fun hardeningHint(apkPath: String, dexSizes: List<Long>): String {
        val smallDex = dexSizes.isNotEmpty() && dexSizes.maxOrNull() ?: 0L < 200_000L
        val marks = runCatching {
            ZipFile(apkPath).use { zf ->
                zf.entries().toList().map { it.name.lowercase() }.filter { n ->
                    listOf("libjiagu", "libshell", "libprotect", "libdexprotect", "libexec", "libnesec",
                        "libmobisec", "libtup", "classes0.dex", "libsecexe")
                        .any { m -> n.contains(m) }
                }.take(3)
            }
        }.getOrDefault(emptyList())
        return when {
            marks.isNotEmpty() -> "疑似加固：" + marks.joinToString("、")
            smallDex -> "DEX 很小（最大 ${dexSizes.maxOrNull() ?: 0} B），可能被加固或只有壳"
            else -> ""
        }
    }

    /** 目录里是否有这个文件（拉取后的包校验用）。 */
    fun exists(path: String): Boolean = runCatching { File(path).isFile }.getOrDefault(false)
}
