package com.seltran.shell.kit.engine;

import android.os.IBinder;

import com.seltran.shell.kit.SysServices;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 持久化与脚本命令组。
 *
 * 解决一个很实际的问题：之前所有东西都在内存里，退出 App 就丢。
 * 别名要重敲、实验步骤要重记、历史翻不出来。
 *
 * 这一组把它们落到 SharedPreferences：
 *   script  把一组命令存成脚本，一条命令跑完
 *   init    开机自动跑的脚本
 *   store   查看/清空持久化内容
 *   death   监听系统服务死亡重启（Binder linkToDeath）
 */
public final class CmdsStore {

    public static void register(Shell sh) {
        sh.register(new CmdScript());
        sh.register(new CmdInit());
        sh.register(new CmdStore());
        sh.register(new CmdDeath());
        sh.register(new CmdDiag());
        CmdsSig.register(sh);
        sh.register(new CmdLog());
        sh.register(new CmdSvcDeep());
        sh.register(new CmdSetNum());
        sh.register(new CmdPropWatch());
        sh.register(new CmdFind());
        sh.register(new CmdPropScan());
        sh.register(new CmdBench());
        sh.register(new CmdParcel());
        sh.register(new CmdSig());
        sh.register(new CmdIface());
        sh.register(new CmdHide());
        sh.register(new CmdUsable());
        sh.register(new CmdConvert());
        sh.register(new CmdValues());
        sh.register(new CmdFn());
        sh.register(new CmdReach());
        sh.register(new CmdTypes());
        sh.register(new CmdExplain());
        sh.register(new CmdMoved());
        sh.register(new CmdConfig());
        sh.register(new CmdSsaid());
        sh.register(new CmdReadable());
        sh.register(new CmdSolib());
    }

    // ==================================================================
    //  script — 命名脚本
    // ==================================================================

