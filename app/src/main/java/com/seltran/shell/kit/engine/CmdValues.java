package com.seltran.shell.kit.engine;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * values —— 批量读出所有「安全、静态、无参」的隐藏值。
 *
 * ── 终极形态 ──
 *
 * 前面几步分别是：找到隐藏 API（hide）→ 判断哪些能用（usable）→
 * 但都还停在"清单"层面。这条命令直接把**值**跑出来：
 *
 *     ActivityManager.isLowRamDeviceStatic()  → false
 *     Process.getFreeMemory()                 → 1834561536
 *     SystemClock.currentTimeMicro()          → 1793416789123456
 *
 * 这些原本只有系统内部能拿到，普通 App 读不到。
 *
 * ── 安全判定 ──
 *
 * 只调满足全部条件的：
 *   1. 静态（索引已标记 isStatic）
 *   2. 无参
 *   3. 名字属于"读"语义：get/is/has/peek/current/my/supports/… 开头
 *      或含 Get/Is/Has 后接大写字母
 *   4. 名字不含任何写语义关键字
 *
 * 条件 3、4 是必须的。反例：
 *     Process.removeAllProcessGroups()   ← 以 remove 开头，真的会改系统状态
 *     Settings$Global.clearProviderForTest()
 *     SurfaceControl.notifyShutdown()
 * 这些同样是"静态无参"，但调用了会出事。
 *
 * 拿不准的一律不调，只列出来。宁可少跑，不可乱跑。
 */
public final class CmdValues implements Shell.Command {

    public String name() { return "values"; }
    public String desc() { return "★ 批量读出所有安全的隐藏静态值（跑真实值，不止清单）"; }
    public String usage() {
        return "values [类关键字]       读出所有安全静态无参方法的真实值\n"
             + "values const [类关键字]  只读静态常量字段\n"
             + "\n"
             + "── 和前面几步的关系 ──\n"
             + "  hide      找到隐藏 API（清单）\n"
             + "  usable    判断哪些能用（分档）\n"
             + "  values    ★ 直接把值跑出来（结果）\n"
             + "\n"
             + "── 安全判定 ──\n"
             + "只调同时满足的：静态 + 无参 + 读语义命名 + 不含写语义关键字。\n"
             + "判定规则在 Safety.java，和 fn 命令共用。\n"
             + "\n"
             + "必须这么严。因为\"静态无参\"里也混着这些：\n"
             + "  Process.removeAllProcessGroups()   ← 真的会改系统状态\n"
             + "  Settings$Global.clearProviderForTest()\n"
             + "  SurfaceControl.notifyShutdown()\n"
             + "它们同样是静态无参，但调用了会出事。\n"
             + "\n"
             + "拿不准的一律不调，只列出。宁可少跑，不可乱跑。\n"
             + "\n"
             + "例:\n"
             + "  values Process\n"
             + "  values                 # 全部\n"
             + "  values const Build\n";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        boolean constOnly = false;
        String kw = null;
        if (argv.length > 0 && argv[0].equals("const")) {
            constOnly = true;
            if (argv.length > 1) kw = argv[1];
        } else if (argv.length > 0) {
            kw = argv[0];
        }

        List<Row> rows = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        for (String file : HiddenApiIndex.classes()) {
            if (kw != null && !file.toLowerCase(Locale.ROOT)
                    .contains(kw.toLowerCase(Locale.ROOT))) continue;
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(file);
            if (es == null) continue;

            for (HiddenApiIndex.Entry e : es) {
                if (!e.isStatic) continue;
                String host = e.owner != null ? e.owner : file;

                if (e.kind == HiddenApiIndex.Kind.FIELD) {
                    if (!constOnly && e.name.startsWith("_")) continue;
                    Object v = readField(host, e.name);
                    if (v != null) {
                        rows.add(new Row(host, e.name, "", v));
                    }
                    continue;
                }
                if (constOnly) continue;
                if (e.kind != HiddenApiIndex.Kind.METHOD) continue;
                if (!e.detail.endsWith("()")) {
                    skipped.add(host + "." + e.name + "  (有参数)");
                    continue;
                }
                if (!isSafeName(e.name)) {
                    skipped.add(host + "." + e.name + "  (写语义，跳过)");
                    continue;
                }
                Object v = callStaticNoArg(host, e.name);
                if (v != null) rows.add(new Row(host, e.name, "()", v));
            }
        }

        rows.sort(Comparator.comparing(r -> r.host + "." + r.name));

        StringBuilder sb = new StringBuilder();
        sb.append("── 隐藏静态值").append(constOnly ? "（常量字段）" : "");
        if (kw != null) sb.append(" · ").append(kw);
        sb.append(" ──\n\n");
        if (rows.isEmpty()) {
            sb.append("（没有读到任何值）\n");
            sb.append("  先跑 reach ok 看哪些类在当前进程能加载 ——\n")
              .append("  类加载不到的话，本命令不会有输出，不是命令坏了。\n");
        } else {
            String lastHost = null;
            for (Row r : rows) {
                if (!r.host.equals(lastHost)) {
                    sb.append("\n【").append(r.host).append("】\n");
                    lastHost = r.host;
                }
                sb.append(String.format("  %-46s = %s%n",
                        r.name + r.suffix, clip(r.value)));
            }
            sb.append("\n共 ").append(rows.size()).append(" 个");
        }
        if (!skipped.isEmpty() && !constOnly) {
            sb.append("\n\n── 未调用 ").append(skipped.size()).append(" 个 ──\n");
            int n = 0;
            for (String s : skipped) {
                if (n++ >= 15) break;
                sb.append("  ").append(s).append("\n");
            }
            if (skipped.size() > n) {
                sb.append("  … 其余 ").append(skipped.size() - n).append(" 个\n");
            }
        }
        return sb.toString();
    }

