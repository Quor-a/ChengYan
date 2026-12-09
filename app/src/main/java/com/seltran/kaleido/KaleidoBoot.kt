package com.seltran.kaleido

import android.content.Context
import com.seltran.data.SettingsStore
import com.seltran.kaleidobox.android.KaleidoAiResult
import com.seltran.kaleidobox.android.KaleidoAppBridge
import com.seltran.kaleidobox.android.KaleidoBoxHost
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * KaleidoBox 工具包运行器在 Seltran 侧的装配点。
 * 为什么不是"Application 里 init 完事"：初始化会装载内置工具包（2 个真工具：APK 逆向 /
 * 世界书），冷启动时做这件事
 * 会把首屏拖慢。所以改成**用到才装**：界面打开或 AI 第一次调 `kaleidobox` 工具时 ensure，
 * 之后 `KaleidoBoxHost` 内部单例直接复用。
 * 宿主能力注入（这是"深度融合"的落点）：插件看到的 `ai.chat` / `app.term.run`
 * 必须打到 Seltran 真实的能力上，而不是一句假实现。
 */
object KaleidoBoot {

    @Volatile
    private var ready = false

    /** 幂等初始化；失败不抛（工具与界面各自有"未就绪"提示）。 */
    @Synchronized
    fun ensure(ctx: Context): Boolean {
        if (ready && KaleidoBoxHost.isInitialized()) return true
        return runCatching {
            KaleidoBoxHost.init(ctx.applicationContext, SeltranBridge(ctx.applicationContext))
            ready = true
            true
        }.getOrElse {
            android.util.Log.w("KaleidoBoot", "初始化失败: ${it.message}")
            false
        }
    }

    fun isReady(): Boolean = ready && KaleidoBoxHost.isInitialized()
}

/**
 * 宿主桥：把 Seltran 的模型能力与 Shell 能力接到插件侧的中性接口上。
 * - `ai.chat`：走**对话页同一份**模型配置（`SettingsStore.modelConfig`），
 *   用户在对话框里配好的 provider，插件里的「AI 助手」直接能用；
 * - `app.term.run`：走进程内 SeltranShell（与终端/工具同一套命令通道与拒绝规则）。
 * 两者都在调用线程同步执行 —— 能力表是同步契约（`invokeUnit` 返回 KValue），
 * 所以用 runBlocking 把挂起的网络请求接进来。
 */
private class SeltranBridge(private val ctx: Context) : KaleidoAppBridge {

    override fun aiChat(messages: List<Pair<String, String>>, system: String?): KaleidoAiResult {
        if (!aiAvailable()) {
            return KaleidoAiResult.Err("宿主还没有配置模型：请先在「设置」里填 baseUrl / API Key / 模型名")
        }
        return runCatching {
            val cfg = runBlocking { SettingsStore(ctx).config.first() }
            // 多轮历史压成单轮 prompt：completeEx 是单轮接口，但角色与换行都保留，
            // 让模型至少能看清「谁说了什么」——比只塞最后一句强得多。
            val prompt = buildString {
                messages.forEach { (role, content) ->
                    if (content.isBlank()) return@forEach
                    when (role) {
                        "system" -> appendLine("[系统] $content")
                        "assistant" -> appendLine("[助手] $content")
                        "tool" -> appendLine("[工具] $content")
                        else -> appendLine("[用户] $content")
                    }
                }
            }.trim().ifBlank { messages.lastOrNull()?.second.orEmpty() }
            val full = if (system.isNullOrBlank()) prompt else "$system\n\n$prompt"
            runBlocking { com.seltran.net.OpenAiClient().completeEx(cfg, full, 0.6f, 2048) }
                .fold(
                    onSuccess = { KaleidoAiResult.Ok(it) },
                    onFailure = { KaleidoAiResult.Err(it.message ?: "模型调用失败") },
                )
        }.getOrElse { KaleidoAiResult.Err(it.message ?: it.javaClass.simpleName) }
    }

    override fun aiAvailable(): Boolean = runCatching {
        val cfg = runBlocking { SettingsStore(ctx).config.first() }
        cfg.key.isNotBlank() && cfg.url.isNotBlank()
    }.getOrDefault(false)

    override fun termRun(command: String, timeoutMs: Long): Pair<Int, String> = runCatching {
        com.seltran.shell.kit.SeltranShellEngine.init(ctx.applicationContext)
        val r = com.seltran.shell.kit.SeltranShellEngine.runLine(command)
        (if (r.ok) 0 else 1) to r.output
    }.getOrElse { (1) to "执行失败：${it.message ?: it.javaClass.simpleName}" }
}