    static class CmdScript implements Shell.Command {
        public String name() { return "script"; }
        public String desc() { return "把一组命令存成脚本，一条命令跑完（持久化）"; }
        public String usage() {
            return "script list                        列出已存脚本\n"
                 + "script show <名字>                   查看脚本内容\n"
                 + "script run <名字>                    执行脚本\n"
                 + "script add <名字> <命令>              新建/覆盖脚本\n"
                 + "script rm <名字>                     删除\n"
                 + "\n"
                 + "── 怎么把多行塞进一条命令 ──\n"
                 + "用分号分隔即可，一行写完:\n"
                 + "  script add diag 'sysinfo ; perm self ; ps'\n"
                 + "\n"
                 + "脚本内容支持管道和分号，和普通输入完全一样:\n"
                 + "  script add svc 'service list | grep wifi'\n"
                 + "\n"
                 + "例:\n"
                 + "  script add probe 'snap save before ; settings get global adb_enabled'\n"
                 + "  script run probe\n"
                 + "\n"
                 + "脚本存在 SharedPreferences 里，重启 App 后仍在。\n"
                 + "想每次开机自动跑，用 init 脚本。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            Prefs p = sh.prefs();

            switch (sub) {
                case "list": {
                    Map<String, String> ss = p.loadScripts();
                    if (ss.isEmpty()) {
                        return "（还没有脚本）\n"
                             + "  例: script add diag 'sysinfo ; perm self'";
                    }
                    StringBuilder sb = new StringBuilder("已存 " + ss.size() + " 个脚本:\n");
                    for (Map.Entry<String, String> e : ss.entrySet()) {
                        String body = e.getValue();
                        int nl = body.indexOf('\n');
                        String brief = nl > 0 ? body.substring(0, nl) : body;
                        if (brief.length() > 52) brief = brief.substring(0, 52) + "…";
                        sb.append(String.format("  %-16s %s%n", e.getKey(), brief));
                    }
                    return sb.toString();
                }
                case "show": {
                    String n = Shell.need(argv, 1, usage());
                    String body = p.loadScript(n);
                    return body == null ? "✘ 没有脚本: " + n : body;
                }
                case "run": {
                    String n = Shell.need(argv, 1, usage());
                    String body = p.loadScript(n);
                    if (body == null) return "✘ 没有脚本: " + n;
                    StringBuilder sb = new StringBuilder("── 执行脚本 " + n + " ──\n");
                    sb.append(sh.exec(body));
                    return sb.toString();
                }
                case "add": {
                    String n = Shell.need(argv, 1, usage());
                    if (argv.length < 3) {
                        throw new Shell.CmdException("脚本内容不能为空\n用法:\n" + usage());
                    }
                    StringBuilder body = new StringBuilder();
                    for (int i = 2; i < argv.length; i++) {
                        if (i > 2) body.append(" ");
                        body.append(argv[i]);
                    }
                    p.saveScript(n, body.toString());
                    return "✔ 已保存脚本「" + n + "」（" + argv.length + " 个 token）\n"
                         + "  执行: script run " + n;
                }
                case "rm": {
                    String n = Shell.need(argv, 1, usage());
                    if (p.loadScript(n) == null) return "✘ 没有脚本: " + n;
                    p.removeScript(n);
                    return "✔ 已删除脚本「" + n + "」";
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  init — 启动脚本
    // ==================================================================

    static class CmdInit implements Shell.Command {
        public String name() { return "init"; }
        public String desc() { return "启动脚本：每次打开终端自动执行"; }
        public String usage() {
            return "init show                    查看当前启动脚本\n"
                 + "init set <命令>               设置\n"
                 + "init run                     立即跑一次\n"
                 + "init clear                   清空\n"
                 + "\n"
                 + "例:\n"
                 + "  init set 'alias lg \"settings list global\" ; sysinfo'\n"
                 + "  init set 'watch 5 12 battery status'\n"
                 + "\n"
                 + "典型用途:\n"
                 + "  · 自动恢复常用别名（别名本身已持久化，这步可选）\n"
                 + "  · 打开就自动开始 watch 某个值\n"
                 + "  · 每次进来先看一眼设备概况\n"
                 + "\n"
                 + "注意: 启动脚本只在本次进程首次进入终端时执行一次，\n"
                 + "      切换界面再回来不会重复跑。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            Prefs p = sh.prefs();
            switch (sub) {
                case "show": {
                    String s = p.loadInit();
                    return (s == null || s.isEmpty()) ? "（未设置启动脚本）" : s;
                }
                case "set": {
                    if (argv.length < 2) throw new Shell.CmdException("需要脚本内容");
                    StringBuilder b = new StringBuilder();
                    for (int i = 1; i < argv.length; i++) {
                        if (i > 1) b.append(" ");
                        b.append(argv[i]);
                    }
                    p.saveInit(b.toString());
                    return "✔ 已设置启动脚本\n  下次打开终端时自动执行";
                }
                case "run": {
                    String s = p.loadInit();
                    if (s == null || s.isEmpty()) return "（未设置启动脚本）";
                    return sh.exec(s);
                }
                case "clear": {
                    p.saveInit("");
                    return "✔ 已清空启动脚本";
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }
    }

    // ==================================================================
    //  store — 持久化状态
    // ==================================================================

    static class CmdStore implements Shell.Command {
        public String name() { return "store"; }
        public String desc() { return "查看 / 清空持久化内容"; }
        public String usage() {
            return "store info      查看各类持久化内容的数量\n"
                 + "store clear     全部清空（历史/别名/变量/脚本）\n"
                 + "\n"
                 + "持久化用的是 SharedPreferences，文件:\n"
                 + "  /data/data/<包名>/shared_prefs/seltran_shell.xml\n"
                 + "\n"
                 + "注意: 内置命令不会被清掉，只清你自己存的东西。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            Prefs p = sh.prefs();
            if (sub.equals("info")) {
                StringBuilder sb = new StringBuilder();
                sb.append("── 持久化内容 ──\n");
                sb.append(Shell.kv("命令历史", p.loadHistory().size() + " 条"));
                sb.append(Shell.kv("别名", p.loadAliases().size() + " 个"));
                sb.append(Shell.kv("变量", p.loadVars().size() + " 个"));
                sb.append(Shell.kv("脚本", p.loadScripts().size() + " 个"));
                sb.append(Shell.kv("启动脚本",
                        (p.loadInit() == null || p.loadInit().isEmpty()) ? "未设置" : "已设置"));
                sb.append(Shell.kv("总键数", p.size()));
                return sb.toString();
            }
            if (sub.equals("clear")) {
                p.clearAll();
                return "✔ 已清空全部持久化内容\n"
                     + "  历史 / 别名 / 变量 / 脚本 均已删除";
            }
            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  death — Binder 死亡通知
    // ==================================================================

    static class CmdDeath implements Shell.Command {

        /** 已注册监听的服务名 → 回调 */
        private static final Map<String, IBinder.DeathRecipient> WATCH =
                new LinkedHashMap<>();
        private static final List<String> EVENTS = new ArrayList<>();

        public String name() { return "death"; }
        public String desc() { return "监听系统服务死亡/重启（Binder linkToDeath）"; }
        public String usage() {
            return "death watch <服务名>       监听该服务，死亡时记录\n"
                 + "death list                 查看已监听的服务\n"
                 + "death events               查看死亡事件记录\n"
                 + "death unlink <服务名>       取消监听\n"
                 + "\n"
                 + "── 这能观察什么 ──\n"
                 + "Binder 的 linkToDeath 会在对端进程挂掉时回调。\n"
                 + "系统服务大多活在 system_server 里，所以:\n"
                 + "  · system_server 重启（崩溃 / 热更新）会触发全部监听\n"
                 + "  · 部分独立进程的服务（如 media、surfaceflinger）会单独触发\n"
                 + "\n"
                 + "典型用法:\n"
                 + "  death watch package ; death watch activity\n"
                 + "  # 去做别的，过一会儿\n"
                 + "  death events\n"
                 + "\n"
                 + "注意: 这是**观测**手段，不是控制手段。\n"
                 + "      它能告诉你「系统服务重启过」，但不能触发重启。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());

            if (sub.equals("events")) {
                if (EVENTS.isEmpty()) return "（还没有死亡事件）";
                StringBuilder sb = new StringBuilder("死亡事件 " + EVENTS.size() + " 条:\n");
                for (String e : EVENTS) sb.append("  ").append(e).append("\n");
                return sb.toString();
            }
            if (sub.equals("list")) {
                if (WATCH.isEmpty()) return "（未监听任何服务）";
                StringBuilder sb = new StringBuilder("已监听 " + WATCH.size() + " 个:\n");
                for (String s : WATCH.keySet()) sb.append("  ").append(s).append("\n");
                return sb.toString();
            }

            if (sub.equals("watch")) {
                String svc = Shell.need(argv, 1, usage());
                if (WATCH.containsKey(svc)) return "已在监听: " + svc;
                IBinder b = SysServices.getService(svc);
                if (b == null) return "✘ 拿不到服务: " + svc;

                IBinder.DeathRecipient dr = () -> {
                    String msg = "☠ " + svc + " 已死亡（"
                            + new java.text.SimpleDateFormat("HH:mm:ss",
                                    java.util.Locale.CHINA)
                                    .format(new java.util.Date()) + "）";
                    synchronized (EVENTS) {
                        EVENTS.add(msg);
                    }
                    sh.emit(msg + "\n");
                    WATCH.remove(svc);
                };
                try {
                    b.linkToDeath(dr, 0);
                } catch (Throwable t) {
                    return "✘ linkToDeath 失败: " + t.getMessage();
                }
                WATCH.put(svc, dr);
                return "✔ 已监听: " + svc + "\n"
                     + "  该服务所在进程挂掉时会收到通知。\n"
                     + "  用 death events 查看记录。";
            }

            if (sub.equals("unlink")) {
                String svc = Shell.need(argv, 1, usage());
                IBinder.DeathRecipient dr = WATCH.remove(svc);
                if (dr == null) return "未监听: " + svc;
                IBinder b = SysServices.getService(svc);
                if (b != null) {
                    try {
                        b.unlinkToDeath(dr, 0);
                    } catch (Throwable ignored) { }
                }
                return "✔ 已取消监听: " + svc;
            }

            throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    private CmdsStore() {
    }
}
