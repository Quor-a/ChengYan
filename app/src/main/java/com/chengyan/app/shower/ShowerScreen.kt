package com.chengyan.app.shower

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.ai.assistance.calw.os.core.tools.agent.PhoneAgentJobRegistry
import com.ai.assistance.calw.os.core.tools.agent.ShowerController
import com.ai.assistance.calw.os.core.tools.agent.ShowerServerManager
import com.ai.assistance.calw.os.ui.common.displays.VirtualDisplayOverlay
import kotlinx.coroutines.delay

/**
 * 后台虚拟屏的**调用胶水**。
 *
 * 虚拟屏本身（建屏、悬浮窗、H.264 视频、输入注入）全部原样取自 ZorvAI：
 *  - `:showerclient` 模块（ShowerController / ShowerServerManager / ShowerVideoRenderer /
 *    ShowerSurfaceView / AIDL）+ assets 里的 shower-server.jar（字节级一致）
 *  - `com.ai.assistance.calw.os.ui.common.displays.VirtualDisplayOverlay`（1196 行原样）
 *  - 服务端启停与 binder 握手（ShowerServerManager + ShowerBinderReceiver）
 *
 * 本文件只把工具动作翻译成 ZorvAI 的调用顺序 —— 顺序照抄 PhoneAgent：
 *   ensureServerStarted → ensureDisplay → VirtualDisplayOverlay.show(displayId)
 * 输入照抄 PhoneAgent 的 Type/Tap/Swipe/Key 分支（文本一律走剪贴板 + KEYCODE_PASTE，
 * 因为 Shower 的 AIDL 没有"注入字符串"接口，只有 key/touch）。
 */
object ShowerScreen {

    private const val TAG = "ShowerScreen"

    /** 与 ZorvAI PhoneAgent 一致：一个任务一块屏。 */
    private const val DEFAULT_AGENT = "default"

    /**
     * 建屏并弹出悬浮窗。
     *
     * @return 成功时返回 displayId；失败抛出带原因的异常（绝不假装成功）。
     */
    suspend fun create(
        context: Context,
        agentId: String = DEFAULT_AGENT,
        width: Int = 0,
        height: Int = 0,
        dpi: Int = 0,
    ): Int {
        // ① 起服务进程（shower-server.jar / app_process）。已活着时直接复用缓存的 Binder。
        //    第一次可能因为服务进程刚被杀而超时，重试一次（服务端会自己 15 秒无客户端退出）。
        var started = ShowerServerManager.ensureServerStarted(context)
        if (!started) {
            Log.w(TAG, "首次启动失败：${ShowerServerManager.lastError}；重试一次")
            runCatching { ShowerServerManager.stopServer() }
            delay(500)
            started = ShowerServerManager.ensureServerStarted(context)
        }
        if (!started) {
            throw IllegalStateException(
                buildString {
                    append(ShowerServerManager.lastError ?: "Shower 服务启动失败")
                    append("\n通道：" + com.chengyan.app.net.PrivilegedShell.describe())
                    val id = shellIdentity()
                    if (id.isNotBlank()) append("\n执行身份：" + id.lineSequence().first().take(80))
                },
            )
        }

        // ② 建虚拟屏（尺寸缺省按真机像素，与 ZorvAI 完全相同）
        val metrics = context.resources.displayMetrics
        val w = if (width > 0) width else metrics.widthPixels
        val h = if (height > 0) height else metrics.heightPixels
        val d = if (dpi > 0) dpi else metrics.densityDpi
        if (!ShowerController.ensureDisplay(agentId, context, w, h, d, bitrateKbps = 3000)) {
            throw IllegalStateException("Shower 建屏失败（ensureDisplay 返回 false），详见 /data/local/tmp/shower.log")
        }
        val displayId = ShowerController.getDisplayId(agentId)
            ?: throw IllegalStateException("Shower 建屏后拿不到 displayId")

        // ③ 把画面浮到桌面上（ZorvAI 的 VirtualDisplayOverlay，原样）
        VirtualDisplayOverlay.getInstance(context, agentId).show(displayId)
        Log.d(TAG, "create: displayId=$displayId size=${w}x$h dpi=$d agentId=$agentId")
        return displayId
    }

    fun displayId(agentId: String = DEFAULT_AGENT): Int? = ShowerController.getDisplayId(agentId)

    fun videoSize(agentId: String = DEFAULT_AGENT): Pair<Int, Int>? = ShowerController.getVideoSize(agentId)

    fun overlayVisible(agentId: String = DEFAULT_AGENT): Boolean =
        VirtualDisplayOverlay.getInstance(
            com.chengyan.app.ChengYanApp.instance, agentId,
        ).let { true }

