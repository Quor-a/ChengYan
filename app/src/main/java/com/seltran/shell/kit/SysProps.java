package com.seltran.shell.kit;

import java.util.ArrayList;
import java.util.List;

/**
 * 系统属性（getprop / setprop）读写。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * platform/frameworks/base @ android16-release
 * core/java/android/os/SystemProperties.java  (397 行，整个类标注 @hide)
 *
 * 真实方法签名（行号对应官方源码）：
 *   149: public static String  get(String key)
 *   165: public static String  get(String key, String def)
 *   180: public static int     getInt(String key, int def)
 *   195: public static long    getLong(String key, long def)
 *   215: public static boolean getBoolean(String key, boolean def)
 *   230: public static void    set(String key, String val)
 *   248: public static void    addChangeCallback(Runnable callback)
 *   264: public static void    removeChangeCallback(Runnable callback)
 *   349: public static Handle  find(String name)      ← 高性能句柄
 *   361: public static final class Handle
 *         368: String  get()
 *         375: int     getInt(int def)
 *         382: long    getLong(long def)
 *         389: boolean getBoolean(boolean def)
 *
 * 本类通过 Fwk 反射代理调用上述方法，运行时加载的仍是系统自己的
 * SystemProperties 类，与直接调用 SystemProperties.get() 完全等价，
 * 好处是工程不挂 framework.jar 也能编译通过。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 权限说明                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * 读：无限制，任何 App 都能读。这是获取整机信息最直接的通道。
 *
 * 写：Android 8.0 之后 property_service 加入 SELinux 白名单，普通 App
 *     调 set() 基本是静默失败——不崩溃，但值也没写进去。
 *     源码 240 行注释原话："if it was blocked by SELinux. libc will log
 *     the underlying reason"。
 *     另外 ro. 开头的只读属性任何进程都改不动（源码 243 行做了判断）。
 *     属性值超过 PROP_VALUE_MAX(91 字节) 会抛 IllegalArgumentException。
 */
public final class SysProps {

    // ================= 读取 =================

    public static String get(String key) {
        return Fwk.propGet(key);
    }

    public static String get(String key, String def) {
        return Fwk.propGet(key, def);
    }

    public static int getInt(String key, int def) {
        return Fwk.propGetInt(key, def);
    }

    public static long getLong(String key, long def) {
        return Fwk.propGetLong(key, def);
    }

    public static boolean getBoolean(String key, boolean def) {
        return Fwk.propGetBoolean(key, def);
    }

    /** 按 key 是否存在判断（属性未设置时 get 返回空串） */
    public static boolean has(String key) {
        String v = Fwk.propGet(key);
        return v != null && !v.isEmpty();
    }

