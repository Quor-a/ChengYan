package com.seltran.shell.kit.engine;

import android.app.UiModeManager;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.IBinder;
import android.view.Display;

import com.seltran.shell.kit.HiddenApi;


/**
 * 系统级命令组。
 *
 * cmd 是本组的核心：它把每个服务自己的 onShellCommand 处理器全部暴露出来，
 * 覆盖面比 AIDL 方法本身大得多（adb shell cmd 走的就是同一条路径）。
 */
public final class CmdsSystem {

    public static void register(Shell sh) {
        sh.register(new CmdCmd());
        sh.register(new CmdDisplay());
        sh.register(new CmdNet());
        sh.register(new CmdNight());
        sh.register(new CmdBright());
        sh.register(new CmdAnim());
    }

    // ==================================================================
    //  cmd — 调度任意服务的 shell 命令处理器
    // ==================================================================

    static class CmdCmd implements Shell.Command {

        /**
         * IBinder.SHELL_COMMAND_TRANSACTION = ('_'<<24)|('C'<<16)|('M'<<8)|'D'
         * 源码: core/java/android/os/IBinder.java:119
         */
        private static final int SHELL_COMMAND_TRANSACTION = 0x5f434d44; // '_CMD'

        public String name() { return "cmd"; }
        public String desc() { return "★ 调度任意服务的 shell 命令处理器（adb shell cmd 同源）"; }
        public String usage() {
            return "cmd <服务名> <子命令> [参数…]\n"
                 + "\n"
                 + "原理: 向 Binder 发 SHELL_COMMAND_TRANSACTION(0x5f434d44)，\n"
                 + "      触发服务端的 onShellCommand()。这和 adb shell cmd 是同一条路，\n"
                 + "      但在 App 进程内完成，不需要 su / adb shell 权限。\n"
                 + "\n"
                 + "协议（源码 core/java/android/os/Binder.java:944 起的读取顺序）:\n"
                 + "  writeFileDescriptor(in)      可空\n"
                 + "  writeFileDescriptor(out)     必须是 pipe 写端\n"
                 + "  writeFileDescriptor(err)     可空，为空时服务端复用 out\n"
                 + "  writeStringArray(args)\n"
                 + "  writeStrongBinder(null)      ShellCallback 传空\n"
                 + "  ResultReceiver.writeToParcel\n"
                 + "  注意: 该分支不做 enforceInterface，所以不能写 interface token\n"
                 + "\n"
                 + "例:\n"
                 + "  cmd package list packages\n"
                 + "  cmd appops get com.android.settings\n"
                 + "  cmd uimode night yes\n"
                 + "  cmd display\n"
                 + "  cmd connectivity\n"
                 + "  cmd jobscheduler get-config\n"
                 + "\n"
                 + "能否成功取决于服务端自己的权限校验，被拒会原样显示。";
        }

        public String exec(String[] argv, Shell sh) {
            String svc = Shell.need(argv, 0, usage());
            if (argv.length < 2) {
                throw new Shell.CmdException("缺少子命令\n用法:\n" + usage());
            }
            String[] args = new String[argv.length - 1];
            System.arraycopy(argv, 1, args, 0, args.length);

            IBinder binder = com.seltran.shell.kit.SysServices.getService(svc);
            if (binder == null) {
                return "✘ 拿不到服务: " + svc + "\n  用 service list 看实际注册名。";
            }

            String out = PipeTransact.shellCommand(binder, args);
            if (out == null) {
                return "（无输出）\n"
                     + "  该服务可能未实现 onShellCommand，或子命令名不对。\n"
                     + "  试试只给服务名不带子命令，很多服务会打印自己的用法。";
            }
            if (out.length() > 8000) {
                out = out.substring(0, 8000) + "\n… 已截断";
            }
            return out;
        }
    }

    // ==================================================================
    //  display — 显示屏信息
    // ==================================================================

