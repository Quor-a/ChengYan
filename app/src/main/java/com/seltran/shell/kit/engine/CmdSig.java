package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * sig —— 查 AIDL 方法的完整签名（含参数类型）。
 *
 * ── 解决什么问题 ──
 *
 * binder call 要写成这样：
 *     binder call power reboot b:0 s: b:0
 *                              ↑    ↑
 * 这两个类型从哪来？以前只能去翻 AIDL 源码。
 *
 * TransactionCodes 只有方法名 → 事务码和参数**个数**，没有类型。
 * 现在 MethodSigs 从官方 AIDL 里把类型也抽出来了，直接在设备上查。
 *
 * ── 顺带解决另一个问题 ──
 *
 * 3246 个方法里有 1334 个参数含复杂类型（Parcelable / List / 自定义接口）。
 * 这类参数不是 writeInt/writeString 能搞定的，得自己构造 Parcelable
 * 再 writeParcelable。所以本命令会明确标出来，避免白费劲。
 */
public final class CmdSig implements Shell.Command {

    public String name() { return "sig"; }
    public String desc() { return "★ 查 AIDL 方法签名（含参数类型，直接给 binder call 用）"; }
    public String usage() {
        return "sig <服务名> <方法名>       查一个方法的签名\n"
             + "sig <服务名>                列出该服务全部方法的签名\n"
             + "sig simple <服务名>         只列能用基础类型直接调的\n"
             + "sig ifaces                  列出收录了签名的接口\n"
             + "\n"
             + "── 类型简写码 ──\n"
             + "  i=int  l=long  f=float  d=double  s=String  b=boolean\n"
             + "  o=复杂类型（Parcelable/List/接口，需自行构造）\n"
             + "  v=void（只出现在返回位）\n"
             + "  带 [] 表示数组\n"
             + "\n"
             + "── 输出里有什么 ──\n"
             + "  · 原始 AIDL 类型（如 boolean,String,boolean）\n"
             + "  · 简写码（如 bsb）\n"
             + "  · 事务码\n"
             + "  · ★ 可直接复制的 binder call 示例\n"
             + "\n"
             + "例:\n"
             + "  sig power reboot\n"
             + "  sig power simple\n"
             + "\n"
             + "数据来源: AOSP android16-release 官方 AIDL，\n"
             + "          由 tools/gen_method_sigs.py 自动生成。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String first = Shell.need(argv, 0, usage());

        if (first.equals("ifaces")) {
            List<String> keys = new ArrayList<>(MethodSigs.interfaceNames());
            Collections.sort(keys);
            StringBuilder sb = new StringBuilder(
                    "收录签名的接口 " + keys.size() + " 个:\n\n");
            for (String k : keys) {
                sb.append(String.format("  %-30s %4d 个方法%n",
                        k, TransactionCodes.countOf(k)));
            }
            return sb.toString();
        }

        // sig simple <服务名>
        boolean onlySimple = false;
        String svc;
        if (first.equals("simple")) {
            onlySimple = true;
            svc = Shell.need(argv, 1, usage());
        } else {
            svc = first;
        }

        String iface = CmdsCore.ifaceOf(svc);
        if (iface == null) {
            return "✘ 服务 " + svc + " 没有收录事务码表\n"
                 + "  用 service list 看实际服务名，或 sig ifaces 看收录了哪些。";
        }

        // 单个方法
        if (argv.length > (onlySimple ? 2 : 1)) {
            String method = argv[onlySimple ? 2 : 1];
            return one(iface, svc, method);
        }
        return all(iface, svc, onlySimple);
    }

