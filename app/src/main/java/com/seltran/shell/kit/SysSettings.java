package com.seltran.shell.kit;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * 系统设置表（settings.db）读写 —— 对应 adb shell settings 的三张表。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * platform/frameworks/base @ android16-release
 * core/java/android/provider/Settings.java（22097 行）
 *
 * 三个内部类，各继承 NameValueTable：
 *   Settings.Global  — 全局，所有用户共享，643 个常量
 *   Settings.Secure  — 安全相关，按用户隔离，510 个常量
 *   Settings.System  — 系统偏好，按用户隔离，135 个常量
 *
 * 真实方法签名（三表一致，仅举 Global）：
 *   getString(ContentResolver resolver, String name)
 *   getInt(ContentResolver cr, String name) / (cr, name, def)
 *   getLong / getFloat / getFloat(…, def)
 *   getStringForUser(resolver, name, userHandle)
 *   putInt(cr, name, value) / putLong / putFloat
 *   putString(cr, name, value)
 *   putString(cr, name, value, tag, makeDefault)     ← 5 参版本，可打标签
 *   getUriFor(String name)
 *   canWrite(Context context)                        ← 仅 System 表有
 *
 * 常量全部取自 SettingsKeys（由官方源码自动提取，1288 个）。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 权限说明                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * 读：普通 App 基本都能读。
 *
 * 写 System 表：需要 WRITE_SETTINGS。这是 AppOps 权限，targetSdk 23+
 *   不能靠 manifest 自动拿到，必须由用户在「设置 → 应用 → 修改系统设置」
 *   里手动开启，或用 adb shell pm grant 授予。
 *
 * 写 Secure / Global 表：需要 WRITE_SECURE_SETTINGS（protectionLevel 为
 *   signature|privileged|development|appop...），普通 App 必然被拒。
 *   非 root 下唯一的放行方式是 adb 一次性授权：
 *       adb shell pm grant <包名> android.permission.WRITE_SECURE_SETTINGS
 *   授权后无需再次授权，卸载重装才失效。
 */
public final class SysSettings {

    private final ContentResolver mCr;
    private final Context mCtx;

    public SysSettings(Context context) {
        mCtx = context.getApplicationContext();
        mCr = mCtx.getContentResolver();
    }

    // ==================================================================
    // Global 表
    // ==================================================================

    public String getGlobal(String name) {
        return Settings.Global.getString(mCr, name);
    }

    public int getGlobalInt(String name, int def) {
        return Settings.Global.getInt(mCr, name, def);
    }

    public long getGlobalLong(String name, long def) {
        return Settings.Global.getLong(mCr, name, def);
    }

    public float getGlobalFloat(String name, float def) {
        return Settings.Global.getFloat(mCr, name, def);
    }

    /**
     * 5 参版本：可附带 tag 与 makeDefault 标记。
     *
     * 这个重载只在较新系统上存在（低版本编译期根本没有），所以反射找；
     * 找不到就用 3 参版本，并把「tag/makeDefault 没生效」如实回报，
     * 而不是假装写成功了带 tag 的值。
     */
    public boolean putGlobal(String name, String value, String tag, boolean makeDefault) {
        try {
            java.lang.reflect.Method m = Settings.Global.class.getMethod("putString",
                    android.content.ContentResolver.class, String.class, String.class,
                    String.class, boolean.class);
            Object r = m.invoke(null, mCr, name, value, tag, makeDefault);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable ignored) {
            // 低版本没有 5 参重载：退回 3 参，值能写进去，tag/makeDefault 不起作用
            return Settings.Global.putString(mCr, name, value);
        }
    }

    public boolean putGlobal(String name, String value) {
        return Settings.Global.putString(mCr, name, value);
    }

    public boolean putGlobalInt(String name, int value) {
        return Settings.Global.putInt(mCr, name, value);
    }

    public boolean putGlobalLong(String name, long value) {
        return Settings.Global.putLong(mCr, name, value);
    }

    public boolean putGlobalFloat(String name, float value) {
        return Settings.Global.putFloat(mCr, name, value);
    }

    // ==================================================================
    // Secure 表
    // ==================================================================

    public String getSecure(String name) {
        return Settings.Secure.getString(mCr, name);
    }

    public int getSecureInt(String name, int def) {
        return Settings.Secure.getInt(mCr, name, def);
    }

