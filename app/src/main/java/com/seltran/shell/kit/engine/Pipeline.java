package com.seltran.shell.kit.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 管道：把命令输出交给过滤器链式处理。
 *
 *   service list | grep wifi
 *   settings list global | grep adb | wc -l
 *   dumpsys power | head 30
 *   pm list | sort | uniq | wc -l
 *
 * 用法和 Unix 管道一样，但过滤器是在 Java 里直接对字符串处理的，
 * 不 fork 任何进程。
 */
public final class Pipeline {

    // ==================================================================
    //  过滤器接口
    // ==================================================================

    public interface Filter {
        String name();
        String usage();
        String desc();
        /** @param input 上一段的输出  @param args 过滤器参数（不含过滤器名） */
        String apply(String input, String[] args);
    }

    private static final List<Filter> FILTERS = new ArrayList<>();
    static {
        FILTERS.add(new Grep());
        FILTERS.add(new Head());
        FILTERS.add(new Tail());
        FILTERS.add(new Wc());
        FILTERS.add(new Sort());
        FILTERS.add(new Uniq());
        FILTERS.add(new Cut());
        FILTERS.add(new Trim());
        FILTERS.add(new Reverse());
        FILTERS.add(new Count());
    }

    public static List<Filter> all() {
        return Collections.unmodifiableList(FILTERS);
    }

    public static String filterHelp() {
        StringBuilder sb = new StringBuilder();
        sb.append("可用过滤器:\n");
        for (Filter f : FILTERS) {
            sb.append(String.format("  %-8s %-28s %s%n", f.name(), f.usage(), f.desc()));
        }
        return sb.toString();
    }

    // ==================================================================
    //  解析与执行
    // ==================================================================

    /** 管道分隔符，支持 | 和 || 之外的写法 */
    private static final String PIPE = "|";

    /**
     * 按 | 切分成若干段。引号内的 | 不切分。
     */
    public static List<String> split(String line) {
        List<String> segs = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                cur.append(c);
            } else if (c == '|') {
                segs.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        segs.add(cur.toString().trim());
        return segs;
    }

    /**
     * 执行整条管线。
     * @param shell 引擎，第一段交给它执行
     * @param line  完整命令行（含 | ）
     */
    public static String run(Shell shell, String line) {
        List<String> segs = split(line);
        if (segs.isEmpty()) return "";

        String current = shell.run(segs.get(0));
        for (int i = 1; i < segs.size(); i++) {
            String seg = segs.get(i);
            if (seg.isEmpty()) continue;
            String[] tok = Shell.tokenize(seg);
            String fname = tok[0].toLowerCase();
            String[] fargs = new String[tok.length - 1];
            System.arraycopy(tok, 1, fargs, 0, fargs.length);

            Filter f = find(fname);
            if (f == null) {
                return current + "\n✘ 未知过滤器: " + fname + "\n" + filterHelp();
            }
            try {
                current = f.apply(current == null ? "" : current, fargs);
            } catch (Shell.CmdException e) {
                return "✘ " + fname + ": " + e.getMessage();
            }
        }
        return current;
    }

    private static Filter find(String name) {
        for (Filter f : FILTERS) {
            if (f.name().equals(name)) return f;
        }
        return null;
    }

    private static String[] lines(String s) {
        return s == null ? new String[0] : s.split("\\r?\\n");
    }

    // ==================================================================
    //  grep
    // ==================================================================

    static class Grep implements Filter {
        public String name() { return "grep"; }
        public String usage() { return "grep <模式> [-i] [-v]"; }
        public String desc() { return "按正则筛选行（-i 忽略大小写 -v 反向）"; }

        public String apply(String input, String[] args) {
            if (args.length == 0) throw new Shell.CmdException("grep 需要模式");
            boolean ignoreCase = false, invert = false;
            for (String a : args) {
                if (a.equals("-i")) ignoreCase = true;
                if (a.equals("-v")) invert = true;
            }
            String pattern = args[0];
            Pattern p;
            try {
                p = Pattern.compile(pattern,
                        ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
            } catch (PatternSyntaxException e) {
                throw new Shell.CmdException("正则语法错误: " + pattern);
            }
            StringBuilder sb = new StringBuilder();
            int hits = 0;
            for (String l : lines(input)) {
                Matcher m = p.matcher(l);
                boolean match = m.find();
                if (match ^ invert) {
                    sb.append(l).append("\n");
                    hits++;
                }
            }
            if (hits == 0) sb.append("（grep 无匹配: ").append(pattern).append("）");
            return sb.toString();
        }
    }

    // ==================================================================
    //  head / tail
    // ==================================================================

    static class Head implements Filter {
        public String name() { return "head"; }
        public String usage() { return "head [行数]"; }
        public String desc() { return "取前 N 行（默认 10）"; }

