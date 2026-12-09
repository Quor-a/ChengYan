package com.seltran.server;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DT_NEEDED 依赖解析 —— 从「这个库叫什么」进一步到「它加载得起来吗」。
 *
 * ── 补的是哪一块 ──
 *
 * ElfInfo 能读出 SONAME / NEEDED / RPATH / RUNPATH，solib scan 能列出
 * 目录里有哪些 .so*。但两者之间缺一环：**把 NEEDED 名字和目录里实际
 * 存在的文件对起来**。加载器做的正是这件事 —— 它按 DT_NEEDED 里的
 * 字符串**精确**找文件，不看文件内部的 SONAME，也不会自动把
 * libtalloc.so 当成 libtalloc.so.2。
 *
 * 这就是 libtalloc.so.2 / libtalloc.so 那个故事的下半段：
 * proot 的 DT_NEEDED 写死 .so.2，APK 里只有 .so，所以必须在私有目录
 * 建 .so.2 → .so 的软链。libdeps 会直接把这个缺口报出来。
 *
 * ── 只读承诺 ──
 * 不建软链、不复制库、不改 LD_LIBRARY_PATH、不 dlopen、不装包。
 * 只 stat 和读 ELF 头。需要修环境请用包管理器。
 */
final class LibDeps {

    /** 默认搜索目录：Android 上常见的位置。只读。 */
    private static final String[] DEFAULT_DIRS = {
            "/system/lib64", "/system/lib",
            "/vendor/lib64", "/vendor/lib",
            "/data/local/tmp",
    };

    private static final Pattern NEEDED = Pattern.compile("^NEEDED=(.+)$",
            Pattern.MULTILINE);
    private static final Pattern SONAME = Pattern.compile("^SONAME=(.+)$",
            Pattern.MULTILINE);

