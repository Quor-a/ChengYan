/*
 * 后台虚拟屏特权服务 —— 机制忠实移植自 开源上游 SeltranShellService（其源自 Mika，Apache-2.0）。
 * 在 Shizuku 特权进程（shell uid）内运行；只作用于本服务自建的虚拟屏，绝不碰主屏。
 */
package com.seltran.shell

import com.seltran.ISeltranShellService

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.hardware.display.VirtualDisplay

class SeltranShellService : ISeltranShellService.Stub() {

    companion object {
        private const val TAG = "SeltranShellSvc"
        private const val MAIN_DISPLAY = 0
        private const val MAX_TASKS = 200
        private const val TAP_MS = 60L
        private const val STROKE_MAX_POINTS = 400
        private const val STROKE_MAX_MS = 10_000L

        // startApp 返回码（对齐上游契约）
        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        const val START_OK_RESUMED = 10
        const val START_OK_MOVED = 11
        const val START_OK_SECOND = 12
        const val START_OK_TAKEOVER = 13

        private const val USER_CURRENT = -2
        private const val START_USER_NOT_ALLOWED = 8
        private const val KEY_COPY_USERS = "users"

        // mainArrivals() Bundle 键（对齐 seltran MainScreenWatch）
        private const val KEY_TASK = "taskId"
        private const val KEY_PACKAGE = "packageName"
        private const val KEY_USER = "userId"
        private const val KEY_AT = "at"
        private const val KEY_FROM = "from"
        private const val KEY_ACTIVITY = "topActivity"
        private const val KEY_NOW = "now"

        private const val USER_ACTIVITY_TOUCH = 2
        private const val INJECT_MODE_ASYNC = 0
        private const val VIRTUAL_KEYBOARD = -1

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_*（部分为隐藏常量）
        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16
        private const val IME_POLICY = 0 // LOCAL：输入法出现在虚拟屏上，主屏焦点不变

        private val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }

