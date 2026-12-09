package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings 键的迁移表。
 *
 * ── 官方源码里的机制 ──
 *
 * `Settings.System` 的 `getStringForUser()` 开头就是：
 *
 *     if (MOVED_TO_SECURE.contains(name)) {
 *         Log.w(TAG, "Setting " + name + " has moved from ... System to ... Secure");
 *         // 然后转去读 Secure
 *     }
 *
 * 也就是说：历史上有些键本来在 System 表，后来搬到了 Secure / Global。
 * 为了兼容，用旧名字读 System 仍然能拿到值——框架内部悄悄转去读新表。
 *
 * ── 为什么本项目需要知道 ──
 *
 * 这会直接影响写入结果的判断：
 *
 *   你 settings put system <旧键> 1
 *   框架把它写进了 Secure 表
 *   你再 settings get system <旧键> → 有值（转去 Secure 读的）
 *   但 snap / propscan 比对 System 表 → 看不到变化
 *
 * 所以"改了没反应"不一定是权限问题，也可能是**键被迁移了**。
 * 不区分这两种情况就会误判。
 *
 * ── 数据来源 ──
 *
 * 从官方 Settings.java 的 static 初始化块里抽取（MOVED_TO_SECURE.add(X)），
 * 由 tools/gen_moved_keys.py 生成。不是手抄的。
 */
public final class MovedKeys {

    /**
     * 一条迁移：键名 + 源表 → 目标表。
     *
     * **为什么需要源表**：服务端路由是
     *
     *     table = getValidTableOrThrow(uri);        // 源表来自 URI
     *     if (sSystemMovedToSecureSettings.contains(name)) table = SECURE;
     *     if (sSystemMovedToGlobalSettings.contains(name)) table = GLOBAL;
     *     ...
     *
     * 所以**同一个键从不同源表出发，目标可以不同**。
     *
     * 实测有 6 个键（wifi_on、http_proxy、use_google_mail、
     * wifi_watchdog_on、wifi_num_open_networks_kept、
     * wifi_networks_available_repeat_delay）同时登记在
     *   System → Secure   和   Secure → Global
     *
     * 于是：
     *   从 system 表查 wifi_on → 实际读 secure
     *   从 secure 表查 wifi_on → 实际读 global
     *
     * 只记「键 → 目标表」表达不了这个，必须带上源表。
     * 我第一版就是二元组，导致这 6 个键被错误地统一归到 global。
     */
    public static final class M {
        public final String name;
        public final String from;
        public final String to;

        M(String name, String from, String to) {
            this.name = name;
            this.from = from;
            this.to = to;
        }
    }

    private static final List<M> LIST = new ArrayList<>();

    /** 迁移表登记入口 —— 只由生成的 MovedKeysRuntime 静态块调用。 */
    static void add(String name, String from, String to) {
        if (name == null || to == null) return;
        LIST.add(new M(name, from == null ? "" : from, to));
    }

    /**
     * 查某个键当前实际住在哪张表（不带源表）。
     *
     * 同一个键可能同时登记在多条迁移里（实测 6 个键同时是
     * System→Secure 和 Secure→Global）。不带源表时取**第一条**命中，
     * 也就是「最初那次搬迁」的目标；要精确判断请用 {@link #movedTo(String, String)}。
     */
    public static String movedTo(String key) {
        if (key == null) return null;
        for (M m : LIST) {
            if (m.name.equals(key)) return m.to;
        }
        return null;
    }

    /**
     * 从指定源表出发查迁移目标。返回 null 表示「这个键不在该表，或没迁过」。
     * 这是 `settings get <表> <键>` 需要的精确语义：源表不同，目标可能不同。
     */
    public static String movedTo(String key, String fromTable) {
        if (key == null || fromTable == null) return null;
        for (M m : LIST) {
            if (m.name.equals(key) && fromTable.equalsIgnoreCase(m.from)) return m.to;
        }
        return null;
    }

    /** 全部迁移记录（按登记顺序）。 */
    public static List<M> all() {
        return LIST;
    }

    /** 按键名模糊搜索（忽略大小写）。 */
    public static List<M> search(String keyword) {
        List<M> out = new ArrayList<>();
        if (keyword == null || keyword.isEmpty()) return out;
        String kw = keyword.toLowerCase();
        for (M m : LIST) {
            if (m.name.toLowerCase().contains(kw)) out.add(m);
        }
        return out;
    }

    /** 迁往某张表的全部记录。 */
    public static List<M> ofTable(String toTable) {
        List<M> out = new ArrayList<>();
        if (toTable == null) return out;
        for (M m : LIST) {
            if (m.to.equalsIgnoreCase(toTable)) out.add(m);
        }
        return out;
    }

    /** 记录条数。 */
    public static int count() {
        return LIST.size();
    }

    /**
     * 触发 MovedKeysRuntime 的静态初始化块。
     *
     * 条目由 tools/gen_moved_keys.py 生成到 MovedKeysRuntime，
     * 但静态块只在那个类被加载时才跑。这里主动加载一次，
     * 保证外部直接调 MovedKeys.movedTo() 时数据已经就位。
     */
    static {
        try {
            Class.forName("com.seltran.shell.kit.engine.MovedKeysRuntime");
        } catch (Throwable ignored) { }
    }
}
