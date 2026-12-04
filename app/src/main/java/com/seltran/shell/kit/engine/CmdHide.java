package com.seltran.shell.kit.engine;

import java.util.List;

/**
 * hide —— 查隐藏 API 索引。
 *
 * ── 和 hidden 命令的区别 ──
 *
 *   hidden   看"隐藏限制解除了没有"（运行时状态）
 *   hide     查"有哪些隐藏 API 可以调"（源码清单）
 *
 * ── 数据来源 ──
 *
 * 从官方 framework 源码全量扫描 @hide / @UnsupportedAppUsage 标记得到。
 * 这些正是 SDK android.jar 里被删掉、普通 App 编译期看不见的那部分。
 *
 * 目前覆盖 25 个类 4546 个隐藏成员（方法 1413、字段 3052、嵌套类 81）。
 */
public final class CmdHide implements Shell.Command {

    public String name() { return "hide"; }
    public String desc() { return "★ 查隐藏 API 索引（@hide 全量扫描，2678 个成员）"; }
    public String usage() {
        return "hide classes                    列出收录的类（含各类的隐藏成员数）\n"
             + "hide <类名> [关键字]              列出该类的隐藏成员\n"
             + "hide static <类名>               只列静态的（可直接调，不用先造对象）\n"
             + "hide find <关键字> [m|f|c]        全库搜索（m=方法 f=字段 c=类）\n"
             + "hide stat                        统计\n"
             + "\n"
             + "── 和 hidden 的区别 ──\n"
             + "  hidden   看隐藏限制解除了没有（运行时状态）\n"
             + "  hide     查有哪些隐藏 API 可以调（源码清单）\n"
             + "\n"
             + "── 找到了怎么用 ──\n"
             + "  字段/无参方法:  reflect get <类名> <成员名>\n"
             + "  带参方法:      reflect call <类名> <方法> i:1 s:abc\n"
             + "  走接口对象:    iface bind <服务> ; iface methods <服务> <关键字>\n"
             + "\n"
             + "例:\n"
             + "  hide PowerManager brightness\n"
             + "  hide find wake\n"
             + "  hide find brightness f        # 只找字段\n"
             + "\n"
             + "注意: 这里只是清单。能否调成功取决于两件事 ——\n"
             + "      1. hidden 限制是否已解除（hidden status）\n"
             + "      2. 服务端是否按 UID 放行（signature / privileged 档）\n"
             + "\n"
             + "数据来源: AOSP android16-release 官方源码，\n"
             + "          由 tools/gen_hidden_api.py 全量扫描生成。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String first = Shell.need(argv, 0, usage());

        if (first.equals("stat")) {
            StringBuilder sb = new StringBuilder("── 隐藏 API 索引 ──\n");
            sb.append(Shell.kv("收录类数", HiddenApiIndex.classCount()));
            sb.append(Shell.kv("隐藏成员总数", HiddenApiIndex.total()));
            int m = 0, f = 0, c = 0;
            for (String cls : HiddenApiIndex.classes()) {
                List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(cls);
                if (es == null) continue;
                for (HiddenApiIndex.Entry e : es) {
                    switch (e.kind) {
                        case METHOD: m++; break;
                        case FIELD: f++; break;
                        case CLASS: c++; break;
                    }
                }
            }
            sb.append(Shell.kv("方法", m));
            sb.append(Shell.kv("字段", f));
            sb.append(Shell.kv("嵌套类", c));
            return sb.toString();
        }

        if (first.equals("classes")) {
            List<String> cls = HiddenApiIndex.classes();
            StringBuilder sb = new StringBuilder(
                    "收录 " + cls.size() + " 个类:\n\n");
            for (String c : cls) {
                List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(c);
                sb.append(String.format("  %-26s %4d 个隐藏成员%n",
                        c, es == null ? 0 : es.size()));
            }
            sb.append("\n  查某类: hide <类名>\n  全库搜: hide find <关键字>");
            return sb.toString();
        }

        if (first.equals("find")) {
            String kw = Shell.need(argv, 1, usage());
            HiddenApiIndex.Kind filter = null;
            if (argv.length > 2) {
                String t = argv[2].toLowerCase();
                if (t.startsWith("m")) filter = HiddenApiIndex.Kind.METHOD;
                else if (t.startsWith("f")) filter = HiddenApiIndex.Kind.FIELD;
                else if (t.startsWith("c")) filter = HiddenApiIndex.Kind.CLASS;
                else throw new Shell.CmdException("过滤只支持 m / f / c");
            }
            List<String> hits = HiddenApiIndex.search(kw, filter);
            if (hits.isEmpty()) {
                return "无匹配: " + kw + "\n  试试更短的关键字，或去掉类型过滤。";
            }
            StringBuilder sb = new StringBuilder("匹配 " + hits.size() + " 个:\n\n");
            int n = 0;
            for (String h : hits) {
                if (n++ >= 40) {
                    sb.append("  … 其余 ").append(hits.size() - n + 1).append(" 个\n");
                    break;
                }
                sb.append("  ").append(h).append("\n");
            }
            return sb.toString();
        }

        // hide static <类名>
        if (first.equals("static")) {
            String cls2 = Shell.need(argv, 1, usage());
            return listStatic(cls2);
        }

        // hide <类名> [关键字]
        String cls = first;
        List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(cls);
        if (es == null) {
            // 容错：用户可能只写了简单类名 —— 或反过来写了全限定名
            for (String c : HiddenApiIndex.classes()) {
                if (c.equalsIgnoreCase(cls)) {
                    cls = c;
                    es = HiddenApiIndex.of(c);
                    break;
                }
            }
        }
        if (es == null) {
            String simple = shortName(cls);
            if (!simple.equals(cls)) {
                for (String c : HiddenApiIndex.classes()) {
                    if (c.equalsIgnoreCase(simple)) {
                        cls = c;
                        es = HiddenApiIndex.of(c);
                        break;
                    }
                }
            }
        }
        if (es == null) {
            // 报错要把「收录的是短名」讲明白，否则每次都得先跑 hide classes 才知道口径
            StringBuilder sb = new StringBuilder("✘ 未收录类: " + first + "\n\n");
            sb.append("  ⚠ 这里收录的是**短类名**（如 ActivityManager），不是全限定名。\n")
              .append("    全限定名也能识别，但如果它不在索引里，两种写法结果一样。\n\n");
            String simple = shortName(first).toLowerCase();
            StringBuilder near = new StringBuilder();
            for (String c : HiddenApiIndex.classes()) {
                if (c.toLowerCase().contains(simple) || simple.contains(c.toLowerCase())) {
                    near.append(" ").append(c);
                }
            }
            if (near.length() > 0) sb.append("名字相近的:").append(near).append("\n\n");
            sb.append("全部收录:\n  ").append(String.join(" ", HiddenApiIndex.classes()));
            return sb.toString();
        }

        String kw = argv.length > 1 ? argv[1].toLowerCase() : null;
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        boolean hasNested = false;
        for (HiddenApiIndex.Entry e : es) {
            if (kw != null && !e.name.toLowerCase().contains(kw)
                    && !e.detail.toLowerCase().contains(kw)) continue;
            if (shown >= 50) {
                sb.append("  … 其余省略，加关键字过滤\n");
                break;
            }
            sb.append("  ").append(e.toString()).append("\n");
            hasNested |= (e.owner != null && e.owner.contains("$"));
            shown++;
        }
        String title = "── " + cls + " 的隐藏成员";
        if (kw != null) title += "（含 \"" + kw + "\"）";
        title += " " + shown + " 个 ──\n\n";
        sb.insert(0, title);
        if (shown == 0) {
            sb.append("（无匹配，去掉关键字看全部）");
        } else {
            sb.append("\n  用 reflect get/call 调用，或 iface 走接口对象。");
            if (hasNested) {
                sb.append("\n\n  ⚠ 有些成员属于嵌套类（标了 ← 的那个）。\n")
                  .append("    反射时要把宿主类名里的 $ 换成 . 的位置写法：\n")
                  .append("      android.app.ActivityManager$TaskDescription\n")
                  .append("    而不是顶层类名。");
            }
        }
        return sb.toString();
    }

