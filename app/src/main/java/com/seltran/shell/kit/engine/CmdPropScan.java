package com.seltran.shell.kit.engine;

import com.seltran.shell.kit.SysProps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * propscan —— 全量枚举系统属性。
 *
 * 之前 sysprop list 只能列几十个内置常用键，因为
 * "property_service 未暴露遍历接口，SystemProperties 也没有 list 方法"。
 *
 * 这条路走不通，但换个入口就行：属性绝大多数来自编译期写死的 .prop 文件，
 * 那些文件 0644 全局可读。于是：
 *   属性名清单  ← 读 /system/build.prop 等文件
 *   运行时实际值 ← SystemProperties.get()
 *
 * 两者分开取，就绕过了"无法枚举"。
 *
 * 副产品：把编译期值和运行时值放一起比对，
 * 能看出哪些属性被运行时改过（persist. 开头的尤其常见）。
 */
public final class CmdPropScan implements Shell.Command {

    public String name() { return "propscan"; }
    public String desc() { return "★ 全量枚举系统属性（读 .prop 文件绕过无遍历接口的限制）"; }
    public String usage() {
        return "propscan files                 各 .prop 文件的可读性与条数\n"
             + "propscan all [前缀]             全部属性名 + 运行时值\n"
             + "propscan diff [前缀]            ★ 编译期值 vs 运行时值，列出被改过的\n"
             + "propscan find <关键字>           在全部属性名里搜\n"
             + "propscan count                  统计\n"
             + "\n"
             + "── 为什么以前做不到 ──\n"
             + "property_service 没有暴露遍历接口，SystemProperties 也没有\n"
             + "list 方法，所以纯 API 路径无法全量枚举——这是真实限制。\n"
             + "\n"
             + "但这些属性绝大多数来自编译期写死的 .prop 文件，\n"
             + "/system/build.prop、/vendor/build.prop、/product/build.prop…\n"
             + "权限 0644 全局可读，普通 App 直接 fopen 就能读。\n"
             + "\n"
             + "于是拆成两步：属性名从文件来，运行时值从 API 来。\n"
             + "\n"
             + "── propscan diff 的价值 ──\n"
             + "编译期写在文件里的值，和运行时实际生效的值，可能不一样：\n"
             + "  · persist.* 会被运行时改写并持久化到 /data/property\n"
             + "  · 某些属性由 init 脚本或其它进程在启动时覆盖\n"
             + "  · ro.* 开头的是只读的，理论上不该变，变了说明被改过\n"
             + "\n"
             + "比一下就知道哪些被动过。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "files": {
                List<PropFiles.FileInfo> infos = PropFiles.survey();
                StringBuilder sb = new StringBuilder("── .prop 文件 ──\n");
                int total = 0;
                for (PropFiles.FileInfo fi : infos) {
                    if (!fi.readable) {
                        sb.append(String.format("  · %-34s （不存在或不可读）%n", fi.path));
                        continue;
                    }
                    total += fi.count;
                    sb.append(String.format("  ✔ %-34s %4d 条%n", fi.path, fi.count));
                }
                sb.append("\n合计 ").append(total).append(" 条（去重后见 count）");
                return sb.toString();
            }

            case "count": {
                Map<String, String> all = PropFiles.parseAll();
                StringBuilder sb = new StringBuilder();
                sb.append(Shell.kv("属性名总数", all.size()));
                sb.append(Shell.kv("可读 prop 文件", PropFiles.readableCount()));
                int haveValue = 0;
                for (String k : all.keySet()) {
                    String v = SysProps.get(k);
                    if (v != null && !v.isEmpty()) haveValue++;
                }
                sb.append(Shell.kv("运行时有值", haveValue));
                sb.append(Shell.kv("运行时为空", all.size() - haveValue));
                sb.append("\n运行时为空的多半是编译期占位、运行时未启用的项。");
                return sb.toString();
            }

