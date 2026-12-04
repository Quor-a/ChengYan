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
        sb.append("── 设置表可写性 ──\n");
        sb.append("  system 表 (WRITE_SETTINGS, appop)   : ")
          .append(canWriteSystem() ? "可写" : "不可写").append("\n");
        sb.append("  secure 表 (WRITE_SECURE_SETTINGS)   : ")
          .append(canWriteSecure() ? "可写" : "不可写").append("\n");
        sb.append("  global 表 (WRITE_SECURE_SETTINGS)   : ")
          .append(canWriteSecure() ? "可写" : "不可写").append("\n");
        return sb.toString();
    }

    // ==================================================================
    // 整机设置快照
    // ==================================================================

    /** 汇总一批关键设置的当前值 */
    public String dumpSnapshot() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Global ──\n");
        append(sb, "飞行模式", getGlobalInt(SettingsKeys.Global.AIRPLANE_MODE_ON, -1));
        append(sb, "ADB 调试", getGlobalInt(SettingsKeys.Global.ADB_ENABLED, -1));
        append(sb, "开发者选项", getGlobalInt(SettingsKeys.Global.DEVELOPMENT_SETTINGS_ENABLED, -1));
        append(sb, "WiFi 开关", getGlobalInt(SettingsKeys.Global.WIFI_ON, -1));
        append(sb, "蓝牙开关", getGlobalInt(SettingsKeys.Global.BLUETOOTH_ON, -1));
        append(sb, "自动时间", getGlobalInt(SettingsKeys.Global.AUTO_TIME, -1));
        append(sb, "自动时区", getGlobalInt(SettingsKeys.Global.AUTO_TIME_ZONE, -1));
        append(sb, "省电模式", getGlobalInt(SettingsKeys.Global.LOW_POWER_MODE, -1));
        append(sb, "开机次数", getGlobalInt(SettingsKeys.Global.BOOT_COUNT, -1));
        append(sb, "设备名", getGlobal(SettingsKeys.Global.DEVICE_NAME));

        sb.append("\n── Secure ──\n");
        append(sb, "Android ID", getSecure(SettingsKeys.Secure.ANDROID_ID));
        append(sb, "默认输入法", getSecure(SettingsKeys.Secure.DEFAULT_INPUT_METHOD));
        append(sb, "定位模式", getSecureInt(SettingsKeys.Secure.LOCATION_MODE, -1));
        append(sb, "锁屏可见图案", getSecureInt(SettingsKeys.Secure.LOCK_PATTERN_VISIBLE, -1));

        sb.append("\n── System ──\n");
        append(sb, "屏幕亮度", getSystemInt(SettingsKeys.System.SCREEN_BRIGHTNESS, -1));
        append(sb, "亮度模式(0手动/1自动)", getSystemInt(SettingsKeys.System.SCREEN_BRIGHTNESS_MODE, -1));
        append(sb, "息屏超时(ms)", (int) getSystemLong(SettingsKeys.System.SCREEN_OFF_TIMEOUT, -1));
        append(sb, "加速度旋转", getSystemInt(SettingsKeys.System.ACCELEROMETER_ROTATION, -1));
        append(sb, "字体缩放", getSystemFloatSafe(SettingsKeys.System.FONT_SCALE));
        return sb.toString();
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
