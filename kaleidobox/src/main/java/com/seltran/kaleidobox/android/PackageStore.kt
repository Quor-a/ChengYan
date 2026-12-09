package com.seltran.kaleidobox.android

import android.content.Context
import android.util.Log
import com.seltran.kaleidobox.core.manifest.ManifestParser
import com.seltran.kaleidobox.core.registry.DirectoryPackageSource
import com.seltran.kaleidobox.core.registry.InstallSource
import com.seltran.kaleidobox.core.registry.PackageRecord
import com.seltran.kaleidobox.core.registry.PackageSource
import java.io.File

/**
 * 工具包的磁盘仓库。
 * ## 为什么必须有这一层
 * `PackageRegistry` 是纯内存的：App 一被系统回收、或者用户退出重进，「已安装」就全没了 ——
 * 包看起来"装不上/不完整"，实际只是没落盘。这里把每个包装成
 * ```
 * files/kaleidobox/packages/<pkgId>/<version>/
 *     kaleido.json      清单（恢复时据此重建 PackageRecord）
 *     classes.dex       端侧编译产出的代码（有则存）
 *     ...              包内其它文件（resources 等）
 * ```
 * 恢复时用 [DirectoryPackageSource] 直接读目录，`JvmDexEngine` 用 [openDexFile] 拿到 dex 文件。
 */
object PackageStore {

    private const val TAG = "KaleidoStore"
    private const val MANIFEST = "kaleido.json"

    fun root(ctx: Context): File =
        File(ctx.filesDir, "kaleidobox/packages").apply { mkdirs() }

    fun dirFor(ctx: Context, pkgId: String, version: String): File =
        File(root(ctx), "${safe(pkgId)}/${safe(version)}")

    /** 把内存包源写到磁盘；成功返回磁盘包源，失败返回 null（调用方继续用内存包源）。 */
    fun save(ctx: Context, pkgId: String, version: String, source: PackageSource): PackageSource? = runCatching {
        val dir = dirFor(ctx, pkgId, version)
        dir.deleteRecursively()
        dir.mkdirs()
        var written = 0
        source.list().forEach { rel ->
            // 防路径穿越：包内相对路径里出现 .. 一律跳过
            if (rel.contains("..")) return@forEach
            val bytes = source.read(rel) ?: return@forEach
            val f = File(dir, rel)
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
            written++
        }
        if (written == 0 || !File(dir, MANIFEST).isFile) {
            dir.deleteRecursively()
            null
        } else {
            Log.i(TAG, "包已落盘: $pkgId@$version（$written 个文件）")
            DirectoryPackageSource(dir)
        }
    }.getOrElse {
        Log.w(TAG, "包落盘失败 $pkgId@$version: ${it.message}")
        null
    }

    fun delete(ctx: Context, pkgId: String) {
        runCatching { File(root(ctx), safe(pkgId)).deleteRecursively() }
            .onFailure { Log.w(TAG, "删包目录失败 $pkgId: ${it.message}") }
    }

    /** 磁盘上所有包目录的 (pkgId, version, dir)。 */
    fun scan(ctx: Context): List<Triple<String, String, File>> {
        val out = mutableListOf<Triple<String, String, File>>()
        root(ctx).listFiles()?.forEach { pkgDir ->
            if (!pkgDir.isDirectory) return@forEach
            pkgDir.listFiles()?.forEach { verDir ->
                if (verDir.isDirectory && File(verDir, MANIFEST).isFile) {
                    out += Triple(pkgDir.name, verDir.name, verDir)
                }
            }
        }
        return out
    }

    /**
     * 进程启动时恢复所有落盘包。
     * 只恢复**能通过校验**的包：清单坏了 / 引擎不可用的直接跳过（不删盘，便于事后排查），
     * 并把原因打到日志里。
     */
    fun restore(ctx: Context, runtime: com.seltran.kaleidobox.core.KaleidoRuntime): Pair<Int, List<String>> {
        var ok = 0
        val failed = mutableListOf<String>()
        scan(ctx).forEach { (_, _, dir) ->
            val json = runCatching { File(dir, MANIFEST).readText() }.getOrNull()
            if (json == null) {
                failed += "${dir.name}: 清单读不出来"
                return@forEach
            }
            val parsed = runCatching { ManifestParser.parse(json) }.getOrNull()
            if (parsed == null) {
                failed += "${dir.name}: 清单解析失败"
                return@forEach
            }
            val source = DirectoryPackageSource(dir)
            val record = PackageRecord(
                manifest = parsed,
                installPath = dir.absolutePath,
                installedAt = File(dir, MANIFEST).lastModified(),
                enabled = enabledOf(ctx, parsed.id),
                source = InstallSource.BUILTIN,
                integrity = runCatching { source.digest(MANIFEST) }.getOrNull(),
            )
            if (runtime.adopt(record, source)) ok++ else failed += "${parsed.id}: 校验未通过"
        }
        Log.i(TAG, "恢复已安装包: $ok 个，跳过 ${failed.size} 个")
        return ok to failed
    }

    // ---- 启停状态（只有它需要跟包目录分开存，因为卸载时目录会被整个删掉）----

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("kaleidobox_installed", Context.MODE_PRIVATE)

    fun enabledOf(ctx: Context, pkgId: String): Boolean =
        prefs(ctx).getBoolean("enabled_$pkgId", true)

    fun setEnabled(ctx: Context, pkgId: String, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled_$pkgId", on).apply()
    }

    /** 目录名替换：包 id / 版本里可能出现 `/`、`:` 等文件系统非法字符。 */
    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