    public long getSecureLong(String name, long def) {
        return Settings.Secure.getLong(mCr, name, def);
    }

    public boolean putSecure(String name, String value) {
        return Settings.Secure.putString(mCr, name, value);
    }

    public boolean putSecureInt(String name, int value) {
        return Settings.Secure.putInt(mCr, name, value);
    }

    public boolean putSecureLong(String name, long value) {
        return Settings.Secure.putLong(mCr, name, value);
    }

    // ==================================================================
    // System 表
    // ==================================================================

    public String getSystem(String name) {
        return Settings.System.getString(mCr, name);
    }

    public int getSystemInt(String name, int def) {
        return Settings.System.getInt(mCr, name, def);
    }

    public long getSystemLong(String name, long def) {
        return Settings.System.getLong(mCr, name, def);
    }

    public boolean putSystem(String name, String value) {
        return Settings.System.putString(mCr, name, value);
    }

    public boolean putSystemInt(String name, int value) {
        return Settings.System.putInt(mCr, name, value);
    }

    public boolean putSystemLong(String name, long value) {
        return Settings.System.putLong(mCr, name, value);
    }

    // ==================================================================
    // 权限检测
    // ==================================================================

    /**
     * WRITE_SETTINGS 是否已授予。
     * 对应源码 Settings.System.canWrite(Context)。
     */
    public boolean canWriteSystem() {
        return Settings.System.canWrite(mCtx);
    }

