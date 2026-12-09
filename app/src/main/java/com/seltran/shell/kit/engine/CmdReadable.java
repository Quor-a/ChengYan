package com.seltran.shell.kit.engine;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

/**
 * readable —— 查 Settings 键的可读性（Android 12+ 的一道隐藏门槛）。
 *
 * ── 官方源码里的机制 ──
 *
 * `SettingsProvider.checkReadableAnnotation()` 抛的异常原文：
 *
 *   "Settings key: <X> is not readable. From S+, settings keys annotated
 *    with @hide are restricted to system_server and system apps only,
 *    unless they are annotated with @Readable."
 *
 * 从 Android 12（S / SDK 31）起，Settings 键分两类：
 *
 *   allKeys      该表全部 String 常量
 *   readableKeys 其中带 @Readable 注解的
 *
 * 键在 allKeys 里但不在 readableKeys 里 → **SecurityException**。
 *
 * ── 这解释了一件很常见的事 ──
 *
 * 很多 `settings get xxx` 返回 null 或报错，原因不是权限、
 * 不是键不存在，而是**这个键没标 @Readable**。
 * 本命令让你在动手之前就知道答案。
 *
 * ── 例外（源码明确 return，不检查） ──
 *
 *   · uid < 10000（系统进程 / shell）
 *   · isSystemApp() 或 isSignedWithPlatformKey()
 *   · FLAG_TEST_ONLY 应用
 *
 * ── 还有一层：maxTargetSdk（反直觉） ──
 *
 * `@Readable(maxTargetSdk = X)` 的键**只对 targetSdk ≤ X 的 App 可读**：
 *
 *   if (targetSdkVersion > maxTargetSdk) throw new SecurityException(...);
 *
 * 这是给老 App 留的口子 —— **新 App 反而读不到**。
 * 比如 bluetooth_address：targetSdk ≤ 31 能读，32 及以上读不到。
 */
public final class CmdReadable implements Shell.Command {

    public String name() { return "readable"; }
    public String desc() { return "★ 查 Settings 键的可读性（Android 12+ 的 @Readable 门槛）"; }
    public String usage() {
        return "readable                      各表可读/不可读统计\\n"
             + "readable <键名>                 查某个键能不能读\\n"
             + "readable <表名>                 列出该表可读的键\\n"
             + "readable limited               只列带 maxTargetSdk 限制的\\n"
             + "readable find <关键字>           搜索\\n"
             + "\\n"
             + "── 官方机制 ──\\n"
             + "SettingsProvider 抛的异常原文:\\n"
             + "  「Settings key: <X> is not readable. From S+, settings keys\\n"
             + "   annotated with @hide are restricted to system_server and\\n"
             + "   system apps only, unless they are annotated with @Readable.」\\n"
             + "\\n"
             + "从 Android 12（S / SDK 31）起: 键在 allKeys 里但不在\\n"
             + "readableKeys 里 → SecurityException。\\n"
             + "\\n"
             + "── 这解释了一件很常见的事 ──\\n"
             + "很多 settings get xxx 返回 null 或报错，原因不是权限、\\n"
             + "不是键不存在，而是这个键没标 @Readable。\\n"
             + "\\n"
             + "── 例外（源码明确 return） ──\\n"
             + "  · uid < 10000（系统进程 / shell）\\n"
             + "  · isSystemApp() 或 isSignedWithPlatformKey()\\n"
             + "  · FLAG_TEST_ONLY 应用\\n"
             + "\\n"
             + "── 反直觉的一层: maxTargetSdk ──\\n"
             + "@Readable(maxTargetSdk = X) 只对 targetSdk ≤ X 的 App 可读。\\n"
             + "给老 App 留的口子 —— 新 App 反而读不到。\\n"
             + "例: bluetooth_address 要求 targetSdk ≤ 31。\\n"
             + "\\n"
             + "例:\\n"
             + "  readable adb_enabled\\n"
             + "  readable bluetooth_address\\n"
             + "  readable limited";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        if (argv.length == 0) return stats(sh);

        String a = argv[0];

        if (a.equals("limited")) return limited(sh);
        if (a.equals("find")) {
            String kw = Shell.need(argv, 1, usage());
            return find(kw);
        }
        if (a.equals("global") || a.equals("secure") || a.equals("system")
                || a.equals("config") || a.equals("wearable")) {
            return ofTable(a);
        }

        // 单个键：三张表都查
        return lookup(sh, a);
    }

    // ==================================================================

    private static String stats(Shell sh) {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings 键可读性统计 ──\\n\\n");
        sb.append(String.format("  %-10s %-8s %-8s %-8s%n",
                "表", "可读", "全部", "不可读"));
        int totalRead = 0, totalAll = 0;
        for (String t : new String[]{"Global", "Secure", "System", "Config", "Wearable"}) {
            int n = ReadableKeys.ofTable(t).size();
            int all = ReadableKeys.totalOf(t);
            if (all == 0) continue;
            totalRead += n;
            totalAll += all;
            sb.append(String.format("  %-10s %-8d %-8d %-8d%n",
                    t, n, all, all - n));
        }
        sb.append(String.format("  %-10s %-8d %-8d %-8d%n",
                "合计", totalRead, totalAll, totalAll - totalRead));
        sb.append("\\n  不可读 = 该表有这个 String 常量，但没标 @Readable。\\n");
        sb.append("  Android 12+ 上普通 App 读它们会抛 SecurityException。\\n\\n");
        sb.append(Shell.kv("本 App targetSdk", targetSdk(sh)));
        sb.append(Shell.kv("本 App UID", android.os.Process.myUid()));
        sb.append("\\n  查某一个: readable <键名>");
        return sb.toString();
    }