    static class CmdDisplay implements Shell.Command {
        public String name() { return "display"; }
        public String desc() { return "列出显示屏及分辨率/刷新率/状态"; }
        public String usage() {
            return "display list       列出全部显示屏\n"
                 + "display default    默认屏详情\n"
                 + "\n"
                 + "权限: 读信息无需权限（DisplayManager 公开 API）。\n"
                 + "      改分辨率/DPI 走 wm 命令，需 CHANGE_DISPLAY_SIZE(signature)。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            DisplayManager dm = (DisplayManager) sh.context()
                    .getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return "✘ 拿不到 DisplayManager";

            if (sub.equals("default")) {
                Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
                return d == null ? "✘ 没有默认显示屏" : describe(d, true);
            }
            if (sub.equals("list")) {
                Display[] ds = dm.getDisplays();
                StringBuilder sb = new StringBuilder("共 " + ds.length + " 个显示屏:\n");
                for (Display d : ds) sb.append(describe(d, false)).append("\n");
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        /** 刷新率去掉多余小数：60.0 → 60，89.97 → 89.97（避免 59.94006 这种长尾）。 */
        private static String nf(float hz) {
            if (Math.abs(hz - Math.round(hz)) < 0.05f) {
                return String.valueOf(Math.round(hz));
            }
            return new java.math.BigDecimal(Float.toString(hz))
                    .setScale(2, java.math.RoundingMode.HALF_UP)
                    .stripTrailingZeros().toPlainString();
        }

        private static String describe(Display d, boolean verbose) {
            StringBuilder sb = new StringBuilder();
            sb.append("── Display #").append(d.getDisplayId()).append("  ")
              .append(d.getName()).append("\n");
            sb.append(Shell.kv("  状态", d.getState() == Display.STATE_ON ? "亮" : "非亮"));
            // 🔴 getRefreshRate() 返回的是**当前**刷新率，不是屏幕固有值。
            //    可变刷新率屏（LTPO/120Hz 高刷）会随画面动/静、省电策略实时切换，
            //    所以同一台机器隔一分钟跑两次可能一次 60 一次 90 —— 那是真实现象，
            //    不是读错。必须把「当前 / 当前模式 / 峰值」三个数分开写，
            //    否则用户会以为工具在瞎报，或者拿它跟 adb 的固定值对比得出错结论。
            float curHz = d.getRefreshRate();
            sb.append(Shell.kv("  刷新率(当前此刻)", curHz + " Hz   ← 会随画面/省电策略变化"));
            try {
                Display.Mode m = d.getMode();
                if (m != null) {
                    sb.append(Shell.kv("  当前模式",
                            "#" + m.getModeId() + "  " + m.getPhysicalWidth() + "x"
                            + m.getPhysicalHeight() + " @" + nf(m.getRefreshRate()) + "Hz"));
                }
            } catch (Throwable ignored) { }
            try {
                Display.Mode[] modes = d.getSupportedModes();
                float maxHz = 0;
                for (Display.Mode mm : modes) maxHz = Math.max(maxHz, mm.getRefreshRate());
                if (maxHz > 0) {
                    sb.append(Shell.kv("  峰值刷新率(该屏能力)", nf(maxHz) + " Hz   ← 固定值"));
                }
                sb.append(Shell.kv("  支持的模式数", modes.length));
            } catch (Throwable ignored) { }
            android.graphics.Point p = new android.graphics.Point();
            d.getRealSize(p);
            sb.append(Shell.kv("  物理分辨率", p.x + " x " + p.y));
            android.util.DisplayMetrics m = new android.util.DisplayMetrics();
            d.getRealMetrics(m);
            sb.append(Shell.kv("  DPI", m.densityDpi + " (density=" + m.density + ")"));
            if (verbose) {
                sb.append(Shell.kv("  支持的刷新率",
                        java.util.Arrays.toString(d.getSupportedRefreshRates())));
                sb.append(Shell.kv("  支持的模式数", d.getSupportedModes().length));
                sb.append(Shell.kv("  HDR 能力", d.isHdr()));
                sb.append(Shell.kv("  宽色域", d.isWideColorGamut()));
                sb.append(Shell.kv("  最小/最大亮度", "见 cmd display"));
            }
            return sb.toString();
        }
    }

    // ==================================================================
    //  net — 网络状态
    // ==================================================================

    static class CmdNet implements Shell.Command {
        public String name() { return "net"; }
        public String desc() { return "网络状态：活跃网络/链路属性/能力"; }
        public String usage() {
            return "net status        活跃网络概览\n"
                 + "net links         链路属性（IP / DNS / 路由）\n"
                 + "net caps          网络能力（是否计费/是否 VPN 等）\n"
                 + "net all           列出全部网络\n"
                 + "\n"
                 + "权限: ACCESS_NETWORK_STATE(normal，manifest 声明即可)。\n"
                 + "      这是普通 App 能拿到的、信息量较大的一块。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            ConnectivityManager cm = (ConnectivityManager) sh.context()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "✘ 拿不到 ConnectivityManager";

            if (sub.equals("all")) {
                StringBuilder sb = new StringBuilder();
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities c = cm.getNetworkCapabilities(n);
                    sb.append("── Network ").append(n).append("\n");
                    sb.append(Shell.kv("   传输类型", c == null ? "?" : capsText(c)));
                }
                return sb.length() == 0 ? "（没有可用网络）" : sb.toString();
            }

            Network active = cm.getActiveNetwork();
            if (active == null) return "（当前没有活跃网络）";

            switch (sub) {
                case "status": {
                    NetworkCapabilities c = cm.getNetworkCapabilities(active);
                    LinkProperties lp = cm.getLinkProperties(active);
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("网络对象", active.toString()));
                    sb.append(Shell.kv("传输类型", c == null ? "?" : capsText(c)));
                    sb.append(Shell.kv("接口名", lp == null ? "?" : lp.getInterfaceName()));
                    sb.append(Shell.kv("DNS", lp == null ? "?" : lp.getDnsServers().toString()));
                    sb.append(Shell.kv("已验证",
                            c != null && c.hasCapability(
                                    NetworkCapabilities.NET_CAPABILITY_VALIDATED)));
                    sb.append(Shell.kv("计费网络",
                            c != null && !c.hasCapability(
                                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED)));
                    return sb.toString();
                }
                case "links": {
                    LinkProperties lp = cm.getLinkProperties(active);
                    if (lp == null) return "（无链路信息）";
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("接口", lp.getInterfaceName()));
                    sb.append(Shell.kv("IPv4", lp.getLinkAddresses().toString()));
                    sb.append(Shell.kv("IPv6", lp.getLinkAddresses().toString()));
                    sb.append(Shell.kv("DNS", lp.getDnsServers().toString()));
                    sb.append(Shell.kv("路由", lp.getRoutes().toString()));
                    sb.append(Shell.kv("MTU", lp.getMtu()));
                    sb.append(Shell.kv("私有DNS", lp.getPrivateDnsServerName()));
                    return sb.toString();
                }
                case "caps": {
                    NetworkCapabilities c = cm.getNetworkCapabilities(active);
                    if (c == null) return "（无能力信息）";
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("上行带宽", c.getLinkUpstreamBandwidthKbps() + " Kbps"));
                    sb.append(Shell.kv("下行带宽", c.getLinkDownstreamBandwidthKbps() + " Kbps"));
                    sb.append(Shell.kv("信号强度", c.getSignalStrength()));
                    for (int cap : new int[]{
                            NetworkCapabilities.NET_CAPABILITY_INTERNET,
                            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                            NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
                            NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING,
                            NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL}) {
                        sb.append(Shell.kv("   cap " + cap, c.hasCapability(cap)));
                    }
                    return sb.toString();
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        private static String capsText(NetworkCapabilities c) {
            StringBuilder sb = new StringBuilder();
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) sb.append("WiFi ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) sb.append("蜂窝 ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) sb.append("以太网 ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) sb.append("蓝牙 ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sb.append("VPN ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)) sb.append("WiFiAware ");
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_USB)) sb.append("USB ");
            return sb.length() == 0 ? "(未知传输)" : sb.toString().trim();
        }
    }

