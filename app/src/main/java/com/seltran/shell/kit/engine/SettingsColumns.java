package com.seltran.shell.kit.engine;

/**
 * Settings query 支持的列 —— 由 tools/gen_settings_columns.py 生成。
 *
 * 来源: SettingsProvider.java（ALL_COLUMNS / appendSettingToCursor）
 *       Settings.java（NameValueTable 常量）
 * 不要手工编辑。
 *
 * ── 一个 @hide 列 ──
 *
 * is_preserved_in_restore 在源码里标了 @hide，所以大部分
 * 工具/教程只提 name 和 value。但 query 时**可以**要这一列，
 * 服务端真的会返回（appendSettingToCursor 里有对应分支）。
 *
 * ── 另一个坑：列写错是抛异常，不是忽略 ──
 *
 * normalizeProjection() 对每个列名做校验:
 *     if (!ArrayUtils.contains(ALL_COLUMNS, column))
 *         throw new IllegalArgumentException("Invalid column: " + column);
 * 所以传不存在的列名会抛异常 —— 这和很多 Provider 不同。
 */
public final class SettingsColumns {

    public static final class C {
        public final String name;
        public final boolean hidden;

        C(String name, boolean hidden) {
            this.name = name;
            this.hidden = hidden;
        }
    }

    private static final C[] LIST = {
        new C("_id", false),
        new C("name", false),
        new C("value", false),
        new C("is_preserved_in_restore", true),
    };

    private SettingsColumns() { }

    public static C[] all() { return LIST; }

    public static String[] names() {
        String[] r = new String[LIST.length];
        for (int i = 0; i < LIST.length; i++) r[i] = LIST[i].name;
        return r;
    }
}
