package com.seltran.shell.kit.engine;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * convert —— 批量调用隐藏的「枚举值 → 名字」转换器。
 *
 * ── 为什么单独做一条 ──
 *
 * 隐藏 API 里有 18 个长这样的静态方法：
 *
 *     ActivityManager.procStateToString(int)      → "TOP"
 *     AppOpsManager.opToName(int)                 → "READ_SMS"
 *     PowerManager.wakeReasonToString(int)        → "WAKE_REASON_POWER_BUTTON"
 *
 * 它们的价值很直接：Android 到处返回 int 状态码，
 * `ps` 看到 procState=2、`binder call` 拿到 flags=5，
 * 光看数字不知道是什么意思。这些转换器就是官方的解码表。
 *
 * 而且它们是**纯静态、无参副作用、不走 Binder** 的，
 * 所以普通 App 几乎都能直接调——不需要任何权限。
 * 这在 4546 个隐藏成员里属于最容易落地的一批。
 *
 * 单机可用，不涉及任何跨进程/联网。
 */
public final class CmdConvert implements Shell.Command {

    /** 转换器方法名的匹配模式 */
    private static final Pattern CONVERTER = Pattern.compile(
            ".*(ToString|ToName|ToStr)$");

    /** 各转换器参数的取值范围：不同常量范围不同，统一试 0..N */
    private static final int DEFAULT_MAX = 24;

