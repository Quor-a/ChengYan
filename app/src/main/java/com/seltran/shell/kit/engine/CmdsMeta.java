package com.seltran.shell.kit.engine;

import android.os.Handler;
import android.os.Looper;

/**
 * 元命令组：管道帮助、循环观察、批量执行。
 *
 * 这一组不直接碰系统，而是扩展 shell 本身的能力——
 * 让前面那些命令能被组合、被反复观察。
 */
public final class CmdsMeta {

    public static void register(Shell sh) {
        sh.register(new CmdPipe());
        sh.register(new CmdWatch());
        sh.register(new CmdSleep());
    }

    // ==================================================================
    //  pipe — 过滤器帮助
    // ==================================================================

    static class CmdPipe implements Shell.Command {
        public String name() { return "pipe"; }
        public String desc() { return "列出管道过滤器及用法"; }
        public String usage() {
            return "pipe              列出全部过滤器\n"
                 + "\n"
                 + "组合语法:\n"
                 + "  <命令> | <过滤器> | <过滤器> …      管道\n"
                 + "  <命令> ; <命令> ; <命令>            顺序执行多条\n"
                 + "  两种可以混用:  settings list global | grep adb ; pm list | wc -l\n"
                 + "\n"
                 + "例:\n"
                 + "  service list | grep wifi\n"
                 + "  pm list | wc -l\n"
                 + "  settings list global | cut -d = -f 1 | sort | uniq | wc -l\n"
                 + "  dumpsys power | head 40\n"
                 + "  sysinfo ; ps ; mem sys\n"
                 + "\n"
                 + "注: 过滤器在 Java 里直接处理字符串，不 fork 任何进程。";
        }

        public String exec(String[] argv, Shell sh) {
            return Pipeline.filterHelp();
        }
    }

    // ==================================================================
    //  watch — 循环观察
    // ==================================================================

    static class CmdWatch implements Shell.Command {

        /** 当前是否在观察中 */
        private static volatile boolean sRunning;
        private static Thread sThread;
        private static final Handler MAIN = new Handler(Looper.getMainLooper());

        public String name() { return "watch"; }
        public String desc() { return "循环执行一条命令，实时观察值的变化"; }
        public String usage() {
            return "watch <间隔秒> <次数> <命令>      循环执行并实时刷新\n"
                 + "watch stop                      停止正在进行的观察\n"
                 + "\n"
                 + "例:\n"
                 + "  watch 2 10 settings get global adb_enabled\n"
                 + "  watch 1 30 sysprop get debug.force_rtl\n"
                 + "  watch 5 12 battery status\n"
                 + "  watch 1 60 settings list secure | grep location\n"
                 + "\n"
                 + "典型用途:\n"
                 + "  · 观察某个设置/属性在切换开关时怎么变\n"
                 + "  · 盯住 dumpsys 里的某个计数器\n"
                 + "  · 验证自己的写操作到底有没有真的生效\n"
                 + "\n"
                 + "输出会实时追加到终端。再执行任何新命令会自动停掉观察。";
        }

        public String exec(String[] argv, Shell sh) {
            String first = Shell.need(argv, 0, usage());
            if (first.equals("stop")) {
                if (!sRunning) return "（当前没有正在观察的任务）";
                sRunning = false;
                if (sThread != null) sThread.interrupt();
                return "✔ 已停止观察";
            }

            if (sRunning) {
                return "✘ 已有观察任务在跑，先 watch stop";
            }
            if (argv.length < 3) {
                throw new Shell.CmdException("参数不足\n用法:\n" + usage());
            }

            final int intervalSec;
            final int times;
            try {
                intervalSec = Integer.parseInt(argv[0]);
                times = Integer.parseInt(argv[1]);
            } catch (NumberFormatException e) {
                throw new Shell.CmdException("间隔和次数必须是整数");
            }
            if (intervalSec < 1 || intervalSec > 3600) {
                throw new Shell.CmdException("间隔应在 1 ~ 3600 秒");
            }
            if (times < 1 || times > 1000) {
                throw new Shell.CmdException("次数应在 1 ~ 1000");
            }

            // 拼回完整命令（支持管道）
            StringBuilder cmd = new StringBuilder();
            for (int i = 2; i < argv.length; i++) {
                if (i > 2) cmd.append(" ");
                cmd.append(argv[i]);
            }
            final String command = cmd.toString();

            sRunning = true;
            sThread = new Thread(() -> {
                try {
                    for (int i = 1; i <= times && sRunning; i++) {
                        final String out = sh.exec(command);
                        final int idx = i;
                        MAIN.post(() -> sh.emit(
                                "── 第 " + idx + "/" + times + " 次 ──\n" + out + "\n"));
                        if (i < times) Thread.sleep(intervalSec * 1000L);
                    }
                    MAIN.post(() -> {
                        if (sRunning) sh.emit("✔ 观察结束（" + times + " 次）\n");
                    });
                } catch (InterruptedException e) {
                    MAIN.post(() -> sh.emit("（观察已中止）\n"));
                } finally {
                    sRunning = false;
                }
            });
            sThread.setDaemon(true);
            sThread.start();

            return "▶ 开始观察，每 " + intervalSec + " 秒一次，共 " + times + " 次\n"
                 + "  命令: " + command + "\n"
                 + "  输出将实时追加在下方。输入 watch stop 可提前停止。";
        }

        /** 供 Shell 在执行新命令前调用 */
        static void stopIfRunning() {
            if (sRunning) {
                sRunning = false;
                if (sThread != null) sThread.interrupt();
            }
        }

        static boolean isRunning() {
            return sRunning;
        }
    }

    // ==================================================================
    //  sleep
    // ==================================================================

    static class CmdSleep implements Shell.Command {
        public String name() { return "sleep"; }
        public String desc() { return "等待若干秒（配合 ; 顺序执行用）"; }
        public String usage() {
            return "sleep <秒>\n"
                 + "\n"
                 + "例: settings put global adb_enabled 0 ; sleep 2 ; settings get global adb_enabled";
        }

        public String exec(String[] argv, Shell sh) {
            int sec = Shell.needInt(argv, 0, usage());
            if (sec < 0 || sec > 60) throw new Shell.CmdException("范围 0 ~ 60 秒");
            try {
                Thread.sleep(sec * 1000L);
            } catch (InterruptedException e) {
                return "（被打断）";
            }
            return "✔ 已等待 " + sec + " 秒";
        }
    }

    private CmdsMeta() {
    }
}
