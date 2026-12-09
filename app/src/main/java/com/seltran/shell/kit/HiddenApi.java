package com.seltran.shell.kit;

import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * 解除 Android 9 (API 28) 起的隐藏 API（非 SDK 接口）访问限制。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * dalvik.system.VMRuntime.setHiddenApiExemptions(String[])
 *   位于 platform/libcore/dalvik/src/main/java/dalvik/system/VMRuntime.java
 *
 * 工作机制：ART 维护一张"豁免前缀"表，对前缀匹配的类跳过 hidden API
 * (greylist / blacklist) 检查。传入 "L" 即可豁免全部类，因为 JVM 类型
 * 描述符中对象类型一律以 L 开头（例如 Landroid/os/SystemProperties;）。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 为什么必须"双重反射"                                                  │
 * └──────────────────────────────────────────────────────────────────────┘
 * 直接 Class.forName("dalvik.system.VMRuntime") 拿到的 Method 对象，
 * 在调用 invoke() 时仍会走 hidden API 校验。但先用普通反射拿到
 * Class.getDeclaredMethod 这个 Method 对象，再通过它间接触发，
 * 走的是 ART 的反射后门路径，能绕过第一层拦截。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 有效性边界（实测与官方文档一致）                                       │
 * └──────────────────────────────────────────────────────────────────────┘
 * - Android 9~13：普通 release 包通常有效。
 * - Android 14+：Google 收紧，release 包不保证生效；
 *   android:debuggable="true" 的构建成功率显著更高。
 * - Android 16/17：ART 内部结构变更，依赖 java.lang 私有字段的第三方库
 *   （如 HiddenApiBypass 旧版）可能崩溃；本类只用 VMRuntime，
 *   不碰 java.lang 私有结构，风险相对可控。
 *
 * 因此对于真正要用的能力，优先走 SysServices.transact()——
 * 那是纯 Binder 字节流写入，完全不经过反射，不受本类成败影响。
 */
public final class HiddenApi {

    private static final String TAG = "HiddenApi";

    /** 0=未知 1=成功 -1=失败 */
    private static volatile int sState = 0;

    /** 实际生效的绕过方式，便于界面上显示 */
    private static volatile String sMethod = "未尝试";

    /**
     * 解除隐藏 API 限制。建议在 Application.attachBaseContext() 最早处调用。
     *
     * @return 是否解除成功
     */
    public static synchronized boolean bypass() {
        if (sState != 0) return sState == 1;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // Android 9 之前没有 hidden API 限制机制
            sState = 1;
            sMethod = "无需绕过（API " + Build.VERSION.SDK_INT + " < 28）";
            return true;
        }

        if (tryAllExempt()) {
            sState = 1;
            sMethod = "VMRuntime.setHiddenApiExemptions(\"L\")";
            return true;
        }

        if (tryPrefixExempt()) {
            sState = 1;
            sMethod = "VMRuntime.setHiddenApiExemptions(多前缀)";
            return true;
        }

        sState = -1;
        sMethod = "全部失败，请改用 SysServices.transact() 或 debug 构建";
        Log.w(TAG, sMethod);
        return false;
    }

    public static boolean isBypassed() {
        return sState == 1;
    }

    public static String getMethod() {
        return sMethod;
    }

    /** 强制重置状态，重新尝试（用于运行时反复验证） */
    public static synchronized void reset() {
        sState = 0;
        sMethod = "未尝试";
    }

    // ==================================================================
    // 方案一：一次性豁免全部类（传 "L"）
    // ==================================================================

    private static boolean tryAllExempt() {
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod(
                    "getDeclaredMethod", String.class, Class[].class);

            Class<?> vmRuntimeCls = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            Method getRuntime = (Method) getDeclaredMethod.invoke(
                    vmRuntimeCls, "getRuntime", new Class[0]);
            Method setExemptions = (Method) getDeclaredMethod.invoke(
                    vmRuntimeCls, "setHiddenApiExemptions", new Class[]{String[].class});

            Object vmRuntime = getRuntime.invoke(null);
            setExemptions.invoke(vmRuntime, new Object[]{new String[]{"L"}});
            return true;
        } catch (Throwable t) {
            Log.d(TAG, "方案一失败: " + t);
            return false;
        }
    }

    // ==================================================================
    // 方案二：分前缀豁免（某些 ROM 拦截了 "L" 这种通配写法）
    // ==================================================================

    private static boolean tryPrefixExempt() {
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod(
                    "getDeclaredMethod", String.class, Class[].class);

            Class<?> vmRuntimeCls = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            Method getRuntime = (Method) getDeclaredMethod.invoke(
                    vmRuntimeCls, "getRuntime", new Class[0]);
            Method setExemptions = (Method) getDeclaredMethod.invoke(
                    vmRuntimeCls, "setHiddenApiExemptions", new Class[]{String[].class});

            Object vmRuntime = getRuntime.invoke(null);
            String[] prefixes = {
                    "Landroid",      // framework 全部类
                    "Lcom/android",  // 内部实现类
                    "Ldalvik",       // ART / libcore
                    "Ljava",
                    "Lsun",
                    "Llibcore",
            };
            setExemptions.invoke(vmRuntime, new Object[]{prefixes});
            return true;
        } catch (Throwable t) {
            Log.d(TAG, "方案二失败: " + t);
            return false;
        }
    }

    // ==================================================================
    // 辅助：把一个 IBinder 转成 AIDL 接口对象
    // ==================================================================

    /**
     * 通过 AIDL 生成的 $Stub.asInterface() 把 Binder 转成业务接口。
     * 例如 asInterface("android.os.IPowerManager", binder)。
     *
     * 需先 bypass() 成功，否则 IPowerManager$Stub 本身就在黑名单里。
     * 拿不到时请改用 SysServices.transact() 手写 Parcel。
     */
    public static Object asInterface(String stubClassName, android.os.IBinder binder) {
        if (binder == null) return null;
        try {
            Class<?> stub = Class.forName(stubClassName + "$Stub");
            Method m = stub.getDeclaredMethod("asInterface", android.os.IBinder.class);
            m.setAccessible(true);
            return m.invoke(null, binder);
        } catch (Throwable t) {
            Log.d(TAG, "asInterface 失败 " + stubClassName + ": " + t);
            return null;
        }
    }

    /**
     * 反射调用指定对象上的方法，自动匹配参数个数，
     * 用于适配不同 Android 版本之间重载签名的差异。
     */
    public static Object invoke(Object target, String name, int argCount, Object... args) {
        if (target == null) return null;
        try {
            for (Method m : target.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == argCount) {
                    m.setAccessible(true);
                    return m.invoke(target, args);
                }
            }
            throw new NoSuchMethodException(target.getClass().getName() + "." + name
                    + "/" + argCount);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private HiddenApi() {
    }
}
