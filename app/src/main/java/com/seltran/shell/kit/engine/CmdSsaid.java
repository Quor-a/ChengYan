package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.provider.Settings;

/**
 * ssaid —— 揭示 ANDROID_ID 的一个隐藏机制：它是按 App 隔离的。
 *
 * ── 官方源码里的逻辑 ──
 *
 * SettingsProvider 里有这么一段（query 和 call 两条路径都有）：
 *
 *     // As of Android O, the SSAID is read from an app-specific entry in
 *     // table SETTINGS_FILE_SSAID, unless accessed by a system process.
 *     if (isNewSsaidSetting(name)) {
 *         setting = getSsaidSettingLocked(...);
 *     } else {
 *         setting = mSettingsRegistry.getSettingLocked(SETTINGS_TYPE_SECURE, ...);
 *     }
 *
 * 而 isNewSsaidSetting 是：
 *
 *     return Settings.Secure.ANDROID_ID.equals(name)
 *         && UserHandle.getAppId(Binder.getCallingUid()) >= Process.FIRST_APPLICATION_UID;
 *
 * ── 这意味着什么 ──
 *
 *   普通 App 读 android_id  → 拿到**自己专属的 SSAID**
 *   系统进程 / shell 读     → 拿到**设备级的 ANDROID_ID**
 *
 * **两个值不一样。** SSAID 存在 settings_ssaid.xml 里，键是 uid。
 *
 * ── 为什么值得单独做一条命令 ──
 *
 * 很多人把 `settings get secure android_id` 当成"读设备 ID"。
 * 实际上普通 App 读到的不是设备 ID，是这个 App 自己的 SSAID：
 *   · 卸载重装会变
 *   · 两个 App 读到的不一样
 *   · 和 adb shell settings get secure android_id 不一样
 *
 * 不搞清楚这点，拿它做设备标识会得出错误结论。
 */
public final class CmdSsaid implements Shell.Command {

    public String name() { return "ssaid"; }
    public String desc() { return "★ 揭示 ANDROID_ID 是按 App 隔离的（SSAID 机制）"; }
    public String usage() {
        return "ssaid              显示本 App 读到的 android_id，并说明它是什么\\n"
             + "\\n"
             + "── 官方源码逻辑 ──\\n"
             + "// As of Android O, the SSAID is read from an app-specific entry\\n"
             + "// in table SETTINGS_FILE_SSAID, unless accessed by a system process.\\n"
             + "if (isNewSsaidSetting(name)) { ... }\\n"
             + "\\n"
             + "isNewSsaidSetting = ANDROID_ID.equals(name)\\n"
             + "                 && getAppId(getCallingUid()) >= FIRST_APPLICATION_UID\\n"
             + "\\n"
             + "── 结论 ──\\n"
             + "  普通 App 读 android_id → 拿到自己专属的 SSAID\\n"
             + "  系统进程 / shell 读    → 拿到设备级 ANDROID_ID\\n"
             + "  **两个值不一样**\\n"
             + "\\n"
             + "SSAID 存在 settings_ssaid.xml 里，键是 uid。\\n"
             + "卸载重装会变，两个 App 读到的也不一样。\\n"
             + "\\n"
             + "── 自己验证 ──\\n"
             + "  adb shell settings get secure android_id\\n"
             + "  和本命令输出比一下，会发现不同 —— 因为 adb 是 shell UID。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        ContentResolver cr = sh.context().getContentResolver();
        String viaSdk = null;
        try {
            viaSdk = Settings.Secure.getString(cr, Settings.Secure.ANDROID_ID);
        } catch (Throwable t) {
            viaSdk = "✘ " + t.getClass().getSimpleName();
        }

        int uid = android.os.Process.myUid();
        // UserHandle.getAppId(uid) = uid % PER_USER_RANGE，PER_USER_RANGE = 100000
        int appId = uid % 100000;
        boolean isApp = uid >= 10000;   // Process.FIRST_APPLICATION_UID

        StringBuilder sb = new StringBuilder();
        sb.append("── 本 App 读到的 android_id ──\\n\\n");
        sb.append(Shell.kv("值", viaSdk));
        sb.append("\\n");
        sb.append(Shell.kv("本 App UID", uid));
        sb.append(Shell.kv("appId", appId));
        sb.append(Shell.kv("是否普通 App", isApp ? "是（uid ≥ 10000）" : "否"));
        sb.append("\\n");

        if (isApp) {
            sb.append("── 这个值是什么 ──\\n\\n");
            sb.append("  按官方逻辑，uid ≥ 10000 的调用者读 ANDROID_ID 时，\\n");
            sb.append("  走的不是 secure 表，而是 **SSAID 表**里以本 uid 为键的条目。\\n\\n");
            sb.append("  所以上面这个值是:\\n");
            sb.append("    · 本 App 专属，不是设备级 ID\\n");
            sb.append("    · 卸载重装会变\\n");
            sb.append("    · 别的 App 读到的和这个不一样\\n");
            sb.append("    · 存于 settings_ssaid.xml，键 = " + uid + "\\n\\n");
            sb.append("  想看设备级的值，用 shell UID 读:\\n");
            sb.append("    adb shell settings get secure android_id\\n");
            sb.append("  和上面比一下 —— 会发现不同。\\n\\n");
            sb.append("  ⚠ 拿它做设备标识会得出错误结论。");
        } else {
            sb.append("  当前不是普通 App UID，读到的应该是设备级 ANDROID_ID。");
        }
        return sb.toString();
    }
}
