package com.seltran.shell.kit.engine;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

/**
 * config —— 访问 Settings 的第四张表 DeviceConfig。
 *
 * ── 为什么单独做一条命令 ──
 *
 * 熟知的 Settings 只有三张表，但官方 Settings.java 的 CALL_METHOD
 * 常量里还有一整套 *_config：GET_config / PUT_config / LIST_config …
 * 那就是 DeviceConfig。
 *
 * 它和前三张表的关键区别：
 *
 *   三张表   存用户/系统偏好，值通常长期稳定
 *   Config   存**可远程更新的标志位**，值能被覆盖并同步
 *
 * 大量功能开关住在这里。想看清"某功能到底开没开"，只看前三张不够。
 *
 * ── 命名空间 ──
 *
 * Config 多一层 namespace（如 activity_manager、connectivity），
 * 访问形式是 (namespace, key) 二元组。LIST_namespaces_config
 * 能拿到全部命名空间，然后逐个 LIST_config 就能列出全部键值。
 *
 * ── 权限现实（必须说清） ──
 *
 * 官方注释写得非常明确：
 *
 *   "Only Android can read these and only a specific configuration
 *    service can write these."
 *
 * 读写方法上挂着 @RequiresPermission：
 *
 *   getStrings   → Manifest.permission.READ_DEVICE_CONFIG
 *   putString    → Manifest.permission.WRITE_DEVICE_CONFIG
 *
 * 这两个是平台签名级权限，第三方 App 拿不到。所以**普通 App 大概率
 * 什么都读不到**，返回空或抛 SecurityException。
 *
 * 这条命令的价值在于：让你亲手确认这一点，而不是猜。跑一次
 * devconfig namespaces 就知道了 —— 空结果不是命令坏了。
 *
 * ── 通道 ──
 *
 * 走 ContentProvider.call()，和 provider call 是同一条路径。
 * 这里按官方常量把方法名和参数键固定下来，省得手打。
 */
public final class CmdConfig implements Shell.Command {

    private static final Uri URI = Uri.parse("content://settings/config");

    public String name() { return "devconfig"; }
    public String desc() { return "★ Settings 第四张表 DeviceConfig：命名空间式功能开关"; }
    public String usage() {
        return "devconfig namespaces               ★ 列出全部命名空间\\n"
             + "devconfig list <namespace>          列出该命名空间下全部键值\\n"
             + "devconfig get <namespace> <键>       读一个\\n"
             + "devconfig put <namespace> <键> <值>   写一个\\n"
             + "devconfig syncmode                  读同步禁用模式\\n"
             + "devconfig methods                   列出全部官方 call 方法\\n"
             + "\\n"
             + "── 和三张表的区别 ──\\n"
             + "  三张表   存用户/系统偏好，值通常长期稳定\\n"
             + "  Config   存可远程更新的标志位，值能被覆盖并同步\\n"
             + "\\n"
             + "大量功能开关住在这里。想看清「某功能到底开没开」，\\n"
             + "只看 global/secure/system 三张表是不够的。\\n"
             + "\\n"
             + "── 命名空间 ──\\n"
             + "Config 多一层 namespace（如 activity_manager、connectivity），\\n"
             + "访问形式是 (namespace, key) 二元组，不是单个 key。\\n"
             + "\\n"
             + "典型流程:\\n"
             + "  devconfig namespaces           # 先看有哪些\\n"
             + "  config list activity_manager   # 再看某个里面有什么\\n"
             + "\\n"
             + "── 权限现实（先说清楚） ──\n"
             + "官方注释: \"Only Android can read these and only a specific\n"
             + "configuration service can write these.\"\n"
             + "读需要 READ_DEVICE_CONFIG，写需要 WRITE_DEVICE_CONFIG，\n"
             + "都是 signature 级 —— 普通 App 拿不到。\n"
             + "\n"
             + "所以跑出来是空的属于预期结果。这条命令的价值是让你\n"
             + "亲手确认这一点，而不是猜。\n"
             + "\n"
             + "── 别和 config 搞混 ──\n"
             + "  config     是 Resources.Configuration（屏幕/语言/深色模式等）\n"
             + "  devconfig  是本命令，Settings 的第四张表 DeviceConfig\n"
             + "两者完全无关，只是名字像。";
    }

