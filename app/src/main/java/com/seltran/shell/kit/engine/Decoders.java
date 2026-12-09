package com.seltran.shell.kit.engine;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 解码器：静态、单 int/long 参数、有返回值的纯函数。
 *
 * ── 为什么抽出来 ──
 *
 * `fn`（探测成判定表）和 `explain`（给一个数字反查含义）
 * 需要同一批函数。各写一遍发现逻辑就会漂移——上一轮刚在
 * 参数类型码上吃过这个亏（四个命令各写一份，数组只有 binder 支持）。
 *
 * 索引里符合"静态 + 单 int/long 参"的有 95 个，再经 Safety 过滤
 * 掉含写语义的，剩下的才是能安全调用的。
 *
 * ── 分类 ──
 *
 * 按返回类型分两类，用途不同：
 *
 *   NAMING  返回 String，给枚举值取名字（procStateToString → "TOP"）
 *   TEST    返回 boolean/数值，判定该值是否具备某属性
 *           （isProcStateBackground → true）
 *
 * explain 对这两类的处理不一样：NAMING 要过滤掉 "UNKNOWN" 这类
 * 空结果；TEST 的 true/false 都算有效信息。
 */
public final class Decoders {

    public enum Kind { NAMING, TEST }

    private Decoders() { }

    public static final class D {
        public final Class<?> owner;
        public final Method m;
        public final boolean isLong;
        public final Kind kind;

        D(Class<?> owner, Method m, boolean isLong, Kind kind) {
            this.owner = owner;
            this.m = m;
            this.isLong = isLong;
            this.kind = kind;
        }

        public String name() {
            return owner.getSimpleName() + "." + m.getName();
        }

        /** 调用。异常返回 "✘异常名"，不抛出 */
        public String call(long v) {
            try {
                m.setAccessible(true);
                Object r = isLong ? m.invoke(null, v) : m.invoke(null, (int) v);
                return r == null ? null : String.valueOf(r);
            } catch (Throwable t) {
                Throwable root = t;
                while (root.getCause() != null) root = root.getCause();
                return "✘" + root.getClass().getSimpleName();
            }
        }

        public String retName() {
            Class<?> r = m.getReturnType();
            if (r == String.class) return "String";
            if (r == boolean.class) return "boolean";
            return r.getSimpleName();
        }
    }

    private static List<D> cache;

    /** 全部安全可调用的解码器，按 类名.方法名 排序 */
    public static synchronized List<D> all() {
        if (cache != null) return cache;
        List<D> out = new ArrayList<>();

        for (String file : HiddenApiIndex.classes()) {
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(file);
            if (es == null) continue;

            for (HiddenApiIndex.Entry e : es) {
                if (e.kind != HiddenApiIndex.Kind.METHOD) continue;
                if (!e.isStatic) continue;
                // 安全判定：驼峰分词后按完整词比对，和 values 同一套
                if (!Safety.isSafeName(e.name)) continue;

                String d = e.detail;
                int lp = d.indexOf('(');
                int rp = d.lastIndexOf(')');
                if (lp < 0 || rp <= lp) continue;
                String params = d.substring(lp + 1, rp).trim();
                if (params.isEmpty() || params.contains(",")) continue;

                String typ = params.replaceAll("@\\w+\\s*", "").trim();
                int sp = typ.indexOf(' ');
                if (sp > 0) typ = typ.substring(0, sp);
                boolean isLong = "long".equals(typ);
                if (!isLong && !"int".equals(typ)) continue;

                // 返回类型：只要 String / boolean / int / long
                String ret = d.substring(0, lp).trim();
                Kind kind;
                if ("String".equals(ret)) kind = Kind.NAMING;
                else if ("boolean".equals(ret)) kind = Kind.TEST;
                else if ("int".equals(ret) || "long".equals(ret)) kind = Kind.TEST;
                else continue;

                Class<?> c = load(e, file);
                if (c == null) continue;
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(e.name)) continue;
                    if (!Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length != 1) continue;
                    if (isLong && ps[0] != long.class) continue;
                    if (!isLong && ps[0] != int.class) continue;
                    out.add(new D(c, m, isLong, kind));
                    break;
                }
            }
        }
        out.sort(Comparator.comparing(D::name));
        cache = out;
        return out;
    }

    /** 清空缓存（hidden 状态变化后需要重探） */
    public static synchronized void invalidate() {
        cache = null;
    }

    /**
     * 判定一个 NAMING 结果是否"有意义"。
     *
     * 转换器对范围外的值通常返回：
     *   · "UNKNOWN" / "unknown" / "(unknown)"   ← 明确说不知道
     *   · 数字本身（如 "100"）                   ← 没这个枚举，原样返回
     *   · null
     * 这些都过滤掉，只留下真正解出名字的。
     */
    public static boolean meaningful(String r) {
        if (r == null || r.isEmpty()) return false;
        if (r.startsWith("✘")) return false;
        String low = r.toLowerCase();
        if (low.startsWith("unknown")) return false;
        if (low.startsWith("(unknown")) return false;
        if (low.equals("null")) return false;
        if (low.equals("n/a")) return false;
        if (low.equals("(none)")) return false;

        // 全是问号。从官方源码逐个核对出来的：
        //   ActivityManager.procStateToString 的 default 分支返回 "??"
        //   （不是 "UNKNOWN"，所以只按 unknown 过滤会漏）
        // 同理还有 "?" "???" 这类占位符。
        boolean allQ = true;
        for (int i = 0; i < r.length(); i++) {
            if (r.charAt(i) != '?') { allQ = false; break; }
        }
        if (allQ) return false;

        // 纯数字视为没解出来。实测 flagsToString(0) 返回 "0"、
        // priorityToString(0) 返回 "0" —— 都是"无此枚举"的意思。
        try {
            Long.parseLong(r);
            return false;
        } catch (NumberFormatException ignored) { }
        return true;
    }

    private static Class<?> load(HiddenApiIndex.Entry e, String file) {
        String host = e.owner != null && !e.owner.isEmpty() ? e.owner : file;
        Class<?> c = tryLoad(host);
        if (c != null) return c;
        int dollar = host.lastIndexOf('$');
        if (dollar > 0) c = tryLoad(host.substring(dollar + 1));
        return c != null ? c : tryLoad(file);
    }

    private static Class<?> tryLoad(String simple) {
        String fq = ClassPkg.fqcn(simple);
        if (fq != null) {
            try {
                return Class.forName(fq);
            } catch (Throwable ignored) { }
        }
        String[] pkgs = {"android.os.", "android.app.", "android.content.",
                "android.content.pm.", "android.provider.", "android.view.",
                "android.hardware.", "android.media.", "android.",
                "com.android.internal."};
        for (String p : pkgs) {
            try {
                return Class.forName(p + simple);
            } catch (Throwable ignored) { }
        }
        try {
            return Class.forName(simple);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
