package com.seltran.shell.kit.engine;

/**
 * Settings 操作历史 —— 由 tools/gen_settings_history.py 生成。
 *
 * 来源: SettingsState.java
 * 不要手工编辑。
 *
 * ── 关键：只在 debuggable 构建上记录 ──
 *
 *     mHistoricalOperations =
 *             Build.IS_DEBUGGABLE ? new ArrayList<>(20) : null;
 *
 * 也就是说 **零售机上这个历史一直是空的**。
 * dumpsys settings 里的 "Historical operations" 段落不见，
 * 不是"没有操作"，而是压根没开记录。
 *
 * ── 环形缓冲，容量 20 ──
 *
 * dumpHistoricalOperations 只打印 时间戳 + 操作 + 键名，
 * **不打印当时的值和包名** —— 官方注释: 只能拿到当前值，
 * 打印出来会误导。
 */
public final class SettingsHistory {

    /** 环形缓冲容量 */
    public static final int CAPACITY = 20;
    /** 是否只在 debuggable 构建上记录 */
    public static final boolean DEBUGGABLE_ONLY = true;

    private static final String[] OPS = {
        "update",
        "delete",
        "persist",
        "initialize",
        "reset",
    };

    private static final String[] NOTES = {
        "写入/更新（insert 与 update 都记这个）",
        "删除",
        "持久化到磁盘",
        "初始化",
        "重置",
    };

    private SettingsHistory() { }

    public static String[] ops() { return OPS; }

    public static String[] notes() { return NOTES; }
}
