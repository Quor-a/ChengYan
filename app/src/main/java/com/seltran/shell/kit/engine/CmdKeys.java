package com.seltran.shell.kit.engine;

import com.seltran.shell.kit.AmKeys;
import com.seltran.shell.kit.PmKeys;
import com.seltran.shell.kit.SettingsKeys;
import com.seltran.shell.kit.UmKeys;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * keys —— 在设备上直接查常量表，不用翻文档。
 *
 * 常量表是从 AOSP 官方源码程序化提取的（tools/gen_constants.py），
 * 所以这里查到的和源码里定义的完全一致，不会是手抄错的版本。
 */
public final class CmdKeys implements Shell.Command {

    // 常量表统一到 ConstTables，和 explain 的反查共用同一份定义
    public String name() { return "keys"; }
    public String desc() { return "查源码提取的常量表：settings / am / um / pm"; }
    public String usage() {
        return "keys tables                    列出可查的常量表\n"
             + "keys <表名> [前缀]              列出常量（可按前缀过滤）\n"
             + "keys <表名> find <关键字>        按名字或值搜索\n"
             + "\n"
             + "可用表名:\n"
             + "  global / secure / system   Settings 三张表的常量\n"
             + "  am                         ActivityManager（进程/启动结果码等）\n"
             + "  um                         UserManager（用户限制类常量）\n"
             + "  pm                         PackageManager（安装/权限/MATCH 标志等）\n"
             + "\n"
             + "例:\n"
             + "  keys global ADB            # 只看 ADB 开头的\n"
             + "  keys am START_             # 所有启动结果码\n"
             + "  keys pm find SIGNATURE     # 搜名字含 SIGNATURE 的\n"
             + "  keys um DISALLOW           # 所有「禁止」类用户限制\n"
             + "\n"
             + "数据来源: AOSP android16-release 官方源码程序化提取，\n"
             + "          由 tools/gen_constants.py 生成，共 800+ 个常量。\n"
             + "          升级源码后重跑脚本即可同步。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String table = Shell.need(argv, 0, usage()).toLowerCase();

        if (table.equals("tables")) {
            StringBuilder sb = new StringBuilder("可查的常量表:\n");
            sb.append(String.format("  %-10s %-34s %s%n", "表名", "来源类", "常量数"));
            for (String t : ConstTables.tableNames()) {
                int n = ConstTables.countOf(t);
                sb.append(String.format("  %-10s %-34s %d%n",
                        t, ConstTables.displayName(t), n));
            }
            return sb.toString();
        }

        String clsName = null;
        for (String t : ConstTables.tableNames()) {
            if (t.equals(table)) { clsName = ConstTables.displayName(t); break; }
        }
        if (clsName == null) {
            return "✘ 未知常量表: " + table + "\n  可用: " + tableNames();
        }

        Class<?> c;
        try {
            c = Class.forName("com.seltran.shell.kit." + clsName.replace('$', '$'));
        } catch (ClassNotFoundException e) {
            return "✘ 找不到常量类: " + clsName;
        }

        // keys <表> find <关键字>
        if (argv.length > 1 && argv[1].equals("find")) {
            String kw = Shell.need(argv, 2, usage()).toUpperCase();
            return search(c, kw);
        }

        // keys <表> [前缀]
        String prefix = argv.length > 1 ? argv[1].toUpperCase() : null;
        return list(c, prefix, clsName);
    }

    private static String tableNames() {
        StringBuilder sb = new StringBuilder();
        for (String t : ConstTables.tableNames()) sb.append(t).append(" ");
        return sb.toString().trim();
    }

    private static int countOf(String clsName) {
        try {
            return Class.forName("com.seltran.shell.kit." + clsName)
                    .getDeclaredFields().length;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String list(Class<?> c, String prefix, String clsName) {
        List<Field> fs = new ArrayList<>();
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            if (prefix != null && !f.getName().toUpperCase().startsWith(prefix)) continue;
            fs.add(f);
        }
        fs.sort(Comparator.comparing(Field::getName));

        if (fs.isEmpty()) {
            return prefix == null ? "（该表没有常量）"
                                  : "无匹配: " + prefix + "\n  用 keys " + clsName + " 看全部";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(clsName).append("（").append(fs.size()).append(" 个）──\n");
        for (Field f : fs) {
            sb.append(String.format("  %-44s %s%n", f.getName(), read(f)));
        }
        return sb.toString();
    }

    private static String search(Class<?> c, String kw) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        List<Field> fs = new ArrayList<>();
        for (Field f : c.getDeclaredFields()) fs.add(f);
        fs.sort(Comparator.comparing(Field::getName));
        for (Field f : fs) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            String val = read(f);
            if (f.getName().toUpperCase().contains(kw)
                    || val.toUpperCase().contains(kw)) {
                sb.append(String.format("  %-44s %s%n", f.getName(), val));
                n++;
            }
        }
        return n == 0 ? "无匹配: " + kw
                      : sb.insert(0, "匹配 " + n + " 个:\n").toString();
    }

    /** 读出静态常量值；String 直接读，基本类型直接读 */
    private static String read(Field f) {
        try {
            f.setAccessible(true);
            Object v = f.get(null);
            return String.valueOf(v);
        } catch (Throwable t) {
            return "<读取失败>";
        }
    }
}
