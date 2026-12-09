package com.seltran.net

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 系统提醒工具：让 AI 能主动在系统层面叫人。
 *
 * ## 四种投递方式（mode）
 *
 * | mode         | 表现                                                                 |
 * |--------------|----------------------------------------------------------------------|
 * | `popup`      | **系统弹窗**（默认）：悬浮窗卡片盖在任何界面之上，息屏时亮屏显示             |
 * | `banner`     | 通知栏顶部横幅（heads-up）                                               |
 * | `silent`     | 只进通知栏，不响不震                                                     |
 * | `fullscreen` | 锁屏全屏提醒页；系统不给全屏权限时自动改用悬浮窗，而不是悄悄降级成横幅       |
 *
 * ## 为什么要 popup 这一层（上一版「没做出来」的真因）
 *
 * 旧实现只有 NotificationCompat —— 那是**通知栏**，不是弹窗。真机上有三道墙：
 *  1. Android 13+ `POST_NOTIFICATIONS` 是运行时权限，启动期不申请就永远拿不到，
 *     `nm.notify` 之前就被 `hasPostNotification()` 挡死，返回「发不出去」；
 *  2. heads-up 受渠道重要度 / 免打扰 / 国产 ROM 自启动管理影响，常常只躺在通知栏；
 *  3. Android 14+ `USE_FULL_SCREEN_INTENT` 默认不给普通应用，
 *     `setFullScreenIntent` 被系统吞掉 → 息屏提醒等于没有。
 *
 * [NotifyOverlay] 走的是完全独立的悬浮窗通道：**不需要通知权限**。
 * 所以即使通知被系统关掉，只要给过「显示在其他应用上层」，系统弹窗照样能弹出来。
 * 通知仍然会同时发一份，用户没及时看弹窗时通知栏还留着一条。
 *
 * 所有降级都如实写进返回值，绝不出现「已发送」但其实什么都没发生。
 */
object NotifyTools {

    private const val CH_BANNER = "seltran_ai_banner"
    private const val CH_SILENT = "seltran_ai_silent"
    private const val CH_FULLSCREEN = "seltran_ai_fullscreen"

    private val json = Json { ignoreUnknownKeys = true }

    fun owns(name: String): Boolean = name == "notify"

