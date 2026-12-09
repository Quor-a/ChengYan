package com.seltran.shell.kit.engine;

import java.io.File;

/**
 * solib —— 把 libtalloc.so.2 / libtalloc.so 这类「同一库的两个名字」讲清楚，
 * 并提供只读的 ELF .dynamic 观测。
 *
 * ── 三个名字，不是三个库 ──
 *
 *   real name     libtalloc.so.2.0.1   真实文件，runtime 包
 *   SONAME        libtalloc.so.2       软链 → real name；加载器按它找
 *   linker name   libtalloc.so         无版本软链；ld 的 -ltalloc 找它
 *                                     （属于 -dev / -devel 包）
 *
 * 关键在 ELF 里：ld 链接时把库的 DT_SONAME 拷成可执行文件的 DT_NEEDED，
 * 加载器只认 DT_NEEDED。所以**改文件名或建软链不会改掉 DT_NEEDED** ——
 * 把 .so.2 复制成 .so 让编译通过，运行时仍然要找 .so.2。
 *
 * ── 为什么 Android 上这两个名字会同时出现 ──
 *
 * proot / Termux 场景里，libproot.so 的 DT_NEEDED 写死是
 * libtalloc.so.2 和 libandroid-shmem.so；但 APK 的 jniLibs 要求条目
 * 命名成 lib*.so，于是 talloc 以 libtalloc.so 打进包里，运行时再在
 * 应用私有目录建 libtalloc.so.2 → libtalloc.so 的软链，并把
 * LD_LIBRARY_PATH 指过去。两个名字都出现，正是这个绕法的痕迹。
 *
 * ── 只读承诺 ──
 *
 * 本命令**不创建软链、不复制库、不改 LD_LIBRARY_PATH、不装包**。
 * 它只观测和解释。需要真正修复环境时请用包管理器，别手工改系统目录。
 */
public final class CmdSolib implements Shell.Command {

    public String name() { return "solib"; }
    public String desc() { return "★ ELF SONAME 观测：libtalloc.so.2 与 libtalloc.so 的关系（只读）"; }

    public String usage() {
        return "solib explain           三名字关系 + Android 上为何两个名字同时出现\n"
             + "solib elf <文件>        读 ELF .dynamic，输出 SONAME / NEEDED / RUNPATH\n"
             + "solib scan [目录]       列出 .so*，标出真实文件 / 软链 / 悬空软链\n"
             + "\n"
             + "── 只读承诺 ──\n"
             + "  不建软链、不复制库、不改 LD_LIBRARY_PATH、不装包。\n"
             + "  真正修复请用包管理器；手工改系统目录容易把环境弄坏。\n"
             + "\n"
             + "── 三种报错，别混 ──\n"
             + "  cannot find -ltalloc                → 缺 linker name（dev 包）\n"
             + "  error while loading shared libraries:\n"
             + "    libtalloc.so.2: cannot open ...  → 缺 SONAME（runtime 包）\n"
             + "  软链存在但目标不存在                 → 悬空软链，scan 会标出来\n"
             + "\n"
             + "── App 端的可见范围 ──\n"
             + "  普通 App 只能读自己沙箱和共享存储里的文件。\n"
             + "  要看 /system/lib64 等目录，用 shelluid lib（走 shell 通道）。\n";
    }

    public String exec(String[] argv, Shell sh) {
        String sub = argv.length > 1 ? argv[1] : "explain";
        if ("explain".equals(sub)) {
            return explain();
        }
        if ("elf".equals(sub)) {
            if (argv.length < 3) {
                throw new Shell.CmdException("需要文件路径: solib elf <文件>");
            }
            return elf(new File(argv[2]));
        }
        if ("scan".equals(sub)) {
            return scan(argv.length > 2 ? argv[2] : "/data/local/tmp");
        }
        throw new Shell.CmdException("未知子命令: " + sub + "（用 explain / elf / scan）");
    }

    private static String explain() {
        StringBuilder sb = new StringBuilder();
        sb.append("── 同一个库，三个名字 ──\n\n");
        sb.append("  real name     libtalloc.so.2.0.1   真实文件（runtime 包）\n");
        sb.append("  SONAME        libtalloc.so.2       软链 → real name\n");
        sb.append("  linker name   libtalloc.so         无版本软链（dev 包）\n\n");
        sb.append("  典型目录长这样:\n");
        sb.append("    libtalloc.so.2.0.1        ← 真实文件\n");
        sb.append("    libtalloc.so.2 -> libtalloc.so.2.0.1\n");
        sb.append("    libtalloc.so   -> libtalloc.so.2\n\n");

        sb.append("── 谁用哪个名字 ──\n\n");
        sb.append("  编译期  ld -ltalloc        找 linker name（libtalloc.so）\n");
        sb.append("          读库内的 DT_SONAME，拷成产物的 DT_NEEDED\n");
        sb.append("  运行期  加载器             只认 DT_NEEDED 里的 libtalloc.so.2\n\n");
        sb.append("  ★ 所以**改文件名/建软链不会改掉 DT_NEEDED**。\n");
        sb.append("    把 .so.2 复制成 .so 让编译通过，运行时照样要找 .so.2。\n");
        sb.append("    加载器也不校验加载到的文件 DT_SONAME 是否匹配 ——\n");
        sb.append("    名字对上了就加载，ABI 不兼容是运行到一半才崩。\n\n");

        sb.append("── Android 上为什么两个名字同时出现 ──\n\n");
        sb.append("  proot / Termux 的真实打包方式:\n");
        sb.append("    libproot.so 的 DT_NEEDED = libtalloc.so.2（写死）\n");
        sb.append("    但 APK jniLibs 要求条目命名成 lib*.so\n");
        sb.append("    → 于是 talloc 以 libtalloc.so 打进包里\n");
        sb.append("    → 运行时在应用私有目录建 libtalloc.so.2 → libtalloc.so\n");
        sb.append("    → 并把 LD_LIBRARY_PATH 指向该目录\n\n");
        sb.append("  看到这两个名字同时出现，基本就是这套绕法的痕迹。\n\n");

        sb.append("── 常见误区 ──\n\n");
        sb.append("  1. 「缺 .so，复制一份就行」\n");
        sb.append("     cannot find -ltalloc 缺的是 dev 软链；\n");
        sb.append("     cannot open libtalloc.so.2 缺的是 runtime 文件。\n");
        sb.append("     两者要装的东西不同，复制常常只解决一半。\n\n");
        sb.append("  2. 「软链在，肯定没问题」\n");
        sb.append("     软链可能悬空（目标被删）。solib scan 会标出来。\n\n");
        sb.append("  3. 「Android 上跑 ldconfig 就行」\n");
        sb.append("     Android 用 linker + nativeLibraryDir / LD_LIBRARY_PATH，\n");
        sb.append("     没有 Linux 发行版那套 ldconfig 缓存。\n\n");

        sb.append("── 怎么自己确认，而不是靠猜 ──\n\n");
        sb.append("  solib elf <文件>        读 DT_SONAME / DT_NEEDED / DT_RUNPATH\n");
        sb.append("  shelluid lib            走 shell 看 /system/lib64 等目录\n");
        sb.append("  readelf -d <文件>       系统自带工具，可交叉核对\n\n");
        sb.append("  本命令只读，不改环境。\n");
        return sb.toString();
    }

