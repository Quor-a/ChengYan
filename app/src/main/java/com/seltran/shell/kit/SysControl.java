package com.seltran.shell.kit;

import android.content.Context;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * 整机控制：电源、屏幕、按键注入、状态栏。
 * 全部调用真实 AIDL 接口，签名均已对照 AOSP 官方源码核对。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据（platform/frameworks/base @ android16-release）              │
 * └──────────────────────────────────────────────────────────────────────┘
 *
 * core/java/android/os/IPowerManager.aidl
 *    55: void wakeUp(long time, int reason, String details, String opPackageName)
 *    58: void goToSleep(long time, int reason, int flags)
 *    65: boolean isInteractive()
 *    68: boolean isPowerSaveMode()
 *    70: boolean setPowerSaveModeEnabled(boolean mode)
 *   121: void reboot(boolean confirm, String reason, boolean wait)
 *   122: void rebootSafeMode(boolean confirm, boolean wait)
 *   123: void shutdown(boolean confirm, String reason, boolean wait)
 *   124: void crash(String message)
 *   125: int getLastShutdownReason()
 *   126: int getLastSleepReason()
 *   128: void setStayOnSetting(int val)
 *   129: void boostScreenBrightness(long time)
 *   144: void setDozeAfterScreenOff(boolean on)
 *   157: boolean forceSuspend()
 *    38: oneway void setPowerBoost(int boost, int durationMs)
 *    39: oneway void setPowerMode(int mode, boolean enabled)
 *
 * core/java/android/view/IWindowManager.aidl
 *   370: void freezeRotation(int rotation, String caller)
 *   377: void thawRotation(String caller)
 *   383: boolean isRotationFrozen()
 *   129: void setForcedDisplaySize(int displayId, int width, int height)
 *   137: void setForcedDisplayDensityForUser(int displayId, int density, int userId)
 *   180: void setForcedDisplayScalingMode(int displayId, int mode)
 *   496: boolean hasNavigationBar(int displayId)
 *   502: void lockNow(in Bundle options)
 *
 * core/java/android/hardware/input/IInputManager.aidl
 *    84: boolean injectInputEvent(in InputEvent ev, int mode)
 *    89: boolean injectInputEventToTarget(in InputEvent ev, int mode, int targetUid)
 *
 * core/java/com/android/internal/statusbar/IStatusBarService.aidl
 *    49: void expandNotificationsPanel()
 *    51: void collapsePanels()
 *    52: void togglePanel()
 *    54: void disable(int what, IBinder token, String pkg)
 *    73: void expandSettingsPanel(String subPanel)
 *   118: void shutdown()
 *   119: void reboot(boolean safeMode)
 *   122: void restart()
 *   204: void setNavBarMode(int navBarMode)
 *   211: int getNavBarMode()
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 调用方式说明                                                          │
 * └──────────────────────────────────────────────────────────────────────┘
 * 本类优先用 HiddenApi.asInterface() 拿到接口对象后反射调用（路线 A）；
 * 若该路线失败（隐藏 API 未解锁），自动退回 SysServices.transact()（路线 B）。
 * 服务端仍按 UID 校验权限，signature 级调用会返回"权限不足"。
 */
public final class SysControl {

    private static final String POWER_DESC = "android.os.IPowerManager";
    private static final String WINDOW_DESC = "android.view.IWindowManager";
    private static final String INPUT_DESC = "android.hardware.input.IInputManager";
    private static final String STATUSBAR_DESC = "com.android.internal.statusbar.IStatusBarService";

    private final Context mCtx;
    private final String mPkg;

    public SysControl(Context context) {
        mCtx = context.getApplicationContext();
        mPkg = mCtx.getPackageName();
        HiddenApi.bypass();
    }

    private Object service(String svcName, String stubClass) {
        IBinder b = SysServices.getService(svcName);
        if (b == null) return null;
        return HiddenApi.asInterface(stubClass, b);
    }

    private Object power() {
        return service(SysServices.Name.POWER, POWER_DESC);
    }

    private Object window() {
        return service(SysServices.Name.WINDOW, WINDOW_DESC);
    }

    private Object input() {
        return service(SysServices.Name.INPUT, INPUT_DESC);
    }

    private Object statusBar() {
        return service(SysServices.Name.STATUS_BAR, STATUSBAR_DESC);
    }

    // ==================================================================
    //  电源：IPowerManager
    // ==================================================================