    // ==================================================================
    //  night — 深色模式
    // ==================================================================

    static class CmdNight implements Shell.Command {
        public String name() { return "night"; }
        public String desc() { return "深色模式开关 [需 MODIFY_DAY_NIGHT_MODE]"; }
        public String usage() {
            return "night status        当前夜间模式\n"
                 + "night yes|no|auto   切换(1=开 2=关 0=自动)\n"
                 + "\n"
                 + "权限: 读取开放；写入需要 MODIFY_DAY_NIGHT_MODE，\n"
                 + "      该权限 protectionLevel 含 signature|privileged，\n"
                 + "      普通 App 通常会被拒。这是很好的权限分层观察样本。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            UiModeManager um = (UiModeManager) sh.context()
                    .getSystemService(Context.UI_MODE_SERVICE);
            if (um == null) return "✘ 拿不到 UiModeManager";

            if (sub.equals("status")) {
                return String.valueOf(um.getNightMode());
            }
            int mode;
            switch (sub) {
                case "yes": case "1": mode = UiModeManager.MODE_NIGHT_YES; break;
                case "no":  case "2": mode = UiModeManager.MODE_NIGHT_NO; break;
                case "auto": case "0": mode = UiModeManager.MODE_NIGHT_AUTO; break;
                default: throw new Shell.CmdException("只支持 yes/no/auto");
            }
            um.setNightMode(mode);
            return "✔ 夜间模式 → " + mode;
        }
    }

    // ==================================================================
    //  bright — 屏幕亮度
    // ==================================================================

