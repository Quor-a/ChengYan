@file:Suppress("unused")
package com.seltranbox.packager

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class SignConfig(val keystore: File, val alias: String, val storePassword: String, val keyPassword: String)

/**
 * L6 分发层：把 .sbox 原样注入 inrt 模板 APK 的 assets/project/，重新打包签名。
 * 借鉴 AutoX 的 inrt(template/standalone) + apkbuilder，但脚本包格式不变。
 *
 * 注意：改了 APK 内容必须重新签名，否则系统拒绝安装；
 * 私钥只留在发布机，绝不随模板 APK 分发。
 */
object ScriptPackBuilder {

    fun build(template: File, sbox: File, manifest: JSONObject, out: File, sign: SignConfig): File {
        require(template.isFile && sbox.isFile) { "模板或脚本包不存在" }
        val apkCfg = manifest.optJSONObject("build")?.optJSONObject("apk")
            ?: throw IllegalArgumentException("manifest.build.apk 未配置")
        val work = File(out.parentFile, ".build-" + System.currentTimeMillis())
        work.mkdirs()
        try {
            // 1) 展开模板 APK
            val expanded = File(work, "expanded")
            expanded.mkdirs()
            ZipFile(template).use { zf ->
                for (e in zf.entries()) {
                    val t = File(expanded, e.name)
                    if (!t.canonicalPath.startsWith(expanded.canonicalPath + File.separator)) continue
                    if (e.isDirectory) t.mkdirs() else { t.parentFile?.mkdirs(); zf.getInputStream(e).use { it.copyTo(t.outputStream()) } }
                }
            }

            // 2) 脚本包原样写入 assets/project/（与宿主加载时目录结构一致）
            val project = File(expanded, "assets/project")
            project.mkdirs()
            ZipFile(sbox).use { zf ->
                for (e in zf.entries()) {
                    val t = File(project, e.name)
                    if (!t.canonicalPath.startsWith(project.canonicalPath + File.separator)) continue
                    if (e.isDirectory) t.mkdirs() else { t.parentFile?.mkdirs(); zf.getInputStream(e).use { it.copyTo(t.outputStream()) } }
                }
            }

            // 3) 首次启动仍要用户授权：写默认能力/配置，不默认 granting
            File(project, "context.json").writeText(
                JSONObject().put("granted", org.json.JSONArray())
                    .put("note", "首次启动由 PermissionGateActivity 弹窗确认后覆盖")
                    .toString()
            )

            // 4) 改包名/版本/图标：二进制 AndroidManifest.xml 需用 aapt2 / apktool 处理，
            //    这里记录目标值，实际工程在 Gradle flavor 或构建脚本里完成。
            val targets = JSONObject()
                .put("packageName", apkCfg.optString("packageName"))
                .put("versionCode", apkCfg.optInt("versionCode", 1))
                .put("versionName", apkCfg.optString("versionName", "1.0.0"))
            File(work, "manifest-targets.json").writeText(targets.toString())

            // 5) 重新打包 → zipalign → apksigner V1+V2/V3
            val unsigned = File(work, "unsigned.apk")
            zipDir(expanded, unsigned)
            val aligned = File(work, "aligned.apk")
            runTool(listOf("zipalign", "-p", "-f", "4", unsigned.absolutePath, aligned.absolutePath))
            runTool(listOf(
                "apksigner", "sign",
                "--ks", sign.keystore.absolutePath,
                "--ks-key-alias", sign.alias,
                "--ks-pass", "pass:" + sign.storePassword,
                "--key-pass", "pass:" + sign.keyPassword,
                "--v1-signing-enabled", "true",
                "--v2-signing-enabled", "true",
                "--out", out.absolutePath,
                aligned.absolutePath,
            ))
            return out
        } finally {
            work.deleteRecursively()
        }
    }

    private fun zipDir(dir: File, out: File) {
        ZipOutputStream(out.outputStream()).use { zos ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val name = f.relativeTo(dir).path.replace(File.separatorChar, '/')
                zos.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    /** zipalign / apksigner 来自 Android SDK build-tools；发布机需配置 PATH。 */
    private fun runTool(cmd: List<String>) {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) throw IllegalStateException("${cmd[0]} 失败: $log")
    }
}
