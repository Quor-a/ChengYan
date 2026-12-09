package com.seltran.shell.kit.engine;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * log —— 在 App 内读取系统日志缓冲区。
 *
 * Android 16 起 READ_LOGS 对普通 App 彻底收紧，logcat 基本读不到别人的日志了。
 * 这条命令的价值在于：它不假装能绕过，而是**明确告诉你当前能读到什么、
 * 为什么读不到**，并给出替代方案。
 *
 * 同时提供一个本 App 自己的日志缓冲区，方便观察自己发起了哪些调用。
 */
public final class CmdLog implements Shell.Command {

    /** 本 App 自己的环形日志，Shell 各命令可往里写 */
    private static final int MAX = 500;
    private static final List<String> RING = new ArrayList<>();

    /** 供其它命令记录一条 */
    public static synchronized void add(String tag, String msg) {
        long t = android.os.SystemClock.elapsedRealtime();
        RING.add(String.format("[%7.2fs] %-16s %s", t / 1000.0, tag, msg));
        while (RING.size() > MAX) RING.remove(0);
    }

    public String name() { return "log"; }
    public String desc() { return "日志：系统缓冲区可读性检测 + 本 App 调用流水"; }
    public String usage() {
        return "log try                 实测能否读取系统 logcat 缓冲区\n"
             + "log self [行数]         查看本 App 自己的调用流水\n"
             + "log self clear          清空\n"
             + "\n"
             + "── 关于读系统日志 ──\n"
             + "READ_LOGS 的收紧历程:\n"
             + "  · Android 4.1 起: 普通 App 只能读自己的日志\n"
             + "  · Android 16 起: 进一步收紧，第三方 App 基本读不到系统缓冲区\n"
             + "\n"
             + "实测方式: 起一个 logcat 进程读 1 秒，看返回多少行。\n"
             + "读到 0 行或报错 = 当前环境不可读，这是预期结果，不是 bug。\n"
             + "\n"
             + "替代方案（都不需要 root）:\n"
             + "  · dumpsys dropbox                 能拿到系统记录的异常与事件\n"
             + "  · cmd stats / cmd batterystats    统计类信息\n"
             + "  · watch 反复观察某个值的变化\n"
             + "  · log self                        看自己发起过什么调用";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        if (sub.equals("self")) {
            if (argv.length > 1 && argv[1].equals("clear")) {
                synchronized (CmdLog.class) { RING.clear(); }
                return "✔ 已清空本 App 日志";
            }
            int n = argv.length > 1 ? Shell.needInt(argv, 1, usage()) : 50;
            synchronized (CmdLog.class) {
                if (RING.isEmpty()) {
                    return "（还没有记录）\n"
                         + "  shell 各命令的调用会记在这里。";
                }
                int start = Math.max(0, RING.size() - n);
                StringBuilder sb = new StringBuilder(
                        "本 App 调用流水（" + RING.size() + " 条，显示后 "
                        + (RING.size() - start) + " 条）:\n");
                for (int i = start; i < RING.size(); i++) sb.append(RING.get(i)).append("\n");
                return sb.toString();
            }
        }

        if (sub.equals("try")) {
            return tryLogcat(sh);
        }
        throw new Shell.CmdException("未知子命令: " + sub);
    }

    /**
     * 实测系统 logcat 可读性。
     * 用 ProcessBuilder 起 logcat（这是唯一能调到的入口），
     * 读 1.5 秒后杀掉，看拿到多少行。
     */
    private static String tryLogcat(Shell sh) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 系统日志缓冲区可读性实测 ──\n");

        // 先看有没有声明 READ_LOGS
        boolean declared;
        try {
            PackageInfo pi = sh.context().getPackageManager().getPackageInfo(
                    sh.context().getPackageName(), PackageManager.GET_PERMISSIONS);
            declared = false;
            if (pi.requestedPermissions != null) {
                for (String p : pi.requestedPermissions) {
                    if (p.equals(android.Manifest.permission.READ_LOGS)) declared = true;
                }
            }
        } catch (Throwable t) {
            declared = false;
        }
        sb.append(Shell.kv("已声明 READ_LOGS", declared));
        sb.append(Shell.kv("Android 版本", android.os.Build.VERSION.SDK_INT));

        int granted = sh.context().checkSelfPermission(
                android.Manifest.permission.READ_LOGS);
        sb.append(Shell.kv("READ_LOGS 授予状态",
                granted == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予"));
        if (android.os.Build.VERSION.SDK_INT >= 36) {
            sb.append("  → Android 16+，该权限对第三方 App 已实质失效\n");
        }

        // 真的去读一次
        sb.append("\n实测中（约 1.5 秒）…\n");
        java.util.List<String> lines = new ArrayList<>();
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("logcat", "-d", "-t", "50");
            pb.redirectErrorStream(true);
            proc = pb.start();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(proc.getInputStream()));
            String l;
            long deadline = System.currentTimeMillis() + 1500;
            while ((l = r.readLine()) != null) {
                lines.add(l);
                if (lines.size() >= 50 || System.currentTimeMillis() > deadline) break;
            }
            r.close();
        } catch (Throwable t) {
            sb.append("✘ 起 logcat 进程失败: ").append(t.getMessage()).append("\n");
            sb.append(hint());
            return sb.toString();
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) { }
            }
        }

        sb.append(Shell.kv("读到行数", lines.size()));
        if (lines.isEmpty()) {
            sb.append("\n✘ 系统缓冲区不可读（这是 Android 收紧后的预期结果）\n");
        } else {
            sb.append("\n读到内容（前 5 行）:\n");
            for (int i = 0; i < Math.min(5, lines.size()); i++) {
                sb.append("  ").append(lines.get(i)).append("\n");
            }
        }
        sb.append(hint());
        return sb.toString();
    }

    private static String hint() {
        return "\n替代方案（都不需要 root）:\n"
             + "  dumpsys dropbox          系统记录的异常与事件\n"
             + "  cmd batterystats         电池与唤醒统计\n"
             + "  watch <秒> <次> <命令>    反复观察某个值\n"
             + "  log self                 本 App 自己的调用流水\n";
    }
}
