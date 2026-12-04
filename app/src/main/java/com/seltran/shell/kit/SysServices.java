package com.seltran.shell.kit;

import android.os.IBinder;
import android.os.Parcel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 系统服务总线直连：拿到所有系统服务的原始 Binder 句柄。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * platform/frameworks/base @ android16-release
 * core/java/android/os/ServiceManager.java  （整个类 @hide，共 405+ 行）
 *
 * 真实方法签名（行号对应官方源码）：
 *   169: public static IBinder getService(String name)
 *   198: public static IBinder getServiceOrThrow(String name) throws ServiceNotFoundException
 *   217: public static void    addService(String name, IBinder service)
 *   274: public static IBinder checkService(String name)
 *   295: public static boolean isDeclared(String name)
 *   315: public static String[] getDeclaredInstances(String iface)
 *   333: public static IBinder waitForService(String name)
 *   352: public static IBinder waitForDeclaredService(String name)
 *   362: public static void registerForNotifications(String, IServiceCallback)
 *   374: public static String[] listServices()
 *   388: public static ServiceDebugInfo[] getServiceDebugInfo()
 *   405: public static void initServiceCache(Map<String, IBinder>)
 *
 * 本类经 Fwk 反射代理调用上述方法，运行时用的是系统自己的 ServiceManager，
 * 与直接调用等价，好处是不挂 framework.jar 也能编译。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 两条调用路线                                                          │
 * └──────────────────────────────────────────────────────────────────────┘
 *
 *  路线 A（asInterface）：把 Binder 转成 AIDL 接口对象，像普通对象一样调方法。
 *     需要 HiddenApi.bypass() 成功，因为 $Stub 类在隐藏 API 黑名单里。
 *
 *  路线 B（transact）：★推荐★ 手写 Parcel 直接往 Binder 驱动写字节流。
 *     完全不经过反射，也就不受 hidden API 限制影响，Android 9~17 通吃。
 *     transaction code = AIDL 里方法按声明顺序从 1 开始编号
 *     （oneway void 也算一个，继承的 Stub 默认方法占 1~N）。
 *
 * 注意：两条路线都只是"把请求发出去"，服务端仍会按 UID 查权限。
 *       signature / privileged 档的调用会吃 SecurityException。
 */
public final class SysServices {

    private static final String TAG = "SysServices";

    // ================= 服务句柄 =================

    /**
     * 取服务，取不到返回 null（不抛异常）。
     * 三级降级：ServiceManager.getService → checkService → BinderInternal 硬取。
     */
    public static IBinder getService(String name) {
        IBinder b = Fwk.getService(name);
        if (b != null) return b;
        b = Fwk.checkService(name);
        if (b != null) return b;
        return Fwk.getServiceByHandle0(name);
    }

    /** 取服务，取不到抛异常 */
    public static IBinder getServiceOrThrow(String name) {
        IBinder b = getService(name);
        if (b == null) throw new RuntimeException("服务不存在: " + name);
        return b;
    }

    /** 同步等待某个服务就绪（刚开机时有用），拿不到返回 null */
    public static IBinder waitForService(String name) {
        IBinder b = Fwk.waitForService(name);
        return b != null ? b : getService(name);
    }

    /** checkService 不触发服务启动，只查已注册的，比 getService 更轻量 */
    public static IBinder checkService(String name) {
        return Fwk.checkService(name);
    }

    /** 判断服务名是否在 servicemanager 的 manifest 里声明过 */
    public static boolean isDeclared(String name) {
        return Fwk.isDeclared(name);
    }

    /** 列出当前注册的全部服务名（已排序） */
    public static List<String> listServices() {
        List<String> out = new ArrayList<>();
        String[] names = Fwk.listServices();
        if (names != null) Collections.addAll(out, names);
        Collections.sort(out);
        return out;
    }

    /** 预热服务缓存，减少后续 getService 的 IPC */
    public static void initServiceCache(java.util.Map<String, IBinder> cache) {
        Fwk.initServiceCache(cache);
    }

