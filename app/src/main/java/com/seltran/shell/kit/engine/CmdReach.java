package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * reach —— 实测：索引里的类在当前进程到底能不能加载。
 *
 * ── 为什么需要 ──
 *
 * 索引有 5831 个隐藏成员，但"索引里有"和"能调到"是两回事。
 * 所有反射命令（hide / values / fn / usable / reflect）的第一步都是
 * Class.forName()，而这一步在普通 App 进程里并不总能成功：
 *
 *   · com.android.internal.* 很多类在 app classpath 之外
 *   · 部分类只在系统进程里有
 *   · 厂商裁剪 ROM 可能删掉了某些类
 *
 * 结果就是：命令跑出来一片空白，你不知道是"没这个 API"
 * 还是"这个类加载不到"。这条命令把这件事说清楚。
 *
 * ── 单机 ──
 *
 * 只做本地 Class.forName，不联网、不跨进程，是纯本机探测。
 */
public final class CmdReach implements Shell.Command {

    public String name() { return "reach"; }
    public String desc() { return "★ 实测索引里的类在当前进程能否加载（反射命令的前提）"; }
    public String usage() {
        return "reach              列出全部索引类的加载情况\n"
             + "reach ok           只列能加载的\n"
             + "reach no           只列加载不到的\n"
             + "reach <类名>       单独查一个（短名/全限定名都收）\n"
             + "\n"
             + "── 解决什么 ──\n"
             + "索引有 5831 个隐藏成员，但\"索引里有\"和\"能调到\"是两回事。\n"
             + "所有反射命令第一步都是 Class.forName()：\n"
             + "\n"
             + "  · com.android.internal.* 很多类在 app classpath 之外\n"
             + "  · 部分类只在系统进程里有\n"
             + "  · 厂商裁剪 ROM 可能删掉了某些类\n"
             + "\n"
             + "结果是命令跑出来一片空白，却分不清是\"没这个 API\"\n"
             + "还是\"类加载不到\"。这条命令把这件事说清楚。\n"
             + "\n"
             + "例:\n"
             + "  reach ok\n"
             + "  reach ActivityManager";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = argv.length > 0 ? argv[0] : "all";

        if (!sub.equals("all") && !sub.equals("ok") && !sub.equals("no")) {
            return one(sub);
        }

        List<Row> rows = new ArrayList<>();
        for (String file : HiddenApiIndex.classes()) {
            List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(file);
            if (es == null) continue;
            int statics = 0;
            for (HiddenApiIndex.Entry e : es) {
                if (e.isStatic) statics++;
            }
            Class<?> c = load(file);
            rows.add(new Row(file, es.size(), statics, c != null,
                    c != null ? c.getName() : null));
        }
        rows.sort(Comparator.comparing((Row r) -> r.loaded ? 0 : 1)
                .thenComparing(r -> r.cls));

        int okN = 0, noN = 0, okMem = 0, noMem = 0;
        for (Row r : rows) {
            if (r.loaded) { okN++; okMem += r.statics; }
            else { noN++; noMem += r.statics; }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 索引类加载情况 ──\n\n");
        sb.append(Shell.kv("索引类数", rows.size()));
        sb.append(Shell.kv("能加载", okN + " 个（静态成员 " + okMem + "）"));
        sb.append(Shell.kv("加载不到", noN + " 个（静态成员 " + noMem + "）"));
        sb.append("\n");

        for (Row r : rows) {
            if (sub.equals("ok") && !r.loaded) continue;
            if (sub.equals("no") && r.loaded) continue;
            sb.append(String.format("  %-5s %-24s %4d 成员 %4d 静态  %s%n",
                    r.loaded ? "✔" : "✘",
                    r.cls, r.total, r.statics,
                    r.loaded ? r.fqcn : "（当前进程加载不到）"));
        }

        sb.append("\n  能加载的类，values / fn / hide static 都能出结果；\n");
        sb.append("  加载不到的，那些命令不会有输出，但不是命令坏了。\n");
        sb.append("\n  单独查: reach <类名>");
        return sb.toString();
    }

    private static String one(String cls) {
        String wanted = cls;
        List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(cls);
        if (es == null) {
            for (String c : HiddenApiIndex.classes()) {
                if (c.equalsIgnoreCase(cls)) { es = HiddenApiIndex.of(c); cls = c; break; }
            }
        }
        // 口径统一：索引里存的是**短类名**（ActivityManager），
        // 但 help 的例子里又让人写全限定名（android.app.ActivityManager），
        // 第一次用必踩「索引里没有这个类」。这里两种写法都收。
        if (es == null) {
            String simple = shortName(cls);
            if (!simple.equals(cls)) {
                for (String c : HiddenApiIndex.classes()) {
                    if (c.equalsIgnoreCase(simple)) {
                        es = HiddenApiIndex.of(c);
                        cls = c;
                        break;
                    }
                }
            }
        }
        if (es == null) {
            StringBuilder sb = new StringBuilder();
            sb.append("✘ 索引里没有这个类: ").append(wanted).append("\n\n");
            sb.append("  ⚠ 索引收录的是**短类名**（ActivityManager），不是全限定名。\n")
              .append("    写 android.app.ActivityManager 也能识别，但如果它在索引外，两种写法都一样报错。\n");
            String simple = shortName(wanted).toLowerCase();
            java.util.List<String> near = new ArrayList<>();
            for (String c : HiddenApiIndex.classes()) {
                if (c.toLowerCase().contains(simple) || simple.contains(c.toLowerCase())) near.add(c);
            }
            if (!near.isEmpty()) {
                sb.append("\n  名字相近的收录类: ").append(String.join(" ", near)).append("\n");
            }
            sb.append("\n  收录的 ").append(HiddenApiIndex.classCount()).append(" 个类: hide classes");
            return sb.toString();
        }
        Class<?> c = load(cls);
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(cls);
        if (!wanted.equalsIgnoreCase(cls)) sb.append("（由 ").append(wanted).append(" 归一）");
        sb.append(" ──\n");
        sb.append(Shell.kv("索引成员", es.size()));
        int st = 0;
        for (HiddenApiIndex.Entry e : es) if (e.isStatic) st++;
        sb.append(Shell.kv("其中静态", st));
        if (c == null) {
            sb.append("\n✘ 当前进程 Class.forName 失败。\n")
              .append("  values / fn / hide static 对它不会有输出。\n")
              .append("  想调它的成员只能走 binder call（不经过类加载）。");
        } else {
            sb.append(Shell.kv("全限定名", c.getName()));
            sb.append("\n✔ 可加载，反射命令可用。");
        }
        return sb.toString();
    }

    /** `android.app.ActivityManager` / `android.app.ActivityManager$Task` → 短名 */
    private static String shortName(String cls) {
        if (cls == null) return "";
        String s = cls;
        int dot = s.lastIndexOf('.');
        if (dot >= 0 && dot < s.length() - 1) s = s.substring(dot + 1);
        return s;
    }

    private static Class<?> load(String simple) {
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

    private static final class Row {
        final String cls;
        final int total;
        final int statics;
        final boolean loaded;
        final String fqcn;

        Row(String cls, int total, int statics, boolean loaded, String fqcn) {
            this.cls = cls;
            this.total = total;
            this.statics = statics;
            this.loaded = loaded;
            this.fqcn = fqcn;
        }
    }
}
