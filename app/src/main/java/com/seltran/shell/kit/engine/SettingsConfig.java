package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings 的第四张表：Config（DeviceConfig）。
 *
 * ── 为什么单独说 ──
 *
 * 大家熟知的 Settings 只有三张表：Global / Secure / System。
 * 但官方 Settings.java 里的 CALL_METHOD 常量显示还有第四张：
 *
 *   GET_config / PUT_config / DELETE_config / LIST_config
 *   RESET_config / SET_ALL_config / LIST_namespaces_config
 *   SET_SYNC_DISABLED_MODE_config / GET_SYNC_DISABLED_MODE_config
 *   REGISTER_MONITOR_CALLBACK_config / UNREGISTER_MONITOR_CALLBACK_config
 *
 * 这就是 DeviceConfig —— 面向"服务端下发开关"的表。
 * 和前三张有个关键区别：
 *
 *   三张表   存的是用户/系统偏好，值通常长期稳定
 *   Config   存的是**可远程更新的标志位**，值可以被覆盖并同步
 *
 * 系统大量功能开关（尤其是"云端可关"的那批）住在这里。
 * 想看清某台机器上"这个功能到底开没开"，只看前三张表是不够的。
 *
 * ── 命名空间 ──
 *
 * Config 多一层 namespace（如 "activity_manager"、"connectivity"），
 * 所以访问形式是 (namespace, key) 二元组，不是单个 key。
 * LIST_namespaces_config 可以拿到全部命名空间。
 *
 * ── 数据来源 ──
 *
 * 方法名常量从官方 Settings.java 抽取，不是手抄的。
 */
public final class SettingsConfig {

    /** 官方 CALL_METHOD 常量；值来自 Settings.java，勿手改 */
    public static final String GET = "GET_config";
    public static final String PUT = "PUT_config";
    public static final String DELETE = "DELETE_config";
    public static final String LIST = "LIST_config";
    public static final String RESET = "RESET_config";
    public static final String SET_ALL = "SET_ALL_config";
    public static final String LIST_NAMESPACES = "LIST_namespaces_config";
    public static final String SET_SYNC_DISABLED = "SET_SYNC_DISABLED_MODE_config";
    public static final String GET_SYNC_DISABLED = "GET_SYNC_DISABLED_MODE_config";
    public static final String REGISTER_MONITOR = "REGISTER_MONITOR_CALLBACK_config";
    public static final String UNREGISTER_MONITOR = "UNREGISTER_MONITOR_CALLBACK_config";

    /** Bundle 里传参用的键（同样来自官方常量） */
    public static final String KEY_VALUE = "value";   // NameValueTable.VALUE
    public static final String KEY_NAME = "name";     // NameValueTable.NAME
    public static final String KEY_TAG = "_tag";
    public static final String KEY_PREFIX = "_prefix";
    public static final String KEY_USER = "_user";
    public static final String KEY_FLAGS = "_flags";
    public static final String KEY_MAKE_DEFAULT = "_make_default";
    public static final String KEY_RESET_MODE = "_reset_mode";
    public static final String KEY_DISABLED_MODE = "_disabled_mode";

    /**
     * namespace + "/" + name —— 官方 createCompositeName() 的写法。
     *
     * 单个键的读写用这个（GET/PUT/DELETE）；
     * 批量查询用 namespace + "/" 作为 _prefix（见 createPrefix()）。
     * 两者只差一个结尾斜杠，写错就拿不到数据。
     */
    public static String composite(String namespace, String name) {
        return namespace + "/" + name;
    }

    /** namespace + "/" —— 官方 createPrefix() 的写法，用于批量查询 */
    public static String prefix(String namespace) {
        return namespace + "/";
    }

    private SettingsConfig() { }

    /** call 方法的完整列表，供 usage 展示 */
    public static List<String[]> methods() {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{GET, "读 (namespace, key)"});
        out.add(new String[]{PUT, "写 (namespace, key, value)"});
        out.add(new String[]{DELETE, "删 (namespace, key)"});
        out.add(new String[]{LIST, "列出某 namespace 下全部键值"});
        out.add(new String[]{RESET, "重置（按 _reset_mode）"});
        out.add(new String[]{SET_ALL, "批量设置某 namespace"});
        out.add(new String[]{LIST_NAMESPACES, "★ 列出所有 namespace"});
        out.add(new String[]{GET_SYNC_DISABLED, "读同步禁用模式"});
        out.add(new String[]{SET_SYNC_DISABLED, "写同步禁用模式"});
        out.add(new String[]{REGISTER_MONITOR, "注册变更回调"});
        out.add(new String[]{UNREGISTER_MONITOR, "注销变更回调"});
        return out;
    }
}