    /** 批量读取，顺序与入参一致 */
    public static String[] getBatch(String... keys) {
        String[] out = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            out[i] = Fwk.propGet(keys[i]);
        }
        return out;
    }

    // ================= 写入 =================

    /** 写入。普通 App 在 Android 8.0+ 大概率被 SELinux 拦下，需自行回读验证 */
    public static void set(String key, String value) {
        Fwk.propSet(key, value);
    }

    /** 写入并回读，直接告诉你到底写没写进去 */
    public static boolean setAndVerify(String key, String value) {
        Fwk.propSet(key, value);
        return value.equals(Fwk.propGet(key));
    }

    // ================= 变更监听 =================

    /** 注册全局属性变化回调。回调在 binder 线程，禁止耗时操作 */
    public static void addChangeCallback(Runnable callback) {
        Fwk.propAddCallback(callback);
    }

    public static void removeChangeCallback(Runnable callback) {
        Fwk.propRemoveCallback(callback);
    }

    // ================= Handle：高频读优化 =================

    /** 预定位属性句柄，后续重复读取走 native 缓存。属性不存在返回 null */
    public static Object find(String name) {
        return Fwk.propFind(name);
    }

    // ================= 常用属性键 =================

    /** property_service 的约定键名，非 AOSP Java 常量表 */
    public static final class Key {
        // 只读（ro. 前缀，任何进程都改不了）
        public static final String SDK = "ro.build.version.sdk";
        public static final String RELEASE = "ro.build.version.release";
        public static final String CODENAME = "ro.build.version.codename";
        public static final String SECURITY_PATCH = "ro.build.version.security_patch";
        public static final String DEVICE = "ro.product.device";
        public static final String MODEL = "ro.product.model";
        public static final String BRAND = "ro.product.brand";
        public static final String MANUFACTURER = "ro.product.manufacturer";
        public static final String BOARD = "ro.product.board";
        public static final String HARDWARE = "ro.hardware";
        public static final String CPU_ABI = "ro.product.cpu.abi";
        public static final String FINGERPRINT = "ro.build.fingerprint";
        public static final String BUILD_ID = "ro.build.id";
        public static final String BUILD_TYPE = "ro.build.type";
        public static final String BUILD_TAGS = "ro.build.tags";
        public static final String SERIAL = "ro.serialno";
        public static final String BOOTLOADER = "ro.bootloader";
        public static final String TREBLE_ENABLED = "ro.treble.enabled";
        public static final String DEBUGGABLE = "ro.debuggable";
        public static final String SECURE = "ro.secure";

        // 运行时状态（sys. 前缀，重启丢失）
        public static final String BOOT_COMPLETED = "sys.boot_completed";
        public static final String USB_STATE = "sys.usb.state";
        public static final String USB_CONFIG = "sys.usb.config";
        public static final String BOOT_REASON = "sys.boot.reason";
        public static final String SHUTDOWN_REQUESTED = "sys.shutdown.requested";
        public static final String POWERCTL = "sys.powerctl";

        // 持久化（persist. 前缀，重启保留）
        public static final String ADB_TCP_PORT = "persist.adb.tcp.port";
        public static final String SYS_TIMEZONE = "persist.sys.timezone";
        public static final String SYS_LANGUAGE = "persist.sys.language";
        public static final String SYS_COUNTRY = "persist.sys.country";
        public static final String HIDDEN_API_POLICY = "persist.sys.hiddenapi.policy";
        public static final String DEBUG_FORCE_RTL = "debug.force_rtl";
        public static final String DEBUG_LAYOUT = "debug.layout";
        public static final String DALVIK_VM_HEAP = "dalvik.vm.heapsize";

        // 服务状态（init.svc.* 由 init 维护）
        public static final String SVC_ZYGOTE = "init.svc.zygote";
        public static final String SVC_SURFACEFLINGER = "init.svc.surfaceflinger";
        public static final String SVC_BOOTANIM = "init.svc.bootanim";
        public static final String BOOTANIM_EXIT = "service.bootanim.exit";

        // 网络
        public static final String WIFI_INTERFACE = "wifi.interface";
        public static final String GLOBAL_HTTP_PROXY = "global.http.proxy";

        // 虚拟按键 / 导航栏（部分 ROM 可写）
        public static final String QEMU_NAV_KEYS = "qemu.hw.mainkeys";
    }

    // ================= 快照 =================

    /** 汇总一份整机属性快照 */
    public static String dumpSnapshot() {
        String[][] pairs = {
                {"机型 MODEL", Key.MODEL},
                {"品牌 BRAND", Key.BRAND},
                {"厂商", Key.MANUFACTURER},
                {"设备 DEVICE", Key.DEVICE},
                {"主板 BOARD", Key.BOARD},
                {"Android 版本", Key.RELEASE},
                {"SDK", Key.SDK},
                {"安全补丁", Key.SECURITY_PATCH},
                {"指纹 FINGERPRINT", Key.FINGERPRINT},
                {"Build ID", Key.BUILD_ID},
                {"Build 类型", Key.BUILD_TYPE},
                {"硬件", Key.HARDWARE},
                {"ABI", Key.CPU_ABI},
                {"开机完成", Key.BOOT_COMPLETED},
                {"开机原因", Key.BOOT_REASON},
                {"ro.debuggable", Key.DEBUGGABLE},
                {"ro.secure", Key.SECURE},
                {"zygote 状态", Key.SVC_ZYGOTE},
                {"surfaceflinger", Key.SVC_SURFACEFLINGER},
                {"时区", Key.SYS_TIMEZONE},
        };
        StringBuilder sb = new StringBuilder();
        for (String[] p : pairs) {
            sb.append(String.format("%-18s= %s%n", p[0], get(p[1], "(未设置)")));
        }
        return sb.toString();
    }

    /** 从候选列表里筛出带指定前缀的键，调试用 */
    public static List<String> withPrefix(String prefix, String[] candidates) {
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c != null && c.startsWith(prefix)) out.add(c);
        }
        return out;
    }

    private SysProps() {
    }
}
