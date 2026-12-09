package com.seltran.server;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 终端控制核心 —— 会话表 / 长时进程 / 信号 / 超时 / 作业控制。
 *
 * ── 两种模式，必须显式区分 ──
 *
 *   PTY   : libseltran_pty.so 可加载时，走 native forkpty。子进程有真正的
 *           控制终端（isatty(0)=1），SIGINT 发给**前台进程组**。
 *   PIPE  : 库不可用时降级为 ProcessBuilder + 管道。能跑长时进程、
 *           超时、信号、多会话，但 isatty=0，交互式程序会退化，
 *           Ctrl-C 也只能打到领头进程。
 *
 * ★ 绝不静默降级。每个输出都写明当前是哪种模式 —— 否则用户会把
 *   "交互式程序没进交互模式" 误判成程序坏了。本项目反复在防这个。
 *
 * ── 边界 ──
 * 本进程仍是 shell UID(2000)。不做 su、不改 /system、不动 SELinux。
 * 能起进程、能发信号，都是 adb shell 本来就有的能力。
 */
public final class Terminal {

    // ── 信号表（Linux/Android 号一致） ──
    static final Map<String, Integer> SIGNALS;
    static {
        Map<String, Integer> m = new ConcurrentHashMap<String, Integer>();
        m.put("HUP", 1);   m.put("INT", 2);   m.put("QUIT", 3);
        m.put("KILL", 9);  m.put("USR1", 10); m.put("USR2", 12);
        m.put("TERM", 15); m.put("STOP", 19); m.put("CONT", 18);
        m.put("WINCH", 28);
        SIGNALS = Collections.unmodifiableMap(m);
    }

    static final int MAX_BUF = 64 * 1024;
    static final int MAX_SESSIONS = 32;

    static final class Session {
        final int id;
        final String cmd;
        final long startMs;
        final boolean pty;
        volatile boolean background;
        volatile boolean reaped;
        volatile int exitCode = -1;      // -1 运行中; >=0 退出码; 128+n 信号
        volatile boolean timedOut;
        volatile long timeoutMs;
        final StringBuilder out = new StringBuilder();
        Process proc;                    // PIPE
        volatile boolean processGroup;   // PIPE 是否起了独立进程组（setsid）
        volatile long pid0;              // 启动时缓存的 pid（结束后仍可显示）
        long handle;                     // PTY
        Thread drainer;

        Session(int id, String cmd, boolean pty) {
            this.id = id; this.cmd = cmd; this.pty = pty;
            this.startMs = System.currentTimeMillis();
        }
        synchronized void append(byte[] b, int n) {
            out.append(new String(b, 0, n));
            if (out.length() > MAX_BUF) {
                out.delete(0, out.length() - MAX_BUF);
            }
        }
        synchronized String drain() {
            String s = out.toString();
            out.setLength(0);
            return s;
        }
        synchronized String peek() { return out.toString(); }
        String state() {
            return reaped ? ("退出(" + exitCode + ")") : "运行中";
        }
        long ageMs() { return System.currentTimeMillis() - startMs; }
    }

    private static final ConcurrentHashMap<Integer, Session> SESS =
            new ConcurrentHashMap<Integer, Session>();
    private static final AtomicInteger NEXT = new AtomicInteger(1);
    private static volatile int attached = -1;

    // ──────────────────────────────────────────────────────────────
    //  进程退出清理
    //
    //  服务端被 pkill / adb 断开 / 设备重启时，SESS 里的 PTY 和
    //  setsid 子进程组**不会**自己消失：服务端一走，它们变成孤儿，
    //  继续占着 slave fd 和 stdout 管道。用户看到的是「jobs 空了」
    //  （那是新进程的内存），但设备上进程还在 —— 静默泄漏。
    //
    //  无线调试的 restart 正是这么做的（pkill -f ServerMain），所以
    //  这条路径尤其容易撞上。
    // ──────────────────────────────────────────────────────────────