    /**
     * 列出某接口的全部声明实例。
     *
     * 源码: ServiceManager.java:315
     *   public static String[] getDeclaredInstances(String iface)
     *
     * 同名多实例的服务（如 vendor 分区各 HAL 实现）用接口名能列出全部实例。
     * 接口名形如 android.hardware.vibrator.IVibrator。
     * 拿不到返回 null。
     */
    public static List<String> getDeclaredInstances(String iface) {
        Object r = Fwk.invoke("getDeclaredInstances", 1, iface);
        if (r instanceof String[]) {
            List<String> out = new ArrayList<>();
            Collections.addAll(out, (String[]) r);
            Collections.sort(out);
            return out;
        }
        return null;
    }

    /**
     * 取全部服务的调试信息（含所在进程名）。
     *
     * 源码: ServiceManager.java:388
     *   public static ServiceDebugInfo[] getServiceDebugInfo()
     *
     * ServiceDebugInfo 是 @hide 类，本方法直接返回原始对象数组，
     * 调用方自行反射取字段（name / procName 等）。
     * 拿不到返回 null。
     */
    public static Object[] getServiceDebugInfo() {
        Object r = Fwk.invoke("getServiceDebugInfo", 0);
        return r instanceof Object[] ? (Object[]) r : null;
    }

    /** 同步等待一个已声明的服务就绪 */
    public static IBinder waitForDeclaredService(String name) {
        IBinder b = Fwk.invokeBinder("waitForDeclaredService", 1, name);
        return b != null ? b : getService(name);
    }

    // ================= 路线 A：转接口对象 =================

    public static Object asInterface(String stubClassName, IBinder binder) {
        return HiddenApi.asInterface(stubClassName, binder);
    }

    /**
     * 一步到位：取服务 + 转接口。
     * 例如 asInterface("power", "android.os.IPowerManager")
     */
    public static Object asInterface(String serviceName, String stubClassName) {
        return asInterface(stubClassName, getService(serviceName));
    }

    // ================= 路线 B：直接 transact ★ =================

    public interface ParcelWriter {
        void write(Parcel data) throws Exception;
    }

    /**
     * 绕过所有客户端封装，直接向 Binder 驱动写字节流。
     *
     * @param binder     服务句柄，可用 getService() 获取
     * @param descriptor 接口描述符，如 "android.os.IPowerManager"
     * @param code       方法 transaction code
     * @param writer     写参数；无参数传 null
     * @return 服务端回写的 Parcel，用完必须 recycle()；失败返回 null
     */
    public static Parcel transact(IBinder binder, String descriptor, int code,
                                  ParcelWriter writer) {
        if (binder == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (writer != null) writer.write(data);
            if (!binder.transact(code, data, reply, 0)) {
                reply.recycle();
                return null;
            }
            reply.readException();
            return reply;
        } catch (Throwable t) {
            reply.recycle();
            return null;
        } finally {
            data.recycle();
        }
    }

    /** 返回值是 String 的便捷封装 */
    public static String transactForString(IBinder binder, String descriptor, int code,
                                           ParcelWriter writer) {
        Parcel reply = transact(binder, descriptor, code, writer);
        if (reply == null) return null;
        try {
            return reply.readString();
        } finally {
            reply.recycle();
        }
    }

    /** 返回值是 boolean 的便捷封装 */
    public static Boolean transactForBoolean(IBinder binder, String descriptor, int code,
                                             ParcelWriter writer) {
        Parcel reply = transact(binder, descriptor, code, writer);
        if (reply == null) return null;
        try {
            return reply.readInt() != 0;
        } finally {
            reply.recycle();
        }
    }

    /** 返回值是 int 的便捷封装 */
    public static Integer transactForInt(IBinder binder, String descriptor, int code,
                                         ParcelWriter writer) {
        Parcel reply = transact(binder, descriptor, code, writer);
        if (reply == null) return null;
        try {
            return reply.readInt();
        } finally {
            reply.recycle();
        }
    }