            case "all": {
                String prefix = argv.length > 1 ? argv[1] : null;
                Map<String, String> all = PropFiles.parseAll();
                List<String> keys = new ArrayList<>(all.keySet());
                Collections.sort(keys);
                StringBuilder sb = new StringBuilder();
                int n = 0, shown = 0;
                for (String k : keys) {
                    if (prefix != null && !k.startsWith(prefix)) continue;
                    n++;
                    if (shown >= 60) continue;
                    String runtime = SysProps.get(k);
                    sb.append(String.format("  %-46s %s%n", k,
                            runtime == null || runtime.isEmpty() ? "(空)" : cut(runtime)));
                    shown++;
                }
                sb.insert(0, "属性 " + n + " 个" + (shown < n ? "（显示前 " + shown + "）" : "") + ":\n");
                if (shown < n) {
                    sb.append("  … 其余 ").append(n - shown)
                      .append(" 个，用前缀过滤或 propscan find 收窄\n");
                }
                return sb.toString();
            }

            case "find": {
                String kw = Shell.need(argv, 1, usage()).toLowerCase();
                Map<String, String> all = PropFiles.parseAll();
                List<String> keys = new ArrayList<>(all.keySet());
                Collections.sort(keys);
                StringBuilder sb = new StringBuilder();
                int n = 0, shown = 0;
                for (String k : keys) {
                    if (!k.toLowerCase().contains(kw)) continue;
                    n++;
                    if (shown >= 40) continue;
                    String runtime = SysProps.get(k);
                    sb.append(String.format("  %-46s %s%n", k,
                            runtime == null || runtime.isEmpty() ? "(空)" : cut(runtime)));
                    shown++;
                }
                if (n == 0) return "无匹配: " + kw;
                sb.insert(0, "匹配 " + n + " 个:\n");
                if (shown < n) sb.append("  … 其余 ").append(n - shown).append(" 个\n");
                return sb.toString();
            }

            case "diff": {
                String prefix = argv.length > 1 ? argv[1] : null;
                return diff(prefix);
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    /** 编译期值 vs 运行时值 */
    private static String diff(String prefix) {
        Map<String, String> files = PropFiles.parseAll();
        List<String> changed = new ArrayList<>();
        List<String> runtimeOnly = new ArrayList<>();

        List<String> keys = new ArrayList<>(files.keySet());
        Collections.sort(keys);

        int ro_changes = 0;
        for (String k : keys) {
            if (prefix != null && !k.startsWith(prefix)) continue;
            String buildVal = files.get(k);
            String runVal = SysProps.get(k);
            if (runVal == null) continue;

            if (!eq(buildVal, runVal)) {
                boolean isRo = k.startsWith("ro.");
                if (isRo) ro_changes++;
                changed.add(String.format("  %-40s %s → %s%s",
                        k, cut(buildVal), cut(runVal),
                        isRo ? "   ⚠ ro. 却变了" : ""));
            }
        }

        // 运行时有值但文件里没有的（由 init / 其它进程动态设置的）
        for (String k : CmdPropWatch.watchedKeys()) {
            if (files.containsKey(k)) continue;
            if (prefix != null && !k.startsWith(prefix)) continue;
            String v = SysProps.get(k);
            if (v != null && !v.isEmpty()) runtimeOnly.add("  " + k + " = " + cut(v));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 编译期 vs 运行时 ──\n\n");
        sb.append("【值不同 ").append(changed.size()).append(" 项】\n");
        if (changed.isEmpty()) {
            sb.append("  （没有差异，运行时值与编译期一致）\n");
        } else {
            int n = 0;
            for (String c : changed) {
                if (n++ >= 30) {
                    sb.append("  … 其余 ").append(changed.size() - n + 1).append(" 项\n");
                    break;
                }
                sb.append(c).append("\n");
            }
        }
        if (ro_changes > 0) {
            sb.append("\n⚠ 有 ").append(ro_changes).append(" 个 ro. 开头的属性与编译期值不同。\n")
              .append("  ro.* 本应只读，出现差异需要留意。\n");
        }
        if (!runtimeOnly.isEmpty()) {
            sb.append("\n【仅运行时存在 ").append(runtimeOnly.size()).append(" 项】\n");
            sb.append("  这些不在 .prop 文件里，由 init 或系统进程动态设置:\n");
            for (String r : runtimeOnly) sb.append(r).append("\n");
        }
        sb.append("\n常见原因: persist.* 被运行时改写并持久化到 /data/property；\n")
          .append("          init 脚本或其它进程在启动时覆盖了某些值。");
        return sb.toString();
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String cut(String s) {
        if (s == null) return "(空)";
        return s.length() > 44 ? s.substring(0, 44) + "…" : s;
    }
}
