package com.seltranbox.core.bridge

import com.seltranbox.core.model.Capability

/** 引擎 ↔ 宿主门面协议。原型 runtime/js/bridge.js 与真机共用同一字段口径。 */
data class BridgeRequest(
    val v: Int = 2,
    val runId: String,
    val api: String,
    val args: Map<String, Any?> = emptyMap(),
)

sealed interface BridgeResult {
    data class Ok(val value: Any?, val elapsedMs: Long) : BridgeResult
    data class Err(val code: String, val message: String, val api: String) : BridgeResult
}

object CapabilityMap {
    val MAP: Map<String, Capability> = mapOf(
        "log.emit" to Capability.LOG,
        "ui.findOne" to Capability.UI_READ, "ui.findAll" to Capability.UI_READ,
        "ui.exists" to Capability.UI_READ,
        "ui.click" to Capability.UI_ACTION, "ui.longClick" to Capability.UI_ACTION,
        "ui.setText" to Capability.UI_ACTION, "ui.scroll" to Capability.UI_ACTION,
        "input.tap" to Capability.INPUT_TAP, "input.swipe" to Capability.INPUT_TAP,
        "input.key" to Capability.INPUT_TAP, "input.type" to Capability.INPUT_TAP,
        "screen.capture" to Capability.SCREEN_CAPTURE,
        "screen.findColor" to Capability.SCREEN_VISION,
        "screen.findImage" to Capability.SCREEN_VISION,
        "app.launch" to Capability.APP_LAUNCH, "app.openUrl" to Capability.APP_LAUNCH,
        "app.currentPackage" to Capability.APP_INFO,
        "device.info" to Capability.DEVICE_INFO,
        "files.read" to Capability.FILES_READ, "files.list" to Capability.FILES_READ,
        "files.exists" to Capability.FILES_READ, "files.join" to Capability.FILES_READ,
        "files.write" to Capability.FILES_WRITE,
        "storage.get" to Capability.STORAGE, "storage.set" to Capability.STORAGE,
        "storage.remove" to Capability.STORAGE,
        "net.http" to Capability.NET_HTTP, "net.ws" to Capability.NET_HTTP,
        "net.robots" to Capability.NET_HTTP, "net.check" to Capability.NET_HTTP,
        "crawler.fetch" to Capability.CRAWLER, "crawler.select" to Capability.CRAWLER,
        "crawler.extract" to Capability.CRAWLER, "crawler.links" to Capability.CRAWLER,
        "crawler.table" to Capability.CRAWLER, "crawler.text" to Capability.CRAWLER,
        "crawler.crawl" to Capability.CRAWLER, "crawler.export" to Capability.CRAWLER,
        "capture.status" to Capability.CAPTURE_SELF,
        "capture.entries" to Capability.CAPTURE_SELF,
        "capture.export" to Capability.CAPTURE_SELF,
        "capture.start" to Capability.CAPTURE_PROXY,
        "capture.stop" to Capability.CAPTURE_PROXY,
        "capture.mitm" to Capability.CAPTURE_MITM,
        "shell.exec" to Capability.SHELL,
        "lifecycle.stop" to Capability.LOG,
    )
    fun required(api: String) = MAP[api]
}

/**
 * 门面接口。实现位于 :api 模块：能力校验 → 频率限额 → 参数/路径校验
 * → ChannelProvider → 结构化审计 → 同步返回。
 * 脚本无法伪造 granted/limits（来自宿主写入的 context.json）；
 * 未授权的能力对应全局对象根本不注入。
 */
interface ApiBridge {
    fun call(req: BridgeRequest): BridgeResult
    fun attach(runId: String)
    fun detach(runId: String)
}