    public String name() { return "convert"; }
    public String desc() { return "★ 批量解码：隐藏的「枚举值→名字」转换器"; }
    public String usage() {
        return "convert list                   列出所有发现的转换器\n"
             + "convert <类名> <方法> <值>       单个解码\n"
             + "convert all [最大值]            ★ 全部转换器 × 0..N 批量解码\n"
             + "convert find <名字片段>          在解码结果里搜\n"
             + "\n"
             + "不知道该用哪个转换器时，用 explain <数字> 全部试一遍。\n"
             + "\n"
             + "── 解决什么 ──\n"
             + "Android 到处返回 int 状态码：ps 看到 procState=2、\n"
             + "binder call 拿到 flags=5，光看数字不知道什么意思。\n"
             + "\n"
             + "隐藏 API 里有 18 个官方转换器能解这些码，比如:\n"
             + "  ActivityManager.procStateToString(int)  → \"TOP\"\n"
             + "  AppOpsManager.opToName(int)             → \"READ_SMS\"\n"
             + "  PowerManager.wakeReasonToString(int)    → \"WAKE_REASON_...\"\n"
             + "\n"
             + "它们是纯静态、无副作用、不走 Binder，普通 App 基本都能直接调。\n"
             + "\n"
             + "例:\n"
             + "  convert ActivityManager procStateToString 2\n"
             + "  convert all 20\n"
             + "  convert find READ\n"
             + "\n"
             + "注意: 转换器只认自己那套常量，超出范围会返回 \"UNKNOWN\"\n"
             + "      或数字本身，属正常。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "list":
                return list();
            case "find":
                return find(Shell.need(argv, 1, usage()),
                        argv.length > 2 ? Shell.needInt(argv, 2, usage()) : DEFAULT_MAX);
            case "all":
                return all(argv.length > 1 ? Shell.needInt(argv, 1, usage()) : DEFAULT_MAX);
            default:
                // convert <类名> <方法> <值>
                if (argv.length < 3) {
                    throw new Shell.CmdException("用法: convert <类名> <方法> <值>\n"
                            + "或 convert list / convert all / convert find <片段>");
                }
                return one(argv[0], argv[1], argv[2]);
        }
    }

    // ==================================================================
    //  发现转换器
    // ==================================================================

    /** 从隐藏索引里挑出转换器，并验证真实存在且静态单参 */
    private static List<Conv> discover() {
        List<Conv> out = new ArrayList<>();
        for (String file : HiddenApiIndex.classes()) {
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(file);
            if (es == null) continue;
            for (HiddenApiIndex.Entry e : es) {
                if (e.kind != HiddenApiIndex.Kind.METHOD) continue;
                if (!CONVERTER.matcher(e.name).matches()) continue;

                Class<?> c = loadHost(file, e);
                if (c == null) continue;
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(e.name)) continue;
                    if (!Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length != 1) continue;
                    Class<?> p = ps[0];
                    if (!(p == int.class || p == long.class)) continue;
                    out.add(new Conv(c, m, p == long.class));
                    break;
                }
            }
        }
        out.sort(Comparator.comparing(o -> o.owner + "." + o.m.getName()));
        return out;
    }

    private static Class<?> loadHost(String file, HiddenApiIndex.Entry e) {
        String host = e.owner != null && !e.owner.isEmpty() ? e.owner : file;
        Class<?> c = tryLoad(host);
        if (c != null) return c;
        int dollar = host.lastIndexOf('$');
        if (dollar > 0) c = tryLoad(host.substring(dollar + 1));
        return c != null ? c : tryLoad(file);
    }

    /** 复用 CmdUsable 的类加载（走 ClassPkg 映射表） */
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

    private static final class Conv {
        final Class<?> owner;
        final Method m;
        final boolean isLong;

        Conv(Class<?> owner, Method m, boolean isLong) {
            this.owner = owner;
            this.m = m;
            this.isLong = isLong;
        }

        String call(long v) {
            try {
                m.setAccessible(true);
                Object r = isLong ? m.invoke(null, v) : m.invoke(null, (int) v);
                return r == null ? "null" : String.valueOf(r);
            } catch (Throwable t) {
                Throwable root = t;
                while (root.getCause() != null) root = root.getCause();
                return "✘" + root.getClass().getSimpleName();
            }
        }

        String name() {
            return owner.getSimpleName() + "." + m.getName();
        }
    }

    // ==================================================================
    //  各子命令
    // ==================================================================

    private static String list() {
        List<Conv> cs = discover();
        if (cs.isEmpty()) {
            return "没发现可用的转换器。\n"
                 + "  可能是 hidden 未解除（用 hidden test 确认），\n"
                 + "  或这批类在当前进程加载不到。";
        }
        StringBuilder sb = new StringBuilder(
                "发现 " + cs.size() + " 个转换器:\n\n");
        for (Conv c : cs) {
            sb.append(String.format("  %-46s (%s)%n", c.name(),
                    c.isLong ? "long" : "int"));
        }
        sb.append("\n  单个解码: convert <类名> <方法> <值>\n")
          .append("  批量解码: convert all 20");
        return sb.toString();
    }

    private static String one(String cls, String method, String valueSpec) {
        Class<?> c = tryLoad(cls);
        if (c == null) return "✘ 加载不到类: " + cls;
        Method target = null;
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(method)) { target = m; break; }
        }
        if (target == null) {
            for (Method m : c.getMethods()) {
                if (m.getName().equals(method)) { target = m; break; }
            }
        }
        if (target == null) return "✘ " + c.getName() + " 里没有方法: " + method;

        Class<?>[] ps = target.getParameterTypes();
        if (ps.length != 1) {
            return "✘ 该方法需要 " + ps.length + " 个参数，本命令只支持单参转换器";
        }
        long v;
        try {
            v = Long.parseLong(valueSpec);
        } catch (NumberFormatException e) {
            return "✘ 值不是数字: " + valueSpec;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(c.getSimpleName()).append(".").append(method).append(" ──\n");
        try {
            target.setAccessible(true);
            Object r;
            if (ps[0] == int.class) r = target.invoke(null, (int) v);
            else if (ps[0] == long.class) r = target.invoke(null, v);
            else return "✘ 参数类型不是 int/long: " + ps[0].getName();
            sb.append(Shell.kv("输入", v));
            sb.append(Shell.kv("输出", String.valueOf(r)));
            sb.append("\n✔ 转换成功");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            sb.append("✘ 调用失败: ").append(root);
        }
        return sb.toString();
    }

    /** 全部转换器 × 0..max */
    private static String all(int max) {
        List<Conv> cs = discover();
        if (cs.isEmpty()) return "没发现可用的转换器（先跑 convert list）";
        if (max < 1 || max > 200) throw new Shell.CmdException("最大值范围 1..200");

        StringBuilder sb = new StringBuilder();
        sb.append("── 批量解码 ").append(cs.size()).append(" 个转换器 × 0..")
          .append(max).append(" ──\n\n");
        for (Conv c : cs) {
            sb.append("【").append(c.name()).append("】\n");
            for (int v = 0; v <= max; v++) {
                String r = c.call(v);
                // 跳过没意义的（返回数字本身或 UNKNOWN 的连续段）
                sb.append(String.format("    %3d = %s%n", v, r));
            }
            sb.append("\n");
        }
        sb.append("  结果太多时用 convert find <片段> 只搜关心的。");
        return sb.toString();
    }

    /** 在解码结果里搜名字 */
    private static String find(String kw, int max) {
        List<Conv> cs = discover();
        if (cs.isEmpty()) return "没发现可用的转换器";
        String lower = kw.toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        sb.append("── 在解码结果里搜 \"").append(kw).append("\" ──\n\n");
        int hits = 0;
        for (Conv c : cs) {
            List<String> line = new ArrayList<>();
            for (int v = 0; v <= max; v++) {
                String r = c.call(v);
                if (r.startsWith("✘")) continue;
                if (r.toLowerCase(Locale.ROOT).contains(lower)) {
                    line.add(v + "=" + r);
                }
            }
            if (line.isEmpty()) continue;
            hits += line.size();
            sb.append("【").append(c.name()).append("】\n");
            for (String s : line) sb.append("    ").append(s).append("\n");
            sb.append("\n");
        }
        if (hits == 0) {
            return "无匹配: " + kw + "\n  范围只到 " + max
                 + "，有些枚举的值更大，用 convert find <片段> <更大值>";
        }
        sb.insert(0, "匹配 " + hits + " 处:\n\n");
        return sb.toString();
    }
}
