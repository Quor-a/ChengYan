package com.seltran.shell.kit.engine;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

/**
 * 签名与包深度信息命令组。
 *
 * 这一组回答一个很实际的问题：**我到底有没有系统签名？**
 *
 * 常见误解是"把 Settings 的代码抄进 App 就能拿到系统权限"。
 * 真相是能力来自签名匹配，而签名匹配只看一件事：
 * 你的 APK 签名证书，和定义该权限的包（通常是 android，即 framework）
 * 的签名证书，是不是同一份。
 *
 * 所以这里做的事很直接：把两边证书都算出来，摆在一起比对。
 */
public final class CmdsSig {

    public static void register(Shell sh) {
        sh.register(new CmdSign());
        sh.register(new CmdPkgInfo());
    }

    // ==================================================================
    //  sign — 签名比对
    // ==================================================================

    static class CmdSign implements Shell.Command {
        public String name() { return "sign"; }
        public String desc() { return "★ 查看并比对签名，确认有没有系统签名"; }
        public String usage() {
            return "sign self                  本 App 的签名证书\n"
                 + "sign framework              framework(android) 的签名\n"
                 + "sign cmp                    ★ 比对两者是否一致\n"
                 + "sign pkg <包名>              指定包的签名\n"
                 + "sign all                    列出全部已装包的签名指纹\n"
                 + "\n"
                 + "── 为什么这条命令重要 ──\n"
                 + "Android 的 signature 级权限，比的是:\n"
                 + "    你的 APK 签名证书  ==  定义该权限的包的签名证书\n"
                 + "两边都在本机，纯本地比对，跟网络无关。\n"
                 + "\n"
                 + "sign cmp 会直接告诉你: 一致 → signature 权限会放行；\n"
                 + "                      不一致 → 你在普通第三方 App 这一档。\n"
                 + "\n"
                 + "注: 手机上只有公钥证书，没有私钥。\n"
                 + "    从公钥反推私钥在现有算力下做不到，这是整套体系的基础。";
        }

        @SuppressLint("PackageManagerGetSignatures")
        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            PackageManager pm = sh.context().getPackageManager();
            String selfPkg = sh.context().getPackageName();

            switch (sub) {
                case "self":
                    return describe(pm, selfPkg, "本 App");

                case "framework": {
                    // framework-res / system 的签名，用 "android" 这个包代表
                    StringBuilder sb = new StringBuilder();
                    sb.append(describe(pm, "android", "framework(android)"));
                    return sb.toString();
                }

                case "cmp": {
                    String a = fingerprint(pm, selfPkg);
                    String b = fingerprint(pm, "android");
                    StringBuilder sb = new StringBuilder();
                    sb.append("── 签名比对 ──\n");
                    sb.append(Shell.kv("本 App", a == null ? "读不到" : a));
                    sb.append(Shell.kv("framework", b == null ? "读不到" : b));
                    boolean same = a != null && a.equals(b);
                    sb.append("\n");
                    if (same) {
                        sb.append("✔ 一致 —— 你拥有平台签名\n")
                          .append("  signature 级权限会放行（WRITE_SECURE_SETTINGS、\n")
                          .append("  REBOOT、DEVICE_POWER、FORCE_STOP_PACKAGES 等）\n")
                          .append("  通常只可能出现在：模拟器 / 自编译 AOSP / 用 AOSP test key 的 ROM");
                    } else {
                        sb.append("✘ 不一致 —— 你是普通第三方 App\n")
                          .append("  所有 protectionLevel 含 signature 的权限都会:\n")
                          .append("    · 安装时被拒（不是运行时弹窗，是根本不给）\n")
                          .append("    · 手动调用时抛 SecurityException\n")
                          .append("\n")
                          .append("  想拿到只有两条路:\n")
                          .append("    1. 用 AOSP 公开 test key 重签（仅对模拟器/自编译 ROM 有效）\n")
                          .append("    2. 预装进 /system/priv-app（只对 privileged 档有效）");
                    }
                    return sb.toString();
                }

                case "pkg": {
                    String pkg = Shell.need(argv, 1, usage());
                    return describe(pm, pkg, pkg);
                }

                case "all": {
                    List<PackageInfo> ps = pm.getInstalledPackages(
                            PackageManager.GET_SIGNING_CERTIFICATES);
                    StringBuilder sb = new StringBuilder(
                            "已装 " + ps.size() + " 个包，按签名指纹分组:\n\n");
                    // 按指纹分组，同签名的归到一起 —— 能看出共享 UID 的簇
                    java.util.Map<String, List<String>> groups =
                            new java.util.LinkedHashMap<>();
                    for (PackageInfo pi : ps) {
                        String fp = fingerprint(pm, pi.packageName);
                        if (fp == null) continue;
                        String key = fp.substring(0, 16);
                        groups.computeIfAbsent(key, k -> new ArrayList<>())
                              .add(pi.packageName);
                    }
                    List<String> keys = new ArrayList<>(groups.keySet());
                    keys.sort((x, y) ->
                            Integer.compare(groups.get(y).size(), groups.get(x).size()));
                    for (String k : keys) {
                        List<String> members = groups.get(k);
                        sb.append("── ").append(k).append("…  ")
                          .append(members.size()).append(" 个包\n");
                        int n = 0;
                        for (String m : members) {
                            if (n++ >= 8) {
                                sb.append("     … 其余 ").append(members.size() - n + 1)
                                  .append(" 个\n");
                                break;
                            }
                            sb.append("     ").append(m).append("\n");
                        }
                        sb.append("\n");
                    }
                    sb.append("签名相同的包之间可以共享 UID / 互相授予 signature 权限，\n")
                      .append("这是同一厂商自家应用能互调内部接口的原因。");
                    return sb.toString();
                }

                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        /** 取签名证书的 SHA-256 */
        private static String fingerprint(PackageManager pm, String pkg) {
            try {
                byte[] cert = firstCert(pm, pkg);
                if (cert == null) return null;
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] d = md.digest(cert);
                StringBuilder sb = new StringBuilder();
                for (byte b : d) sb.append(String.format("%02x", b));
                return sb.toString();
            } catch (Throwable t) {
                return null;
            }
        }

