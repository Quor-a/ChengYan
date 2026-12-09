package com.seltran.shell.kit.engine;

/**
 * 「传自己包名 vs 传别人包名」—— 由 tools/gen_self_vs_other.py 生成。
 *
 * 来源: ActivityManagerService.java（enforceDumpPermissionForPackage）
 * 不要手工编辑。
 *
 * ── 机制 ──
 *
 * 有些方法自己就能调，但传入**别人的包名**就要额外权限:
 *
 *     if (UserHandle.getAppId(uid) != UserHandle.getAppId(callingUid)) {
 *         enforceCallingPermission(Manifest.permission.DUMP, function);
 *     }
 *
 * DUMP 是 signature 级，普通 App 拿不到。于是:
 *
 *     传自己包名      → 放行
 *     传别人包名      → SecurityException
 *     **传不存在的包名** → 也算「不属于你」，同样要权限
 *
 * 第三点最容易踩: 包名拼错时 uid == INVALID_UID(-1)，
 * 和你的 appId 必然不等 —— 后果和传别人包名一模一样。
 * 所以「报错」不能推断出「这个包存在」。
 */
public final class SelfVsOther {

    /** 传别人包名时要求的权限 */
    public static final String REQUIRED_PERMISSION = "DUMP";

    private static final String[] METHODS = {
        "getHistoricalProcessExitReasons",
        "getHistoricalProcessStartReasons",
    };

    private SelfVsOther() { }

    public static String[] methods() { return METHODS; }
}
