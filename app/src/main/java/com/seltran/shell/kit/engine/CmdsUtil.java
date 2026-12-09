package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Settings;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具命令组：快照对比、别名、输出导出。
 *
 * snap 是这一组的核心：做系统实验时，最常问的问题就是
 * "我到底改了什么"。快照 + 对比直接给出答案，不用靠记忆。
 */
public final class CmdsUtil {

    public static void register(Shell sh) {
        sh.register(new CmdSnap());
        sh.register(new CmdAlias());
        sh.register(new CmdSave());
    }

    // ==================================================================
    //  snap — 设置快照与对比
    // ==================================================================

    static class CmdSnap implements Shell.Command {

        /** 名字 → 快照内容（key 形如 "global.adb_enabled"） */
        private static final Map<String, Map<String, String>> SNAPS =
                new LinkedHashMap<>();

        public String name() { return "snap"; }
        public String desc() { return "★ 保存设置快照并对比，看清自己到底改了什么"; }
        public String usage() {
            return "snap save [名字]     保存当前三张设置表快照（默认名 default）\n"
                 + "snap diff [名字]     对比当前与快照，列出新增/删除/变化\n"
                 + "snap list           列出已保存的快照\n"
                 + "snap rm <名字>       删除快照\n"
                 + "\n"
                 + "典型流程:\n"
                 + "  snap save before          # 改之前存一份\n"
                 + "  settings put global xxx 1 # 做你的改动\n"
                 + "  snap diff before          # 看看到底变了什么\n"
                 + "\n"
                 + "覆盖三张表: Global / Secure / System（直接 query ContentResolver）\n"
                 + "快照只存在内存里，退出 App 就没了。要长期保存用 save 导出。";
        }

        public String exec(String[] argv, Shell sh) {
            String sub = Shell.need(argv, 0, usage());
            switch (sub) {
                case "save": {
                    String name = argv.length > 1 ? argv[1] : "default";
                    Map<String, String> m = capture(sh.context());
                    SNAPS.put(name, m);
                    String extra = "";
                    if (m.containsKey("secure.android_id")) {
                        extra = "\n\n  ⚠ 里面的 secure.android_id 是本 App 专属的 SSAID，\n"
                              + "  不是设备级 ANDROID_ID（官方按 uid 隔离）。\n"
                              + "  详情: ssaid";
                    }
                    return "✔ 已保存快照「" + name + "」，共 " + m.size() + " 个键值" + extra;
                }
                case "diff": {
                    String name = argv.length > 1 ? argv[1] : "default";
                    Map<String, String> old = SNAPS.get(name);
                    if (old == null) {
                        return "✘ 没有名为「" + name + "」的快照\n"
                             + "  已有的: " + (SNAPS.isEmpty() ? "（无）" : SNAPS.keySet());
                    }
                    return diff(old, capture(sh.context()), name);
                }
                case "list": {
                    if (SNAPS.isEmpty()) return "（还没有快照）\n  用 snap save 存一份";
                    StringBuilder sb = new StringBuilder();
                    for (Map.Entry<String, Map<String, String>> e : SNAPS.entrySet()) {
                        sb.append(String.format("  %-20s %d 个键值%n",
                                e.getKey(), e.getValue().size()));
                    }
                    return sb.toString();
                }
                case "rm": {
                    String name = Shell.need(argv, 1, usage());
                    return SNAPS.remove(name) != null
                            ? "✔ 已删除快照「" + name + "」"
                            : "✘ 没有该快照: " + name;
                }
                default:
                    throw new Shell.CmdException("未知子命令: " + sub);
            }
        }

        /** 抓取三张表的当前内容 */
        private static Map<String, String> capture(Context ctx) {
            Map<String, String> out = new LinkedHashMap<>();
            collect(ctx, Settings.Global.CONTENT_URI, "global", out);
            collect(ctx, Settings.Secure.CONTENT_URI, "secure", out);
            collect(ctx, Settings.System.CONTENT_URI, "system", out);
            return out;
        }

