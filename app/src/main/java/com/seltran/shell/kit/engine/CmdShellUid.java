package com.seltran.shell.kit.engine;

import android.content.Context;

/**
 * shelluid —— 走 app_process 起的服务端，以 **shell UID(2000)** 执行命令。
 *
 * ── 这到底是什么 ──
 *
 * 不是提权。权限完全来自**用户自己**跑的那条 adb 命令:
 *
 *     adb shell CLASSPATH=/data/local/tmp/seltran-server.dex \
 *          app_process /system/bin com.seltran.server.ServerMain
 *
 * app_process 能直接跑一个 Java 类，继承 adb shell 的 uid=2000 ——
 * 不在 zygote 沙箱里，不受 App 那些限制。scrcpy 的 server 就是这么
 * 起的，是公开标准的做法。
 *
 * 它和提权 exploit 的区别:
 *     提权     依赖漏洞、不需要用户授权、不可撤销、Google 会修补
 *     本机制   不依赖漏洞、必须用户主动授权、重启即失效、Google 知情并允许
 *
 * ── Binder 怎么过来的 ──
 *
 * shell 进程无法 addService，也不能有 ContentProvider，所以是它
 * **主动 call 本 App 的 ShellBridgeProvider**，在 extras 里 putBinder。
 * 方向是 shell → app，全程标准 Binder/AMS 路径，不需要 socket。
 *
 * 详见 ShellBridgeProvider 与 server/ServerMain.java。
 *
 * ── shell 不是 root ──
 *
 * 改 /system、改 SELinux 策略、读别的 App 私有数据 —— shell 同样做不到。
 * 能做的是「adb 能做的那些事」，范围比很多人以为的小。
 */
public final class CmdShellUid implements Shell.Command {

    public String name() { return "shelluid"; }

    public String desc() {
        return "★ 以 shell UID 执行：app_process + Binder 通道（需用户手动启动服务端）";
    }

    public String usage() { return usageText(); }

