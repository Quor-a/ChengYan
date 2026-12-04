package com.seltran.shell.kit.engine;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 .prop 文件解析全量属性名。
 *
 * ── 解决什么问题 ──
 *
 * property_service 没有暴露遍历接口，SystemProperties 也没有 list 方法，
 * 所以"列出设备上全部属性"这件事，用 API 是做不到的。
 *
 * 但这些属性绝大多数都来自编译期写死的 .prop 文件：
 *   /system/build.prop、/vendor/build.prop、/product/build.prop …
 * 这些文件权限是 0644 全局可读，普通 App 直接 fopen 就能读。
 *
 * 于是就有了这条路：读文件拿到**全量属性名清单**，
 * 再用 SystemProperties.get() 拿每个的**运行时实际值**。
 * 两者分开取，就绕过了"无法枚举"的限制。
 */
final class PropFiles {

    /**
     * Android 8+ 按分区拆分的 prop 文件。
     * 不同设备存在哪些分区不一样，逐个试即可，读不到的跳过。
     */
    private static final String[] PATHS = {
            "/system/build.prop",
            "/system/default.prop",
            "/system_ext/build.prop",
            "/system_ext/etc/build.prop",
            "/vendor/build.prop",
            "/vendor/default.prop",
            "/vendor/etc/build.prop",
            "/product/build.prop",
            "/product/etc/build.prop",
            "/odm/build.prop",
            "/odm/etc/build.prop",
            "/system/vendor/build.prop",   // 老设备的兼容路径
            "/default.prop",
    };

    /** 一个 prop 文件的解析结果 */
    static final class FileInfo {
        final String path;
        final int count;
        final boolean readable;

        FileInfo(String path, int count, boolean readable) {
            this.path = path;
            this.count = count;
            this.readable = readable;
        }
    }

    /** 解析单个文件，返回 属性名 → 编译期值 */
    static Map<String, String> parse(String path) {
        Map<String, String> out = new LinkedHashMap<>();
        File f = new File(path);
        if (!f.canRead()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                // 跳过注释和空行
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (k.isEmpty()) continue;
                // 后出现的覆盖先出现的（同一文件里可能有重复键）
                out.put(k, v);
            }
        } catch (Throwable ignored) {
            // 读不了就返回已解析的部分
        }
        return out;
    }

    /** 解析全部文件，合并成一张表 */
    static Map<String, String> parseAll() {
        Map<String, String> all = new LinkedHashMap<>();
        for (String p : PATHS) {
            all.putAll(parse(p));
        }
        return all;
    }

    /** 各文件的可读性与条数，用于 propscan files */
    static List<FileInfo> survey() {
        List<FileInfo> out = new ArrayList<>();
        for (String p : PATHS) {
            File f = new File(p);
            boolean readable = f.canRead();
            int n = readable ? parse(p).size() : 0;
            out.add(new FileInfo(p, n, readable));
        }
        return out;
    }

    /** 可读文件数 */
    static int readableCount() {
        int n = 0;
        for (String p : PATHS) {
            if (new File(p).canRead()) n++;
        }
        return n;
    }

    private PropFiles() {
    }
}
