package com.seltran.shell.kit.engine;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * find —— 跨全部数据表的统一搜索。
 *
 * 项目里散落着几万条数据：2400+ 常量、50 个接口 3236 个方法、
 * 上百个服务名、一堆系统属性、60 多个命令。
 * 想找某个东西但记不清它在哪张表里时，逐个命令去试很低效。
 *
 * 这条命令把它们全部打通，一次搜完。
 *
 * ── 关于「域」参数（踩过的坑） ──
 *
 * 旧版把第二个参数**强制**当域，不在域表里就直接报
 *   `find battery health` → 「未知域: health」
 * 于是「battery health」这种很自然的多关键字查询用不了，
 * 而且报错只说"未知域"，不说"你其实可以不加域"。
 *
 * 现在：**第一个能识别的域才算域，其余一律当关键字**（全部满足才算命中），
 * 并在输出里注明「health 不是域，已当作关键字」。
 * 这样 `find battery health`、`find wake method`、`find adb_enabled prop` 都对。
 */
public final class CmdFind implements Shell.Command {

    /** 可搜索的域 */
    private static final String[] DOMAINS = {
            "all", "cmd", "svc", "iface", "method", "const", "prop", "pkg", "hidden"
    };

    public String name() { return "find"; }
    public String desc() { return "★ 跨命令/服务/接口/常量/属性/包的统一搜索（多关键字 AND）"; }
    public String usage() {
        return "find <关键字…> [域]       搜索，默认 all（全搜）\n"
             + "\n"
             + "多个关键字用空格分开，**全部满足**才算命中（AND）。\n"
             + "域可以写在第 2 个及之后任意位置；不写就是全搜。\n"
             + "\n"
             + "域:\n"
             + "  cmd      shell 命令名\n"
             + "  svc      已注册的服务名\n"
             + "  iface    事务码表收录的 AIDL 接口\n"
             + "  method   ★ AIDL 方法名（3236 个里找）\n"
             + "  const    常量名（Settings/AM/UM/PM/Intent，2400+ 个）\n"
             + "  prop     系统属性名（.prop 文件全量 + 运行时值）\n"
             + "  pkg      已安装包的包名\n"
             + "  hidden   隐藏 API（@hide 成员）\n"
             + "  all      以上全部\n"
             + "\n"
             + "例:\n"
             + "  find vibrator            # 跟振动有关的一切\n"
             + "  find reboot method       # 哪些接口有 reboot 方法\n"
             + "  find ADB const           # 常量里带 ADB 的\n"
             + "  find wifi svc            # 服务名里带 wifi 的\n"
             + "  find battery health      # ★ 两个词都要有（以前会报「未知域」）\n"
             + "  find settings secure     # 设置相关且带 secure 的\n"
             + "\n"
             + "输出按域分组，每域最多显示 20 条，末尾给出总数。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String first = Shell.need(argv, 0, usage());

        String domain = "all";
        boolean domainSet = false;
        List<String> kws = new ArrayList<>();
        kws.add(first.toLowerCase(Locale.ROOT));
        List<String> notDomain = new ArrayList<>();

        for (int i = 1; i < argv.length; i++) {
            String a = argv[i].toLowerCase(Locale.ROOT);
            if (!domainSet && isDomain(a)) {
                domain = a;
                domainSet = true;
            } else {
                kws.add(a);
                if (isDomain(a)) {
                    // 第二个域写法（如 find x svc method）→ 只认第一个，其余当关键字
                    notDomain.add(argv[i]);
                } else if (i == 1) {
                    notDomain.add(argv[i]);
                }
            }
        }

        String[] kwArr = kws.toArray(new String[0]);
        String[] kwUpArr = new String[kwArr.length];
        for (int i = 0; i < kwArr.length; i++) kwUpArr[i] = kwArr[i].toUpperCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        // 附注：把「不像域的词」当关键字这件事说清楚，避免用户以为参数被吃了
        StringBuilder note = new StringBuilder();
        if (!notDomain.isEmpty()) {
            note.append("注：");
            for (int i = 0; i < notDomain.size(); i++) {
                if (i > 0) note.append("、");
                note.append("「").append(notDomain.get(i)).append("」");
            }
            note.append(" 不是域，已当作关键字（全部满足才命中）。\n")
                .append("    可用域: ").append(String.join(" ", DOMAINS)).append("\n");
        }

        int total = 0;
        if (domain.equals("all") || domain.equals("cmd")) {
            total += searchCommands(sb, sh, kwArr, domain.equals("all"));
        }
        if (domain.equals("all") || domain.equals("svc")) {
            total += searchServices(sb, kwArr);
        }
        if (domain.equals("all") || domain.equals("iface")) {
            total += searchIfaces(sb, kwArr);
        }
        if (domain.equals("all") || domain.equals("method")) {
            total += searchMethods(sb, kwArr);
        }
        if (domain.equals("all") || domain.equals("const")) {
            total += searchConsts(sb, kwUpArr);
        }
        if (domain.equals("all") || domain.equals("prop")) {
            total += searchProps(sb, kwArr);
        }
        if (domain.equals("all") || domain.equals("pkg")) {
            total += searchPkgs(sb, sh.context(), kwArr);
        }
        if (domain.equals("all") || domain.equals("hidden")) {
            total += searchHidden(sb, kwArr);
        }

        String head = "── 搜索「" + String.join(" ", kws) + "」"
                + (domainSet ? "（域: " + domain + "）" : "（全域）")
                + " 共 " + total + " 处 ──\n";
        if (total == 0) {
            return "无匹配: " + String.join(" ", kws) + "\n"
                 + note
                 + "  换个关键词，或减少关键字个数（现在是全部满足才算命中）\n"
                 + "  想只搜一个域: find " + first + " method";
        }
        sb.insert(0, note + head);
        return sb.toString();
    }