    /**
     * `hide static <类名>` —— 只列静态成员。
     *
     * 为什么要单独一条：静态成员可以 `reflect call` 直接调，不需要实例；
     * 非静态的必须先有对象（`reflect get` / `new`）。探一个陌生类时，
     * 先看静态那批往往就能拿到想要的值（如 ProcessStateEnum、各种 MODE 常量）。
     */
    private static String listStatic(String clsName) {
        List<HiddenApiIndex.Entry> es = HiddenApiIndex.of(clsName);
        if (es == null) {
            // 容错：简单类名 / 全限定名 / 大小写差异都收
            for (String c : HiddenApiIndex.classes()) {
                if (c.equalsIgnoreCase(clsName)) {
                    clsName = c;
                    es = HiddenApiIndex.of(c);
                    break;
                }
            }
        }
        if (es == null) {
            String simple = shortName(clsName);
            if (!simple.equals(clsName)) {
                for (String c : HiddenApiIndex.classes()) {
                    if (c.equalsIgnoreCase(simple)) {
                        clsName = c;
                        es = HiddenApiIndex.of(c);
                        break;
                    }
                }
            }
        }
        if (es == null) {
            return "✘ 未收录类: " + clsName + "\n  收录的是短类名（如 ActivityManager）\n"
                    + "  全部收录:\n  " + String.join(" ", HiddenApiIndex.classes());
        }
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (HiddenApiIndex.Entry e : es) {
            if (!e.isStatic) continue;
            n++;
            sb.append("  ").append(e.toString()).append("\n");
        }
        String title = "── " + clsName + " 的静态隐藏成员 " + n + " 个 ──\n\n";
        if (n == 0) {
            return title + "（这个类没有收录到静态成员；去掉 static 看全部）";
        }
        return title + sb + "\n  这些可以直接 reflect call / get，不需要先造对象。";
    }

    /** `android.app.ActivityManager` → `ActivityManager` */
    private static String shortName(String cls) {
        if (cls == null) return "";
        String s = cls;
        int dot = s.lastIndexOf('.');
        if (dot >= 0 && dot < s.length() - 1) s = s.substring(dot + 1);
        return s;
    }
}
