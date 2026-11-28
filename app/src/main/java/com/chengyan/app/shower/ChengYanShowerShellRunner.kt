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
 * 这些命令必须由 **shell 及以上**身份执行（uid 2000 或 root）。
 *
 * 🔴 与 ZorvAI 原实现的一处必要差别：上游 [com.ai.assistance.showerclient.ShellCommandResult]
 * 里的 exitCode 来自 AndroidShellExecutor 的真实退出码，而 [PrivilegedShell.exec] 只回文本。
 * 若照上游写成 `success = true, exitCode = 0`，则「cp 失败」「app_process 没找到」全都被
 * 当成成功，最后只剩下一句含糊的"启动失败"。这里给每条命令追加退出码探针，取真实 rc。
 */
object ChengYanShowerShellRunner : ShellRunner {

    private const val TAG = "ShowerShellRunner"

    /** 退出码探针：命令末尾追加，最后一行形如 `__CY_RC__=1`。 */
    private const val RC_MARK = "__CY_RC__="

    override suspend fun run(command: String, identity: ShellIdentity): ShellCommandResult {
        Log.d(TAG, "run(identity=$identity): ${command.take(200)}")
        val wrapped = "$command\nprintf '\\n$RC_MARK%s\\n' \"\$?\""
        val raw = try {
            PrivilegedShell.exec(wrapped, timeoutMs = 120_000)
        } catch (e: Exception) {
            Log.w(TAG, "run failed: ${e.message}")
            return ShellCommandResult(
                success = false,
                stdout = "",
                stderr = e.message ?: e::class.java.simpleName,
                exitCode = -1,
            )
        }

        val idx = raw.lastIndexOf(RC_MARK)
        var exitCode = -1
        var body = raw.trim()
        if (idx >= 0) {
            exitCode = raw.substring(idx + RC_MARK.length).trim().lineSequence().firstOrNull()
                ?.trim()?.toIntOrNull() ?: -1
            body = raw.substring(0, idx).trim()
        }
        return ShellCommandResult(
            success = exitCode == 0,
            stdout = body,
            stderr = if (exitCode == 0) "" else body,
            exitCode = exitCode,
        )
    }
}
