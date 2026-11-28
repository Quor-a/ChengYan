package com.chengyan.app.shower

import android.util.Log
import com.ai.assistance.showerclient.ShellCommandResult
import com.ai.assistance.showerclient.ShellIdentity
import com.ai.assistance.showerclient.ShellRunner
import com.chengyan.app.net.PrivilegedShell

/**
 * 把 Shower 客户端需要的 shell 通道接到本 App 唯一特权入口（移植自 ZorvAI
 * `CalwOsShowerShellRunner` → [PrivilegedShell]）。
 *
 * Shower 服务要跑 `app_process`、要 `pkill`、要把 jar 拷到 `/data/local/tmp`，
 * 这些命令必须由 **shell 及以上**身份执行（uid 2000 或 root）。本 App 的
 * [PrivilegedShell] 已经按「常驻特权服务 / Shizuku / Root / 无线 ADB / USB ADB」
 * 逐个尝试，任一可用即成功，所以这里不需要再区分 identity —— 直接委派，
 * 把抛异常转成 [ShellCommandResult] 即可。
 */
object ChengYanShowerShellRunner : ShellRunner {

    private const val TAG = "ShowerShellRunner"

    override suspend fun run(command: String, identity: ShellIdentity): ShellCommandResult {
        Log.d(TAG, "run(identity=$identity): ${command.take(200)}")
        return try {
            val out = PrivilegedShell.exec(command, timeoutMs = 120_000)
            ShellCommandResult(success = true, stdout = out, stderr = "", exitCode = 0)
        } catch (e: Exception) {
            Log.w(TAG, "run failed: ${e.message}")
            ShellCommandResult(
                success = false,
                stdout = "",
                stderr = e.message ?: e::class.java.simpleName,
                exitCode = -1,
            )
        }
    }
}
