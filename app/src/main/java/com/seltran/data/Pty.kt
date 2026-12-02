package com.seltran.data

import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 真 PTY（forkpty）——Seltran独立实现。
 *
 * 关键：这不是 ProcessBuilder 的管道，而是 JNI forkpty 出来的真终端：
 * 有 controlling tty，^C 发 SIGINT，isatty=1，行规程由内核完成。
 * 静态 busybox sh 直接作为 PTY 子进程运行，不需要 proot。
 */
class Pty(
    val process: Process,
    val masterFd: FileDescriptor,
    val pid: Int,
) {
    val stdout: InputStream = FileInputStream(masterFd)
    val stdin: OutputStream = FileOutputStream(masterFd)

    // 🔴 探活语义修正：kill(pid,0) 对 zombie 也返回成功——旧实现把「已退出未回收」的
    //    进程当活的，导致 ensure() 不重建、fd 泄漏、终端黑屏。改用 waitpid(WNOHANG) 语义。
    @Volatile private var reaped = false

    fun isAlive(): Boolean {
        if (reaped) return false
        val rc = Companion.waitPidTimeout(pid, 0)   // 0 超时：立即返回，不轮询
        if (rc == -1) { reaped = true; return false }  // ECHILD：已被回收
        if (rc >= 0) { reaped = true; return false }   // 已退出（本次被回收）
        return rc == -2                                // -2=仍运行
    }

    /**
     * PTY master 当前可读字节数。
     *
     * 🔴 不要用 `FileInputStream.available()`：libcore 对字符设备/PTY 的实现在部分 ROM
     *    恒返回 0，poll() 于是一次字节都读不到，shell 明明在输出，界面却永远空白。
     *    这里走 native ioctl(FIONREAD)（pty.c 里 getAvailableBytes 早已实现，只是 Kotlin
     *    一直没声明、没用）。
     */
    fun availableBytes(): Int = runCatching {
        Companion.getAvailableBytes(masterFdInt)
    }.getOrDefault(-1)

    /** termios 标志位自检：ICANON/ECHO/ISIG/IEXTEN，诊断「输入没反应」时用。 */
    fun terminalFlags(): Int = runCatching {
        Companion.getTerminalFlags(masterFdInt)
    }.getOrDefault(-1)

    /** 温和销毁：SIGHUP 整组（线路规程会话断开），关两端 fd，并回收子进程防 zombie。 */
    fun destroy() {
        runCatching { killGroup(pid, 1) }          // SIGHUP → 进程组（含 Alpine 内 sh）
        process.destroy()                           // 兼容原路径：SIGHUP 直达 proot
        val rc = runCatching { Companion.waitPidTimeout(pid, 1500) }.getOrDefault(-2)
        if (rc != -2) reaped = true
        runCatching { stdout.close() }
        runCatching { stdin.close() }
    }

    /**
     * 强制销毁：SIGKILL 整个进程组 + SIGKILL 本人 + 阻塞等待真死。
     * restart 前必须走这个 —— 旧 proot/ash 没死透就开新会话 = 进程泄漏
     * （真机复现：5 组 proot+sh 常驻，load 9.0）。
     */
    fun destroyForcibly(): Int {
        runCatching { killGroup(pid, 9) }          // SIGKILL → 整组
        runCatching { android.os.Process.killProcess(pid) }
        val rc = Companion.waitPidTimeout(pid, 3000)
        if (rc != -2) reaped = true
        runCatching { stdout.close() }
        runCatching { stdin.close() }
        return rc
    }

    fun waitForExit(timeoutMs: Long): Int {
        val rc = Companion.waitPidTimeout(pid, timeoutMs.toInt())
        if (rc != -2) reaped = true
        return rc
    }

    companion object {
        /** 原生库装载失败原因（null = 装载成功）。旧实现把这个异常直接吞掉， */
        /** 于是所有 native 调用都只报「is the library loaded?」，查不到真正原因。 */
        @Volatile
        var loadError: String? = null
            private set

        init {
            try {
                System.loadLibrary("pty")
            } catch (t: Throwable) {
                loadError = t::class.java.simpleName + ": " + t.message
            }
        }

        fun start(command: Array<String>, env: Map<String, String>, workingDir: File): Pty {
            val envArray = env.map { "${it.key}=${it.value}" }.toTypedArray()
            val info = createSubprocess(command, envArray, workingDir.absolutePath)
            val childPid = info[0]
            val masterFd = info[1]
            if (childPid <= 0 || masterFd <= 0) {
                throw java.io.IOException("forkpty 失败 pid=$childPid fd=$masterFd")
            }
            val fd = FileDescriptor().apply {
                val f = FileDescriptor::class.java.getDeclaredField("descriptor")
                f.isAccessible = true
                f.set(this, masterFd)
            }
            val p = object : Process() {
                override fun destroy() { android.os.Process.sendSignal(childPid, 1) } // SIGHUP
                override fun exitValue(): Int {
                    try {
                        android.os.Process.sendSignal(childPid, 0) // 探活
                        throw IllegalThreadStateException("still alive")
                    } catch (e: IllegalThreadStateException) { throw e
                    } catch (e: IllegalArgumentException) { return -1
                    } catch (e: Exception) { throw IllegalThreadStateException("unknown") }
                }
                override fun getErrorStream(): InputStream? = null
                override fun getInputStream(): InputStream? = null
                override fun getOutputStream(): OutputStream? = null
                override fun waitFor(): Int = Companion.waitFor(childPid)
            }
            return Pty(p, fd, childPid)
        }

        private external fun createSubprocess(
            cmdArray: Array<String>, envArray: Array<String>, workingDir: String
        ): IntArray
        private external fun waitFor(pid: Int): Int
        private external fun killGroup(pid: Int, sig: Int): Int
        private external fun waitPidTimeout(pid: Int, timeoutMs: Int): Int

        /** native ioctl(FIONREAD)：PTY master 可读字节数；-1=ioctl 失败。 */
        external fun getAvailableBytes(fd: Int): Int

        /** native tcgetattr：bit0 ICANON / bit1 ECHO / bit2 ISIG / bit3 IEXTEN。 */
        external fun getTerminalFlags(fd: Int): Int

        /**
         * JNI 符号自检：正常返回 42。
         *
         * 🔴 必须是 **public**（不能用 internal）：Kotlin 会给 internal 成员做名字修饰，
         *    编译后变成 `jniSelfTest$app_release`，JNI 侧要找的符号就变成
         *    `Java_..._jniSelfTest_00024app_1release` —— C 里根本没有，于是永远
         *    UnsatisfiedLinkError。上一版就是这么把终端一直显示成「原生 PTY 库不可用」的。
         */
        external fun jniSelfTest(): Int
    }

    fun setWindowSize(rows: Int, cols: Int): Boolean = setPtyWindowSize(masterFdInt, rows, cols) == 0

    private val masterFdInt: Int get() {
        val f = FileDescriptor::class.java.getDeclaredField("descriptor")
        f.isAccessible = true
        return f.get(masterFd) as Int
    }

    private external fun setPtyWindowSize(fd: Int, rows: Int, cols: Int): Int
}
