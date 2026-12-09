package com.seltran.hooks

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.seltran.data.Proactive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 事件钩子的**唯一**入口。
 *
 * 所有系统信号（通知、短信、位置、电量、网络、屏幕、应用切换、时间点）都收敛到这里，
 * 匹配 [HookRule] → 检查冷却/静默 → 执行动作。这样"哪类事件"可以一直加，
 * 而触发后的行为只有一份实现。
 *
 * ## 为什么不用 WorkManager / JobScheduler
 * 这些事件要么是**必须即时**的（短信来了要立刻念出来，晚 15 分钟毫无意义），
 * 要么系统本身就是广播投递（电量、屏幕、网络）。WorkManager 的最小延迟是分钟级，
 * 而且会被 Doze 批量推迟 —— 用它做钩子只会得到"有时候触发、有时候不触发"。
 *
 * ## 权限与降级
 * 每种事件都可能是"没授权"，这里的原则是**如实降级**，不是假装在工作：
 *  · 通知监听没开 → [HookNotificationService.isConnected] 为 false，界面顶部标红；
 *  · 位置没授权 → 只有 location 规则时才会申请，拿不到就记一条「未授权」；
 *  · 无障碍没开 → 应用切换只能靠 UsageStats（需要"使用情况访问"）。
 */
object HookEngine {

    private const val TAG = "SeltranHooks"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var started = false

    /** 同一条规则的两次触发至少间隔（分钟），防止短时间刷屏。 */
    private const val MIN_GAP_MS = 2 * 60_000L

    /**
     * 通知流水（内存，最近 300 条）。
     *
     * 为什么要有：用户举的例子是「每天早上 8 点把昨晚的通知汇总成一条」——
     * 这类规则不是"对单条通知反应"，而是"对一段时间内的通知做汇总"。
     * 只把事件交给模型、不给它原文，它只能编。这里留一份短期流水，
     * 任务启动时作为背景塞进去。
     *
     * 只在内存里：通知内容敏感，不落盘、不上传；进程重启就清空。
     */
    private val notifRing = ArrayDeque<Pair<Long, String>>(320)

    @Synchronized
    private fun rememberNotification(text: String) {
        notifRing.addLast(System.currentTimeMillis() to text.take(160))
        while (notifRing.size > 300) notifRing.removeFirst()
    }

