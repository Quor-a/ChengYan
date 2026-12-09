package com.seltran.shell.kit;

/**
 * ActivityManager 常量（AOSP 官方源码提取）
 *
 * 由 tools/gen_constants.py 从 AOSP 官方源码程序化提取，
 * 来源: core/java/android/app/ActivityManager.java
 * 不要手工编辑——重新跑脚本即可同步。
 */
public final class AmKeys {

    // ── 下面三个是 AOSP ActivityManager 的 private static final，公开 SDK 拿不到。
    //    数值取自 aosp-sources/core/java/android/app/ActivityManager.java:162-166
    //    （android16-release），START_* 一整组错误码都以它们为基准偏移。
    private static final int FIRST_START_FATAL_ERROR_CODE = -100;
    private static final int FIRST_START_SUCCESS_CODE = 0;
    private static final int FIRST_START_NON_FATAL_ERROR_CODE = 100;

    public static final String META_HOME_ALTERNATE = "android.app.home.alternate";
    public static final int START_VOICE_HIDDEN_SESSION = FIRST_START_FATAL_ERROR_CODE;
    public static final int START_VOICE_NOT_ACTIVE_SESSION = FIRST_START_FATAL_ERROR_CODE + 1;
    public static final int START_NOT_CURRENT_USER_ACTIVITY = FIRST_START_FATAL_ERROR_CODE + 2;
    public static final int START_NOT_VOICE_COMPATIBLE = FIRST_START_FATAL_ERROR_CODE + 3;
    public static final int START_CANCELED = FIRST_START_FATAL_ERROR_CODE + 4;
    public static final int START_NOT_ACTIVITY = FIRST_START_FATAL_ERROR_CODE + 5;
    public static final int START_PERMISSION_DENIED = FIRST_START_FATAL_ERROR_CODE + 6;
    public static final int START_FORWARD_AND_REQUEST_CONFLICT = FIRST_START_FATAL_ERROR_CODE + 7;
    public static final int START_CLASS_NOT_FOUND = FIRST_START_FATAL_ERROR_CODE + 8;
    public static final int START_INTENT_NOT_RESOLVED = FIRST_START_FATAL_ERROR_CODE + 9;
    public static final int START_ASSISTANT_HIDDEN_SESSION = FIRST_START_FATAL_ERROR_CODE + 10;
    public static final int START_ASSISTANT_NOT_ACTIVE_SESSION = FIRST_START_FATAL_ERROR_CODE + 11;
    public static final int START_SUCCESS = FIRST_START_SUCCESS_CODE;
    public static final int START_RETURN_INTENT_TO_CALLER = FIRST_START_SUCCESS_CODE + 1;
    public static final int START_TASK_TO_FRONT = FIRST_START_SUCCESS_CODE + 2;
    public static final int START_DELIVERED_TO_TOP = FIRST_START_SUCCESS_CODE + 3;
    public static final int START_SWITCHES_CANCELED = FIRST_START_NON_FATAL_ERROR_CODE;
    public static final int START_RETURN_LOCK_TASK_MODE_VIOLATION = FIRST_START_NON_FATAL_ERROR_CODE + 1;
    public static final int START_ABORTED = FIRST_START_NON_FATAL_ERROR_CODE + 2;
    public static final int BROADCAST_SUCCESS = 0;
    public static final int BROADCAST_STICKY_CANT_HAVE_PERMISSION = -1;
    public static final int BROADCAST_FAILED_USER_STOPPED = -2;
    public static final int INTENT_SENDER_UNKNOWN = 0;
    public static final int INTENT_SENDER_BROADCAST = 1;
    public static final int INTENT_SENDER_ACTIVITY = 2;
    public static final int INTENT_SENDER_ACTIVITY_RESULT = 3;
    public static final int INTENT_SENDER_SERVICE = 4;
    public static final int INTENT_SENDER_FOREGROUND_SERVICE = 5;
    public static final int USER_OP_SUCCESS = 0;
    public static final int USER_OP_UNKNOWN_USER = -1;
    public static final int USER_OP_IS_CURRENT = -2;
    public static final int USER_OP_ERROR_IS_SYSTEM = -3;
    public static final int USER_OP_ERROR_RELATED_USERS_CANNOT_STOP = -4;
    /**
     * PROCESS_STATE_* 在公开 SDK（android.jar）里是 @hide —— 编译期连常量值都没有，
     * 直接写 ActivityManager.PROCESS_STATE_TOP 会编译不过。
     *
     * 所以运行时反射读真实字段：读到的就是这个 ROM 当前真值。
     * 反射失败才退回 AOSP ProcessStateEnum.aidl 的声明顺序（见每行第二个参数）——
     * 硬编码不做首选，是因为不同版本可能在中间插入新状态，硬编码会静默错位。
     */
    private static int ps(String name, int aospFallback) {
        try {
            return android.app.ActivityManager.class.getField(name).getInt(null);
        } catch (Throwable t) {
            return aospFallback;
        }
    }