    /** 关掉全部会话。exiting=true 时是 shutdown hook 调用。 */
    static String cleanup(boolean exiting) {
        StringBuilder sb = new StringBuilder();
        sb.append(exiting ? "── 退出清理（shutdown hook）──\n"
                          : "── 手动清理全部会话 ──\n");
        // ★ 先取快照：close 会改 SESS，直接遍历 values 会 ConcurrentModificationException
        List<Integer> ids = new ArrayList<Integer>(SESS.keySet());
        int total = ids.size();
        if (total == 0) {
            sb.append("  没有会话，无需清理。\n");
            return sb.toString();
        }
        int ok = 0, fail = 0;
        for (Integer id : ids) {
            try {
                close(id.intValue());
                ok++;
            } catch (Throwable t) {
                fail++;
                sb.append("  ✘ #").append(id).append(": ")
                  .append(t.getClass().getSimpleName()).append('\n');
                SESS.remove(id);
            }
        }
        attached = -1;
        sb.append("  原有 ").append(total).append(" 个会话：已关 ")
          .append(ok).append(" / 失败 ").append(fail).append('\n');
        if (!SESS.isEmpty()) {
            sb.append("  ⚠ 仍残留 ").append(SESS.size())
              .append(" 个（close 抛异常被跳过），进程退出后可能成孤儿。\n");
            SESS.clear();
        }
        sb.append("  ★ PIPE 会话按**进程组**发信号，PTY 会话给前台进程组\n")
          .append("    发 TERM→KILL，避免只关句柄留下孤儿。\n");
        if (!exiting) {
            sb.append("  本进程仍在运行；清理只影响会话表。\n");
        } else {
            sb.append("  ⚠ SIGTERM 才会跑 shutdown hook；SIGKILL 不会，\n")
              .append("    那种情况下只能靠系统回收孤儿。可靠路径是显式 cleanup。\n");
        }
        return sb.toString();
    }

    private Terminal() { }

