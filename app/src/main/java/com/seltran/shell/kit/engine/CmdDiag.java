package com.seltran.shell.kit.engine;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.List;

/**
 * diag —— 一键生成「这台机器到底能干什么」的完整报告。
 *
 * 前面那些命令都是单点探测，这条把它们串起来：
 * 一次跑完，直接告诉你哪些通道通、哪些权限拿到了、哪些被拒。
 *
 * 这是整个 shell 里唯一一条"先给结论，再给细节"的命令。
 */
public final class CmdDiag implements Shell.Command {

    public String name() { return "diag"; }
    public String desc() { return "★ 一键诊断：这台机器到底能干什么、哪些被拒"; }
    public String usage() {
        return "diag quick     快速诊断（秒级，不逐服务探测）\n"
             + "diag full      完整诊断（含逐服务实测，耗时几十秒）\n"
             + "diag write     ★只做设置表真实写入测试（写临时键→读回→删除）\n"
             + "\n"
             + "── 报告内容 ──\n"
             + "  1. 设备与系统版本\n"
             + "  2. 隐藏 API 状态（reflect 能不能用）\n"
             + "  3. 权限全景（normal / dangerous / signature 各拿到多少）\n"
             + "  4. 四通道可达性（binder / cmd / provider / intent）\n"
             + "  5. 设置表可写性（权限位 + 可选真实写入）\n"
             + "  6. 结论：这台机器上普通 App 实际能做什么\n"
             + "\n"
             + "quick 和 full 的区别只在第 4 项：\n"
             + "  quick 只统计事务码表收录情况（本地查表，瞬间）\n"
             + "  full  会真的给每个服务发请求实测（慢，但准确）\n"
             + "\n"
             + "── 为什么还要 diag write ──\n"
             + "第 5 项默认只查「权限位是否 GRANTED」。实测发现同一台机器上\n"
             + "权限位可能是 GRANTED 但 SettingsProvider 仍然拒写 —— 两者不一致时\n"
             + "以真实写入为准。diag write 就是那条判定线。\n"
             + "\n"
             + "想保存报告:  diag quick ; save diag.txt";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String mode = argv.length > 0 ? argv[0].toLowerCase() : "quick";
        if (!mode.equals("quick") && !mode.equals("full") && !mode.equals("write")) {
            throw new Shell.CmdException("只支持 quick / full / write");
        }
        boolean full = mode.equals("full");

        StringBuilder sb = new StringBuilder();
        Context ctx = sh.context();

        if (mode.equals("write")) {
            sb.append(sh.settings().dumpWriteProbe());
            return sb.toString();
        }

        sb.append(sec("设备与系统"));
        sb.append(Shell.kv("机型", Build.MODEL + " (" + Build.MANUFACTURER + ")"));
        sb.append(Shell.kv("设备代号", Build.DEVICE));
        sb.append(Shell.kv("Android 版本", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")"));
        sb.append(Shell.kv("构建指纹", Build.FINGERPRINT));
        sb.append(Shell.kv("ABI", String.join(", ", abis())));
        sb.append(Shell.kv("本 App UID", android.os.Process.myUid()));
        sb.append(Shell.kv("是否 root 环境", isRootLikely() ? "疑似是" : "否（普通 App）"));

        sb.append(sec("隐藏 API 状态"));
        sb.append(hiddenState());

        sb.append(sec("权限全景"));
        sb.append(permSummary(ctx));

        sb.append(sec("四通道可达性"));
        sb.append(channelState(sh, full));

        sb.append(sec("设置表可写性"));
        sb.append(sh.settings().dumpPermissionState());
        // 🔴 权限位与实际执行不是一回事：这一步是真写一个临时键再读回。
        //    用户观察到的「可写性会翻」正是只看权限位造成的误判，
        //    所以 diag 必须把实测结果一起给出来，两者不一致时以实测为准。
        java.util.List<com.seltran.shell.kit.SysSettings.WriteProbe> probes =
                sh.settings().probeWrites();
        sb.append("\n").append(sh.settings().renderWriteProbe(probes));

        sb.append(sec("结论"));
        sb.append(conclusion(sh, probes));

        return sb.toString();
    }

    // ==================================================================
    //  各段
    // ==================================================================

    private static String sec(String title) {
        return "\n── " + title + " " + "─".repeat(Math.max(0, 40 - title.length())) + "\n";
    }

    private static List<String> abis() {
        List<String> out = new java.util.ArrayList<>();
        for (String a : Build.SUPPORTED_ABIS) out.add(a);
        return out;
    }

