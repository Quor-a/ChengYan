package com.seltran.shell.kit.engine;

import com.seltran.shell.kit.SysSettings;

/**
 * setnum —— 按类型读写设置表。
 *
 * settings 命令只能读写字符串。但设置表底层实际存的是字符串，
 * 各类型（int/float/long）由 Settings 自己转换，且**转换规则不一致**：
 *
 *   putInt    → 存整数字符串，读回 int
 *   putFloat  → 存浮点字符串
 *   putLong   → 存长整字符串
 *
 * 用 getString 去读一个 putFloat 写进去的值，拿到的是字符串原样；
 * 用 getInt 去读 float 值会抛异常或返回默认。
 * 这个错配很常见，本命令直接按类型来，避免踩坑。
 */
public final class CmdSetNum implements Shell.Command {

    public String name() { return "setnum"; }
    public String desc() { return "按 int/float/long 类型读写设置表（避免类型错配）"; }
    public String usage() {
        return "setnum get <表> <键> <类型> [默认]       读\n"
             + "setnum put <表> <键> <类型> <值>         写\n"
             + "\n"
             + "  <表>   global / secure / system\n"
             + "  <类型> int / float / long\n"
             + "\n"
             + "例:\n"
             + "  setnum get global adb_enabled int 0\n"
             + "  setnum put system screen_off_timeout int 60000\n"
             + "  setnum get global animator_duration_scale float 1.0\n"
             + "  setnum put secure long_press_timeout int 400\n"
             + "\n"
             + "── 为什么单开一条命令 ──\n"
             + "设置表底层存的全是字符串，类型由读写方法决定。\n"
             + "用错方法有两种后果:\n"
             + "  · getInt 读一个 float 值 → 抛异常或返回默认值，看起来像「没设置」\n"
             + "  · getString 读出来 → 拿到原始字符串，还得自己转\n"
             + "\n"
             + "本命令直接按类型走，读写配套，并顺带把底层原始字符串也打印出来，\n"
             + "方便对照看类型转换到底做了什么。\n"
             + "\n"
             + "权限: system 表可写（需 WRITE_SETTINGS）\n"
             + "      secure / global 表普通 App 不可写";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        SysSettings s = sh.settings();

        if (sub.equals("get")) {
            String table = Shell.need(argv, 1, usage()).toLowerCase();
            String key = Shell.need(argv, 2, usage());
            String type = Shell.need(argv, 3, usage()).toLowerCase();

            StringBuilder sb = new StringBuilder();
            sb.append("── ").append(table).append(".").append(key)
              .append(" (").append(type).append(") ──\n");

            // 先给底层原始字符串，方便对照
            String raw = rawGet(s, table, key);
            sb.append(Shell.kv("原始字符串", raw == null ? "(不存在)" : raw));

            try {
                switch (type) {
                    case "int": {
                        int def = argv.length > 4 ? Integer.parseInt(argv[4]) : 0;
                        sb.append(Shell.kv("int 值", typedGet(s, table, key, "int", def)));
                        break;
                    }
                    case "float": {
                        float def = argv.length > 4 ? Float.parseFloat(argv[4]) : 0f;
                        sb.append(Shell.kv("float 值", typedGet(s, table, key, "float", def)));
                        break;
                    }
                    case "long": {
                        long def = argv.length > 4 ? Long.parseLong(argv[4]) : 0L;
                        sb.append(Shell.kv("long 值", typedGet(s, table, key, "long", def)));
                        break;
                    }
                    default:
                        throw new Shell.CmdException("类型只支持 int / float / long");
                }
            } catch (NumberFormatException e) {
                throw new Shell.CmdException("默认值格式不对: " + argv[4]);
            }

            if (raw == null) {
                sb.append("\n该键不存在，返回的是默认值。\n")
                  .append("确认键名: settings list ").append(table)
                  .append(" | grep ").append(key);
            }
            return sb.toString();
        }

        if (sub.equals("put")) {
            String table = Shell.need(argv, 1, usage()).toLowerCase();
            String key = Shell.need(argv, 2, usage());
            String type = Shell.need(argv, 3, usage()).toLowerCase();
            String val = Shell.need(argv, 4, usage());

            boolean ok;
            try {
                ok = typedPut(s, table, key, type, val);
            } catch (NumberFormatException e) {
                throw new Shell.CmdException("值格式不对: " + val + "（应为 " + type + "）");
            }

            if (!ok) {
                return "✘ 写入失败\n"
                     + "  多半是权限不够。用 snap diff 或直接读回确认。\n"
                     + "  secure / global 表需要 WRITE_SECURE_SETTINGS（signature 级）。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("✔ 已写入 ").append(table).append(".").append(key)
              .append(" = ").append(val).append(" (").append(type).append(")\n");
            // 立刻读回验证，这是判断"到底写没写进去"最可靠的办法
            String back = rawGet(s, table, key);
            sb.append(Shell.kv("读回原始值", back == null ? "(读不到)" : back));
            if (back == null || !back.equals(val)) {
                sb.append("\n  ⚠ 读回值与写入值不一致，可能已被系统覆盖。\n")
                  .append("    典型: 亮度设为自动时手改的值会被自动亮度覆盖回去。\n")
                  .append("    用 watch 观察确认。");
            }
            return sb.toString();
        }

        throw new Shell.CmdException("未知子命令: " + sub);
    }

    // ==================================================================
    //  底层
    // ==================================================================

    private static String rawGet(SysSettings s, String table, String key) {
        switch (table) {
            case "global": return s.getGlobal(key);
            case "secure": return s.getSecure(key);
            case "system": return s.getSystem(key);
            default: throw new Shell.CmdException("表只支持 global / secure / system");
        }
    }

    private static String typedGet(SysSettings s, String table, String key,
                                   String type, Object def) {
        try {
            Object v;
            switch (type) {
                case "int":
                    v = table.equals("global") ? s.getGlobalInt(key, (Integer) def)
                      : table.equals("secure") ? s.getSecureInt(key, (Integer) def)
                      : s.getSystemInt(key, (Integer) def);
                    break;
                case "float":
                    v = table.equals("global") ? s.getGlobalFloat(key, (Float) def)
                      : null;   // SysSettings 未对 secure/system 暴露 float
                    if (v == null) return "(该表未提供 float 读取，请用 string 自行转换)";
                    break;
                case "long":
                    v = table.equals("global") ? s.getGlobalLong(key, (Long) def)
                      : table.equals("secure") ? s.getSecureLong(key, (Long) def)
                      : s.getSystemLong(key, (Long) def);
                    break;
                default: return "(未知类型)";
            }
            return String.valueOf(v);
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) root = root.getCause();
            return "读取异常: " + root.getClass().getSimpleName()
                 + "（多半是类型错配：这一项不是 " + type + "）";
        }
    }

    private static boolean typedPut(SysSettings s, String table, String key,
                                    String type, String val) {
        switch (type) {
            case "int": {
                int v = Integer.parseInt(val);
                if (table.equals("global")) return s.putGlobalInt(key, v);
                if (table.equals("secure")) return s.putSecureInt(key, v);
                return s.putSystemInt(key, v);
            }
            case "float": {
                float v = Float.parseFloat(val);
                if (table.equals("global")) return s.putGlobalFloat(key, v);
                throw new Shell.CmdException("该表未提供 float 写入，请用 settings put 写字符串");
            }
            case "long": {
                long v = Long.parseLong(val);
                if (table.equals("global")) return s.putGlobalLong(key, v);
                if (table.equals("secure")) return s.putSecureLong(key, v);
                return s.putSystemLong(key, v);
            }
            default:
                throw new Shell.CmdException("类型只支持 int / float / long");
        }
    }
}
