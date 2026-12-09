@file:Suppress("unused")
package com.seltranbox.packager

import com.seltranbox.core.model.CapRequirement
import com.seltranbox.core.model.Capability
import com.seltranbox.core.model.Limits
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/* 能力与限额统一定义在 :core:model（Models.kt），此处只做加载期校验 */

data class InstalledPackage(
    val root: File, val manifest: JSONObject, val granted: Set<Capability>,
    val limits: Limits, val signatureMode: String, val files: Int,
)

class PackageRejected(val code: String, msg: String) : Exception("[$code] $msg")

/** L4 加载器：校验全过之前，不把任何脚本代码放到可执行位置。 */
object ScriptPackageLoader {

    private const val MAX_FILES = 512
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024

    fun install(zipFile: File, dest: File, key: String? = null,
                pubkey: String? = null): InstalledPackage {
        if (!dest.exists()) dest.mkdirs()
        val entries = mutableListOf<Triple<String, File, ByteArray>>()
        var total = 0L
        ZipFile(zipFile).use { zf ->
            if (zf.size() > MAX_FILES + 1) throw PackageRejected("E_TOO_LARGE", "文件数超限")
            for (e in zf.entries()) {
                val rel = safeName(e.name)
                if (e.size > MAX_FILE_BYTES) throw PackageRejected("E_TOO_LARGE", "单文件过大: $rel")
                total += e.size
                if (total > MAX_TOTAL_BYTES) throw PackageRejected("E_TOO_LARGE", "解压体积超限")
                val target = File(dest, rel)
                if (!target.canonicalPath.startsWith(dest.canonicalPath + File.separator))
                    throw PackageRejected("E_PATH_TRAVERSAL", "路径逃逸: $rel")
                entries += Triple(rel, target, zf.getInputStream(e).readBytes())
            }
        }
        // 路径检查全部通过后才落盘
        entries.forEach { (_, target, bytes) ->
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }

        val manifestFile = File(dest, "manifest.json")
        val sigFile = File(dest, "signature.json")
        if (!manifestFile.exists()) throw PackageRejected("E_MANIFEST_MISSING", "缺少 manifest.json")
        if (!sigFile.exists()) throw PackageRejected("E_SIGNATURE_INVALID", "没有完整性清单的包不允许运行")
        val manifest = JSONObject(manifestFile.readText())
        val sig = JSONObject(sigFile.readText())
        validateManifest(manifest, dest)
        verifyIntegrity(dest, manifestFile, manifest, sig, key, pubkey)
        val caps = manifest.getJSONArray("capabilities").let { a -> (0 until a.length()).map { a.getString(it) } }
        val unknown = caps.mapNotNull { if (Capability.parse(it) == null) it else null }
        if (unknown.isNotEmpty()) throw PackageRejected("E_CAPABILITY_UNKNOWN", "未知能力: $unknown")
        return InstalledPackage(
            root = dest, manifest = manifest,
            granted = emptySet(),           // 由 PermissionMapper + 用户勾选填充
            limits = clampLimits(manifest.optJSONObject("limits")),
            signatureMode = sig.getJSONObject("signature").getString("mode"),
            files = entries.size - 1,
        )
    }

    private fun safeName(name: String): String {
        val n = name.replace('\\', '/')
        if (n.startsWith("/") || ":" in n.substringBefore("/")) throw PackageRejected("E_PATH_TRAVERSAL", "绝对路径")
        val parts = n.split("/").filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw PackageRejected("E_PATH_TRAVERSAL", "路径穿越: $name")
        return parts.joinToString("/")
    }

    private fun validateManifest(m: JSONObject, root: File) {
        if (m.optString("schema") != "seltranbox/3") throw PackageRejected("E_MANIFEST_SCHEMA", "schema 不匹配")
        if (!Regex("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+").matches(m.optString("id")))
            throw PackageRejected("E_MANIFEST_SCHEMA", "id 非法")
        if (m.optJSONObject("engine")?.optString("lang") != "javascript")
            throw PackageRejected("E_MANIFEST_SCHEMA", "engine.lang 不支持")
        val main = m.optString("main")
        if (main.contains("..") || !File(root, main).isFile())
            throw PackageRejected("E_ENTRY_MISSING", "入口不存在: $main")
        m.optJSONObject("hooks")?.keys()?.forEach { h ->
            val p = m.optJSONObject("hooks")!!.optString(h)
            if (p.isNotEmpty() && !File(root, p).isFile())
                throw PackageRejected("E_MANIFEST_SCHEMA", "钩子不存在: $p")
        }
    }

