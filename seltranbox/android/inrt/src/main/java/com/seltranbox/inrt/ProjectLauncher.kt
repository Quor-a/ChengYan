package com.seltranbox.inrt

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.seltranbox.packager.InstalledPackage
import com.seltranbox.packager.ScriptPackageLoader
import java.io.File

/**
 * 独立 APK 启动链（对应 AutoX inrt 的 template/standalone 双 flavor）：
 *   ScriptBoxApp 初始化 → SplashActivity 权限门 → ProjectLauncher 暂存 assets/project/
 *   → ScriptPackageLoader.install() → 用户授权 → ScriptRuntime 跑 main.js
 *
 * 关键点：脚本包原样注入 assets/project/，格式与宿主加载时完全一致；
 * 首次启动仍要弹能力授权，不因为「已打包」就默认 granting。
 */
object ProjectLauncher {

    fun installFromAssets(context: Context): InstalledPackage {
        val dest = File(context.filesDir, "packages/embedded")
        if (!File(dest, "manifest.json").exists()) {
            dest.mkdirs()
            context.assets.list("project")?.forEach { name ->
                copyAsset(context, "project/$name", File(dest, name))
            }
        }
        val manifestBytes = File(dest, "manifest.json").readBytes()
        // 复用与宿主同一套校验：路径、schema、逐文件哈希、签名
        // 实际工程把 assets/project/ 先打成临时 .sbox 再交给 ScriptPackageLoader.install
        return ScriptPackageLoader.install(
            buildTempSbox(context, dest),
            File(context.filesDir, "packages/installed"),
            key = null,
        ).also { _ ->
            // granted 由 PermissionGateActivity 的用户勾选结果填充
            require(manifestBytes.isNotEmpty()) { "空的脚本包" }
        }
    }

    private fun copyAsset(context: Context, asset: String, target: File) {
        if (context.assets.list(asset)?.isNotEmpty() == true) {
            target.mkdirs()
            context.assets.list(asset)?.forEach { copyAsset(context, "$asset/$it", File(target, it)) }
        } else {
            target.parentFile?.mkdirs()
            context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }

    private fun buildTempSbox(context: Context, dir: File): File {
        val out = File(context.cacheDir, "embedded.sbox")
        java.util.zip.ZipOutputStream(out.outputStream()).use { zos ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                zos.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(dir).path))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return out
    }
}

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 1) 检查无障碍 / 截图 / 通知权限
        // 2) 展示 manifest.capabilities 的人话清单，用户逐项勾选
        // 3) ProjectLauncher.installFromAssets() → ScriptRuntime 启动 main.js
        // 权限未齐时停留在本页并给出「去设置」按钮，不静默提权
    }
}
