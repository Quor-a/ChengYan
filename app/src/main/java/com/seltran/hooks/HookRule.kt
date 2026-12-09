package com.seltran.hooks

import kotlinx.serialization.Serializable

/**
 * 事件钩子规则。
 *
 * ## 设计目标
 * 用户的原话：「现在我所有的功能，本质上都是被动的……给 AI 加个事件钩子，让它能监听
 * 短信、通知、到达/离开某地、充没充电、电量、联网状态、屏幕开关、某个时间点、某个应用
 * 被打开或关闭。这样 AI 才能从工具变成那个真正住在你手机里的伙伴。」
 *
 * 所以这里的模型只有三件事：**什么事件** → **什么条件** → **做什么**。
 * 不做流程图、不做变量、不做表达式 —— 那是 `auto/wf` 那套工作流的事，
 * 钩子是它的"触发器"，够用就好。
 *
 * ## 为什么 `match` 是一个字符串而不是若干字段
 * 每种事件的条件形态不同（关键词 / 包名 / 坐标半径 / 电量阈值 / 时刻），
 * 用一组可空字段会让界面和序列化都变复杂。这里统一成一个 `match`，各 kind 自己解释：
 *
 * | kind | match 含义 | 示例 |
 * |---|---|---|
 * | `sms` | 关键词，`\|` 分隔，空=全部 | `急\|转账\|验证码` |
 * | `notification` | 关键词，`\|` 分隔，空=全部 | `会议\|老板` |
 * | `location_enter` / `location_exit` | `纬度,经度,半径米` | `31.2304,121.4737,300` |
 * | `battery_low` | 电量阈值 | `20` |
 * | `charging` / `unplugged` | 不用 | 空 |
 * | `network_wifi` / `network_mobile` / `network_offline` | SSID（可空） | `Office-5G` |
 * | `screen_on` / `screen_off` / `unlock` | 不用 | 空 |
 * | `time` | `HH:mm` 或 `HH:mm-HH:mm` | `08:00` / `22:30-23:30` |
 * | `app_foreground` | 包名（可空=任意） | `com.tencent.mm` |
 *
 * ## 动作
 * - `speak`   让人格基于这件事主动说一句（走 [com.seltran.data.Proactive.speakOnEvent]）
 * - `notify`  直接发一条通知，`payload` 是正文，`name` 是标题
 * - `prompt`  把 `payload` 当成用户指令交给后台任务执行（长任务，不占用界面）
 * - `workflow` 跑一条已有的自动化工作流，`payload` 是工作流 id
 */
