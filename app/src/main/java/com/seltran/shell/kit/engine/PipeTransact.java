package com.seltran.shell.kit.engine;

import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.ResultReceiver;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * 封装 Binder 的两条"字节流"通道，供 cmd / dumpsys / survey 复用。
 *
 * 这两条通道的共同点：服务端把结果写进一个 pipe，我们再把 pipe 内容读回来。
 * 所以它们有个共同的坑——**缓冲区死锁**，这里统一处理掉。
 *
 * ── 为什么必须这样写 ──
 *
 * Parcel.writeFileDescriptor() 会 dup 一份 fd 写进 Parcel。
 * 于是同一个 pipe 写端存在两份：我们手上这份 + Parcel 里那份。
 *
 * 如果我们不关掉自己这份，服务端写满 pipe 缓冲（通常 64KB）时会阻塞；
 * 而此时我们还在等 transact 返回，根本没在读 → 双向卡死。
 *
 * 正确顺序：
 *   1. writeFileDescriptor(写端)
 *   2. 立刻 close 我们这份写端        ← 关键
 *   3. 后台线程 transact，另一线程读
 *   4. 服务端写完后 pipe 断开，read 自然返回 EOF
 *
 * ── 超时（真机故障记录，2026-12-05）──
 *
 * 旧实现的顺序是错的：
 *
 *     t.start();                    // transact 线程
 *     String out = drain(pipe[0]);  // ← 这里**同步阻塞读**，没有超时
 *     t.join(TIMEOUT_MS);           // ← 超时检查在阻塞读之后，永远轮不到
 *
 * 于是"15 秒超时"完全无效。只要服务端既不写回也不关 pipe（部分厂商 ROM 的
 * dump 会挂住，或根本没有实现 dump），read 就永久阻塞 —— 表现为
 * SeltranShell 页面永远停在「执行中」，且因为引擎那把锁被这条命令占着，
 * 之后**所有**命令都跟着卡死，只能杀进程重进。
 *
 * 现在：读也放到独立线程，主线程只在读线程上 join(timeout)；
 * 超时后**不等也不关读端**（见下面 ABANDON 注释），直接返回可读的错误。
 * 宁可泄漏一个线程也不破坏 fd —— 关掉另一个线程正在 read 的 fd，
 * 在 Linux 上是未定义行为，fd 号被复用后可能读到别人的数据。
 */
public final class PipeTransact {

    /**
     * IBinder.SHELL_COMMAND_TRANSACTION = ('_'<<24)|('C'<<16)|('M'<<8)|'D'
     * 源码: core/java/android/os/IBinder.java:119
     */
    public static final int SHELL_COMMAND_TRANSACTION = 0x5f434d44; // '_CMD'

    /**
     * IBinder.DUMP_TRANSACTION = ('_'<<24)|('D'<<16)|('M'<<8)|'P'
     * 源码: core/java/android/os/IBinder.java:113
     */
    public static final int DUMP_TRANSACTION = 0x5f444d50; // '_DMP'

    /**
     * 单条命令的默认等待上限。
     *
     * 🔴 不能一刀切。`dumpsys activity` / `dumpsys package` / `dumpsys meminfo`
     * 这类大服务在真机上本来就要跑十几到几十秒 —— 超时设太小会把**正常但慢**
     * 的命令误判成"卡死"，用户看到的是"怎么又超时了"，比卡住更让人恼火。
     *
     * 所以分档（见 {@link #timeoutFor}）：一般服务 30 秒 / 重型 90 秒。
     * 超时只用来兜住**永不返回**的服务，不是用来限制正常耗时。
     */
    private static final int TIMEOUT_MS = 30_000;
    private static final int TIMEOUT_HEAVY_MS = 90_000;

    /** 批量探测（diag full / survey）时单条的上限：宁可跳过，也不能把整轮拖死。 */
    public static final int TIMEOUT_BULK_MS = 8_000;