        private static void collect(Context ctx, Uri uri, String prefix,
                                    Map<String, String> out) {
            ContentResolver cr = ctx.getContentResolver();
            try (Cursor c = cr.query(uri, null, null, null, null)) {
                if (c == null) return;
                int iName = c.getColumnIndex("name");
                int iVal = c.getColumnIndex("value");
                if (iName < 0 || iVal < 0) return;
                while (c.moveToNext()) {
                    out.put(prefix + "." + c.getString(iName), c.getString(iVal));
                }
            } catch (Throwable ignored) {
                // 某张表查不了就跳过，不影响其它表
            }
        }

        private static String diff(Map<String, String> old,
                                   Map<String, String> now, String name) {
            List<String> added = new ArrayList<>();
            List<String> removed = new ArrayList<>();
            List<String> changed = new ArrayList<>();

            for (Map.Entry<String, String> e : now.entrySet()) {
                String k = e.getKey(), v = e.getValue();
                if (!old.containsKey(k)) added.add(k + " = " + v);
                else if (!eq(old.get(k), v)) {
                    changed.add(k + " : " + old.get(k) + " → " + v);
                }
            }
            for (String k : old.keySet()) {
                if (!now.containsKey(k)) removed.add(k + "（原 " + old.get(k) + "）");
            }

            if (added.isEmpty() && removed.isEmpty() && changed.isEmpty()) {
                // 两种可能，下一步动作完全不同，必须说清楚：
                //   1. 键被迁移了 → 换个表写就行
                //   2. 权限被拒   → 根本做不到
                StringBuilder sb = new StringBuilder();
                sb.append("✔ 与快照「").append(name).append("」相比没有任何变化\n\n");
                sb.append("两种可能:\n");
                sb.append("  1. 写操作被拒（权限不够）—— 这是最常见的\n");
                sb.append("  2. 键被迁移了 —— 你写的是旧表名，框架转去别的表处理\n\n");
                sb.append("  先用 moved <键名> 排除第 2 种:\n");
                sb.append("    迁移了 → 换个表写就行\n");
                sb.append("    没迁移 → 就是权限问题，用 diag 看差哪个权限");
                return sb.toString();
            }

            StringBuilder sb = new StringBuilder();
            sb.append("── 与快照「").append(name).append("」的差异 ──\n");
            if (!changed.isEmpty()) {
                sb.append("\n【变化 ").append(changed.size()).append(" 项】\n");
                for (String s : changed) sb.append("  ~ ").append(s).append("\n");
            }
            if (!added.isEmpty()) {
                sb.append("\n【新增 ").append(added.size()).append(" 项】\n");
                for (String s : added) sb.append("  + ").append(s).append("\n");
            }
            if (!removed.isEmpty()) {
                sb.append("\n【删除 ").append(removed.size()).append(" 项】\n");
                for (String s : removed) sb.append("  - ").append(s).append("\n");
            }
            return sb.toString();
        }

        private static boolean eq(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }
    }

    // ==================================================================
    //  alias — 命令别名
    // ==================================================================

    static class CmdAlias implements Shell.Command {
        public String name() { return "alias"; }
        public String desc() { return "给常用命令起短名字"; }
        public String usage() {
            return "alias                        列出已有别名\n"
                 + "alias <名字> <命令…>           定义别名\n"
                 + "alias rm <名字>                删除别名\n"
                 + "\n"
                 + "例:\n"
                 + "  alias lg 'settings list global'\n"
                 + "  lg | grep adb\n"
                 + "  alias svc 'service list'\n"
                 + "  svc | grep wifi\n"
                 + "\n"
                 + "说明:\n"
                 + "  · 只能给命令开头起别名，不能覆盖已存在的命令名\n"
                 + "  · 别名后面仍可接参数和管道\n"
                 + "  · 只存在内存里，退出 App 就没了";
        }

