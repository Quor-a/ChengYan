package com.seltran.shell.kit.engine;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * fn —— 把隐藏的判定函数探测成完整的输入输出表。
 *
 * ── 发现 ──
 *
 * 隐藏 API 里有 68 个这样的静态方法：
 *
 *     ActivityManager.isProcStateBackground(int)   → true / false
 *     AppOpsManager.opToPermission(int)            → "android.permission.READ_SMS"
 *     UserHandle.isApp(int uid)                    → true / false
 *
 * 它们是**纯函数**：给一个整数，返回一个结果，不改任何状态。
 * 单次调用意义不大，但**遍历一遍取值范围**就得到官方判定表：
 *
 *     isProcStateBackground(0..20)  → 哪些进程状态算后台
 *     opToPermission(0..100)        → 每个 op code 对应哪个权限
 *
 * 这类表平时要翻源码或 dumpsys 才看得到。
 *
 * ── 和 convert 的关系 ──
 *
 * convert 只处理名字以 ToString/ToName 结尾的转换器（18 个）。
 * fn 覆盖所有安全纯函数（68 个），是 convert 的超集。
 *
 * ── 安全 ──
 *
 * 复用 Safety 的驼峰分词判定。特别注意这些"静态单参"必须排除：
 *
 *     Process.killProcessQuiet(int pid)     ← 传个 pid 就真杀了
 *     Process.setUid(int uid)
 *     SurfaceControl.clearBootDisplayMode(IBinder)
 *
 * 68 个可探测 / 其余一律跳过。
 */
public final class CmdFn implements Shell.Command {

    /** 默认探测范围 0..N */
    private static final int DEFAULT_MAX = 24;

