package com.seltranbox.core.model

/**
 * 能力是授权的最小单位。manifest.capabilities 声明 → 用户勾选 → 才注入对应全局对象。
 * 与 .sbox 规范 docs/03 的能力表一一对应。
 */
enum class Capability(val id: String, val label: String, val dangerous: Boolean = false) {
    LOG("log", "输出日志"),
    TIMER("timer", "定时器"),
    STORAGE("storage", "本地键值存储"),
    FILES_READ("files.read", "读取脚本包内文件"),
    FILES_WRITE("files.write", "写出到 out/ 目录"),
    APP_LAUNCH("app.launch", "打开应用"),
    APP_INFO("app.info", "读取当前应用"),
    UI_READ("ui.read", "读取屏幕控件内容"),
    UI_ACTION("ui.action", "模拟点击与输入"),
    INPUT_TAP("input.tap", "模拟触摸与按键"),
    SCREEN_CAPTURE("screen.capture", "截取屏幕"),
    SCREEN_VISION("screen.vision", "找色/找图/OCR"),
    DEVICE_INFO("device.info", "读取设备信息"),
    DEVICE_CONTROL("device.control", "唤醒/振动/音量"),
    EVENTS("events", "监听通知与按键", true),
    THREADS("threads", "启动子线程"),
    FLOATY("floaty", "显示悬浮窗"),
    ENGINES("engines", "启动子脚本"),
    NET_HTTP("net.http", "真实 HTTP 请求", true),
    CRAWLER("crawler", "网页抓取与 HTML 解析", true),
    CAPTURE_SELF("capture.self", "录制引擎自身发出的请求"),
    CAPTURE_PROXY("capture.proxy", "本地代理抓包", true),
    CAPTURE_MITM("capture.mitm", "HTTPS 解密", true),
    SHELL("shell", "执行系统命令", true);

    companion object {
        fun parse(id: String): Capability? = entries.firstOrNull { it.id == id }
        val DANGEROUS: Set<Capability> = entries.filter { it.dangerous }.toSet()
    }
}

/** 宿主硬上限：脚本只能收紧，不能放宽。 */
data class Limits(
    val timeoutMs: Long = 600_000,
    val maxMemoryMb: Int = 256,
    val maxThreads: Int = 8,
    val maxApiCallsPerMin: Int = 1200,
    val maxFileWriteBytes: Long = 4L * 1024 * 1024,
    val maxLogLines: Int = 20_000,
    val maxRequestsPerRun: Int = 200,
    val maxBodyBytes: Long = 4L * 1024 * 1024,
    val maxCrawlPages: Int = 50,
    val maxCaptureBytes: Long = 16L * 1024 * 1024,
    val requestTimeoutMs: Long = 15_000,
    val maxConcurrent: Int = 4,
    val minDelayMs: Long = 200,
    val maxRedirects: Int = 5,
) {
    companion object {
        val HARD = Limits()
        fun clamp(declared: Map<String, Number>): Limits = HARD.copy(
            timeoutMs = minOf(declared["timeoutMs"]?.toLong() ?: HARD.timeoutMs, HARD.timeoutMs),
            maxMemoryMb = minOf(declared["maxMemoryMb"]?.toInt() ?: HARD.maxMemoryMb, HARD.maxMemoryMb),
            maxThreads = minOf(declared["maxThreads"]?.toInt() ?: HARD.maxThreads, HARD.maxThreads),
            maxApiCallsPerMin = minOf(declared["maxApiCallsPerMin"]?.toInt() ?: HARD.maxApiCallsPerMin, HARD.maxApiCallsPerMin),
            maxFileWriteBytes = minOf(declared["maxFileWriteBytes"]?.toLong() ?: HARD.maxFileWriteBytes, HARD.maxFileWriteBytes),
            maxLogLines = minOf(declared["maxLogLines"]?.toInt() ?: HARD.maxLogLines, HARD.maxLogLines),
            maxRequestsPerRun = minOf(declared["maxRequestsPerRun"]?.toInt() ?: HARD.maxRequestsPerRun, HARD.maxRequestsPerRun),
            maxBodyBytes = minOf(declared["maxBodyBytes"]?.toLong() ?: HARD.maxBodyBytes, HARD.maxBodyBytes),
            maxCrawlPages = minOf(declared["maxCrawlPages"]?.toInt() ?: HARD.maxCrawlPages, HARD.maxCrawlPages),
            maxCaptureBytes = minOf(declared["maxCaptureBytes"]?.toLong() ?: HARD.maxCaptureBytes, HARD.maxCaptureBytes),
            requestTimeoutMs = minOf(declared["requestTimeoutMs"]?.toLong() ?: HARD.requestTimeoutMs, HARD.requestTimeoutMs),
            maxConcurrent = minOf(declared["maxConcurrent"]?.toInt() ?: HARD.maxConcurrent, HARD.maxConcurrent),
            minDelayMs = maxOf(declared["minDelayMs"]?.toLong() ?: HARD.minDelayMs, 0),
            maxRedirects = minOf(declared["maxRedirects"]?.toInt() ?: HARD.maxRedirects, HARD.maxRedirects),
        )
    }
}

enum class RunState { NEW, VERIFIED, AUTHORIZED, RUNNING, PAUSED, STOPPING, STOPPED, EXITED, FAILED }

data class RunRecord(
    val runId: String,
    val packageId: String,
    val state: RunState,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val pid: Int = 0,
    val apiCalls: Int = 0,
    val exitCode: Int? = null,
)

/** 能力 → 系统条件。声明 ≠ 授权；系统未就绪时按 optionalCapabilities 降级。 */
data class CapRequirement(
    val label: String,
    val needsAccessibility: Boolean = false,
    val needsMediaProjection: Boolean = false,
    val needsShizukuOrRoot: Boolean = false,
    val dangerous: Boolean = false,
)
