package com.seltran.server;

/**
 * 无线调试（Android 11+）的**设备侧只读诊断**。
 *
 * ── 这一层为什么存在 ──
 *
 * 主机脚本（tools/adb_wireless.sh）在电脑端跑，能看 adb devices 的状态；
 * 但设备侧「无线调试到底开没开、adbd 在监听哪个端口、IP 是多少」这些，
 * 普通 App 读不到（系统属性要权限）。经 shell UID 才读得到 —— 正是这条
 * 通道的用途。
 *
 * ── 最要紧的一件事：两个端口不是一回事 ──
 *
 *   配对端口: 开发者选项 →「使用配对码配对设备」弹窗里的那个，
 *              一次性、每次点都变，**不写进任何系统属性**。
 *   连接端口: 无线调试主页面「IP 地址与端口」，adbd 的 TLS 监听口，
 *              由 service.adb.tls.port 反映（AOSP adb_wifi.cpp 设置）。
 *
 * 把两者搞混是「无线连不上」最常见的原因。诊断输出里必须把这点写明。
 *
 * ── 只读 ──
 * 不 setprop、不 settings put、不改任何开关、不启停 adbd。
 * 开启无线调试、提供配对码，都必须由用户在开发者选项里做。
 */
final class AdbWifi {

    /** 命令执行器，由 ServerMain 注入（复用它已有的超时 + 审计）。 */
    interface Runner {
        String run(String cmd);
    }

    /**
     * 属性候选。不同 AOSP 版本 / 厂商 ROM 用的名字不完全一样，
     * 所以**逐个实测、只显示有值的**，不硬编码"应该用哪个"。
     */
    private static final String[] PROPS = {
            "service.adb.tls.port",          // ★ 连接端口（adb_wifi.cpp 设置）
            "persist.adb.tls_server.enable", // TLS server 开关
            "persist.adb.tls.port",
            "sys.adb.tls.port",
            "init.svc.adbd",                 // adbd 服务状态
            "ro.adb.secure",                 // 是否要求 RSA 认证
            "persist.adb.wifi.guid",         // 设备 GUID（mDNS 名字来源）
            "ro.build.version.sdk",
            "service.adb.tcp.port",          // 老式 adb tcpip 的端口
    };

    private static final String[] SETTINGS = {
            "adb_wifi_enabled",   // Settings.Global.ADB_WIFI_ENABLED
            "adb_enabled",
    };

