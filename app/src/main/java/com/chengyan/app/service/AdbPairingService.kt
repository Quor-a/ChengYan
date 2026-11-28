package com.chengyan.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 无线调试配对服务 —— 对齐 Shizuku 完整版 `AdbPairingService`。
 *
 * ## 为什么必须有这个服务（用户原话：「配对码没有通知栏怎么填配对码？？？？」）
 *
 * Android 11+ 的配对码只出现在**系统「使用配对码配对设备」的那个弹窗**里，App 无法读取
 * （那是 systemui 的窗口，除非拿到无障碍/Accessibility 才能抓）。所以 Shizuku 的做法是
 * 反过来：**把输入框放到通知栏**。
 *
 * 流程（和 Shizuku 一模一样）：
 * 1. 前台服务启动 → 通知栏出「正在搜索配对服务…」（无声、不可滑掉）；
 * 2. mDNS 扫到 `_adb-tls-pairing._tcp` 端口 → 通知换成「已找到配对服务 :PORT」+
 *    一个 **RemoteInput 输入框动作**（在通知栏里直接敲 6 位码，不用切回 App）；
 * 3. 收到码 → 后台 `AdbPairClient` 配对（127.0.0.1:port）→ 通知变「配对着…」；
 * 4. 结果通知：成功（并自动 connect + 固化特权）/ 端口不通 / 配对码错误。
 *
 * 状态同时写进 SharedPreferences（`adb_pairing`），设置页轮询它显示，所以关闭服务后
 * 结果不会丢。
 */
class AdbPairingService : Service() {

    companion object {
        private const val TAG = "AdbPairing"
        const val CHANNEL = "adb_pairing"
        private const val NID = 0x9D01

        private const val ACTION_START = "com.chengyan.app.adb.PAIR_START"
        private const val ACTION_REPLY = "com.chengyan.app.adb.PAIR_REPLY"
        private const val ACTION_STOP = "com.chengyan.app.adb.PAIR_STOP"

        private const val KEY_CODE = "pairing_code"
        private const val KEY_PORT = "pairing_port"

        /** 结果共享区（设置页读它，服务被杀也不丢）。 */
        const val PREF = "adb_pairing"
        /** idle / searching / found / working / succeed / failed */
        const val K_STATUS = "status"
        const val K_MESSAGE = "message"
        const val K_PORT = "port"

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "无线调试配对", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                    setAllowBubbles(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }

        /** 通知是否可用（Android 13+ 需要运行时权限；用户关掉渠道也要能告知）。 */
        fun notificationsEnabled(ctx: Context): Boolean {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return false
            val ch = nm.getNotificationChannel(CHANNEL) ?: return true
            return ch.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun start(ctx: Context) {
            ensureChannel(ctx)
            writeState(ctx, "searching", "正在搜索配对服务…", 0)
            val i = Intent(ctx, AdbPairingService::class.java).setAction(ACTION_START)
            runCatching { ctx.startForegroundService(i) }
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, AdbPairingService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(i) }
        }

        fun readStatus(ctx: Context): String =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(K_STATUS, "idle") ?: "idle"

        fun readMessage(ctx: Context): String =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(K_MESSAGE, "") ?: ""

        fun readPort(ctx: Context): Int =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(K_PORT, 0)

        private fun writeState(ctx: Context, status: String, msg: String, port: Int) {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(K_STATUS, status)
                .putString(K_MESSAGE, msg)
                .putInt(K_PORT, port)
                .apply()
        }
    }

    private var scope: CoroutineScope? = null
    private var searchJob: Job? = null
    private var foundPort = 0
    private var finished = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                writeState(this, "idle", "已取消搜索", 0)
                searchJob?.cancel()
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REPLY -> {
                // ⚠️ RemoteInput 的结果必须在 onStartCommand 里同步取（Intent 之后会被回收）
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
                val port = intent.getIntExtra(KEY_PORT, foundPort)
                if (code.length >= 6 && port > 0) {
                    doPair(code, port)
                } else {
                    // 码不对/端口丢了 → 回到「请再输一次」
                    notifyFound(port.takeIf { it > 0 } ?: foundPort)
                }
                startFg(searchingOrInput())
                return START_REDELIVER_INTENT
            }