        /** 取第一个签名证书的原始 DER 字节 */
        private static byte[] firstCert(PackageManager pm, String pkg) {
            try {
                PackageInfo pi;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                    if (pi.signingInfo == null) return null;
                    Signature[] sigs = pi.signingInfo.getApkContentsSigners();
                    if (sigs == null || sigs.length == 0) return null;
                    return sigs[0].toByteArray();
                } else {
                    @SuppressLint("PackageManagerGetSignatures")
                    PackageInfo old = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                    if (old.signatures == null || old.signatures.length == 0) return null;
                    return old.signatures[0].toByteArray();
                }
            } catch (Throwable t) {
                return null;
            }
        }

        private static String describe(PackageManager pm, String pkg, String label) {
            byte[] cert = firstCert(pm, pkg);
            if (cert == null) return "✘ 读不到签名: " + pkg;
            StringBuilder sb = new StringBuilder();
            sb.append("── ").append(label).append(" ──\n");
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                String sha256 = hex(md.digest(cert));
                sb.append(Shell.kv("SHA-256", sha256));
                MessageDigest md1 = MessageDigest.getInstance("SHA-1");
                sb.append(Shell.kv("SHA-1", hex(md1.digest(cert))));

                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                InputStream is = new ByteArrayInputStream(cert);
                X509Certificate x = (X509Certificate) cf.generateCertificate(is);
                sb.append(Shell.kv("颁发者", x.getIssuerDN().getName()));
                sb.append(Shell.kv("主体", x.getSubjectDN().getName()));
                sb.append(Shell.kv("有效期", x.getNotBefore() + " ~ " + x.getNotAfter()));
                sb.append(Shell.kv("序列号", x.getSerialNumber().toString(16)));
            } catch (Throwable t) {
                sb.append("（解析证书失败: ").append(t.getMessage()).append("）\n");
            }
            return sb.toString();
        }

        private static String hex(byte[] b) {
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        }
    }

    // ==================================================================
    //  pkginfo — 包的深度信息
    // ==================================================================

    static class CmdPkgInfo implements Shell.Command {
        public String name() { return "pkginfo"; }
        public String desc() { return "查看单个包的完整信息（含系统/特权判定）"; }
        public String usage() {
            return "pkginfo <包名>          完整信息\n"
                 + "pkginfo sys            列出所有系统应用\n"
                 + "pkginfo priv           列出所有特权应用(/system/priv-app)\n"
                 + "\n"
                 + "── 关键字段 ──\n"
                 + "  系统应用      FLAG_SYSTEM，装在系统分区\n"
                 + "  特权应用      PRIVATE_FLAG_PRIVILEGED，能拿 privileged 档权限\n"
                 + "  共享 UID      和其它包共用一个 UID 时可互访数据\n"
                 + "  targetSdk     影响运行时权限与隐藏 API 限制\n"
                 + "\n"
                 + "privileged 档（signature|privileged）的权限，\n"
                 + "只要预装进 /system/priv-app 就能拿到，不需要签名匹配。\n"
                 + "纯 signature 档则必须签名一致，priv-app 也没用。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            PackageManager pm = sh.context().getPackageManager();

            if (sub.equals("sys") || sub.equals("priv")) {
                boolean wantPriv = sub.equals("priv");
                List<PackageInfo> ps = pm.getInstalledPackages(0);
                StringBuilder sb = new StringBuilder();
                int n = 0;
                for (PackageInfo pi : ps) {
                    ApplicationInfo ai = pi.applicationInfo;
                    boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean isPriv = isPrivileged(ai);
                    if (wantPriv ? !isPriv : !isSys) continue;
                    n++;
                    sb.append(String.format("  %-46s uid=%-6d%s%n",
                            pi.packageName, ai.uid,
                            isPriv ? " [priv]" : ""));
                }
                sb.insert(0, (wantPriv ? "特权应用 " : "系统应用 ") + n + " 个:\n");
                if (wantPriv) {
                    sb.append("\n特权应用能拿 privileged 档权限（不需签名匹配，\n")
                      .append("但纯 signature 档仍需签名一致）。");
                }
                return sb.toString();
            }

            String pkg = sub;
            PackageInfo pi;
            try {
                pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            } catch (PackageManager.NameNotFoundException e) {
                return "✘ 找不到包: " + pkg;
            }
            ApplicationInfo ai = pi.applicationInfo;

            StringBuilder sb = new StringBuilder();
            sb.append("── ").append(pkg).append(" ──\n");
            sb.append(Shell.kv("版本", pi.versionName + " (" + pi.versionCode + ")"));
            sb.append(Shell.kv("UID", ai.uid));
            sb.append(Shell.kv("targetSdk", ai.targetSdkVersion));
            sb.append(Shell.kv("minSdk", ai.minSdkVersion));
            sb.append(Shell.kv("数据目录", ai.dataDir));
            sb.append(Shell.kv("APK 路径", ai.sourceDir));
            sb.append(Shell.kv("系统应用", (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0));
            sb.append(Shell.kv("特权应用", isPrivileged(ai)));
            sb.append(Shell.kv("调试模式", (ai.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0));
            sb.append(Shell.kv("已停止", (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0));
            sb.append(Shell.kv("首次安装", ts(pi.firstInstallTime)));
            sb.append(Shell.kv("最后更新", ts(pi.lastUpdateTime)));
            if (pi.sharedUserId != null) {
                sb.append(Shell.kv("共享 UID", pi.sharedUserId));
            }
            String[] req = pi.requestedPermissions;
            sb.append(Shell.kv("申请权限数", req == null ? 0 : req.length));
            return sb.toString();
        }

        private static String ts(long ms) {
            if (ms <= 0) return "未知";
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                    java.util.Locale.CHINA).format(new java.util.Date(ms));
        }
    }

    private CmdsSig() {
    }

    /**
     * ApplicationInfo.privateFlags 与 PRIVATE_FLAG_PRIVILEGED 都是 @hide：
     * 公开 SDK 里既没有这个字段也没有这个常量，直接写就是编译不过。
     *
     * 两个都反射读 —— 常量也反射读，是为了不把 AOSP 的实现细节（1 << 3）
     * 硬编码进来：万一某个 ROM 改了位定义，这里跟着系统走，不会静默误判。
     * 常量真的反射不到时才退回 AOSP 的已知值。
     */
    private static boolean isPrivileged(ApplicationInfo ai) {
        if (ai == null) return false;
        try {
            int flags = ApplicationInfo.class.getField("privateFlags").getInt(ai);
            int flagPriv;
            try {
                flagPriv = ApplicationInfo.class.getField("PRIVATE_FLAG_PRIVILEGED").getInt(null);
            } catch (Throwable ignored) {
                flagPriv = PRIVATE_FLAG_PRIVILEGED_FALLBACK;
            }
            return (flags & flagPriv) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** AOSP ApplicationInfo 里 PRIVATE_FLAG_PRIVILEGED = 1 << 3，仅作反射失败时的兜底。 */
    private static final int PRIVATE_FLAG_PRIVILEGED_FALLBACK = 1 << 3;
}