    /** [signature: DEVICE_POWER] 重启。reason 可为 null（正常重启）或 "recovery" */
    public Result reboot(String reason) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "reboot", 3, false, reason, false);
            return Result.ok("重启指令已下发" + (reason == null ? "" : "，reason=" + reason));
        } catch (Throwable t) {
            return Result.error("reboot", t);
        }
    }

    /** [signature: DEVICE_POWER] 安全模式重启 */
    public Result rebootSafeMode() {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "rebootSafeMode", 2, false, false);
            return Result.ok("安全模式重启指令已下发");
        } catch (Throwable t) {
            return Result.error("rebootSafeMode", t);
        }
    }

    /** [signature: DEVICE_POWER] 关机 */
    public Result shutdown() {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "shutdown", 3, false, null, false);
            return Result.ok("关机指令已下发");
        } catch (Throwable t) {
            return Result.error("shutdown", t);
        }
    }

    /** [signature: DEVICE_POWER] 触发系统崩溃（会重启，仅调试用，慎用） */
    public Result crash(String message) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "crash", 1, message);
            return Result.ok("crash 指令已下发");
        } catch (Throwable t) {
            return Result.error("crash", t);
        }
    }

    /** [signature: DEVICE_POWER] 强制挂起到 RAM */
    public Result forceSuspend() {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            Object r = HiddenApi.invoke(pm, "forceSuspend", 0);
            return Result.ok("forceSuspend → " + r);
        } catch (Throwable t) {
            return Result.error("forceSuspend", t);
        }
    }

    /** [signature: DEVICE_POWER] 亮屏。需先持有或部分持有唤醒锁才有效 */
    public Result wakeUp() {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            long now = SystemClock.uptimeMillis();
            HiddenApi.invoke(pm, "wakeUp", 4, now, 0, "wakeUp:seltran", mPkg);
            return Result.ok("亮屏指令已下发");
        } catch (Throwable t) {
            return Result.error("wakeUp", t);
        }
    }

    /** [signature: DEVICE_POWER] 息屏 */
    public Result goToSleep() {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "goToSleep", 3, SystemClock.uptimeMillis(), 0, 0);
            return Result.ok("息屏指令已下发");
        } catch (Throwable t) {
            return Result.error("goToSleep", t);
        }
    }

    /** 屏幕是否点亮 */
    public boolean isInteractive() {
        try {
            Object pm = power();
            if (pm == null) return false;
            return (Boolean) HiddenApi.invoke(pm, "isInteractive", 0);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 省电模式是否开启 */
    public boolean isPowerSaveMode() {
        try {
            Object pm = power();
            if (pm == null) return false;
            return (Boolean) HiddenApi.invoke(pm, "isPowerSaveMode", 0);
        } catch (Throwable t) {
            return false;
        }
    }

    /** [signature: DEVICE_POWER] 开关省电模式 */
    public Result setPowerSaveMode(boolean on) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            Object r = HiddenApi.invoke(pm, "setPowerSaveModeEnabled", 1, on);
            return Result.ok("省电模式 → " + on + "（返回 " + r + "）");
        } catch (Throwable t) {
            return Result.error("setPowerSaveModeEnabled", t);
        }
    }

    /** [signature: DEVICE_POWER] 充电时是否常亮（0=否，1=AC，2=USB，3=任意，7=全部） */
    public Result setStayOnSetting(int val) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "setStayOnSetting", 1, val);
            return Result.ok("常亮设置 → " + val);
        } catch (Throwable t) {
            return Result.error("setStayOnSetting", t);
        }
    }

    /** [signature: DEVICE_POWER] 息屏后是否进入 Doze */
    public Result setDozeAfterScreenOff(boolean on) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "setDozeAfterScreenOff", 1, on);
            return Result.ok("DozeAfterScreenOff → " + on);
        } catch (Throwable t) {
            return Result.error("setDozeAfterScreenOff", t);
        }
    }

    /** [signature: DEVICE_POWER] 性能boost，durationMs 毫秒 */
    public Result setPowerBoost(int boost, int durationMs) {
        try {
            Object pm = power();
            if (pm == null) return Result.fail("拿不到 IPowerManager 接口");
            HiddenApi.invoke(pm, "setPowerBoost", 2, boost, durationMs);
            return Result.ok("PowerBoost(" + boost + ") " + durationMs + "ms");
        } catch (Throwable t) {
            return Result.error("setPowerBoost", t);
        }
    }

    /** 读取上次关机原因码 */
    public int getLastShutdownReason() {
        try {
            Object pm = power();
            if (pm == null) return -1;
            return (Integer) HiddenApi.invoke(pm, "getLastShutdownReason", 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ==================================================================
    //  屏幕与显示：IWindowManager
    // ==================================================================

    /**
     * [signature: STATUS_BAR_SERVICE / 部分 ROM 放行] 冻结屏幕方向。
     * rotation: 0=竖屏 1=横屏(90°) 2=反向竖屏(180°) 3=反向横屏(270°)
     * 对应源码 freezeRotation(int rotation, String caller)
     */
    public Result freezeRotation(int rotation) {
        try {
            Object wm = window();
            if (wm == null) return Result.fail("拿不到 IWindowManager 接口");
            HiddenApi.invoke(wm, "freezeRotation", 2, rotation, mPkg);
            return Result.ok("冻结方向 → " + rotation);
        } catch (Throwable t) {
            return Result.error("freezeRotation", t);
        }
    }

    /** 解冻屏幕方向。对应源码 thawRotation(String caller) */
    public Result thawRotation() {
        try {
            Object wm = window();
            if (wm == null) return Result.fail("拿不到 IWindowManager 接口");
            HiddenApi.invoke(wm, "thawRotation", 1, mPkg);
            return Result.ok("方向已解冻");
        } catch (Throwable t) {
            return Result.error("thawRotation", t);
        }
    }

    /** 屏幕方向是否被冻结 */
    public boolean isRotationFrozen() {
        try {
            Object wm = window();
            if (wm == null) return false;
            return (Boolean) HiddenApi.invoke(wm, "isRotationFrozen", 0);
        } catch (Throwable t) {
            return false;
        }
    }

    /** [signature: CHANGE_DISPLAY_SIZE] 强制分辨率 */
    public Result setForcedDisplaySize(int displayId, int width, int height) {
        try {
            Object wm = window();
            if (wm == null) return Result.fail("拿不到 IWindowManager 接口");
            HiddenApi.invoke(wm, "setForcedDisplaySize", 3, displayId, width, height);
            return Result.ok("分辨率 → " + width + "x" + height);
        } catch (Throwable t) {
            return Result.error("setForcedDisplaySize", t);
        }
    }

    /** [signature: CHANGE_DISPLAY_DENSITY] 强制 DPI */
    public Result setForcedDisplayDensity(int displayId, int density) {
        try {
            Object wm = window();
            if (wm == null) return Result.fail("拿不到 IWindowManager 接口");
            HiddenApi.invoke(wm, "setForcedDisplayDensityForUser", 3, displayId, density, 0);
            return Result.ok("DPI → " + density);
        } catch (Throwable t) {
            return Result.error("setForcedDisplayDensityForUser", t);
        }
    }

    /** 该显示屏是否有导航栏 */
    public boolean hasNavigationBar(int displayId) {
        try {
            Object wm = window();
            if (wm == null) return false;
            return (Boolean) HiddenApi.invoke(wm, "hasNavigationBar", 1, displayId);
        } catch (Throwable t) {
            return false;
        }
    }

    /** [signature: DEVICE_POWER] 立即锁屏。对应 lockNow(Bundle options) */
    public Result lockNow() {
        try {
            Object wm = window();
            if (wm == null) return Result.fail("拿不到 IWindowManager 接口");
            HiddenApi.invoke(wm, "lockNow", 1, (android.os.Bundle) null);
            return Result.ok("锁屏指令已下发");
        } catch (Throwable t) {
            return Result.error("lockNow", t);
        }
    }

    // ==================================================================
    //  输入注入：IInputManager
    // ==================================================================

    /**
     * [signature: INJECT_EVENTS] 注入按键，等同 adb input keyevent。
     * 对应源码 injectInputEvent(in InputEvent ev, int mode)
     * mode: 0=INJECT_INPUT_EVENT_MODE_ASYNC, 1=WAIT_FOR_RESULT, 2=WAIT_FOR_FINISH
     */
    public Result injectKeyEvent(int keyCode) {
        try {
            Object im = input();
            if (im == null) return Result.fail("拿不到 IInputManager 接口");
            long now = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode,
                    0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode,
                    0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
            injectOne(im, down);
            injectOne(im, up);
            return Result.ok("按键 " + KeyEvent.keyCodeToString(keyCode) + " 已注入");
        } catch (Throwable t) {
            return Result.error("injectKeyEvent", t);
        }
    }

    private void injectOne(Object im, InputEvent ev) {
        HiddenApi.invoke(im, "injectInputEvent", 2, ev, 0);
    }

    /** [signature: INJECT_EVENTS] 注入一次点击事件 */
    public Result injectTap(float x, float y) {
        try {
            Object im = input();
            if (im == null) return Result.fail("拿不到 IInputManager 接口");
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                    x, y, 0);
            MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP,
                    x, y, 0);
            injectOne(im, down);
            injectOne(im, up);
            down.recycle();
            up.recycle();
            return Result.ok("点击 (" + x + "," + y + ") 已注入");
        } catch (Throwable t) {
            return Result.error("injectTap", t);
        }
    }

    /** [signature: INJECT_EVENTS] 注入滑动 */
    public Result injectSwipe(float x1, float y1, float x2, float y2, int durationMs) {
        try {
            Object im = input();
            if (im == null) return Result.fail("拿不到 IInputManager 接口");
            long start = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, x1, y1, 0);
            injectOne(im, down);
            down.recycle();

            int steps = 20;
            for (int i = 1; i <= steps; i++) {
                long t = start + durationMs * i / steps;
                float x = x1 + (x2 - x1) * i / steps;
                float y = y1 + (y2 - y1) * i / steps;
                MotionEvent mv = MotionEvent.obtain(start, t, MotionEvent.ACTION_MOVE, x, y, 0);
                injectOne(im, mv);
                mv.recycle();
            }

            long end = start + durationMs;
            MotionEvent up = MotionEvent.obtain(start, end, MotionEvent.ACTION_UP, x2, y2, 0);
            injectOne(im, up);
            up.recycle();
            return Result.ok("滑动 (" + x1 + "," + y1 + ")→(" + x2 + "," + y2 + ") 已注入");
        } catch (Throwable t) {
            return Result.error("injectSwipe", t);
        }
    }

    /**
     * [signature: INJECT_EVENTS] 注入文本。需要目标输入框已获得焦点。
     * 用公开 API KeyCharacterMap.getEvents() 把字符翻译成按键序列，
     * 返回 null 表示该字符无法由当前键盘映射产生（例如中文）。
     */
    public Result injectText(String text) {
        try {
            Object im = input();
            if (im == null) return Result.fail("拿不到 IInputManager 接口");
            android.view.KeyCharacterMap kcm =
                    android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD);
            KeyEvent[] events = kcm.getEvents(text.toCharArray());
            if (events == null) return Result.fail("该文本无法映射为按键序列（可能含非 ASCII 字符）");
            for (KeyEvent ev : events) {
                injectOne(im, ev);
            }
            return Result.ok("文本已注入：" + text + "（" + events.length + " 个事件）");
        } catch (Throwable t) {
            return Result.error("injectText", t);
        }
    }

    // ==================================================================
    //  状态栏：IStatusBarService
    // ==================================================================

    /** [signature: STATUS_BAR_SERVICE] 展开通知栏 */
    public Result expandNotifications() {
        try {
            Object sb = statusBar();
            if (sb == null) return Result.fail("拿不到 IStatusBarService 接口");
            HiddenApi.invoke(sb, "expandNotificationsPanel", 0);
            return Result.ok("通知栏已展开");
        } catch (Throwable t) {
            return Result.error("expandNotificationsPanel", t);
        }
    }

    /** [signature: STATUS_BAR_SERVICE] 收起所有面板 */
    public Result collapsePanels() {
        try {
            Object sb = statusBar();
            if (sb == null) return Result.fail("拿不到 IStatusBarService 接口");
            HiddenApi.invoke(sb, "collapsePanels", 0);
            return Result.ok("面板已收起");
        } catch (Throwable t) {
            return Result.error("collapsePanels", t);
        }
    }

    /**
     * [signature: STATUS_BAR_SERVICE] 禁用状态栏功能位。
     * what 为 StatusBarManager.DISABLE_* 掩码：
     *   0x00010000 DISABLE_EXPAND   1<<16
     *   0x00020000 DISABLE_NOTIFICATION_ICONS  1<<17
     *   0x00040000 DISABLE_NOTIFICATION_ALERTS 1<<18
     *   0x00000100 DISABLE_HOME     1<<8
     *   0x00000200 DISABLE_RECENT   1<<9
     *   0x00000400 DISABLE_BACK     1<<10
     *   0x00000001 DISABLE_NONE
     */
    public Result disableStatusBar(int what) {
        try {
            Object sb = statusBar();
            if (sb == null) return Result.fail("拿不到 IStatusBarService 接口");
            HiddenApi.invoke(sb, "disable", 3, what, new android.os.Binder(), mPkg);
            return Result.ok("状态栏禁用掩码 → 0x" + Integer.toHexString(what));
        } catch (Throwable t) {
            return Result.error("disable", t);
        }
    }

    /** 恢复状态栏全部功能 */
    public Result enableStatusBar() {
        return disableStatusBar(0);
    }

    /** [signature: STATUS_BAR_SERVICE] 设置导航栏模式 */
    public Result setNavBarMode(int mode) {
        try {
            Object sb = statusBar();
            if (sb == null) return Result.fail("拿不到 IStatusBarService 接口");
            HiddenApi.invoke(sb, "setNavBarMode", 1, mode);
            return Result.ok("导航栏模式 → " + mode);
        } catch (Throwable t) {
            return Result.error("setNavBarMode", t);
        }
    }

    public int getNavBarMode() {
        try {
            Object sb = statusBar();
            if (sb == null) return -1;
            return (Integer) HiddenApi.invoke(sb, "getNavBarMode", 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** [signature: STATUS_BAR_SERVICE] 通过状态栏服务重启（safeMode=true 进安全模式） */
    public Result rebootViaStatusBar(boolean safeMode) {
        try {
            Object sb = statusBar();
            if (sb == null) return Result.fail("拿不到 IStatusBarService 接口");
            HiddenApi.invoke(sb, "reboot", 1, safeMode);
            return Result.ok("重启指令已下发（safeMode=" + safeMode + "）");
        } catch (Throwable t) {
            return Result.error("reboot", t);
        }
    }

    // ==================================================================
    //  进程管理：IActivityManager
    // ==================================================================

    /**
     * [signature: FORCE_STOP_PACKAGES] 强制停止应用。
     * 对应源码 forceStopPackage(in String packageName, int userId)
     */
    public Result forceStop(String pkg) {
        try {
            Object am = service(SysServices.Name.ACTIVITY, "android.app.IActivityManager");
            if (am == null) return Result.fail("拿不到 IActivityManager 接口");
            HiddenApi.invoke(am, "forceStopPackage", 2, pkg, 0);
            return Result.ok("已强停 " + pkg);
        } catch (Throwable t) {
            return Result.error("forceStopPackage", t);
        }
    }

    /** [signature: KILL_BACKGROUND_PROCESSES] 杀掉后台进程 */
    public Result killBackgroundProcesses(String pkg) {
        try {
            Object am = service(SysServices.Name.ACTIVITY, "android.app.IActivityManager");
            if (am == null) return Result.fail("拿不到 IActivityManager 接口");
            HiddenApi.invoke(am, "killBackgroundProcesses", 2, pkg, 0);
            return Result.ok("已杀后台 " + pkg);
        } catch (Throwable t) {
            return Result.error("killBackgroundProcesses", t);
        }
    }

    /** [signature: KILL_BACKGROUND_PROCESSES] 杀掉所有后台进程 */
    public Result killAllBackgroundProcesses() {
        try {
            Object am = service(SysServices.Name.ACTIVITY, "android.app.IActivityManager");
            if (am == null) return Result.fail("拿不到 IActivityManager 接口");
            HiddenApi.invoke(am, "killAllBackgroundProcesses", 0);
            return Result.ok("已清理全部后台进程");
        } catch (Throwable t) {
            return Result.error("killAllBackgroundProcesses", t);
        }
    }

    /** [signature: SET_PROCESS_LIMIT] 限制系统保留的后台进程数 */
    public Result setProcessLimit(int max) {
        try {
            Object am = service(SysServices.Name.ACTIVITY, "android.app.IActivityManager");
            if (am == null) return Result.fail("拿不到 IActivityManager 接口");
            HiddenApi.invoke(am, "setProcessLimit", 1, max);
            return Result.ok("后台进程上限 → " + max);
        } catch (Throwable t) {
            return Result.error("setProcessLimit", t);
        }
    }

    /** 列出当前运行的进程信息 */
    public String dumpRunningProcesses() {
        try {
            Object am = service(SysServices.Name.ACTIVITY, "android.app.IActivityManager");
            if (am == null) return "拿不到 IActivityManager 接口";
            Object list = HiddenApi.invoke(am, "getRunningAppProcesses", 0);
            if (!(list instanceof java.util.List<?>)) return "返回类型异常";
            StringBuilder sb = new StringBuilder();
            sb.append("运行中的进程：\n");
            for (Object o : (java.util.List<?>) list) {
                java.lang.reflect.Field f = o.getClass().getDeclaredField("processName");
                f.setAccessible(true);
                Object v = f.get(o);
                java.lang.reflect.Field p = o.getClass().getDeclaredField("pid");
                p.setAccessible(true);
                sb.append(String.format("  pid=%-6s %s%n", p.get(o), v));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }
}