    fun definitionsJson() = buildJsonArray {
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "notify")
                put("description",
                    "发一条系统提醒给用户。默认 popup=真正的系统弹窗（悬浮窗卡片盖在任何界面上，" +
                        "息屏也能亮屏显示），同时留一条通知。用户说「提醒我…」「到点叫我」" +
                        "「跑完告诉我」「叫我起床」时用它。" +
                        "mode 取值：" +
                        "popup=系统弹窗（默认，最显眼）；" +
                        "banner=通知栏顶部横幅；" +
                        "silent=只进通知栏不打扰；" +
                        "fullscreen=锁屏全屏提醒页（闹钟/叫醒类，系统不给全屏权限时自动改用系统弹窗）。" +
                        "只是一次性提醒就用它；「每天早上 8 点」这种重复提醒改用 schedule_task。")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("title", buildJsonObject {
                            put("type", "string")
                            put("description", "提醒标题，一句话说清是什么事，如「该吃药了」")
                        })
                        put("body", buildJsonObject {
                            put("type", "string")
                            put("description", "正文细节，可省略")
                        })
                        put("mode", buildJsonObject {
                            put("type", "string")
                            put("description", "popup（默认，系统弹窗）/ banner（顶部横幅）/ silent（仅通知栏）/ fullscreen（锁屏全屏 + 亮屏）")
                            put("enum", buildJsonArray {
                                add(JsonPrimitive("popup"))
                                add(JsonPrimitive("banner"))
                                add(JsonPrimitive("silent"))
                                add(JsonPrimitive("fullscreen"))
                            })
                        })
                        put("wake", buildJsonObject {
                            put("type", "boolean")
                            put("description", "是否点亮屏幕（默认：popup / fullscreen 为 true）")
                        })
                        put("sound", buildJsonObject {
                            put("type", "boolean")
                            put("description", "是否响铃+震动（默认：silent 为 false，其它为 true）")
                        })
                        put("ongoing", buildJsonObject {
                            put("type", "boolean")
                            put("description", "通知是否常驻（用户滑不掉）。默认 false；不影响系统弹窗")
                        })
                        put("timeoutSec", buildJsonObject {
                            put("type", "integer")
                            put("description", "系统弹窗 / 全屏提醒自动关闭秒数，默认 60，0=一直显示到用户点「知道了」")
                        })
                        put("key", buildJsonObject {
                            put("type", "string")
                            put("description", "同 key 的提醒会原地替换而不是堆一屏（如同一任务的进度更新）")
                        })
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("title")) })
                })
            })
        })
    }

    fun execute(context: Context, name: String, argsJson: String): String {
        if (name != "notify") return "未知提醒工具：$name"
        val args = runCatching {
            json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap())
        }.getOrDefault(JsonObject(emptyMap()))
        fun str(k: String): String? = args[k]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        fun bool(k: String, def: Boolean): Boolean =
            args[k]?.jsonPrimitive?.content?.let { it.equals("true", true) } ?: def
        fun int(k: String, def: Int): Int =
            args[k]?.jsonPrimitive?.content?.toIntOrNull() ?: def

        val title = str("title") ?: return "notify 需要 title（一句话说清是什么提醒）"
        val body = str("body").orEmpty()
        val requested = (str("mode") ?: "popup").lowercase()
        val sound = bool("sound", requested != "silent")
        val ongoing = bool("ongoing", false)
        val timeoutSec = int("timeoutSec", 60).coerceIn(0, 3600)
        val key = str("key") ?: "seltran_ai_notify"
        val wantWakeDefault = requested == "popup" || requested == "fullscreen"
        val wantWake = bool("wake", wantWakeDefault)
        /** AI 回复完成通知传 true：悬浮窗卡片上多一个「打开对话」，点一下回聊天看全文。 */
        val openChat = bool("openChat", false)

        val notes = mutableListOf<String>()
        val ctx = context.applicationContext

        // ── 第 0 步：先把三枚系统开关补齐 ──
        //
        // 「提醒弹不出来」绝大多数时候不是代码写错，而是用户从没去设置里把
        // 「通知 / 显示在其他应用上层 / 全屏提醒」打开 —— 这三枚都是要手动翻菜单的特殊权限。
        // 本应用手里有 shell 通道（Shizuku / 无线调试 / USB / root），能直接 grant 就不用让用户
        // 自己去翻；开不成的部分把「缺哪枚、点哪里」原样带回去，不留「已发送」的假象。
        val permFix = runCatching { NotifyPermission.ensure(ctx) }.getOrNull()
        if (permFix != null && !permFix.allOk) notes += permFix.message

        // ── 通道可用性：三枚开关相互独立，逐个如实判定 ──
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val canSendNotif = NotifyPermission.hasNotification(ctx) && nm != null
        val canOverlay = NotifyPermission.hasOverlay(ctx)

        if (!canSendNotif) {
            notes += "通知发不出去（权限或应用通知开关被关）；系统弹窗/全屏页不依赖它，仍会试着弹。"
        }
        if (!canOverlay) {
            notes += "没有「显示在其他应用上层」权限，系统弹窗弹不出来；" +
                "到「设置 › 应用 › Seltran › 显示在其他应用上层」打开后立即生效。"
        }

        var effectiveMode = when (requested) {
            "banner", "silent", "fullscreen", "popup" -> requested
            else -> "popup"
        }

        val fsiAllowed = NotifyPermission.hasFullScreen(ctx)

        // popup 没悬浮窗权限就退到横幅（不留「已弹窗」的假象）。
        if (effectiveMode == "popup" && !canOverlay) {
            effectiveMode = "banner"
        }
        // fullscreen 缺全屏权限时：能弹悬浮窗就用悬浮窗盖锁屏，而不是悄悄降成横幅。
        if (effectiveMode == "fullscreen" && !fsiAllowed) {
            if (canOverlay) {
                notes += "系统没给「全屏提醒」权限（Android 14 起默认关闭），已改用系统弹窗" +
                    "盖在锁屏上并点亮屏幕。"
                effectiveMode = "popup"
            } else {
                notes += "系统没给「全屏提醒」权限，也没有悬浮窗权限，只能降级为横幅" +
                    "（息屏时可能看不到）。"
                effectiveMode = "banner"
            }
        }

        val wantOverlay = effectiveMode == "popup"
        /** 需要「叫醒人」的模式：popup / fullscreen。banner、silent 不抢屏幕。 */
        val wantsAttention = effectiveMode == "popup" || effectiveMode == "fullscreen"

        // 息屏 / 锁屏时再叠一条独立通道：直接 startActivity 拉起全屏提醒页。
        //
        // 为什么要多这一条：`setFullScreenIntent` 在国产 ROM 上经常被吞（尤其开了省电策略、
        // 或系统判定本应用不是闹钟类的），结果就是「到点了锁屏一动不动」。
        // 而**持有 SYSTEM_ALERT_WINDOW 的应用是 Android 10「后台禁止启动 Activity」的豁免对象**，
        // 所以只要悬浮窗权限在，直接 startActivity 反而更可靠 ——
        // SeltranReminderActivity 自带 showWhenLocked + turnScreenOn，能盖住锁屏并点亮屏幕。
        val screenOff = runCatching {
            !(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        }.getOrDefault(false)
        val wantPage = wantsAttention && screenOff && canOverlay

        if (!canSendNotif && !wantOverlay && !wantPage) {
            return buildString {
                append("发不出去：通知、系统弹窗、全屏页三条通道都不可用。\n")
                append(NotifyPermission.summary(ctx))
                if (permFix?.log?.isNotBlank() == true) {
                    append("\n\n自动开启的执行记录：\n").append(permFix.log)
                }
            }
        }

        // ── ① 通知（能发就发一份，用户没看弹窗时通知栏还留着）──
        var notifOk = false
        if (canSendNotif) {
            ensureChannel(ctx, effectiveMode, sound)
            notifOk = runCatching {
                nm.notify(key, key.hashCode(), buildNotification(ctx, effectiveMode, key, title, body, sound, ongoing, timeoutSec, fsiAllowed))
            }.isSuccess
            if (!notifOk) notes += "通知被系统拒绝（常见于 App 级通知被关闭）。"
        }

        // ── ② 系统弹窗（不依赖通知权限）──
        var overlayOk = false
        if (wantOverlay) {
            overlayOk = NotifyOverlay.show(ctx, key, title, body, timeoutSec, openChat)
            if (!overlayOk) {
                notes += "系统弹窗挂载失败（悬浮窗权限可能被系统回收）；已保留通知栏这条。"
                if (canSendNotif) runCatching {
                    nm.notify(key, key.hashCode(), buildNotification(ctx, "banner", key, title, body, sound, ongoing, timeoutSec, false))
                }
            }
        }

        // ── ③ 息屏 / 锁屏直拉全屏页 ──
        var pageOk = false
        if (wantPage) {
            pageOk = launchReminderPage(ctx, title, body, timeoutSec)
            if (!pageOk) notes += "全屏提醒页没拉起来（系统拦了后台启动 Activity），已靠通知与弹窗兜住。"
        }

        if (!notifOk && !overlayOk && !pageOk) {
            return "发不出去：通知、系统弹窗、全屏页都没成功。" +
                if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n") { "- $it" }
        }

        // 亮屏：息屏时把屏幕点起来，否则弹窗挂在黑屏上也看不见
        if (wantWake || (wantsAttention && screenOff)) wakeScreen(ctx)

        val shown = if (body.isNotBlank()) "「$title」／$body" else "「$title」"
        val modeText = when {
            pageOk -> "锁屏全屏提醒（全屏页已拉起）"
            overlayOk && fsiAllowed -> "系统弹窗 + 全屏提醒"
            overlayOk -> "系统弹窗（盖在界面/锁屏之上）"
            fsiAllowed && effectiveMode == "fullscreen" -> "锁屏全屏提醒"
            effectiveMode == "silent" -> "静默通知栏提醒"
            effectiveMode == "banner" -> "顶部横幅提醒"
            else -> "通知栏提醒"
        }
        return buildString {
            append("已发出").append(modeText).append("：").append(shown)
            if (notifOk) append("\n通知栏：已发一条")
            if (overlayOk) append("\n系统弹窗：已弹出（${if (timeoutSec > 0) "$timeoutSec 秒后自动收起" else "等用户点「知道了」"}）")
            if (pageOk) append("\n全屏页：已拉起并在 ${if (timeoutSec > 0) "$timeoutSec 秒" else "用户点「知道了」"}后关闭")
            if (notes.isNotEmpty()) {
                append("\n注意：")
                notes.forEach { append("\n- ").append(it) }
            }
        }
    }

    // ── 内部 ────────────────────────────────────────────────────

    private fun channelOf(mode: String) = when (mode) {
        "silent" -> CH_SILENT
        "fullscreen" -> CH_FULLSCREEN
        else -> CH_BANNER
    }

    private fun ensureChannel(context: Context, mode: String, sound: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val id = channelOf(mode)
        val (name, importance) = when (mode) {
            "silent" -> "AI 静默提醒" to NotificationManager.IMPORTANCE_LOW
            else -> "AI 系统提醒" to NotificationManager.IMPORTANCE_HIGH
        }
        if (nm.getNotificationChannel(id) != null) return
        val ch = NotificationChannel(id, name, importance).apply {
            description = "AI 主动发出的提醒（对话里说「提醒我…」时产生）"
            setShowBadge(true)
            if (mode != "silent" && sound) {
                enableVibration(true)
            }
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    private fun buildNotification(
        context: Context,
        mode: String,
        key: String,
        title: String,
        body: String,
        sound: Boolean,
        ongoing: Boolean,
        timeoutSec: Int,
        fsiAllowed: Boolean,
    ): android.app.Notification {
        val notifId = key.hashCode()
        val open = PendingIntent.getActivity(
            context, notifId,
            Intent(context, com.seltran.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, channelOf(mode))
            .setSmallIcon(com.seltran.R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .apply { if (body.isNotBlank()) setContentText(body) }
            .setContentIntent(open)
            .setAutoCancel(!ongoing)
            .setOngoing(ongoing)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)

        when (mode) {
            "silent" -> {
                builder.setPriority(NotificationCompat.PRIORITY_LOW)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setSilent(true)
            }
            "fullscreen" -> {
                builder.setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                if (sound) builder.setDefaults(NotificationCompat.DEFAULT_ALL)
                if (fsiAllowed) {
                    builder.setFullScreenIntent(reminderIntent(context, notifId, title, body, timeoutSec), true)
                }
            }
            else -> {
                builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                if (sound) builder.setDefaults(NotificationCompat.DEFAULT_ALL) else builder.setSilent(true)
                // popup / banner 也要挂全屏意图：亮屏时系统自动走 heads-up，息屏时才是全屏页。
                // 之前只在 fullscreen 模式挂，导致默认的 popup 模式息屏后只有悬浮窗、
                // 系统层面「当没这条提醒」，这是「息屏提醒不弹」的一个直接原因。
                if (fsiAllowed) {
                    builder.setFullScreenIntent(reminderIntent(context, notifId, title, body, timeoutSec), true)
                }
            }
        }
        return builder.build()
    }

    /** 全屏提醒页 Intent（复用定时任务那套已经调对的 Activity）。 */
    private fun reminderIntent(
        context: Context, id: Int, title: String, body: String, timeoutSec: Int,
    ): PendingIntent = PendingIntent.getActivity(
        context, id + 7919,
        Intent(context, com.seltran.auto.SeltranReminderActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TITLE, title)
            putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TEXT, body.ifBlank { "提醒" })
            putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_BADGE, "Seltran 提醒")
            putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TIMEOUT_SEC, timeoutSec)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * 直接把全屏提醒页拉起来（不经通知、不经悬浮窗）。
     *
     * 为什么这条路比 `setFullScreenIntent` 可靠：后者要过系统「全屏通知」授权，
     * Android 14 起默认拒绝，国产 ROM 还会再加一层省电策略拦截；
     * 而**持有 SYSTEM_ALERT_WINDOW 的应用不受 Android 10 后台启动 Activity 限制**，
     * startActivity 能直接成。页面自己带 showWhenLocked + turnScreenOn，
     * 所以盖锁屏、点亮屏幕都由它负责。
     *
     * @return startActivity 是否没被系统当场拒绝（不抛异常）。
     */
    private fun launchReminderPage(
        ctx: Context,
        title: String,
        body: String,
        timeoutSec: Int,
    ): Boolean = runCatching {
        ctx.startActivity(
            Intent(ctx, com.seltran.auto.SeltranReminderActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
                putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TITLE, title)
                putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TEXT, body.ifBlank { "提醒" })
                putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_BADGE, "Seltran 提醒")
                putExtra(com.seltran.auto.SeltranReminderActivity.EXTRA_TIMEOUT_SEC, timeoutSec)
            },
        )
        true
    }.getOrElse {
        android.util.Log.w("SeltranNotify", "全屏提醒页拉不起来：${it.message}")
        false
    }

    /** 抓一把短命亮屏 WakeLock：部分 ROM 只认 WakeLock 才会真的点亮屏幕。 */
    private fun wakeScreen(context: Context) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isInteractive) return
            @Suppress("DEPRECATION")
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "Seltran:NotifyWake",
            )?.apply {
                setReferenceCounted(false)
                acquire(10_000L)
            }
        }
    }

    /** 给设置页「去开通知权限」用。 */
    fun openNotificationSettings(context: Context) =
        NotifyPermission.openAppNotificationSettings(context)

    /** 给设置页「去开系统弹窗」用。 */
    fun openOverlaySettings(context: Context) =
        NotifyPermission.openOverlaySettings(context)

    /** 给设置页「去开全屏提醒」用（Android 14 起是独立页面）。 */
    fun openFullScreenSettings(context: Context) =
        NotifyPermission.openFullScreenSettings(context)

    /**
     * 三枚开关一次补齐（设置页「一键开启」按钮）。
     *
     * 阻塞执行，必须在后台线程调用。
     */
    fun ensurePermissions(context: Context): NotifyPermission.Result =
        NotifyPermission.ensure(context.applicationContext)
}