    // ──────────────────────────────────────────────────────────────
    //  统一入口。args 由 App 端用同源 ArgCodec.join() 打包后传过来，
    //  这里用同源 ArgCodec.split() 拆 —— 两端编码一致由校验保证。
    // ──────────────────────────────────────────────────────────────
    static String exec(String sub, String packed) {
        String[] a = ArgCodec.split(packed);
        try {
            if ("open".equals(sub))      return open(a.length > 0 ? a[0] : "sh", 24, 80);
            if ("spawn".equals(sub))     return spawn(join(a, 0), -1);
            if ("timeout".equals(sub)) {
                if (a.length < 2) return "✘ timeout 需要 <毫秒> <命令>";
                long ms = Long.parseLong(a[0]);
                if (ms <= 0 || ms > 600000) return "✘ 超时须在 1 … 600000 ms";
                return spawn(join(a, 1), ms);
            }
            if ("send".equals(sub)) {
                // ★ send 必须带 id。省略 id 时第一个词是文本还是 id
                //   无法区分（"tty send echo hi"），歧义会静默传错实参。
                if (a.length < 2) {
                    return "✘ send 需要 <id> <文本>（或先 attach 再用 read/ctrl）";
                }
                return send(Integer.parseInt(a[0]), join(a, 1), true);
            }
            if ("read".equals(sub))      return read(parseId(a));
            if ("ctrl".equals(sub))      return ctrl(parseId(a), a.length > 1 ? a[1] : "");
            if ("size".equals(sub))      return size(parseId(a), a);
            if ("close".equals(sub))     return close(parseId(a));
            if ("jobs".equals(sub))      return jobs();
            if ("session".equals(sub))   return session();
            if ("wait".equals(sub))      return waitFor(parseId(a), a);
            if ("kill".equals(sub))      return kill(parseId(a), a);
            if ("attach".equals(sub))    return attach(parseId(a));
            if ("fg".equals(sub))        return setBg(parseId(a), false);
            if ("bg".equals(sub))        return setBg(parseId(a), true);
            if ("caps".equals(sub))      return caps();
            if ("cleanup".equals(sub))   return cleanup(false);
            return "✘ 未知子命令: " + sub;
        } catch (NumberFormatException e) {
            return "✘ 参数不是数字: " + e.getMessage();
        } catch (Throwable t) {
            return "✘ " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static String join(String[] a, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < a.length; i++) {
            if (i > from) sb.append(' ');
            sb.append(a[i]);
        }
        return sb.toString();
    }

    /** 允许不传 id 时用 attached 默认会话。 */
    private static int parseId(String[] a) {
        if (a.length == 0) {
            if (attached < 0) throw new IllegalArgumentException("没有 attach 的会话，请先给 id");
            return attached;
        }
        return Integer.parseInt(a[0]);
    }

    private static Session get(int id) {
        Session s = SESS.get(id);
        if (s == null) throw new IllegalArgumentException("没有会话 " + id + "（用 jobs 看）");
        return s;
    }

    // ── 阶段 1：PTY / 管道会话 ──────────────────────────────────

    private static String open(String cmd, int rows, int cols) {
        if (SESS.size() >= MAX_SESSIONS) {
            return "✘ 会话数已达上限 " + MAX_SESSIONS + "，先 close 几个";
        }
        boolean pty = PtyNative.available();
        int id = NEXT.getAndIncrement();
        Session s = new Session(id, cmd, pty);

        if (pty) {
            String err = PtyNative.open(cmd, rows, cols);
            if (err != null) {
                return "✘ PTY 打开失败: " + err
                     + "\n  （库已加载但 forkpty 失败，可重试或用 PIPE 模式）";
            }
            s.handle = PtyNative.handle();
        } else {
            if (!launch(s, cmd)) {
                return "✘ 启动失败（sh 与 setsid 都不可用）";
            }
        }
        SESS.put(id, s);
        startDrainer(s);
        attached = id;

        StringBuilder sb = new StringBuilder();
        sb.append("── 会话 #").append(id).append(" 已打开 ──\n\n");
        sb.append("  模式: ").append(pty ? "PTY（真终端）" : "PIPE（降级）").append('\n');
        sb.append("  isatty(0): ").append(pty ? "1" : "0").append('\n');
        sb.append("  命令: ").append(cmd).append('\n');
        sb.append("  pid: ").append(pidOf(s)).append('\n');
        sb.append("  窗口: ").append(rows).append('x').append(cols).append('\n');
        sb.append("  已 attach 为默认会话\n\n");
        if (!pty) {
            sb.append("  ⚠ PTY 不可用，原因: ").append(PtyNative.reason()).append('\n');
            sb.append("    交互式程序（sh 提示符 / vi / top）会退化成非交互模式，\n");
            sb.append("    这不是程序坏了 —— 是缺控制终端。\n");
            sb.append("    把 libseltran_pty.so 放到 /data/local/tmp 可启用 PTY。\n");
            sb.append("    Ctrl-C 在 PIPE 模式只能打到领头进程，\n");
            sb.append("    PTY 模式发的是**前台进程组**（pipeline 全打断）。\n\n");
        }
        sb.append("  下一步: shelluid tty send ").append(id)
          .append(" \"echo hi\"  然后 read\n");
        return sb.toString();
    }

    private static String spawn(String cmd, long timeoutMs) {
        if (cmd.isEmpty()) return "✘ 空命令";
        return openWith(cmd, timeoutMs);
    }

    private static String openWith(String cmd, long timeoutMs) {
        // spawn 与 open 共用会话创建，但 spawn 固定走 PIPE
        // （长时进程不需要控制终端；PTY 留给 tty open）。
        if (SESS.size() >= MAX_SESSIONS) return "✘ 会话数已达上限";
        int id = NEXT.getAndIncrement();
        Session s = new Session(id, cmd, false);
        s.timeoutMs = timeoutMs;
        if (!launch(s, cmd)) {
            return "✘ 启动失败（sh 与 setsid 都不可用）";
        }
        SESS.put(id, s);
        startDrainer(s);
        if (timeoutMs > 0) startWatchdog(s);
        attached = id;

        StringBuilder sb = new StringBuilder();
        sb.append("── 长时进程 #").append(id).append(" 已启动（PIPE 模式）──\n\n");
        sb.append("  命令: ").append(cmd).append('\n');
        sb.append("  pid: ").append(pidOf(s)).append('\n');
        sb.append("  超时: ").append(timeoutMs > 0 ? timeoutMs + " ms（超时 TERM → KILL）"
                                                   : "无").append('\n');
        sb.append("  已 attach 为默认会话\n\n");
        sb.append("  shelluid jobs / wait ").append(id).append(" / kill ").append(id)
          .append(" TERM / read ").append(id).append('\n');
        return sb.toString();
    }

    /**
     * ★ 起 PIPE 会话时优先用 setsid 建**独立进程组**。
     *
     * ── 为什么必须这样（真跑暴露的 bug）──
     *
     * 朴素写法 ProcessBuilder("sh","-c","sleep 30")：
     *   sh fork 出 sleep，kill 只发到 sh 的 pid → sleep 变孤儿，
     *   而且它**继承了 stdout 管道**，管道不关 → drainer 永远不返回 EOF
     *   → reaped 永远 false → 超时看门狗明明 KILL 了，jobs 还显示"运行中"。
     *   `timeout` 命令因此实际失效，且**不报错**。
     *
     * setsid 让 sh 成为新会话组长，pgid == pid，于是
     *   kill -SIG -- -pid
     * 能一次清掉整组（实测: sh + sleep 一起消失，管道随即关闭）。
     *
     * Android 的 toybox 有 setsid；没有时退回单 pid 并**明确标注**
     * "子进程可能变孤儿" —— 绝不静默降级。
     */
    private static boolean launch(Session s, String cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder("setsid", "sh", "-c", cmd);
            pb.redirectErrorStream(true);
            s.proc = pb.start();
            s.processGroup = true;
            pidOf(s);
            return true;
        } catch (Throwable ignored) {
            // setsid 不存在 / 不允许，退回普通启动
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", cmd);
            pb.redirectErrorStream(true);
            s.proc = pb.start();
            s.processGroup = false;
            pidOf(s);
            s.append(("[warn] setsid 不可用，退回单 pid；"
                      + "子进程可能变孤儿，超时清理不彻底。\n").getBytes(),
                     ("[warn] setsid 不可用，退回单 pid；"
                      + "子进程可能变孤儿，超时清理不彻底。\n").getBytes().length);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void startWatchdog(final Session s) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(s.timeoutMs);
                    if (s.reaped) return;
                    s.timedOut = true;
                    signal(s, 15);                        // TERM
                    Thread.sleep(500);
                    if (!s.reaped) signal(s, 9);          // KILL
                    Thread.sleep(300);
                    // 兜底: 某些 ROM 上管道不随进程组关闭，drainer 会卡住。
                    // 超时语义下会话**必须**结束，否则 jobs 永远显示运行中。
                    if (!s.reaped) {
                        s.reaped = true;
                        s.exitCode = 128 + 9;
                    }
                    s.append(("\n[watchdog] 超时 " + s.timeoutMs
                              + "ms，已 TERM → KILL。\n").getBytes(),
                             ("\n[watchdog] 超时 " + s.timeoutMs
                              + "ms，已 TERM → KILL。\n").getBytes().length);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "seltran-watchdog-" + s.id);
        t.setDaemon(true);
        t.start();
    }

