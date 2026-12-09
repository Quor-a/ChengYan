package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * explain —— 给一个数字，反查它在所有官方解码器里的含义。
 *
 * ── 解决什么 ──
 *
 * Android 到处是裸数字：`ps` 的 importance=100、`binder call`
 * 返回 flags=5、dumpsys 里 procState=2。看到数字时你不知道：
 *
 *   1. 它属于哪套枚举（进程状态？AppOps 码？安装状态码？）
 *   2. 它在那套枚举里叫什么
 *
 * `convert` 和 `fn` 能解，但**前提是你要先知道该用哪个转换器**。
 * 这才是真正的卡点。
 *
 * explain 不需要你猜：把 95 个解码器全跑一遍，只显示解得出结果的。
 *
 * ── 两类结果 ──
 *
 *   【是什么】NAMING：procStateToString(2) → "TOP"
 *   【属　性】TEST  ：isProcStateBackground(2) → false
 *
 * 后者也有用——它告诉你这个值具备哪些属性，不用去翻源码的 if 判断。
 *
 * ── 反查 ──
 *
 * 知道名字想知道值：`explain PROCESS_STATE_TOP`
 *
 * ── 单机 ──
 *
 * 全部本地反射调用，不涉及网络。
 */
public final class CmdExplain implements Shell.Command {

    private static final int DEFAULT_MAX = 200;

    public String name() { return "explain"; }
    public String desc() { return "★ 给一个数字，反查它在所有官方解码器里的含义"; }
    public String usage() {
        return "explain <数字>              反查这个值的含义\n"
             + "explain <名字>              反查这个名字对应的值\n"
             + "explain list                列出所有解码器\n"
             + "\n"
             + "── 解决什么 ──\n"
             + "Android 到处是裸数字: ps 的 importance=100、\n"
             + "binder call 返回 flags=5、dumpsys 里 procState=2。\n"
             + "看到数字时不知道:\n"
             + "  1. 它属于哪套枚举（进程状态？AppOps 码？安装状态码？）\n"
             + "  2. 它在那套枚举里叫什么\n"
             + "\n"
             + "convert / fn 能解，但前提是你得先知道用哪个转换器 ——\n"
             + "这才是真正的卡点。explain 不需要猜: 全跑一遍，只显示解得出的。\n"
             + "\n"
             + "── 两类结果 ──\n"
             + "  【是什么】procStateToString(2)   → \"TOP\"\n"
             + "  【属　性】isProcStateBackground(2) → false\n"
             + "\n"
             + "── 和 convert / fn 的关系 ──\n"
             + "  convert  单个转换器的完整映射表（已知用哪个）\n"
             + "  fn       单个纯函数的完整判定表（已知用哪个）\n"
             + "  explain  ★ 不知道用哪个时，全部试一遍\n"
             + "\n"
             + "例:\n"
             + "  explain 2\n"
             + "  explain 100\n"
             + "  explain PROCESS_STATE_TOP\n"
             + "  explain 100 500        # 反查范围 0..500";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String arg = Shell.need(argv, 0, usage());

        if (arg.equals("list")) return list();

        // 数字 → 反查含义；否则按名字反查值
        boolean isNum;
        long v = 0;
        try {
            v = Long.parseLong(arg);
            isNum = true;
        } catch (NumberFormatException e) {
            isNum = false;
        }

        if (isNum) return byValue(v);
        int max = argv.length > 1 ? Shell.needInt(argv, 1, usage()) : DEFAULT_MAX;
        return byName(arg, max);
    }

    // ==================================================================
    //  列出
    // ==================================================================

    private static String list() {
        List<Decoders.D> ds = Decoders.all();
        if (ds.isEmpty()) {
            return "没发现解码器。\n  先跑 hidden test 和 reach ok 确认前置状态。";
        }
        int naming = 0, test = 0;
        StringBuilder sb = new StringBuilder();
        sb.append("── 解码器 ").append(ds.size()).append(" 个 ──\n\n");
        for (Decoders.D d : ds) {
            if (d.kind == Decoders.Kind.NAMING) naming++; else test++;
            sb.append(String.format("  %-6s %-52s → %s%n",
                    d.kind == Decoders.Kind.NAMING ? "[是什么]" : "[属性]",
                    d.name(), d.retName()));
        }
        sb.append("\n  [是什么] ").append(naming).append(" 个：给值取名字\n");
        sb.append("  [属性]   ").append(test).append(" 个：判定该值是否具备某属性\n");
        return sb.toString();
    }

    // ==================================================================
    //  按值反查含义
    // ==================================================================

