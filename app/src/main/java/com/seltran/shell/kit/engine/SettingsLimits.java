package com.seltran.shell.kit.engine;

/**
 * Settings 写入的三道限制 —— 由 tools/gen_settings_limits.py 生成。
 *
 * 来源: SettingsState.java / SettingsProvider.java
 * 不要手工编辑。
 *
 * ── 三道闸，失败方式各不相同 ──
 *
 * 1. isKeyValid()  —— 键为空或含 XML 不允许字符
 *      不过 → insert 返回 null，**不报错**（静默失败）
 *
 * 2. 单条 name / value 超过 32768 字符
 *      → IllegalArgumentException
 *
 * 3. 本包累计占用超过 40000 字节
 *      → IllegalStateException
 *      豁免: 包名 == "android"，或配额 == -1（UNLIMITED）
 *
 * 第 3 条最有意思: **Settings 是按包配额的**。官方注释:
 *   "You should stop using system settings for app specific data"
 */
public final class SettingsLimits {

    /** 单条 name / value 的最大字符数 */
    public static final int MAX_STRING = 32768;
    /** 每个 App 包在设置表里的默认字节配额 */
    public static final int MAX_BYTES_PER_PACKAGE = 40000;
    /** 配额为这个值表示不限 */
    public static final int UNLIMITED = -1;
    /** 豁免配额检查的包名 */
    public static final String SYSTEM_PACKAGE = "android";

    /** isBinary 判定：不在 XML 合法区间内的字符 */
    public static final String XML_RULE =
        "(c >= 0x20 && c <= 0xd7ff) || (c >= 0xe000 && c <= 0xfffd)";

    private SettingsLimits() { }

    /** XML 不允许的字符 → 该键会被 isKeyValid 判定非法 */
    public static boolean isBinaryChar(char c) {
        return !((c >= 0x20 && c <= 0xd7ff) || (c >= 0xe000 && c <= 0xfffd));
    }

    /** 键名是否合法（对应 SettingsProvider.isKeyValid） */
    public static boolean isKeyValid(String key) {
        if (key == null || key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            if (isBinaryChar(key.charAt(i))) return false;
        }
        return true;
    }
}