    public static final int PROCESS_STATE_UNKNOWN = ps("PROCESS_STATE_UNKNOWN", -1);
    public static final int PROCESS_STATE_PERSISTENT = ps("PROCESS_STATE_PERSISTENT", 0);
    public static final int PROCESS_STATE_PERSISTENT_UI = ps("PROCESS_STATE_PERSISTENT_UI", 1);
    public static final int PROCESS_STATE_TOP = ps("PROCESS_STATE_TOP", 2);
    public static final int PROCESS_STATE_BOUND_TOP = ps("PROCESS_STATE_BOUND_TOP", 3);
    public static final int PROCESS_STATE_FOREGROUND_SERVICE = ps("PROCESS_STATE_FOREGROUND_SERVICE", 4);
    public static final int PROCESS_STATE_BOUND_FOREGROUND_SERVICE = ps("PROCESS_STATE_BOUND_FOREGROUND_SERVICE", 5);
    public static final int PROCESS_STATE_IMPORTANT_FOREGROUND = ps("PROCESS_STATE_IMPORTANT_FOREGROUND", 6);
    public static final int PROCESS_STATE_IMPORTANT_BACKGROUND = ps("PROCESS_STATE_IMPORTANT_BACKGROUND", 7);
    public static final int PROCESS_STATE_TRANSIENT_BACKGROUND = ps("PROCESS_STATE_TRANSIENT_BACKGROUND", 8);
    public static final int PROCESS_STATE_BACKUP = ps("PROCESS_STATE_BACKUP", 9);
    public static final int PROCESS_STATE_SERVICE = ps("PROCESS_STATE_SERVICE", 10);
    public static final int PROCESS_STATE_RECEIVER = ps("PROCESS_STATE_RECEIVER", 11);
    public static final int PROCESS_STATE_TOP_SLEEPING = ps("PROCESS_STATE_TOP_SLEEPING", 12);
    public static final int PROCESS_STATE_HEAVY_WEIGHT = ps("PROCESS_STATE_HEAVY_WEIGHT", 13);
    public static final int PROCESS_STATE_HOME = ps("PROCESS_STATE_HOME", 14);
    public static final int PROCESS_STATE_LAST_ACTIVITY = ps("PROCESS_STATE_LAST_ACTIVITY", 15);
    public static final int PROCESS_STATE_CACHED_ACTIVITY = ps("PROCESS_STATE_CACHED_ACTIVITY", 16);
    public static final int PROCESS_STATE_CACHED_ACTIVITY_CLIENT = ps("PROCESS_STATE_CACHED_ACTIVITY_CLIENT", 17);
    public static final int PROCESS_STATE_CACHED_RECENT = ps("PROCESS_STATE_CACHED_RECENT", 18);
    public static final int PROCESS_STATE_CACHED_EMPTY = ps("PROCESS_STATE_CACHED_EMPTY", 19);
    public static final int PROCESS_STATE_NONEXISTENT = ps("PROCESS_STATE_NONEXISTENT", 20);
    public static final int FOREGROUND_SERVICE_API_TYPE_CAMERA = 1;
    public static final int FOREGROUND_SERVICE_API_TYPE_BLUETOOTH = 2;
    public static final int FOREGROUND_SERVICE_API_TYPE_LOCATION = 3;
    public static final int FOREGROUND_SERVICE_API_TYPE_MEDIA_PLAYBACK = 4;
    public static final int FOREGROUND_SERVICE_API_TYPE_AUDIO = 5;
    public static final int FOREGROUND_SERVICE_API_TYPE_MICROPHONE = 6;
    public static final int FOREGROUND_SERVICE_API_TYPE_PHONE_CALL = 7;
    public static final int FOREGROUND_SERVICE_API_TYPE_USB = 8;
    public static final int FOREGROUND_SERVICE_API_TYPE_CDM = 9;
    public static final int FOREGROUND_SERVICE_API_EVENT_BEGIN = 1;
    public static final int FOREGROUND_SERVICE_API_EVENT_END = 2;
    public static final int PROCESS_CAPABILITY_NONE = 0;
    public static final int ASSIST_CONTEXT_BASIC = 0;
    public static final int ASSIST_CONTEXT_FULL = 1;
    public static final int ASSIST_CONTEXT_AUTOFILL = 2;
    public static final int ASSIST_CONTEXT_CONTENT = 3;
    public static final int APP_START_MODE_NORMAL = 0;
    public static final int APP_START_MODE_DELAYED = 1;
    public static final int APP_START_MODE_DELAYED_RIGID = 2;
    public static final int APP_START_MODE_DISABLED = 3;
    public static final int LOCK_TASK_MODE_NONE = 0;
    public static final int LOCK_TASK_MODE_LOCKED = 1;
    public static final int LOCK_TASK_MODE_PINNED = 2;
    public static final int COMPAT_MODE_ALWAYS = -1;
    public static final int COMPAT_MODE_NEVER = -2;
    public static final int COMPAT_MODE_UNKNOWN = -3;
    public static final int COMPAT_MODE_DISABLED = 0;
    public static final int COMPAT_MODE_ENABLED = 1;
    public static final int COMPAT_MODE_TOGGLE = 2;
    public static final long DROP_CLOSE_SYSTEM_DIALOGS = 174664120L;
    public static final long LOCK_DOWN_CLOSE_SYSTEM_DIALOGS = 174664365L;
    public static final int RESTRICTION_LEVEL_UNKNOWN = 0;
    public static final int RESTRICTION_LEVEL_UNRESTRICTED = 10;
    public static final int RESTRICTION_LEVEL_EXEMPTED = 20;
    public static final int RESTRICTION_LEVEL_ADAPTIVE_BUCKET = 30;
    public static final int RESTRICTION_LEVEL_RESTRICTED_BUCKET = 40;
    public static final int RESTRICTION_LEVEL_BACKGROUND_RESTRICTED = 50;
    public static final int RESTRICTION_LEVEL_FORCE_STOPPED = 60;
    public static final int RESTRICTION_LEVEL_USER_LAUNCH_ONLY = 70;
    public static final int RESTRICTION_LEVEL_CUSTOM = 90;
    public static final int RESTRICTION_LEVEL_MAX = 100;
    public static final int RESTRICTION_SUBREASON_MAX_LENGTH = 16;
    public static final int RESTRICTION_REASON_DEFAULT = 1;
    public static final int RESTRICTION_REASON_DORMANT = 2;
    public static final int RESTRICTION_REASON_USAGE = 3;
    public static final int RESTRICTION_REASON_USER = 4;
    public static final int RESTRICTION_REASON_SYSTEM_HEALTH = 5;
    public static final int RESTRICTION_REASON_POLICY = 6;
    public static final int RESTRICTION_REASON_OTHER = 7;
    public static final int RESTRICTION_SOURCE_USER = 1;
    public static final int RESTRICTION_SOURCE_USER_NUDGED = 2;
    public static final int RESTRICTION_SOURCE_SYSTEM = 3;
    public static final int RESTRICTION_SOURCE_COMMAND_LINE = 4;
    public static final int RESTRICTION_SOURCE_REMOTE_TRIGGER = 5;
    public static final int STOP_USER_ON_SWITCH_DEFAULT = -1;
    public static final int STOP_USER_ON_SWITCH_TRUE = 1;
    public static final int STOP_USER_ON_SWITCH_FALSE = 0;
    public static final String ACTION_REPORT_HEAP_LIMIT = "android.app.action.REPORT_HEAP_LIMIT";
    public static final int PROCESS_CAPABILITY_FOREGROUND_LOCATION = 1 << 0;
    public static final int PROCESS_CAPABILITY_FOREGROUND_CAMERA = 1 << 1;
    public static final int PROCESS_CAPABILITY_FOREGROUND_MICROPHONE = 1 << 2;
    public static final int PROCESS_CAPABILITY_POWER_RESTRICTED_NETWORK = 1 << 3;
    public static final int PROCESS_CAPABILITY_BFSL = 1 << 4;
    public static final int PROCESS_CAPABILITY_USER_RESTRICTED_NETWORK = 1 << 5;
    public static final int PROCESS_CAPABILITY_FOREGROUND_AUDIO_CONTROL = 1 << 6;
    public static final int PROCESS_CAPABILITY_CPU_TIME = 1 << 7;

