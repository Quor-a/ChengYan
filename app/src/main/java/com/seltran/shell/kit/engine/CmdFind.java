package com.seltran.shell.kit.engine;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * find —— 跨全部数据表的统一搜索。
 *
 * 项目里散落着几万条数据：2400+ 常量、50 个接口 3236 个方法、
 * 上百个服务名、一堆系统属性、60 多个命令。
 * 想找某个东西但记不清它在哪张表里时，逐个命令去试很低效。
 *
 * 这条命令把它们全部打通，一次搜完。
 */
public final class CmdFind implements Shell.Command {

    /** 可搜索的域 */
    private static final String[] DOMAINS = {
            "all", "cmd", "svc", "iface", "method", "const", "prop", "pkg", "hidden"
    };

    public String name() { return "find"; }
    public String desc() { return "★ 跨命令/服务/接口/常量/属性/包的统一搜索"; }
    public String usage() {
        return "find <关键字> [域]        搜索，默认 all（全搜）\n"
             + "\n"
             + "域:\n"
             + "  cmd      shell 命令名\n"
             + "  svc      已注册的服务名\n"
             + "  iface    事务码表收录的 AIDL 接口\n"
             + "  method   ★ AIDL 方法名（3236 个里找）\n"
             + "  const    常量名（Settings/AM/UM/PM/Intent，2400+ 个）\n"
             + "  prop     系统属性名（.prop 文件全量 + 运行时值）\n"
             + "  pkg      已安装包的包名\n"
             + "  hidden   隐藏 API（@hide 成员，2678 个）\n"
             + "  all      以上全部\n"
             + "\n"
             + "例:\n"
             + "  find vibrator            # 跟振动有关的一切\n"
             + "  find reboot method       # 哪些接口有 reboot 方法\n"
             + "  find ADB const           # 常量里带 ADB 的\n"
             + "  find wifi svc            # 服务名里带 wifi 的\n"
             + "\n"
             + "输出按域分组，每域最多显示 20 条，末尾给出总数。\n"
             + "结果多时用域参数收窄。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String kw = Shell.need(argv, 0, usage());
        String domain = argv.length > 1 ? argv[1].toLowerCase() : "all";

        boolean ok = false;
        for (String d : DOMAINS) {
            if (d.equals(domain)) { ok = true; break; }
        }
        if (!ok) throw new Shell.CmdException("未知域: " + domain + "\n可用: "
                + String.join(" ", DOMAINS));

        String upper = kw.toUpperCase();
        String lower = kw.toLowerCase();

        StringBuilder sb = new StringBuilder();
        int total = 0;

        if (domain.equals("all") || domain.equals("cmd")) {
            total += searchCommands(sb, sh, lower, domain.equals("all"));
        }
        if (domain.equals("all") || domain.equals("svc")) {
            total += searchServices(sb, lower);
        }
        if (domain.equals("all") || domain.equals("iface")) {
            total += searchIfaces(sb, lower);
        }
        if (domain.equals("all") || domain.equals("method")) {
            total += searchMethods(sb, lower);
        }
        if (domain.equals("all") || domain.equals("const")) {
            total += searchConsts(sb, upper);
        }
        if (domain.equals("all") || domain.equals("prop")) {
            total += searchProps(sb, lower);
        }
        if (domain.equals("all") || domain.equals("pkg")) {
            total += searchPkgs(sb, sh.context(), lower);
        }
        if (domain.equals("all") || domain.equals("hidden")) {
            total += searchHidden(sb, lower);
        }

        if (total == 0) {
            return "无匹配: " + kw + "\n"
                 + "  换个关键词，或指定域（如 find " + kw + " method）";
        }
        sb.insert(0, "── 搜索「" + kw + "」共 " + total + " 处 ──\n");
        return sb.toString();
    }

    // ==================================================================
    //  各域
    // ==================================================================

