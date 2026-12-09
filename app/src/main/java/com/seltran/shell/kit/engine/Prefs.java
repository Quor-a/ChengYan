package com.seltran.shell.kit.engine;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 持久化层：让 shell 的历史、别名、变量、脚本在重启后还在。
 *
 * 之前这些东西全在内存里，退出 App 就没了 —— 每次重开都要重新敲一遍
 * alias 和实验脚本，很浪费。这里用 SharedPreferences 落地。
 *
 * 存的内容：
 *   history    命令历史（最多 200 条）
 *   alias.*    命令别名
 *   var.*      环境变量
 *   script.*   命名脚本
 *   init       启动脚本（每次开机会自动跑）
 */
public final class Prefs {

    private static final String FILE = "seltran_shell";

    private static final String KEY_HISTORY   = "history";
    private static final String KEY_INIT      = "init";
    private static final String PREFIX_ALIAS  = "alias.";
    private static final String PREFIX_VAR    = "var.";
    private static final String PREFIX_SCRIPT = "script.";

    private static final int MAX_HISTORY = 200;
    private static final int MAX_SCRIPT  = 100;

    private final SharedPreferences mSp;

    public Prefs(Context ctx) {
        mSp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ==================================================================
    //  命令历史
    // ==================================================================

    public List<String> loadHistory() {
        String raw = mSp.getString(KEY_HISTORY, "");
        List<String> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) out.add(line);
        }
        return out;
    }

    public void saveHistory(List<String> history) {
        List<String> tail = history.size() > MAX_HISTORY
                ? history.subList(history.size() - MAX_HISTORY, history.size())
                : history;
        mSp.edit().putString(KEY_HISTORY, String.join("\n", tail)).apply();
    }

    public void clearHistory() {
        mSp.edit().remove(KEY_HISTORY).apply();
    }

    // ==================================================================
    //  别名
    // ==================================================================

    public Map<String, String> loadAliases() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : mSp.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX_ALIAS) && e.getValue() instanceof String) {
                out.put(e.getKey().substring(PREFIX_ALIAS.length()), (String) e.getValue());
            }
        }
        return out;
    }

    public void saveAlias(String name, String expansion) {
        mSp.edit().putString(PREFIX_ALIAS + name, expansion).apply();
    }

    public void removeAlias(String name) {
        mSp.edit().remove(PREFIX_ALIAS + name).apply();
    }

    // ==================================================================
    //  环境变量
    // ==================================================================

    public Map<String, String> loadVars() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : mSp.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX_VAR) && e.getValue() instanceof String) {
                out.put(e.getKey().substring(PREFIX_VAR.length()), (String) e.getValue());
            }
        }
        return out;
    }

    public void saveVar(String key, String value) {
        mSp.edit().putString(PREFIX_VAR + key, value).apply();
    }

    // ==================================================================
    //  脚本
    // ==================================================================

    public Map<String, String> loadScripts() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : mSp.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX_SCRIPT) && e.getValue() instanceof String) {
                out.put(e.getKey().substring(PREFIX_SCRIPT.length()), (String) e.getValue());
            }
        }
        return out;
    }

    public String loadScript(String name) {
        return mSp.getString(PREFIX_SCRIPT + name, null);
    }

    public void saveScript(String name, String body) {
        mSp.edit().putString(PREFIX_SCRIPT + name, body).apply();
    }

    public void removeScript(String name) {
        mSp.edit().remove(PREFIX_SCRIPT + name).apply();
    }

    public int scriptCount() {
        int n = 0;
        for (String k : mSp.getAll().keySet()) {
            if (k.startsWith(PREFIX_SCRIPT)) n++;
        }
        return n;
    }

    // ==================================================================
    //  启动脚本
    // ==================================================================

    public String loadInit() {
        return mSp.getString(KEY_INIT, "");
    }

    public void saveInit(String body) {
        mSp.edit().putString(KEY_INIT, body).apply();
    }

    // ==================================================================
    //  整体清空
    // ==================================================================

    /** 清掉全部持久化内容（保留代码里的内置命令） */
    public void clearAll() {
        SharedPreferences.Editor ed = mSp.edit();
        for (String k : new ArrayList<>(mSp.getAll().keySet())) {
            ed.remove(k);
        }
        ed.apply();
    }

    /** 估算占用，避免脚本越写越大 */
    public int size() {
        return mSp.getAll().size();
    }
}
