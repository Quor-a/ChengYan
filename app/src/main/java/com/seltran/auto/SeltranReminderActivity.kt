package com.seltran.auto

import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Paper3

/**
 * 息屏 / 锁屏**全屏提醒**页。
 * 配合通知的 `fullScreenIntent` 使用：定时任务在息屏、锁屏状态到达时，系统会把本页
 * 直接盖在锁屏之上并点亮屏幕；亮屏状态则系统自动降级为 heads-up 弹窗（不会打断用户）。
 * 三条必须做对的系统行为（少一条就是「到点了什么都没发生」）：
 * 1. `setShowWhenLocked(true)` + `setTurnScreenOn(true)`（API 27+），低版本用
 *    `FLAG_SHOW_WHEN_LOCKED | FLAG_TURN_SCREEN_ON | FLAG_DISMISS_KEYGUARD` 兜底；
 * 2. 抓一把 `SCREEN_BRIGHT_WAKE_LOCK`（10 秒）—— 部分 ROM 只认 WakeLock 才真的亮屏；
 * 3. 不依赖任何 UI 状态（Compose 组合外也能起），纯系统层展示，点任意处关闭。
 */
class SeltranReminderActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "reminder_title"
        const val EXTRA_TEXT = "reminder_text"
        const val EXTRA_BADGE = "reminder_badge"

        /**
         * 自动关闭秒数。0 或未设置 = 一直显示到用户点「知道了」（定时任务的既有行为）。
         * AI 主动发的提醒会带上这个值，避免一次误触的提醒把屏幕亮一整夜。
         */
        const val EXTRA_TIMEOUT_SEC = "reminder_timeout_sec"
    }

    private var wakeLock: PowerManager.WakeLock? = null

    /** 自动关闭定时器（只用于 [EXTRA_TIMEOUT_SEC] > 0 的提醒）。 */
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD,
            )
        }
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        wakeLock = pm?.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "Seltran:Reminder",
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire(10 * 1000L) }
        }

        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Seltran 提醒"
        val body = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        val badge = intent.getStringExtra(EXTRA_BADGE) ?: "Seltran 定时提醒"
        val timeoutSec = intent.getIntExtra(EXTRA_TIMEOUT_SEC, 0)

        setContent { ReminderScreen(badge, title, body) { close() } }

        // 自动关闭：AI 主动发的提醒可能连续来几条，不让它把屏幕一直占着。
        // 只对 timeoutSec>0 的提醒生效（定时任务默认 0 = 等用户点「知道了」）。
        if (timeoutSec > 0) {
            handler.postDelayed({ if (!isFinishing) close() }, timeoutSec * 1000L)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun close() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        finish()
    }
}

@Composable
private fun ReminderScreen(badge: String, title: String, body: String, onDismiss: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color(0xF20B0E14)).clickable { onDismiss() },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 420.dp)
                .padding(24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Paper3)
                .padding(22.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(AccentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Alarm, null, Modifier.size(16.dp), tint = Accent)
                }
                Spacer(Modifier.size(9.dp))
                Text(badge, fontSize = 12.sp, color = Ink3, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink, lineHeight = 26.sp)
            if (body.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(body, fontSize = 14.sp, color = Ink2, lineHeight = 21.sp)
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Accent)
                        .clickable { onDismiss() }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text("知道了", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
