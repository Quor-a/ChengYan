package com.seltran.mo.shell;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Seltran mo特权命令服务（shell uid 常驻进程）—— 本项目的「starter」。
 *
 * <h3>为什么需要它</h3>
 * Android 11+ 的无线调试有两个致命性质：
 * <ol>
 *   <li>连接端口每次开关无线调试都会变，断了要重新连；</li>
 *   <li><b>关掉 Wi-Fi 无线调试服务就停</b>，adb 连接随之失效，权限立刻没了。</li>
 * </ol>
 * 官方 adb 是靠电脑上常驻的 adb server 解决的；手机端自连只能靠「把权限固化下来」——
 * 也就是 Shizuku 走的 starter 路线：借一次 adb shell 的 shell 身份，用 app_process
 * 拉起一个自己的常驻进程。这个进程 uid = 2000(shell)，**从此与 adb 连接无关**：
 * 断 Wi-Fi、关无线调试、拔线都不影响，直到手机重启。
 *
 * <h3>怎么被拉起</h3>
 * <pre>
 * CLASSPATH=&lt;APK 路径&gt; /system/bin/app_process /system/bin \
 *     --nice-name=seltran_sh com.seltran.mo.shell.ShellServer &lt;port&gt; &lt;token&gt;
 * </pre>
 * 由 {@code net.AdbBootstrap} 通过已建立的 adb 通道（无线 / USB）下发。
 *
 * <h3>协议</h3>
 * 只听 127.0.0.1，握手先发 token（一行），之后每条命令：
 * 请求 = [4 字节大端长度][UTF-8 命令]，响应 = [4 字节大端长度][UTF-8 输出]。
 * 输出含 stdout+stderr 与一行退出码，调用方据此判断成败。
 */
public final class ShellServer {

    private static final String TAG = "SeltranShell";
    /** 单条命令输出上限，防止 `cat /dev/urandom` 类命令把 App 内存打爆。 */
    private static final int MAX_OUTPUT = 512 * 1024;

    public static void main(String[] args) {
        int port = 38271;
        String token = "";
        try {
            if (args.length >= 1) port = Integer.parseInt(args[0].trim());
            if (args.length >= 2) token = args[1];
        } catch (Throwable ignored) {
        }
        if (token.isEmpty()) {
            System.err.println("ERR missing token");
            return;
        }
        try {
            // 只绑回环：其它设备/SELinux 别的域都连不到，避免变成后门
            ServerSocket server = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
            System.out.println("READY " + port);
            System.out.flush();
            while (true) {
                Socket s = server.accept();
                Thread t = new Thread(new Conn(s, token), TAG + "-" + port);
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable e) {
            System.err.println("FATAL " + e);
        }
    }

    /** 单连接处理：一次握手，之后可复用多条命令。 */
    private static final class Conn implements Runnable {
        private final Socket socket;
        private final String token;

        Conn(Socket s, String token) {
            this.socket = s;
            this.token = token;
        }

        @Override
        public void run() {
            try {
                socket.setSoTimeout(0);          // 长连接：命令可能很久
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                String hello = in.readUTF();
                if (!token.equals(hello.trim())) {
                    out.writeUTF("ERR auth");
                    out.flush();
                    socket.close();
                    return;
                }
                out.writeUTF("OK");
                out.flush();
                while (true) {
                    int len;
                    try {
                        len = in.readInt();
                    } catch (Exception eof) {
                        break;                    // 客户端正常断开
                    }
                    if (len <= 0 || len > 64 * 1024) break;
                    byte[] buf = new byte[len];
                    in.readFully(buf);
                    String cmd = new String(buf, StandardCharsets.UTF_8);
                    String result = exec(cmd);
                    byte[] body = result.getBytes(StandardCharsets.UTF_8);
                    out.writeInt(body.length);
                    out.write(body);
                    out.flush();
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }

        /** 执行一条命令，返回「输出 + 退出码」，超时强杀。 */
        private static String exec(String cmd) {
            Process p = null;
            try {
                p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                        .redirectErrorStream(true)
                        .start();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                InputStream is = p.getInputStream();
                byte[] chunk = new byte[8192];
                long deadline = System.currentTimeMillis() + 60_000L;
                int r;
                while ((r = is.read(chunk)) > 0) {
                    if (bos.size() < MAX_OUTPUT) bos.write(chunk, 0, Math.min(r, MAX_OUTPUT - bos.size()));
                    if (System.currentTimeMillis() > deadline) {
                        p.destroy();
                        return new String(bos.toByteArray(), StandardCharsets.UTF_8) + "\n[__CY_TIMEOUT__]";
                    }
                }
                int code = p.waitFor();
                String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                return text + "\n[__CY_EXIT__]" + code;
            } catch (Throwable e) {
                return "ERR " + e + "\n[__CY_EXIT__]127";
            } finally {
                if (p != null) try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
