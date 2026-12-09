package com.seltran.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.seltran.R

/**
 * 锁屏通知（AI 回复完成）—— 对齐 ZorvAI `QuroReplyNotifier` 的完整做法。
 *
 * ## 为什么单开一个类
 *
 * [NotifyTools] 的 popup 是**悬浮窗卡片**（TYPE_APPLICATION_OVERLAY），走的是窗口通道；
 * 而截图里系统设置中的「锁屏 / 横幅」两个勾，管的是**通知渠道**。这是两套完全不同的
 * 系统机制：悬浮窗盖在屏幕上，锁屏通知进的是锁屏通知栏 + heads-up 横幅。
 * 之前只做了前者，所以系统里把「锁屏」「横幅」都勾上，锁屏上依然什么都没有。
 *
 * ## 四个必须齐的点（缺一个锁屏就不显示）
 *
 * 1. **专用渠道** `seltran_ai_reply`、`IMPORTANCE_HIGH` —— 只有 HIGH 才出 heads-up 横幅。
 *    🔴 故意用全新的 channel id：Android 不允许应用修改**已存在**渠道的 importance，
 *    老渠道若在旧版本被建成 DEFAULT，改代码也救不回来；新 id 首次创建即为 HIGH。
 * 2. 渠道 `lockscreenVisibility = VISIBILITY_PUBLIC`，通知也 `setVisibility(PUBLIC)`
 *    —— 否则锁屏上只显示「有一条通知」而不给内容。
 * 3. `CATEGORY_MESSAGE` + `MessagingStyle(Person)` —— 系统/国产 ROM 把它当「消息」
 *    对待，锁屏与横幅的展示优先级远高于 `CATEGORY_REMINDER`。
 * 4. Android 10+ 附 `BubbleMetadata` + `addPerson`：离开 App 也能以气泡回到对话。
 *
 * 前台不调用本类（用户在对话框里能直接看到回复）；由 [ReplyCompletionNotifier]
 * 在「非前台」时补发这一条。
 */
object ReplyNotifier {

    /** 专用渠道：全新 id，绕开「旧渠道 importance 不可改」的坑。 */
    const val CHANNEL_ID = "seltran_ai_reply"
    private const val NOTIF_ID = 2001

    /** 创建渠道。幂等；已存在就不动（不能也不该改用户手动调过的重要性）。 */
    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "AI 回复通知",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "AI 回复完成时在锁屏与横幅上显示（消息样式）"
            setShowBadge(true)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    /**
     * 发一条锁屏可见的「消息」通知。
     *
     * @param sender 显示名（人格名 / 完成或失败标题）
     * @param text   回复正文摘要
     */
    fun notifyReply(ctx: Context, sender: String, text: String): String {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
            ?: return "锁屏通知发不出去：拿不到 NotificationManager"
        val snippet = text.lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.take(200)
            .orEmpty()
            .ifBlank { "（空回复）" }

        val tap = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, com.seltran.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_chat", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val me = Person.Builder().setName("我").build()
        val ai = Person.Builder().setName(sender).build()
        val style = NotificationCompat.MessagingStyle(me)
            .addMessage(snippet, System.currentTimeMillis(), ai)

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(sender)
            .setContentText(snippet)
            .setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .addPerson(ai)

        // 气泡：Android 10+ 才有。用独立 try 包住 —— 某些 ROM 不支持气泡时，
        // 不能连累主通知一起发不出去。不设 shortcutId（工程里没有对应 shortcut，
        // 硬填一个不存在的 id 反而会让系统把气泡丢掉）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val bubbleIntent = Intent(ctx, com.seltran.MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("open_chat", true)
                }
                val bpi = PendingIntent.getActivity(
                    ctx, NOTIF_ID + 10000, bubbleIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                            PendingIntent.FLAG_MUTABLE else 0),
                )
                val icon = IconCompat.createWithResource(ctx, R.mipmap.ic_launcher)
                builder.setBubbleMetadata(
                    NotificationCompat.BubbleMetadata.Builder(bpi, icon)
                        .setDesiredHeight(600)
                        .build(),
                )
            }
        }

        return runCatching {
            nm.notify(NOTIF_ID, builder.build())
            "锁屏通知已发出：$snippet"
        }.getOrElse { "锁屏通知发送失败：${it.message}" }
    }

    /** 设置页「试一下」：不等 AI，直接发一条能出现在锁屏/横幅上的测试消息。 */
    fun preview(ctx: Context): String = notifyReply(
        ctx,
        "Seltran · 回复完成（测试）",
        "这是一条锁屏通知测试。锁屏或下拉通知中心能看到它，就说明渠道的「锁屏 / 横幅」通了。",
    )

    // ── 锁屏 / 横幅 自检 ────────────────────────────────────────

    data class Lockscreen(val ok: Boolean, val detail: String)

    /**
     * 逐项检查。系统「锁屏显示通知」总开关与渠道的「锁屏 / 横幅」勾选
     * **应用无法用代码强制打开**（Android 只给用户），所以这里如实报告并给跳转。
     */
    fun lockscreen(ctx: Context): Lockscreen {
        val nm = ctx.getSystemService(NotificationManager::class.java)
            ?: return Lockscreen(false, "拿不到通知服务")
        if (!runCatching { nm.areNotificationsEnabled() }.getOrDefault(true)) {
            return Lockscreen(false, "应用通知总开关被关，先去「设置 › 应用 › Seltran › 通知」打开")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return Lockscreen(true, "当前系统无渠道概念，跟随系统通知设置")
        }
        val ch = nm.getNotificationChannel(CHANNEL_ID)
            ?: return Lockscreen(false, "专用渠道还没建，发一条 AI 回复或点「试一下」即会自动创建")
        if (ch.importance < NotificationManager.IMPORTANCE_HIGH) {
            return Lockscreen(false, "渠道重要度被降为 ${ch.importance}（< HIGH），横幅出不来了")
        }
        if (ch.importance == NotificationManager.IMPORTANCE_NONE) {
            return Lockscreen(false, "渠道被系统完全关闭")
        }
        if (ch.lockscreenVisibility == Notification.VISIBILITY_SECRET) {
            return Lockscreen(false, "渠道被设成「不在锁屏显示」")
        }
        // 系统级「锁屏显示通知」总开关（部分 ROM 键名不同，读不到就当已开）
        val sysOn = runCatching {
            Settings.Secure.getInt(ctx.contentResolver, "lock_screen_show_notifications", 1) == 1
        }.getOrDefault(true)
        if (!sysOn) {
            return Lockscreen(false, "系统「在锁屏上显示通知」总开关是关的（设置 › 通知与控制中心）")
        }
        return Lockscreen(true, "HIGH 渠道 + 锁屏可见，锁屏与横幅都会显示回复内容")
    }

    /** 直接跳到**本渠道**的系统设置页 —— 用户能像截图那样勾「锁屏」「横幅」。 */
    fun openChannelSettings(ctx: Context) {
        val i = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", ctx.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // 少数 ROM 没有渠道页会抛 ActivityNotFound，回落应用通知设置
        runCatching { ctx.startActivity(i) }.onFailure {
            runCatching { NotifyTools.openNotificationSettings(ctx) }
        }
    }
}
