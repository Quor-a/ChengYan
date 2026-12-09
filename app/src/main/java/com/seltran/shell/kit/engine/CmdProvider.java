package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * provider —— 直接访问任意 ContentProvider。
 *
 * 这是 shell 里第三条独立于 AIDL 的系统调用通道：
 *   AIDL  → binder call
 *   Shell → cmd
 *   查询  → provider call / query   ← 本命令
 *
 * ContentProvider.call() 是被严重低估的一个入口：
 * 很多 Provider 在 call() 里实现了大量没有出现在任何 AIDL 里的方法，
 * 而且部分 Provider 没有加权限保护。
 */
public final class CmdProvider implements Shell.Command {

    public String name() { return "provider"; }
    public String desc() { return "★ 访问任意 ContentProvider：query / call / insert / delete"; }
    public String usage() {
        return "provider query <uri> [列名,列名…] [col=value…]\n"
             + "provider call <authority> <方法> [arg] [k=v k=v…]\n"
             + "provider insert <uri> <k=v> [k=v…]\n"
             + "provider delete <uri> [col=value…]\n"
             + "provider known                列出已知的系统 authority\n"
             + "\n"
             + "── 参数位置（最容易踩的一条）──\n"
             + "  URI | 列名 | 过滤条件   ← 三个位置，别把过滤条件写到列名的位置上\n"
             + "  列名只能是真列（Settings: name / value / is_preserved_in_restore），\n"
             + "  写成 name=xxx 会被当成列名 → Invalid column。\n"
             + "  现在 `name=xxx` 写在列位置会自动识别成过滤条件；\n"
             + "  过滤条件里的 col=value 会自动转成 col=? 并绑定参数（SQLite 不接受直接写值）。\n"
             + "\n"
             + "  例:\n"
             + "    provider query content://settings/global name,value name=adb_enabled\n"
             + "    provider query content://settings/global \"\" name=adb_enabled\n"
             + "    provider delete content://settings/global demo_key\n"
             + "\n"
             + "── call 是重点 ──\n"
             + "ContentProvider.call() 是 Provider 自带的 RPC 入口。\n"
             + "很多系统 Provider 在 call() 里塞了大量方法，这些既不出现在\n"
             + "AIDL 里、也没有 SDK 封装，只能这样调。\n"
             + "\n"
             + "  ⚠ 方法名**大小写不敏感但不随意**：官方原名是 GET_global / PUT_system\n"
             + "    （前半大写、后半小写）。写 get_global 也行，会自动规范化并在输出首行注明。\n"
             + "\n"
             + "例:\n"
             + "  provider call settings GET_global adb_enabled\n"
             + "                                    ↑ 键名是 arg，不是 extras\n"
             + "  provider call settings PUT_system demo value=1\n"
             + "                                    ↑ 键名   ↑ 值在 extras\n"
             + "  provider known\n"
             + "\n"
             + "权限: 完全取决于目标 Provider 自己声明的 permission / exported。\n"
             + "      没有加保护的，普通 App 直接就能读写——这正是它值得探索的原因。\n"
             + "      被拒会显示 SecurityException 或空游标。";
    }

    /** 一批已知的系统 authority，方便直接上手试 */
    private static final String[][] KNOWN = {
            {"settings",        "content://settings/global|secure|system", "系统设置三表"},
            {"telephony",       "content://telephony",                     "短信/通话记录/APN"},
            {"contacts",        "content://com.android.contacts",          "联系人"},
            {"media",           "content://media/external",                "媒体库"},
            {"downloads",       "content://downloads",                     "下载管理"},
            {"calendar",        "content://com.android.calendar",          "日历"},
            {"user_dictionary", "content://user_dictionary",               "用户词典"},
            {"com.android.providers.settings", "content://com.android.providers.settings", "设置(全)"},
            {"com.android.launcher3.settings", "content://com.android.launcher3.settings", "桌面配置"},
            {"com.google.android.gsf.gservices", "content://com.google.android.gsf.gservices", "GMS GServices"},
    };

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        ContentResolver cr = sh.context().getContentResolver();

