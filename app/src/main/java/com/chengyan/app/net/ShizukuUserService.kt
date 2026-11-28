package com.chengyan.app.net

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.chengyan.app.IChengyanShellService
import com.chengyan.app.shell.ChengYanShellService
import rikka.shizuku.Shizuku

/**
 * Shizuku AIDL UserService 绑定（特权进程执行通道）。
 *
 * 比反射 newProcess 稳：命令与虚拟屏都由 shell uid 的特权进程经 Binder 执行。
 * 机制对齐 zorv AI QuroShizuku。
 */
object ShizukuUserService {

    /** AIDL 或实现语义一改必须 +1，否则特权进程仍跑旧接口 → TransactionException。 */
    private const val VERSION = 1
    private const val TAG = "CY-ShizukuSvc"

    @Volatile private var shellService: IChengyanShellService? = null
    @Volatile private var bound = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName("com.chengyan.app", ChengYanShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(false)
            .version(VERSION)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IChengyanShellService.Stub.asInterface(service)
            bound = true
            Log.i(TAG, "AIDL ShellService 已连接")
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null; bound = false
        }
    }

    fun bind() {
        if (bound) return
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onFailure { Log.w(TAG, "bindUserService 失败: ${it.message}") }
    }

    val available: Boolean get() = bound && shellService != null

    fun service(): IChengyanShellService? = shellService

    /** 绑定就绪的接口；未绑定时发起绑定并等待（非主线程）。 */
    fun await(timeoutMs: Long = 5000): IChengyanShellService? {
        shellService?.let { return it }
        bind()
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            shellService?.let { return it }
            Thread.sleep(50)
        }
        return null
    }

    fun exec(cmd: String): String? = runCatching { service()?.exec(cmd) }.getOrNull()
}
