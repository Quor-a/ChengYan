package com.seltran.shell.kit.engine;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.util.DisplayMetrics;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.List;

/**
 * 探测类命令组：只读地观察整机状态。
 *
 * 这一组几乎全是公开 API 或 /proc 伪文件，普通 App 就能拿到，
 * 是理解"哪些信息其实并不保密"的好样本。
 */
public final class CmdsProbe {

    public static void register(Shell sh) {
        sh.register(new CmdPs());
        sh.register(new CmdMem());
        sh.register(new CmdBattery());
        sh.register(new CmdPerm());
        sh.register(new CmdFeature());
        sh.register(new CmdSensor());
        sh.register(new CmdConfig());
        sh.register(new CmdStat());
    }

    // ==================================================================
    //  ps — 进程列表
    // ==================================================================

    static class CmdPs implements Shell.Command {
        public String name() { return "ps"; }
        public String desc() { return "列出运行中的进程（Android 只暴露部分）"; }
        public String usage() {
            return "ps [关键字]      列出进程，可给关键字过滤\n"
                 + "\n"
                 + "权限: Android 5.0+ 起 getRunningAppProcesses() 只返回自己和一部分\n"
                 + "      系统可见进程，不再能枚举全部。这是 Google 主动收紧的结果，\n"
                 + "      不是权限问题——拿到 PACKAGE_USAGE_STATS 也不会变多。\n"
                 + "      想看全部进程请用 adb shell ps，或 dumpsys activity processes。";
        }