        public String apply(String input, String[] args) {
            int n = args.length > 0 ? Integer.parseInt(args[0]) : 10;
            String[] ls = lines(input);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(n, ls.length); i++) sb.append(ls[i]).append("\n");
            return sb.toString();
        }
    }

    static class Tail implements Filter {
        public String name() { return "tail"; }
        public String usage() { return "tail [行数]"; }
        public String desc() { return "取后 N 行（默认 10）"; }

        public String apply(String input, String[] args) {
            int n = args.length > 0 ? Integer.parseInt(args[0]) : 10;
            String[] ls = lines(input);
            int start = Math.max(0, ls.length - n);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < ls.length; i++) sb.append(ls[i]).append("\n");
            return sb.toString();
        }
    }

    // ==================================================================
    //  wc / count
    // ==================================================================

    static class Wc implements Filter {
        public String name() { return "wc"; }
        public String usage() { return "wc [-l|-w|-c]"; }
        public String desc() { return "统计行数/词数/字符数（默认 -l）"; }

        public String apply(String input, String[] args) {
            String mode = args.length > 0 ? args[0] : "-l";
            String[] ls = lines(input);
            switch (mode) {
                case "-l": return String.valueOf(ls.length);
                case "-w": {
                    int n = 0;
                    for (String l : ls) n += l.trim().isEmpty() ? 0 : l.trim().split("\\s+").length;
                    return String.valueOf(n);
                }
                case "-c": return String.valueOf(input.length());
                default: throw new Shell.CmdException("wc 只支持 -l / -w / -c");
            }
        }
    }

    static class Count implements Filter {
        public String name() { return "count"; }
        public String usage() { return "count"; }
        public String desc() { return "统计非空行数"; }

        public String apply(String input, String[] args) {
            int n = 0;
            for (String l : lines(input)) if (!l.trim().isEmpty()) n++;
            return String.valueOf(n);
        }
    }

    // ==================================================================
    //  sort / uniq / reverse
    // ==================================================================

    static class Sort implements Filter {
        public String name() { return "sort"; }
        public String usage() { return "sort [-r]"; }
        public String desc() { return "排序（-r 降序）"; }

        public String apply(String input, String[] args) {
            List<String> ls = new ArrayList<>(java.util.Arrays.asList(lines(input)));
            Collections.sort(ls);
            if (args.length > 0 && args[0].equals("-r")) Collections.reverse(ls);
            StringBuilder sb = new StringBuilder();
            for (String l : ls) sb.append(l).append("\n");
            return sb.toString();
        }
    }

    static class Uniq implements Filter {
        public String name() { return "uniq"; }
        public String usage() { return "uniq"; }
        public String desc() { return "去掉相邻重复行"; }

        public String apply(String input, String[] args) {
            String[] ls = lines(input);
            StringBuilder sb = new StringBuilder();
            String prev = null;
            for (String l : ls) {
                if (prev == null || !l.equals(prev)) sb.append(l).append("\n");
                prev = l;
            }
            return sb.toString();
        }
    }

    static class Reverse implements Filter {
        public String name() { return "reverse"; }
        public String usage() { return "reverse"; }
        public String desc() { return "反转行顺序"; }

        public String apply(String input, String[] args) {
            List<String> ls = new ArrayList<>(java.util.Arrays.asList(lines(input)));
            Collections.reverse(ls);
            StringBuilder sb = new StringBuilder();
            for (String l : ls) sb.append(l).append("\n");
            return sb.toString();
        }
    }

    // ==================================================================
    //  cut / trim
    // ==================================================================

    static class Cut implements Filter {
        public String name() { return "cut"; }
        public String usage() { return "cut -d <分隔符> -f <列号>"; }
        public String desc() { return "按列切分，如 cut -d = -f 2"; }

        public String apply(String input, String[] args) {
            String delim = "=";
            int field = 1;
            for (int i = 0; i < args.length - 1; i++) {
                if (args[i].equals("-d")) delim = args[i + 1];
                if (args[i].equals("-f")) field = Integer.parseInt(args[i + 1]);
            }
            StringBuilder sb = new StringBuilder();
            for (String l : lines(input)) {
                String[] parts = l.split(Pattern.quote(delim));
                if (parts.length >= field) sb.append(parts[field - 1].trim()).append("\n");
            }
            return sb.toString();
        }
    }

    static class Trim implements Filter {
        public String name() { return "trim"; }
        public String usage() { return "trim"; }
        public String desc() { return "去掉每行首尾空白、丢掉空行"; }

        public String apply(String input, String[] args) {
            StringBuilder sb = new StringBuilder();
            for (String l : lines(input)) {
                String t = l.trim();
                if (!t.isEmpty()) sb.append(t).append("\n");
            }
            return sb.toString();
        }
    }

    private Pipeline() {
    }
}