    /**
     * 重型服务：dump 内容极大或要遍历全系统状态，真机上几十秒很常见。
     * 命中这些名字就用 90 秒档。
     */
    private static final java.util.Set<String> HEAVY_SERVICES = new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "activity", "package", "window", "meminfo", "procstats",
                    "batterystats", "gfxinfo", "SurfaceFlinger", "surfaceflinger",
                    "cpuinfo", "diskstats", "usagestats", "netstats", "stats",
                    "connectivity", "media.audio_flinger", "media.camera",
                    "deviceidle", "jobscheduler", "notification", "alarm",
                    "power", "input", "location", "display", "accessibility"
            ));

    /**
     * 按服务名给一个合理的超时档位。
     *
     * 目的只有一个：让**慢但正常**的命令跑完，同时兜住**永不返回**的。
     * 只按明确的服务名判，不做宽泛的词匹配 —— 那会把轻量服务也拖到 90 秒，
     * 真卡死时要多等一分钟才知道。
     */
    public static int timeoutFor(String serviceName) {
        if (serviceName == null) return TIMEOUT_MS;
        for (String heavy : HEAVY_SERVICES) {
            if (heavy.equalsIgnoreCase(serviceName)) return TIMEOUT_HEAVY_MS;
        }
        // 这几个后缀通常意味着"要遍历大量对象"
        String lower = serviceName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith("stats") || lower.endsWith("info")
                || lower.contains("flinger") || lower.contains("sensor")) {
            return TIMEOUT_HEAVY_MS;
        }
        return TIMEOUT_MS;
    }

    /** 最多读多少字节，防止把内存吃光 */
    private static final int MAX_BYTES = 256 * 1024;

    private PipeTransact() {
    }

    // ==================================================================
    //  SHELL_COMMAND_TRANSACTION
    // ==================================================================

    /**
     * 触发服务端的 onShellCommand()。
     *
     * 写入顺序严格对照源码 core/java/android/os/Binder.java:944：
     *   3 个 FileDescriptor(in/out/err) → String[] args
     *   → ShellCallback(传空写 writeStrongBinder(null))
     *   → ResultReceiver
     *
     * 注意：该分支**不做 enforceInterface**，所以绝不能写 interface token，
     *      否则数据整体错位，服务端读出来全是乱的。
     *
     * @return 服务端写到 out 里的全部文本；null 表示调用本身失败
     */
    public static String shellCommand(IBinder binder, String[] args) {
        return shellCommand(binder, args, TIMEOUT_MS);
    }

    /** 指定超时（批量探测用 {@link #TIMEOUT_BULK_MS}，大服务用 {@link #timeoutFor}）。 */
    public static String shellCommand(IBinder binder, String[] args, int timeoutMs) {
        if (binder == null) return null;

        CmdLog.add("cmd", String.join(" ", args));

        ParcelFileDescriptor[] pipe = null;
        Parcel data = null;
        Parcel reply = null;
        boolean readEndOwnedByReader = false;
        try {
            pipe = ParcelFileDescriptor.createPipe();
            data = Parcel.obtain();
            reply = Parcel.obtain();

            data.writeFileDescriptor(null);                        // in
            data.writeFileDescriptor(pipe[1].getFileDescriptor()); // out
            data.writeFileDescriptor(null);                        // err → 复用 out
            data.writeStringArray(args);
            data.writeStrongBinder(null);                          // ShellCallback = null
            ResultReceiver rr = new ResultReceiver(new Handler(Looper.getMainLooper()));
            rr.writeToParcel(data, 0);

            // 关键：Parcel 已 dup，关掉我们这份写端
            closeOne(pipe[1]);
            pipe[1] = null;

            PipeRun r = pipeTransact(binder, SHELL_COMMAND_TRANSACTION, data, reply,
                    pipe[0], timeoutMs, "cmd " + String.join(" ", args));
            readEndOwnedByReader = r.readerAbandoned;

            if (r.timedOut) return r.message;
            if (r.error != null) return "✘ " + r.error;
            if (!r.transactOk && r.out.isEmpty()) return null;   // 该服务没实现 onShellCommand
            return r.out;
        } catch (Throwable e) {
            return "✘ " + describe(e);
        } finally {
            if (data != null) data.recycle();
            if (reply != null) reply.recycle();
            if (!readEndOwnedByReader) closeQuietly(pipe);
        }
    }

    // ==================================================================
    //  DUMP_TRANSACTION
    // ==================================================================

    /**
     * 触发服务端的 dump()。和 `adb shell dumpsys` 走同一条路径。
     *
     * 写入顺序（源码 core/java/android/os/Binder.java:929）：
     *   1 个 FileDescriptor → String[] args
     *   同样不做 enforceInterface，不能写 interface token。
     */
    public static String dump(IBinder binder, String[] args) {
        return dump(binder, args, TIMEOUT_MS);
    }

    /**
     * 指定超时的 dump。
     *
     * 调用方按服务名给档位（{@link #timeoutFor}）—— 大服务本来就要几十秒，
     * 用小超时会把正常结果判成失败。
     */
    public static String dump(IBinder binder, String[] args, int timeoutMs) {
        if (binder == null) return null;

        ParcelFileDescriptor[] pipe = null;
        Parcel data = null;
        Parcel reply = null;
        boolean readEndOwnedByReader = false;
        try {
            pipe = ParcelFileDescriptor.createPipe();
            data = Parcel.obtain();
            reply = Parcel.obtain();

            data.writeFileDescriptor(pipe[1].getFileDescriptor());
            data.writeStringArray(args);

            closeOne(pipe[1]);   // 同上，防死锁
            pipe[1] = null;

            PipeRun r = pipeTransact(binder, DUMP_TRANSACTION, data, reply,
                    pipe[0], timeoutMs, "dumpsys " + String.join(" ", args));
            readEndOwnedByReader = r.readerAbandoned;

            if (r.timedOut) return r.message;
            if (r.error != null) return "✘ " + r.error;
            return r.out;
        } catch (Throwable e) {
            return "✘ " + describe(e);
        } finally {
            if (data != null) data.recycle();
            if (reply != null) reply.recycle();
            if (!readEndOwnedByReader) closeQuietly(pipe);
        }
    }

    // ==================================================================
    //  核心：带超时的 transact + 读 pipe
    // ==================================================================

    /** 一次带超时的调用结果。 */
    private static final class PipeRun {
        String out = "";
        String error;
        boolean timedOut;
        /** 服务端是否返回了 transact 成功（未实现该分支时为 false） */
        boolean transactOk;
        /**
         * 读线程在超时后仍阻塞在 read 上。
         * 此时**不能**关读端，否则 fd 被别的线程复用时可能读到别人的数据。
         */
        boolean readerAbandoned;
        String message;
    }

    private static PipeRun pipeTransact(IBinder binder, int code,
                                        Parcel data, Parcel reply,
                                        ParcelFileDescriptor readEnd,
                                        int timeoutMs, String what) {
        final PipeRun r = new PipeRun();
        final String[] out = new String[1];
        final Throwable[] readErr = new Throwable[1];
        final boolean[] transactOk = new boolean[1];
        final Throwable[] transactErr = new Throwable[1];

        Thread reader = new Thread(() -> {
            try {
                out[0] = drain(readEnd);
            } catch (Throwable e) {
                readErr[0] = e;
            }
        }, "seltran-pipe-read");
        reader.setDaemon(true);

        Thread worker = new Thread(() -> {
            try {
                transactOk[0] = binder.transact(code, data, reply, 0);
                reply.readException();
            } catch (Throwable e) {
                transactErr[0] = e;
            }
        }, "seltran-pipe-transact");
        worker.setDaemon(true);

        reader.start();
        worker.start();

        // 🔴 只在**读线程**上 join —— 它的结束条件就是"pipe 收到 EOF"，
        //    等价于"服务端已经写完并断开"。旧实现卡在 drain 里，根本没机会超时。
        boolean done;
        try {
            reader.join(timeoutMs);
            done = !reader.isAlive();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            done = false;
        }

        if (!done) {
            r.timedOut = true;
            r.readerAbandoned = true;
            String who = what.length() > 60 ? what.substring(0, 60) + "…" : what;
            r.message = "✘ 超时 " + timeoutMs + "ms：服务端没有写回数据（" + who + "）\n"
                      + "  · 这条服务可能没有实现 dump/onShellCommand，或它的实现卡住了\n"
                      + "  · 换一条更具体的子命令缩小范围，如 dumpsys activity top\n"
                      + "  · 或改用 exec 走 shell 通道：exec dumpsys <服务> \n"
                      + "  · 本次已强制返回，引擎锁已释放，可以继续下一条命令";
            android.util.Log.w("SeltranShell", "PipeTransact 超时: " + what);
            return r;
        }

        // 读线程已正常结束 → 可以安全回收读端
        r.readerAbandoned = false;

        if (readErr[0] != null) {
            r.error = describe(readErr[0]);
            return r;
        }
        r.out = out[0] == null ? "" : out[0];
        r.transactOk = transactOk[0];
        if (transactErr[0] != null) {
            r.error = describe(transactErr[0]);
        }
        return r;
    }

    // ==================================================================
    //  内部
    // ==================================================================

    /** 把读端全部读成字符串，最多 MAX_BYTES */
    private static String drain(ParcelFileDescriptor readEnd) throws Exception {
        InputStream is = new FileInputStream(readEnd.getFileDescriptor());
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total >= MAX_BYTES) break;
            }
            return bos.toString("UTF-8");
        } finally {
            try { is.close(); } catch (Throwable ignored) { }
        }
    }

    private static String describe(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) root = root.getCause();
        return root.getClass().getSimpleName()
                + (root.getMessage() == null ? "" : ": " + root.getMessage());
    }

    private static void closeOne(ParcelFileDescriptor p) {
        if (p != null) {
            try { p.close(); } catch (Throwable ignored) { }
        }
    }

    private static void closeQuietly(ParcelFileDescriptor[] pipe) {
        if (pipe == null) return;
        for (ParcelFileDescriptor p : pipe) {
            closeOne(p);
        }
    }
}
