package com.seltran.shell.kit;

import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Method;

/**
 * framework 隐藏类的反射代理层。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 为什么要有这一层                                                      │
 * └──────────────────────────────────────────────────────────────────────┘
 * android.os.SystemProperties 和 android.os.ServiceManager 在整个类级别
 * 标注了 @hide，SDK 提供的 android.jar 把它们的符号全部删掉了，
 * 所以直接写 SystemProperties.get(...) 在普通工程里**编译不过**。
 *
 * 常见解法是挂 framework.jar（compileOnly，不打进 APK），本工程也支持。
 * 但 framework.jar 需要从设备或 AOSP 编译产物里取，很多人手头没有。
 *
 * 这一层用反射调用**同一批系统类、同一批方法**，效果与直接调用完全等价：
 *   - 运行时加载的依然是 bootclasspath 里系统自己的 SystemProperties
 *   - 调的依然是源码里那几个 public static 方法
 *   - 唯一差别是不产生编译期符号依赖，因此工程开箱即可编译
 *
 * 如果你已经挂好了 framework.jar，完全可以在业务代码里直接写
 *   SystemProperties.get("ro.build.fingerprint")
 * 与本层调用结果一致，二者可混用。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 对应源码                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * core/java/android/os/SystemProperties.java  （397 行，全类 @hide）
 * core/java/android/os/ServiceManager.java     （405+ 行，全类 @hide）
 */
public final class Fwk {

    private static final String SYSTEM_PROPERTIES = "android.os.SystemProperties";
    private static final String SERVICE_MANAGER = "android.os.ServiceManager";

    private static Class<?> sSysProps;
    private static Class<?> sServiceManager;

    /** 缓存反射出来的方法，避免每次查找 */
    private static final java.util.HashMap<String, Method> sCache = new java.util.HashMap<>();

    static {
        HiddenApi.bypass();
        try {
            sSysProps = Class.forName(SYSTEM_PROPERTIES);
        } catch (Throwable ignored) {
        }
        try {
            sServiceManager = Class.forName(SERVICE_MANAGER);
        } catch (Throwable ignored) {
        }
    }

    public static boolean available() {
        return sSysProps != null && sServiceManager != null;
    }