        switch (sub) {
            case "known": {
                StringBuilder sb = new StringBuilder("已知的系统 authority:\n");
                sb.append(String.format("  %-38s %-52s %s%n", "authority", "示例 URI", "说明"));
                for (String[] k : KNOWN) {
                    sb.append(String.format("  %-38s %-52s %s%n", k[0], k[1], k[2]));
                }
                sb.append("\n提示: 用 dumpsys package providers 可以列出设备上全部 Provider");
                return sb.toString();
            }

            case "methods":
                return listMethods();

            case "keys":
                return listKeys();

            case "resetmode":
                return resetModes();

            case "legacy":
                return legacy();

            case "cols":
                return cols();

            case "limits":
                return limits();

            case "history":
                return history();

            case "gen":
                return gen();

            case "query": {
                String uriStr = Shell.need(argv, 1, usage());
                Uri uri = Uri.parse(uriStr);

                String projArg = argv.length > 2 && !argv[2].isEmpty() ? argv[2] : null;
                String whereArg = argv.length > 3 ? argv[3] : null;

                // 容错①：把过滤条件写在「列」的位置。
                // 实测坑：`provider query content://settings/global name=adb_enabled`
                // 会被当成投影列 → SettingsProvider 的 normalizeProjection 抛
                // IllegalArgumentException("Invalid column: name=adb_enabled")，
                // 报错只说列名非法，完全没提示「你其实是想过滤」。
                if (projArg != null && whereArg == null && projArg.contains("=")) {
                    whereArg = projArg;
                    projArg = null;
                }

                String[] proj = null;
                if (projArg != null) {
                    proj = projArg.split(",");
                    for (int i = 0; i < proj.length; i++) proj[i] = proj[i].trim();
                }

                // 容错②：where 里写 `col=value` 不写占位符 —— SQLite 不允许，
                // 但用户都这么写。这里自动转成 `col=?` + selectionArgs。
                Where w = parseWhere(whereArg);
                String r = doQuery(cr, uri, proj, w.sel, w.args);
                if (w.note != null) r = "（" + w.note + "）\n" + r;
                return r;
            }

            case "call": {
                String authority = Shell.need(argv, 1, usage());
                String methodRaw = Shell.need(argv, 2, usage());
                // 🔴 方法名忽略大小写匹配，但**必须用官方原名去调**。
                // 实测坑：`get_global` 报找不到方法，官方是 `GET_global`
                // （前半大写、后半小写），大小写敏感且毫无提示。
                String method = ProviderMethods.canonical(methodRaw);
                boolean renamed = !method.equals(methodRaw);

                // arg 是 call() 的独立参数，不是 extras 里的键。
                // 官方 ProviderMethods 表里标了哪些方法需要 arg，
                // 按需消费第一个位置参数；其余按 k=v 解析成 extras。
                //
                // 修掉的 bug：原来判断"不含 = 才算 arg"，于是
                //   provider call settings GET_global adb_enabled   ✔
                //   provider call settings PUT_system demo value=1  ✔
                // 但 usage 自己写的
                //   provider call settings GET_global name=adb_enabled
                // 里的 name=adb_enabled 被当成 extras 键，
                // arg 为 null —— 服务端收到 name=null，什么都读不到。
                boolean needArg = false;
                ProviderMethods.M known = ProviderMethods.find(method);
                if (known != null) needArg = known.needsArg;

                String arg = null;
                int extrasStart = 3;
                if (argv.length > 3) {
                    boolean looksLikeKv = argv[3].contains("=");
                    if (needArg && looksLikeKv
                            && (argv[3].startsWith("name=")
                                || argv[3].startsWith("_"))) {
                        // 显式写成 name=xxx 的，取其值当 arg（宽容处理旧写法）
                        arg = argv[3].substring(argv[3].indexOf('=') + 1);
                        extrasStart = 4;
                    } else if (!looksLikeKv) {
                        arg = argv[3];
                        extrasStart = 4;
                    }
                }
                Bundle extras = parseExtras(argv, extrasStart);
                String r = doCall(cr, authority, method, arg, extras);
                if (renamed) {
                    r = "（方法名已规范化：" + methodRaw + " → " + method + "）\n" + r;
                }
                return r;
            }

            case "insert": {
                String uriStr = Shell.need(argv, 1, usage());
                if (argv.length < 3) throw new Shell.CmdException("insert 需要至少一组 k=v");
                ContentValues cv = parseValues(argv, 2);
                try {
                    Uri r = cr.insert(Uri.parse(uriStr), cv);
                    return r == null ? "✘ insert 返回 null" : "✔ 插入成功: " + r;
                } catch (Throwable t) {
                    return formatErr(t, "insert");
                }
            }

            case "delete": {
                String uriStr = Shell.need(argv, 1, usage());
                Where w = parseWhere(argv.length > 2 ? argv[2] : null);
                try {
                    int n = cr.delete(Uri.parse(uriStr), w.sel, w.args);
                    return (w.note == null ? "" : "（" + w.note + "）\n") + "✔ 删除 " + n + " 行";
                } catch (Throwable t) {
                    return formatErr(t, "delete");
                }
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================
    //  query
    // ==================================================================

    private static String doQuery(ContentResolver cr, Uri uri,
                                  String[] proj, String where, String[] whereArgs) {
        StringBuilder sb = new StringBuilder();
        try (Cursor c = cr.query(uri, proj, where, whereArgs, null)) {
            if (c == null) {
                return "✘ 返回 null 游标\n"
                     + "  可能原因: URI 不存在、Provider 未导出、或无权限。\n"
                     + "  注意这和「查到 0 行」是两回事。";
            }
            int rows = c.getCount();
            int cols = c.getColumnCount();
            sb.append("── ").append(uri).append(" ──\n");
            sb.append("共 ").append(rows).append(" 行 × ").append(cols).append(" 列\n");

            if (cols == 0) return sb.toString();

            // 表头
            String[] names = c.getColumnNames();
            int[] widths = new int[cols];
            for (int i = 0; i < cols; i++) widths[i] = names[i].length();
            // 先量一遍列宽
            List<String[]> data = new ArrayList<>();
            int shown = 0;
            while (c.moveToNext() && shown < 200) {
                String[] row = new String[cols];
                for (int i = 0; i < cols; i++) {
                    String v;
                    try {
                        v = c.getString(i);
                    } catch (Throwable t) {
                        v = "<" + c.getType(i) + ">";
                    }
                    v = v == null ? "null" : (v.length() > 40 ? v.substring(0, 40) + "…" : v);
                    row[i] = v;
                    if (v.length() > widths[i]) widths[i] = Math.min(v.length(), 40);
                }
                data.add(row);
                shown++;
            }

            for (int i = 0; i < cols; i++) {
                sb.append(pad(names[i], widths[i])).append("  ");
            }
            sb.append("\n");
            for (int i = 0; i < cols; i++) {
                sb.append("-".repeat(widths[i])).append("  ");
            }
            sb.append("\n");
            for (String[] row : data) {
                for (int i = 0; i < cols; i++) {
                    sb.append(pad(row[i], widths[i])).append("  ");
                }
                sb.append("\n");
            }
            if (rows > shown) sb.append("… 仅显示前 ").append(shown).append(" 行\n");
            if (where != null) {
                sb.append("\n  过滤条件: ").append(where);
                if (whereArgs != null && whereArgs.length > 0) {
                    sb.append("  ← ").append(java.util.Arrays.toString(whereArgs));
                }
                sb.append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            String msg = root.getMessage() == null ? "" : root.getMessage();
            StringBuilder eb = new StringBuilder();
            eb.append("✘ query 失败: ")
              .append(root.getClass().getSimpleName()).append(": ").append(msg).append("\n");
            // 「Invalid column」几乎全是位置写错，不是权限 —— 直接给出正确姿势
            if (msg.toLowerCase().contains("invalid column")) {
                eb.append("  → 这不是权限问题，是**参数位置**问题。\n")
                  .append("    Settings 的 query 参数顺序是: URI | 列名,列名 | 过滤条件\n")
                  .append("    列名只能是 name / value / is_preserved_in_restore 这类真列，\n")
                  .append("    `name=xxx` 属于**过滤条件**，要放在第 3 个位置：\n")
                  .append("      provider query content://settings/global \"\" name=adb_enabled\n")
                  .append("      provider query content://settings/global name,value name=adb_enabled\n")
                  .append("    （本命令已能自动识别 `name=xxx` 写在列位置的情况，\n")
                  .append("      若仍报错说明是别的列名拼错了）\n")
                  .append("  可用列: provider cols\n");
            } else if (root instanceof SecurityException) {
                eb.append("  → 该 Provider 有权限保护，普通 App 被拒。\n")
                  .append("    看它声明了什么: dumpsys package providers\n")
                  .append("    要真读到数据: exec 走 shell 身份（provider 走的是 App 自己的 uid）\n");
            }
            return eb.toString();
        }
    }

    // ==================================================================
    //  where 子句解析
    // ==================================================================

    /** 解析后的过滤条件 */
    private static final class Where {
        final String sel;
        final String[] args;
        /** 做了自动转换时的说明，给用户看；没转换则为 null */
        final String note;

        Where(String sel, String[] args, String note) {
            this.sel = sel;
            this.args = args;
            this.note = note;
        }
    }

    /**
     * 把用户习惯的 `col=value` 写法转成 SQLite 认的 `col=?` + selectionArgs。
     *
     * 为什么要做这件事：
     *   直接写 `provider query content://settings/global "" name=adb_enabled`
     *   会让 selection 变成字符串 "name=adb_enabled" → SQLite 报
     *   `no such column: name` 或直接 0 行；而报错信息完全指向不了"缺占位符"。
     *
     * 规则（保守，只在**肯定**是 k=v 时转换）：
     *   · 含 `?` → 原样使用（用户自己写了占位符）
     *   · 否则按空格切成若干并列条件，每段必须含 `=`；全部满足才转换
     *   · 值两端的单/双引号会剥掉
     */
    private static Where parseWhere(String where) {
        if (where == null || where.trim().isEmpty()) return new Where(null, null, null);
        String w = where.trim();

        if (w.contains("?")) {
            return new Where(w, null,
                    "where 里用了占位符 ?，但本命令不接收 selectionArgs —— "
                    + "要么写 col=value，要么会得到空结果");
        }

        String[] parts = w.split("\\s+");
        List<String> conds = new ArrayList<>();
        List<String> args = new ArrayList<>();
        for (String p : parts) {
            if (p.equalsIgnoreCase("and") || p.equalsIgnoreCase("or")) {
                conds.add(p.toUpperCase());
                continue;
            }
            int eq = p.indexOf('=');
            if (eq <= 0) {
                // 有一段不是 k=v → 整体原样传下去，不做猜测
                return new Where(w, null, null);
            }
            String k = p.substring(0, eq);
            String v = p.substring(eq + 1);
            if (v.length() >= 2
                    && ((v.startsWith("'") && v.endsWith("'"))
                        || (v.startsWith("\"") && v.endsWith("\"")))) {
                v = v.substring(1, v.length() - 1);
            }
            conds.add(k + "=?");
            args.add(v);
        }
        if (args.isEmpty()) return new Where(w, null, null);
        return new Where(String.join(" ", conds), args.toArray(new String[0]),
                "已自动把 " + w + " 转成 " + String.join(" ", conds)
                + " 并绑定参数（SQLite 不接受 where 里直接写值）");
    }

    private static String pad(String s, int w) {
        StringBuilder sb = new StringBuilder(s == null ? "" : s);
        while (sb.length() < w) sb.append(' ');
        return sb.toString();
    }

    // ==================================================================
    //  call —— 本命令的核心
    // ==================================================================

    // ==================================================================
    //  methods —— SettingsProvider 支持的 call 方法清单
    // ==================================================================

    // ==================================================================
    //  keys —— call() 从 extras 里读的键
    // ==================================================================

    private static String listKeys() {
        StringBuilder sb = new StringBuilder();
        sb.append("── call() 的 extras 键 ").append(ProviderMethods.keys().length)
          .append(" 个 ──\n\n");
        sb.append(String.format("  %-28s %-14s %s%n", "键", "类型", "说明"));
        for (ProviderMethods.K k : ProviderMethods.keys()) {
            sb.append(String.format("  %-28s %-14s %s%n", k.key, k.type, k.desc));
        }
        sb.append("\n  ★ 一个容易混的地方:\n");
        sb.append("    要写入的**值**用的键是 value（不带下划线）；\n");
        sb.append("    其余控制参数**都带下划线前缀**（_tag / _user / _reset_mode…）。\n");
        sb.append("    混用不会报错，只是静默无效。\n\n");
        sb.append("  例: provider call settings PUT_global name=demo value=1\n");
        sb.append("      provider call settings PUT_global demo value=1 _tag=mytag");
        return sb.toString();
    }

    // ==================================================================
    //  resetmode —— RESET 的 4 种模式，3 种对普通 App 关闭
    // ==================================================================

    private static String resetModes() {
        StringBuilder sb = new StringBuilder();
        sb.append("── RESET 的 _reset_mode 取值 ──\n\n");
        for (ProviderMethods.ResetMode r : ProviderMethods.resetModes()) {
            sb.append(String.format("  %d  %-22s %s%n",
                    r.value, r.name, r.restricted ? "✘ 需要 system/shell/root" : "✔ 普通 App 可用"));
        }
        sb.append("\n  源码判定（getResetModeEnforcingPermission）:\n\n");
        sb.append("    private static boolean isCallerSystemOrShellOrRootOnDebuggableBuild() {\n");
        sb.append("        final int appId = UserHandle.getAppId(Binder.getCallingUid());\n");
        sb.append("        return appId == SYSTEM_UID\n");
        sb.append("            || (Build.IS_DEBUGGABLE && (appId == SHELL_UID || appId == ROOT_UID));\n");
        sb.append("    }\n\n");
        sb.append("  注意 IS_DEBUGGABLE 这个条件:\n");
        sb.append("    shell(root) 只在 **debuggable 构建**上才算数。\n");
        sb.append("    零售机上即使拿到 shell UID，这 3 种模式仍然被拒。\n\n");
        sb.append("  例: provider call settings RESET_global _reset_mode=1");
        return sb.toString();
    }

    // ==================================================================
    //  legacy —— 遗留表：两处清单不一致，行为分三档
    // ==================================================================

    private static String legacy() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings 遗留表 ──\n\n");
        sb.append(String.format("  %-22s %s%n", "表名", "行为"));
        for (java.util.Map.Entry<String, Integer> e : LegacyTables.all().entrySet()) {
            sb.append(String.format("  %-22s %s%n",
                    e.getKey(), LegacyTables.descOf(e.getValue())));
        }
        String[] only = LegacyTables.rejectedOnly();
        if (only.length > 0) {
            sb.append("\n  ⚠ 两处清单不一致:\n");
            for (String t : only) {
                sb.append("     ").append(t)
                  .append(" 只在 REMOVED_LEGACY_TABLES 里，")
                  .append("不在 DatabaseHelper.mValidTables 里\n");
                sb.append("     → 所以它走的是「抛异常」档，而不是「静默返回空」\n");
            }
        }
        sb.append("\n  两道检查分别在两个文件里:\n\n");
        sb.append("    1. DatabaseHelper.isValidTable()  → mValidTables\n");
        sb.append("       不过就抛 IllegalArgumentException(\"Bad root path: ...\")\n\n");
        sb.append("    2. SettingsProvider.query() 开头\n");
        sb.append("         if (REMOVED_LEGACY_TABLES.contains(args.table))\n");
        sb.append("             return new MatrixCursor(normalizedProjection, 0);\n");
        sb.append("       命中就返回空 Cursor，**不报错**\n\n");
        sb.append("  于是同样「查不到数据」，有的报错有的不报错 —— 差异很隐蔽。\n\n");
        sb.append("  试一下: provider query content://settings/bookmarks\n");
        sb.append("          provider query content://settings/favorites");
        return sb.toString();
    }

    // ==================================================================
    //  cols —— Settings query 的列（含一个 @hide 列）
    // ==================================================================

    private static String cols() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings query 支持的列 ──\n\n");
        for (SettingsColumns.C c : SettingsColumns.all()) {
            sb.append(String.format("  %-26s %s%n", c.name,
                    c.hidden ? "★ @hide（官方不公开，但 query 真的会返回）" : ""));
        }
        sb.append("\n  ★ is_preserved_in_restore 在源码里标了 @hide，\n");
        sb.append("    所以大部分工具只提 name / value。但 appendSettingToCursor()\n");
        sb.append("    里有它的分支 —— 要了就真的会给。\n");
        sb.append("    它表示：备份恢复时这个值是否被保留。\n\n");
        sb.append("  另一个坑: **列写错是抛异常，不是忽略**\n\n");
        sb.append("    normalizeProjection() 逐个校验:\n");
        sb.append("      if (!ArrayUtils.contains(ALL_COLUMNS, column))\n");
        sb.append("          throw new IllegalArgumentException(\"Invalid column: \" + column);\n\n");
        sb.append("    这和很多 Provider「忽略不认识的列」的行为不同。\n\n");
        sb.append("  试一下:\n");
        sb.append("    provider query content://settings/global name,value,is_preserved_in_restore\n");
        sb.append("    provider query content://settings/global bogus   ← 会抛异常");
        return sb.toString();
    }

    // ==================================================================
    //  limits —— Settings 写入的三道闸
    // ==================================================================

    private static String limits() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings 写入的三道限制 ──\n\n");
        sb.append(String.format("  单条 name/value 上限   %d 字符%n",
                SettingsLimits.MAX_STRING));
        sb.append(String.format("  每包累计配额           %d 字节%n",
                SettingsLimits.MAX_BYTES_PER_PACKAGE));
        sb.append(String.format("  不限的标记值           %d%n", SettingsLimits.UNLIMITED));
        sb.append(String.format("  豁免配额的包           %s%n", SettingsLimits.SYSTEM_PACKAGE));
        sb.append("\n  三道闸的**失败方式各不相同**：\n\n");
        sb.append("  1. 键为空 / 含 XML 不允许的字符\n");
        sb.append("       → insert 返回 null，**不报错**（静默失败）\n\n");
        sb.append("       isBinary 判定: ").append(SettingsLimits.XML_RULE).append("\n\n");
        sb.append("  2. 单条 name 或 value 超过 ").append(SettingsLimits.MAX_STRING)
          .append(" 字符\n");
        sb.append("       → IllegalArgumentException(\"...is too long...\")\n\n");
        sb.append("  3. 本包累计占用超过 ").append(SettingsLimits.MAX_BYTES_PER_PACKAGE)
          .append(" 字节\n");
        sb.append("       → IllegalStateException\n");
        sb.append("       原文: You should stop using system settings for app specific data\n\n");
        sb.append("  第 3 条最有意思 —— **Settings 是按包配额的**。\n");
        sb.append("  官方直接写了「别把系统设置当 App 私有数据库用」。\n\n");
        sb.append("  本地实测键名是否合法:\n");
        for (String k : new String[]{"adb_enabled", "my key", "a\u0001b", ""}) {
            sb.append(String.format("    %-16s → %s%n",
                    k.isEmpty() ? "(空串)" : k,
                    SettingsLimits.isKeyValid(k) ? "合法" : "非法"));
        }
        return sb.toString();
    }

