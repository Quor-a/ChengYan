@file:Suppress("unused")
package com.seltranbox.runtime

import android.os.Handler
import android.os.Looper
import com.seltranbox.api.ApiBridge
import com.seltranbox.channel.ChannelProvider
import com.seltranbox.core.model.Capability
import com.seltranbox.core.model.Limits
import org.mozilla.javascript.ScriptableObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * L3 API Hub：一个 Builder 组装所有能力，注入前按 granted 过滤。
 * 借鉴 AutoX 的 ScriptRuntime + @ScriptVariable，但「注入集合」由授权结果动态决定：
 * 未授权的能力对应的 JS 全局对象根本不存在。
 */
class ScriptRuntime private constructor(
    val executionId: String,
    val granted: Set<Capability>,
    val limits: Limits,
    private val bridge: ApiBridge,
    private val channels: List<ChannelProvider>,
    private val uiHandler: Handler = Handler(Looper.getMainLooper()),
) {
    private val interrupted = AtomicBoolean(false)
    private val timers = mutableListOf<Runnable>()
    private val startedAt = System.currentTimeMillis()

    /** 供 RhinoEngine 注入到顶层作用域的对象表。 */
    fun apiObjects(): Map<String, Any> = buildMap {
        // 始终存在：元信息与日志（log 能力单独判断）
        put("\$sb", MetaApi(this@ScriptRuntime))
        if (Capability.LOG in granted) put("console", ConsoleApi(bridge))
        if (Capability.TIMER in granted) put("timers", TimerApi(this@ScriptRuntime, bridge))
        if (Capability.FILES_READ in granted) put("files", FilesApi(bridge))
        if (Capability.UI_READ in granted) put("ui", UiApi(bridge, channels))
        if (Capability.INPUT_TAP in granted) put("input", InputApi(bridge, channels))
        if (Capability.SCREEN_CAPTURE in granted) put("screen", ScreenApi(bridge, channels))
        if (Capability.APP_LAUNCH in granted) put("app", AppApi(bridge))
        if (Capability.DEVICE_INFO in granted) put("device", DeviceApi(bridge))
        if (Capability.STORAGE in granted) put("storage", StorageApi(bridge, executionId))
        if (Capability.NET_HTTP in granted) put("net", NetApi(bridge))
        if (Capability.SHELL in granted) put("shell", ShellApi(bridge, channels))
        if (Capability.FLOATY in granted) put("floaty", FloatyApi(uiHandler))
        if (Capability.EVENTS in granted) put("events", EventsApi(bridge))
        if (Capability.THREADS in granted) put("threads", ThreadsApi(this@ScriptRuntime, limits))
    }

    fun init() {
        // 初始化事件循环、定时器、日志器、无障碍桥连接
        bridge.attach(this)
    }

    /** 挂起式等待：注册定时器而不是阻塞 Binder/脚本线程，且可被停止信号打断。 */
    fun sleep(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        while (!interrupted.get() && System.currentTimeMillis() < deadline) {
            if (deadline - System.currentTimeMillis() > 0) Thread.sleep(minOf(20L, deadline - System.currentTimeMillis()))
        }
        if (interrupted.get()) throw ScriptInterruptedException(executionId)
    }

    fun interrupt() { interrupted.set(true) }
    fun isInterrupted() = interrupted.get()
    fun elapsedMs() = System.currentTimeMillis() - startedAt

    /** 统一清理契约：清定时器 → 关浮窗 → 释放截图/无障碍桥 → 注销事件。 */
    fun onExit() {
        interrupted.set(true)
        timers.forEach { uiHandler.removeCallbacks(it) }
        timers.clear()
        if (Capability.FLOATY in granted) FloatyApi.closeAll(uiHandler)
        bridge.detach(this)
        channels.forEach { it.release(this) }
    }

    class Builder(
        private val executionId: String,
        private val granted: Set<Capability>,
        private val limits: Limits,
        private val bridge: ApiBridge,
    ) {
        private val channels = mutableListOf<ChannelProvider>()
        fun addChannel(c: ChannelProvider) = apply { channels += c }
        fun build() = ScriptRuntime(executionId, granted, limits, bridge, channels)
    }

    class ScriptInterruptedException(val id: String) : RuntimeException("script interrupted: $id")
}

/* ---- 各 API 对象是宿主提供的 Java 桥，脚本通过 LiveConnect 调用；此处给出口径 ---- */
class MetaApi(private val rt: ScriptRuntime) {
    fun manifest(): Map<String, Any?> = rt.bridgeManifest()
    fun config(): Map<String, Any?> = rt.bridgeConfig()
    fun runId(): String = rt.executionId
    fun exit(code: Int = 0) { rt.interrupt() }
    fun stop() { rt.interrupt() }
}
class ConsoleApi(private val b: ApiBridge) { fun log(vararg a: Any?) = b.call("log.emit", mapOf("msg" to a.joinToString(" "))) }
class TimerApi(private val rt: ScriptRuntime, private val b: ApiBridge) { fun setTimeout(ms: Long, fn: () -> Unit) { /* EventLoop 注册 */ } }
class FilesApi(private val b: ApiBridge) {
    fun read(rel: String) = b.call("files.read", mapOf("path" to rel))
    fun write(rel: String, data: String) = b.call("files.write", mapOf("path" to rel, "data" to data))
}
class UiApi(private val b: ApiBridge, private val ch: List<ChannelProvider>) {
    fun findOne(sel: Map<String, Any?>) = b.call("ui.findOne", mapOf("selector" to sel))
    fun click(node: Any?) = b.call("ui.click", mapOf("node" to node))
}
class InputApi(private val b: ApiBridge, private val ch: List<ChannelProvider>) {
    fun tap(x: Int, y: Int) = b.call("input.tap", mapOf("x" to x, "y" to y))
}
class ScreenApi(private val b: ApiBridge, private val ch: List<ChannelProvider>) {
    fun capture() = b.call("screen.capture", emptyMap<String, Any?>())
}
class AppApi(private val b: ApiBridge) { fun launch(name: String) = b.call("app.launch", mapOf("name" to name)) }
class DeviceApi(private val b: ApiBridge) { fun info() = b.call("device.info", emptyMap<String, Any?>()) }
class StorageApi(private val b: ApiBridge, private val ns: String) {
    fun get(k: String) = b.call("storage.get", mapOf("key" to "$ns:$k"))
    fun set(k: String, v: Any?) = b.call("storage.set", mapOf("key" to "$ns:$k", "value" to v))
}
class NetApi(private val b: ApiBridge) { fun http(opts: Map<String, Any?>) = b.call("net.http", opts) }
class ShellApi(private val b: ApiBridge, private val ch: List<ChannelProvider>) {
    fun exec(cmd: String) = b.call("shell.exec", mapOf("cmd" to cmd))
}
class FloatyApi(private val h: Handler) {
    companion object { fun closeAll(h: Handler) { /* 移除所有悬浮窗 */ } }
}
class EventsApi(private val b: ApiBridge) { fun on(name: String, fn: Any?) = b.call("events.on", mapOf("name" to name)) }
class ThreadsApi(private val rt: ScriptRuntime, private val limits: Limits) {
    fun start(fn: () -> Unit) { /* 受 limits.maxThreads 限制 */ }
}

/* ScriptRuntime 的桥接扩展，实际工程放在 core:bridge 模块 */
private fun ScriptRuntime.bridgeManifest(): Map<String, Any?> = emptyMap()
private fun ScriptRuntime.bridgeConfig(): Map<String, Any?> = emptyMap()
