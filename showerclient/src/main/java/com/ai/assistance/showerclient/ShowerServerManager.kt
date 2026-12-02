package com.ai.assistance.showerclient

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Helper to manage the lifecycle of the Shower server (shower-server.jar) on the device.
 *
 * This implementation is host-agnostic: it relies only on [ShellRunner] and Binder
 * registration via [ShowerBinderRegistry]. The host app is responsible for:
 * - Providing a [ShellRunner] via [ShowerEnvironment.shellRunner]
 * - Packaging `shower-server.jar` into its assets
 */
object ShowerServerManager {

    private const val TAG = "ShowerServerManager"
    private const val ASSET_JAR_NAME = "shower-server.jar"
    private const val LOCAL_JAR_NAME = "shower-server.jar"

    private const val REMOTE_DIR = "/data/local/tmp"
    private const val REMOTE_JAR_PATH = "$REMOTE_DIR/shower-server.jar"
    private const val REMOTE_LOG_PATH = "$REMOTE_DIR/shower.log"

    @Volatile
    var additionalTargetPackages: Set<String> = emptySet()

    /**
     * 最近一次启动失败的**具体阶段与原因**（不成功时一定有值）。
     *
     * 上游只返回 Boolean，失败时调用方无从判断到底是解包失败、拷贝失败还是服务没回传
     * Binder，UI 只能给一句笼统的"启动失败"。这里逐阶段记录，UI/工具直接展示。
     */
    @Volatile
    var lastError: String? = null
        private set

    /**
     * Ensure the Shower server is started in the background.
     * Returns true if the start command was issued successfully and a Binder
     * was received within the timeout window.
     */
    suspend fun ensureServerStarted(context: Context): Boolean {
        lastError = null

        // 0) If we already have an alive Binder from the handoff broadcast, just reuse it.
        if (ShowerBinderRegistry.hasAliveService()) {
            ShowerLog.d(TAG, "Shower Binder already cached and alive, skipping start")
            return true
        }

        val runner = ShowerEnvironment.shellRunner
        if (runner == null) {
            lastError = "客户端没有配置 shell 通道（ShowerEnvironment.shellRunner 为空）"
            ShowerLog.e(TAG, "No ShellRunner configured in ShowerEnvironment; cannot start server")
            return false
        }

        val appContext = context.applicationContext

        // 1) 解包 jar 到**本 App 私有外部目录**。
        //    上游用的是 /sdcard/Download/Seltran OS，那需要 MANAGE_EXTERNAL_STORAGE（用户手动开启
        //    "所有文件访问"）才写得进去；本 App 只有清单声明、没有该授权，write 抛异常 →
        //    整个虚拟屏死在第一步。私有目录零权限可写，shell 侧同样可读。
        val jarFile = try {
            copyJar(appContext)
        } catch (e: Exception) {
            lastError = "解包 shower-server.jar 失败：${e.message}"
            ShowerLog.e(TAG, "Failed to copy shower-server.jar from assets", e)
            return false
        }

        // 2) Kill existing server (ignore errors about missing process).
        val killCmd = "pkill -f com.ai.assistance.shower.Main 2>/dev/null; true"
        ShowerLog.d(TAG, "Stopping existing Shower server (if any) with command: $killCmd")
        runner.run(killCmd, ShellIdentity.DEFAULT)

        // 3) Clean stale jar and log under /data/local/tmp.
        val cleanupCmd = "rm -f $REMOTE_JAR_PATH $REMOTE_LOG_PATH"
        val cleanupResult = runner.run(cleanupCmd, ShellIdentity.DEFAULT)
        if (!cleanupResult.success) {
            ShowerLog.w(
                TAG,
                "Cleanup may have failed (rc=${cleanupResult.exitCode}). out='${cleanupResult.stdout}'"
            )
        }

        // 4) Copy the jar to /data/local/tmp with shell identity, so the file is owned by shell.
        val copyCmd = "cp \"${jarFile.absolutePath}\" $REMOTE_JAR_PATH"
        ShowerLog.d(TAG, "Copying Shower jar with shell identity using command: $copyCmd")
        val copyResult = runner.run(copyCmd, ShellIdentity.SHELL)
        if (!copyResult.success) {
            // 兜底：部分 ROM 的 shell（uid 2000）看不到 /sdcard/Android/data/<pkg>，
            // 这时改用 base64 分片把字节直接灌进 /data/local/tmp，不依赖任何 sdcard 可见性。
            ShowerLog.w(TAG, "cp 失败（rc=${copyResult.exitCode}），改走 base64 分片推送：${copyResult.stdout.take(120)}")
            if (!pushJarBytes(runner, jarFile)) {
                lastError = "把 jar 放到 $REMOTE_JAR_PATH 失败（cp 与分片推送都没成功）：" +
                    copyResult.stdout.take(200) +
                    "\n源文件：${jarFile.absolutePath}（${jarFile.length()} 字节）"
                ShowerLog.e(TAG, "Failed to copy Shower jar: ${lastError}")
                return false
            }
        }

        // 5) Start app_process with CLASSPATH pointing to the jar.
        //    用 `( … & )` 子 shell 脱离：既不需要 nohup（部分 ROM 的 toybox 没有该 applet，
        //    写了会 127 直接失败），也不会让调用方等子进程的 pipe。
        val targetPackagesArg = (listOf(appContext.packageName) + additionalTargetPackages).joinToString(",")
        val startCmd =
            "(CLASSPATH=$REMOTE_JAR_PATH /system/bin/app_process / com.ai.assistance.shower.Main " +
                "$targetPackagesArg >$REMOTE_LOG_PATH 2>&1 &)"
        ShowerLog.d(TAG, "Starting Shower server with command: $startCmd")
        val startResult = runner.run(startCmd, ShellIdentity.SHELL)
        if (!startResult.success) {
            lastError = "启动 app_process 失败（rc=${startResult.exitCode}）：" +
                startResult.stdout.ifBlank { startResult.stderr }.take(200)
            ShowerLog.e(TAG, "Failed to start Shower server: ${lastError}")
            return false
        }

        // 6) Poll for up to 10 seconds for the Binder handoff broadcast.
        for (attempt in 0 until 50) { // 50 * 200ms = 10s
            delay(200)
            if (ShowerBinderRegistry.hasAliveService()) {
                ShowerLog.d(TAG, "Shower Binder cached and alive after ~${(attempt + 1) * 200}ms")
                return true
            }
        }

        // 7) 超时：把服务自己的日志尾部带出来，否则永远只能看到"启动失败"。
        val logTail = runCatching {
            runner.run("tail -n 40 $REMOTE_LOG_PATH 2>/dev/null", ShellIdentity.DEFAULT)
        }.getOrNull()
        val tailText = logTail?.stdout?.trim().orEmpty()
        lastError = buildString {
            append("服务进程 10 秒内没有回传 Binder。")
            append("\n握手广播接收次数=" + ShowerBinderRegistry.receiveCount)
            if (ShowerBinderRegistry.receiveCount == 0) {
                append("（广播没到接收端：action 不匹配，或系统拦了跨 uid 广播）")
            } else {
                append("（广播到了但 Binder 已死：服务进程可能已被杀）")
            }
            if (tailText.isBlank()) {
                append("\n服务日志为空：app_process 没跑起来（jar 路径不可执行 / shell 被拒）。")
            } else {
                append("\n服务日志：\n")
                append(tailText.takeLast(1200))
            }
        }
        ShowerLog.e(TAG, "Shower Binder was not received within the expected time. ${lastError}")
        return false
    }

