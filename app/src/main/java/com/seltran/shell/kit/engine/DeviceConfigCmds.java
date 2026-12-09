package com.seltran.shell.kit.engine;

/**
 * device_config —— 一个**独立于 ContentProvider** 的 Binder 服务。
 *
 * 由 tools/gen_devconfig_cmds.py 从官方源码生成，不要手工编辑。
 *
 * 来源: DeviceConfigService.java / SettingsProvider.java:436
 *
 * ── 它是怎么注册的 ──
 *
 *     ServiceManager.addService("device_config", new DeviceConfigService(this));
 *
 * 实现的是 onShellCommand()，所以走 cmd 路径，
 * 和 Provider 的 *_config call 方法是两条不同的路。
 *
 * ── 子命令比 Provider 那套多 ──
 *
 * Provider 只有 GET/PUT/DELETE/LIST/RESET；
 * 这边还有 override / clear_override / list_local_overrides /
 * set_sync_disabled_for_tests 等。
 *
 * ── 权限检查的特别之处 ──
 *
 *     if (Flags.checkRootAndReadOnly()) {
 *         if (isAconfigFlag(key)) {
 *             if (!isRoot()) ... "must be root to write aconfig flag"
 *             if (isReadOnly(key)) ... "cannot write read-only flag"
 *         }
 *     }
 *
 * 1. 只对 **aconfig flag** 检查，普通键不走这个分支
 * 2. isRoot() 是 return Binder.getCallingUid() == Process.ROOT_UID;
 * 3. 失败时**打印一行 Error 文本**，不抛异常 ——
 *    调用方拿到的是正常输出，不是 SecurityException
 */
public final class DeviceConfigCmds {

    /** 服务在 ServiceManager 里注册的名字 */
    public static final String SERVICE = "device_config";

    private static final String[] CMDS = {
        "get",
        "put",
        "override",
        "clear_override",
        "delete",
        "list",
        "list_namespaces",
        "list_local_overrides",
        "reset",
        "set_sync_disabled_for_tests",
        "get_sync_disabled_for_tests",
    };

    private static final String[] VERBS = {
        "CLEAR_OVERRIDE",
        "DELETE",
        "GET",
        "GET_SYNC_DISABLED_FOR_TESTS",
        "LIST",
        "LIST_LOCAL_OVERRIDES",
        "LIST_NAMESPACES",
        "OVERRIDE",
        "PUT",
        "RESET",
        "SET_SYNC_DISABLED_FOR_TESTS",
    };

    private DeviceConfigCmds() { }

    public static String[] cmds() { return CMDS; }

    public static String[] verbs() { return VERBS; }
}