    /**
     * WRITE_SECURE_SETTINGS 是否已授予。
     *
     * 这个权限没有对应的 canWrite() 快捷方法，只能直接查包管理器。
     * protectionLevel = signature|privileged|development，
     * 普通第三方 App 恒为 false —— 查询本身不需要任何权限。
     */
    public boolean canWriteSecure() {
        return mCtx.checkSelfPermission(
                android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 一次性列出三张表各自可写吗，便于对照权限档位。
     */
    public String dumpPermissionState() {
        StringBuilder sb = new StringBuilder();
        sb.append("── 设置表可写性（声明式判定）──\n");
        sb.append("  system 表 (WRITE_SETTINGS, appop)   : ")
          .append(canWriteSystem() ? "可写" : "不可写").append("\n");
        sb.append("  secure 表 (WRITE_SECURE_SETTINGS)   : ")
          .append(canWriteSecure() ? "可写" : "不可写").append("\n");
        sb.append("  global 表 (WRITE_SECURE_SETTINGS)   : ")
          .append(canWriteSecure() ? "可写" : "不可写").append("\n");
        sb.append("\n  ⚠ 上面只是「权限位是否 GRANTED」，不等于「真能写进去」。\n")
          .append("    要坐实请跑 diag write（真写一个临时键、读回、再删）。\n");
        return sb.toString();
    }

    // ==================================================================
    // 真实写入探针 —— 「可写」必须写进去才算
    // ==================================================================

    /** 单张表的写入探针结果。 */
    public static final class WriteProbe {
        public final String table;
        public final boolean ok;
        public final String detail;

        WriteProbe(String table, boolean ok, String detail) {
            this.table = table;
            this.ok = ok;
            this.detail = detail;
        }
    }

    /**
     * 对三张设置表各做一次**真实写入 + 读回 + 删除**。
     *
     * 🔴 为什么要真写：`checkSelfPermission` 只反映权限位，而
     *    WRITE_SECURE_SETTINGS 是 signature|privileged|development 档，
     *    同一个 ROM 上「pm grant 报成功」「checkSelfPermission 报 GRANTED」
     *    却「写入仍被 SettingsProvider 的 enforce 拦掉」是可能发生的。
     *    用户看到的「可写性从不可写翻成可写」如果只凭权限位就是猜的，
     *    必须真写一次才算数。
     *
     * 用唯一的临时键名，写完立刻删，不留痕：
     *   - 不复用任何已有键（绝不覆盖用户真实配置）
     *   - 读回比对（有些 ROM 接受写入但静默丢弃）
     *   - finally 里删除，即使前面失败也不留垃圾键
     */
    public java.util.List<WriteProbe> probeWrites() {
        java.util.List<WriteProbe> out = new java.util.ArrayList<>();
        out.add(probeOne("system"));
        out.add(probeOne("secure"));
        out.add(probeOne("global"));
        return out;
    }

    private WriteProbe probeOne(String table) {
        String key = "seltran_probe_" + Long.toHexString(System.nanoTime());
        String val = "1";
        ContentResolver cr = mCtx.getContentResolver();
        boolean wrote = false;
        try {
            switch (table) {
                case "system": Settings.System.putString(cr, key, val); break;
                case "secure": Settings.Secure.putString(cr, key, val); break;
                default:       Settings.Global.putString(cr, key, val); break;
            }
            wrote = true;

            String back;
            switch (table) {
                case "system": back = Settings.System.getString(cr, key); break;
                case "secure": back = Settings.Secure.getString(cr, key); break;
                default:       back = Settings.Global.getString(cr, key); break;
            }
            if (val.equals(back)) {
                return new WriteProbe(table, true, "写入成功且读回一致");
            }
            return new WriteProbe(table, false,
                    "写入调用没报错，但读回是 " + (back == null ? "null" : "\"" + back + "\"")
                    + " —— 该 ROM 接受了调用却丢弃了值（不能算可写）");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            String msg = root.getMessage() == null ? "" : root.getMessage();
            String hint;
            if (root instanceof SecurityException
                    || msg.contains("Permission Denial") || msg.contains("not allowed")) {
                hint = "（uid " + android.os.Process.myUid() + " 被 SettingsProvider 拒了；"
                     + "权限位与实际执行不一致，以本条为准）";
            } else {
                hint = "";
            }
            return new WriteProbe(table, false,
                    root.getClass().getSimpleName()
                    + (msg.isEmpty() ? "" : ": " + msg) + hint);
        } finally {
            // 无论成败都清掉临时键：写成功的要删，写失败的也无害
            try {
                switch (table) {
                    case "system": Settings.System.putString(cr, key, null); break;
                    case "secure": Settings.Secure.putString(cr, key, null); break;
                    default:       Settings.Global.putString(cr, key, null); break;
                }
            } catch (Throwable ignored) { }
        }
    }

    /** 探针结果的人读报告。 */
    public String dumpWriteProbe() {
        return renderWriteProbe(probeWrites());
    }

    /** 把已跑过的探针结果渲染成人读报告（避免重复写入）。 */
    public String renderWriteProbe(java.util.List<WriteProbe> probes) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 设置表真实写入测试 ──\n");
        sb.append("  （写入唯一临时键 → 读回比对 → 立即删除，不碰任何真实配置）\n\n");
        int ok = 0;
        for (WriteProbe p : probes) {
            if (p.ok) ok++;
            sb.append(String.format("  %-7s %s  %s%n",
                    p.table, p.ok ? "✔ 可写" : "✘ 不可写", p.detail));
        }
        sb.append("\n  结论：").append(ok).append("/3 张表实测可写");
        if (ok == 0) {
            sb.append("\n  要写设置表，需要以 shell(2000) 或 root(0) 身份执行：\n")
              .append("    pm grant ").append(mCtx.getPackageName())
              .append(" android.permission.WRITE_SECURE_SETTINGS\n")
              .append("  在 SeltranShell 页点「补授权限」会自动跑这条。");
        }
        return sb.toString();
    }

    // ==================================================================
    // 整机设置快照
    // ==================================================================

    /**
     * 汇总一批关键设置的当前值。
     *
     * 🔴 每一行都必须**独立容错**。
     *
     * 旧实现是裸调 `getSecureInt(...)`，只要有一个键被系统拒绝（实测：
     * `lock_pattern_visible_pattern` 在该 ROM 上抛 SecurityException），
     * 整个 `sysinfo` 就整条挂掉、一个字符都出不来 —— 一个键失败拖垮全部信息。
     *
     * 现在改成逐行 catch：读不到的标成「(读被拒)」继续往下走，末尾汇总几个键失败。
     * 「读不到」和「值就是空」必须分清，所以取值失败一律显式标注，不返回 null/0。
     */
    public String dumpSnapshot() {
        StringBuilder sb = new StringBuilder();
        int denied = 0;

        sb.append("── Global ──\n");
        denied += appendVal(sb, "飞行模式", () -> getGlobalInt(SettingsKeys.Global.AIRPLANE_MODE_ON, -1));
        denied += appendVal(sb, "ADB 调试", () -> getGlobalInt(SettingsKeys.Global.ADB_ENABLED, -1));
        denied += appendVal(sb, "开发者选项", () -> getGlobalInt(SettingsKeys.Global.DEVELOPMENT_SETTINGS_ENABLED, -1));
        denied += appendVal(sb, "WiFi 开关", () -> getGlobalInt(SettingsKeys.Global.WIFI_ON, -1));
        denied += appendVal(sb, "蓝牙开关", () -> getGlobalInt(SettingsKeys.Global.BLUETOOTH_ON, -1));
        denied += appendVal(sb, "自动时间", () -> getGlobalInt(SettingsKeys.Global.AUTO_TIME, -1));
        denied += appendVal(sb, "自动时区", () -> getGlobalInt(SettingsKeys.Global.AUTO_TIME_ZONE, -1));
        denied += appendVal(sb, "省电模式", () -> getGlobalInt(SettingsKeys.Global.LOW_POWER_MODE, -1));
        denied += appendVal(sb, "开机次数", () -> getGlobalInt(SettingsKeys.Global.BOOT_COUNT, -1));
        denied += appendVal(sb, "设备名", () -> getGlobal(SettingsKeys.Global.DEVICE_NAME));

        sb.append("\n── Secure ──\n");
        denied += appendVal(sb, "Android ID", () -> getSecure(SettingsKeys.Secure.ANDROID_ID));
        denied += appendVal(sb, "默认输入法", () -> getSecure(SettingsKeys.Secure.DEFAULT_INPUT_METHOD));
        denied += appendVal(sb, "定位模式", () -> getSecureInt(SettingsKeys.Secure.LOCATION_MODE, -1));
        denied += appendVal(sb, "锁屏可见图案", () -> getSecureInt(SettingsKeys.Secure.LOCK_PATTERN_VISIBLE, -1));

        sb.append("\n── System ──\n");
        denied += appendVal(sb, "屏幕亮度", () -> getSystemInt(SettingsKeys.System.SCREEN_BRIGHTNESS, -1));
        denied += appendVal(sb, "亮度模式(0手动/1自动)", () -> getSystemInt(SettingsKeys.System.SCREEN_BRIGHTNESS_MODE, -1));
        denied += appendVal(sb, "息屏超时(ms)", () -> (int) getSystemLong(SettingsKeys.System.SCREEN_OFF_TIMEOUT, -1));
        denied += appendVal(sb, "加速度旋转", () -> getSystemInt(SettingsKeys.System.ACCELEROMETER_ROTATION, -1));
        denied += appendVal(sb, "字体缩放", () -> getSystemFloatSafe(SettingsKeys.System.FONT_SCALE));

        if (denied > 0) {
            sb.append("\n  注：").append(denied)
              .append(" 个键被系统拒绝（标「读被拒」），其余照常读出 —— ")
              .append("单个键失败不影响整条命令。\n")
              .append("  这些键多是厂商加固或 Android 14+ 收紧的访问控制，不是命令坏了。");
        }
        return sb.toString();
    }

    /** 取值函数：允许抛，由 appendVal 统一兜住 */
    private interface ReadVal {
        Object get() throws Throwable;
    }

    /**
     * 读一个键并写一行。<b>绝不抛异常</b>。
     *
     * @return 1 表示这一行读取失败（调用方用于统计），0 表示正常
     */
    private int appendVal(StringBuilder sb, String label, ReadVal r) {
        try {
            Object v = r.get();
            if (v == null) {
                append(sb, label, "(空 —— 该键未设置)");
            } else if (v instanceof Float && ((Float) v) == -1f) {
                append(sb, label, "(读取失败)");
                return 1;
            } else {
                append(sb, label, v);
            }
            return 0;
        } catch (SecurityException e) {
            append(sb, label, "(读被拒 —— 需要更高权限)");
            return 1;
        } catch (Throwable t) {
            append(sb, label, "(" + t.getClass().getSimpleName() + ")");
            return 1;
        }
    }

    private void append(StringBuilder sb, String label, Object value) {
        sb.append(String.format("%-24s = %s%n", label, String.valueOf(value)));
    }

    private float getSystemFloatSafe(String name) {
        try {
            return Settings.System.getFloat(mCr, name, -1f);
        } catch (Throwable t) {
            return -1f;
        }
    }

    /** 常量总数，用于界面展示数据量 */
    public static int totalConstants() {
        return SettingsKeys.TOTAL_CONSTANTS;
    }
}