    /**
     * Stop the Shower server process if running.
     */
    suspend fun stopServer(): Boolean {
        val runner = ShowerEnvironment.shellRunner
        if (runner == null) {
            ShowerLog.e(TAG, "No ShellRunner configured in ShowerEnvironment; cannot stop server")
            return false
        }
        val cmd = "pkill -f com.ai.assistance.shower.Main 2>/dev/null; true"
        val result = runner.run(cmd, ShellIdentity.DEFAULT)
        if (!result.success) {
            ShowerLog.e(TAG, "Failed to stop Shower server: ${result.stdout}")
        }
        return result.success
    }

    /**
     * 把 jar 字节用 base64 分片经 shell 直接写进 /data/local/tmp（不经过 sdcard）。
     *
     * 只在 `cp` 失败时使用：某些 ROM 的 shell 看不到 /sdcard/Android/data/<pkg>。
     * 分片 16KB，避免 binder transaction 1MB 上限被撑爆。
     */
    private suspend fun pushJarBytes(runner: ShellRunner, jarFile: File): Boolean {
        val b64 = android.util.Base64.encodeToString(
            jarFile.readBytes(),
            android.util.Base64.NO_WRAP,
        )
        val part = "$REMOTE_DIR/shower-server.jar.b64"
        if (!runner.run("rm -f $part $REMOTE_JAR_PATH", ShellIdentity.DEFAULT).success) return false
        val chunk = 16_000
        var i = 0
        while (i < b64.length) {
            val piece = b64.substring(i, minOf(i + chunk, b64.length))
            val r = runner.run("printf '%s' '$piece' >> $part", ShellIdentity.SHELL)
            if (!r.success) {
                ShowerLog.e(TAG, "分片推送失败于偏移 $i：${r.stdout.take(120)}")
                return false
            }
            i += chunk
        }
        val dec = runner.run(
            "base64 -d < $part > $REMOTE_JAR_PATH && rm -f $part && ls -l $REMOTE_JAR_PATH",
            ShellIdentity.SHELL,
        )
        ShowerLog.d(TAG, "分片推送完成：${dec.stdout.take(200)}")
        return dec.success
    }

    /**
     * Copy shower-server.jar from assets to the app's private external directory.
     *
     * 只用 `getExternalFilesDir`（= /sdcard/Android/data/<pkg>/files）：应用无需任何存储权限
     * 即可写，shell 侧（uid 2000）可读，能被 `cp` 到 /data/local/tmp。
     */
    private suspend fun copyJar(context: Context): File = withContext(Dispatchers.IO) {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw IOException("无法创建目录 ${baseDir.absolutePath}")
        }
        val outFile = File(baseDir, LOCAL_JAR_NAME)
        val expected = context.assets.open(ASSET_JAR_NAME).use { input ->
            FileOutputStream(outFile).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    total += read
                }
                output.flush()
                total
            }
        }
        val actual = outFile.length()
        if (actual != expected || actual <= 0L) {
            throw IOException("解包字节数不符（期望 $expected，实际 $actual）")
        }
        ShowerLog.d(TAG, "Copied $ASSET_JAR_NAME to ${outFile.absolutePath} ($actual bytes)")
        outFile
    }
}
