package com.seltran.shell.kit;

import android.os.IBinder;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 服务名解析：把「用户写的名字」翻译成「这台机器上真正注册的名字」。
 *
 * ┌──────────────────────────────────────────────────────────────────────┐
 * │ 为什么需要这一层（真实故障记录）                                      │
 * └──────────────────────────────────────────────────────────────────────┘
 *
 * `dumpsys battery` 返回「✘ 拿不到服务: battery」。
 *
 * 之前的实现是 `SysServices.getService(name)` 一次调用、返回 null 就直接报错，
 * 于是三种完全不同的情况看起来一模一样：
 *
 *   ① 名字在本机确实没注册（厂商裁剪 / 改名）—— 换名字就好
 *   ② 名字大小写不对（`surfaceflinger` vs `SurfaceFlinger`）—— servicemanager
 *      是**大小写敏感**的，adb 上敲错也是同样结果
 *   ③ 名字对、但客户端取句柄失败 —— 这才是真的"工具坏了"
 *
 * 这条命令的输出必须能分清这三者，否则用户只能猜。
 * 本类负责 ①②，并把 ③ 的判定材料（三层取句柄各自的结果 + 服务清单里有没有）
 * 一起交给 {@link #diagnose}。
 *
 * ## 解析顺序
 *
 *   1. 原名精确查（最快，绝大多数情况走这条）
 *   2. 忽略大小写查已注册服务名（解决 ②）
 *   3. 别名表（解决 ①，如 battery → batteryproperties）
 *   4. 模糊匹配：相似度足够高且唯一时自动采用，并在输出里说明替换
 *   5. 全失败 → 交 diagnose 生成可判定报告，不再只吐一句"拿不到"
 *
 * 本类只做解析与诊断，不发业务请求。
 */
public final class SvcNames {

    /** 解析结果。 */
    public static final class Hit {
        /** 拿到的句柄，null 表示没解析成功。 */
        public final IBinder binder;
        /** 实际使用的服务名。 */
        public final String name;
        /** 发生了替换时的人类可读说明；原名直接用则为 null。 */
        public final String note;

        Hit(IBinder binder, String name, String note) {
            this.binder = binder;
            this.name = name;
            this.note = note;
        }

        public boolean ok() {
            return binder != null;
        }
    }

    /**
     * 别名表：用户/文档里的习惯写法 → 本机可能的真实注册名（按优先级）。
     *
     * 只收**语义等价**的，不做"长得像就换"的猜测 —— 换错名字比报错更糟，
     * 那会让人以为 dumpsys 成功了、其实是另一个服务的输出。
     */
    private static final String[][] ALIAS = {
            {"battery", "battery", "batteryproperties"},
            {"battery_stats", "batterystats", "battery"},
            {"batteryproperties", "batteryproperties", "battery"},
            {"sensor", "sensorservice", "sensor_privacy"},
            {"sensors", "sensorservice"},
            {"sensorservice", "sensorservice"},
            {"phone", "phone", "telephony.registry"},
            {"telephony", "telephony.registry", "phone"},
            {"am", "activity"},
            {"pm", "package"},
            {"wm", "window"},
            {"ime", "input_method"},
            {"media", "media.audio_flinger", "audio", "media.player"},
            {"notification_manager", "notification"},
            {"status_bar", "statusbar"},
            {"vibrator_manager", "vibrator"},
            {"bluetooth", "bluetooth_manager"},
            {"connectivity_manager", "connectivity"},
            {"power_manager", "power"},
            {"alarm_manager", "alarm"},
            {"package_manager", "package"},
            {"window_manager", "window"},
            {"activity_manager", "activity"},
            {"location_manager", "location"},
    };

    private SvcNames() {
    }

    // ==================================================================
    //  解析
    // ==================================================================

    /**
     * 解析服务名。成功返回带句柄的 Hit，失败返回 {@code null}。
     *
     * 阻塞调用（最多几次 servicemanager IPC）。
     */
    public static Hit resolve(String wanted) {
        if (wanted == null || wanted.isEmpty()) return null;

        // ① 原名
        IBinder b = SysServices.getService(wanted);
        if (b != null) return new Hit(b, wanted, null);

        // ② 忽略大小写（servicemanager 大小写敏感，这一步专门救手误）
        for (String registered : SysServices.listServices()) {
            if (registered.equalsIgnoreCase(wanted)) {
                IBinder bb = SysServices.getService(registered);
                if (bb != null) {
                    return new Hit(bb, registered,
                            "大小写修正：" + wanted + " → " + registered);
                }
            }
        }

        // ③ 别名
        for (String[] row : ALIAS) {
            if (!row[0].equalsIgnoreCase(wanted)) continue;
            for (int i = 1; i < row.length; i++) {
                IBinder bb = SysServices.getService(row[i]);
                if (bb != null) {
                    return new Hit(bb, row[i],
                            "本机未注册 " + wanted + "，已自动改用 " + row[i]);
                }
            }
        }

        // ④ 模糊：只有一个明显最像的才自动采用，避免换错服务
        String guess = bestGuess(wanted);
        if (guess != null) {
            IBinder bb = SysServices.getService(guess);
            if (bb != null) {
                return new Hit(bb, guess,
                        "本机未注册 " + wanted + "，按名字最接近推断为 " + guess);
            }
        }
        return null;
    }

    /** 名字是否已注册（只查清单，不取句柄）。 */
    public static boolean registered(String name) {
        if (name == null) return false;
        for (String s : SysServices.listServices()) {
            if (s.equals(name)) return true;
        }
        return false;
    }

    /** 忽略大小写判断是否注册，返回真实注册名，没有则 null。 */
    public static String registeredName(String name) {
        if (name == null) return null;
        List<String> all = SysServices.listServices();
        for (String s : all) {
            if (s.equals(name)) return s;
        }
        for (String s : all) {
            if (s.equalsIgnoreCase(name)) return s;
        }
        return null;
    }

    /**
     * 名字最接近的几个已注册服务。
     *
     * 打分规则（简单但够用）：
     *   互相包含 +80，长度差越小分越高；否则按字符二元组重合度打分。
     */
    public static List<String> similar(String wanted, int limit) {
        List<String> out = new ArrayList<>();
        if (wanted == null || wanted.isEmpty()) return out;
        List<String> all = SysServices.listServices();
        if (all.isEmpty()) return out;

        String w = wanted.toLowerCase(Locale.ROOT);
        final int[] scores = new int[all.size()];
        for (int i = 0; i < all.size(); i++) {
            scores[i] = score(w, all.get(i).toLowerCase(Locale.ROOT));
        }
        // 稳定的选择排序：分数高的在前，同分按名字序
        Integer[] idx = new Integer[all.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, c) -> {
            if (scores[a] != scores[c]) return scores[c] - scores[a];
            return all.get(a).compareTo(all.get(c));
        });
        for (Integer i : idx) {
            if (out.size() >= limit) break;
            if (scores[i] <= 0) break;
            out.add(all.get(i));
        }
        return out;
    }

    /** 唯一的最优猜测；没有明显最优（并列或分数太低）时返回 null。 */
    public static String bestGuess(String wanted) {
        List<String> top = similar(wanted, 2);
        if (top.isEmpty()) return null;
        String w = wanted.toLowerCase(Locale.ROOT);
        int s1 = score(w, top.get(0).toLowerCase(Locale.ROOT));
        if (s1 < 60) return null;
        if (top.size() > 1) {
            int s2 = score(w, top.get(1).toLowerCase(Locale.ROOT));
            if (s2 == s1) return null;      // 并列 → 不猜
        }
        return top.get(0);
    }

    private static int score(String w, String cand) {
        if (cand.equals(w)) return 100;
        int s = 0;
        if (cand.contains(w) || w.contains(cand)) {
            s = 80 - Math.min(20, Math.abs(cand.length() - w.length()));
        }
        // 二元组重合度（对拼写轻微差异不敏感）
        Set<String> a = bigrams(w);
        Set<String> b = bigrams(cand);
        if (!a.isEmpty() && !b.isEmpty()) {
            int inter = 0;
            for (String g : a) if (b.contains(g)) inter++;
            s = Math.max(s, inter * 100 / Math.max(a.size(), b.size()));
        }
        return s;
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new LinkedHashSet<>();
        if (s.length() < 2) {
            out.add(s);
            return out;
        }
        for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }

    // ==================================================================
    //  诊断
    // ==================================================================

    /**
     * 解析失败时给出「可以判定的报告」，而不是一句「拿不到服务」。
     *
     * 报告把三层取句柄的结果分开列，再对照 servicemanager 的服务清单，
     * 于是「工具坏了」和「手机上没有这个服务」一眼可分：
     *
     *   清单里没有        → 名字写错了（工具没错，也不是权限）
     *   清单里有、句柄 null → 客户端取句柄失败（这才是工具的问题）
     */
    public static String diagnose(String wanted) {
        StringBuilder sb = new StringBuilder();
        sb.append("✘ 拿不到服务: ").append(wanted).append("\n");

        List<String> all = SysServices.listServices();
        String reg = registeredName(wanted);

        sb.append("\n── 判定 ──\n");
        sb.append("  servicemanager 清单 : ");
        if (all.isEmpty()) {
            sb.append("读不到（共 0 个）→ 连 service list 都空，是本模块自身故障\n");
        } else if (reg == null) {
            sb.append("没有这个名字（共 ").append(all.size()).append(" 个已注册服务）\n");
            sb.append("  → 结论：**服务名不对**，不是权限问题，也不是命令坏了\n");
        } else if (!reg.equals(wanted)) {
            sb.append("有，但注册名是 ").append(reg).append("（大小写不同）\n");
            sb.append("  → 结论：servicemanager **大小写敏感**，用 ").append(reg).append("\n");
        } else {
            sb.append("有（名字就是 ").append(wanted).append("）\n");
            sb.append("  → 结论：名字没错，但取句柄返回 null —— 这才是**客户端取句柄失败**\n");
        }

        sb.append("\n── 三层取句柄结果 ──\n");
        sb.append("  ① ServiceManager.getService  : ")
          .append(oneLine(() -> String.valueOf(Fwk.getService(wanted) != null))).append("\n");
        sb.append("  ② ServiceManager.checkService: ")
          .append(oneLine(() -> String.valueOf(Fwk.checkService(wanted) != null))).append("\n");
        sb.append("  ③ 直连 servicemanager(handle0): ")
          .append(oneLine(() -> String.valueOf(Fwk.getServiceByHandle0(wanted) != null))).append("\n");
        sb.append("  框架反射层可用 : ")
          .append(oneLine(() -> String.valueOf(Fwk.available()))).append("\n");

        List<String> near = similar(wanted, 5);
        if (!near.isEmpty()) {
            sb.append("\n── 名字最接近的已注册服务 ──\n");
            for (String n : near) {
                sb.append("  ").append(n).append("    → dumpsys ").append(n).append("\n");
            }
        }

        sb.append("\n── 下一步 ──\n");
        sb.append("  · 先看清单里到底有哪些: service list | grep ")
          .append(wanted.length() > 4 ? wanted.substring(0, 4) : wanted).append("\n");
        if (reg != null) {
            sb.append("  · 名字确实存在却没拿到句柄：改用 exec dumpsys ").append(wanted)
              .append("（走 shell 通道，与 adb 等价）\n");
        } else {
            sb.append("  · 换用上面列出的名字，或 exec dumpsys ").append(wanted)
              .append("（让 shell 侧自己找，adb 也是这么干的）\n");
        }
        return sb.toString();
    }

    // ==================================================================
    //  shell 通道兜底
    // ==================================================================

    /**
     * 进程内拿不到服务时，改用提权通道跑 `dumpsys`（与 `adb shell dumpsys` 等价）。
     *
     * @return 成功的输出；没有可用通道或通道也失败时返回 null
     */
    public static String dumpsysViaChannel(String svc, String[] args) {
        try {
            com.seltran.shell.ShellPrivilege p = com.seltran.shell.ShellPrivilege.INSTANCE;
            if (!p.hasAny()) return null;
            StringBuilder cmd = new StringBuilder("dumpsys ").append(svc);
            if (args != null) {
                for (String a : args) cmd.append(' ').append(a);
            }
            // 与前面对齐用服务分档：activity/package 这类走 shell 也可能要几十秒，
            // 给 20 秒会把正常的慢命令判成失败。
            long timeout = com.seltran.shell.kit.engine.PipeTransact.timeoutFor(svc);
            com.seltran.shell.ShellPrivilege.Exec r = p.exec(cmd.toString(), timeout);
            String out = r.getOutput();
            if (!r.getOk() || out == null || out.startsWith("✘")) return null;
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private interface Probe {
        String get();
    }

    private static String oneLine(Probe p) {
        try {
            return p.get();
        } catch (Throwable t) {
            return "异常 " + t.getClass().getSimpleName();
        }
    }
}
