package com.seltran.server;

/**
 * libseltran_pty.so 的 JNI 桥。
 *
 * ── 为什么要探测而不是直接调 ──
 *
 * System.load 可能因为「库没推到设备」「ABI 不匹配」「SELinux 不允许
 * shell 域 dlopen /data/local/tmp」而失败。任何一种失败下直接调 native
 * 方法只会抛 UnsatisfiedLinkError，用户看到的是一句异常，不知道缺什么。
 *
 * 所以静态块里先 load、再调 nProbe() 确认符号真的链接上了，
 * 把结论和原因存下来；不可用时 Terminal 走 PIPE 降级并**显式标注**。
 *
 * ★ 绝不静默降级 —— 交互式程序在 PIPE 下退化成非交互，若不说清楚，
 *   用户会以为是程序坏了。
 */
final class PtyNative {

    private static boolean available;
    private static String reason = "未初始化";
    private static long handle;         // 最近一次 open 的会话句柄

    static {
        try {
            System.load("/data/local/tmp/libseltran_pty.so");
            if (nProbe() != 0x50545931) {
                throw new LinkageError("nProbe 返回值不对，可能加载了别的库");
            }
            available = true;
            reason = "已加载 /data/local/tmp/libseltran_pty.so";
        } catch (Throwable t) {
            available = false;
            String m = t.getMessage();
            reason = t.getClass().getSimpleName()
                   + (m == null ? "" : ": " + m);
        }
    }

    static boolean available() { return available; }
    static String  reason()    { return reason; }
    static long    handle()    { return handle; }

    /** 成功返回 null；失败返回错误文本。 */
    static String open(String cmd, int rows, int cols) {
        if (!available) return "PTY 库不可用（" + reason + "）";
        try {
            long h = nOpen(cmd, rows, cols);
            if (h == 0) return "forkpty 返回 NULL";
            handle = h;
            return null;
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    static int  read(long h, byte[] b)   { return available ? nRead(h, b) : -1; }
    static int  write(long h, byte[] b)  { return available ? nWrite(h, b) : -1; }
    static int  resize(long h, int r, int c) { return available ? nResize(h, r, c) : -1; }
    static int  signal(long h, int sig)  { return available ? nSignal(h, sig) : -1; }
    static int  status(long h)           { return available ? nStatus(h) : -1; }
    static long pid(long h)              { return available ? nPid(h) : -1; }
    static void close(long h)            { if (available) nClose(h); }

    private static native int  nProbe();
    private static native long nOpen(String cmd, int rows, int cols);
    private static native int  nRead(long h, byte[] buf);
    private static native int  nWrite(long h, byte[] buf);
    private static native int  nResize(long h, int rows, int cols);
    private static native int  nSignal(long h, int sig);
    private static native int  nStatus(long h);
    private static native long nPid(long h);
    private static native void nClose(long h);

    private PtyNative() { }
}
