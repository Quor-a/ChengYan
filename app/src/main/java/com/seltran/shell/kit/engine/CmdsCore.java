package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import com.seltran.shell.kit.Fwk;
import com.seltran.shell.kit.HiddenApi;
import com.seltran.shell.kit.Result;
import com.seltran.shell.kit.SettingsKeys;
import com.seltran.shell.kit.SysProps;
import com.seltran.shell.kit.SysServices;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 核心命令组：系统信息与服务总线的直接访问。
 *
 * 这组命令是整个 shell 里最有研究价值的部分——
 * 它们不依赖任何"能不能成功"，而是把系统内部状态原样暴露出来。
 */
public final class CmdsCore {

    public static void register(Shell sh) {
        sh.register(new CmdSysprop());
        sh.register(new CmdSettings());
        sh.register(new CmdService());
        sh.register(new CmdBinder());
        sh.register(new CmdDumpsys());
        sh.register(new CmdHidden());
        sh.register(new CmdSysinfo());
        sh.register(new CmdEcho());
        sh.register(new CmdReflect());
        sh.register(new CmdProvider());
        sh.register(new CmdIntent());
        sh.register(new CmdSurvey());
        sh.register(new CmdKeys());
        sh.register(new CmdHelp());
        sh.register(new CmdClear());
        sh.register(new CmdHistory());
        sh.register(new CmdShellUid());
        sh.register(new CmdAdbWifi());
    }

    // ==================================================================
    //  sysprop — 系统属性
    // ==================================================================

    static class CmdSysprop implements Shell.Command {
        public String name() { return "sysprop"; }
        public String desc() { return "读写系统属性（getprop/setprop 的直连版）"; }
        public String usage() {
            return "sysprop get <key>\n"
                 + "sysprop get <key> <默认值>\n"
                 + "sysprop set <key> <value>      写属性，并自动回读校验\n"
                 + "sysprop list                   常用属性快照\n"
                 + "sysprop find <前缀>             搜索属性（含 .prop 文件全量清单）\n"
                 + "\n"
                 + "全量枚举请改用 propscan —— 它读 /system/build.prop 等文件\n"
                 + "拿到全部属性名，再用 API 取运行时值，绕开了无遍历接口的限制。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            switch (sub) {
                case "get": {
                    String key = Shell.need(argv, 1, usage());
                    String def = argv.length > 2 ? argv[2] : "";
                    return SysProps.get(key, def);
                }
                case "set": {
                    String key = Shell.need(argv, 1, usage());
                    String val = Shell.need(argv, 2, usage());
                    boolean ok = SysProps.setAndVerify(key, val);
                    return ok ? "✔ 写入成功: " + key + "=" + val
                              : "✘ 写入未生效（回读=" + SysProps.get(key, "(空)") + "）\n"
                              + "  原因：Android 8.0+ property_service 有 SELinux 白名单，\n"
                              + "        普通 App 写属性基本会被静默拒绝。ro. 开头任何进程都改不了。";
                }
                case "list":
                    return SysProps.dumpSnapshot()
                         + "\n注：这里只列常用键。全量枚举用 propscan ——\n"
                         + "    它从 .prop 文件解析属性名，再用 API 取运行时值。";
                case "find": {
                    String prefix = Shell.need(argv, 1, usage());
                    // 内置键表 + .prop 文件解析出的全量清单，合并去重
                    java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
                    Collections.addAll(all, allKnownKeys());
                    all.addAll(PropFiles.parseAll().keySet());
                    List<String> hit = SysProps.withPrefix(prefix,
                            all.toArray(new String[0]));
                    if (hit.isEmpty()) return "无匹配（没有以 " + prefix + " 开头的）";
                    StringBuilder sb = new StringBuilder(
                            "匹配 " + hit.size() + " 个:\n");
                    int n = 0;
                    for (String k : hit) {
                        if (n++ >= 40) {
                            sb.append("  … 其余 ").append(hit.size() - n + 1).append(" 个\n");
                            break;
                        }
                        sb.append(Shell.kv(k, SysProps.get(k, "(未设置)")));
                    }
                    return sb.toString();
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub + "\n用法:\n" + usage());
            }
        }