    /** 安全判定复用 Safety —— 和 fn 命令共用同一套规则，避免两边漂移 */
    private static boolean isSafeName(String name) {
        return Safety.isSafeName(name);
    }

    // ==================================================================
    //  读取
    // ==================================================================

    private static Object readField(String host, String name) {
        Class<?> c = load(host);
        if (c == null) return null;
        try {
            Field f = c.getDeclaredField(name);
            if (!Modifier.isStatic(f.getModifiers())) return null;
            f.setAccessible(true);
            Object v = f.get(null);
            // 只保留基本类型和字符串，复杂对象不打印
            if (v == null) return "null";
            if (v instanceof Number || v instanceof Boolean
                    || v instanceof Character || v instanceof String) {
                return v;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object callStaticNoArg(String host, String name) {
        Class<?> c = load(host);
        if (c == null) return null;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            if (!Modifier.isStatic(m.getModifiers())) continue;
            if (m.getParameterTypes().length != 0) continue;
            try {
                m.setAccessible(true);
                Object r = m.invoke(null);
                if (r == null) return "null";
                // 只留能直读的类型；数组/对象转成简短描述
                if (r instanceof Number || r instanceof Boolean
                        || r instanceof Character || r instanceof String) {
                    return r;
                }
                if (r instanceof Object[]) {
                    return "[" + ((Object[]) r).length + " 项]";
                }
                return "<" + r.getClass().getSimpleName() + ">";
            } catch (Throwable t) {
                Throwable root = t;
                while (root.getCause() != null) root = root.getCause();
                return "✘" + root.getClass().getSimpleName();
            }
        }
        return null;
    }

    private static Class<?> load(String host) {
        String fq = ClassPkg.fqcn(host);
        if (fq != null) {
            try {
                return Class.forName(fq);
            } catch (Throwable ignored) { }
        }
        int dollar = host.lastIndexOf('$');
        if (dollar > 0) {
            fq = ClassPkg.fqcn(host.substring(dollar + 1));
            if (fq != null) {
                try {
                    return Class.forName(fq);
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static String clip(Object v) {
        String s = String.valueOf(v);
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    private static final class Row {
        final String host;
        final String name;
        final String suffix;
        final Object value;

        Row(String host, String name, String suffix, Object value) {
            this.host = host;
            this.name = name;
            this.suffix = suffix;
            this.value = value;
        }
    }
}