    /** 只是个粗略判断，用于提醒用户当前环境 */
    private static boolean isRootLikely() {
        for (String p : new String[]{"/system/bin/su", "/system/xbin/su",
                                     "/sbin/su", "/system/app/Superuser.apk"}) {
            if (new java.io.File(p).exists()) return true;
        }
        return false;
    }

    private static String hiddenState() {
        StringBuilder sb = new StringBuilder();
        boolean ok;
        try {
            ok = com.seltran.shell.kit.HiddenApi.bypass();
        } catch (Throwable t) {
            sb.append(Shell.kv("解除隐藏限制", "✘ 异常: " + t.getClass().getSimpleName()));
            return sb.toString();
        }
        sb.append(Shell.kv("解除隐藏限制", ok));
        if (!ok) {
            sb.append("  → reflect 命令可能调不到 @hide 方法。\n")
              .append("    改用 binder call（手写 Parcel，不依赖反射）。\n");
        } else {
            sb.append("  → reflect 可直接调 @hide 方法。\n");
        }
        sb.append(Shell.kv("运行时", android.os.Build.VERSION.SDK_INT >= 28
                ? "Android 9+，存在 hidden API 黑名单" : "旧版本，无黑名单"));
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            sb.append("  → Android 14+，release 包上 setHiddenApiExemptions 不保证生效。\n")
              .append("    debug 构建通常仍可用。\n");
        }
        return sb.toString();
    }

    private static String permSummary(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi;
        try {
            pi = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_PERMISSIONS);
        } catch (PackageManager.NameNotFoundException e) {
            return "（读不到自身包信息）\n";
        }
        String[] req = pi.requestedPermissions;
        if (req == null || req.length == 0) return "（manifest 未声明任何权限）\n";

        int granted = 0;
        java.util.List<String> deniedSig = new java.util.ArrayList<>();
        for (String p : req) {
            if (ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) {
                granted++;
            } else {
                // 粗略判定：名字里带这些关键词的多半是 signature 级
                String up = p.toUpperCase();
                if (up.contains("SECURE") || up.contains("DEVICE_POWER")
                        || up.contains("REBOOT") || up.contains("PRIVILEGED")
                        || up.contains("FORCE_STOP") || up.contains("INJECT")
                        || up.contains("MANAGE") || up.contains("STATUS_BAR")
                        || up.contains("MODIFY_PHONE")) {
                    deniedSig.add(p);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(Shell.kv("声明总数", req.length));
        sb.append(Shell.kv("已授予", granted));
        sb.append(Shell.kv("未授予", req.length - granted));
        sb.append(Shell.kv("其中疑似 signature 级", deniedSig.size()));
        if (!deniedSig.isEmpty()) {
            sb.append("\n  拿不到的（普通 App 永远拿不到）:\n");
            int n = 0;
            for (String p : deniedSig) {
                if (n++ >= 12) {
                    sb.append("    … 其余 ").append(deniedSig.size() - n + 1).append(" 个\n");
                    break;
                }
                sb.append("    ").append(p.replace("android.permission.", "")).append("\n");
            }
        }
        return sb.toString();
    }

    private static String channelState(Shell sh, boolean full) {
        StringBuilder sb = new StringBuilder();

        // 通道 1：Binder / AIDL
        List<String> svcs = com.seltran.shell.kit.SysServices.listServices();
        sb.append(Shell.kv("服务总数(servicemanager)", svcs.size()));
        int mapped = 0, methods = 0;
        for (String s : svcs) {
            String iface = CmdsCore.ifaceOf(s);
            if (iface != null) {
                mapped++;
                methods += TransactionCodes.countOf(iface);
            }
        }
        sb.append(Shell.kv("事务码表已覆盖", mapped + " 个服务 / " + methods + " 个方法"));

        // 通道 2：cmd（onShellCommand）
        if (full) {
            // 🔴 必须设总时间预算。552 个服务逐个实测，单个最坏 15 秒（PipeTransact
            //    的超时），不设上限最坏要跑两个多小时 —— 表现就是「命令一直执行中」。
            //    超预算就停止探测并如实说明探了多少，剩下的让他用 survey 分段跑。
            long budgetMs = 60_000L;
            long startAt = android.os.SystemClock.elapsedRealtime();
            int yes = 0, tried = 0, stopped = 0;
            int total = svcs.size();
            for (String s : svcs) {
                if (android.os.SystemClock.elapsedRealtime() - startAt > budgetMs) {
                    stopped = total - tried;
                    break;
                }
                android.os.IBinder b = com.seltran.shell.kit.SysServices.getService(s);
                if (b == null) continue;
                tried++;
                try {
                    // 批量探测用短超时：单个服务卡住就跳过，不能让它吃掉整轮预算
                    String out = PipeTransact.shellCommand(b, new String[]{""},
                            PipeTransact.TIMEOUT_BULK_MS);
                    if (out != null && !out.startsWith("✘")) yes++;
                } catch (Throwable ignored) { }
            }
            sb.append(Shell.kv("实测实现了 onShellCommand", yes + " 个服务（探了 " + tried + " 个）"));
            if (stopped > 0) {
                sb.append("  ⚠ 超出 60 秒预算，剩余 ").append(stopped)
                  .append(" 个未探（用 survey cmd 或 dumpsys 单条排查）\n");
            }
        } else {
            sb.append(Shell.kv("实测实现了 onShellCommand",
                    "未测（用 diag full 或 survey cmd）"));
        }

        // 通道 3：ContentProvider
        sb.append(Shell.kv("ContentProvider", "可用（provider query / call）"));

        // 通道 4：Intent
        sb.append(Shell.kv("Intent 组件", "可用（intent activity / broadcast）"));
        return sb.toString();
    }

    private static String conclusion(Shell sh,
                                     java.util.List<com.seltran.shell.kit.SysSettings.WriteProbe> probes) {
        StringBuilder sb = new StringBuilder();

        // 🔴 结论里的「能不能写」一律以**真实写入**为准，不看权限位。
        //    上一版直接用 canWriteSecure()（只读权限位），于是 pm grant 之后
        //    diag 就翻成「可写」，但没人验证过值真能落库 —— 用户当场就质疑
        //    「这只是判定变了，不算已验证」。凡是会误导后续动作的结论，
        //    都必须由可验证的行为得出。
        boolean realSys = false, realSecure = false, realGlobal = false;
        boolean permSys = sh.settings().canWriteSystem();
        boolean permSecure = sh.settings().canWriteSecure();
        if (probes != null) {
            for (com.seltran.shell.kit.SysSettings.WriteProbe p : probes) {
                if (!p.ok) continue;
                if (p.table.equals("system")) realSys = true;
                if (p.table.equals("secure")) realSecure = true;
                if (p.table.equals("global")) realGlobal = true;
            }
        }

        sb.append("这台机器上，普通第三方 App 实际能做的:\n\n");
        sb.append("  ✔ 读取：全部系统属性、三张设置表、进程/内存/电池/传感器/\n")
          .append("    显示屏/网络状态、已安装应用列表\n");
        sb.append("  ✔ 调用：所有对端 exported 且无权限保护的组件与 Provider\n");
        sb.append("  ✔ 调通：事务码表覆盖的服务方法（能否成功看服务端校验）\n");
        sb.append("  ✔ 控制：振动、音量、通知、剪切板写入、杀自己后台进程\n");
        sb.append("\n被挡住的:\n\n");

        sb.append(writeLine("写 secure 表", realSecure, permSecure, "WRITE_SECURE_SETTINGS"));
        sb.append(writeLine("写 global 表", realGlobal, permSecure, "WRITE_SECURE_SETTINGS"));
        sb.append(writeLine("写 system 表", realSys, permSys, "WRITE_SETTINGS（appop，需用户手动开）"));

        sb.append("  ✘ 重启/关机、改移动数据、强停他人应用、注入按键\n");
        sb.append("    （均为 signature 级，非 root 无解）\n");
        sb.append("\n想要上面那些，只有两条路：\n");
        sb.append("  1. 用 AOSP 公开的 test key 重新签名（仅对模拟器/自编译 ROM 有效）\n");
        sb.append("  2. 以 shell UID 运行（adb 授权一次，非 root）\n");
        sb.append("\n注：本结论的「写」一律来自**真实写入测试**（写临时键→读回→删除），\n")
          .append("    不是读权限位推出来的。权限位与实际能写不一致时以本结论为准。\n");
        return sb.toString();
    }

    /** 一行「能不能写」：以实测为准，并把权限位的分歧点出来。 */
    private static String writeLine(String what, boolean realOk, boolean permOk, String permName) {
        if (realOk) {
            return "  ✔ " + what + "（实测通过）\n";
        }
        String base = "  ✘ " + what + "（实测被拒，需要 " + permName + "）\n";
        if (permOk) {
            // 这条正是用户踩到的坑：权限位看着给到了，实际写不进去。
            base += "      ⚠ 但权限位显示已授予 —— 说而不等于能做。\n"
                  + "        该 ROM 的 SettingsProvider 比权限位更严，别按「已可写」来规划操作。\n";
        }
        return base;
    }
}
