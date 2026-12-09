package com.seltran.shell.kit.engine;

import android.os.Parcel;

import java.util.ArrayList;
import java.util.List;

/**
 * parcel —— 直接解剖一个 Parcel 的原始字节。
 *
 * ── 解决什么问题 ──
 *
 * binder call 拿到返回后，只能"试着按 int 读、按 String 读"——
 * 这是猜。碰到复杂返回值（Bundle、数组、Parcelable、嵌套结构），
 * 猜不出来，而且猜错了也不知道到底是哪种。
 *
 * 这条命令不猜：把 Parcel 的字节摊开，逐个位置尝试所有类型，
 * 全部列出来，你自己判断哪个读起来合理。
 *
 * ── 另一个用途 ──
 *
 * Parcel 是 Android IPC 的 wire format。看懂它的布局，
 * 就明白"手写 Parcel 直接 transact"到底往 Binder 驱动里写了什么。
 */
public final class CmdParcel implements Shell.Command {

    public String name() { return "parcel"; }
    public String desc() { return "★ 解剖 Parcel 原始字节：逐个位置尝试所有类型"; }
    public String usage() {
        return "parcel read <hex>          解析一段十六进制字节\n"
             + "parcel scan <hex>          从每个偏移起尝试所有类型（更全，也更噪）\n"
             + "parcel make <i:1 s:abc …>   造一段 Parcel 并输出 hex\n"
             + "parcel types               支持的类型前缀\n"
             + "\n"
             + "── 为什么需要 ──\n"
             + "binder call 的返回只能试读 int / String，是猜。\n"
             + "碰到 Bundle、数组、Parcelable，猜不出来。\n"
             + "\n"
             + "这条命令把字节摊开，每个位置尝试所有类型，全列出来。\n"
             + "你根据哪个读起来合理来判断——比如读出来是个人名，\n"
             + "那就是 String 而不是 int。\n"
             + "\n"
             + "── Parcel 布局常识 ──\n"
             + "  · 前 4 字节通常是数据长度（部分场景才有）\n"
             + "  · writeString 写的是: int32 长度 + UTF-16 内容 + 补零\n"
             + "  · writeInt 就是 4 字节\n"
             + "  · 所以同一个字节流按不同起点读，结果完全不同\n"
             + "\n"
             + "例:\n"
             + "  parcel make s:hello i:42\n"
             + "  parcel read 0b00000005680000006c0000006c0000006f0000002a000000\n"
             + "\n"
             + "hex 的来源是 binder call 输出里的「原始字节」行。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());

        switch (sub) {
            case "read": {
                byte[] data = parseHex(Shell.need(argv, 1, usage()));
                return read(data, false);
            }
            case "scan": {
                byte[] data = parseHex(Shell.need(argv, 1, usage()));
                return read(data, true);
            }
            case "make": {
                Parcel p = Parcel.obtain();
                try {
                    for (int i = 1; i < argv.length; i++) {
                        writeTyped(p, argv[i]);
                    }
                    byte[] raw = p.marshall();
                    StringBuilder sb = new StringBuilder();
                    sb.append("共 ").append(raw.length).append(" 字节:\n\n");
                    sb.append(toHex(raw)).append("\n\n");
                    sb.append(read(raw, false));
                    return sb.toString();
                } finally {
                    p.recycle();
                }
            }
            case "types":
                return "支持的类型前缀（parcel make / binder call 通用）:\n"
             + ArgTypes.help() + "\n"
                     + "\n"
                     + "binder call 里不加前缀时：能解析成整数就写 int，否则写 String。";
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  解析
    // ==================================================================

    /** 把 hex 字符串转成字节。容忍空格、0x 前缀、冒号 */
    private static byte[] parseHex(String s) {
        StringBuilder clean = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '0' && clean.length() == 0) {
                // 可能是 0x 前缀的第一个 0，先留着
            }
            if (Character.isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) {
                clean.append(c);
            }
        }
        String h = clean.toString();
        if (h.length() % 2 != 0) {
            throw new Shell.CmdException("hex 长度必须是偶数，当前 " + h.length()
                    + " 个字符（解析后）\n  原文: " + s);
        }
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            sb.append(String.format("%02x", b[i]));
            if ((i + 1) % 16 == 0) sb.append('\n');
            else if ((i + 1) % 4 == 0) sb.append(' ');
        }
        return sb.toString();
    }

    /**
     * 核心：把字节塞进 Parcel，从指定位置起尝试所有类型。
     *
     * 关键做法：每试一种类型都重新 setDataPosition 回到原点，
     * 因为 Parcel 的读指针是共享的，读一次就前进了。
     */
    private static String read(byte[] data, boolean scanAll) {
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(data.length).append(" 字节 ──\n\n");
        sb.append(toHex(data)).append("\n\n");

        if (data.length == 0) return sb.append("（空）").toString();

        // 先给一个"最可能"的读法：从 0 开始按顺序读
        sb.append("【从偏移 0 起，各类型的解释】\n");
        for (Reading r : readAt(data, 0)) {
            sb.append("  ").append(r.type).append(" = ").append(r.value).append("\n");
        }

        if (scanAll) {
            sb.append("\n【逐偏移扫描】\n");
            sb.append("  ").append("偏移  可读到的内容\n");
            int limit = Math.min(data.length, 64);
            for (int off = 0; off < limit; off += 4) {
                List<Reading> rs = readAt(data, off);
                StringBuilder line = new StringBuilder();
                for (Reading r : rs) {
                    if (r.value == null || r.value.equals("—")) continue;
                    line.append(r.type).append("=").append(r.value).append("  ");
                }
                sb.append(String.format("  %-6d %s%n", off,
                        line.length() == 0 ? "（读不出）" : line.toString().trim()));
            }
            sb.append("\n  注: 逐偏移扫描很噪，多数位置是无意义的数据。\n")
              .append("      找那种读出来像人话（包名、路径、数字）的位置。");
        }
        return sb.toString();
    }

    private static final class Reading {
        final String type;
        final String value;

        Reading(String type, String value) {
            this.type = type;
            this.value = value;
        }
    }

    /** 从指定偏移起，尝试所有类型。每次都 reset 读指针 */
    private static List<Reading> readAt(byte[] data, int offset) {
        List<Reading> out = new ArrayList<>();
        out.add(tryRead(data, offset, "int", p -> String.valueOf(p.readInt())));
        out.add(tryRead(data, offset, "long", p -> String.valueOf(p.readLong())));
        out.add(tryRead(data, offset, "float", p -> String.valueOf(p.readFloat())));
        out.add(tryRead(data, offset, "double", p -> String.valueOf(p.readDouble())));
        out.add(tryRead(data, offset, "String", Parcel::readString));
        out.add(tryRead(data, offset, "byte", p -> String.valueOf(p.readByte())));
        out.add(tryRead(data, offset, "String[]", p -> {
            // 有些结构开头就是长度字段，试着当长度读后面
            int n = p.readInt();
            if (n < 0 || n > 64) return null;
            StringBuilder sb = new StringBuilder("len=" + n + " → ");
            for (int i = 0; i < n; i++) {
                String s = p.readString();
                if (s == null) return null;
                sb.append(s).append(i < n - 1 ? "," : "");
            }
            return sb.toString();
        }));
        return out;
    }

    private interface Reader {
        String read(Parcel p) throws Throwable;
    }

    private static Reading tryRead(byte[] data, int offset, String type, Reader r) {
        Parcel p = Parcel.obtain();
        try {
            p.unmarshall(data, 0, data.length);
            p.setDataPosition(offset);
            String v = r.read(p);
            if (v == null) return new Reading(type, "—");
            return new Reading(type, v);
        } catch (Throwable t) {
            return new Reading(type, "—");
        } finally {
            p.recycle();
        }
    }

    // ==================================================================
    //  构造
    // ==================================================================

    private static void writeTyped(Parcel p, String spec) {
        ArgTypes.write(p, spec);
    }

}