    /** 取 [sinceMs] 之后的通知摘要（最多 [limit] 条）。 */
    @Synchronized
    fun recentNotifications(sinceMs: Long, limit: Int = 20): String {
        val list = notifRing.filter { it.first >= sinceMs }.takeLast(limit)
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { (t, text) ->
            SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(t)) + " " + text
        }
    }

    /** 最近一次收到的短信 id（防止部分 ROM 重复投递同一条广播）。 */
    @Volatile
    private var lastSmsKey: String = ""

    // ══════════════════════════════════════════════════════════════════
    // 初始化
    // ══════════════════════════════════════════════════════════════════

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (started) {
            // 进程内已启动，但仍要把"系统可能已经丢了监听"的补一遍（幂等）
            runCatching { registerNetwork(app) }
            return
        }
        started = true
        runCatching { registerNetwork(app) }
        runCatching { registerBatteryReceiver(app) }
        runCatching { registerScreenReceiver(app) }
        runCatching { startTimeTicker(app) }
        runCatching { startLocation(app) }
        Log.i(TAG, "钩子引擎已启动，规则 ${HookStore.all(app).size} 条")
    }

    /** 规则变化后重新评估位置监听（只有存在位置规则时才开 GPS，省电）。 */
    fun refresh(ctx: Context) {
        runCatching { startLocation(ctx.applicationContext) }
    }

    // ══════════════════════════════════════════════════════════════════
    // 各事件的入口
    // ══════════════════════════════════════════════════════════════════

    /** 短信（[HookSmsReceiver] 调）。 */
    fun onSms(ctx: Context, address: String, body: String, at: Long = System.currentTimeMillis()) {
        val key = "$address|${body.take(80)}|${at / 3000}"
        if (key == lastSmsKey) return
        lastSmsKey = key
        val rules = HookStore.all(ctx).filter { it.enabled && it.kind == HookKind.SMS }
        if (rules.isEmpty()) return
        val text = "$address：$body"
        rules.filter { keywordHit(it.match, body) || keywordHit(it.match, address) }.forEach { r ->
            trigger(ctx, r, "短信", text.take(300))
        }
    }

    /** 通知（[HookNotificationService] 调）。 */
    fun onNotification(ctx: Context, pkg: String, appName: String, title: String, text: String) {
        val rules = HookStore.all(ctx).filter { it.enabled && it.kind == HookKind.NOTIFICATION }
        if (rules.isEmpty()) return
        // 自己的通知不触发（否则「Sela 来找你了」会被自己再念一遍，形成回环）
        if (pkg == ctx.packageName) return
        val whole = "$appName $title $text"
        rememberNotification("$appName｜$title${if (text.isBlank()) "" else "：$text"}")
        rules.filter { keywordHit(it.match, whole) }.forEach { r ->
            trigger(ctx, r, "通知", "$appName｜$title\n${text.take(200)}".trim())
        }
    }

    /** 位置变化（[startLocation] 回调）。 */
    fun onLocation(ctx: Context, lat: Double, lon: Double) {
        val rules = HookStore.all(ctx).filter {
            it.enabled && (it.kind == HookKind.LOCATION_ENTER || it.kind == HookKind.LOCATION_EXIT)
        }
        if (rules.isEmpty()) return
        rules.forEach { r ->
            val geo = parseGeo(r.match) ?: return@forEach
            val (tLat, tLon, radius) = geo
            val dist = distanceMeters(lat, lon, tLat, tLon)
            val inside = dist <= radius
            val marker = if (r.kind == HookKind.LOCATION_ENTER) "in" else "out"
            val pref = ctx.getSharedPreferences("seltran_hooks_geo", Context.MODE_PRIVATE)
            val was = pref.getBoolean("${r.id}:$marker", false)
            val now = inside
            if (now && !was && r.kind == HookKind.LOCATION_ENTER) {
                trigger(ctx, r, "位置", "进入范围（距目标约 ${dist.toInt()} 米）")
            }
            if (!now && was && r.kind == HookKind.LOCATION_EXIT) {
                trigger(ctx, r, "位置", "离开范围（距目标约 ${dist.toInt()} 米）")
            }
            pref.edit().putBoolean("${r.id}:$marker", now).apply()
        }
    }

    /** 电量（[HookDeviceReceiver] 调，LEVEL 变化时每 1% 一次，已在内部按阈值判断）。 */
    fun onBattery(ctx: Context, level: Int, charging: Boolean) {
        val rules = HookStore.all(ctx).filter { it.enabled }
        rules.filter { it.kind == HookKind.BATTERY_LOW }.forEach { r ->
            val threshold = r.match.toIntOrNull() ?: 20
            if (level <= threshold && !charging) {
                // 冷却 +  hysteresis：充上电之前同一阈值只报一次（靠冷却兜底）
                trigger(ctx, r, "电量", "电量 ${level}%，未充电")
            }
        }
    }

    fun onPower(ctx: Context, connected: Boolean) {
        val rules = HookStore.all(ctx).filter { it.enabled }
        val kind = if (connected) HookKind.CHARGING else HookKind.UNPLUGGED
        rules.filter { it.kind == kind }.forEach { r ->
            trigger(ctx, r, if (connected) "充电" else "断电", if (connected) "刚插上充电器" else "刚拔掉充电器")
        }
    }

    /** 网络：kind 传 [HookKind.NETWORK_WIFI] / MOBILE / OFFLINE。 */
    fun onNetwork(ctx: Context, kind: String, ssid: String?) {
        val rules = HookStore.all(ctx).filter { it.enabled && it.kind == kind }
        if (rules.isEmpty()) return
        rules.filter { r ->
            when (kind) {
                HookKind.NETWORK_WIFI -> r.match.isBlank() || (ssid != null && ssid.equals(r.match, true))
                else -> true
            }
        }.forEach { r ->
            val detail = when (kind) {
                HookKind.NETWORK_WIFI -> "连上 WiFi「${ssid ?: "未知"}」"
                HookKind.NETWORK_MOBILE -> "已切到移动数据"
                else -> "网络断开"
            }
            trigger(ctx, r, "网络", detail)
        }
    }

    fun onScreen(ctx: Context, on: Boolean) {
        val rules = HookStore.all(ctx).filter { it.enabled }
        val kind = if (on) HookKind.SCREEN_ON else HookKind.SCREEN_OFF
        rules.filter { it.kind == kind }.forEach { r ->
            trigger(ctx, r, "屏幕", if (on) "屏幕点亮" else "屏幕熄灭")
        }
    }

    fun onUnlock(ctx: Context) {
        HookStore.all(ctx).filter { it.enabled && it.kind == HookKind.UNLOCK }.forEach { r ->
            trigger(ctx, r, "解锁", "手机刚被解锁")
        }
    }

    /** 上一次记录的前台包名：同一个应用反复切窗口时不该重复触发。 */
    @Volatile
    private var lastForeground: String = ""

    /** 应用切到前台（由无障碍服务回调）。 */
    fun onAppForeground(ctx: Context, pkg: String) {
        if (pkg == ctx.packageName) return
        if (pkg == lastForeground) return
        lastForeground = pkg
        HookStore.all(ctx).filter { it.enabled && it.kind == HookKind.APP_FOREGROUND }.forEach { r ->
            if (r.match.isBlank() || r.match == pkg) {
                trigger(ctx, r, "应用", "打开了 ${appName(ctx, pkg)}（$pkg）")
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // 触发与执行
    // ══════════════════════════════════════════════════════════════════

    private fun trigger(ctx: Context, rule: HookRule, kindLabel: String, detail: String) {
        val now = System.currentTimeMillis()
        val gap = maxOf(rule.cooldownMin * 60_000L, MIN_GAP_MS)
        if (now - rule.lastFired < gap) {
            Log.d(TAG, "冷却中：${rule.name}（${(now - rule.lastFired) / 1000}s）")
            return
        }
        // 静默时段：规则没单独放开就不打扰（半夜的营销推送不该把人格叫醒）
        if (!rule.allowQuiet) {
            val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
            if (Proactive.inQuietHours(Proactive.config(ctx), hour)) {
                HookStore.noteEvent(ctx, HookEvent(now, rule.id, rule.name, rule.kind, "$kindLabel：$detail", "静默时段，已跳过"))
                return
            }
        }

        rule.lastFired = now
        rule.fireCount += 1
        HookStore.update(ctx, rule)
        Log.i(TAG, "触发：${rule.name} ← $kindLabel：$detail")

        val head = rule.name.ifBlank { HookKind.label(rule.kind) }
        when (rule.action) {
            "notify" -> {
                val body = rule.payload.ifBlank { "$kindLabel：$detail" }
                runCatching {
                    com.seltran.net.NotifyTools.execute(
                        ctx, "notify",
                        """{"title":${js(head)},"body":${js(body)},"mode":"banner","key":"hook_${rule.id}","sound":true}""",
                    )
                }
                HookStore.noteEvent(ctx, HookEvent(now, rule.id, head, rule.kind, "$kindLabel：$detail", "已发通知"))
            }

            "prompt" -> {
                // 带上最近的通知流水：用户举的例子「早八点把昨晚的通知汇总」需要原文，
                // 只给"到点了"三个字，模型只能编。时间窗按规则类型取：
                //  · 通知类 → 最近 2 小时（单条通知触发的整理）
                //  · 时间类 → 最近 10 小时（覆盖"昨晚"）
                val window = if (rule.kind == HookKind.TIME) 10 * 3600_000L else 2 * 3600_000L
                val flow = recentNotifications(now - window)
                val task = rule.payload.ifBlank { detail } +
                    if (flow.isBlank()) "" else "\n\n（最近收到的通知，供参考）\n$flow"
                scope.launch {
                    val r = runCatching {
                        com.seltran.data.Autonomous.start(ctx, task, "钩子·$head", detail)
                    }.getOrElse { "启动失败：${it.message}" }
                    HookStore.noteEvent(ctx, HookEvent(now, rule.id, head, rule.kind, "$kindLabel：$detail", r))
                }
            }

            "workflow" -> {
                scope.launch {
                    val r = runCatching {
                        com.seltran.auto.wf.executor.WorkflowEngine.run(rule.payload)
                    }.getOrElse { "工作流失败：${it.message}" }
                    HookStore.noteEvent(ctx, HookEvent(now, rule.id, head, rule.kind, "$kindLabel：$detail", r.take(120)))
                }
            }

            else -> {
                // speak（默认）：把事件本身交给人格，让它决定说不说、说什么
                scope.launch {
                    val r = runCatching {
                        Proactive.speakOnEvent(ctx, head, "$kindLabel：$detail", "hook:${rule.kind}")
                    }.getOrElse { "生成失败：${it.message}" }
                    HookStore.noteEvent(ctx, HookEvent(now, rule.id, head, rule.kind, "$kindLabel：$detail", r.take(160)))
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // 各监听器
    // ══════════════════════════════════════════════════════════════════

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * 网络监听。
     * 用 `registerDefaultNetworkCallback`（API 24+）而不是注册 `CONNECTIVITY_CHANGE` 广播：
     * 后者在 Android 7+ 的后台被限制、Android 8+ 几乎收不到，且会一次收到多个重复事件。
     */
    private fun registerNetwork(ctx: Context) {
        if (networkCallback != null) return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                        onNetwork(ctx, HookKind.NETWORK_WIFI, currentSsid(ctx))
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                        onNetwork(ctx, HookKind.NETWORK_MOBILE, null)
                }
            }

            override fun onLost(network: Network) {
                val active = runCatching { cm.activeNetwork }.getOrNull()
                if (active == null) onNetwork(ctx, HookKind.NETWORK_OFFLINE, null)
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onSuccess { networkCallback = cb }
            .onFailure { Log.w(TAG, "网络监听注册失败：${it.message}") }
    }

    @Suppress("DEPRECATION")
    private fun currentSsid(ctx: Context): String? = runCatching {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        val raw = wm.connectionInfo?.ssid ?: return null
        raw.trim().removeSurrounding("\"")
    }.getOrNull()

    /**
     * 时间规则：每 30 秒扫一次，命中当前分钟就触发。
     *
     * 不用 AlarmManager 给每条规则排闹钟：规则增删都要重新排，容易漏；
     * 而"每分钟检查一个字符串"的成本远低于维护几十个 PendingIntent。
     * 真正需要精确到秒的场景（定时任务）走 `auto/schedule`，那是另一套。
     */
    private fun startTimeTicker(ctx: Context) {
        scope.launch {
            var lastMinute = ""
            while (true) {
                runCatching {
                    val now = Date()
                    val hhmm = SimpleDateFormat("HH:mm", Locale.CHINA).format(now)
                    if (hhmm != lastMinute) {
                        lastMinute = hhmm
                        val rules = HookStore.all(ctx).filter { it.enabled && it.kind == HookKind.TIME }
                        rules.filter { timeHit(it.match, hhmm) }.forEach { r ->
                            trigger(ctx, r, "时间", "到 $hhmm 了")
                        }
                    }
                }.onFailure { Log.w(TAG, "时间检查异常：${it.message}") }
                delay(20_000)
            }
        }
    }

    // ── 位置 ────────────────────────────────────────────────────

    @Volatile
    private var locListener: android.location.LocationListener? = null

    /**
     * 位置监听：**只在这条规则存在时才注册**。
     *
     * 精度用 `PASSIVE_PROVIDER` + `NETWORK_PROVIDER` 各注册一个：
     *  · PASSIVE 不主动定位，只在别的应用定位时"顺便"拿到位置 —— 零额外耗电；
     *  · NETWORK 在完全没人定位时兜底（WiFi/基站，几十米精度，够了）。
     * 不用 GPS_PROVIDER：持续 GPS 一天能吃掉 20% 电量，钩子不需要这个精度。
     */
    private fun startLocation(ctx: Context) {
        val need = HookStore.all(ctx).any {
            it.enabled && (it.kind == HookKind.LOCATION_ENTER || it.kind == HookKind.LOCATION_EXIT)
        }
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        if (!need) {
            locListener?.let { l -> runCatching { lm.removeUpdates(l) } }
            locListener = null
            return
        }
        if (locListener != null) return
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: Location) {
                onLocation(ctx, location.latitude, location.longitude)
            }
            // API < 30 的旧回调，必须实现（不实现就不编译）
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        val providers = buildList {
            if (lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) add(LocationManager.PASSIVE_PROVIDER)
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) {
            Log.w(TAG, "没有可用的定位 provider，位置钩子无法工作")
            return
        }
        runCatching {
            providers.forEach { p ->
                lm.requestLocationUpdates(p, 120_000L, 80f, listener, android.os.Looper.getMainLooper())
            }
            locListener = listener
        }.onFailure { Log.w(TAG, "位置监听注册失败（多半是没授权）：${it.message}") }
    }

    // ══════════════════════════════════════════════════════════════════
    // 匹配
    // ══════════════════════════════════════════════════════════════════

    private fun keywordHit(pattern: String, text: String): Boolean {
        val keys = pattern.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (keys.isEmpty()) return true
        return keys.any { text.contains(it, ignoreCase = true) }
    }

    private fun timeHit(pattern: String, hhmm: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return false
        if ('-' !in p) return p == hhmm
        val (a, b) = p.split('-', limit = 2).map { it.trim() }
        // 跨零点区间（22:30-01:00）
        return if (a <= b) hhmm in a..b else hhmm >= a || hhmm <= b
    }

    private fun parseGeo(match: String): Triple<Double, Double, Double>? {
        val parts = match.split(",").map { it.trim() }
        if (parts.size < 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        val r = parts.getOrNull(2)?.toDoubleOrNull() ?: 300.0
        return Triple(lat, lon, r)
    }

    /** Haversine：手机端不需要高精度，这个公式在几百米尺度误差 < 1 米。 */
    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    private fun appName(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun js(s: String): String = buildString {
        append('"')
        s.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }

    // ══════════════════════════════════════════════════════════════════
    // 权限状态（界面用）
    // ══════════════════════════════════════════════════════════════════

    data class Status(
        val notification: Boolean,
        val sms: Boolean,
        val location: Boolean,
        val accessibility: Boolean,
        val batteryOptIgnored: Boolean,
    )

    fun status(ctx: Context): Status = Status(
        notification = HookNotificationService.isConnected,
        sms = ctx.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED,
        location = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED,
        accessibility = com.seltran.service.SeltranAccessibilityService.instance != null,
        batteryOptIgnored = runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(ctx.packageName)
        }.getOrDefault(false),
    )

    /** 一条「现在能不能工作」的人话总结，界面顶部直接显示。 */
    fun statusText(ctx: Context): String {
        val s = status(ctx)
        val bad = buildList {
            if (!s.notification) add("通知监听未开")
            if (!s.sms) add("短信权限未给")
            if (!s.location) add("定位未授权")
            if (!s.accessibility) add("无障碍未开")
            if (!s.batteryOptIgnored) add("电池优化未关闭")
        }
        return if (bad.isEmpty()) "全部就绪" else bad.joinToString(" · ")
    }

    /** 一分钟内的触发次数（界面显示"正在工作"的动态证据）。 */
    fun recentCount(ctx: Context): Int {
        val now = System.currentTimeMillis()
        return HookStore.events(ctx).count { now - it.at < 24 * 3600_000L }
    }

    /** 测试用：手动触发一条规则，立即看结果。 */
    fun test(ctx: Context, rule: HookRule): String {
        rule.lastFired = 0L
        trigger(ctx, rule, "测试", "这是手动测试，不是真实事件")
        return "已触发「${rule.name.ifBlank { HookKind.label(rule.kind) }}」，看下面的记录"
    }

    /** 判断某类事件在当前系统上**有没有可能**被收到（给新建规则时提示用）。 */
    fun available(ctx: Context, kind: String): Boolean {
        val s = status(ctx)
        return when (kind) {
            HookKind.NOTIFICATION -> s.notification
            HookKind.SMS -> s.sms
            HookKind.LOCATION_ENTER, HookKind.LOCATION_EXIT -> s.location
            HookKind.APP_FOREGROUND -> s.accessibility
            else -> true
        }
    }

    /** 闹钟/唤醒后的自愈：确保监听还在（进程可能刚被重建）。 */
    fun ensure(ctx: Context) {
        if (!started) init(ctx) else runCatching { registerNetwork(ctx) }
    }

}