    /**
     * @param path 目标 ELF 文件
     * @param dirs 额外搜索目录（可为 null / 空）
     */
    static String resolve(String path, String[] dirs) {
        StringBuilder sb = new StringBuilder();
        sb.append("── DT_NEEDED 依赖解析（只读）──\n\n");

        if (path == null || path.trim().isEmpty()) {
            return sb.append("  ✘ 缺路径。用法: shelluid libdeps <so文件> [目录…]\n")
                     .toString();
        }
        File f = new File(path);
        if (!f.isFile()) {
            return sb.append("  ✘ 不是可读文件: ").append(path).append('\n')
                     .append("     App 侧读不到 /system 时要走这条 shell 通道。\n")
                     .toString();
        }

        String info;
        try {
            info = ElfInfo.parse(f);
        } catch (Throwable t) {
            return sb.append("  ✘ ELF 解析失败: ").append(t).append('\n')
                     .toString();
        }
        if (info == null || info.startsWith("✘")) {
            return sb.append("  ✘ 目标不是可解析的 ELF，或没有动态段:\n")
                     .append("     ").append(path).append('\n')
                     .append("     ").append(info == null ? "" : info.trim())
                     .append('\n').toString();
        }

        List<String> needed = new ArrayList<String>();
        Matcher m = NEEDED.matcher(info);
        while (m.find()) {
            String n = m.group(1).trim();
            if (!n.isEmpty() && !needed.contains(n)) needed.add(n);
        }

        sb.append("  目标   ").append(path).append('\n');
        Matcher sm = SONAME.matcher(info);
        sb.append("  SONAME ").append(sm.find() ? sm.group(1).trim() : "（无）")
          .append('\n');
        ElfHeader targetHdr = readHeader(f);
        sb.append("  ELF    ").append(targetHdr.describe()).append('\n');
        sb.append("  NEEDED ").append(needed.size()).append(" 项\n");
        sb.append("  搜索目录（按顺序，先命中先用）:\n");
        List<String> all = new ArrayList<String>();
        if (dirs != null) {
            for (String d : dirs) {
                if (d != null && !d.trim().isEmpty()
                        && !all.contains(d.trim())) all.add(d.trim());
            }
        }
        for (String d : DEFAULT_DIRS) {
            if (!all.contains(d)) all.add(d);
        }
        for (String d : all) {
            sb.append("    ").append(d)
              .append(new File(d).isDirectory() ? "" : "  （不存在/不可读）")
              .append('\n');
        }
        sb.append('\n');

        if (needed.isEmpty()) {
            sb.append("  这个库没有 DT_NEEDED（可能是静态链接产物或纯 JNI stub）。\n")
              .append("  没有依赖不等于能加载 —— 还要看符号版本和 ABI。\n\n");
        } else {
            int miss = 0, dangling = 0, sonameDiff = 0, abiDiff = 0;
            int asPath = 0;
            for (String n : needed) {
                // ★ DT_NEEDED 里带 '/' 时加载器**直接当路径用**，不走
                //   搜索目录。第一版把它拼进每个目录去找，必然报「缺」——
                //   而真实情况是：只要那个路径存在就能加载。静默误报。
                Found found;
                boolean byPath = n.indexOf('/') >= 0;
                if (byPath) {
                    asPath++;
                    found = describe(new File(n));
                } else {
                    found = find(n, all);
                }
                if (found == null) {
                    miss++;
                    sb.append("  ✘ ").append(n).append("  → 缺\n");
                    String hint = byPath ? null : linkerNameHint(n, all);
                    if (hint != null) {
                        sb.append("       ⚠ 目录里有 ").append(hint)
                          .append("（linker name），但加载器按\n")
                          .append("         DT_NEEDED 里的 '").append(n)
                          .append("' **精确**找，不会自动匹配。\n")
                          .append("         这正是 proot / Termux 要在私有目录\n")
                          .append("         建 ").append(n).append(" → ")
                          .append(hint).append(" 软链的原因。\n");
                    }
                } else if (found.dangling) {
                    dangling++;
                    sb.append("  ⚠ ").append(n).append("  → ").append(found.path)
                      .append(" 是**悬空软链** → ").append(found.target).append('\n');
                } else {
                    sb.append("  ✔ ").append(n).append("  → ").append(found.path);
                    if (byPath) {
                        sb.append("（★ 按 NEEDED 里的路径直取，**不查搜索目录**）");
                    } else if (found.link) {
                        sb.append("（软链 → ").append(found.target).append('）');
                    } else {
                        sb.append("（常规文件）");
                    }
                    sb.append('\n');
                    // ★ 「找得到」最容易骗人的一条：文件在，但 ELF class /
                    //   machine 对不上，加载器会直接报 wrong ELF class。
                    //   之前只按名字找，会给出「全部找得到」的错误安慰。
                    if (found.hdr != null && targetHdr.ok && found.hdr.ok
                            && !found.hdr.compatible(targetHdr)) {
                        abiDiff++;
                        sb.append("       ✘ ABI 不一致：本依赖 ")
                          .append(found.hdr.describe()).append("，目标 ")
                          .append(targetHdr.describe()).append("。\n")
                          .append("         加载器会拒绝加载 —— 名字对上不代表能用。\n");
                    }
                    if (found.soname != null && !found.soname.equals(n)) {
                        sonameDiff++;
                        sb.append("       ⚠ 文件内部 SONAME 是 '")
                          .append(found.soname).append("'，与 NEEDED 名不同。\n")
                          .append("         加载器**按文件名找**，不校验内部 SONAME，\n")
                          .append("         所以这不算错，但改文件名不会改掉 DT_NEEDED。\n");
                    }
                }
            }
            sb.append('\n');
            sb.append("  ── 结论 ──\n");
            if (miss == 0 && dangling == 0) {
                sb.append("  全部 ").append(needed.size())
                  .append(" 项在这些目录里都找得到。\n");
            } else {
                sb.append("  ").append(miss).append(" 项缺失 / ")
                  .append(dangling).append(" 项悬空 → 运行时会报\n");
                sb.append("     \"error while loading shared libraries: ...\"\n");
            }
            // ★ 总要说，不能只在「全找到」时说：部分缺失的场景同样
            //   容易让人以为「补上这几个就一定加载得起来」。
            sb.append("  ⚠ 但「找得到」≠「能加载」：符号版本、\n");
            sb.append("     SELinux、实际 LD_LIBRARY_PATH 都可能拦住。\n");
            sb.append("     这里只按给定目录做静态查找，没有真 dlopen。\n");
            if (abiDiff > 0) {
                sb.append("  ✘ ").append(abiDiff)
                  .append(" 项 ELF class / machine 与目标不一致（见上）。\n");
            } else {
                sb.append("  ✔ 找到的文件 ELF class / machine 与目标一致。\n");
                sb.append("     ⚠ 这只排除了一种失败原因，不是加载成功的证明。\n");
            }
            if (asPath > 0) {
                sb.append("  ").append(asPath)
                  .append(" 项 NEEDED 含 '/'，按路径直取（不查搜索目录）。\n");
            }
            if (sonameDiff > 0) {
                sb.append("  ").append(sonameDiff)
                  .append(" 项 SONAME 与文件名不同（见上，不算错）。\n");
            }
        }

        sb.append("\n  ★ 只读：不建软链、不复制、不改 LD_LIBRARY_PATH、不 dlopen。\n");
        sb.append("    真正修复请用包管理器；手工改系统目录容易弄坏环境。\n");
        return sb.toString();
    }

    // ── helpers ──

    private static final class Found {
        String path;
        boolean link;
        boolean dangling;
        String target = "";
        String soname;
        ElfHeader hdr;
    }