    private static Method method(Class<?> cls, String name, Class<?>... params) {
        String key = cls.getName() + "#" + name;
        Method m = sCache.get(key);
        if (m != null) return m;
        try {
            m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            sCache.put(key, m);
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object call(Class<?> cls, String name, Class<?>[] params, Object... args) {
        if (cls == null) return null;
        try {
            Method m = method(cls, name, params);
            if (m == null) return null;
            return m.invoke(null, args);
        } catch (Throwable t) {
            return null;
        }
    }

    // ==================================================================
    //  android.os.SystemProperties
    // ==================================================================

    /** 对应源码 149 行：get(String key) */
    public static String propGet(String key) {
        Object r = call(sSysProps, "get", new Class[]{String.class}, key);
        return r == null ? "" : (String) r;
    }

    /** 对应源码 165 行：get(String key, String def) */
    public static String propGet(String key, String def) {
        Object r = call(sSysProps, "get", new Class[]{String.class, String.class}, key, def);
        return r == null ? def : (String) r;
    }

    /** 对应源码 180 行：getInt(String key, int def) */
    public static int propGetInt(String key, int def) {
        Object r = call(sSysProps, "getInt", new Class[]{String.class, int.class}, key, def);
        return r instanceof Integer ? (Integer) r : def;
    }

    /** 对应源码 195 行：getLong(String key, long def) */
    public static long propGetLong(String key, long def) {
        Object r = call(sSysProps, "getLong", new Class[]{String.class, long.class}, key, def);
        return r instanceof Long ? (Long) r : def;
    }

    /** 对应源码 215 行：getBoolean(String key, boolean def) */
    public static boolean propGetBoolean(String key, boolean def) {
        Object r = call(sSysProps, "getBoolean",
                new Class[]{String.class, boolean.class}, key, def);
        return r instanceof Boolean ? (Boolean) r : def;
    }

    /** 对应源码 230 行：set(String key, String val) */
    public static void propSet(String key, String value) {
        call(sSysProps, "set", new Class[]{String.class, String.class}, key, value);
    }

    /** 对应源码 248 行：addChangeCallback(Runnable) */
    public static boolean propAddCallback(Runnable cb) {
        return call(sSysProps, "addChangeCallback", new Class[]{Runnable.class}, cb) != null;
    }

    /** 对应源码 264 行：removeChangeCallback(Runnable) */
    public static void propRemoveCallback(Runnable cb) {
        call(sSysProps, "removeChangeCallback", new Class[]{Runnable.class}, cb);
    }

    /** 对应源码 349 行：find(String name) → Handle，找不到返回 null */
    public static Object propFind(String name) {
        return call(sSysProps, "find", new Class[]{String.class}, name);
    }

    // ==================================================================
    //  android.os.ServiceManager
    // ==================================================================

    /** 对应源码 169 行：getService(String name) */
    public static IBinder getService(String name) {
        Object r = call(sServiceManager, "getService", new Class[]{String.class}, name);
        return r instanceof IBinder ? (IBinder) r : null;
    }

    /** 对应源码 274 行：checkService(String name)，不触发服务启动 */
    public static IBinder checkService(String name) {
        Object r = call(sServiceManager, "checkService", new Class[]{String.class}, name);
        return r instanceof IBinder ? (IBinder) r : null;
    }

    /** 对应源码 333 行：waitForService(String name) */
    public static IBinder waitForService(String name) {
        Object r = call(sServiceManager, "waitForService", new Class[]{String.class}, name);
        return r instanceof IBinder ? (IBinder) r : null;
    }

    /** 对应源码 374 行：listServices() */
    public static String[] listServices() {
        Object r = call(sServiceManager, "listServices", new Class[0]);
        return r instanceof String[] ? (String[]) r : new String[0];
    }

    /** 对应源码 295 行：isDeclared(String name) */
    public static boolean isDeclared(String name) {
        Object r = call(sServiceManager, "isDeclared", new Class[]{String.class}, name);
        return r instanceof Boolean && (Boolean) r;
    }

    /** 对应源码 405 行：initServiceCache(Map<String, IBinder>) */
    public static void initServiceCache(java.util.Map<String, IBinder> cache) {
        call(sServiceManager, "initServiceCache", new Class[]{java.util.Map.class}, cache);
    }

    /**
     * 通用反射：调 ServiceManager 上任意静态方法。
     *
     * 用于那些不常用、没必要单独封装的方法，比如
     * getDeclaredInstances(String) / getServiceDebugInfo()。
     *
     * @param method 方法名
     * @param argCount 参数个数（用于找对重载）
     * @param args 参数
     * @return 返回值；失败或不存在返回 null
     */
    public static Object invoke(String method, int argCount, Object... args) {
        if (sServiceManager == null) return null;
        try {
            for (java.lang.reflect.Method m : sServiceManager.getDeclaredMethods()) {
                if (!m.getName().equals(method)) continue;
                if (m.getParameterTypes().length != argCount) continue;
                m.setAccessible(true);
                return m.invoke(null, args);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 同上，但只接受返回 IBinder 的调用。
     * 用于 waitForDeclaredService 之类返回句柄的方法。
     */
    public static IBinder invokeBinder(String method, int argCount, Object... args) {
        Object r = invoke(method, argCount, args);
        return r instanceof IBinder ? (IBinder) r : null;
    }

    /**
     * 终极兜底：连反射都拿不到 ServiceManager 时，
     * 通过 Binder 内部机制硬取 servicemanager（其 handle 恒为 0）。
     * 这条路不依赖任何 Java 层符号。
     */
    public static IBinder getServiceByHandle0(String name) {
        try {
            Method m = Class.forName("android.os.BinderInternal")
                    .getDeclaredMethod("getContextObject");
            m.setAccessible(true);
            IBinder context = (IBinder) m.invoke(null);
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken("android.os.IServiceManager");
                data.writeString(name);
                context.transact(GET_SERVICE_TRANSACTION, data, reply, 0);
                reply.readException();
                return reply.readStrongBinder();
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** IServiceManager.getService 在 AIDL 里的 transaction code */
    private static final int GET_SERVICE_TRANSACTION = 1;

    private Fwk() {
    }
}
