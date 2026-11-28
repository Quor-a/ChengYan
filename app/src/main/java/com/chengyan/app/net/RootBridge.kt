package com.chengyan.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Root 通道（对标 zorv AI 的 Root 权限）：
 * 设备已 root（Magisk/KernelSU 等）时经 `su` 以 root uid 执行命令。
 * 执行通道优先级：root > shizuku > adb（三者都无需 App 被系统授权）。
 */
object RootBridge {

    @Volatile private var suProcess: Process? = null

    /** 设备是否可 root（探测 `id -u` 是否为 0）。 */
    fun available(): Boolean = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id -u"))
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
        val err = p.errorStream.bufferedReader(Charsets.UTF_8).readText()
        p.waitFor()
        out == "0"
    }.getOrDefault(false)

    /** root uid 执行命令（阻塞；每次经 su -c，简单可靠无长连接状态）。 */
    fun exec(cmd: String, timeoutMs: Long = 30_000): String? = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val out = p.inputStream.bufferedReader(Charsets.UTF_8)
        val err = p.errorStream.bufferedReader(Charsets.UTF_8)
        val sb = StringBuilder()
        val started = System.currentTimeMillis()
        while (true) {
            val line = out.readLine()
            if (line == null) {
                if (System.currentTimeMillis() - started > timeoutMs) break
                if (!p.isAlive) break
                Thread.sleep(30)
            } else sb.appendLine(line)
        }
        val errText = err.readText()
        p.waitFor()
        (sb.toString() + errText).trim()
    }.getOrNull()
}
