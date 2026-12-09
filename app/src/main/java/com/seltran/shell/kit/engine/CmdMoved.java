package com.seltran.shell.kit.engine;

/**
 * moved —— 查 Settings 键的迁移表。
 *
 * ── 官方源码里的机制 ──
 *
 * `Settings.System.getStringForUser()` 开头就是：
 *
 *     if (MOVED_TO_SECURE.contains(name)) {
 *         Log.w(TAG, "Setting " + name + " has moved from ...System to ...Secure");
 *         // 转去读 Secure
 *     }
 *
 * 历史上有些键从 System 搬到了 Secure / Global。为了兼容，
 * 用旧名字读原表仍能拿到值——框架内部悄悄转去新表读。
 *
 * ── 为什么影响判断 ──
 *
 *   你 settings put system <旧键> 1
 *   框架把它写进了 Secure
 *   你 settings get system <旧键> → 有值（转去 Secure 读的）
 *   但 snap 比对 System 表 → 看不到变化
 *
 * 不区分就会把"键迁移了"误判成"权限被拒"。这两种情况的
 * 下一步动作完全不同：前者换个表写就行，后者根本做不到。
 *
 * ── 数据来源 ──
 *
 * 从官方 Settings.java 的 static 初始化块抽取，由
 * tools/gen_moved_keys.py 生成，共 180 条。不是手抄的。
 */
public final class CmdMoved implements Shell.Command {

    public String name() { return "moved"; }
    public String desc() { return "查 Settings 键的迁移表（写入没反应时先看这个）"; }
    public String usage() {
        return "moved                    列出全部迁移条目\\n"
             + "moved <键名>              查某个键迁到哪了\\n"
             + "moved <表名>              列出迁往该表的\\n"
             + "moved find <关键字>        搜索\\n"
             + "\\n"
             + "── 为什么影响判断 ──\\n"
             + "  你 settings put system <旧键> 1\\n"
             + "  框架把它写进了 Secure\\n"
             + "  你 settings get system <旧键> → 有值（转去 Secure 读的）\\n"
             + "  但 snap 比对 System 表 → 看不到变化\\n"
             + "\\n"
             + "不区分就会把「键迁移了」误判成「权限被拒」。\\n"
             + "这两者下一步动作完全不同:\\n"
             + "  迁移了 → 换个表写就行\\n"
             + "  被拒了 → 根本做不到\\n"
             + "\\n"
             + "── 数据来源 ──\\n"
             + "官方 Settings.java 的 MOVED_TO_* 静态初始化块，\\n"
             + "由 tools/gen_moved_keys.py 程序化抽取，共 180 条。\\n"
             + "\\n"
             + "例:\\n"
             + "  moved adb_enabled\\n"
             + "  moved global\\n"
             + "  moved find wifi";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        if (argv.length == 0) return listAll();

        String a = argv[0];
        if (a.equals("find")) {
            String kw = Shell.need(argv, 1, usage());
            java.util.List<MovedKeys.M> hits = MovedKeys.search(kw);
            if (hits.isEmpty()) return "无匹配: " + kw;
            StringBuilder sb = new StringBuilder();
            sb.append("匹配 ").append(hits.size()).append(" 条:\\n\\n");
            for (MovedKeys.M m : hits) {
                sb.append(String.format("  %-52s → %s%n", m.name, m.to));
            }
            return sb.toString();
        }

        // 表名？
        if (a.equals("global") || a.equals("secure") || a.equals("system")) {
            java.util.List<MovedKeys.M> hits = MovedKeys.ofTable(a);
            StringBuilder sb = new StringBuilder();
            sb.append("── 迁往 ").append(a).append(" 的 ")
              .append(hits.size()).append(" 条 ──\\n\\n");
            for (MovedKeys.M m : hits) sb.append("  ").append(m.name).append("\\n");
            return sb.toString();
        }

        // 单个键
        String to = MovedKeys.movedTo(a);
        if (to == null) {
            return a + " 没有迁移记录。\\n"
                 + "  说明它就住在你查的那张表里，读写是直接的。\\n"
                 + "  总共记录了 " + MovedKeys.count() + " 条迁移，用 moved 看全部。";
        }
        return "── " + a + " ──\\n\\n"
             + Shell.kv("现在所在", to)
             + "\\n  用旧名字读写原表，框架会转去 " + to + " 表处理。\\n"
             + "  所以「改了但 diff 看不到」很可能是这个原因，不是权限问题。\\n"
             + "\\n  直接查新表: settings get " + to + " " + a;
    }

    private static String listAll() {
        java.util.List<MovedKeys.M> all = MovedKeys.all();
        if (all.isEmpty()) {
            return "迁移表为空（MovedKeysRuntime 未初始化？）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings 键迁移表 ").append(all.size()).append(" 条 ──\\n\\n");
        String last = null;
        for (MovedKeys.M m : all) {
            if (!m.to.equals(last)) {
                sb.append("\\n【迁往 ").append(m.to).append("】\\n");
                last = m.to;
            }
            sb.append("  ").append(m.name).append("\\n");
        }
        sb.append("\\n  查某一个: moved <键名>\\n");
        sb.append("  搜: moved find <关键字>\\n");
        sb.append("\\n  数据来自官方 Settings.java 的 MOVED_TO_* 静态块。");
        return sb.toString();
    }
}
