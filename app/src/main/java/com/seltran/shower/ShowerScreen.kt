package com.seltran.shower

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.seltran.lib.core.tools.agent.PhoneAgentJobRegistry
import com.seltran.lib.core.tools.agent.ShowerController
import com.seltran.lib.core.tools.agent.ShowerServerManager
import com.seltran.lib.ui.common.displays.VirtualDisplayOverlay
import kotlinx.coroutines.delay

/**
 * 后台虚拟屏的**调用胶水**。
 *
 * 虚拟屏本身（建屏、悬浮窗、H.264 视频、输入注入）全部原样取自 上游：
 *  - `:showerclient` 模块（ShowerController / ShowerServerManager / ShowerVideoRenderer /
 *    ShowerSurfaceView / AIDL）+ assets 里的 shower-server.jar（字节级一致）
 *  - `com.seltran.lib.ui.common.displays.VirtualDisplayOverlay`（1196 行原样）
 *  - 服务端启停与 binder 握手（ShowerServerManager + ShowerBinderReceiver）
 *
 * 本文件只把工具动作翻译成 上游 的调用顺序 —— 顺序照抄 PhoneAgent：
 *   ensureServerStarted → ensureDisplay → VirtualDisplayOverlay.show(displayId)
 * 输入照抄 PhoneAgent 的 Type/Tap/Swipe/Key 分支（文本一律走剪贴板 + KEYCODE_PASTE，
 * 因为 Shower 的 AIDL 没有"注入字符串"接口，只有 key/touch）。
 */
object ShowerScreen {

    /** 一次 launch 的真实结果。**不能只看 AIDL 返回 true 就说应用打开了。** */
    data class LaunchState(
        val accepted: Boolean,
        val landed: Boolean,
        val fullscreen: Boolean,
        val component: String?,
        val top: String?,
        val detail: String,
    )

    /** 截图结果：source 说明画面来自哪条路，width/height 用于坐标换算。 */
    data class ScreenshotState(
        val bytes: ByteArray?,
        val source: String,
        val width: Int,
        val height: Int,
        val detail: String,
    )

    private const val TAG = "ShowerScreen"

    /** 开发者选项「强制使用桌面模式」的全局键。开着时副屏会变成 PC 桌面 + 自由小窗，
     *  与 上游 后台虚拟屏（应用铺满整块屏）完全不同，建屏期间必须临时关掉。 */
    private const val FORCE_DESKTOP_MODE = "force_desktop_mode_on_external_displays"

    @Volatile
    private var savedDesktopMode: String? = null

