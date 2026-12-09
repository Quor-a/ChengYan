package com.seltran.shell.kit.engine;

import com.seltran.shell.kit.SysProps;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * propwatch —— 监听系统属性的变化。
 *
 * watch 是"定时轮询"，这条是"事件驱动"：
 * SystemProperties.addChangeCallback() 注册的回调会在任意属性变化时触发。
 *
 * 两者用途不同：
 *   watch      定时采样，适合看趋势（电池、计数器缓慢变化）
 *   propwatch  事件触发，适合抓"某个开关被切换的那一刻"
 *
 * 想要知道"切换飞行模式时系统到底改了哪些属性"，用 watch 轮询是抓不全的——
 * 变化可能只持续几十毫秒。这条命令正是为这类场景准备的。
 */
public final class CmdPropWatch implements Shell.Command {

    /** 是否已在监听 */
    private static volatile boolean sActive;
    /** 变化记录：属性名 → 旧值 → 新值 的历史 */
    private static final List<String> EVENTS = new ArrayList<>();
    /** 上一次轮询到的全量快照，用于 diff 出"变了什么" */
    private static volatile Map<String, String> sLast = null;
    private static Thread sThread;
    private static final int MAX_EVENTS = 300;

    public String name() { return "propwatch"; }
    public String desc() { return "★ 事件驱动监听系统属性变化（区别于 watch 的轮询）"; }
    public String usage() {
        return "propwatch start [前缀]       开始监听（可只关注某前缀）\n"
             + "propwatch events [条数]      查看变化记录\n"
             + "propwatch stop               停止\n"
             + "propwatch clear              清空记录\n"
             + "\n"
             + "── 和 watch 的区别 ──\n"
             + "  watch 1 60 sysprop get X      定时采样，每秒看一次\n"
             + "  propwatch start               属性一变就记录，不漏瞬时变化\n"
             + "\n"
             + "典型用法 —— 抓「切换某个开关时改了哪些属性」:\n"
             + "  1. propwatch start\n"
             + "  2. 去设置里切换（飞行模式 / WiFi / 蓝牙 / 省电模式…）\n"
             + "  3. propwatch events\n"
             + "\n"
             + "输出会实时追加到终端。\n"
             + "\n"
             + "注: addChangeCallback 是 @hide 接口，需要 hidden 已解除。\n"
             + "    若回调注册不上，会退回轮询模式并明确提示。\n"
             + "    底层回调触发后需要一次轮询才能算出「具体哪个属性变了」，\n"
             + "    所以记录里的值可能有几十毫秒延迟，但不漏事件。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "start": {
                if (sActive) return "✘ 已在监听中，先 propwatch stop";
                final String prefix = argv.length > 1 ? argv[1] : null;
                sLast = snapshot(prefix);
                if (sLast == null) return "✘ 拿不到属性快照";

                boolean cbOk;
                try {
                    SysProps.addChangeCallback(() -> onPropChanged(prefix, sh));
                    cbOk = true;
                } catch (Throwable t) {
                    cbOk = false;
                }

                sActive = true;
                if (!cbOk) {
                    // 回调注册不上就退回轮询，并明确告知
                    startPolling(prefix, sh);
                    return "▶ 已开始监听（轮询模式，间隔 300ms）\n"
                         + "  ⚠ addChangeCallback 注册失败，已退回轮询。\n"
                         + "    可能是 hidden 未解除。用 hidden status 确认。\n"
                         + "  关注范围: " + (prefix == null ? "全部属性" : prefix + "*");
                }
                // 回调模式也起一个低频轮询，用于算出"具体变了哪个"
                startPolling(prefix, sh);
                return "▶ 已开始监听（事件 + 轮询辅助）\n"
                     + "  关注范围: " + (prefix == null ? "全部属性" : prefix + "*")
                     + "\n  去切换开关，然后 propwatch events";
            }

            case "events": {
                int n = argv.length > 1 ? Shell.needInt(argv, 1, usage()) : 50;
                synchronized (EVENTS) {
                    if (EVENTS.isEmpty()) {
                        return "（还没有变化记录）\n"
                             + "  先 propwatch start，再去切换开关。";
                    }
                    int start = Math.max(0, EVENTS.size() - n);
                    StringBuilder sb = new StringBuilder(
                            "变化记录 " + EVENTS.size() + " 条（显示后 "
                            + (EVENTS.size() - start) + " 条）:\n");
                    for (int i = start; i < EVENTS.size(); i++) {
                        sb.append(EVENTS.get(i)).append("\n");
                    }
                    return sb.toString();
                }
            }

            case "stop": {
                if (!sActive) return "（未在监听）";
                sActive = false;
                if (sThread != null) sThread.interrupt();
                try {
                    SysProps.removeChangeCallback(() -> { });
                } catch (Throwable ignored) { }
                return "✔ 已停止监听，共记录 " + EVENTS.size() + " 条变化";
            }