        public String exec(String[] argv, Shell sh) {
            String kw = argv.length > 0 ? argv[0].toLowerCase() : null;
            ActivityManager am = (ActivityManager) sh.context()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return "✘ 拿不到 ActivityManager";

            List<ActivityManager.RunningAppProcessInfo> procs =
                    am.getRunningAppProcesses();
            if (procs == null || procs.isEmpty()) {
                return "（系统未返回任何进程）\n"
                     + "  部分 ROM 对普通 App 直接返回空列表。";
            }

            StringBuilder sb = new StringBuilder();
            sb.append("共 ").append(procs.size()).append(" 个可见进程:\n");
            sb.append(String.format("%-40s %-6s %-8s %s%n",
                    "进程名", "PID", "重要性", "包名列表"));
            int shown = 0;
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                String name = p.processName;
                if (kw != null && !name.toLowerCase().contains(kw)) continue;
                sb.append(String.format("%-40s %-6d %-8d %s%n",
                        name, p.pid, p.importance,
                        java.util.Arrays.toString(p.pkgList)));
                shown++;
            }
            if (shown == 0) return "无匹配: " + kw;
            sb.append("\n重要性: 100=前台 200=可见服务 300=后台 400=空进程\n");
            sb.append("  想看官方名字/判定，用:\n");
            sb.append("    explain <值>          ★ 不知道用哪个转换器时用它\n");
            sb.append("    convert ActivityManager procStateToString <值>\n");
            sb.append("  例: explain 100\n");
            sb.append("\n注: 完整进程列表请用 dumpsys activity processes");
            return sb.toString();
        }
    }

    // ==================================================================
    //  mem — 内存
    // ==================================================================

    static class CmdMem implements Shell.Command {
        public String name() { return "mem"; }
        public String desc() { return "内存状态：系统整体 + 本进程占用"; }
        public String usage() {
            return "mem sys       系统内存概况\n"
                 + "mem self      本进程内存明细\n"
                 + "mem limit     各类内存上限阈值\n"
                 + "\n"
                 + "权限: ActivityManager.MemoryInfo 无需权限；\n"
                 + "      本进程明细走 Debug.getMemoryInfo()，也无需权限。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            ActivityManager am = (ActivityManager) sh.context()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return "✘ 拿不到 ActivityManager";

            switch (sub) {
                case "sys": {
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("总内存", mb(mi.totalMem)));
                    sb.append(Shell.kv("可用内存", mb(mi.availMem)));
                    sb.append(Shell.kv("已用", mb(mi.totalMem - mi.availMem)));
                    sb.append(Shell.kv("低内存阈值", mb(mi.threshold)));
                    sb.append(Shell.kv("内存紧张", mi.lowMemory));
                    return sb.toString();
                }
                case "self": {
                    Debug.MemoryInfo mi = new Debug.MemoryInfo();
                    Debug.getMemoryInfo(mi);
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("PSS 总计", mi.getTotalPss() + " KB"));
                    sb.append(Shell.kv("私有脏页", mi.getTotalPrivateDirty() + " KB"));
                    sb.append(Shell.kv("共享脏页", mi.getTotalSharedDirty() + " KB"));
                    return sb.toString();
                }
                case "limit": {
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("单进程内存上限",
                            am.getMemoryClass() + " MB"));
                    sb.append(Shell.kv("大堆上限",
                            am.getLargeMemoryClass() + " MB"));
                    sb.append(Shell.kv("后台进程上限",
                            processLimit(am)));
                    return sb.toString();
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        /**
         * ActivityManager.getProcessLimit() 是 @hide（服务端按 UID 也可能拒），
         * 反射读；拿不到就明说，不要印一个 0 让人以为是"限制了 0 个进程"。
         */
        private static String processLimit(ActivityManager am) {
            try {
                java.lang.reflect.Method m =
                        ActivityManager.class.getMethod("getProcessLimit");
                Object v = m.invoke(am);
                return v == null ? "（读不到）" : String.valueOf(v) + " 个";
            } catch (Throwable t) {
                return "（读不到：" + t.getClass().getSimpleName() + "）";
            }
        }

        private static String mb(long bytes) {
            return String.format("%.0f MB", bytes / 1048576.0);
        }
    }

    // ==================================================================
    //  battery — 电池
    // ==================================================================

    static class CmdBattery implements Shell.Command {
        public String name() { return "battery"; }
        public String desc() { return "电池状态（BatteryManager 公开 API）"; }
        public String usage() {
            return "battery status    电池与充电状态\n"
                 + "battery health    健康度与温度\n"
                 + "\n"
                 + "权限: 无需权限。Android 9+ 起电池信息不再需要\n"
                 + "      ACTION_BATTERY_CHANGED 的显式注册（可直接取 sticky 广播）。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            android.content.Intent it = sh.context().registerReceiver(
                    null, new android.content.IntentFilter(
                            android.content.Intent.ACTION_BATTERY_CHANGED));
            if (it == null) return "✘ 拿不到电池信息";

            int level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int status = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plug = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);

            StringBuilder sb = new StringBuilder();
            if (sub.equals("status")) {
                sb.append(Shell.kv("电量", level + " / " + scale
                        + (scale > 0 ? "（" + (level * 100 / scale) + "%）" : "")));
                sb.append(Shell.kv("状态", statusText(status)));
                sb.append(Shell.kv("充电方式", plugText(plug)));
                sb.append(Shell.kv("电压",
                        it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) + " mV"));
                return sb.toString();
            }
            if (sub.equals("health")) {
                sb.append(Shell.kv("健康度", healthText(
                        it.getIntExtra(BatteryManager.EXTRA_HEALTH, -1))));
                sb.append(Shell.kv("温度",
                        it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10.0 + " °C"));
                sb.append(Shell.kv("技术",
                        it.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)));
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        private static String statusText(int s) {
            switch (s) {
                case BatteryManager.BATTERY_STATUS_CHARGING: return "充电中";
                case BatteryManager.BATTERY_STATUS_DISCHARGING: return "放电中";
                case BatteryManager.BATTERY_STATUS_FULL: return "已充满";
                case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "未充电";
                default: return "未知(" + s + ")";
            }
        }

        private static String plugText(int p) {
            switch (p) {
                case BatteryManager.BATTERY_PLUGGED_AC: return "交流电";
                case BatteryManager.BATTERY_PLUGGED_USB: return "USB";
                case BatteryManager.BATTERY_PLUGGED_WIRELESS: return "无线";
                case 0: return "未接电源";
                default: return "未知(" + p + ")";
            }
        }

        private static String healthText(int h) {
            switch (h) {
                case BatteryManager.BATTERY_HEALTH_GOOD: return "良好";
                case BatteryManager.BATTERY_HEALTH_OVERHEAT: return "过热";
                case BatteryManager.BATTERY_HEALTH_DEAD: return "失效";
                case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return "过压";
                case BatteryManager.BATTERY_HEALTH_COLD: return "过冷";
                default: return "未知(" + h + ")";
            }
        }
    }

    // ==================================================================
    //  perm — 权限状态探测（最有教学价值的一个）
    // ==================================================================

    static class CmdPerm implements Shell.Command {
        public String name() { return "perm"; }
        public String desc() { return "★ 探测权限授予状态，看权限模型的真实分层"; }
        public String usage() {
            return "perm self            列出本 App【已声明】权限的授予状态\n"
                 + "perm self granted    只看已授予的\n"
                 + "perm self denied     只看未授予的\n"
                 + "perm faces           ★ 按能力面看：已声明/未声明 + AppOps 操作码\n"
                 + "perm pkg <包名>       列出指定包申请的权限\n"
                 + "perm groups          列出系统权限组\n"
                 + "\n"
                 + "★ 口径（别再被旧说明骗了）:\n"
                 + "  perm self 走 PackageInfo.requestedPermissions，只列 manifest\n"
                 + "  里【声明过】的权限。没声明的危险/特殊权限在这里看不到，\n"
                 + "  不等于「被系统拒绝」—— 是根本没申请过。要看这些面跑 perm faces。\n"
                 + "\n"
                 + "  标 ✘ 的原因按 protectionLevel 分别标注（不是一律 signature）:\n"
                 + "    dangerous → 可以在设置里点一下就授予\n"
                 + "    appop 类  → 要跑 appops check，checkSelfPermission 不作数\n"
                 + "    signature → 普通第三方 App 确实拿不到";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            PackageManager pm = sh.context().getPackageManager();

            if (sub.equals("groups")) {
                List<android.content.pm.PermissionGroupInfo> gs =
                        pm.getAllPermissionGroups(0);
                StringBuilder sb = new StringBuilder("共 " + gs.size() + " 个权限组:\n");
                for (android.content.pm.PermissionGroupInfo g : gs) {
                    sb.append("  ").append(g.name).append("\n");
                }
                return sb.toString();
            }

            if (sub.equals("pkg")) {
                String pkg = Shell.need(argv, 1, usage());
                PackageInfo pi;
                try {
                    pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
                } catch (PackageManager.NameNotFoundException e) {
                    return "✘ 找不到包: " + pkg;
                }
                String[] req = pi.requestedPermissions;
                if (req == null || req.length == 0) return "（该包未申请任何权限）";
                StringBuilder sb = new StringBuilder(pkg + " 申请了 "
                        + req.length + " 个权限:\n");
                int[] flags = pi.requestedPermissionsFlags;
                for (int i = 0; i < req.length; i++) {
                    boolean granted = flags != null && i < flags.length
                            && (flags[i] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0;
                    sb.append(String.format("  %-8s %s%n",
                            granted ? "[已授予]" : "[未授予]", req[i]));
                }
                return sb.toString();
            }

            if (sub.equals("self")) {
                String filter = argv.length > 1 ? argv[1] : null;
                String pkg = sh.context().getPackageName();
                PackageInfo pi;
                try {
                    pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
                } catch (PackageManager.NameNotFoundException e) {
                    return "✘ 读不到自身包信息";
                }
                String[] req = pi.requestedPermissions;
                if (req == null || req.length == 0) return "（manifest 里没声明任何权限）";

                int granted = 0;
                StringBuilder sb = new StringBuilder();
                for (String p : req) {
                    int state = sh.context().checkSelfPermission(p);
                    boolean ok = state == PackageManager.PERMISSION_GRANTED;
                    if (ok) granted++;
                    if ("granted".equals(filter) && !ok) continue;
                    if ("denied".equals(filter) && ok) continue;
                    sb.append(String.format("  %-10s %-10s %s%n",
                            ok ? "✔ 已授予" : "✘ 未授予", protectionOf(pm, p), p));
                }
                sb.insert(0, String.format(
                        "已授予 %d / %d 个【仅 manifest 已声明的权限】:\n",
                        granted, req.length));
                // 🔴 旧说明「标 ✘ 的多半是 signature，普通 App 无论怎么申请都拿不到」
                //    是错的：POST_NOTIFICATIONS 是 dangerous（点一下就有），
                //    WRITE_SETTINGS / PACKAGE_USAGE_STATS 是 appop 类（看 AppOpsManager）。
                //    一刀切会把用户带去「系统不给我」这个错误结论，连授权都不去点。
                sb.append("\n按 protectionLevel 分别看（上面每行已标注）:\n")
                  .append("  dangerous  → 未授予时去设置里点一下即可，不是系统不给\n")
                  .append("  appop类    → 必须跑 appops check <OPSTR>；\n")
                  .append("               checkSelfPermission 对这类不作数\n")
                  .append("  signature  → 普通第三方 App 确实拿不到\n")
                  .append("  normal     → 安装即授予\n\n")
                  .append("★ 这里【没有】列出未声明的危险权限，跑 perm faces 看。\n")
                  .append("  看不到 ≠ 被拒绝：根本没在 manifest 里申请过。");
                return sb.toString();
            }

            // ★ 按能力面看权限声明状态 + AppOps 操作码。
            //   数据源只有 PermissionFaces.FACES 一处，不另写清单。
            if (sub.equals("faces")) {
                String selfPkg = sh.context().getPackageName();
                java.util.Set<String> declared = new java.util.HashSet<>();
                try {
                    PackageInfo me = pm.getPackageInfo(selfPkg,
                            PackageManager.GET_PERMISSIONS);
                    if (me.requestedPermissions != null) {
                        java.util.Collections.addAll(declared,
                                me.requestedPermissions);
                    }
                } catch (PackageManager.NameNotFoundException ignored) { }
                StringBuilder sb = new StringBuilder();
                // 中文占两格，%-16s 按字符数补空格会让整列错位 —— 一律走 padW。
                sb.append(padW("能力面", 14)).append(padW("声明", 8))
                  .append(padW("自检", 13)).append(padW("权限", 45))
                  .append("AppOps OPSTR").append('\n');
                int nd = 0, nu = 0;
                for (String[] r : PermissionFaces.FACES) {
                    String face = r[0], perm = r[1], op = r[2];
                    boolean isDeclared = !perm.isEmpty() && declared.contains(perm);
                    String state;
                    if (perm.isEmpty()) {
                        state = "—";
                    } else if (isDeclared) {
                        state = "已声明";
                        nd++;
                    } else {
                        state = "未声明";
                        nu++;
                    }
                    // 🔴 关键：对【未声明】权限，checkSelfPermission 必然返回
                    //    DENIED。这不是「用户拒绝了」，也不是「系统不给」。
                    //    必须显式区分，否则又会得出错误结论。
                    String selfCheck;
                    if (perm.isEmpty()) {
                        selfCheck = "—";
                    } else if (!isDeclared) {
                        selfCheck = "DENIED(必然)";
                    } else {
                        selfCheck = sh.context().checkSelfPermission(perm)
                                == PackageManager.PERMISSION_GRANTED
                                ? "GRANTED" : "DENIED";
                    }
                    sb.append(padW(face, 14)).append(padW(state, 8))
                      .append(padW(selfCheck, 13))
                      .append(padW(perm.isEmpty() ? "（无系统权限）" : perm, 45))
                      .append(op.isEmpty() ? "—" : op).append('\n');
                }
                sb.insert(0, String.format(
                        "共 %d 个能力面：已声明 %d / 未声明 %d / 无系统权限 %d%n%n",
                        PermissionFaces.FACES.length, nd, nu,
                        PermissionFaces.FACES.length - nd - nu));
                sb.append("\n★ 「未声明」的权限调用 checkSelfPermission 必然返回 DENIED，\n")
                  .append("  这既不是用户拒绝、也不是系统不给：根本没申请过。\n")
                  .append("  真实授予状态请跑 appops check <OPSTR 去掉前缀>。");
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        /**
         * 按**显示宽度**补齐：汉字/全角标点占两格，ASCII 占一格。
         *
         * 为什么不直接 String.format("%-16s")：那按 char 数补，中文列会整体
         * 左偏，手机上看着像没对齐的表。超宽不截断（宁可错位也不丢信息）。
         */
        private static String padW(String s, int width) {
            int w = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                w += (c >= 0x1100 && c <= 0xFF60) ? 2 : 1;
            }
            StringBuilder sb = new StringBuilder(s);
            for (int i = w; i < width; i++) sb.append(' ');
            return sb.toString();
        }

        /** 真查 protectionLevel，而不是靠权限名猜档位。 */
        private static String protectionOf(PackageManager pm, String p) {
            try {
                android.content.pm.PermissionInfo pi = pm.getPermissionInfo(p, 0);
                int lv = pi.protectionLevel;
                int base = lv & android.content.pm.PermissionInfo.PROTECTION_MASK_BASE;
                boolean appop = (lv
                        & android.content.pm.PermissionInfo.PROTECTION_FLAG_APPOP) != 0;
                if (appop) return "appop类";
                switch (base) {
                    case android.content.pm.PermissionInfo.PROTECTION_NORMAL:
                        return "normal";
                    case android.content.pm.PermissionInfo.PROTECTION_DANGEROUS:
                        return "dangerous";
                    case android.content.pm.PermissionInfo.PROTECTION_SIGNATURE:
                        return "signature";
                    default:
                        return "lv=" + base;
                }
            } catch (Throwable t) {
                return "?";
            }
        }
    }

    // ==================================================================
    //  feature — 系统特性
    // ==================================================================

    static class CmdFeature implements Shell.Command {
        public String name() { return "feature"; }
        public String desc() { return "列出设备支持的硬件/软件特性"; }
        public String usage() {
            return "feature list                列出全部 feature\n"
                 + "feature has <feature名>      检查某项是否支持\n"
                 + "\n"
                 + "这些是 PackageManager.hasSystemFeature() 返回的内容，\n"
                 + "也就是 manifest 里 <uses-feature> 能声明的那些，无需权限。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            PackageManager pm = sh.context().getPackageManager();
            if (sub.equals("has")) {
                String f = Shell.need(argv, 1, usage());
                return String.valueOf(pm.hasSystemFeature(f));
            }
            if (sub.equals("list")) {
                FeatureInfo[] fs = pm.getSystemAvailableFeatures();
                StringBuilder sb = new StringBuilder("共 " + fs.length + " 项:\n");
                for (FeatureInfo f : fs) {
                    if (f.name != null) sb.append("  ").append(f.name).append("\n");
                }
                return sb.toString();
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  sensor — 传感器
    // ==================================================================

    static class CmdSensor implements Shell.Command {
        public String name() { return "sensor"; }
        public String desc() { return "列出设备上的传感器"; }
        public String usage() {
            return "sensor list     列出全部传感器\n"
                 + "\n"
                 + "权限: 列传感器无需权限。\n"
                 + "      但注册监听受 Android 12+ 的传感器隐私开关限制，\n"
                 + "      且高采样率需要 HIGH_SAMPLING_RATE_SENSORS 权限。";
        }

        public String exec(String[] argv, Shell sh) {
            SensorManager sm = (SensorManager) sh.context()
                    .getSystemService(Context.SENSOR_SERVICE);
            if (sm == null) return "✘ 拿不到 SensorManager";
            List<Sensor> ss = sm.getSensorList(Sensor.TYPE_ALL);
            StringBuilder sb = new StringBuilder("共 " + ss.size() + " 个传感器:\n");
            sb.append(String.format("%-32s %-10s %-10s %s%n",
                    "名称", "类型", "厂商", "最大量程"));
            for (Sensor s : ss) {
                String name = s.getName();
                if (name.length() > 32) name = name.substring(0, 32);
                sb.append(String.format("%-32s %-10d %-10s %s%n",
                        name, s.getType(), s.getVendor(), s.getMaximumRange()));
            }
            return sb.toString();
        }
    }

    // ==================================================================
    //  config — 设备配置
    // ==================================================================

    static class CmdConfig implements Shell.Command {
        public String name() { return "config"; }
        public String desc() { return "当前 Configuration：屏幕/语言/方向/深色模式等"; }
        public String usage() {
            return "config [dump]    打印完整 Configuration\n"
                 + "\n"
                 + "权限: 无需权限。这里能看到 UI 模式、屏幕布局、\n"
                 + "      字体缩放、地区等一整套资源配置状态。";
        }

        public String exec(String[] argv, Shell sh) {
            Configuration c = sh.context().getResources().getConfiguration();
            StringBuilder sb = new StringBuilder();
            sb.append(Shell.kv("语言地区", c.locale.toLanguageTag()));
            sb.append(Shell.kv("屏幕布局",
                    c.screenLayout & Configuration.SCREENLAYOUT_SIZE_MASK));
            sb.append(Shell.kv("最小宽度", c.smallestScreenWidthDp + " dp"));
            sb.append(Shell.kv("屏宽/高", c.screenWidthDp + " x " + c.screenHeightDp + " dp"));
            sb.append(Shell.kv("字体缩放", c.fontScale));
            sb.append(Shell.kv("方向", orientationText(c.orientation)));
            sb.append(Shell.kv("UI 模式类型", c.uiMode & Configuration.UI_MODE_TYPE_MASK));
            sb.append(Shell.kv("夜间模式", nightText(c.uiMode & Configuration.UI_MODE_NIGHT_MASK)));
            sb.append(Shell.kv("密度 DPI", c.densityDpi));
            sb.append(Shell.kv("键盘", c.keyboard));
            sb.append(Shell.kv("触摸屏", c.touchscreen));
            if (argv.length > 0 && argv[0].equals("dump")) {
                sb.append("\n── 原始值 ──\n").append(c.toString());
            }
            return sb.toString();
        }

        private static String orientationText(int o) {
            switch (o) {
                case Configuration.ORIENTATION_PORTRAIT: return "竖屏";
                case Configuration.ORIENTATION_LANDSCAPE: return "横屏";
                default: return "未定义";
            }
        }

        private static String nightText(int n) {
            switch (n) {
                case Configuration.UI_MODE_NIGHT_YES: return "深色";
                case Configuration.UI_MODE_NIGHT_NO: return "浅色";
                default: return "跟随系统";
            }
        }
    }

    // ==================================================================
    //  stat — /proc 与存储
    // ==================================================================

    static class CmdStat implements Shell.Command {
        public String name() { return "stat"; }
        public String desc() { return "系统运行统计：uptime / CPU / 存储 / /proc 读取"; }
        public String usage() {
            return "stat uptime      开机时长\n"
                 + "stat cpu         CPU 核数与 /proc/stat 原始行\n"
                 + "stat storage     内外存储容量\n"
                 + "stat proc <路径>  直接读 /proc 下的文件，如 stat proc /proc/meminfo\n"
                 + "\n"
                 + "说明: /proc 里绝大多数文件是全局可读的（0444），\n"
                 + "      普通 App 可以直接 fopen 读，不需要任何权限。\n"
                 + "      这正是很多「无需 root 的系统信息工具」的数据来源。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            switch (sub) {
                case "uptime": {
                    long ms = android.os.SystemClock.elapsedRealtime();
                    long s = ms / 1000;
                    return String.format("开机 %d 时 %d 分 %d 秒（elapsedRealtime=%d ms）",
                            s / 3600, (s % 3600) / 60, s % 60, ms);
                }
                case "cpu": {
                    StringBuilder sb = new StringBuilder();
                    sb.append(Shell.kv("CPU 核数", Runtime.getRuntime().availableProcessors()));
                    sb.append(Shell.kv("/proc/cpuinfo 首行", readFirstLine("/proc/cpuinfo")));
                    sb.append("\n/proc/stat:\n").append(readFirstLine("/proc/stat"));
                    return sb.toString();
                }
                case "storage": {
                    StringBuilder sb = new StringBuilder();
                    sb.append("── 内部存储 ──\n").append(statFs(
                            Environment.getDataDirectory()));
                    sb.append("── 外部存储 ──\n").append(statFs(
                            Environment.getExternalStorageDirectory()));
                    sb.append("── 缓存目录 ──\n").append(statFs(
                            sh.context().getCacheDir()));
                    return sb.toString();
                }
                case "proc": {
                    String path = Shell.need(argv, 1, usage());
                    String content = readAll(path, 40);
                    return content == null ? "✘ 读不到: " + path : content;
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        private static String statFs(java.io.File dir) {
            if (dir == null) return "（不可用）\n";
            try {
                StatFs sf = new StatFs(dir.getPath());
                long total = sf.getTotalBytes();
                long free = sf.getAvailableBytes();
                return String.format("  路径  %s\n  总容量 %.2f GB\n  可用   %.2f GB\n  已用   %.0f%%\n",
                        dir, total / 1073741824.0, free / 1073741824.0,
                        total > 0 ? (total - free) * 100.0 / total : 0);
            } catch (Throwable t) {
                return "  读取失败: " + t.getMessage() + "\n";
            }
        }

        private static String readFirstLine(String path) {
            try (BufferedReader r = new BufferedReader(new FileReader(path))) {
                String l = r.readLine();
                return l == null ? "(空)" : l;
            } catch (Throwable t) {
                return "读不到（" + t.getClass().getSimpleName() + "）";
            }
        }

        /** 最多读 40 行，避免 /proc 里的大文件把输出刷爆 */
        private static String readAll(String path, int maxLines) {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new FileReader(path))) {
                String l;
                int n = 0;
                while ((l = r.readLine()) != null && n < maxLines) {
                    sb.append(l).append("\n");
                    n++;
                }
                return sb.toString();
            } catch (Throwable t) {
                return null;
            }
        }
    }

    private CmdsProbe() {
    }
}
