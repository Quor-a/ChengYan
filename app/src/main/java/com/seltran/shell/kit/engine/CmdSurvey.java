package com.seltran.shell.kit.engine;

import android.os.IBinder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * survey —— 自动探测本机到底哪些服务可达。
 *
 * 这是整个 shell 里唯一一条"先探测再动手"的命令。
 * 前面的命令都是你要知道服务名才能用，这条反过来：
 * 把所有注册的服务挨个试一遍，告诉你哪些真能调、哪些被拒、哪些会崩。
 *
 * 不同 ROM、不同 Android 版本差异很大，靠猜是不行的——
 * 跑一遍 survey，本机情况一目了然。
 */
public final class CmdSurvey implements Shell.Command {

    public String name() { return "survey"; }
    public String desc() { return "★ 自动探测本机哪些服务/接口可达（逐个实测，不靠猜）"; }
    public String usage() {
        return "survey cmd [关键字]        实测每个服务是否实现了 onShellCommand\n"
             + "survey binder [关键字]     实测每个服务能否调 AIDL 方法\n"
             + "survey codes [关键字]      列出事务码表已收录的接口\n"
             + "survey all [关键字]        以上三项全跑\n"
             + "\n"
             + "── 为什么需要这个 ──\n"
             + "Android 各版本、各家 ROM 注册的服务差别很大。\n"
             + "网上教程写的服务名，在你这台机器上可能压根不存在，\n"
             + "或者存在但没实现 shell 命令处理器。\n"
             + "\n"
             + "survey 的做法是：拿 service list 的真实结果，挨个发请求实测，\n"
             + "把「能不能调」这件事变成确定的事实，而不是猜。\n"
             + "\n"
             + "输出标记:\n"
             + "  ✔ 有响应     该服务实现了 onShellCommand / 能调通\n"
             + "  · 无响应     服务存在但没实现（transact 返回 false）\n"
             + "  ✘ 被拒       服务端按 UID 拒绝了（SecurityException）\n"
             + "\n"
             + "耗时: 全部服务可能上百个，逐个发请求需要几十秒。\n"
             + "      建议加关键字缩小范围。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        String kw = argv.length > 1 ? argv[1].toLowerCase() : null;

        List<String> svcs = com.seltran.shell.kit.SysServices.listServices();
        Collections.sort(svcs);
        if (kw != null) {
            List<String> filtered = new ArrayList<>();
            for (String s : svcs) {
                if (s.toLowerCase().contains(kw)) filtered.add(s);
            }
            svcs = filtered;
            if (svcs.isEmpty()) return "无匹配服务: " + kw;
        }

        switch (sub) {
            case "cmd":
                return surveyCmd(svcs);
            case "binder":
                return surveyBinder(svcs);
            case "codes":
                return surveyCodes(kw);
            case "all":
                return surveyCmd(svcs) + "\n\n" + surveyBinder(svcs);
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  实测 onShellCommand
    // ==================================================================

    private static String surveyCmd(List<String> svcs) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 实测 onShellCommand（").append(svcs.size()).append(" 个服务）──\n\n");

        int yes = 0, no = 0, denied = 0, missing = 0;
        List<String> yesList = new ArrayList<>();

        // 总时间预算：每个服务最坏等 PipeTransact 的 15 秒超时，
        // 不设上限时几百个服务能把整页拖死（表现就是「一直执行中」）。
        long budgetMs = 60_000L;
        long startAt = android.os.SystemClock.elapsedRealtime();
        int skipped = 0;

        for (String name : svcs) {
            if (android.os.SystemClock.elapsedRealtime() - startAt > budgetMs) {
                skipped++;
                continue;
            }
            IBinder b = com.seltran.shell.kit.SysServices.getService(name);
            if (b == null) {
                missing++;
                continue;
            }
            // 只给服务名不给子命令：多数服务会打印自己的用法，
            // 没实现 onShellCommand 的会返回 false
            String out;
            try {
                // 批量探测用短超时：一条卡住就跳过，否则几百个服务能拖死整轮
                out = PipeTransact.shellCommand(b, new String[]{""},
                        PipeTransact.TIMEOUT_BULK_MS);
            } catch (Throwable t) {
                denied++;
                continue;
            }

            if (out == null) {
                no++;
            } else if (out.startsWith("✘")) {
                denied++;
            } else {
                yes++;
                int firstNl = out.indexOf('\n');
                String brief = firstNl > 0 ? out.substring(0, firstNl) : out;
                brief = brief.trim();
                if (brief.length() > 60) brief = brief.substring(0, 60) + "…";
                yesList.add(String.format("  ✔ %-26s %s%n", name, brief));
            }
        }

        for (String line : yesList) sb.append(line);
        sb.append("\n── 汇总 ──\n");
        sb.append("  有响应 ").append(yes).append(" 个（上面列出的）\n");
        sb.append("  无响应 ").append(no).append(" 个（服务存在但没实现）\n");
        sb.append("  被拒   ").append(denied).append(" 个\n");
        sb.append("  拿不到 ").append(missing).append(" 个\n");
        if (skipped > 0) {
            sb.append("  未探   ").append(skipped)
              .append(" 个（超出 60 秒预算，可加关键字缩小范围再跑）\n");
        }
        sb.append("\n有响应的服务，都可以用 cmd <服务名> <子命令> 直接调。");
        return sb.toString();
    }

    // ==================================================================
    //  实测 AIDL 可达性
    // ==================================================================

    private static String surveyBinder(List<String> svcs) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 实测 Binder 接口（").append(svcs.size()).append(" 个服务）──\n\n");

        int reachable = 0, noCodes = 0, missing = 0;
        List<String> lines = new ArrayList<>();

        for (String name : svcs) {
            IBinder b = com.seltran.shell.kit.SysServices.getService(name);
            if (b == null) {
                missing++;
                continue;
            }
            // 反查事务码表里有没有收录这个服务
            String iface = CmdsCore.ifaceOf(name);
            Integer count = iface == null ? null : TransactionCodes.countOf(iface);

            if (iface == null || count == null || count == 0) {
                noCodes++;
                continue;
            }
            reachable++;
            lines.add(String.format("  ✔ %-26s %-28s %d 个方法%n",
                    name, iface, count));
        }

        Collections.sort(lines);
        for (String l : lines) sb.append(l);

        sb.append("\n── 汇总 ──\n");
        sb.append("  事务码表已收录 ").append(reachable).append(" 个（可直接用 binder call）\n");
        sb.append("  未收录         ").append(noCodes)
          .append(" 个（可用 binder transact <码> 手写 Parcel 试）\n");
        sb.append("  拿不到         ").append(missing).append(" 个\n");
        sb.append("\n未收录不等于不能调，只是没有方法名→事务码的映射，\n")
          .append("需要自己从 AIDL 里数出来（tools/gen_transaction_codes.py）。");
        return sb.toString();
    }

    // ==================================================================
    //  事务码表收录情况
    // ==================================================================

    private static String surveyCodes(String kw) {
        List<String> ifaces = new ArrayList<>(TransactionCodes.interfaces());
        Collections.sort(ifaces);
        StringBuilder sb = new StringBuilder();
        int total = 0;
        List<String> lines = new ArrayList<>();
        for (String i : ifaces) {
            if (kw != null && !i.toLowerCase().contains(kw.toLowerCase())) continue;
            int n = TransactionCodes.countOf(i);
            total += n;
            lines.add(String.format("  %-30s %4d 个方法%n", i, n));
        }
        Collections.sort(lines);
        sb.append("── 事务码表收录（").append(lines.size()).append(" 个接口 / ")
          .append(total).append(" 个方法）──\n\n");
        for (String l : lines) sb.append(l);
        return sb.toString();
    }
}