            else -> {
                // ACTION_START（含 intent==null 的系统重启）
                finished = false
                foundPort = 0
                writeState(this, "searching", "正在搜索配对服务…", 0)
                startFg(searchingNotification())
                startSearch()
                return START_REDELIVER_INTENT
            }
        }
    }

    private fun startFg(n: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NID, n)
            }
        }.onFailure {
            // Android 12+ 后台启动前台服务受限：仍然把通知贴出来，功能照常跑
            Log.w(TAG, "startForeground 失败，改用普通通知", it)
            runCatching {
                getSystemService(NotificationManager::class.java)?.notify(NID, n)
            }
        }
    }

    // ── mDNS 搜索 ──────────────────────────────────────────────────────

    private fun startSearch() {
        if (searchJob?.isActive == true) return
        val s = scope ?: return
        searchJob = s.launch {
            // 配对端口只在「使用配对码配对设备」弹窗开着时才广播，所以循环搜到为止
            while (isActive && !finished) {
                val list = runCatching {
                    com.chengyan.app.net.AdbDiscovery.discover(
                        this@AdbPairingService, com.chengyan.app.net.AdbDiscovery.PAIRING, 10_000,
                    )
                }.getOrDefault(emptyList())
                val p = list.firstOrNull()?.port ?: 0
                if (p > 0) {
                    foundPort = p
                    writeState(this@AdbPairingService, "found", "已找到配对服务，端口 $p —— 在通知栏输入 6 位配对码", p)
                    runCatching {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NID, foundNotification(p))
                    }
                    return@launch
                }
                // 没扫到：维持「搜索中」，继续下一轮（弹窗可能还没打开）
                writeState(this@AdbPairingService, "searching", "正在搜索配对服务…请确认「使用配对码配对设备」弹窗已打开", 0)
            }
        }
    }

    // ── 配对执行 ───────────────────────────────────────────────────────

    private fun doPair(code: String, port: Int) {
        finished = true
        searchJob?.cancel()
        writeState(this, "working", "正在配对（端口 $port）…", port)
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NID, workingNotification())
        }
        val s = scope ?: return
        s.launch {
            // AdbManager.pair 内部：AdbPairClient 配对 → 自动 mDNS 找 connect 端口 →
            // 自动 connect → 自动 starter 固化特权。一条龙，用户只输 6 位码。
            val out = runCatching {
                com.chengyan.app.net.AdbManager.pair(this@AdbPairingService, "127.0.0.1", port, code)
            }.getOrElse { "配对异常：${it.message ?: it.javaClass.simpleName}" }

            val ok = !out.contains("配对失败") && !out.contains("配对异常")
            writeState(
                this@AdbPairingService,
                if (ok) "succeed" else "failed",
                out,
                port,
            )
            runCatching {
                getSystemService(NotificationManager::class.java)?.notify(NID, resultNotification(ok, out))
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    // ── 通知构造 ───────────────────────────────────────────────────────

    private fun smallIcon(): Icon =
        Icon.createWithResource(this, android.R.drawable.stat_sys_data_bluetooth)

    /** 「输入配对码」的 RemoteInput 动作 —— 通知栏里直接敲码，这是 Shizuku 的关键手法。 */
    private fun replyAction(port: Int): Notification.Action {
        val remote = RemoteInput.Builder(KEY_CODE)
            .setLabel("6 位配对码")
            .build()
        val pi = PendingIntent.getForegroundService(
            this,
            0x1001,
            Intent(this, AdbPairingService::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(KEY_PORT, port),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(smallIcon(), "输入配对码", pi)
            .addRemoteInput(remote)
            .build()
    }

    private fun stopAction(): Notification.Action {
        val pi = PendingIntent.getService(
            this,
            0x1002,
            Intent(this, AdbPairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(smallIcon(), "停止搜索", pi).build()
    }

    private fun openAppIntent(): PendingIntent? = runCatching {
        val i = packageManager.getLaunchIntentForPackage(packageName)
            ?: return@runCatching null
        i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        PendingIntent.getActivity(this, 0x1003, i, PendingIntent.FLAG_IMMUTABLE)
    }.getOrNull()

    private fun base(): Notification.Builder {
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setColor(0xFFB4653A.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
        openAppIntent()?.let { b.setContentIntent(it) }
        return b
    }

    private fun searchingNotification(): Notification =
        base()
            .setContentTitle("正在搜索无线调试配对服务")
            .setContentText("请打开 设置 › 开发者选项 › 无线调试 › 使用配对码配对设备")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "1. 打开「使用配对码配对设备」，系统会弹出一个含 6 位码和端口的对话框；\n" +
                        "2. 本通知会自动变成「已找到配对服务」，点「输入配对码」直接在下拉通知里敲那 6 位数字；\n" +
                        "3. 配对成功后自动连接并固化权限，之后关 Wi-Fi 也仍然可用。"
                )
            )
            .addAction(stopAction())
            .build()

    private fun foundNotification(port: Int): Notification =
        base()
            .setContentTitle("已找到配对服务 · 端口 $port")
            .setContentText("点右侧「输入配对码」填入系统弹窗里的 6 位数字")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "端口 $port 已确认（走本机回环 127.0.0.1，不经 Wi-Fi 数据面）。\n" +
                        "现在去看系统那个「使用配对码配对设备」弹窗，把里面的 6 位数字敲进右边的输入框。"
                )
            )
            .addAction(replyAction(port))
            .addAction(stopAction())
            .build()

    private fun workingNotification(): Notification =
        base()
            .setContentTitle("正在配对…")
            .setContentText("正在与 127.0.0.1 完成 TLS + SPAKE2 配对握手")
            .build()

    /** 收码前一直挂着的那条（onStartCommand 的 reply 分支要有个可展示的通知）。 */
    private fun searchingOrInput(): Notification =
        if (foundPort > 0) foundNotification(foundPort) else searchingNotification()

    private fun resultNotification(ok: Boolean, text: String): Notification {
        val b = base().setOngoing(false)
        if (ok) {
            b.setContentTitle("无线调试配对成功")
                .setContentText("已自动连接并固化特权 · 关 Wi-Fi 后权限仍在")
                .setStyle(Notification.BigTextStyle().bigText(text))
        } else {
            b.setContentTitle("配对失败")
                .setContentText(text.lineSequence().firstOrNull().orEmpty().take(80))
                .setStyle(Notification.BigTextStyle().bigText(text))
        }
        return b.build()
    }

    private fun notifyFound(port: Int) {
        if (port <= 0) return
        foundPort = port
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NID, foundNotification(port))
        }
    }

    override fun onDestroy() {
        searchJob?.cancel()
        scope?.cancel()
        scope = null
        super.onDestroy()
    }
}
