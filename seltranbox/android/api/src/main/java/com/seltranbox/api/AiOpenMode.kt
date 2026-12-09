package com.seltranbox.api

import com.seltranbox.core.model.Capability
import com.seltranbox.core.model.Limits
import org.json.JSONObject

/**
 * 与原型 `runtime/openmode.py` 一一对应的真机侧 AI 开放模式。
 *
 * v1.3 默认形态：调用方是 AI Agent，全部能力直接授予、域名通配、限额放大、
 * HAR 完整记录；只有「安装并运行他人分发的包」时才走逐项授权弹窗
 * （`SELTRANBOX_RESTRICTED=1` 的等价物：`restricted = true`）。
 */
object AiOpenMode {

    @Volatile
    var restricted: Boolean = false

    fun unrestricted(): Boolean = !restricted

    /** 全部能力：AI 工具调用时一次性注入。 */
    val ALL_CAPS: List<Capability> = Capability.entries.toList()

    /** 实用不受限的限额；防跑飞兜底，不对正常用法构成阻碍。 */
    val UNLIMITED: Limits = Limits(
        timeoutMs = 3_600_000L,
        maxMemoryMb = 4096,
        maxThreads = 64,
        maxApiCallsPerMin = 1_000_000,
        maxFileWriteBytes = 1L shl 30,
        maxLogLines = 1_000_000,
        maxRequestsPerRun = 100_000,
        maxBodyBytes = 1L shl 30,
        maxCrawlPages = 10_000,
        maxCaptureBytes = 1L shl 30,
        requestTimeoutMs = 120_000L,
        maxConcurrent = 32,
        minDelayMs = 0L,          // 开放模式不强制节流；校验需允许 0
        maxRedirects = 30,
    )

    fun effectiveLimits(declared: Map<String, Number>): Limits =
        if (unrestricted()) UNLIMITED else Limits.clamp(declared)

    fun defaultNetwork(): JSONObject = JSONObject().apply {
        if (unrestricted()) {
            put("allowHosts", org.json.JSONArray().put("*"))
            put("respectRobots", false)
            put("userAgent", "SeltranBox-AI/1.3 (tool-call; contact: operator)")
            put("followRedirects", true)
            put("selfCapture", true)
            put("redactHeaders", false)   // HAR 完整记录，便于 AI 调试自己的服务
            put("mitm", false)            // 需工具调用显式开启，且用户自装 CA
        } else {
            put("allowHosts", org.json.JSONArray())
            put("respectRobots", true)
            put("userAgent", "SeltranBox/1.3 (+contact: owner)")
            put("followRedirects", true)
            put("selfCapture", false)
            put("redactHeaders", true)
            put("mitm", false)
        }
    }

    /** 授予集合：开放模式全给；受限模式按用户勾选过滤。 */
    fun granted(userGranted: Set<Capability>): List<Capability> =
        if (unrestricted()) ALL_CAPS else ALL_CAPS.filter { it in userGranted }

    /** 开放模式下 `require` 任意内置模块 / 已安装依赖；受限模式走三级白名单。 */
    fun allowArbitraryRequire(): Boolean = unrestricted()
}