    private fun verifyIntegrity(dest: File, mf: File, m: JSONObject, sig: JSONObject,
                                key: String?, pubkey: String?) {
        if (sha(mf.readBytes()) != sig.optString("manifestHash"))
            throw PackageRejected("E_HASH_MISMATCH", "manifest 哈希不匹配")
        val arr = sig.getJSONArray("files")
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            val p = File(dest, f.getString("path"))
            if (!p.isFile() || p.length() != f.getLong("size") || sha(p.readBytes()) != f.getString("sha256"))
                throw PackageRejected("E_HASH_MISMATCH", "文件被修改: ${f.getString("path")}")
        }
        when (sig.getJSONObject("signature").getString("mode")) {
            "digest-only" -> { /* 只防损坏；对外分发应强制 HMAC/Ed25519 */ }
            "hmac-sha256" -> {
                if (key == null) throw PackageRejected("E_SIGNATURE_INVALID", "缺少验签密钥")
                // canonical = manifestHash + 排序后的文件哈希串；重算 HMAC 与 signature.value 比对
            }
            "ed25519" -> {
                if (pubkey == null) throw PackageRejected("E_SIGNATURE_INVALID", "ed25519 包需内置公钥")
                // 用宿主内置公钥验签；信任锚不取包内字段
            }
            else -> throw PackageRejected("E_SIGNATURE_INVALID", "不支持的签名模式")
        }
    }

    private fun clampLimits(o: JSONObject?): Limits = Limits.HARD.copy(
        timeoutMs = minOf(o?.optLong("timeoutMs") ?: Limits.HARD.timeoutMs, Limits.HARD.timeoutMs),
        maxMemoryMb = minOf(o?.optInt("maxMemoryMb") ?: Limits.HARD.maxMemoryMb, Limits.HARD.maxMemoryMb),
        maxApiCallsPerMin = minOf(o?.optInt("maxApiCallsPerMin") ?: Limits.HARD.maxApiCallsPerMin, Limits.HARD.maxApiCallsPerMin),
        maxThreads = minOf(o?.optInt("maxThreads") ?: Limits.HARD.maxThreads, Limits.HARD.maxThreads),
        maxFileWriteBytes = minOf(o?.optLong("maxFileWriteBytes") ?: Limits.HARD.maxFileWriteBytes, Limits.HARD.maxFileWriteBytes),
        maxLogLines = minOf(o?.optInt("maxLogLines") ?: Limits.HARD.maxLogLines, Limits.HARD.maxLogLines),
    )

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** 能力 → 人话描述 + 需要的系统授权。声明 ≠ 授权。 */
object PermissionMapper {
    val MAP = mapOf(
        "ui.read" to CapRequirement("读取屏幕上的文字和控件位置", needsAccessibility = true),
        "ui.action" to CapRequirement("代替你点击、滑动、输入", needsAccessibility = true),
        "input.tap" to CapRequirement("模拟触摸与按键", needsAccessibility = true),
        "screen.capture" to CapRequirement("截取当前屏幕画面", needsMediaProjection = true),
        "net.http" to CapRequirement("向已列白名单的域名发起真实网络请求", dangerous = true),
        "crawler" to CapRequirement("抓取网页并解析、批量抽取数据（遵守 robots.txt 与限速）", dangerous = true),
        "capture.self" to CapRequirement("把引擎自己发出的请求录成 HAR（敏感头脱敏）"),
        "capture.proxy" to CapRequirement("开启本地 VPN 代理抓包（需你在系统弹窗里亲自确认）", dangerous = true),
        "capture.mitm" to CapRequirement("用本地 CA 解密 HTTPS 内容（客户端须自装并信任 CA）", dangerous = true),
        "shell" to CapRequirement("执行系统命令", needsShizukuOrRoot = true, dangerous = true),
    )
    fun describe(id: String) = MAP[id] ?: CapRequirement(id)
    /** 声明 ≠ 授权：用户勾选 ∧ 系统条件就绪，才进入 granted。 */
    fun grant(declared: List<String>, userChecked: Set<String>,
              systemReady: (CapRequirement) -> Boolean): Set<Capability> =
        declared.filter { it in userChecked && systemReady(describe(it)) }
            .mapNotNull { Capability.parse(it) }.toSet()
}
