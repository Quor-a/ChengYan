package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 安全判定：一个隐藏方法能不能在不带参数、或带一个安全默认值的
 * 情况下被自动调用。
 *
 * ── 为什么单独抽出来 ──
 *
 * `values`（读静态无参值）和 `fn`（探测纯函数）都需要同一套判定。
 * 放在两个类里各写一遍，规则就会漂移 —— 一边改了另一边没改，
 * 结果同一批方法在 A 命令里被调、在 B 命令里被拦，用户会困惑。
 *
 * ── 判定的核心难点 ──
 *
 * 最直觉的写法是"名字里不含 set/clear/remove 就算安全"，**这是错的**：
 *
 *   getGlobalAssetCount       含 "set"（Asset 里）    → 其实纯查询
 *   isCommunalProfileEnabled  含 "enable"             → 其实 is 查询
 *   getSyncDisabledMode       含 "disable"            → 其实 get 查询
 *
 * 子串匹配会把这三个全误杀。所以必须**驼峰分词后按完整词比对**：
 *
 *   getGlobalAssetCount      → [get, Global, Asset, Count]      无危险词 ✓
 *   isCommunalProfileEnabled → [is, ..., Enabled]  ≠ "Enable"   ✓
 *   removeAllProcessGroups   → [remove, ...]                    危险 ✓
 *
 * ── 宁可少跑，不可乱跑 ──
 *
 * 判定拿不准时一律返回 false（不调用）。漏掉几个只读方法只是少些输出，
 * 误调一个 `removeAllProcessGroups()` 会真的改系统状态。
 */
public final class Safety {

    /** 读语义前缀：以这些开头倾向于是查询 */
    private static final String[] READ_PREFIX = {
            "get", "is", "has", "peek", "my", "supports", "can", "should",
            "static", "list", "to", "resolve", "extract", "format", "check",
            "maybe", "are", "op", "permission", "mode", "uid", "importance",
            "process", "round", "str", "valid", "current",
    };

    /**
     * 写语义完整词。驼峰分词后的某一项等于其中任意一个即判定为危险。
     *
     * 注意这里都是**首字母大写的完整词**，比对时忽略大小写，
     * 所以 "Enabled" 会命中 "Enable"？不会 —— 是 equals 不是 contains。
     * 这正是我们要的：Enabled 是 is 查询的结果词，不是动作。
     */
    private static final String[] WRITE_WORD = {
            "Set", "Clear", "Remove", "Delete", "Invalidate", "Disable",
            "Enable", "Register", "Unregister", "Notify", "Shutdown",
            "Reboot", "Kill", "Destroy", "Finish", "Resume", "Cork",
            "Uncork", "Add", "Write", "Put", "Reset", "Create",
            "Start", "Stop", "Force", "Apply", "Commit", "Abort", "Wipe",
            "Format", "Unmount", "Mount", "Boot", "Crash", "Terminate",
            "Grant", "Revoke", "Install", "Uninstall", "Freeze",
            "Report", "Initialize", "Coerce", "Send", "Mirror", "Collect",
            "Prefix", "Read", "Wait", "Update",
    };

    /** 转换后缀：纯计算，把枚举/值转成字符串，无副作用 */
    private static final String[] CONVERT_SUFFIX = {
            "ToString", "ToStr", "ToName", "ToProto",
    };

    private Safety() { }

    /** 驼峰分词。isProcStateBackground → [is, Proc, State, Background] */
    public static List<String> splitCamel(String name) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_' || c == '$') {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
                continue;
            }
            if (i > 0 && Character.isUpperCase(c)
                    && !Character.isUpperCase(name.charAt(i - 1))) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            }
            cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /**
     * 名字是否属于"读"语义，可以自动调用。
     * 拿不准返回 false。
     */
    public static boolean isSafeName(String name) {
        if (name == null || name.isEmpty()) return false;

        // 转换器一律安全。它们不以 get/is 开头，按前缀规则会被误杀：
        //   lowPowerStandbyAllowedReasonsToString()
        for (String suf : CONVERT_SUFFIX) {
            if (name.endsWith(suf)) return true;
        }

        List<String> words = splitCamel(name);

        // 写语义优先：命中任意一个直接否掉
        for (String w : words) {
            for (String bad : WRITE_WORD) {
                if (w.equalsIgnoreCase(bad)) return false;
            }
        }

        // 读语义
        String lower = name.toLowerCase(Locale.ROOT);
        for (String p : READ_PREFIX) {
            if (lower.startsWith(p)) return true;
        }
        for (String w : words) {
            if (w.equals("Get") || w.equals("Is") || w.equals("Has")
                    || w.equals("To") || w.equals("Check")) {
                return true;
            }
        }
        return false;
    }

    /** 给一句人话解释为什么被判定为危险，便于用户理解而不是瞎猜 */
    public static String whyUnsafe(String name) {
        if (name == null) return "(空名)";
        for (String suf : CONVERT_SUFFIX) {
            if (name.endsWith(suf)) return "";
        }
        for (String w : splitCamel(name)) {
            for (String bad : WRITE_WORD) {
                if (w.equalsIgnoreCase(bad)) return "含写语义词 \"" + w + "\"";
            }
        }
        return "既非读语义开头，也无 Get/Is/Has/To/Check 词，判定保守";
    }
}
