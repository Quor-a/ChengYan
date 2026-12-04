package com.seltran.shell.kit.engine;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * ELF .dynamic 只读解析 —— 由 tools/gen_elf_info.py 生成，**不要手工编辑**。
 *
 * 只解析 SONAME / NEEDED / RPATH / RUNPATH 这几个名字相关的 tag，
 * 不解析符号表、不重定位、不执行任何代码。全程只读文件。
 *
 * 输出是逐行的机器可解析文本:
 *     ELF64|LE|ET_DYN
 *     SONAME=libtalloc.so.2
 *     NEEDED=libc.so
 *     RUNPATH=/data/local/tmp/lib
 *
 * 解析不出任何 tag 会返回 "✘ ..." —— **绝不返回空串**，否则调用方
 * 会把"什么都没读到"当成"这个库没有依赖"（本项目反复在防的假通过）。
 */
public final class ElfInfo {

    // ── ELF 常量 ──
    private static final int PT_LOAD = 1;
    private static final int PT_DYNAMIC = 2;
    private static final int SHT_DYNAMIC = 6;
    private static final int SHT_STRTAB = 3;

    private static final long DT_NULL = 0;
    private static final long DT_NEEDED = 1;
    private static final long DT_STRTAB = 5;
    private static final long DT_STRSZ = 10;
    private static final long DT_SONAME = 14;
    private static final long DT_RPATH = 15;
    private static final long DT_RUNPATH = 29;

    private static final int MAX_STR = 4096;
    private static final int MAX_DYN = 4096;   // 防止 p_filesz 伪造超大值

    /** 供校验用：本类理解的编码/格式标识，属于协议的一部分。 */
    public static final String FORMAT = "elf-dyn-v1";

    private final byte[] b;
    private final boolean is64;
    private final boolean le;
    private final StringBuilder out = new StringBuilder();
    private int tagCount;

    private ElfInfo(byte[] b, boolean is64, boolean le) {
        this.b = b; this.is64 = is64; this.le = le;
    }

    // ── 带边界检查的读取。越界返回 -1，绝不抛异常。 ──
    private int u8(long off) {
        return (off >= 0 && off < b.length) ? (b[(int) off] & 0xff) : -1;
    }

    private long u16(long off) {
        int a = u8(off), c = u8(off + 1);
        if (a < 0 || c < 0) return -1;
        return le ? (a | (c << 8)) : ((a << 8) | c);
    }

    private long u32(long off) {
        long a = u16(off), c = u16(off + 2);
        if (a < 0 || c < 0) return -1;
        return le ? (a | (c << 16)) : ((a << 16) | c);
    }

    private long u64(long off) {
        long a = u32(off), c = u32(off + 4);
        if (a < 0 || c < 0) return -1;
        return le ? ((a & 0xffffffffL) | (c << 32)) : ((c & 0xffffffffL) | (a << 32));
    }

    private long word(long off) { return is64 ? u64(off) : u32(off); }

