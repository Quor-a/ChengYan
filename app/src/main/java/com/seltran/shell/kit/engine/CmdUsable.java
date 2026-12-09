package com.seltran.shell.kit.engine;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * usable —— 在 4546 个隐藏成员里，实时筛出普通 App 真能用的。
 *
 * ── 为什么需要 ──
 *
 * hide 给出的是全量清单，但其中大量成员：
 *   · 是实例方法，需要先有对象才能调
 *   · 走 Binder 到系统服务，被 signature 权限挡住
 *   · 所在类当前进程里根本加载不到
 *
 * 这份清单看着很全，却不知道哪些能落地。这条命令**运行时实际探测**：
 * 真的去 Class.forName、真的去取 Method/Field、真的调一次，
 * 按结果分类，而不是靠猜。
 *
 * ── 分档 ──
 *
 *   A 可直接用    静态、无参或纯转换、实测调用成功
 *   B 需对象实例  非静态，要先构造/拿到对象
 *   C 需权限      能取到但 invoke 抛 SecurityException
 *   D 拿不到      类加载失败或成员不存在
 */
public final class CmdUsable implements Shell.Command {

    public String name() { return "usable"; }
    public String desc() { return "★ 实时探测：4546 个里哪些普通 App 真能用"; }
    public String usage() {
        return "usable scan [类关键字]       实测扫描（默认全部，较慢）\n"
             + "usable a [类关键字]          只列 A 档（可直接用）\n"
             + "usable try <类> <成员>       单独试一个成员\n"
             + "\n"
             + "── 四档 ──\n"
             + "  A 可直接用     静态、无参或纯转换，实测调用成功\n"
             + "  B 需对象实例   非静态，要先构造/拿到对象\n"
             + "  C 需权限       能取到但 invoke 被拒\n"
             + "  D 拿不到       类加载失败或成员不存在\n"
             + "\n"
             + "── 和 hide 的区别 ──\n"
             + "  hide     静态清单（源码里有什么）\n"
             + "  usable   运行时实测（这台机器上真能调哪些）\n"
             + "\n"
             + "扫描会真的调用无参静态方法，所以有副作用的方法\n"
             + "（名字含 reboot/shutdown/kill/clear/reset）会被跳过。\n"
             + "\n"
             + "例:\n"
             + "  usable a PowerManager\n"
             + "  usable try android.os.SystemProperties get\n"
             + "  usable scan Process";
    }

    /** 有副作用、不能随便调的方法名关键字 */
    private static final String[] DANGEROUS = {
            "reboot", "shutdown", "kill", "clear", "reset", "destroy",
            "remove", "delete", "uninstall", "force", "crash", "abort",
            "terminate", "wipe", "format", "unmount", "write", "set",
    };

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        if (sub.equals("try")) {
            String cls = Shell.need(argv, 1, usage());
            String member = Shell.need(argv, 2, usage());
            return tryOne(cls, member);
        }

        boolean onlyA = sub.equals("a");
        if (!onlyA && !sub.equals("scan")) {
            throw new Shell.CmdException("未知子命令: " + sub);
        }