    // ================= 常用服务名常量 =================

    public static final class Name {
        public static final String POWER = "power";
        public static final String ACTIVITY = "activity";
        public static final String PACKAGE = "package";
        public static final String WINDOW = "window";
        public static final String INPUT = "input";
        public static final String STATUS_BAR = "statusbar";
        public static final String CONNECTIVITY = "connectivity";
        public static final String WIFI = "wifi";
        public static final String TELEPHONY = "phone";
        public static final String TELEPHONY_REGISTRY = "telephony.registry";
        public static final String TELEPHONY_SUBSCRIPTION = "telephony_subscription_service";
        public static final String AUDIO = "audio";
        public static final String USER = "user";
        public static final String MOUNT = "mount";
        public static final String USAGE_STATS = "usagestats";
        public static final String DEVICE_POLICY = "device_policy";
        public static final String NOTIFICATION = "notification";
        public static final String BATTERY = "batteryproperties";
        public static final String BATTERY_STATS = "batterystats";
        public static final String SENSOR = "sensorservice";
        public static final String SURFACE_FLINGER = "SurfaceFlinger";
        public static final String DISPLAY = "display";
        public static final String ALARM = "alarm";
        public static final String JOB_SCHEDULER = "jobscheduler";
        public static final String APP_OPS = "appops";
        public static final String NETWORK_POLICY = "netpolicy";
        public static final String NETWORK_STATS = "netstats";
        public static final String NETWORK_MANAGEMENT = "network_management";
        public static final String BLUETOOTH = "bluetooth_manager";
        public static final String LOCATION = "location";
        public static final String VIBRATOR = "vibrator";
        public static final String CAMERA = "media.camera";
        public static final String CLIPBOARD = "clipboard";
        public static final String DROPBOX = "dropbox";
        public static final String USB = "usb";
        public static final String STORAGE_STATS = "storagestats";
        public static final String ROLLBACK = "rollback";
        public static final String GAME = "game";
        public static final String MEDIA_ROUTER = "media_router";
        public static final String MEDIA_SESSION = "media_session";
        public static final String SHORTCUT = "shortcut";
        public static final String LAUNCHER_APPS = "launcherapps";
        public static final String WALLPAPER = "wallpaper";
        public static final String TEXT_SERVICES = "textservices";
        public static final String SECURITY = "security";
        public static final String TRUST = "trust";
        public static final String FINGERPRINT = "fingerprint";
        public static final String PEOPLE = "people";
        public static final String CONTENT = "content";
        public static final String SEARCH = "search";
        public static final String UI_MODE = "uimode";
        public static final String WIFI_P2P = "wifip2p";
        public static final String WIFI_SCANNER = "wifiscanner";
        public static final String WIFI_RTT = "wifirtt";
        public static final String ETHERNET = "ethernet";
        public static final String NSD = "servicediscovery";
        public static final String NFC = "nfc";
        public static final String UWB = "uwb";
        public static final String TETHERING = "tethering";
        public static final String VPN = "vpn_management";
        public static final String IPSEC = "ipsec";
        public static final String SLICE = "slice";
        public static final String AUTOFILL = "autofill";
        public static final String COMPANION_DEVICE = "companiondevice";
        public static final String CONTEXTHUB = "contexthub";
        public static final String TIME_DETECTOR = "time_detector";
        public static final String TIME_ZONE_DETECTOR = "time_zone_detector";
        public static final String SYSTEM_CONFIG = "system_config";
        public static final String DEVICE_IDLE = "deviceidle";
        public static final String PRIVACY = "privacy";
        public static final String PERMISSION = "permissionmgr";
        public static final String ROLE = "role";
        public static final String SPEECH_RECOGNITION = "speech_recognition";
        public static final String VOICE_INTERACTION = "voiceinteraction";
        public static final String CROSS_PROFILE_APPS = "crossprofileapps";
    }

    private SysServices() {
    }
}