    /**
     * usage 文本的静态版本。
     *
     * 为什么需要：put / callN / call1 这些辅助方法是 static（它们只拼命令行、
     * 不碰实例状态），而 usage() 是 Command 接口的实例方法 —— 静态方法里直接
     * 调它会编译不过。缺参数时还是要给用法提示，所以把文本抽成静态的。
     */
    private static String usageText() {
        return "── 先把服务端跑起来（其余子命令都要它）──\n"
             + "shelluid deploy                  ★ 从本 APK 解出 dex+so 到 /data/local/tmp 并启动\n"
             + "shelluid server                  服务端状态：包内 dex / Binder / 设备侧文件 / 进程\n"
             + "shelluid stopserver              停掉服务端进程\n"
             + "\n"
             + "shelluid status                  连接状态 / 服务端 UID\n"
             + "shelluid caps                    ★ 逐项实测 shell 能做什么\n"
             + "shelluid id                      uid / groups / SELinux context\n"
             + "shelluid exec <命令>              以 shell 身份执行任意 sh 命令\n"
             + "                                 （输出过大时明确标注不完整）\n"
             + "shelluid log                     服务端审计日志（跑过什么）\n"
             + "\n"
             + "── 结构化操作（这些才是 App 自己做不到的）──\n"
             + "shelluid put <表> <键> <值>        写设置表（global/secure/system）\n"
             + "shelluid get <表> <键>             读设置表\n"
             + "shelluid grant <权限>              pm grant 给自己\n"
             + "shelluid revoke <权限>             pm revoke\n"
             + "shelluid appops <op> <allow|deny|default>\n"
             + "shelluid cmd <服务> <子命令…>       转发到 cmd\n"
             + "shelluid pm <enable|disable|clear> <包名>\n"
             + "shelluid wm <size|density> [值]     改分辨率 / 密度\n"
             + "\n"
             + "shelluid getprop <键>              读属性\n"
             + "shelluid diff <键>               ★ 双序对照 App 读 vs shell 读\n"
             + "shelluid read <文件>              读文件（两道闸：字符串规范化 + 服务端 canonical）\n"
             + "shelluid ls <目录>                列目录（同样两道闸，符号链接绕不过去）\n"
             + "shelluid dumpsys <服务> [参数…]     ★ shell 的 dumpsys 比 App 的详细\n"
             + "\n"
             + "── 隐藏 API（这条通道真正的优势）──\n"
             + "shelluid hidden                  ★ 实测本进程隐藏 API 限制是否生效\n"
             + "shelluid reflect <类> <方法>        以 shell 身份反射调静态方法\n"
             + "shelluid probe                    ★ 批量跑全部可探测目标\n"
             + "shelluid call1 <类> <方法> <类型> <值>   调静态单参方法\n"
             + "shelluid calln <类> <方法> <类型串> <值串>   ★ 任意个数参数\n"
             + "     值里的逗号写 \\, 反斜杠写 \\\\\n"
             + "     例: String,String a\\,b,c → 实参(\"a,b\", \"c\")\n"
             + "\n"
             + "── 静态字段（读字段无副作用）──\n"
             + "shelluid field <类> <字段>           读一个\n"
             + "shelluid fields [类名] [字段名]      ★ 批量读（可两级过滤）\n"
             + "shelluid fieldq <值>               ★ 反查：这个值叫什么\n"
             + "\n"
             + "── 隐藏嵌套类 ──\n"
             + "shelluid classes [类名过滤]        ★ 列举并实测能否加载\n"
             + "\n"
             + "── 两端对比 ──\n"
             + "shelluid cmp                     ★ 方法+字段，App 调 vs shell 调\n"
             + "\n"
             + "── 原生库（只读）──\n"
             + "shelluid lib                     ★ 扫库目录，看 SONAME / linker name\n"
             + "shelluid lib <so文件路径>         读 ELF 的 DT_SONAME / DT_NEEDED\n"
             + "shelluid libdeps <so> [目录…]    ★ 依赖能否加载（只读解析）\n"
             + "\n"
             + "── 终端控制 1/3：PTY 交互式会话 ──\n"
             + "shelluid tty open [命令]          开会话（默认 sh），报告 PTY/PIPE\n"
             + "shelluid tty send <id> <文本>     写入（支持 \\n \\t \\x03 转义）\n"
             + "shelluid tty read [id]            读回输出（可省略 id 用 attach）\n"
             + "shelluid tty ctrl <id> c|d|z      Ctrl-C / D / Z\n"
             + "shelluid tty size <id> <行> <列>  TIOCSWINSZ + SIGWINCH\n"
             + "shelluid tty close <id>           关闭并回收\n"
             + "shelluid tty jobs                 列全部会话（= jobs）\n"
             + "\n"
             + "── 终端控制 2/3：长时进程管理 ──\n"
             + "shelluid spawn <命令...>          启动长时进程（PIPE 模式）\n"
             + "shelluid jobs                     列出会话 / 状态 / 时长 / fg-bg\n"
             + "shelluid wait <id> [毫秒]         等待结束，返回退出码\n"
             + "shelluid kill <id> [SIG]          发信号（TERM/KILL/INT/HUP…）\n"
             + "shelluid timeout <毫秒> <命令...> 超时自动 TERM → KILL\n"
             + "\n"
             + "── 终端控制 3/3：多会话与作业控制 ──\n"
             + "shelluid session                  会话概览 + PTY 可用性\n"
             + "shelluid cleanup                  ★ 清理全部会话（退出前/重连后）\n"
             + "shelluid attach <id>              设为默认会话（之后可省 id）\n"
             + "shelluid fg <id>                  前台作业标记\n"
             + "shelluid bg <id>                  后台作业标记\n"
             + "shelluid termcaps                 终端控制能力实测\n"
             + "\n"
             + "  ⚠ PTY 需要 /data/local/tmp/libseltran_pty.so；\n"
             + "    缺失时明确降级为 PIPE（isatty=0），绝不静默。\n"
             + "shelluid cmp methods            只比方法（82 个）\n"
             + "shelluid cmp fields             只比字段（3343 个）\n"
             + "                                例: ... int,int 3,4\n"
             + "shelluid probe1 [lo] [hi]          ★ 遍历取值，生成官方判定表\n"
             + "\n"
             + "── 启动服务端（必须你手动执行）──\n"
             + "  adb push seltran-server.dex /data/local/tmp/\n"
             + "  adb shell CLASSPATH=/data/local/tmp/seltran-server.dex \\\n"
             + "       app_process /system/bin com.seltran.server.ServerMain\n"
             + "\n"
             + "Android 11+ 也可以用无线调试配对，同样要你主动授权。\n"
             + "代码不会、也无法自己启动服务端 —— 这是设计如此。\n"
             + "\n"
             + "── 原理 ──\n"
             + "  app_process 由 adb shell 启动，继承 uid=2000。\n"
             + "  它 call 本 App 的 Provider，在 Bundle 里 putBinder(自己)。\n"
             + "  Bundle.putBinder 是**公开 API**（API 18+），已核对源码无 @hide。\n"
             + "\n"
             + "── 边界 ──\n"
             + "  shell 不是 root。以下同样做不到:\n"
             + "    改 /system（只读挂载）\n"
             + "    改 SELinux 策略\n"
             + "    读别的 App 的私有数据\n"
             + "\n"
             + "未连上时所有子命令会提示先启动服务端，不会静默失败。\n"
             + "若曾连上又断开（服务端被 restart / 设备重启）：原进程的\n"
             + "PTY 与 setsid 子进程可能成孤儿。重新 up 后跑 shelluid cleanup\n"
             + "只清当前进程；设备侧残留请用 tools/adb_wireless.sh status 确认。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        // ★ 这三条必须在「未连上」判断**之前**处理：
        //   deploy 的目的就是把服务端拉起来，server/stopserver 是查状态与收尾。
        //   如果跟着走 notConnected()，最需要它们的时候（还没连上）反而全被拒。
        if ("deploy".equals(sub)) {
            return com.seltran.shell.ShellUidServer.deploy(sh.context()).render();
        }
        if ("stopserver".equals(sub)) {
            com.seltran.shell.ShellUidServer.Step s = com.seltran.shell.ShellUidServer.stop();
            return (s.getOk() ? "✔ " : "✘ ") + s.getLabel() + ": " + s.getDetail();
        }
        if ("serverlog".equals(sub)) {
            return com.seltran.shell.ShellUidServer.tailLog(
                    argv.length > 1 ? Integer.parseInt(argv[1].trim()) : 25);
        }
        if ("server".equals(sub)) {
            StringBuilder sb = new StringBuilder();
            for (com.seltran.shell.ShellUidServer.Step s
                    : com.seltran.shell.ShellUidServer.status(sh.context())) {
                sb.append(s.getOk() ? "✔ " : "✘ ").append(s.getLabel());
                if (!s.getDetail().isEmpty()) sb.append("  ").append(s.getDetail());
                sb.append('\n');
            }
            return sb.toString();
        }
        if (ShellBridgeProvider.get() == null) {
            return notConnected();
        }
        switch (sub) {
            case "status":
                return status();
            case "id":
                return run("id ; echo --- ; getenforce 2>/dev/null || echo getenforce不可用");
            case "exec": {
                StringBuilder cmd = new StringBuilder();
                for (int i = 1; i < argv.length; i++) {
                    if (i > 1) cmd.append(' ');
                    cmd.append(argv[i]);
                }
                if (cmd.length() == 0) {
                    throw new Shell.CmdException("缺命令，例: shelluid exec ls /data/local/tmp");
                }
                // RAW-CMD: exec 本来就是「执行任意 sh 命令」，不做字面化
                return run(cmd.toString());
            }
            case "getprop":
                return run("getprop " + shQuote(Shell.need(argv, 1, usage())));
            case "get":
                return run("settings get " + shQuote(Shell.need(argv, 1, usage()))
                        + " " + shQuote(Shell.need(argv, 2, usage())));
            case "put":
                return put(argv);
            case "grant":
                return permOp(sh.context(), "grant", Shell.need(argv, 1, usage()));
            case "revoke":
                return permOp(sh.context(), "revoke", Shell.need(argv, 1, usage()));
            case "appops":
                return run("appops set " + shQuote(sh.context().getPackageName()) + " "
                        + shQuote(Shell.need(argv, 1, usage())) + " "
                        + shQuote(Shell.need(argv, 2, usage())));
            case "cmd": {
                StringBuilder c = new StringBuilder("cmd");
                for (int i = 1; i < argv.length; i++) {
                    c.append(' ').append(argv[i]);
                }
                if (argv.length < 3) {
                    throw new Shell.CmdException("用法: shelluid cmd <服务> <子命令…>");
                }
                // RAW-CMD: cmd 是显式转发给目标服务的子命令，按原样
                return run(c.toString());
            }
            case "pm": {
                String op = Shell.need(argv, 1, usage());
                String pkg = Shell.need(argv, 2, usage());
                if (!"enable".equals(op) && !"disable".equals(op) && !"clear".equals(op)) {
                    throw new Shell.CmdException("pm 只支持 enable / disable / clear");
                }
                return run("pm " + shQuote(op) + " " + shQuote(pkg));
            }
            case "wm": {
                String what = Shell.need(argv, 1, usage());
                if (!"size".equals(what) && !"density".equals(what)) {
                    throw new Shell.CmdException("wm 只支持 size / density");
                }
                return argv.length > 2
                        ? run("wm " + shQuote(what) + " " + shQuote(argv[2]))
                        : run("wm " + shQuote(what));
            }
            case "read":
                return readFile(Shell.need(argv, 1, usage()));
            case "hidden":
                return hidden();
            case "probe":
                return probe();
            case "call1":
                return call1(argv);
            case "calln":
                return callN(argv);
            case "field":
                return field(Shell.need(argv, 1, usage()),
                        Shell.need(argv, 2, usage()));
            case "fields":
                return fields(argv.length > 1 ? argv[1] : "",
                        argv.length > 2 ? argv[2] : "");
            case "fieldq":
                return fieldq(Shell.need(argv, 1, usage()));
            case "classes":
                return classes(argv.length > 1 ? argv[1] : "");
            case "cmp":
                return cmp(argv.length > 1 ? argv[1] : "both");
            case "lib":
                return libInfo(argv.length > 1 ? argv[1] : "");
            case "libdeps": {
                String path = Shell.need(argv, 1, usage());
                String[] dirs = new String[Math.max(0, argv.length - 2)];
                for (int i = 2; i < argv.length; i++) dirs[i - 2] = argv[i];
                return ShellBridgeProvider.libDeps(path, dirs);
            }
            case "cleanup":
                // ★ 服务端退出不清理会话会留孤儿；SIGKILL 下 hook 不跑，
                //   这条是可靠的显式清理路径。
                return term("cleanup", new String[0]);
            // ── 终端控制（三阶段）──
            case "tty":
                return termOf(argv, true);
            case "spawn":
            case "jobs":
            case "wait":
            case "kill":
            case "timeout":
            case "session":
            case "attach":
            case "fg":
            case "bg":
                return termOf(argv, false);
            case "termcaps":
                return term("caps", new String[0]);
            case "probe1": {
                int lo = argv.length > 1 ? Integer.parseInt(Shell.need(argv, 1, usage())) : 0;
                int hi = argv.length > 2 ? Integer.parseInt(argv[2]) : 20;
                return probe1(lo, hi);
            }
            case "reflect":
                return reflect(Shell.need(argv, 1, usage()),
                        Shell.need(argv, 2, usage()));
            case "ls":
                return listDir(Shell.need(argv, 1, usage()));
            case "dumpsys": {
                String svc = Shell.need(argv, 1, usage());
                String rest = "";
                for (int i = 2; i < argv.length; i++) {
                    rest += " " + argv[i];
                }
                // RAW-CMD: rest 是用户显式给的额外参数/管道，按原样转发
                return run("dumpsys " + shQuote(svc) + rest);
            }
            case "log":
                return serverLog();
            case "caps":
                return caps();
            case "diff":
                return diff(sh, Shell.need(argv, 1, usage()));
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    private static String notConnected() {
        int drops = ShellBridgeProvider.drops();
        StringBuilder sb = new StringBuilder();
        sb.append("✘ 未连上 shell 服务端。\n");
        if (drops > 0) {
            sb.append("\n  注意: 之前连上过 ").append(drops)
              .append(" 次又断了 —— 服务端进程已退出（adb 断开或重启），\n");
            sb.append("  需要重新执行启动命令。\n");
        }
        sb.append("\n"
             + "这条通道的权限**完全来自你自己执行 adb 命令** —— 所以必须由你启动:\n"
             + "\n"
             + "  adb push seltran-server.dex /data/local/tmp/\n"
             + "  adb shell CLASSPATH=/data/local/tmp/seltran-server.dex \\\n"
             + "       app_process /system/bin com.seltran.server.ServerMain\n"
             + "\n"
             + "服务端起来后会主动 call 本 App 投递 Binder，这边自动接上。\n"
             + "（服务端会重试若干次，所以先开 App 或先起服务都行。）\n"
             + "\n"
             + "注意: 代码无法自己启动它 —— 需要 adb 授权，这是设计如此，不是缺陷。");
        return sb.toString();
    }

    private static String status() {
        StringBuilder sb = new StringBuilder();
        // ★ 身份判定唯一来源是服务端 PING 的第二个字段。
        //   旧实现 App 自己按 uid == 2000 重算一份，和服务端那份可能分歧。
        String[] p = ShellBridgeProvider.ping();
        // ★ ping 失败（未连上 / Binder 调用异常）时 p == null。
        //   旧实现无论 p 是否为 null 都硬写「已连接 ✔」并展示 uid=-1，
        //   状态命令自己撒谎 —— 用户看到 ✔ 就不会去查启动脚本。
        boolean connected = p != null && p.length >= 2;
        int drops = ShellBridgeProvider.drops();
        sb.append("── shell 通道状态 ──\n\n");
        sb.append("  通道状态        ")
          .append(connected ? "已连接 ✔" : "未连上 ✘").append('\n');
        if (connected) {
            int uid = parseIntOr(p[0], ShellBridgeProvider.serverUid());
            String identity = p[1];
            sb.append("  服务端 UID      ").append(uid)
              .append("  （服务端判定: ").append(identity);
            if ("other".equals(identity)) {
                sb.append("，权限可能不够");
            }
            sb.append("）\n");
        } else {
            sb.append("  服务端 UID      （取不到实时值）\n");
            sb.append("  服务端判定      （取不到实时值）\n");
        }
        sb.append("  本 App UID      ").append(android.os.Process.myUid()).append('\n');
        sb.append("  协议版本        ").append(ShellBridgeProvider.PROTOCOL_VERSION)
          .append(connected ? "" : "（本地常量，非握手结果）");
        if (connected) {
            String info = ShellBridgeProvider.serverInfo();
            if (info != null && !info.isEmpty()) {
                sb.append("  （服务端: ").append(info).append("）");
            }
        }
        sb.append('\n');
        sb.append('\n');
        if (drops > 0) {
            sb.append("  曾断开          ").append(drops).append(" 次\n");
        }
        if (!connected) {
            sb.append("\n  ⚠ 上面只列本地常量：UID / 判定 / 服务端自述都取不到实时值，\n");
            sb.append("    **别把协议版本当成握手已通过**。\n");
            sb.append("    这条通道必须由你手动执行 adb 启动命令。\n");
        }
        sb.append("  通道类型        Binder（ContentProvider 投递，无 socket）\n");
        sb.append("  传递方式        Bundle.putBinder —— 公开 API，已核对无 @hide\n");
        return sb.toString();
    }

    /** 只做字符串→int 的容错转换，不是身份判定。 */
    private static int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /** 对比「App 自己读」和「经 shell 读」的结果。 */
    /**
     * 同一个键，两种身份读 —— **双序对照**。
     *
     * ── 修的是什么 ──
     *
     * 之前这里只做两次串行的读：App 先读、再发 Binder 让 shell 读，
     * 然后直接比字符串。而 cmp 的说明一直把本命令推荐成
     * 「精确对照」，还声称两端在同一时刻各读一次 —— **都不成立**：
     *
     *   ① 两次是串行的，中间隔了一次 Binder 往返，值可能在这期间变；
     *      固定顺序还会让「谁先谁后」和「身份差异」混淆。
     *   ② run() 连不上时返回的是一大段「✘ 未连上 shell 服务端…」，
     *      .trim() 之后被**当成 shell 读到的值**显示，判成「不一样」。
     *   ③ App 侧返回 null（键不存在 / 无 @Readable）或抛异常，
     *      同样被判成「不一样」—— 那是读不到，不是身份差异。
     *
     * 现在读两轮、顺序反过来（AB / BA），并把「不可判定」单列。
     */
    private static String diff(Shell sh, String key) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 同一个键，两种身份读（双序对照）──\n\n");

        // 轮 1: App 先 / shell 后
        String a1 = readMine(sh, key);
        String b1 = readTheirs(key);
        // 轮 2: shell 先 / App 后
        String b2 = readTheirs(key);
        String a2 = readMine(sh, key);

        sb.append("  轮 1  App 先  ").append(show(a1)).append('\n');
        sb.append("        shell 后 ").append(show(b1)).append('\n');
        sb.append("  轮 2  shell 先 ").append(show(b2)).append('\n');
        sb.append("        App 后  ").append(show(a2)).append('\n');
        sb.append('\n');

        int code = diffCode(a1, b1, b2, a2);
        switch (code) {
            case 1:
                sb.append("  两轮都一致 —— 这个键对两种身份返回同一个值。\n");
                break;
            case 2:
                sb.append("  ★ 两轮都不同，且各自两次读稳定 —— **稳定差异**。\n");
                sb.append("    更可能是服务端按调用者身份返回不同内容。\n\n");
                sb.append("  最典型的例子是 android_id: Android 8+ 起普通 App\n");
                sb.append("  拿到的是自己专属的 SSAID，只有系统进程/shell 才\n");
                sb.append("  拿得到设备级值。见 ssaid 命令。\n");
                sb.append("  ⚠ 仍不是 UID 差异的严格证明：两次采样无法排除\n");
                sb.append("    由初始化时机 / 进程内缓存造成的稳定分歧。\n");
                break;
            case 3:
                sb.append("  ⚠ 两轮结论不一致，或某一侧自己两次读就不同。\n");
                sb.append("    这是**时序波动**，不能据此断定身份差异。\n");
                sb.append("    可能值在两次采样之间变了，或读取本身不稳定。\n");
                break;
            default:
                sb.append("  ✘ **不可判定**：至少有一次读取没成功。\n");
                sb.append("    显示为「不可判定」的那次是 null（状态带外），\n");
                sb.append("    不是某个以 ✘ 开头的字符串 —— 值本身可以任意。\n");
                sb.append("    App 读不到常见于键不存在或没有 @Readable；\n");
                sb.append("    shell 侧连不上、命令报错同样不算值。\n");
                sb.append("    这些都不能当成「两边结果不一样」。\n");
                break;
        }
        sb.append("\n  试: shelluid diff android_id");
        return sb.toString();
    }

    private static String show(String v) {
        if (v == null) return "（不可判定：某侧读取失败或输出不可信）";
        return v.length() > 80 ? v.substring(0, 80) + "…" : v;
    }

    /**
     * App 侧读一次。**null 表示不可判定**（键不存在 / 无 @Readable / 异常），
     * 绝不用某个字符串前缀来编码状态 —— 值本身可以是任何字符。
     */
    private static String readMine(Shell sh, String key) {
        try {
            return android.provider.Settings.Secure.getString(
                    sh.context().getContentResolver(), key);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 一段 exec 输出能不能当「值」用。
     *
     * ★ 只用于**结构化读取**（diff / put 的写回读），不用于 exec 本身：
     *   exec 是原样展示，用户自己看得懂；但 `echo "✘ test"` 这种正常
     *   输出若经本函数会被误判。这个误判在结构化读取里不会发生，
     *   `settings get` 不会输出这些前缀。
     *
     * 「输出不完整」是服务端 Capped / CmdOutput 截断时追加的提示 ——
     * 它说明结果**只是一部分**，绝不能被当成完整值参与比较。
     *
     * ★ 现在的定位是**兜底**：diff / put 已改走结构化读取，由服务端给的
     *   trust 整数权威判定（trust != 0 直接拒绝）。本函数只在 trust=0
     *   时挡住 `settings` 命令自身的错误输出。之所以仍补齐服务端文案，
     *   是为了防「哪天有人改回 EXEC(1)」时立刻静默出错。
     *
     * ★ 不再判 `v.startsWith("✘")` —— 那会把**以 ✘ 开头的合法值**
     *   误判成不可用（第 48 项当场复现）。服务端提示有自己的标记，
     *   不需要借 ✘ 这个通用符号。
     *
     * ★ 这张清单以前是手工维护的：过去 8 轮服务端加了 `[超时] 超过…`、
     *   「结果不完整 / 超时后读线程仍未结束」、`@@TRUNCATED@@`、
     *   「命令未能启动」，**一次都没同步**，于是 `diff` 把
     *   `[超时] 超过 15000ms 未结束` 当成 shell 读到的值、报「两边不一样」。
     *   现在第 46 项校验会从服务端源码自动提取所有 note()/TAIL 文案
     *   逐条喂给本函数真跑，漏一条就报错 —— 不再靠人记得同步。
     */
    private static boolean outputUsable(String s) {
        if (s == null) {
            return false;
        }
        String v = s.trim();
        if (v.isEmpty()) {
            return false;
        }
        if (v.contains("输出不完整") || v.contains("未连上 shell 服务端")
                || v.contains("结果不完整")
                || v.contains("超时后读线程仍未结束")
                || v.contains("[超时]")
                || v.contains("已终止 sh")
                || v.contains("命令未能启动")
                || v.contains("这不是超时")
                || v.contains("服务端判定: 本次输出不可当值用")
                || v.contains("@@TRUNCATED@@")) {
            return false;
        }
        return !v.startsWith("Permission denial")
                && !v.startsWith("Error")
                && !v.startsWith("Exception")
                && !v.contains("cmd: Can't find service");
    }

    /**
     * ★ 结构化结果载体：trust 是**带外**的权威状态，text 是原始输出。
     *
     * ── 发现：第 46/47 项把判定权交回服务端，这里却又压回带内信号 ──
     * 旧 `readStructuredOptional()` 返回 String，不可信时返回
     * `"✘ 服务端判定…"`，可信时返回真实文本。下游全部靠
     * `startsWith("✘")` 猜 —— 这跟被批判了几十轮的「靠猜中文提示」
     * 是同一个病，只换了个符号。
     *
     * 真实可复现的误判：`settings put secure foo '✘hello'` 完全合法，
     * 于是 `shelluid diff foo` 里 shell 侧读到一个**真实值** `✘hello`，
     * 却被 `readStructured` / `outputUsable` / `diffCode` 三处依次判成
     * 「不可判定」。而服务端明明给了 `trust=0`。
     *
     * 现在 trust 全程是 int：下游用 `rr.trust != 0`，绝不看 text 前缀。
     * 「不可判定」在值通道里用 **null** 表示（diffCode/recheckCode 认
     * null），不再编码进字符串。
     */
    static final class ReadResult {
        final int trust;
        final String text;
        ReadResult(int trust, String text) {
            this.trust = trust;
            this.text = text == null ? "" : text;
        }
        boolean usable() { return trust == 0; }
        /** 只用于**展示**：把不可信原因拼成人能看的一行。 */
        String display() {
            if (usable()) {
                return text;
            }
            return "✘ 服务端判定不可信（trust=" + trust + "）: "
                    + clip(text.replace("\n", " "));
        }
    }

    /**
     * ★ 展示类结构化读取：trust 来自服务端，**空输出是合法结果**。
     *
     * 和 readStructured 的区别只有一个：后者读的是「值」，空输出意味着
     * 读不到（settings get 无此键）；而 `pm grant` 成功就是无输出、
     * `pm dump | grep` 无匹配也是正常空串。若把这两类命令塞进
     * readStructured，outputUsable("") 会把**成功**误标成不可用。
     */
    private static ReadResult readStructuredOptional(String cmd) {
        String[] r = ShellBridgeProvider.transactStructured(cmd);
        if (r == null || r.length < 2) {
            return new ReadResult(3, "未连上 shell 服务端，或 Binder 调用失败");
        }
        // ★ 解析不了一律按最不可信（3）处理，绝不当成 trust=0
        int trust = parseIntOr(r[0], 3);
        return new ReadResult(trust, r[1] == null ? "" : r[1].trim());
    }

    /**
     * ★ 安全读 / 列目录：App 只发路径，真实路径由服务端 canonical 解析。
     * 和 readStructuredOptional 同一个 ReadResult，判定入口只有这一处。
     */
    private static ReadResult readSafe(String path, boolean list) {
        String[] r = ShellBridgeProvider.safeRead(path, list);
        if (r == null || r.length < 2) {
            return new ReadResult(3, "未连上 shell 服务端，或 Binder 调用失败");
        }
        return new ReadResult(parseIntOr(r[0], 3),
                r[1] == null ? "" : r[1].trim());
    }

    /**
     * 「值」通道：返回可信值，或 **null** 表示不可判定。
     * 判定完全靠 rr.trust，不再看 text 的任何前缀。
     */
    private static String readStructured(String cmd) {
        ReadResult rr = readStructuredOptional(cmd);
        if (!rr.usable()) {
            return null;
        }
        // trust=0 时仍走一层兜底：挡 settings 命令自身的错误输出。
        // 空输出在这条「值」通道里仍然是不可用（键不存在）。
        if (!outputUsable(rr.text)) {
            return null;
        }
        return rr.text;
    }

    /** shell 侧读一次。判定来自服务端 trust，不靠猜中文提示。 */
    private static String readTheirs(String key) {
        return readStructured("settings get secure " + shQuote(key));
    }

    /**
     * 双序对照判定（纯函数，便于真编译验证）：
     *   0=不可判定  1=两轮都一致  2=稳定差异  3=时序波动/不稳定
     *
     * a1/b1 是轮 1（App 先、shell 后），b2/a2 是轮 2（shell 先、App 后）。
     * ★ null 表示那次读取不可判定。曾经理所当然地用 `✘` 开头编码这个状态，
     *   但值是任意字符串 —— 以 ✘ 开头的合法值会被误判。状态必须带外。
     *
     * 「两轮都不同」还不够：必须 App 自己两次读一致、shell 自己两次读
     * 也一致，才配叫稳定差异。否则只是值在动。
     */
    private static int diffCode(String a1, String b1, String b2, String a2) {
        String[] v = {a1, b1, b2, a2};
        for (String x : v) {
            if (x == null) {
                return 0;
            }
        }
        boolean r1 = norm(a1).equals(norm(b1));
        boolean r2 = norm(b2).equals(norm(a2));
        if (r1 && r2) {
            return 1;
        }
        boolean aStable = norm(a1).equals(norm(a2));
        boolean bStable = norm(b1).equals(norm(b2));
        if (!r1 && !r2 && aStable && bStable) {
            return 2;
        }
        return 3;
    }

    private static String run(String cmd) {
        String r = ShellBridgeProvider.transact(cmd);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    // ==================================================================
    //  结构化操作 —— 这些才是「App 自己做不到」的部分
    // ==================================================================

    /** 写设置表。App 直接写 Secure/Global 必被拒，经 shell 可以。 */
    private static String put(String[] argv) {
        String table = Shell.need(argv, 1, usageText());
        String key = Shell.need(argv, 2, usageText());
        String val = Shell.need(argv, 3, usageText());
        if (!"global".equals(table) && !"secure".equals(table) && !"system".equals(table)) {
            throw new Shell.CmdException("表只能是 global / secure / system");
        }
        String r = run("settings put " + shQuote(table) + " "
                + shQuote(key) + " " + shQuote(val));
        // ★ 写回读是「当值用」，必须走结构化读取拿服务端 trust；
        //   null 表示不可判定，绝不用某个字符串前缀编码状态。
        String backRaw = readStructured("settings get " + shQuote(table)
                + " " + shQuote(key));
        StringBuilder sb = new StringBuilder();
        sb.append("写入: ").append(table).append(" / ").append(key)
          .append(" = ").append(val).append('\n');

        // ★ 原来直接 .trim() 就比：连不上时的「✘ 调用失败…」、
        //   Capped 的截断提示、Permission denial 全被当成读回的**值**，
        //   然后误报「被系统覆盖了」。跟 diff 上一轮踩的是同一个坑。
        if (!outputUsable(backRaw)) {
            sb.append("写回读: ✘ 没拿到可信输出，无法判断是否写入成功。\n");
            sb.append("\n  ⚠ 这不代表写入失败，也不代表被系统覆盖 ——\n");
            sb.append("    只说明这次读回不可信（未连接 / 命令报错 / 输出被截断）。\n");
            sb.append("    原始: ").append(clip(
                    backRaw == null ? "（null）" : backRaw.trim())).append('\n');
        } else {
            String back = backRaw.trim();
            sb.append("写回读: ").append(back).append('\n');
            if (!val.equals(back)) {
                sb.append("\n  ⚠ 读回值和写入值不一致 —— 通常意味着被系统覆盖了。\n");
            }
        }
        sb.append("\n原始输出:\n").append(r);
        return sb.toString();
    }

    /**
     * pm grant / revoke。
     *
     * 只能授 **runtime 权限**（dangerous 档）。signature 级权限它同样
     * 授不了 —— 这不是实现问题，是 PackageManager 本身的分级。
     * 所以别指望靠它拿到 WRITE_SECURE_SETTINGS。
     */
    private static String permOp(Context ctx, String op, String perm) {
        String pkg = ctx.getPackageName();
        // ★ 旧实现两处都走 run()（EXEC=1），把结果塞进「结果:」「核对:」
        //   这种带语义主张的标题下。第 46 项修了 diff/put，这里**漏了**：
        //   `pm dump … | grep` 超时/截断时，`[超时] 超过 15000ms 未结束`
        //   会被当成权限确认打印出来。现在两处都走 EXEC2 拿服务端 trust。
        ReadResult r = readStructuredOptional("pm " + shQuote(op) + " "
                + shQuote(pkg) + " " + shQuote(perm));
        ReadResult check = readStructuredOptional("pm dump " + shQuote(pkg)
                + " 2>/dev/null | grep -i " + shQuote(perm) + " | head -3");
        StringBuilder sb = new StringBuilder();
        sb.append("pm ").append(op).append(' ').append(pkg).append(' ')
          .append(perm).append("\n\n");
        // 空输出是 pm grant 的正常结果，明确说出来，别让人以为没执行。
        sb.append("命令输出（原样）:\n")
          .append(r.text.isEmpty() ? "（无输出）" : r.text).append("\n");
        // ★ 判定只看 trust(int)，不看 text 前缀 —— 带内信号已消灭。
        if (!r.usable()) {
            sb.append("\n  ⚠ 上面这段不是命令结果，是服务端判定不可信"
                    + "（trust=" + r.trust + "）。\n");
        }
        if (!check.usable()) {
            sb.append("\npm dump 核对: ").append(check.display()).append("\n");
            sb.append("  ⚠ 核对未完成，**不能**据此判断权限有没有授予。\n");
        } else if (!check.text.isEmpty()) {
            sb.append("\npm dump 片段（原样，仅供核对）:\n")
              .append(check.text).append("\n");
        } else {
            sb.append("\npm dump 中没有匹配到该权限"
                    + "（不代表授予失败，dangerous 权限可能不出现在这里）。\n");
        }
        sb.append("\n  注意: pm grant 只对 runtime（dangerous）权限有效。\n");
        sb.append("  signature 级权限授不了 —— 那是 PackageManager 的分级，\n");
        sb.append("  不是这条通道的限制。\n");
        return sb.toString();
    }

    // ==================================================================
    //  路径白名单 —— 必须先规范化再比对
    // ==================================================================

    private static final String[] SAFE_PREFIXES = {"/data/local/tmp", "/sdcard"};

    /**
     * 把参数变成**单个字面 shell 单词**（POSIX 单引号引用）。
     *
     * ── 为什么必须有 ──
     *
     * 结构化子命令曾经是 `run("cat " + path)` 这样拼进 `sh -c`
     * （read/ls 现已改走服务端 java.io 直读，见 readFile）。
     * 路径白名单当时只做了「规范化 + 前缀比对」—— 而
     *
     *     /data/local/tmp/x; cat /system/build.prop
     *
     * 规范化后**前缀仍然合法**，于是 sh 会执行两条命令，白名单形同虚设。
     * 项目自己声明「不能变成任意文件读取」，这个承诺被绕过了。
     * （不是提权：本来就是 shell 权限；破损的是自家声称的边界。）
     *
     * 同类问题还有：`put` 的值含 `;` 会被当成额外命令、含空格会被拆成
     * 多个 token 导致值被静默截断。参数必须字面化，不能让 sh 解释。
     *
     * 单引号内所有字符都是字面量；内部单引号用 `'\''` 断开再接上。
     * 纯函数，校验器会提取它真编译、并真跑 sh 验证注入被挡住。
     */
    static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /**
     * 规范化路径。
     *
     * 为什么必须做: 只比对字符串前缀是**不够**的。
     *
     *     /data/local/tmp/../../system/build.prop
     *         ↑ 前缀匹配通过，但实际落到 /system/build.prop
     *
     * 而 /system/build.prop 是 0644 全局可读 —— shell 读得到。
     * 也就是说光靠 startsWith 这个白名单等于没设。
     *
     * 这里手工解析 "." 和 ".."（file.getCanonicalPath 要真访问文件系统，
     * 对不存在的路径反而不可用，所以自己算）。
     */
    static String normalize(String path) {
        if (path == null) {
            return null;
        }
        // 先把反斜杠统一，再按 / 切
        String[] parts = path.replace('\\', '/').split("/");
        java.util.Deque<String> stack = new java.util.ArrayDeque<String>();
        boolean absolute = path.startsWith("/");
        for (String seg : parts) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                if (!stack.isEmpty() && !"..".equals(stack.peekLast())) {
                    stack.removeLast();
                } else if (!absolute) {
                    stack.addLast("..");     // 相对路径保留前导 ..
                }
                // 绝对路径下根目录的 .. 直接丢弃（/.. == /）
                continue;
            }
            stack.addLast(seg);
        }
        StringBuilder sb = new StringBuilder();
        if (absolute) {
            sb.append('/');
        }
        java.util.Iterator<String> it = stack.iterator();
        while (it.hasNext()) {
            sb.append(it.next());
            if (it.hasNext()) {
                sb.append('/');
            }
        }
        return sb.toString();
    }

    /** 规范化后判断是否落在白名单内。 */
    static boolean isSafe(String path) {
        String n = normalize(path);
        if (n == null) {
            return false;
        }
        for (String p : SAFE_PREFIXES) {
            if (n.equals(p) || n.startsWith(p + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 读文件。★ 两道闸，防的是**不同**东西，不是同一判定写两遍：
     *
     *   ① App 端 isSafe()  —— 字符串层：挡 `..` 穿越、边界绕过、
     *                          以及夹带 shell 元字符
     *   ② 服务端 resolveSafe() —— 真实文件系统层：canonical 解析符号链接
     *
     * 少了 ②，一条 `ln -s /system/build.prop /data/local/tmp/x` 就能让
     * 字符串完全合法的路径读到白名单外。App 看不到设备上的软链，只有
     * 服务端能判。命令也不再拼 `cat` 给 sh —— 服务端用 java.io 直读，
     * 元字符天然是字面量。
     */
    private static String readFile(String path) {
        if (!isSafe(path)) {
            return reject(path);
        }
        ReadResult r = readSafe(path, false);
        return r.usable() ? r.text : r.display();
    }

    /** 列目录。和 read 一样两道闸。 */
    private static String listDir(String dir) {
        if (!isSafe(dir)) {
            return reject(dir);
        }
        ReadResult r = readSafe(dir, true);
        return r.usable() ? r.text : r.display();
    }

    private static String reject(String path) {
        return "✘ 只允许访问 /data/local/tmp 和 /sdcard 下的路径。\n"
             + "\n"
             + "  请求: " + path + "\n"
             + "  规范化后: " + normalize(path) + "\n"
             + "\n"
             + "  注意: 这里会先规范化再比对，所以\n"
             + "  /data/local/tmp/../../system/build.prop\n"
             + "  这类路径同样会被拒 —— 光比对字符串前缀是拦不住的。\n"
             + "\n"
             + "  通过的路径不再拼进 sh 命令：服务端用 java.io 直读，\n"
             + "  所以 /data/local/tmp/x; cat /system/build.prop 这类\n"
             + "  夹带元字符的写法天然只是字面文件名。\n"
             + "\n"
             + "  ★ 还有第二道闸：服务端会把路径和每个白名单目录都\n"
             + "    canonical 化后比对，符号链接指向白名单外会被拒。\n"
             + "    例如 ln -s /system/build.prop /data/local/tmp/x，\n"
             + "    字符串完全合法，但真实路径在白名单外 —— 光靠字符串\n"
             + "    规范化拦不住。两道闸防的是不同东西。\n"
             + "\n"
             + "  理由: 这条通道权限不小，不能变成任意文件读取。\n"
             + "  （顺带: shell 也读不到别的 App 的私有数据 /data/data/...）";
    }

    // ==================================================================
    //  隐藏 API —— 这条通道的真正优势
    // ==================================================================

    private static String hidden() {
        String r = ShellBridgeProvider.raw(7);
        if (r == null) {
            return notConnected();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(r);
        sb.append("\n\n── 和 App 端的对比 ──\n\n");
        sb.append("  App 进程（uid=").append(android.os.Process.myUid()).append("）:\n");
        sb.append("    受隐藏 API 限制，反射 @hide 方法要先用\n");
        sb.append("    setHiddenApiExemptions 豁免，而 Android 14+ 上这招\n");
        sb.append("    可能静默失效 —— 详见 hidden 命令。\n\n");
        sb.append("  本服务端进程（app_process 起的）:\n");
        sb.append("    不是 zygote fork 的应用进程，那层检查不适用。\n\n");
        sb.append("  用 `shelluid hidden` 实测有几个成功，就知道是不是真的。\n");
        sb.append("  不要只看这里写的说明。");
        return sb.toString();
    }

    // ==================================================================
    //  两端对比 —— 这条通道价值的直接证明
    // ==================================================================

    /**
     * 同一批方法，分别在 App 进程和 shell 进程各跑一遍，对比结果。
     *
     * ── 为什么这是最有说服力的一条 ──
     *
     * 前面所有命令都在说"shell 能做什么"，但那是**单方面的陈述**。
     * cmp 是**对照实验**: 同一个方法、同一台机器各跑一遍，
     * 一个进程失败了另一个成功了 —— 差异只能来自进程身份。
     * ⚠ 批量结果与 App 本地调用并非同一时刻，值差异另有即时复核。
     *
     * ── 为什么 App 端不持有目标表 ──
     *
     * 目标列表从服务端的 probeRaw 结果里解析出来，App 端照着跑同一批。
     * 这样**只有服务端一张表**，不会出现"两份清单对不上"的漂移 ——
     * 本项目已经因为同一份数据写两遍踩过五次。
     */
    private static String cmp(String what) {
        if (!"both".equals(what) && !"methods".equals(what)
                && !"fields".equals(what)) {
            throw new Shell.CmdException("what 只能是 methods / fields / both");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 两端对比：App 进程 vs shell 进程 ──\n\n");
        sb.append("  同一批目标、同一台机器各跑一遍。\n");
        sb.append("  一个失败另一个成功 —— 差异只能来自进程身份。\n");
        sb.append("  ⚠ 批量结果与 App 本地调用**不是同一时刻**；值差异会\n");
        sb.append("    额外做即时复核，别直接当成 UID 证据。\n\n");

        if (!"fields".equals(what)) {
            String raw = ShellBridgeProvider.probeRaw();
            if (raw == null) {
                return notConnected();
            }
            sb.append(compareBatch("方法", parseBatch(raw.split("\n")), false));
        }
        if (!"methods".equals(what)) {
            String raw = ShellBridgeProvider.fieldsRaw();
            if (raw == null) {
                return notConnected();
            }
            sb.append(compareBatch("字段", parseBatch(raw.split("\n")), true));
        }

        sb.append("\n── 注意 ──\n\n");
        sb.append("  cmp 比两件事：**能不能调到**（API 可见性），以及\n");
        sb.append("  两端都成功时**返回的值**。值不同的候选会再做一次即时复核，\n");
        sb.append("  把「稳定差异」和「只是时刻不同」分开，详见各批统计。\n");
        sb.append("  单键双序对照用 `shelluid diff <键>`（同样不声称严格证明）。\n");
        return sb.toString();
    }

    /**
     * 从服务端原始结果里分出行和截断信息。
     *
     * ── 为什么必须检测截断 ──
     *
     * cmp 的统计是**按收到的行数**算的。若服务端因体积上限截断了，
     * 统计出来的 "只有 shell 能调 N 个" 就是错的，而且看不出来 ——
     * 这正是本项目反复在防的"静默给出错误结论"。
     */
    private static final class Batch {
        final java.util.List<String[]> rows = new java.util.ArrayList<>();
        boolean truncated;
        int total;
        int sent;
    }

    private static Batch parseBatch(String[] lines) {
        Batch b = new Batch();
        for (String line : lines) {
            if (line.startsWith("@@TRUNCATED@@")) {
                String[] f = line.split("[|]", 3);
                b.truncated = true;
                if (f.length >= 3) {
                    try {
                        b.total = Integer.parseInt(f[1]);
                        b.sent = Integer.parseInt(f[2]);
                    } catch (NumberFormatException ignored) {
                        // 保留 truncated 标记即可
                    }
                }
                continue;
            }
            String[] f = line.split("[|]", 4);
            if (f.length >= 4) {
                b.rows.add(f);
            }
        }
        return b;
    }

    /**
     * 二次复核上限。每复核一条要发 1 次 Binder + 1 次本地反射，
     * 3343 个字段里若有大量波动值，不设上限会把 Binder 事务和主线程拖死。
     * 复核是**抽样**不是全量，输出里必须写明这一点。
     */
    private static final int MAX_RECHECK = 8;

    /** 对比一批结果。isField 决定本地用读字段还是调方法。 */
    private static String compareBatch(String label, Batch b, boolean isField) {
        int bothSame = 0;
        int bothDiff = 0;
        int stableDiff = 0;
        int transientDiff = 0;
        int unknownDiff = 0;
        int rechecked = 0;
        int onlyShell = 0;
        int onlyApp = 0;
        int neither = 0;
        java.util.Map<String, Integer> why = new java.util.LinkedHashMap<>();
        StringBuilder detail = new StringBuilder();
        StringBuilder diffDetail = new StringBuilder();
        StringBuilder recheckDetail = new StringBuilder();

        for (String[] f : b.rows) {
            String cls = f[0];
            String member = f[1];
            boolean shellOk = "1".equals(f[2]);
            String shellVal = f[3];

            LocalValue lv = isField ? localReadField(cls, member)
                    : localInvoke(cls, member);
            boolean appOk = lv.ok();
            String appVal = lv.value;   // 失败时 null；成功时可以是任意字符串

            if (shellOk && appOk) {
                // ★ 两端都成功时**值也得比**。之前把 both 一笔带过，
                //   等于把「API 可见性差异」和「调用者身份差异」混成一类：
                //   android_id 这类两端都能调但值不同的目标被埋没了。
                //   服务端 probeRaw/fieldsRaw 早就把值放在第 4 段，是这里没用。
                //
                // ★ 但必须先规范化：服务端把值里的换行替换成空格了，
                //   App 端没做。不统一的话多行值会被误判成「不同」。
                String sv = norm(shellVal);
                String av = norm(appVal);
                if (sv.equals(av)) {
                    bothSame++;
                } else {
                    bothDiff++;
                    if (diffDetail.length() < 2400) {
                        diffDetail.append("    ").append(cls).append('.')
                                  .append(member).append("\n")
                                  .append("        shell = ").append(clip(sv))
                                  .append("\n")
                                  .append("        app   = ").append(clip(av))
                                  .append("\n");
                    }
                    // ★ 二次复核：批量结果是服务端**先跑完一遍**才发回来的，
                    //   App 是收到之后逐个再跑。两边根本不是同一时刻。
                    //   时间、随机数、进程内缓存都会让同一个方法两次返回不同值。
                    //   直接把「值不同」标成 UID 差异是过度解读。
                    //
                    //   现在对前若干条即时各取一次（方法用 reflect / 字段用
                    //   field，都是已有的事务码），再比一次：
                    //     复核仍不同 → 稳定差异，更可能是身份/状态差异
                    //     复核相同   → 本次波动，多半只是时刻不同
                    //   截断时不做：统计本来就不完整，别再叠一层误导。
                    if (!b.truncated && rechecked < MAX_RECHECK) {
                        rechecked++;
                        String freshShell = isField
                                ? ShellBridgeProvider.field(cls, member)
                                : ShellBridgeProvider.reflect(cls, member);
                        String freshApp = (isField
                                ? localReadField(cls, member)
                                : localInvoke(cls, member)).value;
                        // ★ recheckCode 认 null 为不可判定，不用再判前缀
                        int code = recheckCode(freshShell, freshApp);
                        String verdict;
                        if (code == 0) {
                            unknownDiff++;
                            verdict = "复核失败/不可判定";
                        } else if (code == 1) {
                            transientDiff++;
                            verdict = "本次波动（复核两端相同）";
                        } else {
                            stableDiff++;
                            verdict = "稳定差异（复核仍不同）";
                        }
                        if (recheckDetail.length() < 2400) {
                            recheckDetail.append("    ").append(cls).append('.')
                                        .append(member).append("  → ")
                                        .append(verdict).append("\n");
                        }
                    }
                }
            } else if (shellOk) {
                onlyShell++;
                if (detail.length() < 2400) {
                    detail.append("    ").append(cls).append('.')
                          .append(member).append("\n")
                          .append("        shell = ").append(shellVal)
                          .append("\n")
                          .append("        app   = ").append(appVal)
                          .append("\n");
                }
            } else if (appOk) {
                onlyApp++;
            } else {
                neither++;
                // ★ 失败原因取 error 字段，不再从值里猜前缀
                String k = lv.ok() ? (appVal == null ? "null" : appVal)
                                   : lv.error;
                if (k.length() > 28) {
                    k = k.substring(0, 28);
                }
                Integer n = why.get(k);
                why.put(k, n == null ? 1 : n + 1);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【").append(label).append("】");
        if (b.truncated) {
            sb.append("⚠ 结果被截断（体积上限），统计**不完整**\n");
            sb.append("    服务端共 ").append(b.total).append(" 条，实际收到 ")
              .append(b.rows.size()).append(" 条\n");
            sb.append("    下面的数字只能代表收到的这部分，\n");
            sb.append("    **不能当成全量结论**。\n");
            sb.append("    改进办法: 用 `cmp methods`/`cmp fields` 分开跑，\n");
            sb.append("    或对 fields 加类名过滤缩小范围。\n\n");
        } else {
            sb.append("共 ").append(b.rows.size()).append(" 个\n\n");
        }
        sb.append("    两端都能调·值相同  ").append(bothSame).append("\n");
        sb.append("  ★ 两端都能调·值不同  ").append(bothDiff).append("\n");
        if (!b.truncated && rechecked > 0) {
            sb.append("      其中已即时复核   ").append(rechecked)
              .append(" 条（抽样，上限 ").append(MAX_RECHECK).append("）\n");
            sb.append("        · 稳定差异（复核仍不同） ").append(stableDiff)
              .append("\n");
            sb.append("        · 本次波动（复核相同）   ").append(transientDiff)
              .append("\n");
            sb.append("        · 复核失败/不可判定      ").append(unknownDiff)
              .append("\n");
        } else if (b.truncated) {
            sb.append("      ⚠ 结果被截断，本次**未做**即时复核。\n");
        }
        sb.append("    ★ 只有 shell       ").append(onlyShell).append("\n");
        sb.append("    只有 App      ").append(onlyApp).append("\n");
        sb.append("    两端都失败    ").append(neither).append("\n");
        if (neither > 0 && !why.isEmpty()) {
            sb.append("\n    两端都失败的原因（App 侧）:\n");
            int i = 0;
            for (java.util.Map.Entry<String, Integer> e : why.entrySet()) {
                if (i++ >= 5) {
                    break;
                }
                sb.append("      ").append(e.getValue()).append(" × ")
                  .append(e.getKey()).append("\n");
            }
        }
        sb.append("\n");
        if (onlyShell > 0) {
            sb.append("  ── 只有 shell 能调的（最多显示若干条）──\n\n");
            sb.append(detail);
        } else if (bothSame + bothDiff > 0) {
            sb.append("  没有「只有 shell 能调」的 —— App 端隐藏 API\n");
            sb.append("  限制已解除，所以两边都能调。这不代表通道没用，\n");
            sb.append("  只说明这批目标的差异不在 API 可见性上。\n\n");
        }

        if (bothDiff > 0) {
            sb.append("  ── 两端都能调但值不同（最多显示若干条）──\n\n");
            sb.append(diffDetail);
            sb.append("\n  ⚠ 这些值来自**两个不同时刻**：服务端先批量跑完，App 收到\n");
            sb.append("    后才逐个跑。所以「值不同」只是候选，不是结论。\n\n");
        }
        if (rechecked > 0) {
            sb.append("  ── 即时复核（紧接着两端各取一次，抽样）──\n\n");
            sb.append(recheckDetail);
            sb.append("\n  ⚠ 稳定差异**更可能**来自进程身份或初始化状态，但仍不是\n");
            sb.append("    UID / 权限差异的严格证明：两个进程各自的缓存、首次访问\n");
            sb.append("    时机、ROM 实现都可能造成稳定却与 UID 无关的分歧。\n");
            sb.append("    复核相同（本次波动）则说明首次差异多半只是时刻不同，\n");
            sb.append("    这类不该算进「shell 特权」的证据里。\n");
            sb.append("    单键双序对照用 `shelluid diff <键>`；反过来，值相同也不是\n");
            sb.append("    「两个进程完全等价」的证明，只代表这批样本这一刻一致。\n\n");
        }
        return sb.toString();
    }

    /**
     * 即时复核判定：0=不可判定，1=本次波动，2=稳定差异。
     *
     * 单独成方法而不是内联，是为了让 verifier 能**提取这段真实实现**
     * 真编译真跑 —— 不另写一份等价判定逻辑，避免测试通过、源码是另一份。
     */
    private static int recheckCode(String freshShell, String freshApp) {
        boolean fsOk = freshShell != null;
        boolean faOk = freshApp != null;
        if (!fsOk || !faOk) {
            return 0;
        }
        return norm(freshShell).equals(norm(freshApp)) ? 1 : 2;
    }

    /** 服务端把换行压成空格了，App 端原始值要一致化处理才可比较。 */
    private static String norm(String s) {
        return s == null ? "null" : s.replace("\n", " ").trim();
    }

    private static String clip(String s) {
        return s.length() > 90 ? s.substring(0, 90) + "…" : s;
    }

    /**
     * ★ 本地反射结果：状态与值分开，全项目最后一处带内信号在这里收掉。
     *
     * 上一轮 `ReadResult` 消灭了 Binder 链路的 `startsWith("✘")`，但
     * compareBatch 里还留着一处：`localInvoke()` 失败返回
     * `"✘ 找不到方法"`，靠 `appVal.startsWith("✘")` 判 appOk。
     *
     * 而反射调的**就是设备上的隐藏 API**，它的真实返回值完全可能是
     * 以 ✘ 开头的字符串（某个 toString / 状态描述）。那时会被静默记成
     * 「App 端失败」，还被塞进 why 聚合当成失败原因 —— 和第 48 项
     * 修的是同一个病，只是从 Binder 值挪到了本地反射值。
     *
     * 现在 error 是独立字段；value 失败时为 null，成功时可以是任意
     * 字符串（含 ✘ 开头）。判定只看 `ok()`。
     */
    static final class LocalValue {
        final String value;
        final String error;
        private LocalValue(String value, String error) {
            this.value = value;
            this.error = error;
        }
        static LocalValue ok(String v) { return new LocalValue(v, null); }
        static LocalValue fail(String e) { return new LocalValue(null, e); }
        boolean ok() { return error == null; }
    }

    /** 在 App 进程本地读字段（与服务端同签名，用于对比）。 */
    private static LocalValue localReadField(String cls, String field) {
        try {
            Class<?> c = Class.forName(cls);
            java.lang.reflect.Field fld = c.getDeclaredField(field);
            fld.setAccessible(true);
            Object v = fld.get(null);
            if (v == null) {
                return LocalValue.ok("null");
            }
            if (v instanceof Object[]) {
                return LocalValue.ok(java.util.Arrays.toString((Object[]) v));
            }
            return LocalValue.ok(String.valueOf(v));
        } catch (ClassNotFoundException e) {
            return LocalValue.fail("找不到类");
        } catch (NoSuchFieldException e) {
            return LocalValue.fail("找不到字段");
        } catch (Throwable t) {
            return LocalValue.fail(t.getClass().getSimpleName());
        }
    }

    private static LocalValue localInvoke(String cls, String method) {
        try {
            Class<?> c = Class.forName(cls);
            java.lang.reflect.Method m = c.getDeclaredMethod(method);
            m.setAccessible(true);
            Object v = m.invoke(null);
            return LocalValue.ok(String.valueOf(v));
        } catch (ClassNotFoundException e) {
            return LocalValue.fail("找不到类");
        } catch (NoSuchMethodException e) {
            return LocalValue.fail("找不到方法");
        } catch (Throwable t) {
            return LocalValue.fail(t.getClass().getSimpleName());
        }
    }

    /** tty 多一层动作；其余子命令名直接当 sub。 */
    private static String termOf(String[] argv, boolean isTty) {
        if (isTty) {
            if (argv.length < 2) {
                throw new Shell.CmdException(
                        "tty 需要动作: open/send/read/ctrl/size/close/jobs");
            }
            String action = argv[1];
            if ("jobs".equals(action)) {
                return term("jobs", new String[0]);
            }
            String[] args = new String[argv.length - 2];
            System.arraycopy(argv, 2, args, 0, args.length);
            return term(action, args);
        }
        String[] args = new String[Math.max(0, argv.length - 1)];
        if (args.length > 0) {
            System.arraycopy(argv, 1, args, 0, args.length);
        }
        return term(argv[0], args);
    }

    private static String term(String sub, String[] args) {
        String r = ShellBridgeProvider.term(sub, args);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String libInfo(String path) {
        String r = ShellBridgeProvider.libInfo(path);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String classes(String filter) {
        String r = ShellBridgeProvider.classes(filter);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String field(String cls, String name) {
        String r = ShellBridgeProvider.field(cls, name);
        if (r == null) {
            return notConnected();
        }
        return cls + "." + name + "\n\n  = " + r + "\n";
    }

    private static String fields(String clsFilter, String nameFilter) {
        String r = ShellBridgeProvider.fields(clsFilter, nameFilter);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String fieldq(String q) {
        String r = ShellBridgeProvider.fieldq(q);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    /** 任意个数参数。类型串和值串都用逗号分隔，个数必须一致。 */
    private static String callN(String[] argv) {
        String cls = Shell.need(argv, 1, usageText());
        String method = Shell.need(argv, 2, usageText());
        String types = Shell.need(argv, 3, usageText());
        String vals = Shell.need(argv, 4, usageText());
        // ★ 个数校验也必须用同源 ArgCodec —— 否则含逗号的实参在
        //   App 端就被拒了，根本到不了服务端。
        int nt = ArgCodec.split(types).length;
        int nv = ArgCodec.split(vals).length;
        if (nt != nv) {
            throw new Shell.CmdException(
                    "类型 " + nt + " 个，值 " + nv + " 个，个数不符");
        }
        String r = ShellBridgeProvider.callN(cls, method, types, vals);
        if (r == null) {
            return notConnected();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cls).append('.').append(method).append('(')
          .append(types).append(")\n  值: ").append(vals).append("\n\n  ")
          .append(r).append("\n");
        return sb.toString();
    }

    private static String call1(String[] argv) {
        String cls = Shell.need(argv, 1, usageText());
        String method = Shell.need(argv, 2, usageText());
        String type = Shell.need(argv, 3, usageText());
        String val = Shell.need(argv, 4, usageText());
        if (!"int".equals(type) && !"long".equals(type) && !"float".equals(type)
                && !"double".equals(type) && !"boolean".equals(type)
                && !"String".equals(type)) {
            throw new Shell.CmdException(
                    "类型只能是 int/long/float/double/boolean/String");
        }
        String r = ShellBridgeProvider.call1(cls, method, type, val);
        if (r == null) {
            return notConnected();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cls).append('.').append(method).append('(').append(type)
          .append(' ').append(val).append(")\n\n  ").append(r).append("\n");
        return sb.toString();
    }

    private static String probe1(int lo, int hi) {
        String r = ShellBridgeProvider.probe1(lo, hi);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String probe() {
        String r = ShellBridgeProvider.raw(8);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String reflect(String cls, String method) {
        String r = ShellBridgeProvider.reflect(cls, method);
        if (r == null) {
            return notConnected();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cls).append('.').append(method).append("()\n\n");
        sb.append("  ").append(r).append("\n");
        return sb.toString();
    }

    private static String serverLog() {
        String r = ShellBridgeProvider.raw(3);
        if (r == null) {
            return notConnected();
        }
        return r;
    }

    private static String caps() {
        String r = ShellBridgeProvider.raw(4);
        if (r == null) {
            return notConnected();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(r);
        sb.append("\n\n── 怎么看这些结果（和服务端判定对应）──\n\n");
        sb.append("  ✔ 符合预期 / ✔ 观测到拒绝   实测成立\n");
        sb.append("  ✘ 与预期不符 / 未观测到      实测不成立\n");
        sb.append("  ⚠ 未测到（超时/启动失败/截断）**这项没测到**，\n");
        sb.append("     不能据此说「shell 做不到」—— 先看汇总里的未测到数\n");
        sb.append("  ℹ 仅展示                    只给输出，不下结论\n");
        sb.append("\n  ⚠ 服务端给的是**判定**，不是把命令输出原样贴上来；\n");
        sb.append("    旧版会把 [超时] / ✘ 命令未能启动 当成实测结果，别再那样读。\n");
        sb.append("\n  下面这些**shell 同样做不到**，别指望:\n\n");
        sb.append("    · 改 /system（只读挂载）\n");
        sb.append("    · 改 SELinux 策略\n");
        sb.append("    · 读别的 App 私有数据 /data/data/...\n");
        sb.append("    · su 提权（shell 不是 root）\n");
        return sb.toString();
    }
}
