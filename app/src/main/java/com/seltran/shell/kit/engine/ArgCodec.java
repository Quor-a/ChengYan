package com.seltran.shell.kit.engine;

/**
 * 实参串编码 —— 由 tools/gen_arg_codec.py 生成，**不要手工编辑**。
 *
 * server 与 App 是两个独立进程、独立编译，但必须对同一串 vals 得出
 * 完全相同的切分结果。所以这份代码由生成器产出两个字节级一致的副本
 * （只有 package 行不同），verify_all.sh 会校验一致性。
 *
 * ── 编码 ──
 *     \,  → 字面逗号
 *     \\  → 字面反斜杠
 *     未转义的 , → 分隔符
 *
 * 旧实现用 split(",")，String 实参里含逗号就传不进去。
 * 更糟的是版本混用: 新 App 发 "a\,b,c" 给旧 dex，旧 dex 按逗号切成
 * ["a\\", "b", "c"] —— 若参数个数恰好对上，**不报任何错，实参被悄悄改掉**。
 * 所以编码格式属于协议的一部分，ENCODING 变了必须 bump 版本号。
 */
public final class ArgCodec {

    /** 编码格式标识。属于**协议指纹**的一部分，变更必须 bump 版本。 */
    public static final String ENCODING = "escaped-comma-v1";

    /**
     * 按未转义逗号切分，并反转义。
     *
     * 空串保留（空 String 是合法实参）；但整个输入为空时返回 0 个参数
     * —— 这是无参调用约定，不能退化成 1 个空串实参。
     */
    public static String[] split(String s) {
        if (s == null || s.isEmpty()) {
            return new String[0];
        }
        java.util.List<String> out = new java.util.ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                // 反斜杠后的字符一律按字面量收下（含 \, 和 \\）
                cur.append(s.charAt(++i));
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());           // ★ 保留尾部空串，Java split 会丢
        return out.toArray(new String[0]);
    }

    /** 转义并拼接，供测试/调用方构造 vals。 */
    public static String join(String[] parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escape(parts[i]));
        }
        return sb.toString();
    }

    /** 转义一个实参值。 */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == ',') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private ArgCodec() { }
}