    // ── TaskDescription（1 个）──
    public static final class TaskDescription {
        public static final String ATTR_TASKDESCRIPTION_PREFIX = "task_description_";
    }

    // ── ProcessErrorStateInfo（3 个）──
    public static final class ProcessErrorStateInfo {
        public static final int NO_ERROR = 0;
        public static final int CRASHED = 1;
        public static final int NOT_RESPONDING = 2;
    }

    // ── RunningAppProcessInfo（17 个）──
    public static final class RunningAppProcessInfo {
        public static final int IMPORTANCE_FOREGROUND = 100;
        public static final int IMPORTANCE_FOREGROUND_SERVICE = 125;
        public static final int IMPORTANCE_TOP_SLEEPING_PRE_28 = 150;
        public static final int IMPORTANCE_VISIBLE = 200;
        public static final int IMPORTANCE_PERCEPTIBLE_PRE_26 = 130;
        public static final int IMPORTANCE_PERCEPTIBLE = 230;
        public static final int IMPORTANCE_CANT_SAVE_STATE_PRE_26 = 170;
        public static final int IMPORTANCE_SERVICE = 300;
        public static final int IMPORTANCE_TOP_SLEEPING = 325;
        public static final int IMPORTANCE_CANT_SAVE_STATE = 350;
        public static final int IMPORTANCE_CACHED = 400;
        public static final int IMPORTANCE_BACKGROUND = IMPORTANCE_CACHED;
        public static final int IMPORTANCE_EMPTY = 500;
        public static final int IMPORTANCE_GONE = 1000;
        public static final int REASON_UNKNOWN = 0;
        public static final int REASON_PROVIDER_IN_USE = 1;
        public static final int REASON_SERVICE_IN_USE = 2;
    }

