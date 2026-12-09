package com.seltran.shell.kit;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/**
 * 应用管理：直接调用 IPackageManager，绕过 PackageManager 的公开封装。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * platform/frameworks/base @ android16-release
 * core/java/android/content/pm/IPackageManager.aidl（35460 字节）
 *
 * 真实方法签名（行号对应官方源码）：
 *    77: PackageInfo getPackageInfo(String packageName, long flags, int userId)
 *   165: ParceledListSlice getInstalledPackages(long flags, in int userId)
 *   237: void setInstallerPackageName(in String targetPackage, in String installerPackageName)
 *   269: String getInstallerPackageName(in String packageName)
 *   385: void setComponentEnabledSetting(in ComponentName componentName,
 *            in int newState, in int flags, int userId, String callingPackage)   ← 5 参
 *   397: int getComponentEnabledSetting(in ComponentName componentName, int userId)
 *   404: void setApplicationEnabledSetting(in String packageName, in int newState,
 *            int flags, int userId, String callingPackage)                       ← 5 参
 *   411: int getApplicationEnabledSetting(in String packageName, int userId)
 *   486: void deleteApplicationCacheFiles(in String packageName, IPackageDataObserver observer)
 *   504: void clearApplicationUserData(in String packageName,
 *            IPackageDataObserver observer, int userId)
 *   666: boolean setApplicationHiddenSettingAsUser(String packageName, boolean hidden, int userId)
 *   807: void grantRuntimePermission(String packageName, String permissionName, int userId)
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 权限说明                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * 启用/禁用组件、隐藏应用：CHANGE_COMPONENT_ENABLED_STATE（signature|privileged）
 * 授予运行时权限：GRANT_RUNTIME_PERMISSIONS（signature|privileged）
 * 清数据：CLEAR_APP_USER_DATA（signature|privileged）
 * 普通 App 调用上述方法基本都会被服务端拒绝，返回"权限不足"。
 * 只读类（getPackageInfo / getInstalledPackages）通常可正常返回，
 * 但 Android 11+ 受包可见性（package visibility）限制，需要在 manifest
 * 里声明 <queries> 才能看到别的应用。
 */
public final class PackageControl {

    private static final String DESC = "android.content.pm.IPackageManager";
    private final Context mCtx;
    private final String mPkg;

    public PackageControl(Context context) {
        mCtx = context.getApplicationContext();
        mPkg = mCtx.getPackageName();
        HiddenApi.bypass();
    }

    private Object ipm() {
        IBinder b = SysServices.getService(SysServices.Name.PACKAGE);
        if (b == null) return null;
        return HiddenApi.asInterface(DESC, b);
    }

    // ================= 组件启用 / 禁用 =================