        /** 内置常用属性键表，供 find / list 使用 */
        private static String[] allKnownKeys() {
            java.lang.reflect.Field[] fs = SysProps.Key.class.getDeclaredFields();
            String[] out = new String[fs.length];
            try {
                for (int i = 0; i < fs.length; i++) {
                    fs[i].setAccessible(true);
                    out[i] = (String) fs[i].get(null);
                }
            } catch (Throwable t) {
                return new String[0];
            }
            return out;
        }
    }

    // ==================================================================
    //  settings — 三张设置表
    // ==================================================================

    static class CmdSettings implements Shell.Command {
        public String name() { return "settings"; }
        public String desc() { return "读写 Global / Secure / System 三张设置表"; }
        public String usage() {
            return "settings get <global|secure|system> <key>\n"
                 + "settings put <global|secure|system> <key> <value>\n"
                 + "settings list <global|secure|system>      列出该表当前所有键值\n"
                 + "settings keys <global|secure|system>      列出 AOSP 定义的常量名\n"
                 + "settings snapshot                         关键设置快照";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            if (sub.equals("snapshot")) return sh.settings().dumpSnapshot();
            if (sub.equals("keys")) {
                String table = Shell.need(argv, 1, usage());
                return listConstantNames(table);
            }

            String table = Shell.need(argv, 1, usage());
            if (sub.equals("list")) return listTable(sh, table);

            String key = Shell.need(argv, 2, usage());

            if (sub.equals("get")) {
                String v = String.valueOf(read(sh, table, key));
                // 迁移提示：这个键可能已经不在本表了，框架会转去别的表读。
                // 不提示的话，用户会以为是本表有值。
                String to = MovedKeys.movedTo(key, table);
                if (to != null && !to.equals(table)) {
                    return v + "\n\n  ⚠ 该键已从 " + table + " 迁往 " + to + " 表。\n"
                         + "  上面读到的值是框架转去 " + to + " 表读来的，"
                         + "不代表 " + table + " 表里真有它。";
                }
                // ANDROID_ID 是个特例：普通 App 读到的不是设备级 ID
                if ("secure".equals(table) && "android_id".equals(key)) {
                    return v + "\n\n  ⚠ 这个值不是设备级 ANDROID_ID。\n"
                         + "  官方逻辑: uid ≥ 10000 的调用者读 ANDROID_ID 时，\n"
                         + "  实际读的是 SSAID 表里以本 uid 为键的条目（App 专属）。\n"
                         + "  卸载重装会变，别的 App 读到的也不一样。\n"
                         + "  详情: ssaid";
                }
                return v;
            }
            if (sub.equals("put")) {
                String val = Shell.need(argv, 3, usage());
                boolean ok = write(sh, table, key, val);
                if (ok) {
                    String to = MovedKeys.movedTo(key, table);
                    if (to != null && !to.equals(table)) {
                        return "✔ " + table + "." + key + " = " + val + "\n\n"
                             + "  ⚠ 该键已迁往 " + to + " 表，写入可能被框架转去 "
                             + to + "，\n  用 snap 比对时 " + table + " 表可能看不到变化。";
                    }
                    return "✔ " + table + "." + key + " = " + val;
                }
                return "✘ 写入被拒\n"
                     + "  system 表需要 WRITE_SETTINGS（AppOps，用户手动开或 adb grant）\n"
                     + "  secure/global 表需要 WRITE_SECURE_SETTINGS（signature 级）\n"
                     + "  注：写 global 的 airplane_mode_on 等还需额外发广播才能生效。";
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        private static String read(Shell sh, String table, String key) {
            String v;
            switch (table) {
                case "global": v = sh.settings().getGlobal(key); break;
                case "secure": v = sh.settings().getSecure(key); break;
                case "system": v = sh.settings().getSystem(key); break;
                default: throw new Shell.CmdException("表名必须是 global/secure/system，收到: " + table);
            }
            // 读不到时补充 @Readable 提示。很多"读不到"不是权限问题，
            // 是这个键没标 @Readable（Android 12+ 的门槛）。
            if (v == null || v.isEmpty()) {
                String cls = table.substring(0, 1).toUpperCase() + table.substring(1);
                int mx = ReadableKeys.maxSdkOf(cls, key);
                int all = ReadableKeys.totalOf(cls);
                if (mx < 0 && all > 0) {
                    return String.valueOf(v) + "\n\n  ⚠ 该键没有 @Readable 注解。\n"
                         + "  Android 12+ 上，没标 @Readable 的 Settings 键\n"
                         + "  普通 App 读会抛 SecurityException —— 这多半就是原因。\n"
                         + "  确认: readable " + key;
                }
            }
            return v;
        }

        private static boolean write(Shell sh, String table, String key, String val) {
            switch (table) {
                case "global": return sh.settings().putGlobal(key, val);
                case "secure": return sh.settings().putSecure(key, val);
                case "system": return sh.settings().putSystem(key, val);
                default: throw new Shell.CmdException("表名必须是 global/secure/system，收到: " + table);
            }
        }

        /** 通过 ContentResolver 直接查表，能看到当前实际落库的所有键 */
        private static String listTable(Shell sh, String table) {
            Uri uri;
            switch (table) {
                case "global": uri = android.provider.Settings.Global.CONTENT_URI; break;
                case "secure": uri = android.provider.Settings.Secure.CONTENT_URI; break;
                case "system": uri = android.provider.Settings.System.CONTENT_URI; break;
                default: throw new Shell.CmdException("表名必须是 global/secure/system");
            }
            ContentResolver cr = sh.context().getContentResolver();
            StringBuilder sb = new StringBuilder();
            try (Cursor c = cr.query(uri, null, null, null, null)) {
                if (c == null) return "查询返回 null（该表可能不允许 query）";
                sb.append("── ").append(table).append(" 表，共 ").append(c.getCount())
                  .append(" 条 ──\n");
                int iName = c.getColumnIndex("name");
                int iVal = c.getColumnIndex("value");
                if (iName < 0 || iVal < 0) return "游标里没有 name/value 列";
                while (c.moveToNext()) {
                    String n = c.getString(iName);
                    String v = c.getString(iVal);
                    if (v != null && v.length() > 60) v = v.substring(0, 60) + "…";
                    sb.append(String.format("%-46s = %s%n", n, v));
                }
            } catch (Throwable t) {
                return "查询失败: " + t;
            }
            return sb.toString();
        }

        private static String listConstantNames(String table) {
            Class<?> kls;
            switch (table) {
                case "global": kls = SettingsKeys.Global.class; break;
                case "secure": kls = SettingsKeys.Secure.class; break;
                case "system": kls = SettingsKeys.System.class; break;
                default: throw new Shell.CmdException("表名必须是 global/secure/system");
            }
            List<String> names = new ArrayList<>();
            for (java.lang.reflect.Field f : kls.getDeclaredFields()) {
                names.add(f.getName());
            }
            Collections.sort(names);
            StringBuilder sb = new StringBuilder();
            sb.append("── ").append(table).append(" 常量（AOSP 定义，共 ").append(names.size())
              .append(" 个）──\n");
            for (int i = 0; i < names.size(); i++) {
                sb.append(String.format("%-46s", names.get(i)));
                if ((i + 1) % 2 == 0) sb.append("\n");
            }
            return sb.toString();
        }
    }

    // ==================================================================
    //  service — 系统服务总线
    // ==================================================================

    static class CmdService implements Shell.Command {
        public String name() { return "service"; }
        public String desc() { return "列出/查询 servicemanager 上注册的所有服务"; }
        public String usage() {
            return "service list                   列出全部已注册服务\n"
                 + "service check <name>            检查某个服务是否可用\n"
                 + "service find <关键字>            按关键字搜索服务名\n"
                 + "service count                   服务总数";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            List<String> all = SysServices.listServices();
            switch (sub) {
                case "list": {
                    StringBuilder sb = new StringBuilder();
                    sb.append("共 ").append(all.size()).append(" 个服务:\n");
                    for (String s : all) sb.append("  ").append(s).append("\n");
                    return sb.toString();
                }
                case "count":
                    return String.valueOf(all.size());
                case "find": {
                    String kw = Shell.need(argv, 1, usage()).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    int n = 0;
                    for (String s : all) {
                        if (s.toLowerCase().contains(kw)) {
                            sb.append("  ").append(s).append("\n");
                            n++;
                        }
                    }
                    return n == 0 ? "无匹配: " + kw : sb.insert(0, "匹配 " + n + " 个:\n").toString();
                }
                case "check": {
                    String name = Shell.need(argv, 1, usage());
                    IBinder b = SysServices.getService(name);
                    return b == null ? "✘ " + name + " 不可用（未注册或无权获取）"
                                     : "✔ " + name + " 可用，Binder=" + b;
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  binder — 直接 transact（本 shell 的杀手锏）
    // ==================================================================

    /** 服务名 → AIDL 接口名（用于查事务码） */
    static final Map<String, String> IFACE = new HashMap<>();
    /** 服务名 → AIDL 接口描述符（writeInterfaceToken 用） */
    static final Map<String, String> DESC = new HashMap<>();
    static {
        buildServiceMaps();
    }

    /** 服务名 → AIDL 接口名；未收录返回 null */
    public static String ifaceOf(String service) {
        return IFACE.get(service);
    }

    /** 服务名 → 接口描述符；未收录返回 null */
    public static String descOf(String service) {
        return DESC.get(service);
    }

    private static void buildServiceMaps() {
        IFACE.put("power", "IPowerManager");
        DESC.put("power", "android.os.IPowerManager");
        IFACE.put("activity", "IActivityManager");
        DESC.put("activity", "android.app.IActivityManager");
        IFACE.put("package", "IPackageManager");
        DESC.put("package", "android.content.pm.IPackageManager");
        IFACE.put("window", "IWindowManager");
        DESC.put("window", "android.view.IWindowManager");
        IFACE.put("input", "IInputManager");
        DESC.put("input", "android.hardware.input.IInputManager");
        IFACE.put("statusbar", "IStatusBarService");
        DESC.put("statusbar", "com.android.internal.statusbar.IStatusBarService");
        IFACE.put("phone", "ITelephony");
        DESC.put("phone", "com.android.internal.telephony.ITelephony");
        IFACE.put("audio", "IAudioService");
        DESC.put("audio", "android.media.IAudioService");
        IFACE.put("user", "IUserManager");
        DESC.put("user", "android.os.IUserManager");
        IFACE.put("usagestats", "IUsageStatsManager");
        DESC.put("usagestats", "android.app.usage.IUsageStatsManager");
        IFACE.put("device_policy", "IDevicePolicyManager");
        DESC.put("device_policy", "android.app.admin.IDevicePolicyManager");
        IFACE.put("package_installer", "IPackageInstaller");
        DESC.put("package_installer", "android.content.pm.IPackageInstaller");
        IFACE.put("device_state", "IDeviceStateManager");
        DESC.put("device_state", "android.hardware.devicestate.IDeviceStateManager");
        IFACE.put("lights", "ILightsManager");
        DESC.put("lights", "android.hardware.lights.ILightsManager");
        IFACE.put("game", "IGameManagerService");
        DESC.put("game", "android.app.IGameManagerService");
        // Context.VOICE_INTERACTION_MANAGER_SERVICE；VoiceInteractionManagerService 用它发布
        IFACE.put("voiceinteraction", "IVoiceInteractionService");
        DESC.put("voiceinteraction", "android.service.voice.IVoiceInteractionService");
        IFACE.put("shortcut", "IShortcutService");
        DESC.put("shortcut", "android.content.pm.IShortcutService");
        IFACE.put("slice", "ISliceManager");
        DESC.put("slice", "android.app.slice.ISliceManager");
        IFACE.put("backup", "IBackupManager");
        DESC.put("backup", "android.app.backup.IBackupManager");
        IFACE.put("autofill", "IAutoFillManager");
        DESC.put("autofill", "android.view.autofill.IAutoFillManager");
        IFACE.put("rollback", "IRollbackManager");
        DESC.put("rollback", "android.content.rollback.IRollbackManager");
        IFACE.put("uri_grants", "IUriGrantsManager");
        DESC.put("uri_grants", "android.app.IUriGrantsManager");
        IFACE.put("time_detector", "ITimeDetectorService");
        DESC.put("time_detector", "android.app.timedetector.ITimeDetectorService");
        IFACE.put("timezone_detector", "ITimeZoneDetectorService");
        DESC.put("timezone_detector", "android.app.timezonedetector.ITimeZoneDetectorService");
        IFACE.put("dynamic_system", "IDynamicSystemService");
        DESC.put("dynamic_system", "android.os.image.IDynamicSystemService");
        IFACE.put("batterystats", "IBatteryStats");
        DESC.put("batterystats", "com.android.internal.app.IBatteryStats");
        IFACE.put("fingerprint", "IFingerprintService");
        DESC.put("fingerprint", "android.hardware.fingerprint.IFingerprintService");
        IFACE.put("biometric", "IBiometricService");
        DESC.put("biometric", "android.hardware.biometrics.IBiometricService");
        IFACE.put("sensor_privacy", "ISensorPrivacyManager");
        DESC.put("sensor_privacy", "android.hardware.ISensorPrivacyManager");
        // device_config 是 SettingsProvider 额外注册的**独立 Binder 服务**
        // （SettingsProvider.java:436），实现 onShellCommand，走 cmd 路径。
        // 它没有 AIDL 接口，所以不在事务码表里 —— 用 `cmd device_config ...`。
        IFACE.put("device_config", "DeviceConfigService");
        DESC.put("device_config", "com.android.providers.settings.DeviceConfigService");
        // mount 是 IStorageManager 在 ServiceManager 里注册的名字
        // （老式 AIDL，事务码写死不连续 —— 见 TransactionCodes 注释）
        IFACE.put("mount", "IStorageManager");
        DESC.put("mount", "android.os.storage.IStorageManager");
        // Context.VR_SERVICE；VrManagerService 用 publishBinderService(Context.VR_SERVICE, ...)
        IFACE.put("vrmanager", "IVrManager");
        DESC.put("vrmanager", "android.service.vr.IVrManager");
        IFACE.put("search", "ISearchManager");
        DESC.put("search", "android.app.ISearchManager");
        IFACE.put("display", "IDisplayManager");
        DESC.put("display", "android.hardware.display.IDisplayManager");
        IFACE.put("uimode", "IUiModeManager");
        DESC.put("uimode", "android.app.IUiModeManager");
        IFACE.put("appops", "IAppOpsService");
        DESC.put("appops", "com.android.internal.app.IAppOpsService");
        IFACE.put("network_management", "INetworkManagementService");
        DESC.put("network_management", "android.os.INetworkManagementService");
        IFACE.put("activity_task", "IActivityTaskManager");
        DESC.put("activity_task", "android.app.IActivityTaskManager");
        IFACE.put("clipboard", "IClipboard");
        DESC.put("clipboard", "android.content.IClipboard");
        IFACE.put("dropbox", "IDropBoxManagerService");
        DESC.put("dropbox", "com.android.internal.os.IDropBoxManagerService");

        // ── 以下 12 个是 TransactionCodes 已收录、但此前没有服务名映射的 ──
        // 补上后 binder call / sig / iface 都能直接用服务名访问，
        // 不必记住接口类名。全限定名从各自 AIDL 的 package 行读取。
        IFACE.put("location", "ILocationManager");   // 位置服务
        DESC.put("location", "android.location.ILocationManager");
        IFACE.put("notification", "INotificationManager");   // 通知服务
        DESC.put("notification", "android.app.INotificationManager");
        // Context.THERMAL_SERVICE；ThermalManagerService 用 publishBinderService(Context.THERMAL_SERVICE, ...)
        IFACE.put("thermalservice", "IThermalService");   // 温度服务
        DESC.put("thermalservice", "android.os.IThermalService");
        IFACE.put("vibrator", "IVibratorManagerService");   // 振动服务
        DESC.put("vibrator", "android.os.IVibratorManagerService");
        IFACE.put("usb", "IUsbManager");   // USB 服务
        DESC.put("usb", "android.hardware.usb.IUsbManager");
        IFACE.put("wallpaper", "IWallpaperManager");   // 壁纸服务
        DESC.put("wallpaper", "android.app.IWallpaperManager");
        IFACE.put("permission", "IPermissionController");   // 权限控制器
        DESC.put("permission", "android.os.IPermissionController");
        IFACE.put("cachequota", "ICacheQuotaService");   // 缓存配额
        DESC.put("cachequota", "android.app.usage.ICacheQuotaService");
        IFACE.put("prediction", "IPredictionManager");   // 预测服务
        DESC.put("prediction", "android.app.prediction.IPredictionManager");
        IFACE.put("apptask", "IAppTask");   // 应用任务
        DESC.put("apptask", "android.app.IAppTask");
        IFACE.put("uidobs", "IUidObserver");   // UID 观察者
        DESC.put("uidobs", "android.app.IUidObserver");
        IFACE.put("instrwatch", "IInstrumentationWatcher");   // 插桩监视器
        DESC.put("instrwatch", "android.app.IInstrumentationWatcher");

        // ── 本轮新增的 3 个 AIDL ──
        IFACE.put("accessibility", "IAccessibilityManager");   // 无障碍服务
        DESC.put("accessibility", "android.view.accessibility.IAccessibilityManager");
        IFACE.put("activity_client", "IActivityClientController");   // Activity 客户端控制器
        DESC.put("activity_client", "android.app.IActivityClientController");
        IFACE.put("installer_session", "IPackageInstallerSession");   // 安装会话
        DESC.put("installer_session", "android.content.pm.IPackageInstallerSession");
    }

    static class CmdBinder implements Shell.Command {
        public String name() { return "binder"; }
        public String desc() { return "手写 Parcel 直接调任意服务任意方法（唯一不依赖反射的路径）"; }
        public String usage() {
            return "binder call <服务名> <方法名|事务码> [参数…]\n"
                 + "binder methods <服务名>              列出该服务全部方法及事务码\n"
                 + "binder ifaces                        列出已收录事务码表的接口\n"
                 + "binder desc <服务名>                 显示该服务的 AIDL 描述符\n"
                 + "\n"
                 + "参数编码（按 AIDL 声明顺序写）:\n"
                 + ArgTypes.help() + "\n"
                 + "  裸数字默认按 int，非数字默认按 String\n"
                 + "\n"
                 + "例:\n"
                 + "  binder call power reboot b:0 s: b:0\n"
                 + "      → 自动查到 reboot 事务码 52，等价于\n"
                 + "  binder call power 52 b:0 s: b:0\n"
                 + "  binder call activity forceStopPackage s:com.xxx i:0\n"
                 + "\n"
                 + "事务码来自 aosp-sources 里的官方 AIDL，由\n"
                 + "tools/gen_transaction_codes.py 自动生成，共 50 个接口 3236 个方法。\n"
                 + "这条路径不经过反射，因此不受 hidden API 限制影响。\n"
                 + "服务端仍按 UID 校验权限，被拒会显示 SecurityException。";
        }


        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());

            if (sub.equals("ifaces")) {
                StringBuilder sb = new StringBuilder("已收录事务码表的接口:\n");
                for (String s : TransactionCodes.interfaces()) {
                    sb.append(String.format("  %-24s %4d 个方法%n",
                            s, TransactionCodes.table(s).size()));
                }
                return sb.toString();
            }

            String svc = Shell.need(argv, 1, usage());
            String iface = IFACE.get(svc);

            if (sub.equals("desc")) {
                String d = DESC.get(svc);
                return d == null ? "未收录该服务的描述符: " + svc
                                 : "descriptor = " + d + "\n接口名   = "
                                   + (iface == null ? "(未知)" : iface);
            }

            if (sub.equals("methods")) {
                if (iface == null) {
                    return "该服务没有收录事务码表: " + svc
                         + "\n已收录: " + IFACE.keySet();
                }
                Map<String, Integer> tbl = TransactionCodes.table(iface);
                StringBuilder sb = new StringBuilder();
                sb.append("── ").append(iface).append("（").append(svc)
                  .append("），共 ").append(tbl.size()).append(" 个方法 ──\n");
                sb.append(String.format("%-6s %-42s %s%n", "码", "方法", "参数数"));
                for (Map.Entry<String, Integer> e : tbl.entrySet()) {
                    sb.append(String.format("%-6d %-42s %d%n",
                            e.getValue(), e.getKey(),
                            TransactionCodes.argCount(iface, e.getKey())));
                }
                return sb.toString();
            }

            if (!sub.equals("call")) {
                throw new Shell.CmdException("未知子命令: " + sub + "\n用法:\n" + usage());
            }

            String methodOrCode = Shell.need(argv, 2, usage());
            int code;
            int expectArgs = -1;

            if (isNumericCode(methodOrCode)) {
                code = parseCode(methodOrCode);
            } else {
                if (iface == null) {
                    return "✘ 服务 " + svc + " 没有收录事务码表，无法按方法名调用。\n"
                         + "  请改用事务码，或先跑: binder methods " + svc;
                }
                code = TransactionCodes.code(iface, methodOrCode);
                if (code < 0) {
                    return "✘ " + iface + " 里没有方法 " + methodOrCode + "\n"
                         + "  用 binder methods " + svc + " 看看有哪些方法。";
                }
                expectArgs = TransactionCodes.argCount(iface, methodOrCode);
            }

            int given = argv.length - 3;
            if (expectArgs >= 0 && given != expectArgs) {
                return "✘ 参数个数不符: " + methodOrCode + " 需要 " + expectArgs
                     + " 个，你给了 " + given + " 个\n"
                     + "  （参数个数来自官方 AIDL 声明）";
            }

            IBinder binder = SysServices.getService(svc);
            if (binder == null) {
                return "✘ 拿不到服务: " + svc + "\n  用 service list 看实际注册名。";
            }

            String descriptor = DESC.get(svc);
            if (descriptor == null) descriptor = svc;

            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(descriptor);
                for (int i = 3; i < argv.length; i++) {
                    writeArg(data, argv[i]);
                }
                boolean ok = binder.transact(code, data, reply, 0);
                if (!ok) {
                    return "✘ transact 返回 false\n"
                         + "  可能是事务码 " + code + " 不存在，或服务已拒绝该次调用。";
                }
                reply.readException();

                StringBuilder sb = new StringBuilder();
                sb.append("✔ transact 成功\n");
                sb.append("  服务   : ").append(svc).append("\n");
                if (iface != null && !isNumericCode(methodOrCode)) {
                    sb.append("  方法   : ").append(methodOrCode)
                      .append("（事务码 ").append(code).append("）\n");
                } else {
                    sb.append("  事务码 : ").append(code).append("\n");
                }
                sb.append("  描述符 : ").append(descriptor).append("\n");
                sb.append("  返回   : ").append(reply.dataSize()).append(" 字节\n");

                int pos = reply.dataPosition();

                // 已知返回类型时直接解码，不再靠猜。
                // MethodSigs 里存了从 AIDL 抽出的真实返回类型（i/l/f/d/s/b/v/o），
                // 所以这里能一步读对；读出来就不用再去 parcel read 手动解剖了。
                String retCode = (iface != null && !isNumericCode(methodOrCode))
                        ? MethodSigs.ret(iface, methodOrCode) : null;
                if ("v".equals(retCode)) {
                    sb.append("  返回值 : 无（AIDL 声明为 void）\n");
                }
                if (retCode != null && !retCode.equals("o") && !retCode.equals("v")) {
                    String decoded = decodeByType(reply, pos, retCode);
                    if (decoded != null) {
                        sb.append("  返回值 : ").append(decoded)
                          .append("   (").append(typeName(retCode)).append(")\n");
                    }
                }

                try {
                    reply.setDataPosition(pos);
                    sb.append("  按 int  读: ").append(reply.readInt()).append("\n");
                } catch (Throwable ignored) { }
                try {
                    reply.setDataPosition(pos);
                    String s = reply.readString();
                    if (s != null) sb.append("  按 String 读: ").append(s).append("\n");
                } catch (Throwable ignored) { }
                // 把原始字节也给出来，方便喂给 parcel read 做完整解剖
                try {
                    reply.setDataPosition(pos);
                    byte[] raw = reply.marshall();
                    if (raw.length > 0) {
                        StringBuilder hex = new StringBuilder();
                        int n = Math.min(raw.length, 96);
                        for (int i = 0; i < n; i++) hex.append(String.format("%02x", raw[i]));
                        sb.append("\n  原始字节(").append(raw.length).append("): ").append(hex);
                        if (raw.length > n) sb.append("…");
                        sb.append("\n  看不懂返回值就: parcel read <上面这串 hex>");
                    }
                } catch (Throwable ignored) { }
                return sb.toString();
            } catch (Throwable t) {
                Throwable root = t;
                while (root.getCause() != null) root = root.getCause();
                String msg = root.getMessage() == null ? "" : root.getMessage();
                StringBuilder sb = new StringBuilder();
                sb.append("✘ ").append(root.getClass().getSimpleName())
                  .append(": ").append(msg).append("\n");
                if (root instanceof SecurityException) {
                    sb.append("  → 服务端按 UID 拒绝了这次调用。\n")
                      .append("  → 该方法是 signature/privileged 权限，普通 App 拿不到。");
                }
                return sb.toString();
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        /**
         * 按已知类型码解码 reply。失败返回 null（交给后面的猜测逻辑）。
         *
         * 数组类型也要解：AIDL 里 int[]/String[]/long[] 返回值很常见
         * （比如 getPidsForCommands 返回 int[]）。实际出现的返回码有
         * i l f d s b 及其数组形式 i[] l[] f[] s[] b[]，
         * 全部覆盖；只有 o（复杂 Parcelable）和 v（void）交给后面处理。
         */
        private static String decodeByType(Parcel reply, int pos, String code) {
            try {
                reply.setDataPosition(pos);
                switch (code) {
                    case "i": return String.valueOf(reply.readInt());
                    case "l": return String.valueOf(reply.readLong());
                    case "f": return String.valueOf(reply.readFloat());
                    case "d": return String.valueOf(reply.readDouble());
                    case "s": return reply.readString();
                    case "b": return reply.readInt() != 0 ? "true" : "false";
                    case "i[]": return java.util.Arrays.toString(reply.createIntArray());
                    case "l[]": return java.util.Arrays.toString(reply.createLongArray());
                    case "f[]": return java.util.Arrays.toString(reply.createFloatArray());
                    case "s[]": return java.util.Arrays.toString(reply.createStringArray());
                    case "b[]": return java.util.Arrays.toString(reply.createBooleanArray());
                    default: return null;
                }
            } catch (Throwable t) {
                return null;
            }
        }

        private static String typeName(String code) {
            switch (code) {
                case "i": return "int";
                case "l": return "long";
                case "f": return "float";
                case "d": return "double";
                case "s": return "String";
                case "b": return "boolean";
                case "i[]": return "int[]";
                case "l[]": return "long[]";
                case "f[]": return "float[]";
                case "s[]": return "String[]";
                case "b[]": return "boolean[]";
                case "v": return "void";
                default: return "复杂类型";
            }
        }

        private static boolean isNumericCode(String s) {
            if (s.isEmpty()) return false;
            String t = s.toLowerCase().startsWith("0x") ? s.substring(2) : s;
            if (t.isEmpty()) return false;
            for (int i = 0; i < t.length(); i++) {
                if (!Character.isDigit(t.charAt(i))) return false;
            }
            return true;
        }

        private static int parseCode(String s) {
            return s.toLowerCase().startsWith("0x")
                    ? Integer.parseInt(s.substring(2), 16)
                    : Integer.parseInt(s);
        }

        private static void writeArg(Parcel data, String spec) {
            ArgTypes.write(data, spec);
        }

    }

    // ==================================================================
    //  dumpsys — 直接对 Binder 发 dump 指令
    // ==================================================================

    static class CmdDumpsys implements Shell.Command {
        public String name() { return "dumpsys"; }
        public String desc() { return "dump 任意服务状态（等价于 adb shell dumpsys）"; }
        public String usage() {
            return "dumpsys <服务名> [参数…]\n"
                 + "\n"
                 + "原理：向 Binder 发 DUMP_TRANSACTION(0x5f444d50)，\n"
                 + "      把一个 pipe 的写端塞进 Parcel，再从读端把服务输出读回来。\n"
                 + "      完全不走 Runtime.exec，因此不需要 shell 权限。\n"
                 + "\n"
                 + "服务名解析（本机实测踩过坑，特意做了容错）:\n"
                 + "  · servicemanager 的名字**大小写敏感**，surfaceflinger ≠ SurfaceFlinger\n"
                 + "  · 名字不对时自动尝试：忽略大小写 → 别名表 → 唯一模糊匹配\n"
                 + "    （如 battery → batteryproperties，会在输出首行注明替换）\n"
                 + "  · 仍拿不到 → 有提权通道就自动改用 shell 通道（等同 adb shell dumpsys），\n"
                 + "    没有通道才输出「服务名错 / 客户端取句柄失败」的判定报告\n"
                 + "\n"
                 + "常见服务名: activity package window power alarm display audio wifi\n"
                 + "            battery batteryproperties batterystats sensorservice\n"
                 + "            SurfaceFlinger input_method notification mount user\n"
                 + "不确定有哪些: service list | grep 关键字";
        }

        private static final int DUMP_TRANSACTION = 0x5f444d50; // '_DMP'

        public String exec(String[] argv, Shell sh) {
            String svc = Shell.need(argv, 0, usage());
            String[] args = new String[Math.max(0, argv.length - 1)];
            System.arraycopy(argv, 1, args, 0, args.length);

            // ── 服务名解析（本项目补的）────────────────────────────────
            // 旧实现只有 SysServices.getService(svc) 一次调用，名字一不对就只吐
            // 「✘ 拿不到服务: battery」——三种情况看起来完全一样：
            //   ① 本机没注册这个名字  ② 大小写敲错  ③ 客户端取句柄失败
            // 现在先走解析（精确→忽略大小写→别名→唯一模糊），再走 shell 通道兜底，
            // 最后才给可判定报告。实测 `dumpsys battery` 挂在这条上。
            com.seltran.shell.kit.SvcNames.Hit hit = com.seltran.shell.kit.SvcNames.resolve(svc);
            if (hit == null) {
                String viaShell = com.seltran.shell.kit.SvcNames.dumpsysViaChannel(svc, args);
                if (viaShell != null) {
                    return "（进程内拿不到服务 " + svc + "，已改用 shell 通道执行，"
                         + "输出等同 adb shell dumpsys " + svc + "）\n"
                         + truncate(viaShell);
                }
                return com.seltran.shell.kit.SvcNames.diagnose(svc);
            }

            // 按服务名给超时档位：activity/package/meminfo 这类大服务本来就要
            // 几十秒，一刀切的小超时会把正常结果判成失败。
            int timeoutMs = PipeTransact.timeoutFor(hit.name);
            long t0 = android.os.SystemClock.elapsedRealtime();
            String out = PipeTransact.dump(hit.binder, args, timeoutMs);
            long cost = android.os.SystemClock.elapsedRealtime() - t0;
            StringBuilder pre = new StringBuilder();
            if (hit.note != null) pre.append("（").append(hit.note).append("）\n");

            if (out != null && out.startsWith("✘ 超时")) {
                // 超时分支：慢和卡死要分开说，别让用户以为命令坏了
                return pre + out
                     + "\n  本次等待上限 " + (timeoutMs / 1000) + " 秒。\n"
                     + "  · 慢而不是死：先用 exec dumpsys " + hit.name + " 走 shell 通道，它不受本限制\n"
                     + "  · 想看某一部分而不是全量：加子命令缩小范围，如 dumpsys " + hit.name + " top\n";
            }

            if (out == null || out.isEmpty()) {
                return pre
                     + "（该服务没有输出内容，耗时 " + cost + "ms）\n"
                     + "  两种可能，别混：\n"
                     + "   · 服务端按 uid 拒了 dump（需要 android.permission.DUMP）\n"
                     + "     → 用 exec dumpsys " + hit.name + " 以 shell 身份做同一件事\n"
                     + "   · 这个服务本身就没实现 dump()（如纯 HAL/只读注册器）\n"
                     + "  权限被拒时正常会回 SecurityException，没回异常就是第二种。";
            }
            if (out.startsWith("✘")) {
                // SecurityException 之类：如实转述，并给出可执行的下一步
                return pre + out
                     + "\n  这是 uid 被拒，不是命令坏了。改走提权通道：\n"
                     + "    exec dumpsys " + hit.name;
            }
            // 慢命令如实报耗时，用户才知道「慢」是这台机器的常态还是异常
            String body = truncate(out);
            if (cost >= 3000) {
                pre.append("（耗时 ").append(cost).append("ms，该服务 dump 本身就慢，不是卡住）\n");
            }
            return pre + body;
        }

        private static String truncate(String out) {
            if (out.length() > 8000) {
                return out.substring(0, 8000) + "\n… 已截断（共 " + out.length() + " 字符）";
            }
            return out;
        }
    }

    // ==================================================================
    //  hidden — 隐藏 API 状态
    // ==================================================================

    static class CmdHidden implements Shell.Command {
        public String name() { return "hidden"; }
        public String desc() { return "查看/重试隐藏 API 限制的解除状态"; }
        public String usage() {
            return "hidden status    查看当前解除状态\n"
                 + "hidden retry     重置并重新尝试解除\n"
                 + "hidden test      ★ 实测：解除到底生效没有（不看状态看事实）";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            if (sub.equals("retry")) {
                HiddenApi.reset();
                HiddenApi.bypass();
            }
            if (sub.equals("test")) {
                return empiricalTest(sh);
            }
            StringBuilder sb = new StringBuilder();
            sb.append(Shell.kv("隐藏API已解除", HiddenApi.isBypassed()));
            sb.append(Shell.kv("解除方式", HiddenApi.getMethod()));
            sb.append(Shell.kv("framework 类可达", Fwk.available()));
            sb.append(Shell.kv("Android API", android.os.Build.VERSION.SDK_INT));
            sb.append(Shell.kv("debuggable", isDebuggable(sh)));
            sb.append("\n说明:\n");
            sb.append("  · Android 9 起有 hidden API(非SDK接口) 限制，靠\n");
            sb.append("    VMRuntime.setHiddenApiExemptions(\"L\") 解除。\n");
            sb.append("  · Android 14+ 对 release 包不保证生效，debuggable\n");
            sb.append("    构建成功率更高（本 shell 默认 debug 构建）。\n");
            sb.append("  · 解除失败也不影响 binder call —— 那条路不经过反射。\n");
            return sb.toString();
        }

        /**
         * 实测：不依赖 bypass() 自己报的状态，而是真的去访问隐藏 API 看行不行。
         *
         * 为什么要这个：bypass() 返回 true 只说明"调用 setHiddenApiExemptions
         * 没抛异常"，不代表限制真的解除了。Android 14+ 上这个方法可能
         * 静默无效——调了、没报错、但限制还在。
         *
         * 所以选几个必定存在、且不在 SDK 里的目标，真的去 Class.forName +
         * getDeclaredMethod + invoke，用结果说话。
         */
        private static String empiricalTest(Shell sh) {
            StringBuilder sb = new StringBuilder();
            sb.append("── 隐藏 API 实测 ──\n\n");

            // 测例 1：VMRuntime 本身是 @hide 的，能拿到说明豁免生效
            boolean vmOk = false;
            try {
                Class<?> c = Class.forName("dalvik.system.VMRuntime");
                c.getDeclaredMethod("getRuntime");
                vmOk = true;
            } catch (Throwable t) {
                vmOk = false;
            }

            // 测例 2：SystemProperties.get —— 整个类 @hide
            boolean propOk = false;
            String propVal = null;
            try {
                Class<?> c = Class.forName("android.os.SystemProperties");
                java.lang.reflect.Method m = c.getDeclaredMethod("get", String.class);
                m.setAccessible(true);
                propVal = (String) m.invoke(null, "ro.build.version.sdk");
                propOk = propVal != null && !propVal.isEmpty();
            } catch (Throwable t) {
                propOk = false;
            }

            // 测例 3：ActivityManager 的 @hide 常量（IActivityManager 是 @hide）
            boolean amOk = false;
            try {
                Class<?> c = Class.forName("android.app.IActivityManager");
                amOk = true;
            } catch (Throwable t) {
                amOk = false;
            }

            // 测例 4：真正 invoke 一个 @hide 方法（不只是取到 Method）
            boolean invokeOk = false;
            try {
                Class<?> c = Class.forName("android.os.SystemProperties");
                java.lang.reflect.Method m = c.getDeclaredMethod("get", String.class);
                m.setAccessible(true);
                Object r = m.invoke(null, "persist.sys.timezone");
                invokeOk = true;
            } catch (Throwable t) {
                invokeOk = false;
            }

            sb.append(String.format("  %-34s %s%n", "取到 VMRuntime 类",
                    vmOk ? "✔" : "✘"));
            sb.append(String.format("  %-34s %s%n", "取到 SystemProperties.get",
                    propOk ? "✔" : "✘"));
            sb.append(String.format("  %-34s %s%n", "真的 invoke 成功",
                    invokeOk ? "✔" : "✘"));
            sb.append(String.format("  %-34s %s%n", "取到 IActivityManager 类",
                    amOk ? "✔" : "✘"));
            sb.append("\n");
            sb.append(Shell.kv("bypass() 自称", HiddenApi.isBypassed()));
            sb.append(Shell.kv("bypass 方式", HiddenApi.getMethod()));
            if (propOk) sb.append(Shell.kv("实测 sdk 值", propVal));

            boolean real = propOk && invokeOk;
            sb.append("\n");
            if (real) {
                sb.append("✔ 实测通过：隐藏 API 确实能调。\n");
                if (!HiddenApi.isBypassed()) {
                    sb.append("  注意: bypass() 自称失败，但实测能调 ——\n")
                      .append("        说明当前系统版本本来就没拦，或拦得不严。\n");
                }
            } else {
                sb.append("✘ 实测失败：隐藏 API 调不通。\n\n");
                sb.append("  可能原因:\n");
                sb.append("   · Android 14+ 对 release 包收紧，setHiddenApiExemptions 静默无效\n");
                sb.append("   · 需要 debuggable 构建（用 hidden status 看）\n\n");
                sb.append("  这不代表项目不能用 —— 走 binder call（手写 Parcel）\n");
                sb.append("  完全不经过反射，不受此限制影响。\n");
            }
            return sb.toString();
        }

        private static boolean isDebuggable(Shell sh) {
            try {
                return (sh.context().getApplicationInfo().flags
                        & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    // ==================================================================
    //  sysinfo — 整机信息
    // ==================================================================

    static class CmdSysinfo implements Shell.Command {
        public String name() { return "sysinfo"; }
        public String desc() { return "一次性汇总整机信息"; }
        public String usage() { return "sysinfo"; }

        public String exec(String[] argv, Shell sh) {
            StringBuilder sb = new StringBuilder();
            List<String> failed = new ArrayList<>();

            // 🔴 每一段独立容错。
            // 旧版是四段裸串，任何一段里任何一个键抛异常（实测
            // `lock_pattern_visible_pattern` 抛 SecurityException），
            // 整条 sysinfo 直接崩、一个字符都拿不到 —— 单点故障拖垮整条命令。
            // 现在一段挂了只标该段，其余照常输出。
            section(sb, failed, "属性", () -> SysProps.dumpSnapshot());
            section(sb, failed, "设置", () -> sh.settings().dumpSnapshot());
            section(sb, failed, "服务", () -> Shell.kv("已注册服务数", SysServices.listServices().size())
                    + Shell.kv("隐藏API解除", HiddenApi.isBypassed())
                    + Shell.kv("可写System表", sh.settings().canWriteSystem()));
            section(sb, failed, "电话", () -> sh.telephony().dumpSnapshot());

            if (!failed.isEmpty()) {
                sb.append("\n⚠ 以下段落读取失败（其余段落不受影响）：\n");
                for (String f : failed) sb.append("  · ").append(f).append("\n");
                sb.append("  想单独排查某段: 属性→sysprop dump / 设置→settings snapshot /")
                  .append(" 服务→service list / 电话→telephony\n");
            }
            return sb.toString();
        }

        /** 跑一段，失败只记录不抛出 */
        private static void section(StringBuilder sb, List<String> failed,
                                    String title, Section body) {
            sb.append("════ ").append(title).append(" ════\n");
            try {
                String s = body.get();
                sb.append(s == null || s.isEmpty() ? "（无内容）\n" : s);
                if (!s.endsWith("\n")) sb.append("\n");
            } catch (SecurityException e) {
                sb.append("✘ 整段被拒: SecurityException")
                  .append(e.getMessage() == null ? "" : "（" + e.getMessage() + "）").append("\n");
                failed.add(title + "（权限不足）");
            } catch (Throwable t) {
                sb.append("✘ 整段失败: ").append(t.getClass().getSimpleName())
                  .append(t.getMessage() == null ? "" : "（" + t.getMessage() + "）").append("\n");
                failed.add(title + "（" + t.getClass().getSimpleName() + "）");
            }
        }

        private interface Section {
            String get() throws Throwable;
        }
    }

    // ==================================================================
    //  echo
    // ==================================================================

    static class CmdEcho implements Shell.Command {
        public String name() { return "echo"; }
        public String desc() { return "原样输出参数"; }
        public String usage() { return "echo <文本…>"; }

        public String exec(String[] argv, Shell sh) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < argv.length; i++) {
                if (i > 0) sb.append(" ");
                sb.append(argv[i]);
            }
            return sb.toString();
        }
    }

    // ==================================================================
    //  help
    // ==================================================================

    static class CmdHelp implements Shell.Command {
        public String name() { return "help"; }
        public String desc() { return "显示命令列表或某个命令的详细用法"; }
        public String usage() {
            return "help            列出全部命令\n"
                 + "help <命令名>    显示该命令的详细用法";
        }

        public String exec(String[] argv, Shell sh) {
            if (argv.length == 0) return sh.helpText();
            return sh.helpFor(argv[0]);
        }
    }

    // ==================================================================
    //  clear
    // ==================================================================

    static class CmdClear implements Shell.Command {
        public String name() { return "clear"; }
        public String desc() { return "清空终端输出"; }
        public String usage() { return "clear"; }

        public String exec(String[] argv, Shell sh) {
            sh.clear();
            return "";
        }
    }

    // ==================================================================
    //  history
    // ==================================================================

    static class CmdHistory implements Shell.Command {
        public String name() { return "history"; }
        public String desc() { return "显示历史执行过的命令"; }
        public String usage() { return "history"; }

        public String exec(String[] argv, Shell sh) {
            List<String> h = sh.history();
            if (h.isEmpty()) return "（还没有执行过命令）";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < h.size(); i++) {
                sb.append(String.format("%3d  %s%n", i + 1, h.get(i)));
            }
            return sb.toString();
        }
    }

    private CmdsCore() {
    }
}