        /** 按键白名单：绝不发电源/音量等整机按键（这些只注入到自建虚拟屏）。 */
        private val ALLOWED_KEYS: Set<Int> = setOf(
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_MENU,
        )
    }

    override fun destroy() { kotlin.system.exitProcess(0) }

    override fun exec(command: String): String = execTimed(command, 60_000)

    override fun execTimed(command: String, timeoutMs: Long): String = try {
        // stdin 接 /dev/null：本进程是被 Shizuku 拉起的 UserService，
        // 继承来的 stdin 是一条永远不会有数据的管道，命令里只要有一次读就挂死。
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", "exec 0</dev/null; $command"))

        // 🔴 stdout / stderr **必须并发读**。旧实现是「先 readText() 读完 stdout，
        //    再 readText() 读 stderr」——子进程把 stderr 写满管道缓冲（约 64KB）就会
        //    阻塞在 write 上，这边还在等 stdout EOF，双方互等，永不返回。
        //    本方法跑在 Shizuku 的 UserService 进程里，一卡就永久占住一个 Binder 线程；
        //    多来几次这个进程就彻底不响应，用户看到的就是「Shizuku 被搞坏了」。
        //    同时补上真正的超时：旧代码把超时判定写在阻塞读**之后**，
        //    `done.await(0)` 恒为未完成，等于永远报超时、也永远收不掉进程。
        val sbOut = StringBuilder()
        val sbErr = StringBuilder()
        val latch = java.util.concurrent.CountDownLatch(2)
        Thread {
            runCatching {
                sbOut.append(p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            }
            latch.countDown()
        }.apply { isDaemon = true; name = "seltran-exec-out"; start() }
        Thread {
            runCatching {
                sbErr.append(p.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            }
            latch.countDown()
        }.apply { isDaemon = true; name = "seltran-exec-err"; start() }

        val finished = latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) runCatching { p.destroyForcibly() }
        runCatching { p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }

        val text = (sbOut.toString() + sbErr.toString()).ifBlank { "(无输出)" }.trim()
        if (finished) text else "$text\nexit=timeout"
    } catch (t: Throwable) { "ERR ${t.message}" }

    // ═══════════════ 后台虚拟屏 ═══════════════

    private val privilegedContext: Context by lazy { SeltranShellContext.create() }

    /** 不能用 getSystemService：那绑的是宿主上下文，包名与 shell uid 对不上会被拒。 */
    private val displayManager: DisplayManager by lazy {
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(privilegedContext) as DisplayManager
    }

    private val taskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    /** displayId → VirtualDisplay。注入与启动都只认这里的 key（白名单）。 */
    private val displays = HashMap<Int, VirtualDisplay>()
    private val launchLock = Any()

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        val vd = displayManager.createVirtualDisplay("seltran-agent", width, height, dpi, surface, displayFlags())
        val id = vd.display.displayId
        synchronized(displays) { displays[id] = vd }
        setImePolicy(id)
        id
    } catch (t: Throwable) { Log.e(TAG, "createDisplay failed", t); -1 }

    override fun releaseDisplay(displayId: Int) {
        val vd = synchronized(displays) { displays.remove(displayId) }
        runCatching { vd?.release() }
    }

    private fun ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

    override fun startApp(displayId: Int, packageName: String): Int = synchronized(launchLock) {
        if (packageName.isBlank() || !ownDisplay(displayId)) return START_ERROR
        // ── 接管阶梯（对齐 seltran SeltranShellService.startApp，按代价从低到高）──
        // ① 本屏已有该 app：带到前台，不重启（状态全保留）
        taskIdOn(displayId, packageName)?.let { tid -> if (bringToFront(tid)) return START_OK_RESUMED }
        // ② 自己的另一块后台屏上有：挪过来（不抢用户主屏）
        otherOwnTask(packageName, displayId)?.let { (tid, from) ->
            if (moveTask(tid, displayId)) {
                taskIdOn(displayId, packageName)?.let { bringToFront(it) }
                return START_OK_MOVED
            }
        }
        // ③ / ④ 主屏状态
        mainScreenTask(packageName)?.let { main ->
            if (!main.visible) {
                // 用户没在看（任务只是留在栈里）：直接挪过来，他感觉不到
                if (moveTask(main.taskId, displayId)) {
                    taskIdOn(displayId, packageName)?.let { bringToFront(it) }
                    return START_OK_MOVED
                }
            }
            // 用户可能正看着，或挪不动：先在后台屏「另起独立实例」，绝不先动他那一份
            if (startFresh(displayId, packageName, multiple = true)) return START_OK_SECOND
            // 起不来才接管（挪走用户那份，任务状态保留）
            if (moveTask(main.taskId, displayId)) {
                taskIdOn(displayId, packageName)?.let { bringToFront(it) }
                return START_OK_TAKEOVER
            }
            return START_IN_USE_ON_MAIN
        }
        // ⑤ 全新启动：launchIntent 为空单独返回 START_NOT_FOUND(2)，
        //    上层靠这个码去查应用分身/工作资料（「只装在分身里」≠ 没装）
        if (launchIntent(packageName) == null) return START_NOT_FOUND
        return if (startFresh(displayId, packageName, multiple = false)) START_OK else START_ERROR
    }

    /** 在指定屏上新起实例；multiple=true 时加 MULTIPLE_TASK，与主屏已有任务并存。 */
    private fun startFresh(displayId: Int, packageName: String, multiple: Boolean): Boolean {
        val intent = launchIntent(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (multiple) intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        return startIntentOnDisplay(intent, displayId, USER_CURRENT)
    }

    /** 自己的其它后台屏上该包的任务：(taskId, displayId)。 */
    private fun otherOwnTask(packageName: String, displayId: Int): Pair<Int, Int>? = try {
        val others = synchronized(displays) { displays.keys.toSet() } - displayId
        if (others.isEmpty()) null
        else allTasks().firstOrNull {
            displayOfTask0(it) in others && packagesOf(it).contains(packageName)
        }?.let { TASK_INFO.getField("taskId").getInt(it) to displayOfTask0(it) }
    } catch (t: Throwable) { null }

    /**
     * 该任务是否真的对用户可见（= 他此刻在看）。判据从强到弱：
     * ① TaskInfo.isVisible（方法/字段）② 等于当前焦点 root task ③ 主屏最近使用的第一个任务。
     * 都拿不到时保守判为不可见：宁可接管（可挪回），不要因读不到字段就一律放弃。
     */
    private fun isTaskVisible(task: Any): Boolean {
        val id = TASK_INFO.getField("taskId").getInt(task)
        runCatching {
            val m = task.javaClass.methods.firstOrNull { it.name == "isVisible" && it.parameterTypes.isEmpty() }
            if (m != null) return (m.invoke(task) as? Boolean) ?: false
        }
        runCatching {
            val f = TASK_INFO.getDeclaredField("isVisible").apply { isAccessible = true }
            return f.getBoolean(task)
        }
        val focused = focusedTaskId()
        if (focused > 0) return focused == id
        return runCatching {
            tasksOn(MAIN_DISPLAY).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } == id
        }.getOrDefault(false)
    }

    private fun focusedTaskId(): Int = runCatching {
        val m = taskManager.javaClass.methods.firstOrNull {
            it.name == "getFocusedRootTaskId" && it.parameterTypes.isEmpty()
        } ?: return -1
        (m.invoke(taskManager) as? Int) ?: -1
    }.getOrDefault(-1)

    /** 该包是否正被用户看着（主屏可见/在焦点）。旧实现「栈里出现过就算在用」是错的。 */
    private fun inUseOnMainScreen(packageName: String): Boolean =
        mainScreenTask(packageName)?.visible == true

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean {
        if (!ownDisplay(displayId)) return false
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        val up = MotionEvent.obtain(now, now + TAP_MS, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        return try {
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            // 注入失败退回 `input -d` 命令（同为 shell 身份，任一通道可用即可）
            if (!inject(down, displayId)) {
                !exec("input -d $displayId tap $x $y").contains("Exception")
            } else {
                inject(up, displayId) || inject(up, displayId) || !exec("input -d $displayId tap $x $y").contains("Exception")
            }
        } finally { down.recycle(); up.recycle() }
    }

    override fun injectKey(displayId: Int, keyCode: Int): Boolean {
        if (!ownDisplay(displayId) || keyCode !in ALLOWED_KEYS) return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        if (!inject(down, displayId)) {
            return !exec("input -d $displayId keyevent $keyCode").contains("Exception")
        }
        return inject(up, displayId) || inject(up, displayId) ||
            !exec("input -d $displayId keyevent $keyCode").contains("Exception")
    }

    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean {
        if (!ownDisplay(displayId)) return false
        val n = times.size
        if (n < 2 || n > STROKE_MAX_POINTS || xs.size != n || ys.size != n) return false
        if (times[0] != 0L || times.last() > STROKE_MAX_MS) return false
        // 时间戳必须单调不减，否则 MotionEvent 序列会被系统拒收
        if ((1 until n).any { times[it] < times[it - 1] }) return false
        val base = SystemClock.uptimeMillis()
        fun eventAt(i: Int, action: Int): MotionEvent {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = xs[i].toFloat(); y = ys[i].toFloat(); pressure = 1f; size = 1f }
            return MotionEvent.obtain(base, base + times[i], action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        }
        fun send(i: Int, action: Int): Boolean {
            val wait = base + times[i] - SystemClock.uptimeMillis()
            if (wait > 0) SystemClock.sleep(wait)
            val e = eventAt(i, action)
            return try { inject(e, displayId) } finally { e.recycle() }
        }
        if (!send(0, MotionEvent.ACTION_DOWN)) return false
        for (i in 1 until n) send(i, MotionEvent.ACTION_MOVE)
        // 最后一定补发抬起，绝不让「手指」一直按着（首次失败再补一次）
        return send(n - 1, MotionEvent.ACTION_UP) || send(n - 1, MotionEvent.ACTION_UP)
    }

    override fun topTaskId(displayId: Int): Int = try {
        tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } ?: -1
    } catch (t: Throwable) { -1 }

    override fun topActivity(displayId: Int): String? = try {
        if (!ownDisplay(displayId)) null
        else tasksOn(displayId).firstOrNull()?.let {
            (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.className
        }
    } catch (t: Throwable) { null }

    /** 替自成显示组的屏（Android 13+）报一次用户活动，防止虚拟屏自己息屏。 */
    override fun pokeUserActivity(displayId: Int): Boolean {
        if (!ownDisplay(displayId) || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "power") as IBinder
            val pm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
            val m = pm.javaClass.methods.firstOrNull {
                it.name == "userActivity" && it.parameterTypes.size == 4 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return false
            m.invoke(pm, displayId, SystemClock.uptimeMillis(), USER_ACTIVITY_TOUCH, 0)
            true
        } catch (t: Throwable) { false }
    }

    // ─────────────── 内部辅助 ───────────────

    private class MainTask(val taskId: Int, val visible: Boolean)

    private fun mainScreenTask(packageName: String): MainTask? {
        return try {
            val hit = allTasks().firstOrNull {
                displayOfTask0(it) == MAIN_DISPLAY && packagesOf(it).contains(packageName)
            } ?: return null
            MainTask(TASK_INFO.getField("taskId").getInt(hit), isTaskVisible(hit))
        } catch (t: Throwable) { null }
    }

    private fun taskIdOn(displayId: Int, packageName: String): Int? = try {
        tasksOn(displayId).firstOrNull { packagesOf(it).contains(packageName) }
            ?.let { TASK_INFO.getField("taskId").getInt(it) }
    } catch (t: Throwable) { null }

    private fun bringToFront(taskId: Int): Boolean {
        if (taskId < 0) return false
        return try {
            val m = taskManager.javaClass.methods.firstOrNull { it.name == "moveTaskToFront" && it.parameterTypes.size == 3 }
            if (m != null) {
                // 🔴 顺序必须 (taskId, 0, null)：原来是 (0, taskId, null)，把 0 当 taskId
                // 注入 → 永远切不到前台，「本屏带回前台」这一级形同虚设。
                m.invoke(taskManager, taskId, 0, null); true
            } else {
                // 没有反射入口就如实返回 false，让接管阶梯继续往下走 —— 不要假装成功
                false
            }
        } catch (t: Throwable) { false }
    }

    private fun moveTask(taskId: Int, displayId: Int): Boolean {
        if (displayId != MAIN_DISPLAY && !ownDisplay(displayId)) return false
        return try {
            taskManager.javaClass.getMethod("moveRootTaskToDisplay",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(taskManager, taskId, displayId)
            true
        } catch (t: Throwable) {
            // 兜底：am display move-stack 走同一条 IActivityTaskManager 通道，再核实结果
            runCatching { exec("am display move-stack $taskId --display $displayId") }
            runCatching { Thread.sleep(300); displayOfTask(taskId) == displayId }.getOrDefault(false)
        }
    }

    override fun moveTaskTo(taskId: Int, displayId: Int): Boolean = moveTask(taskId, displayId)

    override fun restartApp(displayId: Int, packageName: String): Int {
        if (packageName.isBlank() || !ownDisplay(displayId)) return START_ERROR
        // 用户正看着主屏那份时**不做 force-stop**（那会把他眼前的 App 干掉），
        // 交给 startApp 的接管阶梯去另起独立实例或挪过来。
        val r = if (inUseOnMainScreen(packageName)) {
            startApp(displayId, packageName)
        } else {
            runCatching { exec("am force-stop $packageName") }
            startApp(displayId, packageName)
        }
        return r
    }

    override fun displayOfTask(taskId: Int): Int = try {
        allTasks().firstOrNull { TASK_INFO.getField("taskId").getInt(it) == taskId }
            ?.let { TASK_INFO.getField("displayId").getInt(it) } ?: -1
    } catch (t: Throwable) { -1 }

    override fun packageOfTask(taskId: Int): String? = try {
        allTasks().firstOrNull { TASK_INFO.getField("taskId").getInt(it) == taskId }
            ?.let { packagesOf(it).firstOrNull() }
    } catch (t: Throwable) { null }

    override fun userOfTask(taskId: Int): Int = try {
        allTasks().firstOrNull { TASK_INFO.getField("taskId").getInt(it) == taskId }
            ?.let { TASK_INFO.getField("userId").getInt(it) } ?: -1
    } catch (t: Throwable) { -1 }

    override fun displayOfPackage(packageName: String): Int = try {
        val own = synchronized(displays) { displays.keys.toSet() }
        allTasks().firstOrNull {
            displayOfTask0(it) in own && packagesOf(it).contains(packageName)
        }?.let { displayOfTask0(it) } ?: -1
    } catch (t: Throwable) { -1 }

    // ── 应用分身 / 工作资料（对齐 seltran：默认用户查不到入口 ≠ 没装）──

    /**
     * 本机「用户空间」清单，排除自己。先 `pm list users` 拿全量（shell 看得到所有用户，
     * 国产 ROM 应用分身常不在 userProfiles 里），再 userProfiles 补齐。
     */
    override fun appCopyUsers(): Bundle? = try {
        val ids = sortedSetOf<Int>()
        runCatching {
            Regex("""UserInfo\{(\d+):""").findAll(exec("pm list users"))
                .forEach { ids += it.groupValues[1].toInt() }
        }
        runCatching {
            val um = privilegedContext.getSystemService(Context.USER_SERVICE) as android.os.UserManager
            um.userProfiles.forEach { uh ->
                runCatching { uh.javaClass.getMethod("getIdentifier").invoke(uh) as Int }
                    .getOrNull()?.let { ids += it }
            }
        }
        val self = android.os.Process.myUid() / 100000
        val users = ids.filter { it != self }.sorted()
        Bundle().apply {
            putIntArray(KEY_COPY_USERS, users.toIntArray())
            putString("summary", "用户空间：" + users.joinToString(","))
        }
    } catch (t: Throwable) { null }

    /** 按 userId 解析 launch intent：分身里的包在主用户 PackageManager 可能查不到。 */
    private fun launchIntentAsUser(packageName: String, userId: Int): Intent? {
        if (userId < 0) return launchIntent(packageName)
        // ① SystemApi getLaunchIntentForPackageAsUser
        runCatching {
            val m = android.content.pm.PackageManager::class.java.methods.firstOrNull {
                it.name == "getLaunchIntentForPackageAsUser" && it.parameterTypes.size == 2
            }
            (m?.invoke(privilegedContext.packageManager, packageName, 0) as? Intent)?.let { return it }
        }
        // ② cmd package resolve-activity --user N
        runCatching {
            val out = exec("cmd package resolve-activity --user $userId" +
                " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $packageName")
            val raw = Regex("""name=([A-Za-z][\w.]*)/([\w.$]+)""").find(out)?.let {
                it.groupValues[1] to it.groupValues[2]
            } ?: Regex("""([A-Za-z][\w.]*)/(\.?[\w.$]+)""").find(out)?.let {
                it.groupValues[1] to it.groupValues[2]
            }
            if (raw != null) {
                val pkg = raw.first
                val cls = if (raw.second.startsWith(".")) pkg + raw.second else raw.second
                return Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(pkg)
                    component = ComponentName(pkg, cls)
                }
            }
        }
        return launchIntent(packageName)
    }

    override fun startAppInUser(displayId: Int, packageName: String, userId: Int, cold: Boolean): Int {
        if (!ownDisplay(displayId)) return START_ERROR
        val allowed = appCopyUsers()?.getIntArray(KEY_COPY_USERS)?.toSet() ?: emptySet()
        if (userId !in allowed) return START_USER_NOT_ALLOWED
        if (cold) runCatching { exec("am force-stop --user $userId $packageName") }
        val intent = launchIntentAsUser(packageName, userId) ?: return START_NOT_FOUND
        return if (startIntentOnDisplay(intent, displayId, userId)) START_OK else START_ERROR
    }

    override fun listPackages(userId: Int): String? = runCatching {
        exec(if (userId >= 0) "pm list packages --user $userId" else "pm list packages")
    }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun wakeDevice(): Boolean {
        val out = runCatching { exec("input keyevent KEYCODE_WAKEUP") }.getOrDefault("")
        return !out.contains("Error")
    }

    // ── 主屏监视（对齐 seltran MainScreenWatch：AI 启动的 App 被系统二次 launch 到主屏时识别）──

    /** 监视起点的主屏任务号快照；watch 后新出现的 taskId 即「到达」。 */
    private var mainWatchSnapshot: Set<Int> = emptySet()
    private var mainWatchAt: Long = 0

    override fun watchMainScreen(windowMs: Int): Int = try {
        mainWatchSnapshot = allTasks()
            .filter { displayOfTask0(it) == MAIN_DISPLAY }
            .mapNotNull { runCatching { TASK_INFO.getField("taskId").getInt(it) }.getOrNull() }
            .toSet()
        mainWatchAt = SystemClock.uptimeMillis()
        mainWatchAt.toInt()
    } catch (t: Throwable) { -1 }

    /**
     * 返回 since 以来「新到达主屏」的任务（平行数组 Bundle）。
     * 判定：taskId 不在 watch 时刻的快照里、且 displayId==0。
     */
    override fun mainArrivals(sinceUptimeMs: Long): Bundle? {
        return try {
        if (mainWatchAt == 0L || sinceUptimeMs < mainWatchAt) return null
        val tasks = mutableListOf<Int>(); val pkgs = mutableListOf<String?>()
        val users = mutableListOf<Int>(); val ats = mutableListOf<Long>()
        val froms = mutableListOf<Int>(); val acts = mutableListOf<String?>()
        val now = SystemClock.uptimeMillis()
        allTasks().forEach { t ->
            val id = runCatching { TASK_INFO.getField("taskId").getInt(t) }.getOrNull() ?: return@forEach
            if (displayOfTask0(t) != MAIN_DISPLAY || id in mainWatchSnapshot) return@forEach
            val top = runCatching { TASK_INFO.getField("topActivity").get(t) as? ComponentName }.getOrNull()
            val base = runCatching { TASK_INFO.getField("baseActivity").get(t) as? ComponentName }.getOrNull()
            tasks += id
            pkgs += top?.packageName ?: base?.packageName
            users += runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(-1)
            ats += now
            froms += -1
            acts += top?.className
        }
        Bundle().apply {
            putIntArray(KEY_TASK, tasks.toIntArray())
            putStringArray(KEY_PACKAGE, pkgs.toTypedArray())
            putIntArray(KEY_USER, users.toIntArray())
            putLongArray(KEY_AT, ats.toLongArray())
            putIntArray(KEY_FROM, froms.toIntArray())
            putStringArray(KEY_ACTIVITY, acts.toTypedArray())
            putIntArray(KEY_NOW, IntArray(tasks.size) { now.toInt() })
        }
        } catch (t: Throwable) { null }
    }

    private fun launchIntent(packageName: String): Intent? = try {
        val pm = privilegedContext.packageManager
        pm.getLaunchIntentForPackage(packageName)
    } catch (t: Throwable) { null }

    private fun startIntentOnDisplay(intent: Intent, displayId: Int, userId: Int): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        return try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(taskManager, null, SeltranShellContext.SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, options, userId) as Int
            if (result >= 0) true else fallbackAmStart(intent, displayId, userId)
        } catch (t: Throwable) { fallbackAmStart(intent, displayId, userId) }
    }

    private fun fallbackAmStart(intent: Intent, displayId: Int, userId: Int): Boolean {
        // 🔴 优先用 -n 组件；拿不到组件才退化为 MAIN/LAUNCHER + 包名（否则 am 会当 VIEW 解析而报错）
        val flags = buildString {
            append("--display ").append(displayId)
            if (userId != USER_CURRENT && userId >= 0) append(" --user ").append(userId)
            val comp = intent.component
            if (comp != null) {
                append(" -n ").append(comp.flattenToShortString())
            } else {
                append(" -a ").append(intent.action ?: Intent.ACTION_MAIN)
                append(" -c ").append(intent.categories?.firstOrNull() ?: Intent.CATEGORY_LAUNCHER)
                intent.`package`?.let { append(" -p ").append(it) }
                intent.dataString?.let { append(" -d ").append(it) }
            }
            if (intent.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0) append(" -f 0x08000000")
        }
        val out = runCatching { exec("am start $flags") }.getOrDefault("")
        return !out.contains("Error") && !out.contains("Exception")
    }

    private fun displayOfTask0(task: Any): Int = TASK_INFO.getField("displayId").getInt(task)

    private fun packagesOf(task: Any): List<String> = listOf("topActivity", "baseActivity")
        .mapNotNull { runCatching { TASK_INFO.getField(it).get(task) as? ComponentName }.getOrNull()?.packageName }

    /** IActivityTaskManager.getTasks：shell 持有 REAL_GET_TASKS 能看到所有任务。 */
    private fun tasksOn(displayId: Int): List<Any> {
        val methods = taskManager.javaClass.methods.filter { it.name == "getTasks" }
        val withDisplay = methods.firstOrNull { it.parameterTypes.size == 4 }
        val tasks = if (withDisplay != null) withDisplay.invoke(taskManager, MAX_TASKS, false, false, displayId)
        else methods.first { it.parameterTypes.size == 3 }.invoke(taskManager, MAX_TASKS, false, false) as List<*>
        val displayField = TASK_INFO.getField("displayId")
        @Suppress("UNCHECKED_CAST")
        return (tasks as List<Any>).filter { displayField.getInt(it) == displayId }
    }

    private fun allTasks(): List<Any> {
        val methods = taskManager.javaClass.methods.filter { it.name == "getTasks" }
        val withDisplay = methods.firstOrNull { it.parameterTypes.size == 4 }
        @Suppress("UNCHECKED_CAST")
        return if (withDisplay != null)
            withDisplay.invoke(taskManager, MAX_TASKS, false, false, Display.INVALID_DISPLAY) as List<Any>
        else methods.first { it.parameterTypes.size == 3 }.invoke(taskManager, MAX_TASKS, false, false) as List<Any>
    }

    private fun displayFlags(): Int {
        var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            flags = flags or FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED
        }
        return flags
    }

    private fun setImePolicy(displayId: Int) {
        runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, displayId, IME_POLICY)
        }
    }

    private fun inject(event: InputEvent, displayId: Int): Boolean = try {
        event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
        val manager = runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
        }.getOrNull() ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!!
        manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
            .invoke(manager, event, INJECT_MODE_ASYNC) as Boolean
    } catch (t: Throwable) { false }
}
