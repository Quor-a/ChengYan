package com.seltran.shell.kit.engine;

import com.seltran.shell.kit.AmKeys;
import com.seltran.shell.kit.IntentKeys;
import com.seltran.shell.kit.PmKeys;
import com.seltran.shell.kit.UmKeys;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 常量表的统一访问层。
 *
 * ── 为什么抽出来 ──
 *
 * `keys`（查常量）和 `explain`（反查数字含义）都需要遍历常量表。
 * 之前 TABLES 数组只在 CmdKeys 里，explain 要用就得复制一份 ——
 * 一复制就会漂移（这个项目已经因为这个吃过两次亏：
 * 参数类型码四处各写一份、解码器发现逻辑两处各写一份）。
 *
 * ── 两类常量的差别 ──
 *
 *   int     IMPORTANCE_FOREGROUND = 100        ← 可以反查：给定 100 找名字
 *   String  META_HOME_ALTERNATE = "android…"   ← 只能正查
 *
 * 反查只对 int 有意义。String 常量在反查时直接跳过。
 *
 * ── 值的来源 ──
 *
 * 这些是编译期常量（public static final），值在编译时已固化成字面量，
 * 来自 AOSP 源码。好处是查得快（反射读静态字段即可）；
 * 代价是如果 ROM 厂商改了值，这里读到的是 AOSP 原值。
 * 这种情况极少见，但确实存在，所以反查结果要和 explain 的函数解码
 * 互为印证 —— 两者一致才最可信。
 */
public final class ConstTables {

    /** 表名 → 全限定类名（相对 com.seltran.shell.kit） */
    private static final String[][] TABLES = {
            {"global",  "SettingsKeys$Global"},
            {"secure",  "SettingsKeys$Secure"},
            {"system",  "SettingsKeys$System"},
            {"am",      "AmKeys"},
            {"um",      "UmKeys"},
            {"pm",      "PmKeys"},
            {"intent",  "IntentKeys"},
            {"am.proc", "AmKeys$RunningAppProcessInfo"},
    };

    public static final class Hit {
        public final String table;
        public final String name;
        public final Object value;

        Hit(String table, String name, Object value) {
            this.table = table;
            this.name = name;
            this.value = value;
        }
    }

    private ConstTables() { }

    public static String[] tableNames() {
        String[] out = new String[TABLES.length];
        for (int i = 0; i < TABLES.length; i++) out[i] = TABLES[i][0];
        return out;
    }

    public static int tableCount() { return TABLES.length; }

    /** 表名 → 类；未知返回 null */
    public static Class<?> table(String name) {
        String cls = null;
        for (String[] t : TABLES) {
            if (t[0].equals(name)) { cls = t[1]; break; }
        }
        if (cls == null) return null;
        try {
            return Class.forName("com.seltran.shell.kit." + cls);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 表在列表里的显示名（用于输出） */
    public static String displayName(String table) {
        for (String[] t : TABLES) {
            if (t[0].equals(table)) return t[1];
        }
        return table;
    }

    public static int countOf(String table) {
        Class<?> c = table(table);
        if (c == null) return 0;
        int n = 0;
        for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) n++;
        }
        return n;
    }

    /**
     * 反查：找出所有值等于 val 的 int 常量。
     *
     * 为什么只看 int：String 常量反查没有意义（给定 "android.settings.X"
     * 找名字属于 keys find 的活儿，不是这里要解决的）。
     *
     * 同一个数字在不同类里含义不同（100 既是 IMPORTANCE_FOREGROUND
     * 也可能是别的），所以全部返回，让调用方一起展示。
     */
    public static List<Hit> byValue(long val) {
        List<Hit> out = new ArrayList<>();
        for (String[] t : TABLES) {
            Class<?> c = table(t[0]);
            if (c == null) continue;
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) continue;
                Class<?> type = f.getType();
                if (type != int.class && type != Integer.class
                        && type != long.class && type != Long.class) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v == null) continue;
                    long lv = ((Number) v).longValue();
                    if (lv == val) out.add(new Hit(t[0], f.getName(), v));
                } catch (Throwable ignored) { }
            }
        }
        return out;
    }

    /**
     * 正查：名字（或值）含关键字的常量。
     * 供 keys find 复用，口径与反查一致。
     */
    public static List<Hit> search(String table, String kw) {
        List<Hit> out = new ArrayList<>();
        Class<?> c = table(table);
        if (c == null) return out;
        String lower = kw.toLowerCase();
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(null);
                String vs = String.valueOf(v);
                if (f.getName().toLowerCase().contains(lower)
                        || vs.toLowerCase().contains(lower)) {
                    out.add(new Hit(table, f.getName(), v));
                }
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /** 列出某表全部常量 */
    public static List<Hit> allOf(String table) {
        List<Hit> out = new ArrayList<>();
        Class<?> c = table(table);
        if (c == null) return out;
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                out.add(new Hit(table, f.getName(), f.get(null)));
            } catch (Throwable ignored) { }
        }
        out.sort((a, b) -> a.name.compareTo(b.name));
        return out;
    }
}