    public String name() { return "fn"; }
    public String desc() { return "★ 探测隐藏纯函数，生成完整输入输出表"; }
    public String usage() {
        return "fn list                        列出可探测的纯函数\n"
             + "fn probe <类名> <方法> [最大值]   批量探测 0..N\n"
             + "fn call <类名> <方法> <值>        单个调用\n"
             + "fn all [最大值]                  ★ 全部纯函数 × 0..N\n"
             + "fn find <结果片段> [最大值]        在探测结果里搜\n"
             + "\n"
             + "── 解决什么 ──\n"
             + "隐藏 API 里有 68 个纯函数，单次调用意义不大，\n"
             + "但遍历取值范围就得到官方判定表:\n"
             + "\n"
             + "  isProcStateBackground(0..20)  → 哪些进程状态算后台\n"
             + "  opToPermission(0..100)        → 每个 op code 对应哪个权限\n"
             + "  UserHandle.isApp(uid)         → 哪些 uid 是普通 App\n"
             + "\n"
             + "── 和 convert 的区别 ──\n"
             + "  convert 只做名字以 ToString/ToName 结尾的转换器（18 个）\n"
             + "  fn     覆盖所有安全纯函数（68 个），是超集\n"
             + "\n"
             + "── 安全 ──\n"
             + "复用 Safety 的驼峰分词判定。这些同为静态单参、必须排除:\n"
             + "  Process.killProcessQuiet(int pid)   ← 传个 pid 就真杀了\n"
             + "  Process.setUid(int uid)\n"
             + "\n"
             + "例:\n"
             + "  fn probe ActivityManager isProcStateBackground 20\n"
             + "  fn call AppOpsManager opToPermission 1\n"
             + "  fn all 16\n"
             + "  fn find READ_CONTACTS";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "list":
                return list();
            case "call":
                if (argv.length < 3) {
                    throw new Shell.CmdException("用法: fn call <类名> <方法> <值>");
                }
                return call(argv[1], argv[2], argv[3]);
            case "probe": {
                String cls = Shell.need(argv, 1, usage());
                String m = Shell.need(argv, 2, usage());
                int max = argv.length > 3 ? Shell.needInt(argv, 3, usage()) : DEFAULT_MAX;
                return probe(cls, m, max);
            }
            case "all":
                return all(argv.length > 1 ? Shell.needInt(argv, 1, usage()) : DEFAULT_MAX);
            case "find": {
                String kw = Shell.need(argv, 1, usage());
                int max = argv.length > 2 ? Shell.needInt(argv, 2, usage()) : DEFAULT_MAX;
                return find(kw, max);
            }
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  发现纯函数
    // ==================================================================



    /** 复用 Decoders —— 和 explain 共用同一批，避免两边漂移 */
    private static List<Decoders.D> discover() {
        return Decoders.all();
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

    // ==================================================================
    //  各子命令
    // ==================================================================

    private static String list() {
        List<Decoders.D> fns = discover();
        if (fns.isEmpty()) {
            return "没发现可探测的纯函数。\n"
                 + "  两种可能，用这两条命令区分:\n"
                 + "    hidden test   → 隐藏 API 限制解除没有\n"
                 + "    reach ok      → 索引里的类在当前进程能加载哪些\n"
                 + "  类加载不到时本命令不会有输出，不是命令坏了。";
        }
        StringBuilder sb = new StringBuilder(
                "可探测的纯函数 " + fns.size() + " 个:\n\n");
        for (Decoders.D f : fns) {
            sb.append(String.format("  %-52s → %s%n", f.name(),
                    f.retName()));
        }
        sb.append("\n  批量探测: fn probe <类名> <方法> [最大值]\n")
          .append("  全部探测: fn all ").append(DEFAULT_MAX).append("\n")
          .append("\n  已排除所有含写语义的方法（如 killProcessQuiet）。");
        return sb.toString();
    }

    private static String call(String cls, String method, String valueSpec) {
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

        String why = Safety.whyUnsafe(method);
        if (!why.isEmpty()) {
            return "✘ 拒绝调用 " + method + "：" + why + "\n"
                 + "  该方法有写语义，自动调用可能改变系统状态。\n"
                 + "  确认无副作用请改用 reflect call。";
        }
        if (!Modifier.isStatic(target.getModifiers())) {
            return "✘ 非静态方法，需要先有对象实例";
        }
        Class<?>[] ps = target.getParameterTypes();
        if (ps.length != 1) {
            return "✘ 需要 " + ps.length + " 个参数，本命令只支持单参";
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
            sb.append("\n✔ 调用成功");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            sb.append("✘ 调用失败: ").append(root);
        }
        return sb.toString();
    }

    /** 单个纯函数的完整映射表 */
    private static String probe(String cls, String method, int max) {
        if (max < 0 || max > 500) throw new Shell.CmdException("最大值范围 0..500");
        List<Decoders.D> fns = discover();
        String want = cls + "." + method;
        for (Decoders.D f : fns) {
            if (f.name().equals(want)) {
                StringBuilder sb = new StringBuilder();
                sb.append("── ").append(want).append("  0..").append(max)
                  .append(" ──\n\n");
                for (int v = 0; v <= max; v++) {
                    sb.append(String.format("    %4d = %s%n", v, f.call(v)));
                }
                return sb.toString();
            }
        }
        // 没找到，说明可能被安全规则拦了
        String why = Safety.whyUnsafe(method);
        if (!why.isEmpty()) {
            return "✘ " + want + " 不在可探测列表里：" + why + "\n"
                 + "  有写语义的方法不会自动探测。确认无副作用请用:\n"
                 + "    reflect call <全限定类名> " + method + " i:<值>";
        }
        return "✘ 找不到: " + want + "\n  用 fn list 看可探测的有哪些。";
    }

    private static String all(int max) {
        if (max < 0 || max > 200) throw new Shell.CmdException("最大值范围 0..200");
        List<Decoders.D> fns = discover();
        if (fns.isEmpty()) return "没发现可探测的纯函数（先跑 fn list）";

        StringBuilder sb = new StringBuilder();
        sb.append("── 全部纯函数 ").append(fns.size()).append(" 个 × 0..")
          .append(max).append(" ──\n\n");
        for (Decoders.D f : fns) {
            sb.append("【").append(f.name()).append("】\n");
            for (int v = 0; v <= max; v++) {
                sb.append(String.format("    %4d = %s%n", v, f.call(v)));
            }
            sb.append("\n");
        }
        sb.append("  结果太多时用 fn find <片段> 只搜关心的。");
        return sb.toString();
    }

    private static String find(String kw, int max) {
        if (max < 0 || max > 200) throw new Shell.CmdException("最大值范围 0..200");
        List<Decoders.D> fns = discover();
        if (fns.isEmpty()) return "没发现可探测的纯函数";
        String lower = kw.toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        int hits = 0;
        List<String> blocks = new ArrayList<>();
        for (Decoders.D f : fns) {
            List<String> line = new ArrayList<>();
            for (int v = 0; v <= max; v++) {
                String r = f.call(v);
                if (r.startsWith("✘")) continue;
                if (r.toLowerCase(Locale.ROOT).contains(lower)) {
                    line.add(v + "=" + r);
                }
            }
            if (line.isEmpty()) continue;
            hits += line.size();
            StringBuilder b = new StringBuilder("【" + f.name() + "】\n");
            for (String s : line) b.append("    ").append(s).append("\n");
            blocks.add(b.toString());
        }
        if (hits == 0) {
            return "无匹配: " + kw + "\n  范围只到 " + max
                 + "，有些枚举值更大，用 fn find <片段> <更大值>";
        }
        sb.append("匹配 ").append(hits).append(" 处:\n\n");
        for (String b : blocks) sb.append(b).append("\n");
        return sb.toString();
    }
}