    @Override
    public String exec(String[] argv, Shell sh) {
        String sub = Shell.need(argv, 0, usage());
        ContentResolver cr = sh.context().getContentResolver();

        switch (sub) {
            case "methods":
                return listMethods();
            case "svc":
                return svcInfo();
            case "namespaces":
                return namespaces(cr);
            case "list": {
                String ns = Shell.need(argv, 1, usage());
                return listNs(cr, ns);
            }
            case "get": {
                String ns = Shell.need(argv, 1, usage());
                String key = Shell.need(argv, 2, usage());
                return get(cr, ns, key);
            }
            case "put": {
                String ns = Shell.need(argv, 1, usage());
                String key = Shell.need(argv, 2, usage());
                String val = Shell.need(argv, 3, usage());
                return put(cr, ns, key, val);
            }
            case "syncmode":
                return syncMode(cr);
            case "writable":
                return writable(argv.length > 1 ? argv[1] : null);
            case "override":
                return overrideHelp();
            default:
                throw new Shell.CmdException("未知子命令: " + sub);
        }
    }

    // ==================================================================

    // ==================================================================
    //  svc —— DeviceConfig 还有一条独立通道
    // ==================================================================

    private static String svcInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("── device_config: 一个独立的 Binder 服务 ──\n\n");
        sb.append("  SettingsProvider 启动时除了注册 ContentProvider，\n");
        sb.append("  还**额外注册了一个独立的 Binder 服务**:\n\n");
        sb.append("      // SettingsProvider.java:436\n");
        sb.append("      ServiceManager.addService(\"")
          .append(DeviceConfigCmds.SERVICE)
          .append("\", new DeviceConfigService(this));\n\n");
        sb.append("  它实现 onShellCommand()，所以走 cmd 路径:\n\n");
        sb.append("      cmd ").append(DeviceConfigCmds.SERVICE).append(" <子命令>\n\n");
        sb.append("── 子命令 ").append(DeviceConfigCmds.cmds().length).append(" 个 ──\n\n");
        for (String c : DeviceConfigCmds.cmds()) {
            sb.append("      ").append(c).append("\n");
        }
        sb.append("\n  比 Provider 那套多不少: Provider 只有\n");
        sb.append("  GET/PUT/DELETE/LIST/RESET，这边还有 override /\n");
        sb.append("  clear_override / list_local_overrides /\n");
        sb.append("  set_sync_disabled_for_tests 等。\n\n");
        sb.append("── 权限检查的特别之处 ──\n\n");
        sb.append("      if (Flags.checkRootAndReadOnly()) {\n");
        sb.append("          if (isAconfigFlag(key)) {\n");
        sb.append("              if (!isRoot())  ... \"must be root to write aconfig flag\"\n");
        sb.append("              if (isReadOnly(key)) ... \"cannot write read-only flag\"\n");
        sb.append("          }\n");
        sb.append("      }\n\n");
        sb.append("  三点值得注意:\n");
        sb.append("   1. 只对 **aconfig flag** 检查，普通 Deviceconfig 键不走这分支\n");
        sb.append("   2. isRoot() 是 uid == Process.ROOT_UID，不是 signature 权限校验\n");
        sb.append("   3. 失败时**打印一行 Error 文本**，不抛异常 ——\n");
        sb.append("      调用方拿到的是正常输出，不是 SecurityException\n\n");
        sb.append("  第 3 点很关键: 你不会看到报错，只会看到一行\n");
        sb.append("  \"Error: must be root...\" 混在正常输出里。");
        return sb.toString();
    }

    private static String listMethods() {
        StringBuilder sb = new StringBuilder();
        sb.append("── DeviceConfig 的官方 call 方法 ──\\n\\n");
        for (String[] m : SettingsConfig.methods()) {
            sb.append(String.format("  %-38s %s%n", m[0], m[1]));
        }
        sb.append("\\n  方法名常量从官方 Settings.java 抽取，不是手抄的。\\n");
        sb.append("  直接调: provider call settings <方法> <k=v…>");
        return sb.toString();
    }

    private static String namespaces(ContentResolver cr) {
        Bundle in = new Bundle();
        Bundle out = call(cr, SettingsConfig.LIST_NAMESPACES, in);
        if (out == null) {
            return "✘ LIST_namespaces_config 调用失败\n\n"
                 + "  这大概率不是命令的问题。官方注释:\n"
                 + "    \"Only Android can read these...\"\n"
                 + "  读需要 READ_DEVICE_CONFIG（signature 级权限），\n"
                 + "  第三方 App 拿不到。\n\n"
                 + "  想确认是权限问题还是别的原因，用:\n"
                 + "    provider call settings LIST_namespaces_config\n"
                 + "  看返回的原始 Bundle。";
        }

        List<String> ns = new ArrayList<>();
        for (String k : out.keySet()) {
            Object v = out.get(k);
            if (v instanceof String) ns.add((String) v);
            else if (v instanceof java.util.Collection) {
                for (Object o : (java.util.Collection<?>) v) {
                    if (o instanceof String) ns.add((String) o);
                }
            } else if (v instanceof String[]) {
                for (String s : (String[]) v) ns.add(s);
            }
        }
        if (ns.isEmpty()) {
            return "（返回了 Bundle 但没有可识别的命名空间）\\n\\n"
                 + "  原始 Bundle:\\n  " + dump(out) + "\\n\\n"
                 + "  可能是权限限制，也可能返回结构与我预期不同。\\n"
                 + "  用 provider call settings LIST_namespaces_config 看原始结果。";
        }
        java.util.Collections.sort(ns);
        StringBuilder sb = new StringBuilder();
        sb.append("── DeviceConfig 命名空间 ").append(ns.size()).append(" 个 ──\\n\\n");
        for (String n : ns) sb.append("  ").append(n).append("\\n");
        sb.append("\\n  看某个里面有什么: config list <命名空间>");
        return sb.toString();
    }

    private static String listNs(ContentResolver cr, String ns) {
        // 官方 getStrings 用 createPrefix(namespace) = namespace + "/"
        // 注意结尾那个斜杠，少了就匹配不上
        Bundle in = new Bundle();
        in.putString(SettingsConfig.KEY_PREFIX, SettingsConfig.prefix(ns));
        Bundle out = call(cr, SettingsConfig.LIST, in);
        if (out == null) {
            return "✘ LIST_config 调用失败（命名空间: " + ns + "）\n"
                 + "  读需要 READ_DEVICE_CONFIG（signature 级），普通 App 拿不到。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(ns).append(" ──\\n\\n");
        int n = 0;
        List<String> keys = new ArrayList<>(out.keySet());
        java.util.Collections.sort(keys);
        for (String k : keys) {
            Object v = out.get(k);
            sb.append(String.format("  %-52s = %s%n", k, v));
            n++;
        }
        if (n == 0) {
            sb.append("（该命名空间下没有键值，或权限不足）\\n");
            sb.append("  原始 Bundle: ").append(dump(out));
        }
        return sb.toString();
    }

    private static String get(ContentResolver cr, String ns, String key) {
        // 官方 putString 用 createCompositeName(namespace, name)
        // = namespace + "/" + name。我第一版把 namespace 塞进 _prefix，
        // 去源码核对才发现错了 —— 单个读写走的是 composite name。
        Bundle out = call(cr, SettingsConfig.GET,
                SettingsConfig.composite(ns, key), null);
        if (out == null) {
            return "✘ GET_config 调用失败\n"
                 + "  读需要 READ_DEVICE_CONFIG（signature 级），\n"
                 + "  普通 App 拿不到 —— 这是预期结果，不是命令坏了。";
        }
        return "── " + ns + "/" + key + " ──\n\n" + dump(out);
    }

    private static String put(ContentResolver cr, String ns, String key, String val) {
        // 值放 extras，键是 NameValueTable.VALUE = "value"
        Bundle extras = new Bundle();
        extras.putString(SettingsConfig.KEY_VALUE, val);
        Bundle out = call(cr, SettingsConfig.PUT,
                SettingsConfig.composite(ns, key), extras);
        if (out == null) {
            return "✘ PUT_config 被拒\n"
                 + "  写需要 WRITE_DEVICE_CONFIG（signature 级）。\n"
                 + "  官方注释: only a specific configuration service\n"
                 + "  can write these —— 普通 App 拿不到。";
        }
        return "✔ 写入成功\n\n" + dump(out);
    }

    private static String syncMode(ContentResolver cr) {
        Bundle out = call(cr, SettingsConfig.GET_SYNC_DISABLED, new Bundle());
        if (out == null) return "✘ GET_SYNC_DISABLED_MODE_config 调用失败";
        StringBuilder sb = new StringBuilder("── 同步禁用模式 ──\\n\\n");
        sb.append(dump(out));
        sb.append("\\n  这个模式决定是否允许同步覆盖本地值。");
        return sb.toString();
    }

    // ==================================================================

    /**
     * 调 ContentProvider.call()。
     *
     * 签名是 call(method, arg, extras)：
     *   · arg    = 键名。对 GET/PUT/DELETE 就是 composite name
     *              （源码里 `case GET_GLOBAL -> getGlobalSetting(name)`，
     *              name 来自这个参数，不是 Bundle）
     *   · extras = 值等附加参数，键是 NameValueTable.VALUE = "value"
     *
     * 我第一版把键名塞进 Bundle 当 arg 传 null，去 SettingsProvider.java
     * 核对才发现传错了位置 —— 那样服务端拿到 name=null，什么都读不到。
     */
    // ==================================================================
    //  writable —— adb 可写白名单
    // ==================================================================

    private static String writable(String ns) {
        if (ns == null) {
            StringBuilder sb = new StringBuilder();
            sb.append("── DeviceConfig 可写命名空间白名单 ")
              .append(WritableNamespaces.count()).append(" 个 ──\n\n");
            sb.append("源码注释: \"Namespaces in which any flag can be written\n")
              .append("with adb. A security review is required for any prefix\n")
              .append("that is added to this list.\"\n\n");
            int per = 0;
            for (String n : WritableNamespaces.all()) {
                sb.append("  ").append(n);
                if (++per % 3 == 0) sb.append("\n");
                else sb.append(String.format("%-" + Math.max(2, 30 - n.length()) + "s", ""));
            }
            sb.append("\n\n  查某一个: config writable <命名空间>");
            return sb.toString();
        }
        boolean ok = WritableNamespaces.writable(ns);
        boolean deny = WritableNamespaces.deniedForBackgroundUser(ns);
        StringBuilder sb = new StringBuilder();
        sb.append("── ").append(ns).append(" ──\n\n");
        sb.append(Shell.kv("adb 可写", ok ? "是" : "否"));
        if (deny) {
            sb.append(Shell.kv("后台用户", "✘ 禁用"));
        }
        sb.append("\n  三档权限:\n");
        sb.append("    WRITE_DEVICE_CONFIG             → 全部可写（signature 级）\n");
        sb.append("    WRITE_ALLOWLISTED_DEVICE_CONFIG → 只能写白名单前缀\n");
        sb.append("    都没有                           → SecurityException\n\n");
        if (!ok) {
            sb.append("  本命名空间不在白名单里，普通手段写不进去。");
        } else {
            sb.append("  在白名单里 —— 有 WRITE_ALLOWLISTED_DEVICE_CONFIG 就能写。\n")
              .append("  但那个权限普通 App 也拿不到，实际只有 shell 能用。");
        }
        return sb.toString();
    }

    // ==================================================================
    //  override —— 官方 TODO 里承认"还没暴露为 API"的机制
    // ==================================================================

    private static String overrideHelp() {
        StringBuilder sb = new StringBuilder();
        sb.append("── device_config_overrides 覆盖机制 ──\n\n");
        sb.append("官方源码里有个常量，附带的 TODO 承认它还没进 API:\n\n");
        sb.append("    private static final String DEVICE_CONFIG_OVERRIDES_NAMESPACE\n");
        sb.append("            = \"device_config_overrides\";\n");
        sb.append("    // TODO(b/388901162): Remove this when the same constant\n");
        sb.append("    // is exposed as an API in DeviceConfig.\n\n");
        sb.append("── 用法 ──\n\n");
        sb.append("  键的格式: device_config_overrides/<命名空间>:<flag名>\n\n");
        sb.append(String.format("  例: %s%n",
                WritableNamespaces.overrideKey("activity_manager", "max_phantom_processes")));
        sb.append("\n  作用是覆盖某个 flag 而**不改原值** —— 便于调试时\n");
        sb.append("  临时改配置，不用动真实数据。\n\n");
        sb.append("── 权限 ──\n\n");
        sb.append("  写这个覆盖项同样要过 enforceDeviceConfigWritePermission()，\n");
        sb.append("  所以普通 App 一样写不了。\n\n");
        sb.append("  但读的时候有区别: 源码里有一段特殊处理，\n");
        sb.append("  遇到 device_config_overrides 命名空间会把它还原成\n");
        sb.append("  真实的 namespace/flag 再做白名单校验 —— 也就是说\n");
        sb.append("  能读到的前提是原 flag 本身可读。");
        return sb.toString();
    }

    private static Bundle call(ContentResolver cr, String method, String arg, Bundle extras) {
        try {
            return cr.call(URI, method, arg, extras);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 不需要 arg 的调用 */
    private static Bundle call(ContentResolver cr, String method, Bundle extras) {
        return call(cr, method, null, extras);
    }


    private static String dump(Bundle b) {
        StringBuilder sb = new StringBuilder();
        for (String k : b.keySet()) {
            sb.append("  ").append(k).append(" = ").append(b.get(k)).append("\\n");
        }
        if (sb.length() == 0) return "（空 Bundle）";
        return sb.toString();
    }
}
