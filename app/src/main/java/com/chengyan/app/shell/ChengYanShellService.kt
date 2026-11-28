/*
 * 后台虚拟屏特权服务 —— 机制忠实移植自 zorv AI QuroShellService（其源自 Mika，Apache-2.0）。
 * 在 Shizuku 特权进程（shell uid）内运行；只作用于本服务自建的虚拟屏，绝不碰主屏。
 */
package com.chengyan.app.shell

import com.chengyan.app.IChengyanShellService

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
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

class ChengYanShellService : IChengyanShellService.Stub() {

    companion object {
        private const val TAG = "ChengYanShellSvc"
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

    override fun exec(command: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val err = p.errorStream.bufferedReader(Charsets.UTF_8).readText()
        p.waitFor()
        (if (out.isNotBlank()) out else err).ifBlank { "(无输出)" }.trim()
    } catch (t: Throwable) { "ERR ${t.message}" }

    override fun execTimed(command: String, timeoutMs: Long): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val th = HandlerThread("cy-exec").apply { start() }
        val done = java.util.concurrent.CountDownLatch(1)
        Handler(th.looper).postDelayed({ runCatching { p.destroy() }; done.countDown() }, timeoutMs)
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val err = p.errorStream.bufferedReader(Charsets.UTF_8).readText()
        val timedOut = !done.await(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        th.quitSafely()
        p.waitFor()
        ((if (out.isNotBlank()) out else err) + if (timedOut) "exit=timeout" else "").ifBlank { "(无输出)" }.trim()
    } catch (t: Throwable) { "ERR ${t.message}" }

    // ═══════════════ 后台虚拟屏 ═══════════════

    private val privilegedContext: Context by lazy { ChengYanShellContext.create() }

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
        val vd = displayManager.createVirtualDisplay("chengyan-agent", width, height, dpi, surface, displayFlags())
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
        // ① 本屏已有：带到前台
        taskIdOn(displayId, packageName)?.let { tid -> if (bringToFront(tid)) return START_OK_RESUMED }
        // ② 主屏有但不可见（任务留在栈里）：挪过来，用户感觉不到
        mainScreenTask(packageName)?.let { main ->
            if (!main.visible && moveTask(main.taskId, displayId)) {
                taskIdOn(displayId, packageName)?.let { bringToFront(it) }
                return START_OK_MOVED
            }
        }
        // ③ 全新启动（MULTI_TASK 允许与主屏并存）
        val intent = launchIntent(packageName) ?: return START_NOT_FOUND
        return if (startIntentOnDisplay(intent, displayId, USER_CURRENT)) START_OK else START_ERROR
    }

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean {
        if (!ownDisplay(displayId)) return false
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        val up = MotionEvent.obtain(now, now + TAP_MS, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        return try {
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            inject(down, displayId) && inject(up, displayId)
        } finally { down.recycle(); up.recycle() }
    }

    override fun injectKey(displayId: Int, keyCode: Int): Boolean {
        if (!ownDisplay(displayId) || keyCode !in ALLOWED_KEYS) return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        return inject(down, displayId) && inject(up, displayId)
    }

    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean {
        if (!ownDisplay(displayId)) return false
        val n = times.size
        if (n < 2 || n > STROKE_MAX_POINTS || xs.size != n || ys.size != n) return false
        if (times[0] != 0L || times.last() > STROKE_MAX_MS) return false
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
        return send(n - 1, MotionEvent.ACTION_UP)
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

    private fun mainScreenTask(packageName: String): MainTask? = try {
        allTasks().filter { displayOfTask0(it) == MAIN_DISPLAY }.firstOrNull {
            packagesOf(it).contains(packageName)
        }?.let {
            val visible = runCatching { TASK_INFO.getField("visible").getBoolean(it) }.getOrDefault(false)
            MainTask(TASK_INFO.getField("taskId").getInt(it), visible)
        }
    } catch (t: Throwable) { null }

    private fun taskIdOn(displayId: Int, packageName: String): Int? = try {
        tasksOn(displayId).firstOrNull { packagesOf(it).contains(packageName) }
            ?.let { TASK_INFO.getField("taskId").getInt(it) }
    } catch (t: Throwable) { null }

    private fun bringToFront(taskId: Int): Boolean = try {
        val m = taskManager.javaClass.methods.firstOrNull { it.name == "moveTaskToFront" && it.parameterTypes.size == 3 }
        if (m != null) { m.invoke(taskManager, 0, taskId, null); true } else false
    } catch (t: Throwable) { false }

    private fun moveTask(taskId: Int, displayId: Int): Boolean {
        if (displayId != MAIN_DISPLAY && !ownDisplay(displayId)) return false
        return try {
            taskManager.javaClass.getMethod("moveRootTaskToDisplay",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(taskManager, taskId, displayId)
            true
        } catch (t: Throwable) { exec("am display move-stack $taskId --display $displayId").let { !it.contains("Exception") && !it.contains("Error") } }
    }

    private fun launchIntent(packageName: String): Intent? = try {
        val pm = privilegedContext.packageManager
        pm.getLaunchIntentForPackage(packageName)
    } catch (t: Throwable) { null }

    private fun startIntentOnDisplay(intent: Intent, displayId: Int, userId: Int): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        return try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(taskManager, null, ChengYanShellContext.SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, options, userId) as Int
            if (result >= 0) true else fallbackAmStart(intent, displayId, userId)
        } catch (t: Throwable) { fallbackAmStart(intent, displayId, userId) }
    }

    private fun fallbackAmStart(intent: Intent, displayId: Int, userId: Int): Boolean {
        val flags = buildString {
            append("--display ").append(displayId)
            if (userId != USER_CURRENT && userId >= 0) append(" --user ").append(userId)
            val comp = intent.component
            if (comp != null) append(" -n ").append(comp.flattenToShortString())
            else append(" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ").append(intent.`package`)
        }
        return !exec("am start $flags").contains("Error")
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