    /** 描述一个候选文件；文件根本不存在返回 null（不吞悬空软链）。 */
    private static Found describe(File f) {
        String target = linkTarget(f);
        boolean link = target != null;
        if (!link && !f.isFile()) return null;
        Found r = new Found();
        r.path = f.getAbsolutePath();
        r.link = link;
        if (link) {
            r.target = target;
            r.dangling = !new File(target).exists();
        }
        if (!r.dangling) {
            r.soname = readSoname(f);
            r.hdr = readHeader(f);
        }
        return r;
    }

    private static Found find(String name, List<String> dirs) {
        for (String d : dirs) {
            Found r = describe(new File(d, name));
            if (r != null) return r;
        }
        return null;
    }

    // ── ELF 头：只读前 20 字节，判 class / machine ──
    //
    // ★ 不碰 ElfInfo.java：那是 gen_elf_info.py 生成的，手工改会被
    //   下次生成覆盖。这里只取 EI_CLASS(偏移 4) 和 e_machine(偏移 18)。
    //   不查符号表、不重定位、不执行任何代码。
    private static final class ElfHeader {
        boolean ok;
        int bits;        // 32 / 64，0 = 未知
        int machine;     // e_machine 原值，不做硬编码映射（避免编造）

        String describe() {
            if (!ok) return "（读不到 ELF 头，无法判断 ABI）";
            return bits + " 位 / e_machine=" + machine;
        }

        boolean compatible(ElfHeader other) {
            return ok && other.ok && bits == other.bits
                    && machine == other.machine;
        }
    }

    private static ElfHeader readHeader(File f) {
        ElfHeader h = new ElfHeader();
        java.io.RandomAccessFile rf = null;
        try {
            rf = new java.io.RandomAccessFile(f, "r");
            if (rf.length() < 20) return h;
            byte[] b = new byte[20];
            rf.readFully(b);
            if ((b[0] & 0xFF) != 0x7F || b[1] != 'E' || b[2] != 'L'
                    || b[3] != 'F') {
                return h;
            }
            int cls = b[4] & 0xFF;
            h.bits = cls == 1 ? 32 : (cls == 2 ? 64 : 0);
            // e_machine 在 ELF header 偏移 18，2 字节；字节序看 EI_DATA(5)
            boolean le = (b[5] & 0xFF) != 2;
            int lo = b[18] & 0xFF, hi = b[19] & 0xFF;
            h.machine = le ? (lo | (hi << 8)) : ((lo << 8) | hi);
            h.ok = h.bits != 0;
        } catch (Throwable ignored) {
            return new ElfHeader();
        } finally {
            if (rf != null) {
                try { rf.close(); } catch (Throwable ignored) { }
            }
        }
        return h;
    }

    /**
     * 取软链目标，不是软链返回 null。
     *
     * ★ 这里踩过一次真实的坑：File.getCanonicalPath() 对**悬空**软链
     *   不解析（目标不存在时直接返回原路径），于是 abs.equals(canonical)
     *   为真，悬空链被当成「普通缺失」—— 最需要报出来的那条信息丢了。
     *   实测：
     *     dangling -> exists=false, canon=dangling（没解析）
     *     good     -> exists=true,  canon=real.so（解析了）
     *   所以优先用 java.nio.file.Files.isSymbolicLink / readSymbolicLink，
     *   java.io 的 canonical 差异只作为 fallback（老 ROM 无 nio 时，
     *   至少还能认出「目标存在」的软链）。
     */
    private static String linkTarget(File f) {
        try {
            java.nio.file.Path p = f.toPath();
            if (java.nio.file.Files.isSymbolicLink(p)) {
                java.nio.file.Path t = java.nio.file.Files.readSymbolicLink(p);
                if (t.isAbsolute()) return t.toString();
                File parent = f.getAbsoluteFile().getParentFile();
                return new File(parent, t.toString()).getAbsolutePath();
            }
        } catch (Throwable ignored) {
            // java.nio.file 需要 API 26+；老 ROM 走下面的 fallback
        }
        try {
            File abs = f.getAbsoluteFile();
            File can = abs.getCanonicalFile();
            if (!abs.equals(can)) return can.getAbsolutePath();
        } catch (Throwable ignored) { }
        return null;
    }

    private static String readSoname(File f) {
        try {
            String s = ElfInfo.parse(f);
            if (s == null) return null;
            Matcher m = SONAME.matcher(s);
            return m.find() ? m.group(1).trim() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * NEEDED=libtalloc.so.2 但目录里只有 libtalloc.so 时给提示。
     * 取「去掉 .so 后版本号」的无版本名。
     */
    private static String linkerNameHint(String needed, List<String> dirs) {
        int i = needed.indexOf(".so.");
        if (i < 0) return null;
        String bare = needed.substring(0, i) + ".so";
        if (bare.equals(needed)) return null;
        for (String d : dirs) {
            if (new File(d, bare).isFile()) return bare;
        }
        return null;
    }

    private LibDeps() { }
}