    private static String elf(File f) {
        StringBuilder sb = new StringBuilder();
        sb.append("── ELF .dynamic 只读解析 ──\n\n");
        sb.append("  文件: ").append(f.getAbsolutePath()).append('\n');
        if (!f.exists()) {
            sb.append("\n  ✘ 文件不存在。\n\n");
            sb.append("  注意: 普通 App 读不到 /system/lib64 等目录，\n");
            sb.append("        这不是命令坏了，是进程身份限制。\n");
            sb.append("        用 shelluid lib 走 shell 通道看。\n");
            return sb.toString();
        }
        sb.append("  大小: ").append(f.length()).append(" 字节\n\n");
        sb.append(ElfInfo.parse(f)).append("\n\n");
        sb.append("── 怎么读这份输出 ──\n\n");
        sb.append("  SONAME=   库自己的规范名，会被写进依赖者的 DT_NEEDED\n");
        sb.append("  NEEDED=   这个二进制运行时要找的库名\n");
        sb.append("  RUNPATH=  运行时搜索路径（RPATH 同理，已被 RUNPATH 取代优先）\n");
        sb.append("  SOURCE=   从 program header 还是 section header 找到 .dynamic\n");
        sb.append("            Android 的 .so 常 strip 掉 section table，\n");
        sb.append("            所以 PT_DYNAMIC 才是主路径。\n");
        return sb.toString();
    }

    /**
     * 列目录里的 .so*，区分真实文件 / 软链 / 悬空软链。
     *
     * Java 里判断软链不用 java.nio（老 API 更稳）：绝对路径与
     * canonical 路径不同即经过软链。悬空时 exists() 为 false 但
     * canonical 仍可算出 —— 这正是要点，ls 看得到、链接却失败。
     */
    private static String scan(String dir) {
        File d = new File(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("── 原生库目录扫描（只读）──\n\n");
        sb.append("  目录: ").append(d.getAbsolutePath()).append('\n');
        if (!d.isDirectory()) {
            sb.append("\n  ✘ 不是目录 / 读不到。\n\n");
            sb.append("  普通 App 的可见范围有限；要看系统目录用 shelluid lib。\n");
            return sb.toString();
        }
        File[] fs = d.listFiles();
        if (fs == null || fs.length == 0) {
            sb.append("\n  （空目录或无法列举）\n");
            return sb.toString();
        }
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });

        int shown = 0;
        int real = 0, link = 0, dangling = 0;
        StringBuilder body = new StringBuilder();
        for (File f : fs) {
            String n = f.getName();
            if (!n.contains(".so")) {
                continue;
            }
            shown++;
            String kind;
            try {
                boolean isLink = !f.getAbsolutePath().equals(f.getCanonicalPath());
                if (!f.exists()) {
                    kind = "✘ 悬空软链"; dangling++;
                } else if (isLink) {
                    kind = "→ 软链"; link++;
                    File canon = f.getCanonicalFile();
                    body.append("  ").append(kind).append("  ").append(n)
                        .append("  →  ").append(canon.getName()).append('\n');
                    continue;
                } else {
                    kind = "  真实文件"; real++;
                }
            } catch (Throwable t) {
                kind = "✘ 无法解析"; dangling++;
            }
            body.append("  ").append(kind).append("  ").append(n).append('\n');
        }
        sb.append("  .so* 共 ").append(shown).append(" 个")
          .append("（真实 ").append(real)
          .append(" / 软链 ").append(link)
          .append(" / 悬空 ").append(dangling).append("）\n\n");
        if (shown == 0) {
            sb.append("  没有 .so* 文件。\n\n");
        } else {
            sb.append(body);
        }
        sb.append("\n── 判定说明 ──\n\n");
        sb.append("  悬空软链最容易被忽略: 名字在、目标没了，\n");
        sb.append("  链接器报 cannot find -lxxx，看起来像「库没装」。\n");
        sb.append("  实际库可能装了，只是软链指向被删/换版本了。\n");
        return sb.toString();
    }
}