    static String diagnose(Runner r) {
        StringBuilder sb = new StringBuilder();
        sb.append("── 无线调试 设备侧诊断（只读）──\n\n");
        sb.append("  执行身份: shell UID。以下全部是读取，不修改任何设置。\n");
        sb.append("  ★ 开启开关 / 拿配对码，必须你在开发者选项里手动做。\n\n");

        // ── 1) SDK 版本：决定该走哪条路 ──
        String sdk = clean(r.run("getprop ro.build.version.sdk"));
        int sdkInt = parseInt(sdk, -1);
        sb.append("── 1. 版本与路径 ──\n");
        if (sdkInt >= 30) {
            sb.append("  SDK ").append(sdkInt).append(" (Android 11+)：官方 TLS 无线调试可用\n");
            sb.append("  路径: adb pair <IP:配对端口> → adb connect <IP:连接端口>\n");
        } else if (sdkInt > 0) {
            sb.append("  SDK ").append(sdkInt).append(" (Android 10 及以下)\n");
            sb.append("  ⚠ 官方配对不可用，只能 adb tcpip 5555，\n");
            sb.append("    且**首次必须插 USB 引导**，重启后失效。\n");
        } else {
            sb.append("  SDK 读不到（getprop 可能被限制），无法判定路径\n");
        }
        sb.append('\n');

        // ── 2) 开关：三个证据分别列，不合并成一句「已开」 ──
        sb.append("── 2. 开关状态（三个独立证据）──\n");
        String gWifi = clean(r.run("settings get global adb_wifi_enabled"));
        String gAdb = clean(r.run("settings get global adb_enabled"));
        sb.append("  Settings.Global adb_wifi_enabled = ")
          .append(display(gWifi)).append('\n');
        sb.append("  Settings.Global adb_enabled       = ")
          .append(display(gAdb)).append('\n');

        String tlsEnable = prop(r, "persist.adb.tls_server.enable");
        String svc = prop(r, "init.svc.adbd");
        sb.append("  persist.adb.tls_server.enable    = ")
          .append(tlsEnable.isEmpty() ? "（无值）" : tlsEnable).append('\n');
        sb.append("  init.svc.adbd                    = ")
          .append(svc.isEmpty() ? "（无值）" : svc).append('\n');

        sb.append("  ⚠ 属性有值**不等于**无线调试当前开着：\n");
        sb.append("    service.adb.tls.port 可能是上次残留；\n");
        sb.append("    adb_enabled=1 也可能只是 USB 调试开着。\n");
        sb.append("    以开发者选项里的实际开关 + 页面显示的 IP:端口 为准。\n\n");

        // ── 3) 属性全表：逐个实测，只显示有值的 ──
        sb.append("── 3. adb 相关属性（逐个实测）──\n");
        int hit = 0;
        for (String k : PROPS) {
            String v = prop(r, k);
            if (!v.isEmpty()) {
                sb.append("  ").append(pad(k)).append(" = ").append(v).append('\n');
                hit++;
            }
        }
        if (hit == 0) {
            sb.append("  （一个都没读到 —— shell 可能被属性访问限制挡住了）\n");
        }
        sb.append("  共 ").append(hit).append('/').append(PROPS.length)
          .append(" 个有值；没列出的就是这台机器上没设置。\n\n");

        // ── 4) 连接端口 ──
        String connPort = prop(r, "service.adb.tls.port");
        sb.append("── 4. 连接端口（adbd TLS 监听口）──\n");
        sb.append("  service.adb.tls.port = ")
          .append(connPort.isEmpty() ? "（无值）" : connPort).append('\n');
        if (!connPort.isEmpty()) {
            sb.append("  → 主页面「IP 地址与端口」应显示 :").append(connPort).append('\n');
            sb.append("  → adb connect <设备IP>:").append(connPort).append('\n');
        } else {
            sb.append("  ⚠ 读不到：可能无线调试没开，或 adbd 尚未写入该属性。\n");
        }
        sb.append("  ★ 这个端口**不是**配对端口。配对弹窗里的端口是另一个，\n");
        sb.append("    一次性使用、每次点都变，**不写进任何系统属性**，\n");
        sb.append("    所以这里永远读不到它，也不该去找。\n\n");

        // ── 5) 实际监听端口（/proc/net/tcp，纯只读，实证） ──
        sb.append("── 5. 实际监听端口（/proc/net/tcp，实证）──\n");
        String listen = clean(r.run(
                "awk '$4==\"0A\"{print $2}' /proc/net/tcp /proc/net/tcp6 2>/dev/null "
              + "| sort -u | head -40"));
        String ports = parseListen(listen);
        if (ports.isEmpty()) {
            sb.append("  （没能解析出监听端口；/proc/net/tcp 可能不可读）\n");
        } else {
            sb.append("  LISTEN 端口: ").append(ports).append('\n');
            if (!connPort.isEmpty()) {
                sb.append("  对照 service.adb.tls.port=").append(connPort)
                  .append(ports.contains(connPort) ? " → 命中 ✔" : " → 未命中 ⚠")
                  .append('\n');
                sb.append("  未命中不一定是错：adbd 可能走 IPv6 或用了另一个 socket。\n");
            }
        }
        sb.append("  高位端口(37000–45000+) 是 Android 11+ 的临时 TLS 端口，\n");
        sb.append("  重启 / 切 WiFi / 关开无线调试后**会变** —— 别写死。\n\n");

        // ── 6) 设备 IP ──
        sb.append("── 6. 设备 IP（用于 host:port）──\n");
        String ips = clean(r.run(
                "ip -o -4 addr show 2>/dev/null | awk '{print $2, $4}' "
              + "| grep -v '^lo ' | head -8"));
        if (ips.isEmpty()) {
            ips = clean(r.run("getprop dhcp.wlan0.ipaddress"));
        }
        sb.append(ips.isEmpty() ? "  （读不到）\n" : "  " + ips.replace("\n", "\n  ") + "\n");
        sb.append("  ⚠ 手机和电脑必须**同一网段**；办公网/访客 WiFi 常开 AP 隔离，\n");
        sb.append("    互相访问不到。连不上时先用手机热点验证一下就能定位。\n\n");

        // ── 7) 端口会变 / mDNS ──
        sb.append("── 7. 端口会变，怎么不手抄 ──\n");
        sb.append("  电脑端: adb mdns services\n");
        sb.append("  找 _adb-tls-connect._tcp 那行，直接拿到当前 IP:端口。\n");
        sb.append("  或跑: tools/adb_wireless.sh mdns     （自动发现并连接）\n");
        sb.append("  配对成功后 RSA 密钥会被记住，之后**不用再 pair**，\n");
        sb.append("  只要 connect（端口变了就从 mdns 重新取）。\n\n");

        sb.append("── 下一步（电脑端）──\n");
        sb.append("  tools/adb_wireless.sh pair <IP:配对端口>    # 交互输 6 位码\n");
        sb.append("  tools/adb_wireless.sh up                    # 连接 + 推 dex + 起服务\n");
        sb.append("  ★ 本进程不会开启无线调试、不会改任何开关。\n");
        return sb.toString();
    }

    // ── helpers ──

    private static String prop(Runner r, String key) {
        String v = clean(r.run("getprop " + key));
        if (v.isEmpty() || "null".equalsIgnoreCase(v)
                || v.startsWith("✘") || v.startsWith("[超时]")) {
            return "";
        }
        return v;
    }

    private static String clean(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String ln : s.split("\n")) {
            String t = ln.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("[stderr]") || t.startsWith("✘")
                    || t.startsWith("[超时]") || t.startsWith("（无输出")) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString();
    }

    private static String display(String v) {
        if (v.isEmpty()) return "（读不到）";
        if ("null".equalsIgnoreCase(v)) return "null（该键未设置）";
        return v;
    }

    private static String parseListen(String lines) {
        StringBuilder sb = new StringBuilder();
        for (String ln : lines.split("\n")) {
            String t = ln.trim();
            int c = t.lastIndexOf(':');
            if (c < 0) continue;
            try {
                int p = Integer.parseInt(t.substring(c + 1).trim(), 16);
                if (p <= 0) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(p);
            } catch (NumberFormatException ignored) {
                // 不是十六进制端口，跳过
            }
        }
        return sb.toString();
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); }
        catch (Throwable t) { return def; }
    }

    private static String pad(String s) {
        StringBuilder b = new StringBuilder(s);
        while (b.length() < 34) b.append(' ');
        return b.toString();
    }

    private AdbWifi() { }
}