    private static String one(String iface, String svc, String method) {
        String sig = MethodSigs.sig(iface, method);
        String raw = MethodSigs.raw(iface, method);
        String ret = MethodSigs.ret(iface, method);
        int code = TransactionCodes.code(iface, method);

        if (sig == null && raw == null) {
            return "✘ " + iface + " 里没有方法 " + method + "\n"
                 + "  用 sig " + svc + " 列出全部方法。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(iface).append(".").append(method).append(" ──\n");
        sb.append(Shell.kv("原始 AIDL 参数", raw == null ? "(无)" : raw));
        sb.append(Shell.kv("类型简写", sig == null ? "(无参数)" : sig));
        sb.append(Shell.kv("返回值", ret == null ? "?" : typeName(ret)));
        sb.append(Shell.kv("事务码", code < 0 ? "未收录" : String.valueOf(code)));
        sb.append(Shell.kv("可直接手写", MethodSigs.isSimple(iface, method)));

        sb.append("\n");
        if (code >= 0) {
            sb.append("可直接复制:\n  binder call ").append(svc).append(" ")
              .append(method);
            if (sig != null && !sig.isEmpty()) {
                sb.append(" ").append(exampleArgs(sig));
            }
            sb.append("\n");
        }
        if (!MethodSigs.isSimple(iface, method)) {
            sb.append("\n⚠ 参数含复杂类型，不能只靠 i:/s: 这类前缀。\n")
              .append("  这类参数要先构造 Parcelable 再 writeParcelable，\n")
              .append("  手写 Parcel 的成本高，建议改用 reflect 或 asInterface。\n");
        }
        return sb.toString();
    }

    private static String all(String iface, String svc, boolean onlySimple) {
        Map<String, Integer> tbl = TransactionCodes.table(iface);
        if (tbl.isEmpty()) {
            return "✘ " + iface + " 没有收录事务码表";
        }
        List<String> names = new ArrayList<>(tbl.keySet());

        StringBuilder sb = new StringBuilder();
        int shown = 0, skipped = 0;
        for (String m : names) {
            String sig = MethodSigs.sig(iface, m);
            boolean simple = MethodSigs.isSimple(iface, m);
            if (onlySimple && !simple) {
                skipped++;
                continue;
            }
            if (shown >= 60) {
                skipped += onlySimple ? 0 : 1;
                continue;
            }
            String ret = MethodSigs.ret(iface, m);
            sb.append(String.format("  %-40s %-8s → %-4s 码=%d%n",
                    m, sig == null ? "" : sig,
                    ret == null ? "?" : ret,
                    tbl.get(m)));
            if (!simple) sb.append("                                             ↑ 含复杂类型\n");
            shown++;
        }
        String title = "── " + iface + "（" + svc + "）";
        if (onlySimple) {
            title += " 可直接手写的方法 " + shown + " 个";
        } else {
            title += " 共 " + names.size() + " 个方法";
        }
        title += " ──\n\n";
        sb.insert(0, title);
        if (skipped > 0) {
            sb.append("\n  … 省略 ").append(skipped).append(" 个");
            if (onlySimple) sb.append("（含复杂类型的，加不加 simple 都能看到）");
            sb.append("\n");
        }
        sb.append("\n  查单个: sig ").append(svc).append(" <方法名>");
        return sb.toString();
    }

    /** 按类型码生成示例参数，方便直接复制 */
    private static String exampleArgs(String sig) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sig.length(); i++) {
            char c = sig.charAt(i);
            if (i > 0) sb.append(" ");
            switch (c) {
                case 'i': sb.append("i:0"); break;
                case 'l': sb.append("l:0"); break;
                case 'f': sb.append("f:0"); break;
                case 'd': sb.append("d:0"); break;
                case 's': sb.append("s:"); break;
                case 'b': sb.append("b:0"); break;
                case 'o': sb.append("?<复杂类型>"); break;
                case '[': /* 数组标记，跟在前一个类型后 */ break;
                default: sb.append("?");
            }
        }
        return sb.toString();
    }

    private static String typeName(String code) {
        switch (code) {
            case "i": return "int";
            case "l": return "long";
            case "f": return "float";
            case "d": return "double";
            case "s": return "String";
            case "b": return "boolean";
            case "v": return "void";
            case "o": return "复杂类型";
            default: return code;
        }
    }
}
