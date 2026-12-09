package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.database.Cursor;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.os.SystemClock;

import com.seltran.shell.kit.SysServices;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * bench —— 实测四条通道的调用延迟。
 *
 * 项目里常说"这条路更底层"、"那条覆盖面更大"，但"更快"这件事
 * 从来没人实际量过。这条命令把它量出来。
 *
 * 测的都是同一类动作（拿一个字符串），走不同通道：
 *   1. Binder transact  —— 手写 Parcel
 *   2. ContentProvider  —— query 一张表
 *   3. 系统 API         —— 走 SDK 封装
 *   4. cmd shellCommand —— 触发 onShellCommand
 */
public final class CmdBench implements Shell.Command {

    private static final int ROUNDS = 30;

    public String name() { return "bench"; }
    public String desc() { return "★ 实测四条通道的调用延迟，用数据说话"; }
    public String usage() {
        return "bench [轮数]       实测各通道耗时（默认 " + ROUNDS + " 轮）\n"
             + "\n"
             + "── 测什么 ──\n"
             + "同一个「拿一点数据」的动作，分别走:\n"
             + "\n"
             + "  1. transact    手写 Parcel 直接 Binder 调用\n"
             + "  2. provider    ContentResolver.query()\n"
             + "  3. sysprop     SystemProperties.get()（经 Fwk 反射代理）\n"
             + "  4. cmd         触发服务端 onShellCommand\n"
             + "\n"
             + "每通道跑 N 轮，输出 平均 / 最小 / 最大（微秒）。\n"
             + "\n"
             + "── 为什么值得测 ──\n"
             + "· 想知道 watch 的采样间隔能设到多密 —— 看单次调用耗时\n"
             + "· 想知道 survey full 为什么要几十秒 —— 看 cmd 的单次开销\n"
             + "· 纯好奇：反射代理到底比直接调用慢多少\n"
             + "\n"
             + "注意: 数值受设备性能、当前负载影响，跨设备不可比。\n"
             + "      同一台机器上前后对比才有意义。\n"
             + "\n"
             + "例: bench 50";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        int rounds = ROUNDS;
        if (argv.length > 0) {
            rounds = Shell.needInt(argv, 0, usage());
        }
        if (rounds < 1) {
            throw new Shell.CmdException("轮数至少 1");
        }
        if (rounds > 500) {
            throw new Shell.CmdException("轮数最多 500（会很慢）");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 通道延迟实测（").append(rounds).append(" 轮，单位: 微秒）──\n\n");
        sb.append(String.format(Locale.CHINA, "  %-12s %10s %10s %10s %8s%n",
                "通道", "平均", "最小", "最大", "成功率"));
        sb.append("  ").append("-".repeat(54)).append("\n");

        Result r1 = benchTransact(rounds);
        sb.append(row("transact", r1));
        sb.append("\n");

        Result r2 = benchProvider(rounds, sh);
        sb.append(row("provider", r2));
        sb.append("\n");

        Result r3 = benchSysProp(rounds);
        sb.append(row("sysprop", r3));
        sb.append("\n");

        Result r4 = benchCmd(rounds);
        sb.append(row("cmd", r4));
        sb.append("\n");

        sb.append(interpret(r1, r2, r3, r4));
        return sb.toString();
    }

    private static String row(String name, Result r) {
        if (r.ok == 0) {
            return String.format(Locale.CHINA, "  %-12s %10s %10s %10s %8s%n",
                    name, "—", "—", "—", "0%");
        }
        return String.format(Locale.CHINA, "  %-12s %10.0f %10d %10d %7d%%%n",
                name, r.avg(), r.min, r.max, r.ok * 100 / r.total);
    }

    // ==================================================================
    //  各通道
    // ==================================================================

    /** 手写 Parcel 调一个肯定存在的方法 */
    private static Result benchTransact(int rounds) {
        Result r = new Result(rounds);
        IBinder b = SysServices.getService("package");
        if (b == null) return r;
        for (int i = 0; i < rounds; i++) {
            long t0 = SystemClock.elapsedRealtimeNanos();
            try {
                android.os.Parcel data = android.os.Parcel.obtain();
                android.os.Parcel reply = android.os.Parcel.obtain();
                data.writeInterfaceToken("android.content.pm.IPackageManager");
                b.transact(1, data, reply, 0);   // 事务码 1 一定存在
                reply.recycle();
                data.recycle();
                r.add((SystemClock.elapsedRealtimeNanos() - t0) / 1000);
            } catch (Throwable t) {
                r.fail();   // 失败不计入耗时统计
            }
        }
        return r;
    }

    private static Result benchProvider(int rounds, Shell sh) {
        Result r = new Result(rounds);
        ContentResolver cr = sh.context().getContentResolver();
        Uri uri = android.provider.Settings.Global.CONTENT_URI;
        for (int i = 0; i < rounds; i++) {
            long t0 = SystemClock.elapsedRealtimeNanos();
            try (Cursor c = cr.query(uri, null, null, null, null)) {
                if (c != null) {
                    r.add((SystemClock.elapsedRealtimeNanos() - t0) / 1000);
                } else {
                    r.fail();
                }
            } catch (Throwable t) {
                r.fail();
            }
        }
        return r;
    }

    private static Result benchSysProp(int rounds) {
        Result r = new Result(rounds);
        for (int i = 0; i < rounds; i++) {
            long t0 = SystemClock.elapsedRealtimeNanos();
            String v = com.seltran.shell.kit.SysProps.get("ro.build.version.sdk", "");
            if (v != null && !v.isEmpty()) {
                r.add((SystemClock.elapsedRealtimeNanos() - t0) / 1000);
            } else {
                r.fail();
            }
        }
        return r;
    }

    private static Result benchCmd(int rounds) {
        Result r = new Result(rounds);
        IBinder b = SysServices.getService("package");
        if (b == null) return r;
        // cmd 开销大，只跑 1/5 轮，否则太慢
        int n = Math.max(1, rounds / 5);
        r.total = n;
        for (int i = 0; i < n; i++) {
            long t0 = SystemClock.elapsedRealtimeNanos();
            String out = PipeTransact.shellCommand(b, new String[]{"list", "packages"});
            if (out != null && !out.startsWith("✘")) {
                r.add((SystemClock.elapsedRealtimeNanos() - t0) / 1000);
            } else {
                r.fail();
            }
        }
        return r;
    }

    // ==================================================================
    //  解读
    // ==================================================================

    private static String interpret(Result... rs) {
        StringBuilder sb = new StringBuilder("── 怎么读 ──\n\n");

        // 找出平均耗时最低且成功的通道
        String fastest = null;
        double best = Double.MAX_VALUE;
        String[] names = {"transact", "provider", "sysprop", "cmd"};
        for (int i = 0; i < rs.length && i < names.length; i++) {
            if (rs[i].ok > 0 && rs[i].avg() < best) {
                best = rs[i].avg();
                fastest = names[i];
            }
        }
        if (fastest != null) {
            sb.append("  最快的是 ").append(fastest).append("，平均 ")
              .append(String.format(Locale.CHINA, "%.0f", best)).append(" 微秒。\n\n");
        }

        sb.append("  · watch 采样间隔：单次调用耗时 × 若干倍即可。\n")
          .append("    transact 级别可以设到 100ms 级；cmd 级别建议 ≥1s。\n\n")
          .append("  · survey full 慢的原因：cmd 单次开销大，还要乘以上百个服务。\n\n")
          .append("  · provider 走的是 Binder + 游标构建，比裸 transact 重。\n\n")
          .append("  · sysprop 经过反射代理，比直接调用慢，但绝对值仍很小。\n\n")
          .append("  数值只在同一台机器上前后对比有意义，跨设备不可比。");
        return sb.toString();
    }

    /** 统计器 */
    private static final class Result {
        int total;
        int ok;
        long min = Long.MAX_VALUE;
        long max = 0;
        long sum = 0;

        Result(int total) {
            this.total = total;
        }

        void add(long micros) {
            ok++;
            sum += micros;
            if (micros < min) min = micros;
            if (micros > max) max = micros;
        }

        void fail() {
            // 失败不计入耗时统计
        }

        double avg() {
            return ok == 0 ? 0 : (double) sum / ok;
        }

    }
}