    private static int searchCommands(StringBuilder sb, Shell sh, String kw, boolean grouped) {
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, Shell.Command> e : sh.commands().entrySet()) {
            String name = e.getKey();
            if (name.contains(kw) || e.getValue().desc().toLowerCase().contains(kw)
                    || e.getValue().usage().toLowerCase().contains(kw)) {
                hits.add(String.format("  %-12s %s", name, e.getValue().desc()));
            }
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【命令 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= (grouped ? 12 : 40)) break;
            sb.append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        return hits.size();
    }

    private static int searchServices(StringBuilder sb, String kw) {
        List<String> hits = new ArrayList<>();
        for (String s : com.seltran.shell.kit.SysServices.listServices()) {
            if (s.toLowerCase().contains(kw)) hits.add(s);
        }
        if (hits.isEmpty()) return 0;
        sb.append("\n【服务 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= 20) break;
            sb.append("  ").append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        return hits.size();
    }

    private static int searchIfaces(StringBuilder sb, String kw) {
        List<String> hits = new ArrayList<>();
        for (String i : TransactionCodes.interfaces()) {
            if (i.toLowerCase().contains(kw)) hits.add(i);
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【AIDL 接口 ").append(hits.size()).append("】\n");
        for (String h : hits) {
            sb.append(String.format("  %-30s %d 个方法%n", h, TransactionCodes.countOf(h)));
        }
        return hits.size();
    }

    /** 在 3236 个 AIDL 方法名里搜 —— 这是最有价值的一项 */
    private static int searchMethods(StringBuilder sb, String kw) {
        List<String> hits = new ArrayList<>();
        for (String iface : TransactionCodes.interfaces()) {
            Map<String, Integer> tbl = TransactionCodes.table(iface);
            for (Map.Entry<String, Integer> e : tbl.entrySet()) {
                if (e.getKey().toLowerCase().contains(kw)) {
                    hits.add(String.format("  %-42s %-26s 码=%d",
                            e.getKey(), iface, e.getValue()));
                }
            }
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【AIDL 方法 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= 20) break;
            sb.append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        sb.append("  找到后用: binder call <服务> <方法> <参数…>\n");
        return hits.size();
    }

    /** 在隐藏 API 索引里搜 */
    private static int searchHidden(StringBuilder sb, String kw) {
        java.util.List<String> hits = HiddenApiIndex.search(kw, null);
        if (hits.isEmpty()) return 0;
        sb.append("\n【隐藏 API ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= 15) break;
            sb.append("  ").append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        sb.append("  查看某类全部: hide <类名>\n");
        return hits.size();
    }

    private static final String[][] CONST_CLASSES = {
            {"Settings.Global",  "com.seltran.shell.kit.SettingsKeys$Global"},
            {"Settings.Secure",  "com.seltran.shell.kit.SettingsKeys$Secure"},
            {"Settings.System",  "com.seltran.shell.kit.SettingsKeys$System"},
            {"ActivityManager",  "com.seltran.shell.kit.AmKeys"},
            {"UserManager",      "com.seltran.shell.kit.UmKeys"},
            {"PackageManager",   "com.seltran.shell.kit.PmKeys"},
            {"Intent",           "com.seltran.shell.kit.IntentKeys"},
    };

    private static int searchConsts(StringBuilder sb, String kw) {
        List<String> hits = new ArrayList<>();
        for (String[] cc : CONST_CLASSES) {
            Class<?> c;
            try {
                c = Class.forName(cc[1]);
            } catch (Throwable t) {
                continue;
            }
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) continue;
                String name = f.getName();
                if (!name.toUpperCase().contains(kw)) continue;
                String val;
                try {
                    f.setAccessible(true);
                    val = String.valueOf(f.get(null));
                } catch (Throwable t) {
                    val = "?";
                }
                if (val.length() > 40) val = val.substring(0, 40) + "…";
                hits.add(String.format("  %-44s %-18s %s", name, cc[0], val));
            }
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【常量 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= 20) break;
            sb.append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        return hits.size();
    }

    private static int searchProps(StringBuilder sb, String kw) {
        List<String> hits = new ArrayList<>();
        // 用 propscan 那套：从 .prop 文件解析出全量属性名，再补上已知动态键
        for (String k : PropFiles.parseAll().keySet()) {
            if (k.toLowerCase().contains(kw)) hits.add(k);
        }
        for (String k : CmdPropWatch.watchedKeys()) {
            if (k.toLowerCase().contains(kw) && !hits.contains(k)) hits.add(k);
        }
        // 用户可能直接给了一个完整属性名，试着读一下
        if (!kw.isEmpty() && !hits.contains(kw)) {
            String v = com.seltran.shell.kit.SysProps.get(kw);
            if (v != null && !v.isEmpty()) hits.add(kw);
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【系统属性 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String k : hits) {
            if (n++ >= 20) break;
            String v = com.seltran.shell.kit.SysProps.get(k);
            sb.append(String.format("  %-46s %s%n", k, v == null ? "(空)" : v));
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        return hits.size();
    }

    private static int searchPkgs(StringBuilder sb, Context ctx, String kw) {
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> ps = pm.getInstalledPackages(0);
        List<String> hits = new ArrayList<>();
        for (PackageInfo pi : ps) {
            if (pi.packageName.toLowerCase().contains(kw)) hits.add(pi.packageName);
        }
        if (hits.isEmpty()) return 0;
        Collections.sort(hits);
        sb.append("\n【包名 ").append(hits.size()).append("】\n");
        int n = 0;
        for (String h : hits) {
            if (n++ >= 20) break;
            sb.append("  ").append(h).append("\n");
        }
        if (hits.size() > n) sb.append("  … 其余 ").append(hits.size() - n).append(" 个\n");
        return hits.size();
    }
}