    private AmKeys() {}

    // PROCESS_CAPABILITY_ALL 依赖本文件后部声明的常量，因此移到类末尾（否则 illegal forward reference）
    public static final int PROCESS_CAPABILITY_ALL = PROCESS_CAPABILITY_FOREGROUND_LOCATION
            | PROCESS_CAPABILITY_FOREGROUND_CAMERA
            | PROCESS_CAPABILITY_FOREGROUND_MICROPHONE
            | PROCESS_CAPABILITY_POWER_RESTRICTED_NETWORK
            | PROCESS_CAPABILITY_BFSL
            | PROCESS_CAPABILITY_USER_RESTRICTED_NETWORK
            | PROCESS_CAPABILITY_FOREGROUND_AUDIO_CONTROL
            | PROCESS_CAPABILITY_CPU_TIME;

    // PROCESS_CAPABILITY_ALL_IMPLICIT 依赖本文件后部声明的常量，因此移到类末尾（否则 illegal forward reference）
    public static final int PROCESS_CAPABILITY_ALL_IMPLICIT = PROCESS_CAPABILITY_FOREGROUND_CAMERA
            | PROCESS_CAPABILITY_FOREGROUND_MICROPHONE;

    // MIN_PROCESS_STATE 依赖本文件后部声明的常量，因此移到类末尾（否则 illegal forward reference）
    public static final int MIN_PROCESS_STATE = PROCESS_STATE_PERSISTENT;

    // MAX_PROCESS_STATE 依赖本文件后部声明的常量，因此移到类末尾（否则 illegal forward reference）
    public static final int MAX_PROCESS_STATE = PROCESS_STATE_NONEXISTENT;
}