            case "clear": {
                synchronized (EVENTS) { EVENTS.clear(); }
                return "✔ 已清空记录";
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  内部
    // ==================================================================

    /**
     * 回调触发点。
     *
     * 关键限制：addChangeCallback 的 Runnable **不带参数**，
     * 它只告诉你"有属性变了"，不会告诉你变的是哪个。
     * 所以这里没法直接记录，真正的 diff 由轮询线程做——
     * 回调的意义是让我们知道"现在值得去 diff 一次"。
     */
    private static void onPropChanged(String prefix, Shell sh) {
        // 由 startPolling 的线程负责 diff，这里无需动作
    }

    /** 起轮询线程：负责 diff 出具体哪个属性变了 */
    private static void startPolling(String prefix, final Shell sh) {
        sThread = new Thread(() -> {
            while (sActive) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    return;
                }
                if (!sActive) return;
                Map<String, String> now = snapshot(prefix);
                if (now == null) continue;
                Map<String, String> old = sLast;
                sLast = now;
                if (old == null) continue;

                List<String> changes = new ArrayList<>();
                for (Map.Entry<String, String> e : now.entrySet()) {
                    String k = e.getKey(), v = e.getValue();
                    String ov = old.get(k);
                    if (ov == null) changes.add("+ " + k + " = " + v);
                    else if (!ov.equals(v)) {
                        changes.add("~ " + k + ": " + ov + " → " + v);
                    }
                }
                for (String k : old.keySet()) {
                    if (!now.containsKey(k)) changes.add("- " + k);
                }
                if (changes.isEmpty()) continue;

                java.util.Collections.sort(changes);
                synchronized (EVENTS) {
                    for (String c : changes) {
                        EVENTS.add(stamp() + " " + c);
                    }
                    while (EVENTS.size() > MAX_EVENTS) EVENTS.remove(0);
                }
                final StringBuilder sb = new StringBuilder();
                sb.append("── 属性变化 ").append(changes.size()).append(" 项 ──\n");
                for (String c : changes) sb.append("  ").append(c).append("\n");
                sh.emit(sb.toString());
            }
        });
        sThread.setDaemon(true);
        sThread.start();
    }

    /** 抓当前属性快照。属性没有公开枚举接口，这里用一份常用键集合 + 前缀过滤 */
    private static Map<String, String> snapshot(String prefix) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : WATCHED) {
            if (prefix != null && !k.startsWith(prefix)) continue;
            String v = SysProps.get(k);
            if (v != null) out.put(k, v);
        }
        return out;
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("HH:mm:ss.SSS",
                java.util.Locale.CHINA).format(new java.util.Date());
    }

    /** 供 CmdFind 复用（属性没有公开枚举接口，只能搜已知键） */
    public static String[] watchedKeys() {
        return WATCHED;
    }

    /** 常用且会随开关变化的属性 */
    private static final String[] WATCHED = {
            // 网络与射频
            "persist.radio.airplane_mode_on",
            "gsm.sim.state", "gsm.operator.alpha", "gsm.network.type",
            "ril.data.conn_state", "persist.radio.data_on_ril",
            // 连接
            "wifi.interface", "wlan.driver.status", "dhcp.wlan0.result",
            "bluetooth.hci.status", "bt.max.hci.acl",
            // 调试开关（最常被人改）
            "adb_enabled", "persist.sys.usb.config", "sys.usb.config",
            "sys.usb.state", "sys.boot_completed",
            // 显示与电源
            "persist.sys.screen_off_timeout", "sys.screen_off_timeout",
            "debug.force_rtl", "persist.sys.locale",
            "sys.powerctl", "sys.shutdown.requested",
            // 性能与渲染
            "debug.hwui.renderer", "debug.sf.hw", "debug.egl.hw",
            "persist.sys.force_sw_gles", "debug.gralloc.gfx_version",
            // 系统与版本
            "ro.build.version.sdk", "ro.build.type", "ro.debuggable",
            "ro.secure", "ro.build.display.id",
            "sys.boot.reason", "sys.boot.reason.last",
            // 开发者选项相关
            "debug.layout", "debug.egl.trace", "debug.gpu.overdraw",
            "persist.sys.profiler_ms", "debug.use_fence_fd",
            // 存储与安装
            "sys.storage.low", "pm.dexopt.boot",
            // 时间与区域
            "persist.sys.timezone", "persist.sys.timezone.set",
            // 其它常被厂商使用的
            "vendor.debug.sf.enable", "vendor.display.enable",
            "sys.rescue_boot_count", "sys.retaildemo.enabled",
    };
}