    // ==================================================================
    //  history —— Settings 操作历史（只在 debuggable 构建上记录）
    // ==================================================================

    private static String history() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings 操作历史 ──\n\n");
        sb.append(String.format("  环形缓冲容量   %d 条%n", SettingsHistory.CAPACITY));
        sb.append(String.format("  仅在 debuggable 构建上记录   %s%n",
                SettingsHistory.DEBUGGABLE_ONLY ? "是" : "否"));
        sb.append("\n  操作类型:\n\n");
        String[] ops = SettingsHistory.ops();
        String[] notes = SettingsHistory.notes();
        for (int i = 0; i < ops.length; i++) {
            sb.append(String.format("    %-12s %s%n", ops[i], notes[i]));
        }
        sb.append("\n  ★ 关键: 源码里这一行决定了它在零售机上永远是空的\n\n");
        sb.append("      mHistoricalOperations =\n");
        sb.append("              Build.IS_DEBUGGABLE ? new ArrayList<>(")
          .append(SettingsHistory.CAPACITY).append(") : null;\n\n");
        sb.append("    所以 `dumpsys settings` 里看不到 \"Historical operations\" 段落，\n");
        sb.append("    不是「没有操作」，也不是命令坏了 —— 只是没开记录。\n\n");
        sb.append("  另外: dumpHistoricalOperations 只打印\n");
        sb.append("        时间戳 + 操作 + 键名\n");
        sb.append("    **不打印当时的值和包名**。官方注释解释了原因 ——\n");
        sb.append("    只能拿到当前值，打印出来会误导。\n\n");
        sb.append("  试一下: dumpsys settings | grep -A 20 Historical");
        return sb.toString();
    }

    // ==================================================================
    //  gen —— Settings 用共享内存传变更计数
    // ==================================================================

    private static String gen() {
        StringBuilder sb = new StringBuilder();
        sb.append("── Settings generation（变更计数）──\n\n");
        sb.append("  这是个很特别的设计:\n\n");
        sb.append("  Settings 不只返回值，还能返回一个**跨进程共享的计数器**，\n");
        sb.append("  用来判断「我上次读之后这个值变过没有」。\n\n");
        sb.append("  触发: call() 的 extras 里带 ").append(SettingsGeneration.TRACK_KEY)
          .append("=true\n\n");
        sb.append("  服务端往返回的 Bundle 里塞三样:\n\n");
        sb.append(String.format("    %-22s MemoryIntArray（ashmem 共享内存）%n",
                SettingsGeneration.TRACK_KEY));
        sb.append(String.format("    %-22s int，该键在数组里的下标%n",
                SettingsGeneration.INDEX_KEY));
        sb.append(String.format("    %-22s int，当前值%n", SettingsGeneration.GEN_KEY));
        sb.append("\n  ★ MemoryIntArray 是 **ashmem 共享内存**。\n");
        sb.append("    客户端拿到后可以直接读，值变了立刻可见，\n");
        sb.append("    **不需要再发一次 Binder 调用**。\n");
        sb.append("    Android 里比较少见 —— 大多数状态查询都是每次 Binder 往返。\n\n");
        sb.append(String.format("  容量: 最多 %d 个共享内存块%n",
                SettingsGeneration.MAX_NUM_BACKING_STORE));
        sb.append("        满了 → addGenerationData 直接 return（**静默降级**）\n\n");
        sb.append("  ⚠ 陷阱: 只有「已登记的键」有独立计数。\n");
        sb.append("    未预定义且未设置的键**共用一个** generation。\n");
        sb.append("    所以用它判断「某个冷门键变没变」不可靠。\n\n");
        sb.append("  例:\n");
        sb.append("    provider call settings GET_global adb_enabled _track_generation=true");
        return sb.toString();
    }

    private static String listMethods() {
        ProviderMethods.M[] ms = ProviderMethods.all();
        StringBuilder sb = new StringBuilder();
        sb.append("── SettingsProvider 的 call() 方法 ")
          .append(ms.length).append(" 个 ──\n\n");
        sb.append(String.format("  %-38s %-8s %-8s %s%n",
                "方法名", "需 arg", "需 extras", "说明"));
        for (ProviderMethods.M m : ms) {
            sb.append(String.format("  %-38s %-8s %-8s %s%n",
                    m.method,
                    m.needsArg ? "是" : "-",
                    m.needsExtras ? "是" : "-",
                    m.desc));
        }
        sb.append("\n── 关键：arg 是独立参数，不是 extras 里的键 ──\n\n");
        sb.append("  call(String method, String arg, Bundle extras)\n\n");
        sb.append("  GET/PUT/DELETE 的键名走 arg：\n");
        sb.append("    provider call settings GET_global adb_enabled\n\n");
        sb.append("  值才放 extras，键是 \"value\"：\n");
        sb.append("    provider call settings PUT_system demo value=1\n\n");
        sb.append("我第一版把键名塞进 Bundle 当 arg 传 null，\n");
        sb.append("对照 SettingsProvider.java 才发现位置错了 —— 那样\n");
        sb.append("服务端收到 name=null，什么都读不到。\n\n");
        sb.append("数据来源: 官方 SettingsProvider.java 的 call() switch 分支。");
        return sb.toString();
    }

    private static String doCall(ContentResolver cr, String authority,
                                 String method, String arg, Bundle extras) {
        try {
            Bundle result = cr.call(authority, method, arg, extras);
            StringBuilder sb = new StringBuilder();
            sb.append("✔ call 成功\n");
            sb.append("  authority : ").append(authority).append("\n");
            sb.append("  method    : ").append(method).append("\n");
            if (arg != null) sb.append("  arg       : ").append(arg).append("\n");
            if (extras != null && !extras.isEmpty()) {
                sb.append("  extras    : ").append(describe(extras)).append("\n");
            }
            if (result == null) {
                sb.append("  返回      : null\n");
                sb.append("\n  返回 null 通常表示该方法不存在，或 Provider 未实现它。\n");
                ProviderMethods.M known = ProviderMethods.find(method);
                if (known != null) {
                    sb.append("\n  不过该方法在官方源码里是存在的:\n");
                    sb.append("    ").append(known.desc).append("\n");
                    if (known.needsArg && (arg == null || arg.isEmpty())) {
                        sb.append("\n  ⚠ 它需要 arg（键名），你没传。\n");
                        sb.append("    provider call ").append(authority)
                          .append(" ").append(method).append(" <键名>\n");
                    }
                } else {
                    sb.append("  用 provider methods 看官方支持的全部方法名。");
                }
                return sb.toString();
            }
            sb.append("  返回 Bundle:\n").append(describe(result));
            return sb.toString();
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            StringBuilder sb = new StringBuilder();
            sb.append("✘ ").append(root.getClass().getSimpleName()).append(": ")
              .append(root.getMessage() == null ? "" : root.getMessage()).append("\n");
            if (root instanceof SecurityException) {
                sb.append("  → 该 Provider 加了权限保护，普通 App 被拒。\n")
                  .append("  → 用 dumpsys package providers 可以看它声明的 permission。");
            } else {
                sb.append("  → 也可能是方法名不存在。很多 Provider 的 call()\n")
                  .append("    支持哪些方法没有公开文档，只能逐个试。");
            }
            return sb.toString();
        }
    }

    private static String describe(Bundle b) {
        if (b == null || b.isEmpty()) return "  （空）";
        StringBuilder sb = new StringBuilder();
        for (String k : b.keySet()) {
            Object v = b.get(k);
            String vs;
            if (v instanceof Bundle) vs = "Bundle{" + describe((Bundle) v).trim() + "}";
            else if (v instanceof Object[]) vs = java.util.Arrays.toString((Object[]) v);
            else vs = String.valueOf(v);
            if (vs.length() > 80) vs = vs.substring(0, 80) + "…";
            sb.append(String.format("    %-30s = %s%n", k, vs));
        }
        return sb.toString();
    }

    // ==================================================================
    //  参数解析
    // ==================================================================

    /** 从 argv[start:] 里解析 k=v，纯 k（无 =）的忽略 */
    private static Bundle parseExtras(String[] argv, int start) {
        Bundle b = new Bundle();
        for (int i = start; i < argv.length; i++) {
            String s = argv[i];
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            String k = s.substring(0, eq);
            String v = s.substring(eq + 1);
            // 尽量按类型存，Provider 侧常按类型取值
            if (v.matches("-?\\d+")) {
                try {
                    b.putInt(k, Integer.parseInt(v));
                    continue;
                } catch (NumberFormatException ignored) { }
            }
            if ("true".equals(v) || "false".equals(v)) {
                b.putBoolean(k, Boolean.parseBoolean(v));
                continue;
            }
            b.putString(k, v);
        }
        return b;
    }

    private static ContentValues parseValues(String[] argv, int start) {
        ContentValues cv = new ContentValues();
        for (int i = start; i < argv.length; i++) {
            String s = argv[i];
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            cv.put(s.substring(0, eq), s.substring(eq + 1));
        }
        return cv;
    }

    private static String formatErr(Throwable t, String op) {
        Throwable root = t;
        while (root.getCause() != null) root = root.getCause();
        StringBuilder sb = new StringBuilder();
        sb.append("✘ ").append(op).append(" 失败: ")
          .append(root.getClass().getSimpleName()).append(": ")
          .append(root.getMessage() == null ? "" : root.getMessage()).append("\n");
        if (root instanceof SecurityException) {
            sb.append("  → 权限不足，该 Provider 有保护。");
        } else if (root instanceof IllegalArgumentException) {
            sb.append("  → 多半是 URI 格式不对。");
        }
        return sb.toString();
    }
}