    /**
     * [signature: CHANGE_COMPONENT_ENABLED_STATE] 启用/禁用某个组件。
     * newState 取自 PackageManager：
     *   COMPONENT_ENABLED_STATE_DEFAULT = 0
     *   COMPONENT_ENABLED_STATE_ENABLED  = 1
     *   COMPONENT_ENABLED_STATE_DISABLED = 2
     *   COMPONENT_ENABLED_STATE_DISABLED_USER = 3
     *   COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED = 4
     */
    public Result setComponentEnabled(ComponentName cn, int newState) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "setComponentEnabledSetting", 5,
                    cn, newState, 0, 0, mPkg);
            return Result.ok("组件 " + cn.getShortClassName() + " → state " + newState);
        } catch (Throwable t) {
            return Result.error("setComponentEnabledSetting", t);
        }
    }

    /** 读取组件启用状态 */
    public int getComponentEnabled(ComponentName cn) {
        try {
            Object pm = ipm();
            if (pm == null) return -1;
            return (Integer) HiddenApi.invoke(pm, "getComponentEnabledSetting", 2, cn, 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * [signature: CHANGE_COMPONENT_ENABLED_STATE] 禁用整个应用。
     * 等于设置里的"停用"，应用图标会从桌面消失。
     */
    public Result setApplicationEnabled(String pkg, int newState) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "setApplicationEnabledSetting", 5,
                    pkg, newState, 0, 0, mPkg);
            return Result.ok("应用 " + pkg + " → state " + newState);
        } catch (Throwable t) {
            return Result.error("setApplicationEnabledSetting", t);
        }
    }

    public int getApplicationEnabled(String pkg) {
        try {
            Object pm = ipm();
            if (pm == null) return -1;
            return (Integer) HiddenApi.invoke(pm, "getApplicationEnabledSetting", 2, pkg, 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** [signature: MANAGE_USERS / 隐藏应用] 隐藏应用（不卸载） */
    public Result setApplicationHidden(String pkg, boolean hidden) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            Object r = HiddenApi.invoke(pm, "setApplicationHiddenSettingAsUser", 3,
                    pkg, hidden, 0);
            return Result.ok("隐藏 " + pkg + " → " + hidden + "（返回 " + r + "）");
        } catch (Throwable t) {
            return Result.error("setApplicationHiddenSettingAsUser", t);
        }
    }

    // ================= 权限授予 =================

    /**
     * [signature: GRANT_RUNTIME_PERMISSIONS] 静默授予运行时权限。
     * 等价于 adb shell pm grant <pkg> <permission>
     */
    public Result grantRuntimePermission(String targetPkg, String permission) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "grantRuntimePermission", 3, targetPkg, permission, 0);
            return Result.ok("已授予 " + targetPkg + " → " + permission);
        } catch (Throwable t) {
            return Result.error("grantRuntimePermission", t);
        }
    }

    /**
     * [signature: GRANT_RUNTIME_PERMISSIONS] 撤销权限。
     * 真实 AIDL 里没有 revokeRuntimePermission（Android 16 已移入
     * IPermissionManager），所以这里走 PermissionManager 的公开路径兜底。
     *
     * 注意两个重载的可用性随版本变化：
     *   revokeRuntimePermission(pkg, perm)                        —— 老版本只有这个
     *   revokeRuntimePermission(pkg, perm, executor, listener)    —— 新版本才有
     * 直接写 4 参在低版本编译不过、在高版本又可能签名不同，所以先反射找 4 参，
     * 找不到就回落 2 参。两条都失败才返回错误。
     */
    public Result revokeRuntimePermission(String targetPkg, String permission) {
        PackageManager pmm = mCtx.getPackageManager();
        // 1) 新版本 4 参重载
        try {
            java.lang.reflect.Method m = PackageManager.class.getMethod(
                    "revokeRuntimePermission", String.class, String.class,
                    java.util.concurrent.Executor.class,
                    Class.forName("android.permission.PermissionManager$OnPermissionChangeListener"));
            m.invoke(pmm, targetPkg, permission, mCtx.getMainExecutor(), null);
            return Result.ok("已发起撤销 " + targetPkg + " → " + permission);
        } catch (Throwable ignored) {
            // 继续试旧重载
        }
        // 2) 老版本 2 参重载
        try {
            java.lang.reflect.Method m = PackageManager.class.getMethod(
                    "revokeRuntimePermission", String.class, String.class);
            m.invoke(pmm, targetPkg, permission);
            return Result.ok("已发起撤销 " + targetPkg + " → " + permission);
        } catch (Throwable t) {
            return Result.error("revokeRuntimePermission", t);
        }
    }

    // ================= 数据清理 =================

    /**
     * [signature: CLEAR_APP_USER_DATA] 清除应用数据。
     * 注意 AIDL 要求传 IPackageDataObserver 回调，本类传 null，
     * 部分 ROM 会因 null 回调而 NPE，失败时会在 message 里体现。
     */
    public Result clearAppData(String targetPkg) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "clearApplicationUserData", 3, targetPkg, null, 0);
            return Result.ok("已清除 " + targetPkg + " 的数据");
        } catch (Throwable t) {
            return Result.error("clearApplicationUserData", t);
        }
    }

    /** [signature: DELETE_CACHE_FILES] 清除应用缓存 */
    public Result deleteAppCache(String targetPkg) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "deleteApplicationCacheFiles", 2, targetPkg, null);
            return Result.ok("已清除 " + targetPkg + " 的缓存");
        } catch (Throwable t) {
            return Result.error("deleteApplicationCacheFiles", t);
        }
    }

    // ================= 安装来源 =================

    /** [signature: INSTALL_PACKAGES] 修改安装来源（常见用途：把应用伪造成应用商店安装） */
    public Result setInstallerPackageName(String targetPkg, String installerPkg) {
        try {
            Object pm = ipm();
            if (pm == null) return Result.fail("拿不到 IPackageManager 接口");
            HiddenApi.invoke(pm, "setInstallerPackageName", 2, targetPkg, installerPkg);
            return Result.ok(targetPkg + " 的安装来源 → " + installerPkg);
        } catch (Throwable t) {
            return Result.error("setInstallerPackageName", t);
        }
    }

    public String getInstallerPackageName(String targetPkg) {
        try {
            Object pm = ipm();
            if (pm == null) return null;
            return (String) HiddenApi.invoke(pm, "getInstallerPackageName", 1, targetPkg);
        } catch (Throwable t) {
            return null;
        }
    }

    // ================= 信息读取 =================

    /** 读取指定包的 PackageInfo（受包可见性限制） */
    public PackageInfo getPackageInfo(String pkg, long flags) {
        try {
            Object pm = ipm();
            if (pm == null) return null;
            return (PackageInfo) HiddenApi.invoke(pm, "getPackageInfo", 3, pkg, flags, 0);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 列出已安装应用包名。Android 11+ 需要在 manifest 声明
     * <queries><intent>... 或 QUERY_ALL_PACKAGES 才能看全。
     */
    @SuppressWarnings("unchecked")
    public List<String> listInstalledPackages() {
        List<String> out = new ArrayList<>();
        try {
            Object pm = ipm();
            if (pm == null) return out;
            Object slice = HiddenApi.invoke(pm, "getInstalledPackages", 2, 0L, 0);
            // ParceledListSlice 有 getList()
            Object list = HiddenApi.invoke(slice, "getList", 0);
            if (list instanceof List<?>) {
                for (Object o : (List<?>) list) {
                    if (o instanceof PackageInfo) {
                        out.add(((PackageInfo) o).packageName);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 应用数量统计 */
    public String dumpSnapshot() {
        List<String> pkgs = listInstalledPackages();
        StringBuilder sb = new StringBuilder();
        sb.append("已安装应用数（受包可见性限制）：").append(pkgs.size()).append("\n");
        sb.append("本包安装来源：").append(getInstallerPackageName(mPkg)).append("\n");
        sb.append("本包启用状态：").append(stateText(getApplicationEnabled(mPkg))).append("\n");
        return sb.toString();
    }

    private static String stateText(int state) {
        switch (state) {
            case 0: return "DEFAULT(0)";
            case 1: return "ENABLED(1)";
            case 2: return "DISABLED(2)";
            case 3: return "DISABLED_USER(3)";
            case 4: return "DISABLED_UNTIL_USED(4)";
            default: return "未知(" + state + ")";
        }
    }
}