    static class CmdBright implements Shell.Command {
        public String name() { return "bright"; }
        public String desc() { return "屏幕亮度 [WRITE_SETTINGS 属 appop，需手动授权]"; }
        public String usage() {
            return "bright get              当前亮度值(0-255)\n"
                 + "bright set <0-255>      设置亮度\n"
                 + "bright mode             当前亮度模式\n"
                 + "bright mode <0|1>       0=手动 1=自动\n"
                 + "\n"
                 + "权限: WRITE_SETTINGS 是一个很特殊的权限 ——\n"
                 + "  · protectionLevel 标的是 appop，不是普通运行时权限\n"
                 + "  · 用户必须在「设置 → 特殊应用权限 → 修改系统设置」里手动打开\n"
                 + "  · 也可以 adb 授权: adb shell appops set <包名> WRITE_SETTINGS allow\n"
                 + "  · 单纯 requestPermissions() 弹窗是不会出现的\n"
                 + "\n"
                 + "注意: 改的是 Settings.System 里的值。若亮度模式是自动(1)，\n"
                 + "      写入会被自动亮度覆盖，看起来像「没生效」。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysSettings s = sh.settings();

            if (sub.equals("mode")) {
                if (argv.length > 1) {
                    boolean ok = s.putSystem(
                            com.seltran.shell.kit.SettingsKeys.System.SCREEN_BRIGHTNESS_MODE,
                            argv[1]);
                    return ok ? "✔ 亮度模式 → " + argv[1] : "✘ 写入被拒（WRITE_SETTINGS）";
                }
                return s.getSystem(
                        com.seltran.shell.kit.SettingsKeys.System.SCREEN_BRIGHTNESS_MODE);
            }
            if (sub.equals("get")) {
                return s.getSystem(com.seltran.shell.kit.SettingsKeys.System.SCREEN_BRIGHTNESS);
            }
            if (sub.equals("set")) {
                int v = Shell.needInt(argv, 1, usage());
                if (v < 0 || v > 255) throw new Shell.CmdException("亮度范围 0-255");
                boolean ok = s.putSystem(
                        com.seltran.shell.kit.SettingsKeys.System.SCREEN_BRIGHTNESS,
                        String.valueOf(v));
                return ok ? "✔ 亮度 → " + v : "✘ 写入被拒，需要 WRITE_SETTINGS（见 bright 帮助）";
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  anim — 动画缩放
    // ==================================================================

    static class CmdAnim implements Shell.Command {
        public String name() { return "anim"; }
        public String desc() { return "动画缩放（开发者选项那三个）[signature]"; }
        public String usage() {
            return "anim get                 读取三项动画缩放\n"
                 + "anim set <倍率>           同时设置三项，如 anim set 0.5\n"
                 + "anim set 0               关闭全部动画（开发者常用的「动画已关闭」）\n"
                 + "anim reset               恢复默认(1.0)\n"
                 + "\n"
                 + "对应 Settings.Global 的三个键:\n"
                 + "  ANIMATOR_DURATION_SCALE / TRANSITION_ANIMATION_SCALE\n"
                 + "  WINDOW_ANIMATION_SCALE\n"
                 + "\n"
                 + "权限: 需要 WRITE_SECURE_SETTINGS(signature)。\n"
                 + "      普通 App 会被拒，但 adb 可以写（adb shell settings put global …）。\n"
                 + "      这正是「开发者选项能改、普通 App 不能改」的原因。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            com.seltran.shell.kit.SysSettings s = sh.settings();
            String[] keys = {
                    com.seltran.shell.kit.SettingsKeys.Global.WINDOW_ANIMATION_SCALE,
                    com.seltran.shell.kit.SettingsKeys.Global.TRANSITION_ANIMATION_SCALE,
                    com.seltran.shell.kit.SettingsKeys.Global.ANIMATOR_DURATION_SCALE,
            };

            if (sub.equals("get")) {
                StringBuilder sb = new StringBuilder();
                for (String k : keys) sb.append(Shell.kv(k, s.getGlobal(k)));
                sb.append("\n可写吗: ").append(s.canWriteSecure() ? "是" : "否（缺 WRITE_SECURE_SETTINGS）");
                return sb.toString();
            }
            if (sub.equals("reset")) return setAll(s, keys, "1.0");
            if (sub.equals("set")) {
                String v = Shell.need(argv, 1, usage());
                try {
                    float f = Float.parseFloat(v);
                    if (f < 0f || f > 10f) throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    throw new Shell.CmdException("倍率应为 0 ~ 10 的数字");
                }
                return setAll(s, keys, v);
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        private static String setAll(com.seltran.shell.kit.SysSettings s, String[] keys, String v) {
            int ok = 0;
            for (String k : keys) if (s.putGlobal(k, v)) ok++;
            if (ok == keys.length) return "✔ 三项动画缩放 → " + v;
            return "✘ " + (keys.length - ok) + " 项写入失败，需要 WRITE_SECURE_SETTINGS(signature)\n"
                 + "  可用 adb 验证同源命令: adb shell settings put global "
                 + keys[0] + " " + v;
        }
    }

    private CmdsSystem() {
    }
}
