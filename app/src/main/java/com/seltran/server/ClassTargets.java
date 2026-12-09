package com.seltran.server;

/**
 * 隐藏嵌套类 —— 由 tools/gen_class_targets.py 生成。
 *
 * **只列举和 Class.forName 探测，不实例化、不调用任何方法。**
 * 列出"这个类是否存在"这个事实本身没有副作用。
 *
 * 价值:
 *   1. 反射时类名写错会 ClassNotFoundException。
 *      android.app.AppOpsManager$OpEntry ≠ android.app.OpEntry
 *      差一个宿主前缀，错了不会提示，只报找不到。
 *   2. 枚举 / IntDef 常量往往在嵌套类里，想知道"这个码叫什么"
 *      得先知道它在哪个类。
 *
 * 共 67 个。不要手工编辑。
 */
public final class ClassTargets {

    /** 全限定类名（含 $ 嵌套符） */
    public static final String[] ALL = {
        "android.app.ActivityManager$PendingIntentInfo",
        "android.app.AppOpsManager$AppOpsCollector",
        "android.app.AppOpsManager$AttributedOpEntry",
        "android.app.AppOpsManager$HistoricalOp",
        "android.app.AppOpsManager$HistoricalOps",
        "android.app.AppOpsManager$HistoricalOpsRequest",
        "android.app.AppOpsManager$HistoricalOpsRequest$Builder",
        "android.app.AppOpsManager$HistoricalPackageOps",
        "android.app.AppOpsManager$HistoricalUidOps",
        "android.app.AppOpsManager$NoteOpEvent",
        "android.app.AppOpsManager$NotedOp",
        "android.app.AppOpsManager$OnOpChangedInternalListener",
        "android.app.AppOpsManager$OpEntry",
        "android.app.AppOpsManager$OpEventProxyInfo",
        "android.app.AppOpsManager$PackageOps",
        "android.app.AppOpsManager$PausedNotedAppOpsCollection",
        "android.app.AppOpsManager$RestrictionBypass",
        "android.app.Notification$Colors",
        "android.app.SystemServiceRegistry",
        "android.content.ContentProvider$Transport",
        "android.content.Intent$NestedIntentKey",
        "android.content.pm.PackageInstaller$InstallInfo",
        "android.content.pm.PackageInstaller$PackageParsingException",
        "android.content.pm.PackageInstaller$SessionCallbackDelegate",
        "android.content.pm.PackageManager$DexModuleRegisterCallback",
        "android.content.pm.PackageManager$Flags",
        "android.content.pm.PackageManager$LegacyPackageDeleteObserver",
        "android.content.pm.PackageManager$MoveCallback",
        "android.content.pm.PackageManager$UninstallCompleteCallback",
        "android.content.res.AssetManager$Builder",
        "android.content.res.Resources$AssetManagerUpdateHandler",
        "android.os.BatteryStats",
        "android.os.Parcel$ReadWriteHelper",
        "android.os.PowerManager$LowPowerStandbyPolicy",
        "android.os.PowerManager$LowPowerStandbyPortDescription",
        "android.os.PowerManager$LowPowerStandbyPortsLock",
        "android.os.PowerManager$SleepData",
        "android.os.PowerManager$WakeData",
        "android.os.Process$ProcessStartResult",
        "android.os.ServiceManager",
        "android.os.ServiceManager$ServiceNotFoundException",
        "android.os.SystemProperties",
        "android.os.SystemProperties$Handle",
        "android.os.UserManager$CheckedUserOperationException",
        "android.os.UserManager$EnforcingUser",
        "android.os.UserManager$QueryUserId",
        "android.os.storage.StorageVolume$Builder",
        "android.provider.Settings",
        "android.provider.Settings$Config",
        "android.provider.Settings$Global$Wearable",
        "android.view.Display$Mode$Builder",
        "android.view.SurfaceControl$CieXyz",
        "android.view.SurfaceControl$DesiredDisplayModeSpecs",
        "android.view.SurfaceControl$DisplayMode",
        "android.view.SurfaceControl$DisplayPrimaries",
        "android.view.SurfaceControl$DynamicDisplayInfo",
        "android.view.SurfaceControl$IdleScreenRefreshRateConfig",
        "android.view.SurfaceControl$LockDebuggingTransaction",
        "android.view.SurfaceControl$RefreshRateRange",
        "android.view.SurfaceControl$RefreshRateRanges",
        "android.view.SurfaceControl$StaticDisplayInfo",
        "android.view.SurfaceControl$TrustedPresentationCallback",
        "android.view.WindowManager$InsetsParams",
        "android.view.WindowManagerGlobal",
        "com.android.internal.os.RuntimeInit",
        "com.android.internal.os.ZygoteInit",
        "com.android.server.power.ThermalManagerService",
    };

    private ClassTargets() { }
}