    private static String lookup(Shell sh, String key) {
        int ts = targetSdk(sh);
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(key).append(" ──\\n\\n");
        int found = 0;
        for (String t : new String[]{"global", "secure", "system"}) {
            String cls = t.substring(0, 1).toUpperCase() + t.substring(1);
            int mx = ReadableKeys.maxSdkOf(cls, key);
            if (mx < 0) continue;
            found++;
            sb.append(Shell.kv("所属表", cls));
            sb.append(Shell.kv("是否 @Readable", "是"));
            if (mx == 0) {
                sb.append(Shell.kv("targetSdk 限制", "无"));
                sb.append("\\n  本 App（targetSdk " + ts + "）可以读。");
            } else {
                sb.append(Shell.kv("targetSdk 限制", "≤ " + mx));
                if (ts > mx) {
                    sb.append("\\n  ✘ 本 App targetSdk = " + ts + " > " + mx
                            + "，读不到。\\n"
                            + "  这是给老 App 留的口子 —— 新 App 反而读不到。");
                } else {
                    sb.append("\\n  ✔ 本 App targetSdk = " + ts + " ≤ " + mx + "，可以读。");
                }
            }
        }
        if (found == 0) {
            sb.append("  在三张表里都没找到带 @Readable 的该键。\\n\\n")
              .append("  两种可能:\\n")
              .append("    1. 它没标 @Readable → 普通 App 读会抛 SecurityException\\n")
              .append("    2. 根本没这个键（用 keys 查一下）\\n\\n")
              .append("  用 readable find " + key + " 搜索，\\n")
              .append("  或用 keys global " + key + " 确认键是否存在。");
        }
        return sb.toString();
    }

    private static String ofTable(String table) {
        String cls = table.substring(0, 1).toUpperCase() + table.substring(1);
        java.util.List<ReadableKeys.R> rs = ReadableKeys.ofTable(cls);
        if (rs.isEmpty()) {
            return cls + " 表没有 @Readable 的键（全部不可读）。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(cls).append(" 可读的键 ")
          .append(rs.size()).append(" / ").append(ReadableKeys.totalOf(cls))
          .append(" ──\\n\\n");
        for (ReadableKeys.R r : rs) {
            if (r.maxTargetSdk > 0) {
                sb.append(String.format("  %-52s (targetSdk ≤ %d)%n",
                        r.key, r.maxTargetSdk));
            } else {
                sb.append("  ").append(r.key).append("\\n");
            }
        }
        return sb.toString();
    }

    private static String limited(Shell sh) {
        int ts = targetSdk(sh);
        StringBuilder sb = new StringBuilder();
        sb.append("── 带 maxTargetSdk 限制的键 ──\\n\\n");
        sb.append("这些键**只对老 App 开放**，新 App 反而读不到。\\n\\n");
        int n = 0, blocked = 0;
        for (ReadableKeys.R r : ReadableKeys.all()) {
            if (r.maxTargetSdk <= 0) continue;
            n++;
            boolean ok = ts <= r.maxTargetSdk;
            if (!ok) blocked++;
            sb.append(String.format("  %-8s %-46s ≤ SDK %-3d %s%n",
                    r.table, r.key, r.maxTargetSdk, ok ? "✔ 可读" : "✘ 读不到"));
        }
        sb.append("\\n  共 ").append(n).append(" 个，本 App（targetSdk ")
          .append(ts).append("）读不到 ").append(blocked).append(" 个。\\n\\n");
        sb.append("  反直觉点: 把 targetSdk 调低反而能读到更多 ——\\n");
        sb.append("  但这是给老 App 的兼容口子，不建议为读数据去降 targetSdk。");
        return sb.toString();
    }

    private static String find(String kw) {
        String lower = kw.toLowerCase();
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (ReadableKeys.R r : ReadableKeys.all()) {
            if (r.key.toLowerCase().contains(lower)) {
                if (r.maxTargetSdk > 0) {
                    sb.append(String.format("  %-8s %-46s ≤ SDK %d%n",
                            r.table, r.key, r.maxTargetSdk));
                } else {
                    sb.append(String.format("  %-8s %s%n", r.table, r.key));
                }
                n++;
            }
        }
        if (n == 0) {
            return "无匹配: " + kw + "\\n"
                 + "  注意: 这里只有带 @Readable 的键（" + ReadableKeys.count()
                 + " 个）。\\n"
                 + "  没标 @Readable 的键不会出现 —— 那些本来就不可读。";
        }
        return "匹配 " + n + " 个（均为 @Readable）:\\n\\n" + sb;
    }

    private static int targetSdk(Shell sh) {
        try {
            PackageManager pm = sh.context().getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(
                    sh.context().getPackageName(), 0);
            return ai.targetSdkVersion;
        } catch (Throwable t) {
            return -1;
        }
    }
}
