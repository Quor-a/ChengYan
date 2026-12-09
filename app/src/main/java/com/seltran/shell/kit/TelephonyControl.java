package com.seltran.shell.kit;

import android.content.Context;
import android.os.IBinder;
import android.telephony.TelephonyManager;

/**
 * 电话与移动网络控制：直接调用 ITelephony。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 源码依据                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * platform/frameworks/base @ android16-release
 * telephony/java/com/android/internal/telephony/ITelephony.aidl（146149 字节）
 *
 * 真实方法签名（行号对应官方源码）：
 *   128: boolean isRadioOn(String callingPackage)
 *   237: void toggleRadioOnOff()
 *   243: void toggleRadioOnOffForSubscriber(int subId)
 *   249: boolean setRadio(boolean turnOn)
 *   255: boolean setRadioForSubscriber(int subId, boolean turnOn)
 *   327: boolean enableDataConnectivity(String callingPackage)
 *   333: boolean disableDataConnectivity(String callingPackage)
 *   348: String getNetworkCountryIsoForPhone(int phoneId)
 *   356: int getCallState()
 *   487: boolean setVoiceMailNumber(int subId, String alphaTag, String number)
 *   555: void sendDialerSpecialCode(String callingPackageName, String inputCode)
 *   563: int getNetworkTypeForSubscriber(int subId, String callingPackage, String featureId)
 *   631: List<CellInfo> getAllCellInfo(String callingPkg, String callingFeatureId)
 *   932: void setNetworkSelectionModeAutomatic(int subId)
 *   981: boolean setNetworkSelectionModeManual(...)
 *  1001: boolean setAllowedNetworkTypesForReason(int subId, int reason, long allowedNetworkTypes)
 *  1014: boolean getDataEnabled(int subId)
 *  1020: boolean isUserDataEnabled(int subId)
 *  1028: boolean isDataEnabled(int subId)
 *  1038: void setDataEnabledForReason(int subId, int reason, boolean enable, String callingPackage)
 *  1046: boolean isDataEnabledForReason(int subId, int reason)
 *  1058: void setImsRegistrationState(boolean registered)
 *  1143: boolean setLine1NumberForDisplayForSubscriber(int subId, String alphaTag, String number)
 *  1307: boolean isImsRegistered(int subId)
 *  1326: String getDeviceId(String callingPackage)
 *  1824: void setDataRoamingEnabled(int subId, boolean isEnabled)
 *  2254: boolean isDataEnabledForApn(int apnType, int subId, String callingPackage)
 *
 * ★ 重要变更：Android 16 的 ITelephony 已经没有 endCall() / answerRingingCall()
 *   了，这两个方法历史上存在过，现在的通话控制走 TelecomManager。
 *   同理 setDataEnabled(boolean) 已替换为 setDataEnabledForReason(4 参)。
 *   网上大量旧教程还在用老签名，照抄会直接 NoSuchMethodException。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 权限说明                                                              │
 * └──────────────────────────────────────────────────────────────────────┘
 * 绝大多数方法需要 MODIFY_PHONE_STATE（signature|privileged）或
 * carrier privileges，普通第三方 App 会被服务端拒绝。
 * 读取类（isRadioOn / getCallState 等）部分只需 READ_PHONE_STATE。
 */
public final class TelephonyControl {

    private static final String DESC = "com.android.internal.telephony.ITelephony";
    private final Context mCtx;
    private final String mPkg;

    public TelephonyControl(Context context) {
        mCtx = context.getApplicationContext();
        mPkg = mCtx.getPackageName();
        HiddenApi.bypass();
    }

    private Object itelephony() {
        IBinder b = SysServices.getService(SysServices.Name.TELEPHONY);
        if (b == null) return null;
        return HiddenApi.asInterface(DESC, b);
    }

    /** 默认数据卡 subId，取不到用 1 */
    public int getDefaultDataSubId() {
        try {
            Object subMgr = mCtx.getSystemService(SysServices.Name.TELEPHONY_SUBSCRIPTION);
            Object r = HiddenApi.invoke(subMgr, "getDefaultDataSubscriptionId", 0);
            return (Integer) r;
        } catch (Throwable t) {
            return 1;
        }
    }