        public String exec(String[] argv, Shell sh) {
            if (argv.length == 0) {
                Map<String, String> as = sh.aliases();
                if (as.isEmpty()) return "（还没有别名）\n  例: alias lg 'settings list global'";
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : as.entrySet()) {
                    sb.append(String.format("  %-12s → %s%n", e.getKey(), e.getValue()));
                }
                return sb.toString();
            }
            if (argv[0].equals("rm")) {
                String n = Shell.need(argv, 1, usage());
                sh.removeAlias(n);
                return "✔ 已删除别名 " + n;
            }
            String name = argv[0];
            if (sh.commands().containsKey(name.toLowerCase())) {
                throw new Shell.CmdException("不能给已存在的命令起别名: " + name);
            }
            if (argv.length < 2) throw new Shell.CmdException("别名需要指向一条命令");
            StringBuilder exp = new StringBuilder();
            for (int i = 1; i < argv.length; i++) {
                if (i > 1) exp.append(" ");
                exp.append(argv[i]);
            }
            sh.setAlias(name, exp.toString());
            return "✔ " + name + " → " + exp;
        }
    }

    // ==================================================================
    //  save — 导出输出
    // ==================================================================

    static class CmdSave implements Shell.Command {
        public String name() { return "save"; }
        public String desc() { return "把上一条命令的输出存成文件"; }
        public String usage() {
            return "save <文件名>        把上一条输出存下来\n"
                 + "save <文件名> <命令…>  直接执行并存下结果\n"
                 + "\n"
                 + "例:\n"
                 + "  sysinfo ; save sysinfo.txt        # 先跑再存\n"
                 + "  save svc.txt service list\n"
                 + "  save procs.txt am procs\n"
                 + "\n"
                 + "文件写到 App 的专属外部目录（getExternalFilesDir），\n"
                 + "不需要任何存储权限，也不会污染公共目录。\n"
                 + "路径会在输出里显示，用 adb pull 或文件管理器都能取到。";
        }

        public String exec(String[] argv, Shell sh) {
            String filename = Shell.need(argv, 0, usage());
            // 🔴 顺序关键：先校验、再补 .txt。
            //    反过来的话 "../../x" 会先变成 "../../x.txt" 再校验，
            //    只要校验逻辑写宽一点就漏。
            if (!safeFilename(filename)) {
                return "✘ 文件名不合法: " + filename
                     + "\n  只允许单层文件名，不能含 / \\ 或 ..，也不能以 / 开头。";
            }
            if (!filename.endsWith(".txt")) filename += ".txt";

            String content;
            if (argv.length > 1) {
                StringBuilder cmd = new StringBuilder();
                for (int i = 1; i < argv.length; i++) {
                    if (i > 1) cmd.append(" ");
                    cmd.append(argv[i]);
                }
                content = sh.exec(cmd.toString());
            } else {
                content = sh.lastOutput();
                if (content.isEmpty()) return "✘ 上一条命令没有输出可保存";
            }

            File dir = sh.context().getExternalFilesDir(null);
            if (dir == null) return "✘ 外部存储不可用";
            if (!dir.exists() && !dir.mkdirs()) return "✘ 无法创建目录: " + dir;

            File target = new File(dir, filename);
            // 双保险：即便 safeFilename 被改坏，canonical 前缀也必须仍在
            // App 专属目录内。软链指向目录外时这里一样拦得住。
            try {
                String root = dir.getCanonicalPath();
                String real = target.getCanonicalPath();
                if (!real.startsWith(root + File.separator)) {
                    return "✘ 写入路径越出 App 专属目录: " + filename;
                }
            } catch (Throwable t) {
                return "✘ 路径解析失败: " + t.getMessage();
            }
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(content.getBytes("UTF-8"));
            } catch (Throwable t) {
                return "✘ 写入失败: " + t.getMessage();
            }
            return "✔ 已保存 " + content.length() + " 字符\n  路径: " + target.getAbsolutePath()
                 + "\n  取回: adb pull " + target.getAbsolutePath();
        }

        /**
         * 文件名校验：**只给 save 用**，和 Safety.isSafeName() 不是一回事。
         * 后者按驼峰切词判断「方法名是不是写语义」，词表跟路径完全无关，
         * 拿它校验 "../../x.txt" 会得出无意义的结果。
         *
         * 注意 Java 的 new File(parent, child) 对以 / 开头的 child **不会**
         * 忽略 parent（会拼成 parent/child），所以这里仍显式拒绝前导分隔符，
         * 并把 .. 与分隔符一起挡掉；canonical 前缀校验在调用点再兜一层。
         */
        static boolean safeFilename(String name) {
            if (name == null || name.isEmpty()) return false;
            if (name.length() > 120) return false;
            if (".".equals(name) || "..".equals(name)) return false;
            if (name.startsWith("/") || name.startsWith("\\")) return false;
            if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return false;
            if (name.contains("..")) return false;
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (c < 0x20 || c == 0x7f) return false;
            }
            return true;
        }
    }

    private CmdsUtil() {
    }
}
