package com.seltran.shell.kit.engine;

import android.content.Context;
import android.graphics.Point;
import android.os.Vibrator;
import android.view.KeyEvent;

import com.seltran.shell.kit.Result;

/**
 * 控制类命令组：电源、窗口、输入注入、状态栏、振动。
 * 每个子命令都标注了所需权限档位，被拒时会明确提示原因。
 */
public final class CmdsControl {

    public static void register(Shell sh) {
        sh.register(new CmdPower());
        sh.register(new CmdWm());
        sh.register(new CmdInput());
        sh.register(new CmdStatusbar());
        sh.register(new CmdVibrate());
    }

    // ==================================================================
    //  power — IPowerManager
    // ==================================================================

    static class CmdPower implements Shell.Command {
        public String name() { return "power"; }
        public String desc() { return "电源控制：重启/关机/亮灭屏/省电模式 [signature]"; }
        public String usage() {
            return "power reboot [reason]       重启（reason 可填 recovery）\n"
                 + "power recovery              进 recovery\n"
                 + "power safemode              安全模式重启\n"
                 + "power shutdown              关机\n"
                 + "power wake                  亮屏\n"
                 + "power sleep                 息屏\n"
                 + "power saver <on|off|status> 省电模式\n"
                 + "power stayon <0-7>          充电常亮位掩码(1=AC 2=USB 4=无线 7=全部)\n"
                 + "power doze <on|off>         息屏后是否进 Doze\n"
                 + "power boost <毫秒>           性能 Boost\n"
                 + "power interactive           屏幕是否点亮\n"
                 + "power lastreason            上次关机原因码\n"
                 + "power sb reboot [on|off]     ★ 经状态栏服务重启（另一条路径）\n"
                 + "power crash <文本>           触发系统崩溃（危险）\n"
                 + "\n"
                 + "权限: reboot/shutdown/sleep 需要 DEVICE_POWER(signature)\n"
                 + "      saver 需要 DEVICE_POWER 或用户授权\n"
                 + "      wake 需要 DEVICE_POWER";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysControl c = sh.control();
            switch (sub) {
                case "reboot":
                    return c.reboot(argv.length > 1 ? argv[1] : null).toString();
                case "recovery":
                    return c.reboot("recovery").toString();
                case "safemode":
                    return c.rebootSafeMode().toString();
                case "shutdown":
                    return c.shutdown().toString();
                case "wake":
                    return c.wakeUp().toString();
                case "sleep":
                    return c.goToSleep().toString();
                case "saver": {
                    String v = Shell.need(argv, 1, usage());
                    if (v.equals("status")) return String.valueOf(c.isPowerSaveMode());
                    return c.setPowerSaveMode(Shell.needBool(argv, 1, usage())).toString();
                }
                case "stayon":
                    return c.setStayOnSetting(Shell.needInt(argv, 1, usage())).toString();
                case "doze":
                    return c.setDozeAfterScreenOff(Shell.needBool(argv, 1, usage())).toString();
                case "boost":
                    return c.setPowerBoost(0, Shell.needInt(argv, 1, usage())).toString();
                case "interactive":
                    return String.valueOf(c.isInteractive());
                case "sb": {
                    String v = Shell.need(argv, 1, usage());
                    if (!v.equals("reboot")) {
                        throw new Shell.CmdException("只支持: power sb reboot [on|off]");
                    }
                    boolean safe = argv.length > 2 && Shell.needBool(argv, 2, usage());
                    return c.rebootViaStatusBar(safe).toString();
                }
                case "lastreason":
                    return String.valueOf(c.getLastShutdownReason());
                case "crash":
                    return c.crash(argv.length > 1 ? argv[1] : "shell").toString();
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  wm — IWindowManager
    // ==================================================================

    static class CmdWm implements Shell.Command {
        public String name() { return "wm"; }
        public String desc() { return "窗口与显示：分辨率/DPI/旋转/锁屏"; }
        public String usage() {
            return "wm size <宽x高>        强制分辨率，如 wm size 1080x1920\n"
                 + "wm size reset          恢复默认分辨率\n"
                 + "wm density <dpi>       强制 DPI，如 wm density 420\n"
                 + "wm freeze <0|1|2|3>    冻结方向(0竖 1横 2反向竖 3反向横)\n"
                 + "wm thaw                解冻方向\n"
                 + "wm frozen              方向是否被冻结\n"
                 + "wm lock                立即锁屏\n"
                 + "wm navbar              默认显示屏是否有导航栏\n"
                 + "\n"
                 + "权限: size/density 需要 CHANGE_DISPLAY_SIZE/DENSITY(signature)\n"
                 + "      freeze/thaw 部分 ROM 对普通 App 放行\n"
                 + "      lock 需要 DEVICE_POWER(signature)";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysControl c = sh.control();
            switch (sub) {
                case "size": {
                    String v = Shell.need(argv, 1, usage());
                    if (v.equals("reset")) return c.setForcedDisplaySize(0, 0, 0).toString();
                    int x = v.indexOf('x');
                    if (x < 0) throw new Shell.CmdException("格式应为 宽x高，如 1080x1920");
                    return c.setForcedDisplaySize(0,
                            Integer.parseInt(v.substring(0, x)),
                            Integer.parseInt(v.substring(x + 1))).toString();
                }
                case "density":
                    return c.setForcedDisplayDensity(0,
                            Shell.needInt(argv, 1, usage())).toString();
                case "freeze":
                    return c.freezeRotation(Shell.needInt(argv, 1, usage())).toString();
                case "thaw":
                    return c.thawRotation().toString();
                case "frozen":
                    return String.valueOf(c.isRotationFrozen());
                case "lock":
                    return c.lockNow().toString();
                case "navbar":
                    return String.valueOf(c.hasNavigationBar(0));
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  input — IInputManager
    // ==================================================================

    static class CmdInput implements Shell.Command {
        public String name() { return "input"; }
        public String desc() { return "注入按键/点击/滑动/文本 [signature: INJECT_EVENTS]"; }
        public String usage() {
            return "input key <码|KEYCODE_名>   注入按键，如 input key 4 或 input key KEYCODE_BACK\n"
                 + "input tap <x> <y>          点击坐标\n"
                 + "input swipe <x1> <y1> <x2> <y2> [毫秒]   滑动\n"
                 + "input text <文本>           输入文本（需目标框已获焦点）\n"
                 + "\n"
                 + "常用码: 3=HOME 4=BACK 26=POWER 187=最近任务 82=菜单 24/25=音量\n"
                 + "\n"
                 + "权限: INJECT_EVENTS(signature)。普通 App 通常被拒，\n"
                 + "      这也是为什么 adb input 能用而普通 App 不行。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysControl c = sh.control();
            switch (sub) {
                case "key": {
                    String v = Shell.need(argv, 1, usage());
                    return c.injectKeyEvent(parseKeyCode(v)).toString();
                }
                case "tap": {
                    float x = Float.parseFloat(Shell.need(argv, 1, usage()));
                    float y = Float.parseFloat(Shell.need(argv, 2, usage()));
                    return c.injectTap(x, y).toString();
                }
                case "swipe": {
                    float x1 = Float.parseFloat(Shell.need(argv, 1, usage()));
                    float y1 = Float.parseFloat(Shell.need(argv, 2, usage()));
                    float x2 = Float.parseFloat(Shell.need(argv, 3, usage()));
                    float y2 = Float.parseFloat(Shell.need(argv, 4, usage()));
                    int ms = argv.length > 5 ? Integer.parseInt(argv[5]) : 300;
                    return c.injectSwipe(x1, y1, x2, y2, ms).toString();
                }
                case "text":
                    return c.injectText(Shell.need(argv, 1, usage())).toString();
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        /** 支持数字码，也支持 KEYCODE_BACK 这种名字 */
        private static int parseKeyCode(String v) {
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException ignored) { }
            String name = v.toUpperCase();
            if (!name.startsWith("KEYCODE_")) name = "KEYCODE_" + name;
            try {
                java.lang.reflect.Field f = KeyEvent.class.getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(null);
            } catch (Throwable t) {
                throw new Shell.CmdException("无法识别的按键: " + v
                        + "（填数字码或 KEYCODE_XXX）");
            }
        }
    }

    // ==================================================================
    //  statusbar — IStatusBarService
    // ==================================================================

    static class CmdStatusbar implements Shell.Command {
        public String name() { return "statusbar"; }
        public String desc() { return "状态栏：展开/收起/禁用下拉 [signature]"; }
        public String usage() {
            return "statusbar expand             展开通知栏\n"
                 + "statusbar collapse           收起面板\n"
                 + "statusbar disable <掩码>      禁用状态栏功能（0x 或十进制）\n"
                 + "statusbar enable             恢复全部功能\n"
                 + "statusbar navbar [模式]       读取/设置导航栏模式\n"
                 + "\n"
                 + "禁用掩码(StatusBarManager.DISABLE_*):\n"
                 + "  0x00010000  禁止下拉展开\n"
                 + "  0x00020000  隐藏通知图标\n"
                 + "  0x00000100  禁用 HOME\n"
                 + "  0x00000200  禁用最近任务\n"
                 + "  0x00000400  禁用返回\n"
                 + "\n"
                 + "权限: STATUS_BAR_SERVICE(signature)";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysControl c = sh.control();
            switch (sub) {
                case "expand":
                    return c.expandNotifications().toString();
                case "collapse":
                    return c.collapsePanels().toString();
                case "disable":
                    return c.disableStatusBar(Shell.needIntHex(argv, 1, usage())).toString();
                case "enable":
                    return c.enableStatusBar().toString();
                case "navbar":
                    if (argv.length > 1) {
                        return c.setNavBarMode(Shell.needInt(argv, 1, usage())).toString();
                    }
                    return String.valueOf(c.getNavBarMode());
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  vibrate — 振动（普通 App 可拿到的少数硬件权限之一）
    // ==================================================================

    static class CmdVibrate implements Shell.Command {
        public String name() { return "vibrate"; }
        public String desc() { return "振动（VIBRATE 属 normal 级，普通 App 可用）"; }
        public String usage() {
            return "vibrate <毫秒>     振动指定时长\n"
                 + "vibrate off       停止振动\n"
                 + "\n"
                 + "权限: VIBRATE（normal 级，manifest 声明即可，无需用户授权）\n"
                 + "这是少数几个普通 App 真能直接操控的硬件能力之一。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            Vibrator v = (Vibrator) sh.context().getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null) return "✘ 设备上没有振动器";
            if (sub.equals("off")) {
                v.cancel();
                return "✔ 已停止振动";
            }
            long ms = Long.parseLong(sub);
            v.vibrate(ms);
            return "✔ 振动 " + ms + "ms";
        }
    }

    private CmdsControl() {
    }
}
