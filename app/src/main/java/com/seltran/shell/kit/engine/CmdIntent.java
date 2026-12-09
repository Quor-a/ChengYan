package com.seltran.shell.kit.engine;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;

import java.util.List;

/**
 * intent —— 发送广播、启动 Activity/Service。
 *
 * 这条路的特别之处：它不碰系统服务，而是去敲别的组件（包括系统组件）的门。
 * 那些声明了 exported="true" 又没加 permission 的组件，普通 App 就能直接拉起来——
 * 包括 Settings 里一堆没在菜单里出现的隐藏调试界面。
 */
public final class CmdIntent implements Shell.Command {

    public String name() { return "intent"; }
    public String desc() { return "★ 发广播 / 启动 Activity 与 Service（含隐藏界面）"; }
    public String usage() {
        return "intent broadcast <action> [k=v…]       发广播\n"
             + "intent activity <action> [k=v…]        启动 Activity\n"
             + "intent service <action> [k=v…]         启动 Service\n"
             + "intent component <包名> <类名> [k=v…]    按组件名精确启动\n"
             + "intent resolve <action>                看有哪些组件响应这个 action\n"
             + "intent actions [前缀]                   列出 Intent 官方常量\n"
             + "\n"
             + "附加参数写法:\n"
             + "  s:k=v    String     i:k=v    int     b:k=v    boolean\n"
             + "  l:k=v    long       f:k=v    float\n"
             + "  d:<uri>  设置 data（打开网页/文件必须有它）\n"
             + "  t:<mime> 设置 type，可与 d: 同用（内部走 setDataAndType）\n"
             + "  F:<整数|0x…> 追加 flag，如 F:0x10000000 = NEW_TASK\n"
             + "  不写类型前缀则按 String\n"
             + "\n"
             + "例:\n"
             + "  intent actions SETTINGS                 # 找 settings 相关 action\n"
             + "  intent activity android.settings.SETTINGS\n"
             + "  intent broadcast android.intent.action.CLOSE_SYSTEM_DIALOGS\n"
             + "  intent component com.android.settings com.android.settings.Settings\n"
             + "  intent resolve android.intent.action.MAIN\n"
             + "  intent activity android.intent.action.VIEW d:https://example.com\n"
             + "                                           # 系统浏览器打开网页\n"
             + "  intent activity android.intent.action.VIEW d:content://… t:audio/*\n"
             + "                                           # 系统音乐播放器\n"
             + "  intent activity android.intent.action.VIEW d:content://… t:application/pdf\n"
             + "                                           # 系统文档/查看器\n"
             + "\n"
             + "说明:\n"
             + "  · 启动 Activity 不需要任何权限，能不能起来看对方是否 exported\n"
             + "  · 发广播同理，对方若声明了 receiver permission 则会被拒\n"
             + "  · 从后台启动 Activity 在 Android 10+ 受限，可能静默失败\n"
             + "  · 这是「用系统自己的界面去改设置」的合法路径之一";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        Context ctx = sh.context();

        switch (sub) {
            case "broadcast": {
                String action = Shell.need(argv, 1, usage());
                Intent it = new Intent(action);
                fillExtras(it, argv, 2);
                try {
                    ctx.sendBroadcast(it);
                    return "✔ 广播已发出: " + action
                         + (it.getExtras() == null ? "" : "\n  extras: " + it.getExtras());
                } catch (Throwable t) {
                    return err(t, "广播");
                }
            }

            case "activity": {
                String action = Shell.need(argv, 1, usage());
                Intent it = new Intent(action);
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                fillExtras(it, argv, 2);
                try {
                    ctx.startActivity(it);
                    return "✔ 已启动 Activity: " + action + "\n"
                         + "  注意: 若目标未导出或不存在会抛 ActivityNotFoundException；\n"
                         + "        Android 10+ 从后台启动可能被静默拦截（无异常但不显示）。";
                } catch (Throwable t) {
                    return err(t, "启动 Activity");
                }
            }

            case "service": {
                String action = Shell.need(argv, 1, usage());
                Intent it = new Intent(action);
                fillExtras(it, argv, 2);
                try {
                    ComponentName cn = ctx.startService(it);
                    return cn == null ? "✘ startService 返回 null"
                                      : "✔ 已启动 Service: " + cn.flattenToString();
                } catch (Throwable t) {
                    return err(t, "启动 Service");
                }
            }

            case "component": {
                String pkg = Shell.need(argv, 1, usage());
                String cls = Shell.need(argv, 2, usage());
                Intent it = new Intent();
                it.setComponent(new ComponentName(pkg, cls));
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                fillExtras(it, argv, 3);
                try {
                    ctx.startActivity(it);
                    return "✔ 已启动: " + pkg + "/" + cls;
                } catch (Throwable t) {
                    Throwable root = t;
                    while (root.getCause() != null) root = root.getCause();
                    if (root instanceof android.content.ActivityNotFoundException) {
                        return "✘ 组件不存在或未导出: " + pkg + "/" + cls + "\n"
                             + "  非 exported 的组件，普通 App 无法直接启动。";
                    }
                    return err(t, "启动组件");
                }
            }

            case "resolve": {
                String action = Shell.need(argv, 1, usage());
                PackageManager pm = ctx.getPackageManager();
                Intent probe = new Intent(action);
                List<ResolveInfo> acts =
                        pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
                List<ResolveInfo> svcs = pm.queryIntentServices(probe, 0);
                List<ResolveInfo> rcvs = pm.queryBroadcastReceivers(probe, 0);

                StringBuilder sb = new StringBuilder();
                sb.append("── 响应 ").append(action).append(" 的组件 ──\n");
                sb.append("\n【Activity ").append(acts.size()).append("】\n");
                for (ResolveInfo r : acts) {
                    ActivityInfo ai = r.activityInfo;
                    sb.append(String.format("  %-46s exported=%s%n",
                            ai.packageName + "/" + ai.name, ai.exported));
                }
                sb.append("\n【Service ").append(svcs.size()).append("】\n");
                for (ResolveInfo r : svcs) {
                    sb.append("  ").append(r.serviceInfo.packageName)
                      .append("/").append(r.serviceInfo.name).append("\n");
                }
                sb.append("\n【BroadcastReceiver ").append(rcvs.size()).append("】\n");
                for (ResolveInfo r : rcvs) {
                    sb.append("  ").append(r.activityInfo.packageName)
                      .append("/").append(r.activityInfo.name).append("\n");
                }
                sb.append("\n提示: exported=true 且无 permission 的，普通 App 就能直接拉起。\n")
                  .append("      受 Android 11+ 包可见性限制，部分三方组件可能看不到。");
                return sb.toString();
            }

            case "actions": {
                String prefix = argv.length > 1 ? argv[1].toUpperCase() : "ACTION_";
                List<String> out = new java.util.ArrayList<>();
                for (java.lang.reflect.Field f :
                        com.seltran.shell.kit.IntentKeys.class.getDeclaredFields()) {
                    String n = f.getName();
                    if (n.startsWith(prefix)) {
                        try {
                            f.setAccessible(true);
                            out.add(String.format("  %-46s %s%n", n, f.get(null)));
                        } catch (Throwable ignored) { }
                    }
                }
                java.util.Collections.sort(out);
                if (out.isEmpty()) return "无匹配: " + prefix;
                StringBuilder sb = new StringBuilder("匹配 " + out.size() + " 个:\n");
                for (String s : out) sb.append(s);
                return sb.toString();
            }

            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    /**
     * 按前缀填充 Intent。
     *
     * 前缀分两组，必须分开处理：
     *   d:&lt;uri&gt;      setData        （打开浏览器 / 音乐 / 文档必须有它）
     *   t:&lt;mime&gt;     setType
     *   F:&lt;整数|0x…&gt;  addFlags       （大写 F，和小写 f:float extra 区分）
     *   s:/i:/l:/f:/b: + k=v       extras
     *
     * 🔴 关键坑：Intent.setData() 会清掉 type，setType() 会清掉 data。
     *    两者同时出现时必须用 setDataAndType() 一次设完，否则「用浏览器
     *    打开带 MIME 的链接」会静默丢掉半个参数，而且不报错。
     */
    private static void fillExtras(Intent it, String[] argv, int start) {
        if (argv.length <= start) return;

        // 第一遍：只收结构字段，不碰 extras
        String data = null, mime = null;
        int flags = 0;
        for (int i = start; i < argv.length; i++) {
            String spec = argv[i];
            if (spec.startsWith("d:") && spec.length() > 2) {
                data = spec.substring(2);
            } else if (spec.startsWith("t:") && spec.length() > 2) {
                mime = spec.substring(2);
            } else if (spec.startsWith("F:") && spec.length() > 2) {
                try {
                    flags |= Integer.decode(spec.substring(2));
                } catch (NumberFormatException ignored) {
                    // 非法 flag 直接忽略，不让它变成 extra 静默混进去
                }
            }
        }
        if (data != null || mime != null) {
            it.setDataAndType(data == null ? null : android.net.Uri.parse(data), mime);
        }
        if (flags != 0) it.addFlags(flags);

        // 第二遍：extras，跳过 d:/t:/F: 结构前缀
        for (int i = start; i < argv.length; i++) {
            String spec = argv[i];
            if (spec.startsWith("d:") || spec.startsWith("t:")
                    || spec.startsWith("F:")) continue;
            int colon = spec.indexOf(':');
            String type = colon > 0 ? spec.substring(0, colon) : "s";
            String body = colon > 0 ? spec.substring(colon + 1) : spec;
            int eq = body.indexOf('=');
            if (eq <= 0) continue;
            String k = body.substring(0, eq);
            String v = body.substring(eq + 1);
            try {
                switch (type) {
                    case "i": it.putExtra(k, Integer.parseInt(v)); break;
                    case "l": it.putExtra(k, Long.parseLong(v)); break;
                    case "f": it.putExtra(k, Float.parseFloat(v)); break;
                    case "b": it.putExtra(k, Boolean.parseBoolean(v)); break;
                    default:  it.putExtra(k, v); break;
                }
            } catch (NumberFormatException e) {
                it.putExtra(k, v);
            }
        }
    }

    private static String err(Throwable t, String op) {
        Throwable root = t;
        while (root.getCause() != null) root = root.getCause();
        StringBuilder sb = new StringBuilder();
        sb.append("✘ ").append(op).append(" 失败: ")
          .append(root.getClass().getSimpleName()).append(": ")
          .append(root.getMessage() == null ? "" : root.getMessage()).append("\n");
        if (root instanceof SecurityException) {
            sb.append("  → 目标组件或广播加了权限保护，普通 App 被拒。");
        } else if (root instanceof android.content.ActivityNotFoundException) {
            sb.append("  → 没有 Activity 响应这个 action。");
        }
        return sb.toString();
    }
}
