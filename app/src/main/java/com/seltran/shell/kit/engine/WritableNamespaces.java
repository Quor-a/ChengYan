package com.seltran.shell.kit.engine;

/**
 * DeviceConfig 可写命名空间白名单 —— 自动生成。
 *
 * 来源: packages/SettingsProvider/src/com/android/providers/settings/
 *       WritableNamespacePrefixes.java
 * 不要手工编辑 —— 重跑 tools/gen_writable_ns.py 即可同步。
 *
 * ── 机制 ──
 *
 * SettingsProvider 的写权限检查分三档:
 *   WRITE_DEVICE_CONFIG            → 全部可写（signature 级）
 *   WRITE_ALLOWLISTED_DEVICE_CONFIG → 只能写白名单前缀
 *   都没有                          → SecurityException
 *
 * 官方注释直说这个白名单是给 adb 用的:
 *   "Namespaces in which any flag can be written with adb.
 *    A security review is required for any prefix that is added
 *    to this list."
 */
public final class WritableNamespaces {

    private static final String[] ALLOWLIST = {
        "accessibility",
        "activity_manager",
        "activity_manager_native_boot",
        "adaptive_charging",
        "adservices",
        "aiai_controlled_releases",
        "alarm_manager",
        "app_cloning",
        "app_compat",
        "app_compat_overrides",
        "app_hibernation",
        "app_standby",
        "appsearch",
        "arc_app_compat",
        "astrea_controlled_releases",
        "attention_manager_service",
        "auto_pin_confirmation",
        "autofill",
        "backup_and_restore",
        "base",
        "battery_saver",
        "biometrics",
        "bluetooth",
        "bluetooth_native",
        "camera_native",
        "captive_portal_login",
        "car",
        "cellular_security",
        "clipboard",
        "codegen_feature_flag_extractor",
        "companion",
        "configuration",
        "connectivity",
        "connectivity_thermal_power_manager",
        "constrain_display_apis",
        "content_capture",
        "credential_manager",
        "device_idle",
        "device_personalization_services",
        "device_policy_manager",
        "devicelock",
        "display_manager",
        "dropbox",
        "edgetpu_native",
        "exo",
        "flipendo",
        "game_driver",
        "game_overlay",
        "gantry",
        "halyard_demo",
        "haptics",
        "hdmi_control",
        "health_fitness",
        "input",
        "input_method",
        "input_native",
        "input_native_boot",
        "intelligence_bubbles",
        "interaction_jank_monitor",
        "ipsec",
        "jobscheduler",
        "kiwi",
        "latency_tracker",
        "launcher",
        "leaked_animator",
        "lmkd_native",
        "location",
        "logcat_manager",
        "low_power_standby",
        "media",
        "media_better_together",
        "media_native",
        "memory_safety_native",
        "memory_safety_native_boot",
        "mglru_native",
        "namespace1",
        "nearby",
        "netd_native",
        "nnapi_native",
        "notification_assistant",
        "odad",
        "on_device_abuse",
        "on_device_personalization",
        "oslo",
        "ota",
        "package_manager_service",
        "permissions",
        "privacy",
        "private_compute_services",
        "profcollect_native_boot",
        "profiling_testing",
        "remote_auth",
        "remote_key_provisioning_native",
        "rollback",
        "rollback_boot",
        "rotation_resolver",
        "runtime",
        "runtime_native",
        "runtime_native_boot",
        "sdk_sandbox",
        "settings_stats",
        "shared",
        "shared_native",
        "shared_native_boot",
        "statsd_java",
        "statsd_java_boot",
        "statsd_native",
        "statsd_native_boot",
        "storage_native_boot",
        "surface_flinger_native_boot",
        "swcodec_native",
        "system_scheduler",
        "system_server_watchdog",
        "system_time",
        "systemui",
        "tare",
        "telephony",
        "testing",
        "tethering",
        "text",
        "textclassifier",
        "touchflow_native",
        "tv_hdr_output_control",
        "twoshay_native",
        "uwb",
        "vcn",
        "vendor_system_native",
        "vendor_system_native_boot",
        "virtualization_framework_native",
        "vpn",
        "wallpaper_content",
        "wear",
        "wearable_sensing",
        "widget",
        "wifi",
        "window_manager",
        "window_manager_native_boot",
        "wrong",
    };

    /** 后台用户被禁用的前缀 */
    private static final String[] DENYLIST = {
        "game_overlay",
    };

    /**
     * 覆盖命名空间。写 device_config_overrides/namespace:flagName
     * 可以覆盖某个 flag 而不改原值。
     *
     * 官方源码里的 TODO 承认它还没暴露为 API:
     *   // TODO(b/388901162): Remove this when the same constant
     *   // is exposed as an API in DeviceConfig.
     */
    public static final String OVERRIDES = "device_config_overrides";

    /** 覆盖项的完整键格式：device_config_overrides/ns:flag */
    public static String overrideKey(String ns, String flag) {
        return OVERRIDES + "/" + ns + ":" + flag;
    }

    public static String[] all() { return ALLOWLIST; }

    public static int count() { return ALLOWLIST.length; }

    /** 该命名空间是否可写（前缀匹配） */
    public static boolean writable(String ns) {
        for (String p : ALLOWLIST) {
            if (ns.equals(p) || ns.startsWith(p)) return true;
        }
        return false;
    }

    /** 后台用户是否被禁 */
    public static boolean deniedForBackgroundUser(String ns) {
        for (String p : DENYLIST) {
            if (ns.startsWith(p)) return true;
        }
        return false;
    }
}