    private static boolean isDomain(String s) {
        for (String d : DOMAINS) if (d.equals(s)) return true;
        return false;
    }

    /** 全部关键字都出现才算命中（AND） */
    private static boolean hit(String text, String[] kws) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT);
        for (String k : kws) {
            if (!t.contains(k)) return false;
        }
        return true;
    }

    // ==================================================================
    //  各域
    // ==================================================================

    private static int searchCommands(StringBuilder sb, Shell sh, String[] kws, boolean grouped) {
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, Shell.Command> e : sh.commands().entrySet()) {
            String name = e.getKey();
            String hay = name + "\n" + e.getValue().desc() + "\n" + e.getValue().usage();
            if (hit(hay, kws)) {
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

    private static int searchServices(StringBuilder sb, String[] kws) {
        List<String> hits = new ArrayList<>();
        for (String s : com.seltran.shell.kit.SysServices.listServices()) {
            if (hit(s, kws)) hits.add(s);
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

    private static int searchIfaces(StringBuilder sb, String[] kws) {
        List<String> hits = new ArrayList<>();
        for (String i : TransactionCodes.interfaces()) {
            if (hit(i, kws)) hits.add(i);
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
    private static int searchMethods(StringBuilder sb, String[] kws) {
        List<String> hits = new ArrayList<>();
        for (String iface : TransactionCodes.interfaces()) {
            Map<String, Integer> tbl = TransactionCodes.table(iface);
            for (Map.Entry<String, Integer> e : tbl.entrySet()) {
                // 方法名和接口名一起参与匹配：find IService reboot 这种也能中
                if (hit(e.getKey() + "\n" + iface, kws)) {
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
    private static int searchHidden(StringBuilder sb, String[] kws) {
        List<String> hits = new ArrayList<>();
        for (String h : HiddenApiIndex.search(kws[0], null)) {
            if (hit(h, kws)) hits.add(h);
        }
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

    private static int searchConsts(StringBuilder sb, String[] kws) {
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
                // 类名也参与匹配（find SECURE const 能按表分组找）
                if (!hit(name.toUpperCase(Locale.ROOT) + "\n" + cc[0].toUpperCase(Locale.ROOT), kws)) continue;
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

    private static int searchProps(StringBuilder sb, String[] kws) {
        List<String> hits = new ArrayList<>();
        for (String k : PropFiles.parseAll().keySet()) {
            if (hit(k, kws)) hits.add(k);
        }
        for (String k : CmdPropWatch.watchedKeys()) {
            if (hit(k, kws) && !hits.contains(k)) hits.add(k);
        }
        // 用户可能直接给了一个完整属性名，试着读一下（只对单关键字有意义）
        if (kws.length == 1 && !hits.contains(kws[0])) {
            String v = com.seltran.shell.kit.SysProps.get(kws[0]);
            if (v != null && !v.isEmpty()) hits.add(kws[0]);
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

    private static int searchPkgs(StringBuilder sb, Context ctx, String[] kws) {
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> ps = pm.getInstalledPackages(0);
        List<String> hits = new ArrayList<>();
        for (PackageInfo pi : ps) {
            if (hit(pi.packageName, kws)) hits.add(pi.packageName);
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