    /** 拉真实应用进这块屏。 */
    suspend fun launch(context: Context, pkg: String, agentId: String = DEFAULT_AGENT): Boolean {
        val ok = ShowerController.launchApp(agentId, pkg)
        if (ok) {
            runCatching {
                VirtualDisplayOverlay.getInstance(context, agentId).updateCurrentAppPackageName(pkg)
            }
        }
        return ok
    }

    suspend fun tap(agentId: String, x: Int, y: Int): Boolean = ShowerController.tap(agentId, x, y)

    suspend fun swipe(agentId: String, x1: Int, y1: Int, x2: Int, y2: Int): Boolean =
        ShowerController.swipe(agentId, x1, y1, x2, y2)

    suspend fun key(agentId: String, keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BACK -> ShowerController.key(agentId, KeyEvent.KEYCODE_BACK)
        KeyEvent.KEYCODE_HOME -> ShowerController.key(agentId, KeyEvent.KEYCODE_HOME)
        else -> ShowerController.key(agentId, keyCode)
    }

    /**
     * 往虚拟屏里的输入框写文本。
     *
     * 与 ZorvAI PhoneAgent 的 `Type` 分支逐句一致：先清空（Ctrl+A + DEL → CLEAR →
     * MOVE_END + 200 次 DEL 兜底），再把文本放进剪贴板，最后送 KEYCODE_PASTE。
     * Shower 的 AIDL 只有按键与触摸，没有"注入字符串"的接口，所以这是唯一可行路径。
     */
    suspend fun type(context: Context, text: String, agentId: String = DEFAULT_AGENT): Boolean {
        var cleared = false
        val selectedAll = ShowerController.keyWithMeta(agentId, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        if (selectedAll) {
            delay(80)
            cleared = ShowerController.key(agentId, KeyEvent.KEYCODE_DEL)
        }
        if (!cleared) cleared = ShowerController.key(agentId, KeyEvent.KEYCODE_CLEAR)
        if (!cleared) {
            ShowerController.key(agentId, KeyEvent.KEYCODE_MOVE_END)
            repeat(200) { ShowerController.key(agentId, KeyEvent.KEYCODE_DEL) }
        }
        delay(300)
        if (text.isEmpty()) return true

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: throw IllegalStateException("系统剪贴板不可用")
        // 剪贴板只能在主线程操作
        val main = Handler(Looper.getMainLooper())
        val set = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText("chengyan_input", text))
            } finally {
                set.countDown()
            }
        }
        set.await(2, java.util.concurrent.TimeUnit.SECONDS)
        delay(100)
        return ShowerController.key(agentId, KeyEvent.KEYCODE_PASTE)
    }

    /** 直接从服务端取一帧 PNG（不需要悬浮窗存在）。 */
    suspend fun screenshot(agentId: String = DEFAULT_AGENT): ByteArray? =
        ShowerController.requestScreenshot(agentId, 3000L)

    /** 销毁虚拟屏 + 摘掉悬浮窗（ZorvAI 的关闭语义）。 */
    fun destroy(context: Context, agentId: String = DEFAULT_AGENT, cancelJob: Boolean = true) {
        runCatching {
            if (cancelJob) PhoneAgentJobRegistry.cancelAgent(agentId, "用户关闭了虚拟屏")
        }
        runCatching { VirtualDisplayOverlay.hide(agentId) }
        runCatching { ShowerController.shutdown(agentId) }
    }

    fun hideAll() {
        runCatching { VirtualDisplayOverlay.hideAll() }
    }


    /** 服务日志尾部（诊断用；服务起不来时唯一能看出原因的地方）。 */
    suspend fun logTail(lines: Int = 60): String = runCatching {
        com.chengyan.app.net.PrivilegedShell.exec(
            "tail -n $lines /data/local/tmp/shower.log 2>/dev/null",
            20_000,
        ).trim()
    }.getOrElse { "读日志失败：${it.message}" }

    /** 当前 shell 通道实际以什么身份执行（`id` 的真实输出）。 */
    suspend fun shellIdentity(): String = runCatching {
        com.chengyan.app.net.PrivilegedShell.exec("id", 15_000).trim()
    }.getOrElse { "" }

    /** 可启动应用清单（零特权，PackageManager 查询 launcher 应用）。 */
    fun launchableApps(context: Context, limit: Int = 60): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName
                if (pkg == null) null
                else {
                    val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                    label to pkg
                }
            }
            .distinctBy { it.second }
            .sortedBy { it.first }
        return if (list.size > limit) list.take(limit) else list
    }

    /** 停掉整个 Shower 服务进程。 */
    suspend fun stopServer(): Boolean = ShowerServerManager.stopServer()
}
