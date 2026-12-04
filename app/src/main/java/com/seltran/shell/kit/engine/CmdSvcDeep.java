package com.seltran.shell.kit.engine;

import android.os.IBinder;

import com.seltran.shell.kit.SysServices;

import java.util.List;

/**
 * svcdeep —— ServiceManager 的深层操作，前面 service 命令没覆盖到的那一半。
 *
 * service 命令只用了 listServices / getService 这两个最常用的。
 * ServiceManager 还有一批能力，各自解决不同的实际问题：
 *
 *   waitForService       服务还没起来时阻塞等它，而不是拿到 null 就放弃
 *   checkService         不发请求就能判断服务在不在（比 getService 轻）
 *   isDeclared           manifest 里声明过但当前没起来 → 也能看出来
 *   getDeclaredInstances 同名多实例服务的全部实例名
 *   getServiceDebugInfo  ★ 服务所在进程 + 该进程还托管了哪些服务
 */
public final class CmdSvcDeep implements Shell.Command {

    public String name() { return "svcdeep"; }
    public String desc() { return "★ ServiceManager 深层操作：等待/探测/实例/调试信息"; }
    public String usage() {
        return "svcdeep wait <服务名> [毫秒]       阻塞等一个服务起来\n"
             + "svcdeep check <服务名>            轻量探测在不在（不发请求）\n"
             + "svcdeep declared <iface>          列出该接口的声明实例\n"
             + "svcdeep isdeclared <服务名>       是否声明过（哪怕当前没起）\n"
             + "svcdeep debug [关键字]            ★ 服务的进程归属与托管关系\n"
             + "svcdeep alive                     统计当前有多少服务活着\n"
             + "\n"
             + "── 各项解决什么问题 ──\n"
             + "wait     开机早期 / 服务刚重启时，getService 会返回 null。\n"
             + "         这时不该直接放弃，而该等它起来。\n"
             + "\n"
             + "check    比 getService 轻：只查注册表，不真正发 Binder 请求。\n"
             + "         用来快速判断「在不在」而不打扰服务。\n"
             + "\n"
             + "declared 有些服务是同名多实例（如 vendor 分区各 HAL），\n"
             + "         用接口名能列出全部实例名。\n"
             + "\n"
             + "debug    ★ 最有价值的一项。它告诉你服务跑在哪个进程里，\n"
             + "         以及那个进程还托管了哪些服务。\n"
             + "         看懂这个，就明白为什么 system_server 挂了会带走一大片。\n"
             + "\n"
             + "例:\n"
             + "  svcdeep debug package\n"
             + "  svcdeep wait activity 3000\n"
             + "  svcdeep isdeclared vr";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "wait": {
                String svc = Shell.need(argv, 1, usage());
                int timeout = argv.length > 2 ? Shell.needInt(argv, 2, usage()) : 3000;
                if (timeout < 0 || timeout > 30000) {
                    throw new Shell.CmdException("超时范围 0 ~ 30000 毫秒");
                }
                long t0 = System.currentTimeMillis();
                IBinder b = SysServices.waitForService(svc);
                long cost = System.currentTimeMillis() - t0;
                if (b == null) {
                    return "✘ 等待 " + timeout + "ms 后仍未拿到: " + svc
                         + "\n  该服务可能不存在，或所在进程起不来。";
                }
                return "✔ 拿到服务: " + svc + "\n  实际等待 " + cost + " ms"
                     + (cost < 20 ? "（已在运行，无需等待）" : "");
            }

            case "check": {
                String svc = Shell.need(argv, 1, usage());
                IBinder b = SysServices.checkService(svc);
                if (b == null) return "✘ 不存在: " + svc;
                return "✔ 存在: " + svc + "\n  Binder: " + b
                     + "\n  是否存活: " + b.isBinderAlive()
                     + "\n  ping 通: " + b.pingBinder();
            }

            case "isdeclared": {
                String svc = Shell.need(argv, 1, usage());
                boolean d = SysServices.isDeclared(svc);
                IBinder b = SysServices.getService(svc);
                StringBuilder sb = new StringBuilder();
                sb.append(Shell.kv("服务名", svc));
                sb.append(Shell.kv("已声明(manifest)", d));
                sb.append(Shell.kv("当前可取", b != null));
                if (d && b == null) {
                    sb.append("\n  声明过但当前取不到 —— 通常是所在进程还没起来，\n")
                      .append("  或是被条件性禁用（如硬件不支持）。\n")
                      .append("  可用 svcdeep wait " + svc + " 等它。");
                }
                return sb.toString();
            }

            case "declared": {
                String iface = Shell.need(argv, 1, usage());
                List<String> inst = SysServices.getDeclaredInstances(iface);
                if (inst == null || inst.isEmpty()) {
                    return "（接口 " + iface + " 没有声明实例）\n"
                         + "  接口名形如 android.hardware.vibrator.IVibrator";
                }
                StringBuilder sb = new StringBuilder(
                        iface + " 的声明实例 " + inst.size() + " 个:\n");
                for (String s : inst) {
                    sb.append("  ").append(s);
                    IBinder b = SysServices.getService(s);
                    sb.append(b == null ? "   （当前不可取）\n" : "   ✔\n");
                }
                return sb.toString();
            }

            case "debug": {
                String kw = argv.length > 1 ? argv[1].toLowerCase() : null;
                return debugInfo(kw);
            }

            case "alive": {
                List<String> svcs = SysServices.listServices();
                int alive = 0, dead = 0;
                StringBuilder deadList = new StringBuilder();
                for (String s : svcs) {
                    IBinder b = SysServices.getService(s);
                    if (b != null && b.isBinderAlive() && b.pingBinder()) {
                        alive++;
                    } else {
                        dead++;
                        deadList.append("  ").append(s).append("\n");
                    }
                }
                StringBuilder sb = new StringBuilder();
                sb.append(Shell.kv("注册总数", svcs.size()));
                sb.append(Shell.kv("存活", alive));
                sb.append(Shell.kv("不响应", dead));
                if (dead > 0) {
                    sb.append("\n不响应的:\n").append(deadList);
                    sb.append("\n原因通常是所在进程还没起来，或服务已被移除。");
                }
                return sb.toString();
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    /**
     * 服务 → 进程的归属关系。
     * getServiceDebugInfo 返回每个服务的调试信息，其中含所在进程名。
     */
    private static String debugInfo(String kw) {
        Object[] infos = SysServices.getServiceDebugInfo();
        if (infos == null || infos.length == 0) {
            return "（拿不到调试信息）\n"
                 + "  getServiceDebugInfo 需要绕过隐藏 API；\n"
                 + "  若 hidden 未解除，这条会失败。试试 hidden status。";
        }

        // 进程名 → 该进程托管的服务列表
        java.util.Map<String, java.util.List<String>> byProc =
                new java.util.LinkedHashMap<>();

        for (Object info : infos) {
            String name = null, proc = null;
            // ServiceDebugInfo 是 @hide 类，只能反射取字段
            for (java.lang.reflect.Field f : info.getClass().getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(info);
                    if (v == null) continue;
                    String fn = f.getName().toLowerCase();
                    if (fn.contains("name") && v instanceof String) {
                        if (name == null) name = (String) v;
                    }
                    if ((fn.contains("proc") || fn.contains("pid")) && v instanceof String) {
                        proc = (String) v;
                    }
                } catch (Throwable ignored) { }
            }
            String key = proc != null ? proc : "(未知进程)";
            byProc.computeIfAbsent(key, k -> new java.util.ArrayList<>())
                  .add(name == null ? "?" : name);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── 服务进程归属（").append(byProc.size()).append(" 个进程 / ")
          .append(infos.length).append(" 个服务）──\n\n");

        List<String> procs = new java.util.ArrayList<>(byProc.keySet());
        procs.sort((a, b) -> Integer.compare(byProc.get(b).size(), byProc.get(a).size()));

        int shown = 0;
        for (String p : procs) {
            List<String> members = byProc.get(p);
            if (kw != null && !p.toLowerCase().contains(kw)) {
                // 进程名不匹配时，看它托管的服务里有没有匹配的
                boolean hit = false;
                for (String m : members) {
                    if (m.toLowerCase().contains(kw)) { hit = true; break; }
                }
                if (!hit) continue;
            }
            sb.append("── ").append(p).append("（").append(members.size())
              .append(" 个服务）\n");
            java.util.Collections.sort(members);
            int n = 0;
            for (String m : members) {
                if (n++ >= 10) {
                    sb.append("     … 其余 ").append(members.size() - n + 1).append(" 个\n");
                    break;
                }
                sb.append("     ").append(m).append("\n");
            }
            sb.append("\n");
            shown++;
            if (shown >= 25) {
                sb.append("… 仅显示前 25 个进程，用关键字缩小范围\n");
                break;
            }
        }
        sb.append("看懂这个就明白：为什么 system_server 一挂会带走一大片服务。\n")
          .append("想验证的话，用 death watch <服务名> 监听，然后看哪些一起触发。");
        return sb.toString();
    }
}