    private static String byValue(long v) {
        List<Decoders.D> ds = Decoders.all();
        if (ds.isEmpty()) return "没发现解码器（先跑 explain list 或 reach ok）";

        List<String> namingHits = new ArrayList<>();
        List<String> testHits = new ArrayList<>();
        int skipped = 0;

        for (Decoders.D d : ds) {
            String r = d.call(v);
            if (r == null || r.startsWith("✘")) { skipped++; continue; }

            if (d.kind == Decoders.Kind.NAMING) {
                // 解不出来的（UNKNOWN / 原样返回数字）不显示
                if (Decoders.meaningful(r)) {
                    namingHits.add(String.format("  %-52s = %s%n", d.name(), r));
                } else {
                    skipped++;
                }
            } else {
                testHits.add(String.format("  %-52s = %s%n", d.name(), r));
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 值 ").append(v).append(" 的含义 ──\n\n");

        // 常量表反查。这一路和函数解码互补：
        // 很多枚举只有常量定义、没有对应的 toString 函数，
        // 比如 IMPORTANCE_FOREGROUND = 100 —— 光靠函数解不出来。
        List<ConstTables.Hit> constHits = ConstTables.byValue(v);
        if (!constHits.isEmpty()) {
            sb.append("【常量】叫这个名字:\n");
            int shown = 0;
            for (ConstTables.Hit h : constHits) {
                // 0 / 1 / 2 / -1 这类"魔法值"几乎每套枚举都有，
                // 实测命中 33~43 个，全列出来没有意义，截断并提示。
                if (shown >= 12) {
                    sb.append(String.format("  … 其余 %d 个（该值太通用，意义有限）\n",
                            constHits.size() - shown));
                    break;
                }
                sb.append(String.format("  %-52s = %s   (%s)\n",
                        h.name, h.value, h.table));
                shown++;
            }
            if (constHits.size() >= 12) {
                sb.append("  → 小值/0/-1 在几乎所有枚举里都有，换个大点的值更有意义。\n");
            }
            sb.append("\n");
        }

        if (namingHits.isEmpty() && testHits.isEmpty() && constHits.isEmpty()) {
            sb.append("（没有解码器给出有意义的结果）\n\n")
              .append("  可能这个值是 0/1 这种通用值，或者它压根不是枚举。\n")
              .append("  想看全套映射用: fn all ").append(DEFAULT_MAX);
            return sb.toString();
        }

        if (!namingHits.isEmpty()) {
            sb.append("【是什么】它可能被解读为:\n");
            for (String s : namingHits) sb.append(s);
            sb.append("\n");
        }
        if (!testHits.isEmpty()) {
            sb.append("【属性】对它的判定:\n");
            for (String s : testHits) sb.append(s);
            sb.append("\n");
        }

        sb.append("  ── ").append(skipped).append(" 个解码器无结果（已隐藏）\n");
        sb.append("\n  同一个数字在不同枚举里含义不同，上面都列出来了。\n");
        sb.append("  【常量】来自 AOSP 源码提取，【是什么】是运行时解码 ——\n");
        sb.append("  两者一致才最可信；不一致说明厂商改过值。\n");
        sb.append("  想看某一个的完整映射: fn probe <类名> <方法> 20");
        return sb.toString();
    }

    // ==================================================================
    //  按名字反查值
    // ==================================================================

    private static String byName(String kw, int max) {
        if (max < 1 || max > 2000) {
            throw new Shell.CmdException("反查范围 1..2000");
        }
        List<Decoders.D> ds = Decoders.all();
        if (ds.isEmpty()) return "没发现解码器";
        String lower = kw.toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder();
        sb.append("── 名字含 \"").append(kw).append("\" 的值（0..")
          .append(max).append("）──\n\n");

        int hits = 0;
        for (Decoders.D d : ds) {
            if (d.kind != Decoders.Kind.NAMING) continue;
            List<String> line = new ArrayList<>();
            for (long v = 0; v <= max; v++) {
                String r = d.call(v);
                if (Decoders.meaningful(r)
                        && r.toLowerCase(Locale.ROOT).contains(lower)) {
                    line.add(v + " = " + r);
                }
            }
            if (line.isEmpty()) continue;
            hits += line.size();
            sb.append("【").append(d.name()).append("】\n");
            for (String s : line) sb.append("    ").append(s).append("\n");
            sb.append("\n");
        }

        if (hits == 0) {
            return "无匹配: " + kw + "\n"
                 + "  范围只到 " + max + "，用 explain " + kw + " <更大值> 扩大范围。";
        }
        sb.insert(0, "匹配 " + hits + " 处:\n\n");
        return sb.toString();
    }
}
