package com.seltran.shell.kit.engine;

/**
 * adbwifi —— 无线调试（Android 11+）诊断，App 侧入口。
 *
 * ── 两条路，绝不假装 ──
 *
 *   已连 shell 通道 → 走 TRANSACT_WIFI，拿**设备侧实测**（属性 / 监听端口 / IP）
 *   没连           → 明确说"读不到系统属性"，给电脑端操作指引
 *
 * 普通 App 读不到 service.adb.tls.port 这类系统属性，这不是命令坏了，
 * 是权限分层。不假装能读，也不把「读不到」包装成「无线调试没开」。
 *
 * ── 权限边界 ──
 * 本命令**不开启无线调试、不改任何开关、不索取配对码**。
 * 那一步必须由用户在开发者选项里手动完成 —— 这是 Android 的设计，
 * 不是本项目的限制。
 */
public final class CmdAdbWifi implements Shell.Command {

    public String name() { return "adbwifi"; }
    public String desc() {
        return "★ 无线调试诊断：设备侧属性/端口实测 + 两端口区别（只读）";
    }

    public String usage() {
        return "adbwifi                    ★ 设备侧完整诊断（需已连 shell 通道）\n"
             + "adbwifi ports              两个端口的区别（纯说明，不需通道）\n"
             + "adbwifi host               电脑端无线一条龙操作指引\n"
             + "\n"
             + "── 只读承诺 ──\n"
             + "  不开无线调试、不改开关、不索取配对码、不 setprop。\n"
             + "  开启开关和拿配对码必须你在开发者选项里手动做。\n"
             + "\n"
             + "── 未连 shell 时 ──\n"
             + "  App 读不到系统属性，命令会明确说明并给电脑端指引，\n"
             + "  不会把「读不到」误报成「无线调试没开」。\n";
    }

    public String exec(String[] argv, Shell sh) {
        // 引擎契约：argv 已剥掉命令名本身，argv[0] 就是子命令。
        // （上游这份实现是按「argv 含命令名」写的，签名与取值都差一位，移植时一并校正。）
        String sub = argv.length > 0 ? argv[0] : "";
        if ("ports".equals(sub)) return ports();
        if ("host".equals(sub))  return host();
        if (!sub.isEmpty()) {
            throw new Shell.CmdException(
                    "未知子命令: " + sub + "（可用: ports / host，或直接 adbwifi）");
        }

        String r = ShellBridgeProvider.adbWifi();
        if (r != null) return r;

        // ── 本地降级：明确说读不到，不假装 ──
        StringBuilder sb = new StringBuilder();
        sb.append("── 无线调试诊断 ──\n\n");
        sb.append("  ⚠ 未连 shell 通道，设备侧属性读不到。\n");
        sb.append("     这**不是**「无线调试没开」——普通 App 无权读\n");
        sb.append("     service.adb.tls.port 这类系统属性。\n\n");
        sb.append("  想拿设备侧实测，先在电脑端建立通道：\n");
        sb.append("     tools/adb_wireless.sh pair <IP:配对端口>\n");
        sb.append("     tools/adb_wireless.sh up\n");
        sb.append("  然后回到这里再跑 adbwifi。\n\n");
        sb.append("  ── 现在就能看的（不需要通道）──\n");
        sb.append("     adbwifi ports     两个端口的区别\n");
        sb.append("     adbwifi host      电脑端完整步骤\n\n");
        sb.append(ports());
        return sb.toString();
    }

    private static String ports() {
        return "── 两个端口，不是同一个 ──\n\n"
             + "  配对端口\n"
             + "    开发者选项 →「使用配对码配对设备」弹窗里那个\n"
             + "    一次性、每次点都变、**不写进任何系统属性**\n"
             + "    用于 adb pair <IP:配对端口>，随后交互输 6 位码\n\n"
             + "  连接端口\n"
             + "    无线调试主页面「IP 地址与端口」\n"
             + "    adbd 的 TLS 监听口，service.adb.tls.port 反映它\n"
             + "    用于 adb connect <IP:连接端口>\n"
             + "    高位临时端口(37000–45000+)，重启 / 切 WiFi / 关开开关后会变\n\n"
             + "  ★ 把两者搞混是「无线连不上」最常见的原因。\n"
             + "    配对成功后 RSA 密钥被记住，之后只需 connect，不用再 pair。\n"
             + "    端口变了别手抄：adb mdns services 看 _adb-tls-connect._tcp。\n";
    }

    private static String host() {
        return "── 电脑端无线一条龙（Android 11+）──\n\n"
             + "  前提（必须手动，代码代做不了）:\n"
             + "    开发者选项 → 打开「无线调试」\n"
             + "    手机和电脑同一网段（办公网常开 AP 隔离，\n"
             + "      连不上时先用手机热点验证即可定位）\n\n"
             + "  1  配对（一次性，RSA 密钥会被记住）\n"
             + "     点「使用配对码配对设备」，记下弹窗的 IP:端口\n"
             + "     tools/adb_wireless.sh pair 192.168.1.50:42709\n"
             + "     然后按提示输屏幕上的 6 位码\n"
             + "     ⚠ 这里填的是**配对端口**，不是主页面的连接端口\n\n"
             + "  2  连接 + 推 dex + 起服务端（一条龙）\n"
             + "     tools/adb_wireless.sh up\n"
             + "     端口会变，脚本会先试 adb mdns services 自动发现\n"
             + "     也可显式给: tools/adb_wireless.sh up 192.168.1.50:37123\n\n"
             + "  3  回到 App 跑 adbwifi 看设备侧实测\n\n"
             + "  其他:\n"
             + "     tools/adb_wireless.sh devices    当前设备列表\n"
             + "     tools/adb_wireless.sh mdns       自动发现并连接\n"
             + "     tools/adb_wireless.sh diag       电脑端设备诊断\n"
             + "     tools/adb_wireless.sh stop       停掉设备侧服务端\n\n"
             + "  ── 边界 ──\n"
             + "  Android 10 及以下没有官方配对，只能 USB 引导 adb tcpip 5555，\n"
             + "  且重启后失效。本脚本不自动做那条路。\n"
             + "  重启设备 / 切 WiFi / 关开无线调试后端口会变，重新 mdns 即可。\n";
    }
}
