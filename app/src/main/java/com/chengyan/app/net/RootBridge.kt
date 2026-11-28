package com.chengyan.app.net

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Root 通道 —— 设备已 root（Magisk / KernelSU / APatch）时经 `su` 以 root uid 执行命令。
 *
 * <h3>v1.9.39 修掉的两个真问题</h3>
 * <ol>
 *   <li>**每次探测都弹 root 授权框**：旧 available() 每次都执行 `su -c id -u`。
 *       设置页每重组一次、每次 `PrivilegedShell.statuses()` 都会触发一次 ——
 *       用户看到的就是「明明点过允许了，还在不停弹」。现在结果缓存，只有显式
 *       `available(force = true)` 才重新探测。</li>
 *   <li>**超时逻辑失效 → 可能永久挂住**：旧实现 `out.readLine()` 在无输出时会阻塞，
 *       而「超时」分支只在 EOF 之后才判断，等于没有超时。su 弹窗无人应答时直接把
 *       调用线程（往往就是 AI 工具线程）卡死。现在用后台线程抽干 stdout/stderr，
 *       主线程 `waitFor(timeout)`，超时 `destroyForcibly()`。</li>
 * </ol>
 */
object RootBridge {

    @Volatile private var cached: Boolean? = null

    /** 设备是否可 root。结果缓存；`force = true` 强制重新探测（会弹一次授权框）。 */
    fun available(force: Boolean = false): Boolean {
        if (!force) cached?.let { return it }
        val ok = runCatching { execRaw("id -u", 6_000)?.trim() == "0" }.getOrDefault(false)
        cached = ok
        return ok
    }

    /** root uid 执行命令（阻塞）。返回 stdout+stderr；失败/未授权返回 null。 */
    fun exec(cmd: String, timeoutMs: Long = 30_000): String? = execRaw(cmd, timeoutMs)

    private fun execRaw(cmd: String, timeoutMs: Long): String? {
        var p: Process? = null
        return runCatching {
            p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val proc = p!!
            val bos = ByteArrayOutputStream()
            // 后台抽干输出：不这样做的话 readLine() 会阻塞到 EOF，超时永远不生效
            val drain = Thread {
                runCatching {
                    val ins: InputStream = proc.inputStream
                    val buf = ByteArray(8192)
                    var n: Int
                    while (ins.read(buf).also { n = it } > 0) {
                        if (bos.size() < 512 * 1024) bos.write(buf, 0, n)
                    }
                }
            }
            drain.isDaemon = true
            drain.start()

            val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { proc.destroyForcibly() }
                drain.join(500)
                val partial = String(bos.toByteArray(), Charsets.UTF_8)
                if (partial.isBlank()) null else partial + "\n[__CY_TIMEOUT__]"
            } else {
                drain.join(800)
                String(bos.toByteArray(), Charsets.UTF_8).trim()
            }
        }.getOrNull()
    }

    /** 清理缓存（用户可能在 Magisk 里撤销授权）。 */
    fun invalidate() {
        cached = null
    }
}