    /**
     * DATA_ENABLED_REASON_* 常量（TelephonyManager 里是 @SystemApi，
     * 编译期可能不可见，所以运行时反射读取，读不到就用已知默认值）。
     *   UNKNOWN = -1, USER = 0, POLICY = 1, CARRIER = 2, THERMAL = 3
     */
    private int reasonUser() {
        try {
            return (int) TelephonyManager.class
                    .getDeclaredField("DATA_ENABLED_REASON_USER").get(null);
        } catch (Throwable t) {
            return 0;
        }
    }

    // ================= 移动数据 =================

    /**
     * [signature: MODIFY_PHONE_STATE] 开关移动数据。
     * 真实签名：setDataEnabledForReason(int subId, int reason, boolean enable, String callingPackage)
     */
    public Result setMobileData(boolean enable) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "setDataEnabledForReason", 4,
                    getDefaultDataSubId(), reasonUser(), enable, mPkg);
            return Result.ok("移动数据 → " + (enable ? "开" : "关"));
        } catch (Throwable t) {
            return Result.error("setDataEnabledForReason", t);
        }
    }

    /** 移动数据是否开启 */
    public boolean isMobileDataEnabled() {
        try {
            Object it = itelephony();
            if (it == null) return false;
            return (Boolean) HiddenApi.invoke(it, "isDataEnabled", 1, getDefaultDataSubId());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 用户层面的数据开关（区别于最终生效状态） */
    public boolean isUserDataEnabled() {
        try {
            Object it = itelephony();
            if (it == null) return false;
            return (Boolean) HiddenApi.invoke(it, "isUserDataEnabled", 1, getDefaultDataSubId());
        } catch (Throwable t) {
            return false;
        }
    }

    /** [signature: MODIFY_PHONE_STATE] 开关数据漫游 */
    public Result setDataRoaming(boolean enable) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "setDataRoamingEnabled", 2, getDefaultDataSubId(), enable);
            return Result.ok("数据漫游 → " + (enable ? "开" : "关"));
        } catch (Throwable t) {
            return Result.error("setDataRoamingEnabled", t);
        }
    }

    // ================= 射频（飞行模式的底层开关）=================

    /** [signature: MODIFY_PHONE_STATE] 开关射频（相当于关掉蜂窝） */
    public Result setRadio(boolean on) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "setRadio", 1, on);
            return Result.ok("射频 → " + (on ? "开" : "关"));
        } catch (Throwable t) {
            return Result.error("setRadio", t);
        }
    }

    /** 射频是否开启 */
    public boolean isRadioOn() {
        try {
            Object it = itelephony();
            if (it == null) return false;
            return (Boolean) HiddenApi.invoke(it, "isRadioOn", 1, mPkg);
        } catch (Throwable t) {
            return false;
        }
    }

    /** [signature: MODIFY_PHONE_STATE] 射频开关翻转 */
    public Result toggleRadio() {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "toggleRadioOnOff", 0);
            return Result.ok("射频已翻转");
        } catch (Throwable t) {
            return Result.error("toggleRadioOnOff", t);
        }
    }

    // ================= 网络模式 =================

    /** [signature: MODIFY_PHONE_STATE] 恢复自动选网 */
    public Result setNetworkAuto() {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "setNetworkSelectionModeAutomatic", 1, getDefaultDataSubId());
            return Result.ok("已恢复自动选网");
        } catch (Throwable t) {
            return Result.error("setNetworkSelectionModeAutomatic", t);
        }
    }

    /**
     * [signature: MODIFY_PHONE_STATE] 限制允许的网络类型。
     * allowedNetworkTypes 为 TelephonyManager#ALLOWED_NETWORK_TYPES_* 位掩码。
     */
    public Result setAllowedNetworkTypes(long allowedNetworkTypes) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "setAllowedNetworkTypesForReason", 3,
                    getDefaultDataSubId(), reasonUser(), allowedNetworkTypes);
            return Result.ok("网络类型掩码 → 0x" + Long.toHexString(allowedNetworkTypes));
        } catch (Throwable t) {
            return Result.error("setAllowedNetworkTypesForReason", t);
        }
    }

    /** 当前网络类型（NETWORK_TYPE_* 常量，如 LTE=13, NR=20） */
    public int getNetworkType() {
        try {
            Object it = itelephony();
            if (it == null) return -1;
            return (Integer) HiddenApi.invoke(it, "getNetworkTypeForSubscriber", 3,
                    getDefaultDataSubId(), mPkg, null);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ================= 通话状态 =================

    /** 通话状态：0=IDLE 1=RINGING 2=OFFHOOK */
    public int getCallState() {
        try {
            Object it = itelephony();
            if (it == null) return -1;
            return (Integer) HiddenApi.invoke(it, "getCallState", 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    public String getCallStateText() {
        switch (getCallState()) {
            case 0: return "IDLE（空闲）";
            case 1: return "RINGING（来电）";
            case 2: return "OFFHOOK（通话中）";
            default: return "未知(" + getCallState() + ")";
        }
    }

    /** IMS 是否注册（VoLTE 可用前提） */
    public boolean isImsRegistered() {
        try {
            Object it = itelephony();
            if (it == null) return false;
            return (Boolean) HiddenApi.invoke(it, "isImsRegistered", 1, getDefaultDataSubId());
        } catch (Throwable t) {
            return false;
        }
    }

    // ================= 拨号与特殊码 =================

    /**
     * [signature: CALL_PHONE] 拨号。走 ITelephony.call(callingPackage, number)。
     * 更推荐直接用 Intent.ACTION_CALL，权限模型更清晰。
     */
    public Result dial(String number) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "call", 2, mPkg, number);
            return Result.ok("拨号 → " + number);
        } catch (Throwable t) {
            return Result.error("call", t);
        }
    }

    /** 发送特殊拨号码，如 "*#06#" 查 IMEI、"*#*#4636#*#*" 进工程模式 */
    public Result sendDialerSpecialCode(String code) {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "sendDialerSpecialCode", 2, mPkg, code);
            return Result.ok("已发送特殊码 " + code);
        } catch (Throwable t) {
            return Result.error("sendDialerSpecialCode", t);
        }
    }

    // ================= 设备标识读取 =================

    /** [signature: READ_PHONE_STATE / READ_PRIVILEGED_PHONE_STATE] 读设备 ID */
    public String getDeviceId() {
        try {
            Object it = itelephony();
            if (it == null) return null;
            return (String) HiddenApi.invoke(it, "getDeviceId", 1, mPkg);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 网络所属国家码 */
    public String getNetworkCountryIso() {
        try {
            Object it = itelephony();
            if (it == null) return null;
            return (String) HiddenApi.invoke(it, "getNetworkCountryIsoForPhone", 1, 0);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 强制刷新服务位置 */
    public Result updateServiceLocation() {
        try {
            Object it = itelephony();
            if (it == null) return Result.fail("拿不到 ITelephony 接口");
            HiddenApi.invoke(it, "updateServiceLocation", 0);
            return Result.ok("已刷新服务位置");
        } catch (Throwable t) {
            return Result.error("updateServiceLocation", t);
        }
    }

    /** 读取电话相关状态汇总 */
    public String dumpSnapshot() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-16s = %s%n", "subId(数据卡)", getDefaultDataSubId()));
        sb.append(String.format("%-16s = %s%n", "射频", isRadioOn()));
        sb.append(String.format("%-16s = %s%n", "移动数据", isMobileDataEnabled()));
        sb.append(String.format("%-16s = %s%n", "用户数据开关", isUserDataEnabled()));
        sb.append(String.format("%-16s = %s%n", "通话状态", getCallStateText()));
        sb.append(String.format("%-16s = %s%n", "IMS 注册", isImsRegistered()));
        sb.append(String.format("%-16s = %s%n", "网络类型", getNetworkType()));
        sb.append(String.format("%-16s = %s%n", "国家码", getNetworkCountryIso()));
        return sb.toString();
    }
}
