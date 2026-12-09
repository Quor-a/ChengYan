package com.seltran.shell.kit.engine;

import android.os.Parcel;

import java.util.ArrayList;
import java.util.List;

/**
 * 参数类型码的统一解析 —— 一处定义，四处共用。
 *
 * ── 为什么抽出来 ──
 *
 * `binder call` / `iface call` / `reflect` / `parcel make` 都要把
 * `i:123 s:abc b:1` 这样的字符串转成实参。之前各写一遍，已经漂移了：
 *
 *   CmdsCore   i l f d s b + iarr larr farr sarr   ← 只有这里有数组
 *   CmdIface   i l f d s b nul                     ← 只有这里有 null
 *   CmdReflect i l f d s b
 *   CmdParcel  i l f d s b n                       ← null 写作 n
 *
 * 同一份 `iarr:1,2,3` 在 binder 里能用、在 reflect 里报"未知类型"；
 * null 在 parcel 里写 `n:`、在 iface 里写 `nul:`。用户记不住哪个命令
 * 用哪个拼写。抽出来之后所有命令口径一致。
 *
 * ── 空值 ──
 *
 * `n:` 和 `nul:` 都接受，哪个都能用。
 */
public final class ArgTypes {

    /** 支持的类型码，用于 usage 文本自动生成 */
    public static final String[] CODES = {
            "i", "l", "f", "d", "s", "b", "n",
            "iarr", "larr", "farr", "sarr",
    };

    private ArgTypes() { }

    /** 给 usage 用的一句话说明 */
    public static String help() {
        return "  i:123     int          l:123    long\n"
             + "  f:1.5     float        d:1.5    double\n"
             + "  s:text    String       b:1      boolean(0/1/true/false)\n"
             + "  n:        null（nul: 亦可）\n"
             + "  iarr:1,2,3  int[]      larr:1,2  long[]\n"
             + "  farr:1.0,2  float[]    sarr:a,b  String[]";
    }

    /**
     * 解析成一个 Java 值。未知类型抛 CmdException。
     * 数组返回 int[] / long[] / float[] / String[]。
     */
    public static Object parse(String spec) {
        int colon = spec.indexOf(':');
        if (colon < 0) {
            // 无前缀：数字按 int，否则按 String
            try {
                return Integer.parseInt(spec);
            } catch (NumberFormatException e) {
                return spec;
            }
        }
        String t = spec.substring(0, colon);
        String v = spec.substring(colon + 1);
        try {
            switch (t) {
                case "i": return Integer.parseInt(v);
                case "l": return Long.parseLong(v);
                case "f": return Float.parseFloat(v);
                case "d": return Double.parseDouble(v);
                case "s": return v;
                case "b": return Boolean.valueOf(isTrue(v));
                case "n": case "nul": case "null": return null;
                case "iarr": return intArray(v);
                case "larr": return longArray(v);
                case "farr": return floatArray(v);
                case "sarr": return stringArray(v);
                default:
                    throw new Shell.CmdException("未知参数类型: " + t
                            + "\n支持: " + String.join(" ", CODES));
            }
        } catch (NumberFormatException e) {
            throw new Shell.CmdException("参数解析失败: " + spec);
        }
    }

    /**
     * 写进 Parcel。null 按 writeString(null) 处理。
     *
     * 数组的写法要和 AIDL 生成的 stub 一致：
     * 先写长度再写数组本体（AIDL 对非 null 数组就是这样编组的）。
     */
    public static void write(Parcel p, String spec) {
        int colon = spec.indexOf(':');
        if (colon < 0) {
            try {
                p.writeInt(Integer.parseInt(spec));
            } catch (NumberFormatException e) {
                p.writeString(spec);
            }
            return;
        }
        String t = spec.substring(0, colon);
        String v = spec.substring(colon + 1);
        try {
            switch (t) {
                case "i": p.writeInt(Integer.parseInt(v)); break;
                case "l": p.writeLong(Long.parseLong(v)); break;
                case "f": p.writeFloat(Float.parseFloat(v)); break;
                case "d": p.writeDouble(Double.parseDouble(v)); break;
                case "s": p.writeString(v); break;
                case "n": case "nul": case "null": p.writeString(null); break;
                case "b": p.writeInt(isTrue(v) ? 1 : 0); break;
                case "iarr": {
                    int[] a = intArray(v);
                    p.writeInt(a.length);
                    p.writeIntArray(a);
                    break;
                }
                case "larr": {
                    long[] a = longArray(v);
                    p.writeInt(a.length);
                    p.writeLongArray(a);
                    break;
                }
                case "farr": {
                    float[] a = floatArray(v);
                    p.writeInt(a.length);
                    p.writeFloatArray(a);
                    break;
                }
                case "sarr": {
                    String[] a = stringArray(v);
                    p.writeInt(a.length);
                    p.writeStringArray(a);
                    break;
                }
                default:
                    throw new Shell.CmdException("未知参数类型: " + t
                            + "\n支持: " + String.join(" ", CODES));
            }
        } catch (NumberFormatException e) {
            throw new Shell.CmdException("参数解析失败: " + spec);
        }
    }

    private static boolean isTrue(String v) {
        return "1".equals(v) || "true".equals(v);
    }

    // ---- 数组解析：空串给空数组，而不是长度 1 的空串数组 ----
    // AIDL 里 int[] 参数传空数组很常见，按 split 默认行为会得到
    // new String[]{""}，再 parseInt 就炸了。

    private static int[] intArray(String v) {
        String[] p = v.isEmpty() ? new String[0] : v.split(",");
        int[] a = new int[p.length];
        for (int i = 0; i < p.length; i++) a[i] = Integer.parseInt(p[i].trim());
        return a;
    }

    private static long[] longArray(String v) {
        String[] p = v.isEmpty() ? new String[0] : v.split(",");
        long[] a = new long[p.length];
        for (int i = 0; i < p.length; i++) a[i] = Long.parseLong(p[i].trim());
        return a;
    }

    private static float[] floatArray(String v) {
        String[] p = v.isEmpty() ? new String[0] : v.split(",");
        float[] a = new float[p.length];
        for (int i = 0; i < p.length; i++) a[i] = Float.parseFloat(p[i].trim());
        return a;
    }

    private static String[] stringArray(String v) {
        String[] p = v.isEmpty() ? new String[0] : v.split(",");
        List<String> out = new ArrayList<>();
        for (String s : p) out.add(s);
        return out.toArray(new String[0]);
    }
}