@Serializable
data class HookRule(
    val id: String,
    var name: String = "",
    var enabled: Boolean = true,
    val kind: String,
    var match: String = "",
    var action: String = "speak",
    var payload: String = "",
    /** 冷却分钟数：同一条规则在这段时间内不重复触发（0 = 不限制）。 */
    var cooldownMin: Int = 30,
    /** 是否允许在静默时段（人格的 23:00–08:00）触发。 */
    var allowQuiet: Boolean = false,
    var lastFired: Long = 0L,
    var fireCount: Int = 0,
    /** 新建时的自然语言说明（界面上显示"这条规则是干什么的"）。 */
    var note: String = "",
) {
    /** 给界面看的一句话描述：条件 + 动作。 */
    fun summary(): String = when (kind) {
        HookKind.SMS -> "收到含「${match.ifBlank { "任意内容" }}」的短信 → ${actionLabel()}"
        HookKind.NOTIFICATION -> "收到含「${match.ifBlank { "任意内容" }}」的通知 → ${actionLabel()}"
        HookKind.LOCATION_ENTER -> "进入 ${geoText()} → ${actionLabel()}"
        HookKind.LOCATION_EXIT -> "离开 ${geoText()} → ${actionLabel()}"
        HookKind.BATTERY_LOW -> "电量低于 ${match.ifBlank { "20" }}% → ${actionLabel()}"
        HookKind.CHARGING -> "插上充电器 → ${actionLabel()}"
        HookKind.UNPLUGGED -> "拔掉充电器 → ${actionLabel()}"
        HookKind.NETWORK_WIFI -> "连上 WiFi${if (match.isBlank()) "" else "「$match」"} → ${actionLabel()}"
        HookKind.NETWORK_MOBILE -> "切到移动数据 → ${actionLabel()}"
        HookKind.NETWORK_OFFLINE -> "断网 → ${actionLabel()}"
        HookKind.SCREEN_ON -> "屏幕点亮 → ${actionLabel()}"
        HookKind.SCREEN_OFF -> "屏幕熄灭 → ${actionLabel()}"
        HookKind.UNLOCK -> "解锁手机 → ${actionLabel()}"
        HookKind.TIME -> "每天 ${match.ifBlank { "08:00" }} → ${actionLabel()}"
        HookKind.APP_FOREGROUND -> "打开${if (match.isBlank()) "任意应用" else "「${appLabel(match)}」"} → ${actionLabel()}"
        else -> "${kind} → ${actionLabel()}"
    }

    private fun geoText(): String {
        val parts = match.split(",").map { it.trim() }
        if (parts.size < 3) return "指定地点"
        val r = parts[2].toIntOrNull() ?: 300
        return "半径 ${r} 米的地点"
    }

    fun actionLabel(): String = when (action) {
        "speak" -> "让我主动说一句"
        "notify" -> "发通知「${name.ifBlank { "提醒" }}」"
        "prompt" -> "后台执行「${payload.take(20)}」"
        "workflow" -> "运行工作流"
        else -> action
    }

    /** 包名 → 应用名（拿不到就原样）。 */
    private fun appLabel(pkg: String): String = runCatching {
        val ctx = com.seltran.SeltranApp.instance
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}

object HookKind {
    const val SMS = "sms"
    const val NOTIFICATION = "notification"
    const val LOCATION_ENTER = "location_enter"
    const val LOCATION_EXIT = "location_exit"
    const val BATTERY_LOW = "battery_low"
    const val CHARGING = "charging"
    const val UNPLUGGED = "unplugged"
    const val NETWORK_WIFI = "network_wifi"
    const val NETWORK_MOBILE = "network_mobile"
    const val NETWORK_OFFLINE = "network_offline"
    const val SCREEN_ON = "screen_on"
    const val SCREEN_OFF = "screen_off"
    const val UNLOCK = "unlock"
    const val TIME = "time"
    const val APP_FOREGROUND = "app_foreground"

    val ALL = listOf(
        SMS, NOTIFICATION, LOCATION_ENTER, LOCATION_EXIT, BATTERY_LOW,
        CHARGING, UNPLUGGED, NETWORK_WIFI, NETWORK_MOBILE, NETWORK_OFFLINE,
        SCREEN_ON, SCREEN_OFF, UNLOCK, TIME, APP_FOREGROUND,
    )

    fun label(kind: String): String = when (kind) {
        SMS -> "收到短信"
        NOTIFICATION -> "收到通知"
        LOCATION_ENTER -> "进入某个地点"
        LOCATION_EXIT -> "离开某个地点"
        BATTERY_LOW -> "电量低"
        CHARGING -> "开始充电"
        UNPLUGGED -> "拔掉充电器"
        NETWORK_WIFI -> "连上 WiFi"
        NETWORK_MOBILE -> "切到移动数据"
        NETWORK_OFFLINE -> "断网"
        SCREEN_ON -> "屏幕点亮"
        SCREEN_OFF -> "屏幕熄灭"
        UNLOCK -> "解锁手机"
        TIME -> "到某个时间点"
        APP_FOREGROUND -> "打开某个应用"
        else -> kind
    }

    /** 这一类的 `match` 怎么填（界面上的输入提示）。 */
    fun matchHint(kind: String): String = when (kind) {
        SMS, NOTIFICATION -> "关键词，多个用 | 分隔；留空 = 全部"
        LOCATION_ENTER, LOCATION_EXIT -> "纬度,经度,半径米（如 31.2304,121.4737,300）"
        BATTERY_LOW -> "电量阈值，如 20"
        NETWORK_WIFI -> "WiFi 名称（留空 = 任意 WiFi）"
        TIME -> "HH:mm 或 HH:mm-HH:mm"
        APP_FOREGROUND -> "应用包名（留空 = 任意应用）"
        else -> "这一类不需要条件"
    }
}

/** 一条触发记录（给界面看「到底有没有在工作」）。 */
@Serializable
data class HookEvent(
    val at: Long,
    val ruleId: String,
    val ruleName: String,
    val kind: String,
    val detail: String,
    val result: String,
)