    /** 从 strtab 读一个 NUL 结尾字符串。越界/超长都返回 null。 */
    private String str(long strOff, long strSize, long idx) {
        if (strOff < 0 || strSize < 0 || idx < 0 || idx >= strSize) return null;
        long p = strOff + idx;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MAX_STR; i++) {
            int c = u8(p + i);
            if (c < 0) return null;
            if (c == 0) return sb.toString();
            sb.append((char) c);
        }
        return null;   // 没有 NUL，视为坏文件
    }

    /** 读一个 program header 的 (type, offset, vaddr, filesz)。 */
    private long[] phdr(long phoff, int phentsize, int i) {
        long p = phoff + (long) i * phentsize;
        long type = u32(p);
        if (type < 0) return null;
        long offset, vaddr, filesz;
        if (is64) {
            offset = u64(p + 8); vaddr = u64(p + 16); filesz = u64(p + 32);
        } else {
            offset = u32(p + 4); vaddr = u32(p + 8); filesz = u32(p + 16);
        }
        if (offset < 0 || vaddr < 0 || filesz < 0) return null;
        return new long[]{type, offset, vaddr, filesz};
    }

    /** 读一个 section header 的 (type, offset, size, link, addr)。 */
    private long[] shdr(long shoff, int shentsize, int i) {
        long p = shoff + (long) i * shentsize;
        long type = u32(p + 4);
        if (type < 0) return null;
        long addr, offset, size, link;
        if (is64) {
            addr = u64(p + 16); offset = u64(p + 24);
            size = u64(p + 32); link = u32(p + 40);
        } else {
            addr = u32(p + 12); offset = u32(p + 16);
            size = u32(p + 20); link = u32(p + 24);
        }
        if (offset < 0 || size < 0 || link < 0 || addr < 0) return null;
        return new long[]{type, offset, size, link, addr};
    }

    /** 把虚拟地址映射回文件偏移（DT_STRTAB 存的是 vaddr）。 */
    private long vaddrToOff(long phoff, int phentsize, int phnum, long vaddr) {
        for (int i = 0; i < phnum; i++) {
            long[] h = phdr(phoff, phentsize, i);
            if (h == null || h[0] != PT_LOAD) continue;
            if (vaddr >= h[2] && vaddr - h[2] < h[3]) {
                return h[1] + (vaddr - h[2]);
            }
        }
        return -1;
    }

    private long dynTag(long p) { return is64 ? u64(p) : u32(p); }
    private long dynVal(long p) { return is64 ? u64(p + 8) : u32(p + 4); }
    private int dynEnt() { return is64 ? 16 : 8; }

    private void parseDynamic(long dynOff, long dynSize,
                              long strOff, long strSize) {
        if (dynOff < 0 || dynSize < 0 || strOff < 0 || strSize < 0) {
            out.append("✘ dynamic/strtab 定位失败\n");
            return;
        }
        int ent = dynEnt();
        long n = Math.min(dynSize / ent, MAX_DYN);

        // ★ 必须两遍: DT_STRTAB 可能排在 SONAME/NEEDED **之后**，
        //   一边扫一边解字符串会漏掉前面的名字。
        List<long[]> tags = new ArrayList<long[]>();
        for (long i = 0; i < n; i++) {
            long p = dynOff + i * ent;
            long tag = dynTag(p);
            if (tag < 0) break;
            if (tag == DT_NULL) break;
            tags.add(new long[]{tag, dynVal(p)});
        }
        if (tags.isEmpty()) {
            out.append("✘ .dynamic 里没有任何 tag\n");
            return;
        }

        for (long[] t : tags) {
            long tag = t[0], val = t[1];
            String label = null;
            if (tag == DT_SONAME) label = "SONAME";
            else if (tag == DT_NEEDED) label = "NEEDED";
            else if (tag == DT_RPATH) label = "RPATH";
            else if (tag == DT_RUNPATH) label = "RUNPATH";
            if (label == null) continue;      // 其他 tag 不关心
            String s = str(strOff, strSize, val);
            if (s == null) {
                out.append("✘ ").append(label).append(" 字符串越界 (idx=")
                   .append(val).append(")\n");
            } else {
                out.append(label).append('=').append(s).append('\n');
                tagCount++;
            }
        }
        // strtab/strsz 自身也算读到了，但它们是定位信息不是"名字"，
        // 所以不计入 tagCount；若一个名字都没有，下面会明确报错。
        boolean hasStrTab = false;
        for (long[] t : tags) {
            if (t[0] == DT_STRTAB) hasStrTab = true;
        }
        if (!hasStrTab) out.append("⚠ 缺 DT_STRTAB（名字 tag 可能解不出）\n");

        if (tagCount == 0) {
            out.append("✘ 没有解析出任何 SONAME/NEEDED/RPATH/RUNPATH\n");
        }
    }

    private String run() {
        long eType = u16(16);
        long phoff, shoff;
        int phentsize, phnum, shentsize, shnum;
        if (is64) {
            phoff = u64(32); shoff = u64(40);
            phentsize = (int) u16(54); phnum = (int) u16(56);
            shentsize = (int) u16(58); shnum = (int) u16(60);
        } else {
            phoff = u32(28); shoff = u32(32);
            phentsize = (int) u16(42); phnum = (int) u16(44);
            shentsize = (int) u16(46); shnum = (int) u16(48);
        }
        if (eType < 0 || phoff < 0 || shoff < 0
                || phentsize < 0 || phnum < 0 || shentsize < 0 || shnum < 0) {
            return "✘ ELF header 被截断或字段非法";
        }
        String typeName = eType == 3 ? "ET_DYN" : eType == 2 ? "ET_EXEC" : "type" + eType;
        out.append(is64 ? "ELF64" : "ELF32").append('|')
           .append(le ? "LE" : "BE").append('|').append(typeName).append('\n');

        // ① PT_DYNAMIC 优先（Android .so 常 strip 掉 section headers）
        long dynOff = -1, dynSize = -1, strOff = -1, strSize = -1;
        boolean fromPhdr = false;
        if (phoff > 0 && phnum > 0 && phentsize > 0) {
            for (int i = 0; i < phnum; i++) {
                long[] h = phdr(phoff, phentsize, i);
                if (h != null && h[0] == PT_DYNAMIC) {
                    dynOff = h[1]; dynSize = h[3]; fromPhdr = true; break;
                }
            }
        }
        if (fromPhdr) {
            int ent = dynEnt();
            long n = Math.min(dynSize / ent, MAX_DYN);
            for (long i = 0; i < n; i++) {
                long p = dynOff + i * ent, tag = dynTag(p);
                if (tag < 0 || tag == DT_NULL) break;
                if (tag == DT_STRTAB) {
                    strOff = vaddrToOff(phoff, phentsize, phnum, dynVal(p));
                } else if (tag == DT_STRSZ) {
                    strSize = dynVal(p);
                }
            }
            out.append("SOURCE=PT_DYNAMIC\n");
        }

        // ② 回退：SHT_DYNAMIC，strtab 从 sh_link 拿
        if (!fromPhdr && shoff > 0 && shnum > 0 && shentsize > 0) {
            for (int i = 0; i < shnum; i++) {
                long[] s = shdr(shoff, shentsize, i);
                if (s != null && s[0] == SHT_DYNAMIC) {
                    dynOff = s[1]; dynSize = s[2];
                    long link = s[3];
                    long[] st = shdr(shoff, shentsize, (int) link);
                    if (st != null && st[0] == SHT_STRTAB) {
                        strOff = st[1]; strSize = st[2];
                    }
                    break;
                }
            }
            out.append("SOURCE=SHT_DYNAMIC\n");
        }

        if (dynOff < 0) {
            out.append("✘ 找不到 .dynamic（PT_DYNAMIC 和 SHT_DYNAMIC 都没有）\n");
            return out.toString().trim();
        }
        if (strOff < 0 || strSize < 0) {
            // 标准做法是 vaddr→PT_LOAD→文件偏移。有些手工构造的文件把
            // DT_STRTAB 直接写成文件偏移；若这个值本身落在文件内，
            // 兜底按偏移用一次，并在输出里标明（不静默当成成功）。
            for (long i = 0; fromPhdr && i < Math.min(dynSize / dynEnt(), MAX_DYN); i++) {
                long tag = dynTag(dynOff + i * dynEnt());
                if (tag < 0 || tag == DT_NULL) break;
                if (tag == DT_STRTAB) {
                    long raw = dynVal(dynOff + i * dynEnt());
                    if (raw >= 0 && raw < b.length) {
                        strOff = raw;
                        out.append("SOURCE=FALLBACK_RAW_OFFSET\n");
                    }
                    break;
                }
            }
        }
        if (strOff < 0 || strSize < 0) {
            out.append("✘ DT_STRTAB 无法映射到文件偏移\n");
            return out.toString().trim();
        }
        parseDynamic(dynOff, dynSize, strOff, strSize);
        return out.toString().trim();
    }

    /** 解析一个文件。只读，不改任何东西；失败返回明确的 ✘ 文本。 */
    public static String parse(File f) {
        if (f == null || !f.isFile()) return "✘ 不是普通文件: " + (f == null ? "null" : f.getPath());
        if (f.length() > 64L * 1024 * 1024) return "✘ 文件过大，跳过";
        try {
            byte[] b = new byte[(int) f.length()];
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try { raf.readFully(b); } finally { raf.close(); }
            return parse(b);
        } catch (Throwable t) {
            return "✘ 读取失败: " + t.getClass().getSimpleName();
        }
    }

    /**
     * 解析内存中的字节（供测试 fixture 用）。
     *
     * ★ EI_CLASS / EI_DATA 必须**在构造前**探测并传入 —— 我第一版把它们
     *   放在 run() 里赋值给 final 字段，javac 直接报"无法为 final 变量赋值"。
     *   这类错只有真编译才会暴露，语法解析（javalang）看不出来。
     */
    public static String parse(byte[] b) {
        if (b == null) return "✘ 输入为 null";
        if (b.length < 16) return "✘ 文件太短（< 16 字节）";
        if ((b[0] & 0xff) != 0x7f || b[1] != 'E' || b[2] != 'L' || b[3] != 'F') {
            return "✘ 不是 ELF 文件（magic 不匹配）";
        }
        int cls = b[4] & 0xff, data = b[5] & 0xff;
        if (cls != 1 && cls != 2) return "✘ EI_CLASS 非法: " + cls;
        if (data != 1 && data != 2) return "✘ EI_DATA 非法: " + data;
        try {
            return new ElfInfo(b, cls == 2, data == 1).run();
        } catch (Throwable t) {
            return "✘ 解析异常: " + t.getClass().getSimpleName();
        }
    }
}