        String kw = argv.length > 1 ? argv[1] : null;
        return scan(kw, onlyA);
    }

    // ==================================================================
    //  扫描
    // ==================================================================

    private static String scan(String kw, boolean onlyA) {
        StringBuilder sb = new StringBuilder();
        List<String>[] buckets = newListArray();
        int[] counts = new int[4];

        for (String file : HiddenApiIndex.classes()) {
            if (kw != null && !file.toLowerCase(Locale.ROOT)
                    .contains(kw.toLowerCase(Locale.ROOT))) continue;
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(file);
            if (es == null) continue;

            for (HiddenApiIndex.Entry e : es) {
                // 只测方法，字段按静态常量单独判断
                if (e.kind == HiddenApiIndex.Kind.FIELD) {
                    if (!e.isStatic) {
                        counts[1]++;
                        if (!onlyA) {
                            String host = e.owner != null ? e.owner : file;
                            buckets[1].add(host + "." + e.name + "  " + e.detail);
                        }
                        continue;
                    }
                    int t = probeField(file, e);
                    counts[t]++;
                    if (!onlyA || t == 0) {
                        String host = e.owner != null ? e.owner : file;
                        buckets[t].add(host + "." + e.name + "  " + e.detail);
                    }
                    continue;
                }
                if (e.kind != HiddenApiIndex.Kind.METHOD) continue;

                // 索引已标记 static，非静态的直接判为 B 档（需对象），
                // 不必再走反射 —— 省掉大量无意义的调用尝试
                if (!e.isStatic) {
                    counts[1]++;
                    if (!onlyA) {
                        String host = e.owner != null ? e.owner : file;
                        buckets[1].add(host + "." + e.name + "  " + e.detail);
                    }
                    continue;
                }

                int t = probeMethod(file, e);
                counts[t]++;
                if (!onlyA || t == 0) {
                    String host = e.owner != null ? e.owner : file;
                    buckets[t].add(host + "." + e.name + "  " + e.detail);
                }
            }
        }

        char[] tag = {'A', 'B', 'C', 'D'};
        String[] names = {"可直接用（实测调用成功）", "需对象实例",
                          "需权限（被拒）", "拿不到"};
        sb.append("── 隐藏成员实测分档 ──\n");
        if (kw != null) sb.append("范围: 含 \"").append(kw).append("\" 的类\n");
        sb.append("\n");
        for (int i = 0; i < 4; i++) {
            sb.append(String.format("  %c %-24s %d%n", tag[i], names[i], counts[i]));
        }
        sb.append("\n");

        for (int i = 0; i < 4; i++) {
            if (onlyA && i != 0) continue;
            if (buckets[i].isEmpty()) continue;
            sb.append("\n【").append(tag[i]).append(" ").append(names[i])
              .append(" ").append(buckets[i].size()).append("】\n");
            int n = 0;
            for (String s : buckets[i]) {
                if (n++ >= 25) {
                    sb.append("  … 其余 ").append(buckets[i].size() - n + 1).append(" 个\n");
                    break;
                }
                sb.append("  ").append(s).append("\n");
            }
        }
        sb.append("\n  单独试: usable try <类> <成员>");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<String>[] newListArray() {
        List<String>[] a = new List[4];
        for (int i = 0; i < 4; i++) a[i] = new ArrayList<>();
        return a;
    }

    // ==================================================================
    //  探测
    // ==================================================================

    /** 0=A 1=B 2=C 3=D */
    private static int probeMethod(String file, HiddenApiIndex.Entry e) {
        Class<?> c = loadClass(file, e);
        if (c == null) return 3;

        // 找同名方法（不看参数类型，因为索引里的类型是源码文本）
        Method target = null;
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(e.name)) {
                target = m;
                break;
            }
        }
        if (target == null) {
            for (Method m : c.getMethods()) {
                if (m.getName().equals(e.name)) {
                    target = m;
                    break;
                }
            }
        }
        if (target == null) return 3;

        if (!Modifier.isStatic(target.getModifiers())) return 1;

        // 静态：参数为空就试着真调一次
        if (target.getParameterTypes().length == 0) {
            if (isDangerous(e.name)) return 1;   // 有副作用的不调
            try {
                target.setAccessible(true);
                target.invoke(null);
                return 0;
            } catch (Throwable t) {
                Throwable root = t;
                while (root.getCause() != null) root = root.getCause();
                if (root instanceof SecurityException) return 2;
                return 1;   // 其它异常多半是依赖上下文，不算权限问题
            }
        }
        // 有参数：只判断能否取到，标 B（需要你给参数）
        return 1;
    }

    /** 0=A 1=B 2=C 3=D */
    private static int probeField(String file, HiddenApiIndex.Entry e) {
        Class<?> c = loadClass(file, e);
        if (c == null) return 3;
        try {
            Field f = c.getDeclaredField(e.name);
            if (!Modifier.isStatic(f.getModifiers())) return 1;
            f.setAccessible(true);
            f.get(null);
            return 0;   // 静态常量，直接可读，无需权限
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            if (root instanceof SecurityException) return 2;
            return 3;
        }
    }

    /** 优先用宿主类（嵌套情形），失败才退回顶层类名 */
    private static Class<?> loadClass(String file, HiddenApiIndex.Entry e) {
        // owner 形如 ActivityManager$TaskDescription，用映射表能直接得到
        // 全限定名 android.app.ActivityManager$TaskDescription
        if (e.owner != null && !e.owner.isEmpty()) {
            Class<?> c = tryLoad(e.owner);
            if (c != null) return c;
            // owner 可能是深层嵌套，取最后一段再试
            int dollar = e.owner.lastIndexOf('$');
            if (dollar > 0) {
                c = tryLoad(e.owner.substring(dollar + 1));
                if (c != null) return c;
            }
        }
        return tryLoad(file);
    }

    private static Class<?> tryLoad(String simple) {
        // 优先查生成的映射表（包名直接来自源码 package 行，不用猜）
        String fq = ClassPkg.fqcn(simple);
        if (fq != null) {
            try {
                return Class.forName(fq);
            } catch (Throwable ignored) { }
        }
        // 兜底：猜包名
        String[] pkgs = {
                "android.os.", "android.app.", "android.content.",
                "android.content.pm.", "android.provider.", "android.view.",
                "android.hardware.", "android.hardware.display.",
                "android.app.admin.", "android.os.storage.",
                "android.media.", "android.telephony.", "android.",
                "com.android.internal.",
        };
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

    private static String tryOne(String cls, String member) {
        Class<?> c = null;
        try {
            c = Class.forName(cls);
        } catch (Throwable t) {
            // 简单类名则补包名再试
            c = tryLoad(cls);
        }
        if (c == null) return "✘ 加载不到类: " + cls;

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(c.getName()).append(".").append(member).append(" ──\n");

        // 先当字段
        try {
            Field f = c.getDeclaredField(member);
            f.setAccessible(true);
            Object v = Modifier.isStatic(f.getModifiers()) ? f.get(null) : null;
            sb.append(Shell.kv("类型", "字段"));
            sb.append(Shell.kv("静态", Modifier.isStatic(f.getModifiers())));
            if (Modifier.isStatic(f.getModifiers())) {
                sb.append(Shell.kv("值", String.valueOf(v)));
                sb.append("\n✔ 可读，无需权限");
            } else {
                sb.append("\n  非静态字段，需要先有对象实例");
            }
            return sb.toString();
        } catch (NoSuchFieldException ignored) { } catch (Throwable t) {
            sb.append("✘ 读取失败: ").append(t);
            return sb.toString();
        }

        // 再当方法
        Method target = null;
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(member)) { target = m; break; }
        }
        if (target == null) {
            for (Method m : c.getMethods()) {
                if (m.getName().equals(member)) { target = m; break; }
            }
        }
        if (target == null) return "✘ " + c.getName() + " 里没有成员: " + member;

        boolean stat = Modifier.isStatic(target.getModifiers());
        sb.append(Shell.kv("类型", "方法"));
        sb.append(Shell.kv("静态", stat));
        sb.append(Shell.kv("参数", target.getParameterTypes().length));
        sb.append(Shell.kv("返回", target.getReturnType().getSimpleName()));

        if (!stat) {
            sb.append("\n  非静态方法，需要先构造对象:\n    reflect new ").append(c.getName());
            return sb.toString();
        }
        if (target.getParameterTypes().length > 0) {
            sb.append("\n  有参数，用: reflect call ").append(c.getName())
              .append(" ").append(member).append(" <参数…>");
            return sb.toString();
        }
        if (isDangerous(member)) {
            sb.append("\n  ⚠ 名字含危险关键字，自动跳过实际调用。\n")
              .append("    确认无副作用再手动调。");
            return sb.toString();
        }
        try {
            target.setAccessible(true);
            Object r = target.invoke(null);
            sb.append(Shell.kv("调用结果", String.valueOf(r)));
            sb.append("\n✔ 可直接调用，无需权限");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            sb.append("\n✘ 调用失败: ").append(root);
            if (root instanceof SecurityException) {
                sb.append("\n  被服务端/框架按权限拒绝。");
            }
        }
        return sb.toString();
    }

    private static boolean isDangerous(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String d : DANGEROUS) {
            if (lower.contains(d)) return true;
        }
        return false;
    }
}
