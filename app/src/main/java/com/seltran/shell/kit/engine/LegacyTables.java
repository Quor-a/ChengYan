package com.seltran.shell.kit.engine;

/**
 * Settings 遗留表 —— 由 tools/gen_legacy_tables.py 从官方源码生成。
 *
 * 来源: DatabaseHelper.java（mValidTables）
 *       SettingsProvider.java（REMOVED_LEGACY_TABLES）
 * 不要手工编辑。
 *
 * ── 三档行为 ──
 *
 * URI 第一段（表名）要过两道检查，在两个不同文件里:
 *
 *   1. DatabaseHelper.isValidTable()  → mValidTables
 *      不过就抛 IllegalArgumentException("Bad root path: ...")
 *
 *   2. SettingsProvider.query() 开头
 *        if (REMOVED_LEGACY_TABLES.contains(args.table))
 *            return new MatrixCursor(normalizedProjection, 0);
 *      命中就返回**空 Cursor**，不报错。
 *
 * 于是同样"查不到数据"，有的报错有的不报错 —— 差异很隐蔽。
 */
public final class LegacyTables {

    public static final int LIVE = 0;          // 正常读写
    public static final int SILENT_EMPTY = 1;  // URI 合法，query 返回空
    public static final int REJECTED = 2;      // URI 不合法，抛异常

    /** 表名 → 行为档位 */
    private static final java.util.Map<String, Integer> MAP =
            new java.util.LinkedHashMap<>();
    private static final String[] DESC = {
        "正常读写",
        "URI 合法，但 query 返回**空 Cursor**（不报错）",
        "URI 不合法 → IllegalArgumentException",
    };

    static {
        MAP.put("android_metadata", 1);
        MAP.put("bluetooth_devices", 1);
        MAP.put("bookmarks", 2);
        MAP.put("favorites", 1);
        MAP.put("global", 0);
        MAP.put("old_favorites", 1);
        MAP.put("secure", 0);
        MAP.put("system", 0);
    }

    private LegacyTables() { }

    public static java.util.Map<String, Integer> all() { return MAP; }

    public static int kindOf(String table) {
        Integer v = MAP.get(table);
        return v == null ? -1 : v;
    }

    public static String descOf(int kind) {
        return (kind >= 0 && kind < DESC.length) ? DESC[kind] : "未知";
    }

    /**
     * 在 REMOVED_LEGACY_TABLES 里但不在 mValidTables 里的表。
     * 这类会走到 REJECTED 档（直接抛异常），而不是静默返回空。
     *   bookmarks
     */
    public static String[] rejectedOnly() {
        return new String[] {"bookmarks"};
    }
}
