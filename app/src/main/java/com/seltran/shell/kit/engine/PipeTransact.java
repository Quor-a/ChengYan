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
 *   3. 后台线程 transact，主线程读
 *   4. 服务端写完后 pipe 断开，read 自然返回 EOF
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

    /** 单条命令最多等多久 */
    private static final int TIMEOUT_MS = 15000;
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
        if (binder == null) return null;

        CmdLog.add("cmd", String.join(" ", args));

        ParcelFileDescriptor[] pipe = null;
        Parcel data = null;
        Parcel reply = null;
        try {
            pipe = ParcelFileDescriptor.createPipe();
            // pipe[0] 读端（我们），pipe[1] 写端（服务端）

            data = Parcel.obtain();
            reply = Parcel.obtain();

            data.writeFileDescriptor(null);                        // in
            data.writeFileDescriptor(pipe[1].getFileDescriptor()); // out
            data.writeFileDescriptor(null);                        // err → 复用 out
            data.writeStringArray(args);
            data.writeStrongBinder(null);                          // ShellCallback = null
            ResultReceiver rr = new ResultReceiver(new Handler(Looper.getMainLooper()));
            rr.writeToParcel(data, 0);

            // 关键：Parcel 已 dup，关掉我们这份
            pipe[1].close();

            final Throwable[] err = new Throwable[1];
            final boolean[] ok = new boolean[1];
            final Parcel fData = data, fReply = reply;
            Thread t = new Thread(() -> {
                try {
                    ok[0] = binder.transact(SHELL_COMMAND_TRANSACTION, fData, fReply, 0);
                    fReply.readException();
                } catch (Throwable e) {
                    err[0] = e;
                }
            });
            t.start();

            String out = drain(pipe[0]);

            try {
                t.join(TIMEOUT_MS);
            } catch (InterruptedException ignored) { }

            if (err[0] != null) {
                Throwable root = err[0];
                while (root.getCause() != null) root = root.getCause();
                return "✘ " + root.getClass().getSimpleName()
                     + (root.getMessage() == null ? "" : ": " + root.getMessage());
            }
            if (!ok[0] && out.isEmpty()) return null;   // 该服务没实现 onShellCommand
            return out;
        } catch (Throwable e) {
            Throwable root = e;
            while (root.getCause() != null) root = root.getCause();
            return "✘ " + root.getClass().getSimpleName()
                 + (root.getMessage() == null ? "" : ": " + root.getMessage());
        } finally {
            if (data != null) data.recycle();
            if (reply != null) reply.recycle();
            closeQuietly(pipe);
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
        if (binder == null) return null;

        ParcelFileDescriptor[] pipe = null;
        Parcel data = null;
        Parcel reply = null;
        try {
            pipe = ParcelFileDescriptor.createPipe();

            data = Parcel.obtain();
            reply = Parcel.obtain();

            data.writeFileDescriptor(pipe[1].getFileDescriptor());
            data.writeStringArray(args);

            pipe[1].close();   // 同上，防死锁

            final Throwable[] err = new Throwable[1];
            final Parcel fData = data, fReply = reply;
            Thread t = new Thread(() -> {
                try {
                    binder.transact(DUMP_TRANSACTION, fData, fReply, 0);
                    fReply.readException();
                } catch (Throwable e) {
                    err[0] = e;
                }
            });
            t.start();

            String out = drain(pipe[0]);

            try {
                t.join(TIMEOUT_MS);
            } catch (InterruptedException ignored) { }

            if (err[0] != null) {
                Throwable root = err[0];
                while (root.getCause() != null) root = root.getCause();
                return "✘ " + root.getClass().getSimpleName()
                     + (root.getMessage() == null ? "" : ": " + root.getMessage());
            }
            return out;
        } catch (Throwable e) {
            Throwable root = e;
            while (root.getCause() != null) root = root.getCause();
            return "✘ " + root.getClass().getSimpleName()
                 + (root.getMessage() == null ? "" : ": " + root.getMessage());
        } finally {
            if (data != null) data.recycle();
            if (reply != null) reply.recycle();
            closeQuietly(pipe);
        }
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

    private static void closeQuietly(ParcelFileDescriptor[] pipe) {
        if (pipe == null) return;
        for (ParcelFileDescriptor p : pipe) {
            if (p != null) {
                try { p.close(); } catch (Throwable ignored) { }
            }
        }
    }
}