    /** 与 上游 PhoneAgent 一致：一个任务一块屏。 */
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
        // ⓪ 关键：开发者选项「强制使用桌面模式」开着时，副屏会变成 PC 桌面 + 自由小窗，
        //    上游 的后台虚拟屏不是这个形态（应用应该铺满整块屏）。建屏期间临时关掉，
        //    并销毁已按桌面模式建出来的旧屏；destroy() 时把用户原设置还原。
        prepareNonDesktopDisplay(agentId)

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
                    append("\n通道：" + com.seltran.net.PrivilegedShell.describe())
                    val id = shellIdentity()
                    if (id.isNotBlank()) append("\n执行身份：" + id.lineSequence().first().take(80))
                },
            )
        }

        // ② 建虚拟屏（尺寸缺省按真机像素，与 上游 完全相同）
        val metrics = context.resources.displayMetrics
        val w = if (width > 0) width else metrics.widthPixels
        val h = if (height > 0) height else metrics.heightPixels
        val d = if (dpi > 0) dpi else metrics.densityDpi
        if (!ShowerController.ensureDisplay(agentId, context, w, h, d, bitrateKbps = 3000)) {
            throw IllegalStateException("Shower 建屏失败（ensureDisplay 返回 false），详见 /data/local/tmp/shower.log")
        }
        val displayId = ShowerController.getDisplayId(agentId)
            ?: throw IllegalStateException("Shower 建屏后拿不到 displayId")

        // ②-b 尺寸兼容：服务端建屏时把宽高按 16 对齐（H.264 宏块要求），
        //     逻辑尺寸如果不跟实际画面一致，应用会按错误 dp 布局 → 打开后不是全屏/留黑边。
        //     用 wm 把这块屏的 size/density 钉成实际编码尺寸，两种语法都试（不同 ROM 支持不同）。
        applyDisplayCompat(displayId, d, agentId)

        // ③ 把画面浮到桌面上（上游 的 VirtualDisplayOverlay，原样）
        VirtualDisplayOverlay.getInstance(context, agentId).show(displayId)
        Log.d(TAG, "create: displayId=$displayId size=${w}x$h dpi=$d agentId=$agentId")
        return displayId
    }

    fun displayId(agentId: String = DEFAULT_AGENT): Int? = ShowerController.getDisplayId(agentId)

    fun videoSize(agentId: String = DEFAULT_AGENT): Pair<Int, Int>? = ShowerController.getVideoSize(agentId)

    /** 临时关掉全局「强制使用桌面模式」；返回是否成功关闭。 */
    private suspend fun prepareNonDesktopDisplay(agentId: String) {
        val read = runCatching {
            com.seltran.net.PrivilegedShell.exec(
                "settings get global $FORCE_DESKTOP_MODE", 10_000,
            ).trim()
        }.getOrNull()
        if (!read.isNullOrBlank() && read != "null") savedDesktopMode = read
        runCatching {
            com.seltran.net.PrivilegedShell.exec(
                "settings put global $FORCE_DESKTOP_MODE 0", 10_000,
            )
        }.onFailure { Log.w(TAG, "关闭桌面模式失败：${it.message}") }

        // 旧屏是按桌面模式建的，必须销毁后重建，否则开关改了它还是 PC 桌面
        if (ShowerController.getDisplayId(agentId) != null) {
            ShowerController.shutdown(agentId)
            delay(300)
        }
    }

    /** 把用户的「强制使用桌面模式」设置还原。 */
    fun restoreDesktopMode() {
        val v = savedDesktopMode ?: return
        savedDesktopMode = null
        runCatching {
            kotlinx.coroutines.runBlocking {
                com.seltran.net.PrivilegedShell.exec(
                    "settings put global $FORCE_DESKTOP_MODE $v", 10_000,
                )
            }
        }.onFailure { Log.w(TAG, "还原桌面模式失败：${it.message}") }
    }

    /** 把虚拟屏的逻辑尺寸/密度钉成实际编码尺寸。
     * 只在 shell 通道可用时生效；失败不抛（不同 ROM 的 wm 语法不一致，试两种即可）。
     */
    private suspend fun applyDisplayCompat(displayId: Int, dpi: Int, agentId: String) {
        val size = ShowerController.getVideoSize(agentId) ?: return
        if (size.first <= 0 || size.second <= 0) return
        val wh = "${size.first}x${size.second}"
        listOf(
            "wm size -d $displayId $wh",
            "wm size $displayId:$wh",
            "wm density -d $displayId $dpi",
            "wm density $displayId:$dpi",
        ).forEach { cmd ->
            runCatching { com.seltran.net.PrivilegedShell.exec(cmd, 10_000) }
        }
    }

    /** 这块屏真正的顶层 Activity（不是全局第一个）。 */
    suspend fun topOnDisplay(displayId: Int): String? = runCatching {
        val dump = com.seltran.net.PrivilegedShell.exec("dumpsys activity activities", 20_000)
        com.seltran.net.VirtualDisplayCompat.parseTopActivity(dump, displayId)
    }.getOrNull()

    fun overlayVisible(agentId: String = DEFAULT_AGENT): Boolean =
        VirtualDisplayOverlay.getInstance(
            com.seltran.SeltranApp.instance, agentId,
        ).let { true }

    /**
     * 拉真实应用进这块屏，**并回读落点与全屏状态**。
     *
     * 服务端自己的 launchApp 只调 ActivityOptions.setLaunchDisplayId，不保证全屏，
     * 也不回读结果 —— 这正是「AI 以为打开了、截图却是桌面/小窗」的根源。
     * 这里优先用 shell 的 `am start --display N --window-mode fullscreen -n <组件>`，
     * 失败再退回服务端 AIDL；无论哪条路，最后都用 dumpsys 核对顶层 Activity。
     */
    suspend fun launchDetailed(
        context: Context,
        pkg: String,
        agentId: String = DEFAULT_AGENT,
    ): LaunchState {
        val displayId = ShowerController.getDisplayId(agentId)
            ?: return LaunchState(false, false, false, null, null, "虚拟屏未创建，先 create")
        val compat = com.seltran.net.VirtualDisplayCompat

        // ① 解析真实启动组件（resolve-activity 比 getLaunchIntentForPackage 更准：
        //    后者返回的 intent 有时不带显式组件，落到 display 上会开成桌面）
        var component: String? = null
        var resolveOut = ""
        val resolve = listOf(
            "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg",
            "cmd package resolve-activity --brief $pkg",
        )
        for (cmd in resolve) {
            val out = runCatching { com.seltran.net.PrivilegedShell.exec(cmd, 15_000) }.getOrNull()
            if (out.isNullOrBlank()) continue
            resolveOut = out
            component = compat.parseLauncherComponent(out, pkg)
            if (component != null) break
        }

        // ② 启动：优先全屏，命令不被支持时退回不带 window-mode 的形式
        var accepted = false
        var fullscreen = false
        var lastOut = resolveOut
        if (component != null) {
            for ((cmd, fs) in listOf(
                "am start --display $displayId --window-mode fullscreen -n $component" to true,
                "am start --display $displayId -n $component" to false,
            )) {
                val out = runCatching { com.seltran.net.PrivilegedShell.exec(cmd, 20_000) }.getOrNull()
                lastOut = out.orEmpty()
                if (out != null && !compat.isLaunchFailure(out)) {
                    accepted = true
                    fullscreen = fs
                    break
                }
            }
        }
        // ③ shell 不通就退回服务端通道（此时无法保证全屏，要如实告诉模型）
        if (!accepted) {
            accepted = runCatching { ShowerController.launchApp(agentId, pkg) }.getOrDefault(false)
        }

        delay(800)
        val top = topOnDisplay(displayId)
        val landed = accepted && compat.isLanded(top, pkg)
        if (landed && accepted) {
            runCatching {
                VirtualDisplayOverlay.getInstance(context, agentId).updateCurrentAppPackageName(pkg)
            }
        }
        val detail = buildString {
            if (!accepted) append("启动命令未被接受。")
            else if (!landed) append("命令已发出，但虚拟屏顶层不是目标应用。")
            else append("已落在虚拟屏 displayId=$displayId。")
            if (!fullscreen) append("未能确认全屏窗口模式。")
            if (!landed) {
                append(" 顶层=").append(top ?: "空（屏幕里可能只有桌面）")
                append("。启动输出：").append(lastOut.take(200))
            }
        }
        return LaunchState(accepted, landed, fullscreen, component, top, detail)
    }

    /** 兼容旧调用：只要布尔结果时用。 */
    suspend fun launch(context: Context, pkg: String, agentId: String = DEFAULT_AGENT): Boolean =
        launchDetailed(context, pkg, agentId).landed

    /**
     * shell 输入：`input -d <displayId> ...` 是 Android 官方按屏注入，
     * 比服务端反射 InputManager 更可靠（后者在部分 ROM 上 key 能用、touch 完全无效）。
     */
    private suspend fun shellInput(cmd: String): Boolean {
        val out = runCatching {
            com.seltran.net.PrivilegedShell.exec(cmd, 15_000)
        }.getOrNull() ?: return false
        return !com.seltran.net.VirtualDisplayCompat.isLaunchFailure(out)
    }

    /** 返回 (是否成功, 实际走的路径)。 */
    suspend fun tapDetailed(agentId: String, x: Int, y: Int): Pair<Boolean, String> {
        val id = ShowerController.getDisplayId(agentId)
            ?: return false to "虚拟屏未创建"
        if (shellInput("input -d $id tap $x $y")) return true to "input -d $id tap $x $y"
        val ok = ShowerController.tap(agentId, x, y)
        return ok to if (ok) "服务端 AIDL 注入" else "shell 与 AIDL 注入都失败"
    }

    suspend fun swipeDetailed(
        agentId: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 400,
    ): Pair<Boolean, String> {
        val id = ShowerController.getDisplayId(agentId)
            ?: return false to "虚拟屏未创建"
        if (shellInput("input -d $id swipe $x1 $y1 $x2 $y2 $durationMs")) {
            return true to "input -d $id swipe"
        }
        val ok = ShowerController.swipe(agentId, x1, y1, x2, y2)
        return ok to if (ok) "服务端 AIDL 注入" else "shell 与 AIDL 注入都失败"
    }

    suspend fun tap(agentId: String, x: Int, y: Int): Boolean = tapDetailed(agentId, x, y).first

    suspend fun swipe(agentId: String, x1: Int, y1: Int, x2: Int, y2: Int): Boolean =
        swipeDetailed(agentId, x1, y1, x2, y2).first

    suspend fun keyDetailed(agentId: String, keyCode: Int): Pair<Boolean, String> {
        val id = ShowerController.getDisplayId(agentId)
            ?: return false to "虚拟屏未创建"
        if (shellInput("input -d $id keyevent $keyCode")) {
            return true to "input -d $id keyevent $keyCode"
        }
        val ok = ShowerController.key(agentId, keyCode)
        return ok to if (ok) "服务端 AIDL 注入" else "shell 与 AIDL 注入都失败"
    }

    suspend fun key(agentId: String, keyCode: Int): Boolean = keyDetailed(agentId, keyCode).first

    /**
     * 往虚拟屏里的输入框写文本。
     *
     * 与 上游 PhoneAgent 的 `Type` 分支逐句一致：先清空（Ctrl+A + DEL → CLEAR →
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
                clipboard.setPrimaryClip(ClipData.newPlainText("seltran_input", text))
            } finally {
                set.countDown()
            }
        }
        set.await(2, java.util.concurrent.TimeUnit.SECONDS)
        delay(100)
        return keyDetailed(agentId, KeyEvent.KEYCODE_PASTE).first
    }

    /**
     * 截「这块虚拟屏」，不是主屏。三条路依次尝试：
     *  1. `screencap -p -d <displayId>`（Android 官方按 display 抓图，最可靠、原尺寸）；
     *  2. Shower 服务端 requestScreenshot（它自己建临时 mirroring display，部分 ROM 上拿不到帧）；
     *  3. 悬浮窗 SurfaceView 的 PixelCopy（只有预览尺寸，需要按比例换算坐标）。
     * 每条路都校验 PNG 文件头，绝不把错误文本当图片返回。
     */
    suspend fun screenshotDetailed(
        context: Context,
        agentId: String = DEFAULT_AGENT,
    ): ScreenshotState {
        val id = ShowerController.getDisplayId(agentId)
            ?: return ScreenshotState(null, "none", 0, 0, "虚拟屏未创建，先 create")
        val notes = mutableListOf<String>()

        // ① 官方按 display 截图（base64 穿过 shell 文本通道，避免二进制被吃掉）
        runCatching {
            val out = com.seltran.net.PrivilegedShell.exec(
                "screencap -p -d $id | base64", 20_000,
            )
            val clean = out.filter { !it.isWhitespace() }
            if (clean.length > 100) {
                val bytes = android.util.Base64.decode(clean, android.util.Base64.NO_WRAP)
                if (com.seltran.net.VirtualDisplayCompat.isPng(bytes)) {
                    val (w, h) = com.seltran.net.VirtualDisplayCompat.pngSize(bytes)!!
                    return ScreenshotState(bytes, "screencap -d $id", w, h, "按 displayId=$id 直接截取，原尺寸")
                }
            }
            notes += "screencap -d：无有效 PNG 输出"
        }.onFailure { notes += "screencap -d：${it.message?.take(80)}" }

        // ② 服务端截图
        runCatching {
            val bytes = ShowerController.requestScreenshot(agentId, 8_000L)
            if (bytes != null && com.seltran.net.VirtualDisplayCompat.isPng(bytes)) {
                val (w, h) = com.seltran.net.VirtualDisplayCompat.pngSize(bytes)!!
                return ScreenshotState(bytes, "shower-server", w, h, "服务端截图成功")
            }
            notes += "服务端截图：无画面或超时"
        }.onFailure { notes += "服务端截图：${it.message?.take(80)}" }

        // ③ 悬浮窗预览抓帧（尺寸可能与虚拟屏不同，必须回报比例）
        runCatching {
            val bytes = VirtualDisplayOverlay.getInstance(context, agentId).captureCurrentFramePng()
            if (bytes != null && com.seltran.net.VirtualDisplayCompat.isPng(bytes)) {
                val (w, h) = com.seltran.net.VirtualDisplayCompat.pngSize(bytes)!!
                val vw = ShowerController.getVideoSize(agentId)?.first ?: 0
                val vh = ShowerController.getVideoSize(agentId)?.second ?: 0
                val ratio = if (vw > 0 && w > 0) "%.3f".format(vw.toFloat() / w) else "?"
                return ScreenshotState(
                    bytes, "overlay-preview", w, h,
                    "截图来自悬浮窗预览 ${w}x${h}，虚拟屏 ${vw}x${vh}，坐标换算比例约 $ratio（截图坐标 × 比例 = 虚拟屏坐标）",
                )
            }
            notes += "悬浮窗抓帧：无画面"
        }.onFailure { notes += "悬浮窗抓帧：${it.message?.take(80)}" }

        val log = logTail(10).take(400)
        return ScreenshotState(
            null, "none", 0, 0,
            "三条截图路都失败（${notes.joinToString("；")}）。服务日志尾部：$log",
        )
    }

    suspend fun screenshot(agentId: String = DEFAULT_AGENT): ByteArray? =
        screenshotDetailed(com.seltran.SeltranApp.instance, agentId).bytes


    /** 销毁虚拟屏 + 摘掉悬浮窗（上游 的关闭语义）。 */
    fun destroy(context: Context, agentId: String = DEFAULT_AGENT, cancelJob: Boolean = true) {
        runCatching {
            if (cancelJob) PhoneAgentJobRegistry.cancelAgent(agentId, "用户关闭了虚拟屏")
        }
        runCatching { VirtualDisplayOverlay.hide(agentId) }
        runCatching { ShowerController.shutdown(agentId) }
        restoreDesktopMode()
    }

    fun hideAll() {
        runCatching { VirtualDisplayOverlay.hideAll() }
    }


    /** 服务日志尾部（诊断用；服务起不来时唯一能看出原因的地方）。 */
    suspend fun logTail(lines: Int = 60): String = runCatching {
        com.seltran.net.PrivilegedShell.exec(
            "tail -n $lines /data/local/tmp/shower.log 2>/dev/null",
            20_000,
        ).trim()
    }.getOrElse { "读日志失败：${it.message}" }

    /** 当前 shell 通道实际以什么身份执行（`id` 的真实输出）。 */
    suspend fun shellIdentity(): String = runCatching {
        com.seltran.net.PrivilegedShell.exec("id", 15_000).trim()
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