    private static void startDrainer(final Session s) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[4096];
                try {
                    InputStream in = s.proc == null ? null : s.proc.getInputStream();
                    if (in != null) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            s.append(buf, n);
                        }
                    }
                    // PTY 模式由 read() 主动 drain，这里不轮询
                } catch (Throwable ignored) {
                    // 进程被杀时管道会抛 IOException，属预期
                } finally {
                    if (s.proc != null) {
                        try {
                            s.exitCode = s.proc.waitFor();
                        } catch (Throwable ignored) {
                            s.exitCode = -1;
                        }
                    }
                    s.reaped = true;
                }
            }
        }, "seltran-drain-" + s.id);
        t.setDaemon(true);
        s.drainer = t;
        t.start();
    }

    /** 取 pid。反射 Process.pid()（API 24+），拿不到就返回 -1 并如实说。 */
    private static long pidOf(Session s) {
        // ★ 进程结束后某些实现拿不到 pid()，输出会变成 "pid -1"，
        //   让人以为会话从来没起过。启动时缓存一次即可。
        if (s.pid0 > 0) return s.pid0;
        if (s.proc != null) {
            try {
                Method m = s.proc.getClass().getMethod("pid");
                Object v = m.invoke(s.proc);
                s.pid0 = ((Number) v).longValue();
                return s.pid0;
            } catch (Throwable ignored) {
                return -1;
            }
        }
        if (s.pty && s.handle != 0) {
            s.pid0 = PtyNative.pid(s.handle);
            return s.pid0;
        }
        return -1;
    }

    private static String send(int id, String text, boolean newline) {
        Session s = get(id);
        String data = unescape(text) + (newline ? "\n" : "");
        byte[] b = data.getBytes();
        if (s.pty) {
            int n = PtyNative.write(s.handle, b);
            if (n < 0) return "✘ PTY 写入失败";
            // PTY 的输出也在 master 上，顺手 drain 一次
            byte[] rbuf = new byte[8192];
            int n2;
            while ((n2 = PtyNative.read(s.handle, rbuf)) > 0) {
                s.append(rbuf, n2);
            }
        } else {
            try {
                s.proc.getOutputStream().write(b);
                s.proc.getOutputStream().flush();
            } catch (Throwable t) {
                return "✘ 写入失败（进程可能已结束）: " + t.getClass().getSimpleName();
            }
        }
        return "已向 #" + id + " 写入 " + b.length + " 字节"
             + (s.pty ? "（PTY）" : "（PIPE，isatty=0）")
             + "\n  用 read 取回输出。\n";
    }

    /** 支持 \n \t \r \x03 \x04 这类转义，Ctrl 字符不必手打。 */
    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char d = s.charAt(++i);
                if (d == 'n') sb.append('\n');
                else if (d == 't') sb.append('\t');
                else if (d == 'r') sb.append('\r');
                else if (d == 'x' && i + 2 < s.length()) {
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                        i += 2;
                    } catch (NumberFormatException e) { sb.append("\\x"); }
                } else sb.append(d);
            } else sb.append(c);
        }
        return sb.toString();
    }

    private static String read(int id) {
        Session s = get(id);
        if (s.pty) {
            byte[] rbuf = new byte[8192];
            int n;
            while ((n = PtyNative.read(s.handle, rbuf)) > 0) s.append(rbuf, n);
            // ★ 必须回收 PTY 会话状态，否则 jobs 永远显示"运行中" ——
            //   PIPE 模式有 drainer 线程做这件事，PTY 模式没有。
            int st = PtyNative.status(s.handle);
            if (st >= 0) { s.exitCode = st; s.reaped = true; }
        }
        String body = s.drain();
        StringBuilder sb = new StringBuilder();
        sb.append("── 会话 #").append(id).append(" 输出 ──\n\n");
        sb.append("  模式 ").append(s.pty ? "PTY" : "PIPE")
          .append(" / ").append(s.state()).append("\n\n");
        if (body.isEmpty()) {
            sb.append("  （暂无新输出；PTY 可能有提示符在缓冲里，再 read 一次）\n");
        } else {
            sb.append(body);
            if (!body.endsWith("\n")) sb.append('\n');
        }
        return sb.toString();
    }

    private static String ctrl(int id, String which) {
        Session s = get(id);
        int code;
        String label;
        if ("c".equals(which))       { code = 3;  label = "Ctrl-C (SIGINT/^C)"; }
        else if ("d".equals(which))  { code = 4;  label = "Ctrl-D (EOF)"; }
        else if ("z".equals(which))  { code = 26; label = "Ctrl-Z (^Z)"; }
        else if ("\\".equals(which)) { code = 28; label = "Ctrl-\\ (^\\\\)"; }
        else return "✘ ctrl 只支持 c / d / z / \\";

        if (s.pty) {
            PtyNative.write(s.handle, new byte[]{(byte) code});
            return "已向 PTY #" + id + " 发送 " + label
                 + "\n  PTY 模式下终端驱动会把它转成前台进程组信号。\n";
        }
        // PIPE 降级：没有终端驱动，只能自己发信号，且只到领头进程
        if (code == 3) {
            int r = signal(s, 2);
            return "PIPE 降级：直接发 SIGINT 给领头进程（结果 " + r + "）\n"
                 + "  ⚠ 没有控制终端，pipeline 里的其它进程不会被打断。\n"
                 + "  这正是需要 libseltran_pty.so 的原因。\n";
        }
        return "✘ " + label + " 需要控制终端，PIPE 模式做不到（isatty=0）。\n"
             + "  加载 libseltran_pty.so 后可用 PTY 模式。\n";
    }

    private static String size(int id, String[] a) {
        Session s = get(id);
        if (a.length < 3) return "✘ size 需要 <行> <列>";
        int rows = Integer.parseInt(a[1]), cols = Integer.parseInt(a[2]);
        if (s.pty) {
            int r = PtyNative.resize(s.handle, rows, cols);
            return r == 0 ? "PTY #" + id + " 窗口改为 " + rows + "x" + cols
                            + "（已发 SIGWINCH）\n"
                          : "✘ TIOCSWINSZ 失败";
        }
        return "✘ PIPE 模式没有伪终端，不存在窗口尺寸（isatty=0）。\n"
             + "  这不是失败，是降级模式的固有边界。\n";
    }

    private static String close(int id) {
        Session s = get(id);
        if (s.pty) {
            // ★ 只 nClose 而不给前台进程组发 TERM，forkpty 出来的子进程
            //   会变孤儿继续跑（还占着 slave fd）。PIPE 路径早就用
            //   kill -SIG -- -pid 修过，PTY 路径漏了 —— 这两个分支
            //   行为必须对称，否则「close 了但进程还在」且不报错。
            PtyNative.signal(s.handle, 15);
            try { Thread.sleep(120); } catch (InterruptedException ignored) { }
            PtyNative.signal(s.handle, 9);
            PtyNative.close(s.handle);
            s.handle = 0;
        } else if (s.proc != null) {
            try { s.proc.getOutputStream().close(); } catch (Throwable ignored) { }
            if (!s.reaped) {
                signal(s, 15);
                try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                if (!s.reaped) s.proc.destroyForcibly();
            }
        }
        SESS.remove(id);
        if (attached == id) attached = -1;
        return "── 会话 #" + id + " 已关闭 ──\n"
             + "  模式 " + (s.pty ? "PTY" : "PIPE")
             + " / 退出码 " + s.exitCode
             + " / 运行 " + (s.ageMs() / 1000) + "s\n"
             + (s.timedOut ? "  ⚠ 曾被看门狗超时终止\n" : "");
    }

    // ── 阶段 2：长时进程管理 ────────────────────────────────────

    private static String jobs() {
        return list("全部会话 / 作业");
    }

    private static String session() {
        StringBuilder sb = new StringBuilder();
        sb.append("── 多会话概览 ──\n\n");
        sb.append("  会话数 ").append(SESS.size()).append(" / 上限 ")
          .append(MAX_SESSIONS).append('\n');
        sb.append("  PTY 可用: ").append(PtyNative.available() ? "是" : "否")
          .append(PtyNative.available() ? "" : "（" + PtyNative.reason() + "）")
          .append('\n');
        sb.append("  默认会话(attached): ")
          .append(attached > 0 ? "#" + attached : "无").append("\n\n");
        int fg = 0, bg = 0, running = 0;
        for (Session s : SESS.values()) {
            if (s.background) bg++; else fg++;
            if (!s.reaped) running++;
        }
        sb.append("  前台标记 ").append(fg).append(" / 后台标记 ").append(bg)
          .append(" / 仍在运行 ").append(running).append('\n');
        sb.append("  fg / bg 只是作业控制标记，不改变进程实际优先级。\n\n");
        sb.append(list(null));
        return sb.toString();
    }

    private static String list(String title) {
        if (SESS.isEmpty()) {
            return "  （没有会话。用 tty open 或 spawn 创建）\n";
        }
        List<Integer> ids = new ArrayList<Integer>(SESS.keySet());
        Collections.sort(ids);
        StringBuilder sb = new StringBuilder();
        if (title != null) sb.append("── ").append(title).append(" ──\n\n");
        sb.append("  ID   模式   状态        时长   标记  命令\n");
        for (int id : ids) {
            Session s = SESS.get(id);
            sb.append(String.format("  %-4d %-6s %-11s %-6s %-5s %s%n",
                    id, s.pty ? "PTY" : "PIPE", s.state(),
                    (s.ageMs() / 1000) + "s",
                    (id == attached ? "★" : "") + (s.background ? "bg" : "fg"),
                    s.cmd.length() > 48 ? s.cmd.substring(0, 48) + "…" : s.cmd));
        }
        sb.append('\n');
        sb.append("  ★ = 默认会话；fg/bg 为作业控制标记。\n");
        return sb.toString();
    }

    private static String waitFor(int id, String[] a) {
        Session s = get(id);
        long ms = a.length > 1 ? Long.parseLong(a[1]) : 5000;
        if (ms <= 0 || ms > 600000) return "✘ 等待须在 1 … 600000 ms";
        long deadline = System.currentTimeMillis() + ms;
        while (!s.reaped && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(20); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); break;
            }
        }
        if (!s.reaped) {
            return "── 会话 #" + id + " 等待超时 ──\n\n"
                 + "  " + ms + " ms 后仍在运行。\n"
                 + "  ⚠ 不是「进程不存在」，是还没结束。\n"
                 + "  用 jobs 看状态，或 kill " + id + " TERM。\n";
        }
        return "── 会话 #" + id + " 已结束 ──\n\n"
             + "  退出码 " + s.exitCode + "\n"
             + "  运行 " + (s.ageMs() / 1000) + "s\n"
             + (s.timedOut ? "  ⚠ 曾被看门狗超时终止\n" : "")
             + "\n  剩余输出:\n" + s.peek() + "\n";
    }

    private static String kill(int id, String[] a) {
        Session s = get(id);
        String name = a.length > 1 ? a[1].toUpperCase() : "TERM";
        Integer sig = SIGNALS.get(name);
        if (sig == null) {
            return "✘ 未知信号: " + name + "\n  可用: " + SIGNALS.keySet();
        }
        int r = signal(s, sig);
        StringBuilder sb = new StringBuilder();
        sb.append("── 向 #").append(id).append(" 发 ").append(name)
          .append("(").append(sig).append(") ──\n\n");
        sb.append("  pid ").append(pidOf(s)).append(" / 结果 ").append(r).append('\n');
        if (s.pty) {
            sb.append("  PTY: 发给**前台进程组**，pipeline 全体收到。\n");
        } else if (s.processGroup) {
            sb.append("  PIPE + setsid: 发给独立进程组（-pid），整组收到。\n");
        } else {
            sb.append("  ⚠ PIPE 降级：只发给领头进程，\n");
            sb.append("    子进程可能变孤儿继续跑 —— 用 PTY / setsid 可避免。\n");
        }
        return sb.toString();
    }

    private static int signal(Session s, int sig) {
        if (s.pty && s.handle != 0) return PtyNative.signal(s.handle, sig);
        long pid = pidOf(s);
        if (pid <= 0) {
            if (s.proc != null) {
                if (sig == 9) { s.proc.destroyForcibly(); return 0; }
                s.proc.destroy(); return 0;
            }
            return -1;
        }
        try {
            if (s.processGroup) {
                // ★ 负 pid = 整个进程组。少了这个，pipeline / 子进程
                //   会变孤儿并继续持有 stdout 管道（见 launch 注释）。
                Process k = new ProcessBuilder("sh", "-c",
                        "kill -" + sig + " -- -" + pid).start();
                if (k.waitFor() == 0) return 0;
                // 组可能已经整体消失，退回单 pid 再试一次
            }
            Process k = new ProcessBuilder("sh", "-c",
                    "kill -" + sig + " " + pid).start();
            return k.waitFor();
        } catch (Throwable t) {
            return -1;
        }
    }

    // ── 阶段 3：多会话 / 作业控制 ───────────────────────────────

    private static String attach(int id) {
        get(id);
        attached = id;
        return "已 attach 会话 #" + id + " 为默认目标。\n"
             + "  之后 send / read / ctrl / size / wait / kill 可省略 id。\n";
    }

    private static String setBg(int id, boolean bg) {
        Session s = get(id);
        s.background = bg;
        return "会话 #" + id + " 标记为 " + (bg ? "后台(bg)" : "前台(fg)") + "。\n"
             + "  ⚠ 这只是作业控制标记，不改变进程实际调度优先级；\n"
             + "    这里没有真正的会话领导 / 终端进程组切换（那需要 PTY）。\n";
    }

    private static String caps() {
        StringBuilder sb = new StringBuilder();
        sb.append("── 终端控制能力（实测）──\n\n");
        sb.append("  PTY 库: ").append(PtyNative.available() ? "已加载" : "不可用")
          .append('\n');
        if (!PtyNative.available()) sb.append("  原因: ")
                                      .append(PtyNative.reason()).append('\n');
        sb.append("  当前默认会话: ")
          .append(attached > 0 ? "#" + attached : "无").append('\n');
        sb.append("  会话数: ").append(SESS.size()).append(" / ")
          .append(MAX_SESSIONS).append('\n');
        sb.append("  输出缓冲上限: ").append(MAX_BUF).append(" 字节/会话\n\n");
        sb.append("  ── 三阶段 ──\n");
        sb.append("  1 PTY 交互   open/send/read/ctrl/size/close\n");
        sb.append("  2 长时进程   spawn/jobs/wait/kill/timeout\n");
        sb.append("  3 多会话     session/attach/fg/bg\n\n");
        sb.append("  PTY 可用时: isatty=1、Ctrl-C 打进程组、可 resize。\n");
        sb.append("  PIPE 降级时: isatty=0、信号只到领头进程、size 不支持。\n");
        sb.append("  两种模式都**显式标注**，绝不静默降级。\n");
        return sb.toString();
    }

    /** 供校验用：当前会话数（不对外暴露，避免命令面变宽）。 */
    static int sessionCount() { return SESS.size(); }
}
