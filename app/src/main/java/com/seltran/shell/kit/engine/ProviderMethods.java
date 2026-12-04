package com.seltran.shell.kit.engine;

/**
 * SettingsProvider 支持的 ContentProvider.call() 方法 —— 自动生成。
 *
 * 来源: packages/SettingsProvider/src/com/android/providers/settings/SettingsProvider.java
 *       （call() 方法的 switch 分支）
 * 方法名字符串取自 Settings.java 的 CALL_METHOD_* 常量。
 * 不要手工编辑 —— 重跑 tools/gen_provider_methods.py 即可同步。
 *
 * 共 26 个方法。
 */
public final class ProviderMethods {

    public static final class M {
        public final String method;
        public final String desc;
        public final boolean needsArg;
        public final boolean needsExtras;

        M(String method, String desc, boolean needsArg, boolean needsExtras) {
            this.method = method;
            this.desc = desc;
            this.needsArg = needsArg;
            this.needsExtras = needsExtras;
        }
    }

    private static final M[] LIST = {
        new M("GET_config", "读 config 表", true, false),
        new M("GET_global", "读 global 表", true, false),
        new M("GET_secure", "读 secure 表", true, false),
        new M("GET_system", "读 system 表", true, false),
        new M("PUT_config", "写 config 表", true, true),
        new M("PUT_global", "写 global 表", true, true),
        new M("PUT_secure", "写 secure 表", true, true),
        new M("PUT_system", "写 system 表", true, true),
        new M("SET_ALL_config", "批量设置某 namespace", false, true),
        new M("SET_SYNC_DISABLED_MODE_config", "写同步禁用模式", false, true),
        new M("GET_SYNC_DISABLED_MODE_config", "读同步禁用模式", false, false),
        new M("RESET_config", "重置 config 到默认", false, true),
        new M("RESET_global", "重置 global 到默认", false, true),
        new M("RESET_secure", "重置 secure 到默认", false, true),
        new M("RESET_system", "重置 system 到默认", false, true),
        new M("DELETE_config", "删 config 键", true, false),
        new M("DELETE_global", "删 global 键", true, false),
        new M("DELETE_secure", "删 secure 键", true, false),
        new M("DELETE_system", "删 system 键", true, false),
        new M("LIST_config", "列某 namespace 下全部键值", false, false),
        new M("LIST_namespaces_config", "★ 列出全部 namespace", false, false),
        new M("REGISTER_MONITOR_CALLBACK_config", "注册变更回调", false, true),
        new M("UNREGISTER_MONITOR_CALLBACK_config", "注销变更回调", false, false),
        new M("LIST_global", "列 global 全部键值", false, false),
        new M("LIST_secure", "列 secure 全部键值", false, false),
        new M("LIST_system", "列 system 全部键值", false, false),
    };


    /**
     * call() 从 extras 里读取的键 —— 从 Settings.java 的
     * CALL_METHOD_*KEY 常量 + SettingsProvider 的 getXxx(Bundle args)
     * 两处对照抽出。
     *
     * 顺带说明一个坑：value 的键名叫 **_value 之外的名字**吗？不 ——
     * 值的键就是 Settings.NameValueTable.VALUE = "value"（不带下划线前缀）。
     * 而下面这些控制类参数**都带下划线前缀**。混用会静默无效。
     */
    public static final class K {
        public final String key;
        public final String type;
        public final String desc;

        K(String key, String type, String desc) {
            this.key = key;
            this.type = type;
            this.desc = desc;
        }
    }

    private static final K[] KEYS = {
        new K("_user", "int", "指定 userId（默认是调用者所在用户）"),
        new K("_tag", "String", "给设置打 tag，供 reset 时区分来源"),
        new K("_prefix", "String", "批量操作的前缀（DeviceConfig 用 ns/ 形式）"),
        new K("_make_default", "boolean", "设为默认值（可被 reset 恢复）"),
        new K("_overrideable_by_restore", "boolean", "允许备份恢复覆盖"),
        new K("_reset_mode", "int", "★ RESET 时用，见 RESET_MODES"),
        new K("_disabled_mode", "int", "同步禁用模式：0=none 1=until_reboot 2=persistent"),
        new K("_generation", "long", "期望的 generation，用于并发控制"),
        new K("_generation_index", "int", "generation 索引"),
        new K("_track_generation", "boolean", "是否跟踪 generation"),
        new K("_flags", "Serializable", "SET_ALL 用的 HashMap<String,String>"),
        new K("_monitor_callback_key", "RemoteCallback", "config 变更回调"),
        new K("value", "String", "★ 要写入的值（注意：不带下划线前缀）"),
    };

    /** RESET 的 _reset_mode 取值 —— 4 种，其中 3 种对普通 App 关闭 */
    public static final class ResetMode {
        public final int value;
        public final String name;
        public final boolean restricted;   // 是否需要 system/shell/root

        ResetMode(int value, String name, boolean restricted) {
            this.value = value;
            this.name = name;
            this.restricted = restricted;
        }
    }

    /**
     * 源码里的判定（getResetModeEnforcingPermission）：
     *
     *   RESET_MODE_UNTRUSTED_DEFAULTS / UNTRUSTED_CHANGES / TRUSTED_DEFAULTS
     *       → 需要 isCallerSystemOrShellOrRootOnDebuggableBuild()
     *
     *   private static boolean isCallerSystemOrShellOrRootOnDebuggableBuild() {
     *       final int appId = UserHandle.getAppId(Binder.getCallingUid());
     *       return appId == SYSTEM_UID
     *           || (Build.IS_DEBUGGABLE && (appId == SHELL_UID || appId == ROOT_UID));
     *   }
     *
     * 只有 PACKAGE_DEFAULTS 对普通 App 开放。
     */
    private static final ResetMode[] RESET_MODES = {
        new ResetMode(1, "PACKAGE_DEFAULTS", false),
        new ResetMode(2, "UNTRUSTED_DEFAULTS", true),
        new ResetMode(3, "UNTRUSTED_CHANGES", true),
        new ResetMode(4, "TRUSTED_DEFAULTS", true),
    };

    public static K[] keys() { return KEYS; }

    public static ResetMode[] resetModes() { return RESET_MODES; }

    public static M[] all() { return LIST; }

    public static int count() { return LIST.length; }

    /** 按方法名查；没有返回 null */
    /**
     * 按方法名找（**忽略大小写**）。
     *
     * 实测坑：`provider call settings get_global adb_enabled` 报「找不到方法」，
     * 因为 SettingsProvider 的 switch 用的是 `GET_global`（前半大写、后半小写）。
     * 大小写敏感又没有任何提示，第一次用必踩。所以这里统一按忽略大小写匹配，
     * 返回的 {@link M#method} 是**官方原名**，调用方必须用它去调。
     */
    public static M find(String method) {
        if (method == null) return null;
        for (M m : LIST) {
            if (m.method.equals(method)) return m;
        }
        for (M m : LIST) {
            if (m.method.equalsIgnoreCase(method)) return m;
        }
        // 再给一次机会：去掉下划线后比较（getglobal / GET_GLOBAL → GET_global）
        String norm = method.replace("_", "").toLowerCase(java.util.Locale.ROOT);
        for (M m : LIST) {
            if (m.method.replace("_", "").toLowerCase(java.util.Locale.ROOT).equals(norm)) return m;
        }
        return null;
    }

    /** 官方原名；找不到原样返回。调用前置参数时用它。 */
    public static String canonical(String method) {
        M m = find(method);
        return m == null ? method : m.method;
    }
}
