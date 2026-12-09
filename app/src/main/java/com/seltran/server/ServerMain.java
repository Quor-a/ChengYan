package com.seltran.server;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * shell 侧服务端 —— 由 app_process 启动，运行在 **shell UID(2000)**。
 *
 * ── 它凭什么有权限 ──
 *
 *       adb shell CLASSPATH=... app_process /system/bin com.seltran.server.ServerMain
 *
 * 这条命令由**用户自己**执行。app_process 直接把一个 Java 类跑起来，
 * 继承 adb shell 的 uid=2000 —— 不在 zygote 沙箱里，不受 App 那些限制。
 * scrcpy 的 server 就是这么起的，是公开标准的做法，不是漏洞。
 *
 * 注意 shell **不是 root**。改 /system、改 SELinux 策略、读别的 App
 * 私有数据 —— 这些 shell 同样做不到。
 *
 * ── 怎么把 Binder 交给 App ──
 *
 * 这是本实现的关键。shell 进程无法 ServiceManager.addService
 * （SELinux 不允许），也不能自己有 ContentProvider。
 *
 * 所以方向反过来: **shell 主动 call App 的 exported provider**，
 * 在 extras 里 putBinder(自己的 service)。App 端校验
 * Binder.getCallingUid() == 2000 后收下。
 *
 * 好处: 全程 Binder + AMS 标准路径，**不需要 socket**。
 * 这避开了 untrusted_app 连 shell socket 时不同 ROM 的 SELinux 差异。
 *
 * 见 com.seltran.shell.kit.engine.ShellBridgeProvider（App 端）。
 */
public final class ServerMain {

    public static final String AUTHORITY = "com.seltran.shell.kit.enginebridge";
    /**
     * 协议版本。App 和 server 是**两个独立编译的产物**，
     * 版本不一致不会报错，只会静默错乱（参数错位、返回值解析错）。
     *
     * 典型场景: 用户更新了 App 但没重新推 dex（或反过来）。
     * 所以握手时必须先对版本，对不上就明确拒绝并提示怎么修。
     *
     * 改动协议时记得 +1，并同步 App 端的 PROTOCOL_VERSION。
     */
    public static final int PROTOCOL_VERSION = 17;

    public static final int TRANSACT_EXEC = 1;
    public static final int TRANSACT_PING = 2;
    /** 取服务端审计日志 */
    public static final int TRANSACT_LOG = 3;
    /** 服务端自检：逐项实测哪些能力真的可用 */
    public static final int TRANSACT_CAPS = 4;
    /** 协议版本协商 */
    public static final int TRANSACT_VERSION = 5;
    /** 以 shell 身份反射调用（不受 App 进程的隐藏 API 限制） */
    public static final int TRANSACT_REFLECT = 6;
    /** 实测本进程的隐藏 API 限制是否生效 */
    public static final int TRANSACT_HIDDEN = 7;
    /** 批量探测全部可探测目标 */
    public static final int TRANSACT_PROBE = 8;
    /** 调静态单参方法 */
    public static final int TRANSACT_CALL1 = 9;
    /** 批量跑全部静态单参解码器 */
    public static final int TRANSACT_PROBE1 = 10;
    /** 通用调用：任意个数的简单类型参数 */
    public static final int TRANSACT_CALLN = 11;
    /** 读静态字段 */
    public static final int TRANSACT_FIELD = 12;
    /** 批量读全部静态字段 */
    public static final int TRANSACT_FIELDS = 13;
    /** 按名字搜字段（反查：值 → 名字） */
    public static final int TRANSACT_FIELDQ = 14;
    /** 列举隐藏嵌套类，并实测哪些能加载 */
    public static final int TRANSACT_CLASSES = 15;
    /** 批量探测，返回机器可解析的原始结果（供两端对比用） */
    public static final int TRANSACT_PROBE_RAW = 16;
    /** 批量读字段，返回机器可解析的原始结果（供两端对比用） */
    public static final int TRANSACT_FIELDS_RAW = 17;
    /** 原生库只读观测：ELF .dynamic + SONAME / linker name 状态 */
    public static final int TRANSACT_LIBINFO = 18;
    /** 终端控制：PTY 会话 / 长时进程 / 信号 / 超时 / 多会话作业控制 */
    public static final int TRANSACT_TERM = 19;
    /** 无线调试设备侧只读诊断（属性 / 端口 / IP / 两端口区别） */
    public static final int TRANSACT_WIFI = 20;
    /** DT_NEEDED 依赖解析：把 NEEDED 名字和目录里实际文件对起来（只读） */
    public static final int TRANSACT_LIBDEPS = 21;
    /**
     * ★ 结构化读取专用：和 EXEC 同参，但 reply 多一个 **trust** 整数。
     *
     * 为什么另开一个码: App 端 diff/put 需要把「读回的一串字符」当成**值**
     * 参与比较，只能靠猜中文提示（outputUsable 的手写前缀清单）判断可信度。
     * 而服务端 render() 明明就有权威的 CmdResult 三态 + Capped 完整性标志。
     * 让 App 自己猜，就是同一份判定写两遍 —— 过去 8 轮每加一种提示
     * （[超时]、结果不完整、@@TRUNCATED@@）清单都没同步，静默出错。
     */
    public static final int TRANSACT_EXEC2 = 22;
    /**
     * ★ 安全文件读取：App 只发路径，服务端自己解析真实路径再读。
     * 为什么另开码 —— read/ls 原来在 App 端拼 `cat <path>` 发给 sh，
     * 白名单只能做**字符串**规范化；符号链接一绕就破（见 safeResolve）。
     */
    public static final int TRANSACT_SAFEREAD = 23;

    /**
     * 单个 reply 的体积上限（字节）。
     *
     * ── 为什么要有这个 ──
     *
     * Binder 的事务缓冲区是**整个进程共用**的（典型 1MB，老设备可能
     * 只有 512KB 甚至更少），不是每次调用各有一份。批量读 3343 个字段
     * 排版后约 264K 个字符 —— 而 Parcel.writeString() 是 writeString16，
     * 每个 char 占 **2 字节**，实际 Binder 负载约 528KB。和别的事务
     * 叠加就可能抛 TransactionTooLargeException。
     *
     * ★ 单位是**字节**，不是 char。之前 line() 直接拿 sb.length()
     *   （UTF-16 code unit 数）跟这个字节上限比，低估了整整一倍：
     *   含大量中文说明的输出尤其明显 —— 优雅截断没生效，反而直接抛异常。
     *   换算统一走 parcelBytes()，别再各处自己算。
     *
     * 超了就截断，但**必须显式标记**（见 TRUNCATED）。
     */
    public static final int MAX_REPLY_BYTES = 200 * 1024;

    /**
     * ★ 最终裁决时的裁剪标记。见 Capped.finish() —— 之前从没人检查
     *   「最后到底要 writeString 多少字节」，note() 与 TAIL 的裸 append
     *   叠加起来可以让结果超过 MAX_REPLY_BYTES，而 trust 仍标成
     *   FULL/INCOMPLETE，用户以为有上限保护。
     */
    static final String CLAMP_TAIL =
            "\n⚠ 已达 Parcel 字节上限，结果被裁剪（不完整）。\n";

    /**
     * 一个 String 经 Parcel.writeString() 写出后的字节数。
     *
     * Android 的实现是 writeString16：4 字节长度头 + 每个 UTF-16
     * code unit 2 字节（不区分 ASCII，不压缩）。所以这里按 charCount
     * 线性换算，而不是按 String.getBytes() 的 UTF-8 长度。
     *
     * 纯数学函数，单独成方法是为了让校验器能提取真编译真跑。
     */
    static long parcelBytes(long charCount) {
        return 4L + 2L * charCount;
    }

    /**
     * 截断哨兵。
     *
     * ── 为什么不能静默截断 ──
     *
     * `cmp` 是按收到的行数统计的。如果数据被静默截断，它的
     * "只有 shell 能调 70 个" 之类结论就是**错的**，而且看不出来。
     * 宁可显式告知不完整，也不要给出看起来完整但错误的统计。
     */
    static final String TRUNCATED = "@@TRUNCATED@@";

    /**
     * ★ 服务端权威白名单。App 端也有一份同值常量做**第一道闸**
     * （字符串层，挡 .. 穿越与 shell 元字符），但那不是最终判定：
     * 真实文件系统里的符号链接 App 根本看不到，只有服务端能解析。
     * 两处值必须一致 —— 第 48 项校验会逐个比对。
     */
    static final String[] SAFE_ROOTS = {"/data/local/tmp", "/sdcard"};

    /**
     * ★ SAFEREAD 的**输入**上限。和 MAX_REPLY_BYTES 不是一回事：
     *   后者是输出 Parcel 的字节预算（Capped 管），这里是防止一个
     *   巨大的文件或目录把 Binder 线程长时间占住。
     *
     * 必须有的原因：旧 `cat <path>` 走 CmdOutput.execute()，有 15s 超时、
     * 有读线程放弃机制。上一轮新增 SAFEREAD 改成 java.io 直读时，
     * **这两道防线一起丢了** —— 而且丢得更糟：这里跑在 Binder 线程池里，
     * 而 Binder 线程数是有限的，挂满后整个服务端对**所有**命令无响应。
     */
    static final long MAX_SAFE_READ_BYTES = 8L * 1024 * 1024;
    /** 目录列举条数上限（同样为了不让 Binder 线程被无限循环占住）。 */
    static final int MAX_LIST_ENTRIES = 2000;

    /**
     * ★ 输出可信度四档，**定义在顶层**。
     *
     * 原来放在 ShellService 里 —— 但 Audit 是 ServerMain 的顶层静态类，
     * 它也要按 trust 打审计 tag。放里面就变成「判定的数值」和「消费
     * 这个数值的地方」分属两个作用域，Audit 只能再写一份字面量 0/1/2/3，
     * 又一次「同一份判定写两遍」。提到顶层，两边都引用同一组常量。
     */
    static final int TRUST_FULL = 0;
    static final int TRUST_INCOMPLETE = 1;
    static final int TRUST_TIMEOUT = 2;
    static final int TRUST_FAILED = 3;

    /**
     * 带体积上限的输出缓冲 —— **所有批量输出都必须走这里**。
     *
     * ── 为什么抽出来 ──
     *
     * 之前 probeRaw / fieldsRaw / readAllFields 各写了一遍上限判断，
     * 而 probe1 / probe / classes / fieldq 压根没写。实测
     * `probe1 0 64` 会产出约 213 KB，超过 200 KB 上限却毫无拦截。
     * 同一份约束散在多个方法里必然漏 —— 本项目已经因为"各写一遍"
     * 踩过很多次，这次统一收口。
     *
     * ── 两种截断提示，都不能静默 ──
     *
     *  raw=true : 追加 @@TRUNCATED@@|总数|实发数（给 cmp 机器解析）
     *  raw=false: 追加人看的提示（"还有 N 行没显示"）
     *
     * 静默截断会让 cmp 按行数算出的统计是错的，而且看不出来。
     */
    static final class Capped {
        private final StringBuilder sb = new StringBuilder();
        /** ★ 只记数据行，供 data() 取。note() 的说明不进这里。 */
        private final StringBuilder dataSb = new StringBuilder();
        /**
         * ★ 数据行开始之后追加的说明（超时 / FAILED / 统计段落）。
         *   单独存，不混进 sb —— 否则 finish() 的 clamp 裁尾部时会把
         *   「[超时]」这类**诊断**一起裁掉，又退化成第 43 项修过的
         *   「看起来正常的不可信输出」。诊断优先级高于数据行。
         */
        private final StringBuilder trailing = new StringBuilder();
        private boolean dataStarted;
        private final boolean raw;
        private final String tail;   // 非 raw 时的自定义截断提示；null=默认
        private long chars;     // ★ 累计已写入的 char 数，换成字节再比上限
        int total;              // 逻辑上应该输出的**数据行**数
        int sent;               // 实际写入的行数
        boolean cut;            // 字节上限
        boolean lineCapped;     // ★ 行数上限（和 cut 分开，caps 判「未测到」要用）
        String lineTail;        // 行数上限时给的自定义提示；null = finish 用默认

        /**
         * ★ 行数/条目上限的**唯一设置入口**（幂等）。
         *
         * ── 第 49 项发现：lineCapped 是个半死字段 ──
         * 之前三处调用点各自写 `c.lineCapped = true;`，只有
         * CmdOutput.collectLines 顺手 `c.note(LINE_TAIL)` 补了提示。
         * SAFEREAD 的目录上限和 readLines 那两处**只置标志、不写提示**：
         * 于是 trust=1（不完整），返回文本里却看不出任何内容缺失，
         * 用户拿到一份被悄悄砍掉的结果。
         *
         * 现在标志和提示绑在一起：设置必须走这里，finish() 兜底输出，
         * 「设了标志却没提示」在结构上不可能再发生。
         * 循环里每行都可能调到，所以必须幂等 —— 否则提示会被追加 N 次，
         * 还会把 chars 撑大、反过来提前触发 cut。
         */
        void markLineCapped(String tail) {
            if (lineCapped) {
                return;
            }
            lineCapped = true;
            lineTail = tail;
        }

        /**
         * ★ 只取**数据行**，不含 note() 追加的说明。
         *
         * 第 51 项发现：注释一直这么承诺，实现却直接 `sb.toString()`
         * —— 而 note() 就是往 sb 里 append 的。caps() 之所以没出事，
         * 只是因为「execute() 加 note 的那几种情况恰好 trust != FULL，
         * 不会拿去比 expect」这个巧合，不是结构保证。哪天有人在
         * 成功路径加一句 note，判定期望值就会静默错掉。
         */
        String data() { return dataSb.toString(); }

        Capped(boolean raw) { this(raw, null); }

        /** @param tail 自定义提示，{N} 会被替换成「没发出的行数」。 */
        Capped(boolean raw, String tail) {
            this.raw = raw;
            this.tail = tail;
        }

        /**
         * 头尾说明文字。**无条件写入**，保证统计说明不会被数据行挤掉。
         *
         * ★ 原来的注释写「量很小（几行），不构成超限主因」—— 这是个
         *   从没被强制的假设：render() 的超时/失败文案、异常堆栈、
         *   批量统计段落都可以很长，而且 note() 常常是**最后一次**
         *   写入（之后不再有 line() 去检查预算）。
         *
         *   chars 仍然累加（中文也是 2 字节/char），所以后续 line()
         *   能感知它；但「最后一句 note 之后没人再检查」这件事
         *   只能由 finish() 的 clamp 兜底 —— 见第 51 项。
         */
        void note(String s) {
            if (dataStarted) {
                trailing.append(s);
            } else {
                sb.append(s);
            }
            chars += s.length();
        }

        /**
         * 数据行。超预算就不写，但**仍计入 total**，
         * 这样 finish() 能明确报出"还有多少没显示"。
         */
        /** 丢弃一行但仍计入 total —— 用于 drain 时不重复计数。 */
        void drop() { total++; }

        boolean line(String s) {
            total++;
            if (cut) {
                return false;
            }
            // ★ 不能拿 sb.length() 直接跟字节上限比：那是 char 数。
            //   整个结果最终是一次 writeString()，按总 char 数换算。
            if (parcelBytes(chars + s.length()) > MAX_REPLY_BYTES) {
                cut = true;
                return false;
            }
            sb.append(s);
            dataSb.append(s);
            dataStarted = true;
            chars += s.length();
            sent++;
            return true;
        }

        String finish() {
            // ★★ 第 51 项：所有尾部说明先算成 mark，**不再裸 append**。
            //   原来 cut 分支有 4 处 `sb.append(...)`，既不计入 chars
            //   也不检查预算；叠上 note() 的无条件写入，最终
            //   writeString() 可以超过 MAX_REPLY_BYTES。
            String mark;
            if (cut) {
                if (raw) {
                    mark = TRUNCATED + "|" + total + "|" + sent + "\n";
                } else if (tail != null) {
                    mark = tail.replace("{N}",
                            String.valueOf(total - sent));
                } else {
                    mark = "\n⚠ 输出达到体积上限，还有 " + (total - sent)
                         + " 行没显示。\n"
                         + "  统计**不完整**，不能当成全量结论。\n"
                         + "  加过滤条件或调小取值范围再试。\n";
                }
            } else if (lineCapped) {
                mark = lineTail != null ? lineTail
                     : ("\n⚠ 行数/条目已达上限，还有 " + (total - sent)
                        + " 行没显示；结果**不完整**。\n");
            } else {
                mark = "";
            }

            // ★★ 最终裁决：出口自检。
            //   keep 使得 parcelBytes(data + diag + mark) <= MAX，
            //   即 4 + 2*(三者 char 总数) <= MAX_REPLY_BYTES。
            //   裁剪只动**数据区**，mark 永远在末尾 —— App 端解析
            //   @@TRUNCATED@@|total|sent 靠它出现在最后一行，裁掉就
            //   会把「被截断」降级成「看起来完整」，那更糟。
            String data = sb.toString();
            StringBuilder diag = new StringBuilder(trailing);
            int budget = (int) ((MAX_REPLY_BYTES - 4) / 2);
            if (budget < 0) {
                budget = 0;
            }

            // ★ 优先级：mark（不完整标记）> diag（诊断）> data（数据行）。
            //   fit() 把 diag 裁到能放下，返回留给数据区的 char 数；
            //   mark 永不裁 —— 哨兵/不完整提示必须在末尾，App 端靠它
            //   才知道结果被截断。
            int keep = fit(diag, mark, budget);
            if (data.length() > keep && mark.isEmpty()) {
                // 本来「完整」的结果被裁了 —— 补一句，否则用户拿到
                // 一份悄悄变短的数据却以为是全量。
                mark = CLAMP_TAIL;
                keep = fit(diag, mark, budget);
            }
            if (data.length() > keep) {
                data = data.substring(0, keep);
            }
            return data + diag + mark;
        }

        /**
         * ★ 把 diag 裁到「diag + mark 放得下」，返回数据区可用 char 数。
         *   副作用：直接改 diag（StringBuilder 引用），因为调用方要拼它。
         *   调用两次（mark 从空变成 CLAMP_TAIL 时重算）必须结果一致。
         */
        private int fit(StringBuilder diag, String mark, int budget) {
            int room = budget - mark.length();
            if (room < 0) {
                room = 0;
            }
            if (diag.length() > room) {
                diag.delete(room, diag.length());
            }
            int keep = budget - mark.length() - diag.length();
            return keep < 0 ? 0 : keep;
        }
    }
    /**
     * 命令输出收集 —— exec 通道的「Capped」。
     *
     * ── 为什么单独做 ──
     *
     * 前几轮把 8 个批量反射输出全收口到 Capped（按 Parcel 字节截断 +
     * 哨兵），但**最常用、用户随手就能打的 exec 路径完全没上限**：
     * `run()` 用裸 StringBuilder 累加，只有 400/500 的行数限制。
     * `shelluid exec "dumpsys activity"` 这类命令一旦输出大，
     * `reply.writeString()` 直接抛 TransactionTooLargeException，
     * App 端 catch 后显示「✘ 调用失败」—— 看起来像命令执行失败，
     * 其实是**输出太大**。正是本项目一直在防的「静默错误结论」。
     *
     * ── 另一个不报错的 bug：drain ──
     *
     * 原来读到 400 行就 `break`，**不再消费 stdout**。子进程继续往管道
     * 写会写满阻塞 → `waitFor(15s)` 超时 → 输出显示「[超时] 已终止」。
     * 明明是输出太多，却报超时，往完全错误的方向排查。现在到达上限后
     * 继续把流读到 EOF（只计 total、不写入），子进程才能正常退出。
     *
     * ── stdout / stderr 分开计数 ──
     *
     * 原来两者共用一个 n，且 stderr 的循环条件是 `n < 500`：
     * stdout 打满 400 行时 stderr 只剩 100 行配额，且计数互相污染。
     */
    /**
     * 命令输出收集 —— exec 通道的「Capped」。
     *
     * ── 为什么单独做 ──
     *
     * 前几轮把 8 个批量反射输出全收口到 Capped（按 Parcel 字节截断 +
     * 哨兵），但**最常用、用户随手就能打的 exec 路径完全没上限**：
     * `run()` 用裸 StringBuilder 累加，只有 400/500 的行数限制。
     * `shelluid exec "dumpsys activity"` 这类命令一旦输出大，
     * `reply.writeString()` 直接抛 TransactionTooLargeException，
     * App 端 catch 后显示「✘ 调用失败」—— 看起来像命令执行失败，
     * 其实是**输出太大**。正是本项目一直在防的「静默错误结论」。
     *
     * ── 另一个不报错的 bug：drain ──
     *
     * 原来读到 400 行就 `break`，**不再消费 stdout**。子进程继续往管道
     * 写会写满阻塞 → `waitFor(15s)` 超时 → 输出显示「[超时] 已终止」。
     * 明明是输出太多，却报超时，往完全错误的方向排查。现在到达上限后
     * 继续把流读到 EOF（只计 total、不写入），子进程才能正常退出。
     *
     * ── stdout / stderr 分开计数 ──
     *
     * 原来两者共用一个 n，且 stderr 的循环条件是 `n < 500`：
     * stdout 打满 400 行时 stderr 只剩 100 行配额，且计数互相污染。
     *
     * ── 两种「不完整」提示不能混 ──
     *
     * 字节上限由 Capped.finish() 的 TAIL 说，行数上限由 collect 的
     * LINE_TAIL 说。字节满时**不能**把 capOut 置 true，否则用户会
     * 看到「行数到顶」而真实原因是「输出太大」。
     */
    /**
     * 命令输出收集 —— exec 通道的「Capped」。
     *
     * ── 为什么单独做 ──
     *
     * 前几轮把 8 个批量反射输出全收口到 Capped（按 Parcel 字节截断 +
     * 哨兵），但**最常用、用户随手就能打的 exec 路径完全没上限**：
     * `run()` 用裸 StringBuilder 累加，只有 400/500 的行数限制。
     * 输出一大 `writeString()` 直接抛 TransactionTooLargeException，
     * App 端显示「✘ 调用失败」—— 看起来像命令失败，其实是输出太大。
     *
     * ── 上一轮修了一半：超时仍然失效 ──
     *
     * 改成 Capped 之后，run() 是「同步 collect() 读完 → 才 waitFor」：
     *
     *     sh -c "sleep 30"   → stdout 管道 30s 不关，readLine() 一直阻塞
     *                        → 15s 超时**根本到不了**
     *                        → EOF 后 waitFor 立刻返回 true
     *                        → 结果显示「正常完成」，连超时标注都没有
     *
     * 所以这一轮把读放到 daemon 线程，主线程只管 waitFor(timeoutMs)。
     *
     * ── drain / 独立计数 / 两种提示 ──
     *
     * 到达行数上限后继续读到 EOF（只计 total、不写入），否则子进程写满
     * 管道被误判成超时。stdout/stderr 各自 400/200 独立计数。字节上限由
     * Capped.finish() 的 TAIL 说，行数上限由 collectLines 的 LINE_TAIL 说；
     * 字节满时**刻意不置 capOut**，否则「输出太大」又被标成「行数到顶」。
     *
     * 判定逻辑只有 collectLines 一份，collect() 和 execute() 都走它 ——
     * 本项目已经因为同一份判定写两遍漂移过多次。
     */
    static final class CmdOutput {
        static final int MAX_OUT_LINES = 400;
        static final int MAX_ERR_LINES = 200;

        /** 字节截断时的人看提示。含「输出不完整」，App 端据此判不可信。 */
        static final String TAIL =
                "\n⚠ **输出不完整**：达到 Binder 事务体积上限（writeString16，"
              + "200KB 字节），上面只是部分结果，未返回 {N} 行。\n"
              + "  ⚠ 这不是命令执行失败，别把这段提示当成输出值。\n"
              + "  要完整结果请重定向到文件后自己指定行段:\n"
              + "    shelluid exec '<命令> > /data/local/tmp/out.txt'\n"
              + "    shelluid read /data/local/tmp/out.txt\n"
              + "    shelluid exec \"sed -n '401,800p' /data/local/tmp/out.txt\"\n"
              + "  ⚠ read 读的是整个文件、同样受本上限；本项目**没有**自动分页，\n"
              + "    行段要自己给。别把上面两行当成「能一次读全」的承诺。\n";

        /** 行数上限时由 collectLines 直接 note（此时 cut 可能还是 false）。 */
        static final String LINE_TAIL =
                "\n⚠ **输出不完整**：达到行数上限"
              + "（stdout 400 / stderr 200），后面的行没返回。\n"
              + "  已把剩余输出 drain 掉，避免子进程写满管道被误判成超时。\n"
              + "  ⚠ 别把这段提示当成命令的输出值。\n";

        /**
         * ★ 三态，不是一个 boolean。
         *
         * 上一轮只有 `done`：`catch (Throwable)` 里返回 done=false，
         * run() 就把「命令根本没启动」写成「[超时] 超过 15000ms 未结束」，
         * Audit 日志也记成 TIMEOUT。输出里同时出现
         * `✘ 执行失败: java.io.IOException…` 和 `[超时]`，自相矛盾，
         * 还把人往「命令太慢」方向带 —— 真实原因可能是 sh 不可用、
         * fd 耗尽、或 SELinux 拒绝 exec，而且**一毫秒都没等**。
         */
        enum ExecStatus { OK, TIMEOUT, FAILED }

        static final class CmdResult {
            final Capped capped;
            final ExecStatus status;
            final long costMs;
            final Integer exitCode;     // 超时/启动失败时可能为 null
            final boolean outputAbandoned;
            final Throwable error;      // 仅 FAILED 时非 null
            CmdResult(Capped c, ExecStatus st, long ms, Integer ec,
                      boolean ab, Throwable err) {
                capped = c; status = st; costMs = ms;
                exitCode = ec; outputAbandoned = ab; error = err;
            }
        }

        /**
         * 累计「放弃读线程」次数。孤儿后台进程持有 stdout 时读线程无法被
         * 唤醒（BufferedReader 的锁被阻塞的 readLine 持有，从外部 close()
         * 反而会等锁死锁），长驻服务端会慢慢攒下 daemon 线程和 fd。
         * 不假装能回收，但让它**可观测**、并在达到阈值时给出可操作建议。
         */
        private static final java.util.concurrent.atomic.AtomicInteger
                ABANDONED = new java.util.concurrent.atomic.AtomicInteger();
        static int abandonedCount() { return ABANDONED.get(); }

        /**
         * ★ 逐行同步写入 sink，不是「攒完再一次性 addAll」。
         *
         * 后台进程持有 stdout 时，读线程可能永远等不到 EOF 而被我们放弃
         * （join 窗口到点）。若攒完才 add，放弃瞬间**已经读到的行也全丢**
         * —— `sh -c "sleep 3 & echo now"` 明明打印了 now，结果里却没有。
         * 逐行同步写，中途放弃时已读部分仍在。
         */
        static void readAllInto(java.io.BufferedReader r,
                                java.util.List<String> sink) {
            try {
                String l;
                while ((l = r.readLine()) != null) {
                    synchronized (sink) {
                        sink.add(l);
                    }
                }
            } catch (java.io.IOException ignored) {
                // destroy() 会关掉管道；已读到的行仍然有效
            }
        }

        /** 纯读便捷入口，唯一的读循环在 readAllInto。 */
        static java.util.List<String> readAll(java.io.BufferedReader r) {
            java.util.List<String> lines = new java.util.ArrayList<String>();
            readAllInto(r, lines);
            return lines;
        }

        /**
         * ★ 唯一的判定逻辑。collect() 与 execute() 都走这里，不写第二份。
         */
        static Capped collectLines(Capped c,
                                   java.util.List<String> outLines,
                                   java.util.List<String> errLines) {
            int no = 0;
            int ne = 0;
            boolean capOut = false;
            boolean capErr = false;
            for (String line : outLines) {
                if (no >= MAX_OUT_LINES) {
                    capOut = true;
                    if (!c.cut) {
                        c.drop();          // 只计 total，不写入
                    }
                } else if (c.line(line + '\n')) {
                    no++;
                }
                // ★ else = 字节上限。line() 已自己 total++，这里**不能**
                //   把 capOut 置 true，否则会把「输出太大」误标成「行数到顶」。
            }
            for (String line : errLines) {
                if (ne >= MAX_ERR_LINES) {
                    capErr = true;
                    if (!c.cut) {
                        c.drop();
                    }
                } else if (c.line("[stderr] " + line + '\n')) {
                    ne++;
                }
            }
            if (capOut || capErr) {
                c.markLineCapped(LINE_TAIL);
            }
            return c;
        }

        /** 同步便捷入口（校验器 / 不需要超时的场景）。 */
        static Capped collect(Capped c, java.io.BufferedReader out,
                              java.io.BufferedReader err)
                throws java.io.IOException {
            return collectLines(c, readAll(out), readAll(err));
        }

        /**
         * ★ 带真实超时的执行。
         *
         * 两个 daemon 线程各读各的流（各自只写自己的临时 List），主线程
         * 只管 waitFor(timeoutMs)。超时 → destroy()，给读线程 400ms 收尾，
         * 之后**主动放弃**：不等孤儿进程关管道，也不让调用者一直等。
         *
         * 如实限定：destroy() 只杀 sh，不杀它 fork 的后台进程（要真清整组
         * 得用 setsid，那是 spawn 路径做的事）。孤儿仍持有 stdout 时
         * outputAbandoned=true 并明说「可能还有输出没拿到」。
         */
        static CmdResult execute(String[] argv, long timeoutMs) {
            long t0 = java.lang.System.currentTimeMillis();
            Capped c = create();
            java.lang.Process p = null;
            try {
                p = new ProcessBuilder(argv).start();
                final java.io.BufferedReader out = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream()));
                final java.io.BufferedReader err = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getErrorStream()));
                final java.util.List<String> ol =
                        new java.util.ArrayList<String>();
                final java.util.List<String> el =
                        new java.util.ArrayList<String>();
                Thread to = new Thread(new Runnable() {
                    public void run() { readAllInto(out, ol); }
                }, "seltran-stdout");
                Thread te = new Thread(new Runnable() {
                    public void run() { readAllInto(err, el); }
                }, "seltran-stderr");
                to.setDaemon(true);
                te.setDaemon(true);
                to.start();
                te.start();

                boolean done = p.waitFor(timeoutMs,
                        java.util.concurrent.TimeUnit.MILLISECONDS);
                if (!done) {
                    p.destroy();
                }
                // ★ 只等一小段窗口。超时后孤儿进程可能还持有 stdout，
                //   daemon 线程不会阻止我们返回。
                try { to.join(400); } catch (InterruptedException ignored) {}
                try { te.join(400); } catch (InterruptedException ignored) {}
                boolean abandoned = to.isAlive() || te.isAlive();

                // 读线程逐行持锁写；这里同样持锁拷贝，不会
                // ConcurrentModification，且放弃时已读部分不会丢。
                java.util.List<String> olSafe = new java.util.ArrayList<String>();
                java.util.List<String> elSafe = new java.util.ArrayList<String>();
                synchronized (ol) { olSafe.addAll(ol); }
                synchronized (el) { elSafe.addAll(el); }
                collectLines(c, olSafe, elSafe);
                if (abandoned) {
                    int n = ABANDONED.incrementAndGet();
                    c.note("\n⚠ 超时后读线程仍未结束：可能还有输出没拿到，"
                         + "结果不完整。\n"
                         + "  ⚠ 之后读到的行**不会**补进本次结果；本服务端"
                         + "累计放弃 " + n + " 次。\n"
                         + (n >= 10
                            ? "  ⚠ 次数偏多：残留的 daemon 读线程与 fd 可能"
                              + "耗尽资源，建议 restart 服务端。\n"
                            : ""));
                }
                Integer ec = null;
                try {
                    ec = p.exitValue();
                } catch (IllegalThreadStateException ignored) {
                }
                return new CmdResult(c, done ? ExecStatus.OK
                                              : ExecStatus.TIMEOUT,
                        java.lang.System.currentTimeMillis() - t0,
                        ec, abandoned, null);
            } catch (Throwable t) {
                // ★ 不是超时：进程根本没起来。文案由 run() 按状态统一给。
                c.note("✘ 命令未能启动: " + t + "\n");
                return new CmdResult(c, ExecStatus.FAILED,
                        java.lang.System.currentTimeMillis() - t0,
                        null, false, t);
            } finally {
                if (p != null) {
                    p.destroy();
                }
            }
        }

        static Capped create() {
            return new Capped(false, TAIL);
        }
    }



    
    private static final String DESCRIPTOR = "com.seltran.server.ShellService";
    private static final long HANDSHAKE_INTERVAL_MS = 1500;
    /** 单条命令默认超时。没有超时的话一条卡住的命令会把服务端拖死。 */
    private static final long DEFAULT_TIMEOUT_MS = 15000;
    /** caps() 逐项实测的单条超时；比通用命令短，避免 8 项拖太久。 */
    private static final long PROBE_TIMEOUT_MS = 5000;
    private static final int MAX_HANDSHAKE_TRIES = 40;

    private ServerMain() { }

    public static void main(String[] args) {
        Log.i("uid=" + Process.myUid() + " pid=" + Process.myPid());

        // ★ 服务端一走，Terminal 的 PTY / setsid 子进程组不会自己消失。
        //   无线调试 restart 的 `pkill -f ServerMain` 正是这条路径 ——
        //   不清理就留一地孤儿。SIGTERM 会跑这个 hook；SIGKILL 不会，
        //   所以另有显式 cleanup 子命令作为可靠路径。
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            public void run() {
                try {
                    String r = Terminal.cleanup(true);
                    Log.i(r.replace("\n", " | "));
                } catch (Throwable t) {
                    Log.w("退出清理失败: " + t);
                }
            }
        }, "seltran-cleanup"));

        if (Process.myUid() != 2000) {
            Log.w("警告: 当前 uid=" + Process.myUid() + " 不是 2000(shell)。"
                    + "权限可能达不到预期。");
        }

        // app_process 起的进程没有 Looper，Handler 会崩 —— 必须先 prepare。
        Looper.prepareMainLooper();

        ShellService service = new ShellService();

        Context ctx = null;
        try {
            ctx = systemContext();
            Log.i("已拿到 system context");
        } catch (Throwable t) {
            Log.e("拿 context 失败: " + t);
        }

        if (ctx != null) {
            deliver(ctx, service);
        } else {
            Log.e("没有 context，无法投递 Binder。");
        }

        Log.i("服务端就绪，等待调用。Ctrl-C 结束。");
        Looper.loop();
    }

    /**
     * 取系统 Context。
     *
     * 🔴 上游这里是 `ActivityThread.systemMain().getSystemContext()` ——
     *    ActivityThread 是 @hide，SDK 的 android.jar 里根本没有这个符号，
     *    直接写会**编不过**（上游靠一份自己编的完整 framework.jar 才编过）。
     *    这里改成反射：编译期只依赖 SDK android.jar，运行期拿真机上的类，
     *    与项目里 Fwk / SysProps / SysServices 的做法一致。
     *
     *    反射同样调用 `<clinit>` 依赖的 Looper：所以本方法必须在
     *    Looper.prepareMainLooper() **之后**调用（main 里已满足）。
     */
    private static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        Object ctx = at.getMethod("getSystemContext").invoke(thread);
        if (ctx == null) throw new IllegalStateException("getSystemContext 返回 null");
        return (Context) ctx;
    }

    /** 反复尝试把 Binder 投递给 App，直到成功或次数用尽。 */
    private static void deliver(Context ctx, ShellService service) {
        ContentResolver cr = ctx.getContentResolver();
        Uri uri = Uri.parse("content://" + AUTHORITY);

        for (int i = 1; i <= MAX_HANDSHAKE_TRIES; i++) {
            Bundle extras = new Bundle();
            extras.putBinder("binder", service);
            try {
                Bundle reply = cr.call(uri, "handshake", null, extras);
                if (reply != null && reply.getBoolean("ok", false)) {
                    Log.i("握手成功（第 " + i + " 次尝试），App 已拿到 Binder。");
                    return;
                }
                if (reply == null) {
                    Log.d("第 " + i + " 次: App 未安装或未启动，等待中…");
                } else {
                    Log.w("第 " + i + " 次: " + reply.getString("error"));
                    return;      // App 明确拒绝了，不必重试
                }
            } catch (Throwable t) {
                Log.d("第 " + i + " 次失败: " + t);
            }
            SystemClock.sleep(HANDSHAKE_INTERVAL_MS);
        }
        Log.w("握手次数用尽。App 端起来后需重启本服务，或 App 主动重连。");
    }

    /** 真正干活的 Binder。收到的命令以 shell UID 执行。 */
    static final class ShellService extends Binder {

        ShellService() {
            attachInterface(null, DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            if (code == TRANSACT_VERSION) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(PROTOCOL_VERSION);
                reply.writeString(BuildVersion.info());
                return true;
            }
            if (code == TRANSACT_HIDDEN) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(Reflect.hiddenStatus());
                return true;
            }
            if (code == TRANSACT_REFLECT) {
                data.enforceInterface(DESCRIPTOR);
                String cls = data.readString();
                String method = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.invokeStatic(cls, method));
                return true;
            }
            if (code == TRANSACT_PROBE) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(Reflect.probeAll());
                return true;
            }
            if (code == TRANSACT_CALL1) {
                data.enforceInterface(DESCRIPTOR);
                String cls = data.readString();
                String method = data.readString();
                String argType = data.readString();
                String argVal = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.invokeStatic1(cls, method, argType, argVal));
                return true;
            }
            if (code == TRANSACT_PROBE1) {
                data.enforceInterface(DESCRIPTOR);
                int lo = data.readInt();
                int hi = data.readInt();
                reply.writeNoException();
                reply.writeString(Reflect.probeArgRange(lo, hi));
                return true;
            }
            if (code == TRANSACT_CALLN) {
                data.enforceInterface(DESCRIPTOR);
                String cls = data.readString();
                String method = data.readString();
                String types = data.readString();
                String vals = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.invokeStaticN(cls, method, types, vals));
                return true;
            }
            if (code == TRANSACT_FIELD) {
                data.enforceInterface(DESCRIPTOR);
                String cls = data.readString();
                String field = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.readField(cls, field));
                return true;
            }
            if (code == TRANSACT_FIELDS) {
                data.enforceInterface(DESCRIPTOR);
                String clsFilter = data.readString();
                String nameFilter = data.readString();
                reply.writeNoException();
                reply.writeString(
                        Reflect.readAllFields(clsFilter, nameFilter));
                return true;
            }
            if (code == TRANSACT_FIELDQ) {
                data.enforceInterface(DESCRIPTOR);
                String q = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.findFieldValue(q));
                return true;
            }
            if (code == TRANSACT_CLASSES) {
                data.enforceInterface(DESCRIPTOR);
                String filter = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.listClasses(filter));
                return true;
            }
            if (code == TRANSACT_PROBE_RAW) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(Reflect.probeRaw());
                return true;
            }
            if (code == TRANSACT_FIELDS_RAW) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(Reflect.fieldsRaw());
                return true;
            }
            if (code == TRANSACT_WIFI) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(AdbWifi.diagnose(new AdbWifi.Runner() {
                    public String run(String cmd) {
                        // 必须显式写出外层类：匿名类里裸写 run(...) 会先在外层
                        // **同一签名**上找，而 ShellService.run(String) 只有 1 个参数，
                        // 与这里要的 run(String,long) 不匹配 → 编译期直接报
                        // "method run cannot be applied to given types"。
                        return ShellService.this.run(cmd, 5000L);
                    }
                }));
                return true;
            }
            if (code == TRANSACT_TERM) {
                data.enforceInterface(DESCRIPTOR);
                String sub = data.readString();
                String packed = data.readString();   // ArgCodec.join 打包
                reply.writeNoException();
                reply.writeString(Terminal.exec(
                        sub == null ? "" : sub,
                        packed == null ? "" : packed));
                return true;
            }
            if (code == TRANSACT_EXEC2) {
                data.enforceInterface(DESCRIPTOR);
                String cmd = data.readString();
                long timeoutMs = data.readLong();
                if (timeoutMs <= 0) {
                    timeoutMs = DEFAULT_TIMEOUT_MS;
                }
                CmdOutput.CmdResult res = CmdOutput.execute(
                        new String[]{"sh", "-c", cmd}, timeoutMs);
                // ★ trust 必须在 render() 之前取：render 会往 capped 追加
                //   note()/finish() 提示，之后 cut/lineCapped 可能被改写。
                int trust = trustLevel(res);
                reply.writeNoException();
                reply.writeInt(trust);
                reply.writeString(render(res, timeoutMs, cmd));
                return true;
            }
            if (code == TRANSACT_SAFEREAD) {
                data.enforceInterface(DESCRIPTOR);
                String path = data.readString();
                int listMode = data.readInt();
                SafeReply rr = safeRead(path, listMode == 1);
                reply.writeNoException();
                reply.writeInt(rr.trust);
                reply.writeString(rr.text);
                return true;
            }
            if (code == TRANSACT_LIBDEPS) {
                data.enforceInterface(DESCRIPTOR);
                String libPath = data.readString();
                String packedDirs = data.readString();
                reply.writeNoException();
                reply.writeString(LibDeps.resolve(libPath,
                        ArgCodec.split(packedDirs == null ? "" : packedDirs)));
                return true;
            }
            if (code == TRANSACT_LIBINFO) {
                data.enforceInterface(DESCRIPTOR);
                String path = data.readString();
                reply.writeNoException();
                reply.writeString(Reflect.libInfo(path));
                return true;
            }
            if (code == TRANSACT_PING) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeInt(Process.myUid());
                reply.writeString(Process.myUid() == 2000 ? "shell" : "other");
                return true;
            }
            if (code == TRANSACT_LOG) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(Audit.dump());
                return true;
            }
            if (code == TRANSACT_CAPS) {
                data.enforceInterface(DESCRIPTOR);
                reply.writeNoException();
                reply.writeString(caps());
                return true;
            }
            if (code != TRANSACT_EXEC) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(DESCRIPTOR);
            String cmd = data.readString();
            long timeoutMs = data.readLong();
            reply.writeNoException();
            reply.writeString(run(cmd, timeoutMs));
            return true;
        }

        private String run(String cmd) {
            return run(cmd, DEFAULT_TIMEOUT_MS);
        }

        /**
         * ★ 唯一的「这段输出能不能当**值**用」判定。
         *
         * caps() 和 TRANSACT_EXEC2 都走这里 —— 上一轮刚把 caps 从
         * `run().trim()` 改成拿 CmdResult，但如果 EXEC2 再写一份
         * `if (status == ...) + cut/lineCapped/abandoned`，就又变成
         * 两处判定。抽出来，谁都不许自己拼。
         *
         * 等级（数值越大越不可信，App 端只认 0 为可用）：
         *   0 FULL        完整、正常结束
         *   1 INCOMPLETE  截断 / 行数到顶 / 放弃读线程（结果只是一部分）
         *   2 TIMEOUT     超时，sh 被终止，后台进程可能还在输出
         *   3 FAILED      命令根本没启动（不是能力问题，也不是值）
         */
        static int trustLevel(CmdOutput.CmdResult r) {
            if (r.status == CmdOutput.ExecStatus.FAILED) {
                return TRUST_FAILED;
            }
            if (r.status == CmdOutput.ExecStatus.TIMEOUT) {
                return TRUST_TIMEOUT;
            }
            if (r.capped.cut || r.capped.lineCapped || r.outputAbandoned) {
                return TRUST_INCOMPLETE;
            }
            return TRUST_FULL;
        }

        /** 等级名，给 App 端展示用；不用中文子串反推。 */
        static String trustName(int t) {
            switch (t) {
                case TRUST_FULL: return "完整";
                case TRUST_INCOMPLETE: return "输出不完整";
                case TRUST_TIMEOUT: return "超时";
                case TRUST_FAILED: return "命令未能启动";
                default: return "未知等级 " + t;
            }
        }

        /**
         * ★ SAFEREAD 的结果载体。上一轮返回 String[]{trust字符串, text}，
         *   分支里再 `Integer.parseInt(rr[0])` 把**自己刚生成的字符串**
         *   解析回 int —— 多一次无意义转换，且一旦 bad() 传了非数字，
         *   这里抛 NumberFormatException → Binder 调用失败 → App 端
         *   catch 后显示「未连上 shell 服务端」，把真实错误掩盖掉。
         *   trust 从生成到 writeInt 全程是 int，不经过字符串。
         */
        static final class SafeReply {
            final int trust;
            final String text;
            SafeReply(int trust, String text) {
                this.trust = trust;
                this.text = text;
            }
        }

        /** 不可信结果统一从这里出，trust 恒为 3（命令/路径级失败）。 */
        private static SafeReply bad(int trust, String text) {
            return new SafeReply(trust, text);
        }

        /**
         * ★ 服务端字符串层规范化，单独抽成方法。
         *
         * 抽出来的目的不是复用，是**能被校验器提取出来真编译**：
         * App 端有一份手写的 normalize()，两份实现住在两个文件里，
         * 不交叉跑同一批路径就一定会漂移。第 49 项把两份方法体
         * 拼进同一个 Java 程序，喂 24 条路径逐个比对。
         *
         * 已知差异并已对齐：App 端先把 `\` 当成 `/`；而 NIO 在 Linux
         * 上把 `\` 当普通字符。不对齐的话
         * `/data/local/tmp/x\y` 两端字符串层判定不同 —— 虽然服务端
         * 还有 canonical 兜底（结果是「更严格」，不会绕过），但用户
         * 会看到「App 说合法、服务端说不在白名单」的困惑。
         */
        static String normalizeSrv(String path) {
            if (path == null) {
                return null;
            }
            String p = path.replace('\\', '/');
            try {
                return new java.io.File(p).toPath().normalize().toString();
            } catch (Throwable t) {
                return null;
            }
        }

        /**
         * ★ 真实路径解析 —— 白名单的第二道闸，也是**权威**那道。
         *
         * ── 发现：字符串层白名单挡不住符号链接 ──
         * App 端 `isSafe()` 做 normalize + 前缀比对，挡住了 `..` 穿越，
         * README 也据此承诺「不能变成任意文件读取」。但：
         *
         *     ln -s /system/build.prop /data/local/tmp/innocent.txt
         *     shelluid read /data/local/tmp/innocent.txt
         *
         * 字符串完全合法、前缀完全合法，而 `cat` 会**跟着符号链接**读到
         * /system/build.prop（0644 全局可读，shell 读得到）。白名单形同虚设，
         * 而且不报任何错 —— 和第 41 项修的 `startsWith` 是同一类病，
         * 只不过那次是 `..`，这次是 symlink。
         *
         * ── 为什么两边都要 canonical ──
         * `/sdcard` 本身是软链（→ /storage/emulated/0）。若只 canonical
         * 目标、拿字符串常量当基准，`/sdcard/foo` 会变成
         * `/storage/emulated/0/foo`，**不在 `/sdcard` 前缀下 → 合法请求被误拒**。
         * 这正是第 45 项 libdeps 踩过的坑的反面。基准也必须 canonical。
         *
         * ── 为什么纯 Java 读、不拼 sh -c ──
         * canonical 通过后的文件名仍可能含 `;` / 空格 / 单引号，
         * 拼进 `sh -c` 又是一层注入面。直接用 java.io 读，元字符天然是
         * 字面量，也不需要把 shQuote 复制一份到服务端。
         */
        static String resolveSafe(String path) {
            if (path == null || path.isEmpty()) {
                return null;
            }
            // ① 字符串层：服务端自己再做一次，不信 App 的判定
            String norm = normalizeSrv(path);
            if (norm == null) {
                return null;
            }
            boolean inPrefix = false;
            for (String p : SAFE_ROOTS) {
                if (norm.equals(p) || norm.startsWith(p + "/")) {
                    inPrefix = true;
                    break;
                }
            }
            if (!inPrefix) {
                return null;
            }
            // ② 真实文件系统层：符号链接解析，两边都 canonical
            java.io.File target;
            try {
                target = new java.io.File(path).getCanonicalFile();
            } catch (Throwable t) {
                return null;
            }
            String tp = target.getPath();
            for (String p : SAFE_ROOTS) {
                java.io.File base;
                try {
                    base = new java.io.File(p).getCanonicalFile();
                } catch (Throwable t) {
                    continue;
                }
                String bp = base.getPath();
                if (tp.equals(bp) || tp.startsWith(bp + "/")) {
                    return tp;
                }
            }
            return null;
        }

        /**
         * 安全读 / 列目录。返回 {trustString, text} —— 和 EXEC2 一样，
         * 结构化状态走 Parcel 的 int，**不压进返回字符串**。
         */
        static SafeReply safeRead(String path, boolean list) {
            String real = resolveSafe(path);
            if (real == null) {
                return bad(TRUST_FAILED,
                        "✘ 路径不在白名单内，或符号链接指向白名单外。\n"
                      + "  请求: " + path + "\n"
                      + "  说明: 服务端先做字符串规范化，再把路径和每个白名单\n"
                      + "        目录都 canonical 化后比对 —— 软链绕不过去。\n"
                      + "  （/sdcard 本身是软链，基准也 canonical，不会误拒）\n");
            }
            java.io.File f = new java.io.File(real);
            if (!f.exists()) {
                return bad(TRUST_FAILED, "✘ 不存在: " + real + "\n");
            }

            // ★ 第一道：必须是普通文件或目录。
            //   FileInputStream 对 FIFO 的 open() 会阻塞到有写端为止；
            //   对 /dev/zero 这类字符设备则永远读不到 EOF。这两样都会
            //   **永久占住一个 Binder 线程**。File.isFile()/isDirectory()
            //   走 stat，不打开、不阻塞，正好用来挡。
            //
            //   不用 java.nio.file.Files.readAttributes：Android 的
            //   java.nio.file 是 API 26 才补全，老设备会
            //   NoClassDefFoundError —— 而这个服务端要跑在各种 ROM 上。
            if (!f.isFile() && !f.isDirectory()) {
                return bad(TRUST_FAILED,
                        "✘ 不是普通文件或目录（FIFO / 设备 / 套接字），拒绝读取。\n"
                      + "  路径: " + real + "\n"
                      + "  说明: 这类文件 open() 或 read() 可能永不返回，\n"
                      + "        而 SAFEREAD 跑在 Binder 线程池里，线程数有限，\n"
                      + "        挂满后服务端对**所有**命令都会无响应。\n");
            }
            // ★ 第二道：输入体积。输出有 Capped 的 MAX_REPLY_BYTES，
            //   但那是「发多少」；这里是「读多少」。8 MiB 以上的文件
            //   即便最终只发 200KB，逐行读到 EOF 也会长时间占住线程。
            if (f.isFile() && f.length() > MAX_SAFE_READ_BYTES) {
                return bad(TRUST_FAILED,
                        "✘ 文件超过 " + (MAX_SAFE_READ_BYTES / 1024 / 1024)
                      + " MiB，拒绝读取。\n"
                      + "  实际: " + f.length() + " 字节\n"
                      + "  说明: 输出另有 Capped 体积上限，但逐行读到 EOF\n"
                      + "        仍会占住 Binder 线程。请先用 shell 命令取片段。\n");
            }

            Capped c = new Capped(false);
            try {
                if (list) {
                    if (!f.isDirectory()) {
                        c.line(real + "  (不是目录，按文件读)\n");
                        readLines(c, f);
                    } else {
                        java.io.File[] kids = f.listFiles();
                        if (kids == null) {
                            return bad(TRUST_FAILED,
                                    "✘ 列目录失败（权限或 FUSE 限制）\n");
                        }
                        java.util.Arrays.sort(kids,
                                new java.util.Comparator<java.io.File>() {
                            public int compare(java.io.File a, java.io.File b) {
                                return a.getName().compareTo(b.getName());
                            }
                        });
                        int n = 0;
                        for (java.io.File k : kids) {
                            // ★ 超大目录也设上限：Capped 会截断输出，
                            //   但循环本身仍会遍历完几万项。
                            if (n++ >= MAX_LIST_ENTRIES) {
                                c.drop();
                                c.markLineCapped(null);
                                continue;
                            }
                            if (!c.line((k.isDirectory() ? "d " : "- ")
                                    + k.getName() + "\n")) {
                                c.markLineCapped(null);
                            }
                        }
                    }
                } else if (f.isDirectory()) {
                    return bad(TRUST_FAILED,
                            "✘ 这是目录，请改用 shelluid ls\n");
                } else {
                    readLines(c, f);
                }
            } catch (Throwable t) {
                return bad(TRUST_FAILED, "✘ 读取失败: " + t + "\n");
            }
            int trust = (c.cut || c.lineCapped)
                    ? TRUST_INCOMPLETE : TRUST_FULL;
            return new SafeReply(trust, c.finish());
        }

        /**
         * 逐行读，走 Capped 的字节/行数上限；到行数上限后仍 drain 到 EOF。
         *
         * ★ 打开 fd 之后**再**用 channel.size() 校一次：这是 fd 级别的大小，
         *   不受「stat 之后路径被替换」影响。对 FIFO 而言 isFile() 已在
         *   前面挡掉；这里防的是普通文件在检查后被换成一个超大文件。
         */
        private static void readLines(Capped c, java.io.File f)
                throws java.io.IOException {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                if (in.getChannel().size() > MAX_SAFE_READ_BYTES) {
                    throw new java.io.IOException(
                            "打开后大小超过 " + MAX_SAFE_READ_BYTES + " 字节");
                }
                java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(in, "UTF-8"));
                String ln;
                while ((ln = br.readLine()) != null) {
                    if (!c.line(ln + "\n")) {
                        c.markLineCapped(null);
                    }
                }
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
        }

        /**
         * ★ 唯一的「结果渲染 + 审计」入口。
         *
         * run() 和 caps() 都走这里 —— 上一轮刚因为判定写两处漂移过，
         * caps 不再自己 `.trim()` 一个字符串就当实测结论。
         */
        static String render(CmdOutput.CmdResult res, long timeoutMs,
                             String cmd) {
            Capped capped = res.capped;
            CmdOutput.ExecStatus st = res.status;
            if (st == CmdOutput.ExecStatus.FAILED) {
                // ★ 绝不能标成超时：一毫秒都没等，命令根本没起来。
                capped.note("\n  ⚠ **这不是超时**，也不是命令返回非零。\n"
                        + "  原因: " + res.error + "\n"
                        + "  排查: sh 是否可用 / fd 是否耗尽 / "
                        + "SELinux 是否拒绝 exec。\n");
            } else if (st == CmdOutput.ExecStatus.TIMEOUT) {
                // ★ 只杀了 sh，不是「已终止」全部。
                capped.note("\n[超时] 超过 " + timeoutMs
                        + "ms 未结束，已终止 sh。\n"
                        + "  ⚠ 只杀了 sh；它 fork 的后台进程可能仍在运行"
                        + "并持有输出管道。\n");
            } else if (capped.total == 0) {
                capped.note("（无输出"
                        + (res.exitCode == null ? "" : "，退出码 " + res.exitCode)
                        + "）\n");
            }
            // ★ 所有 trust>0 的渲染结果，都**自己**带一句权威标记。
            //   为什么: execute() 里追加的「⚠ 超时后读线程仍未结束…」只在
            //   真实进程路径上有；若某条路径绕过 execute 构造 CmdResult，
            //   结果就会变成一段看起来正常、其实不可信的文本（第 46 项
            //   构造 CmdResult 时当场复现）。把标记放在 render() 这个
            //   唯一出口，谁都绕不过去，outputUsable 的兜底才真的兜得住。
            int trust = trustLevel(res);
            if (trust != TRUST_FULL) {
                capped.note("\n⚠ 服务端判定: 本次输出不可当值用（trust="
                        + trust + "，" + trustName(trust) + "）。\n");
            }
            String result = capped.finish();
            Audit.add(cmd, result, res.costMs, trust);
            return result;
        }

        private String run(String cmd, long timeoutMs) {
            if (cmd == null || cmd.trim().isEmpty()) {
                return "（空命令）";
            }
            if (timeoutMs <= 0) {
                timeoutMs = DEFAULT_TIMEOUT_MS;
            }
            // ★ 超时由 execute() 真正掌控：读在 daemon 线程，主线程 waitFor。
            //   旧实现同步 collect() 读完才 waitFor，readLine 阻塞时超时
            //   根本到不了（sh -c "sleep 30" 会等满 30s 还显示「正常完成」）。
            return render(CmdOutput.execute(
                    new String[]{"sh", "-c", cmd}, timeoutMs), timeoutMs, cmd);
        }

        /**
         * ★ 逐项实测 **并且真的判定**。
         *
         * 上一轮这里叫「逐项实测，不猜」，但 Probe.expect 注释写着
         * 「预留，暂未用于断言」—— 8 项里唯一的 "0" 从没比过，而且
         * `settings put` 成功时**无输出**，那个 "0" 本身就是错的。
         * 更要命的是 `run(...).trim()` 只拿到字符串：命令超时 / 启动失败 /
         * 输出截断时，`[超时] 超过 5000ms 未结束` / `✘ 命令未能启动` 会被
         * 当成「实测结果」原样打印，标题还叫「逐项实测」——
         * 用户看到 8 行输出以为都测过了。
         *
         * 服务端其实**早就有权威的三态**，只是被 run() 吞成了字符串。
         * 现在直接拿 CmdResult.status + Capped 的完整性标志判定，
         * 展示文本仍走 render()，不写第二份文案。
         */
        private String caps() {
            StringBuilder sb = new StringBuilder();
            sb.append("uid=").append(Process.myUid()).append("\n");
            sb.append("── 逐项实测（含判定）──\n");
            Probe[] ps = {
                // ★ 原来 expect="0" 配的是无输出命令，写错了却因为「预留」没人发现
                new Probe("写 Global 表",
                        "settings put global seltran_probe 1 >/dev/null 2>&1; echo $?", "0", false),
                new Probe("读 Secure 表",
                        "settings get secure android_id >/dev/null; echo $?", "0", false),
                new Probe("pm grant 能力",
                        "pm --help >/dev/null 2>&1; echo $?", "0", false),
                new Probe("appops",
                        "appops --help >/dev/null 2>&1; echo $?", "0", false),
                new Probe("cmd 服务列表",
                        "cmd -l 2>/dev/null | wc -l", null, false),
                new Probe("读 /data/local/tmp",
                        "ls /data/local/tmp >/dev/null 2>&1; echo $?", "0", false),
                new Probe("写 /system（应失败）",
                        "touch /system/seltran_probe 2>&1 | head -1", null, true),
                new Probe("su（应不存在）",
                        "command -v su || echo none", "none", false),
            };
            int ok = 0, bad = 0, untested = 0, info = 0;
            for (Probe p : ps) {
                CmdOutput.CmdResult r = CmdOutput.execute(
                        new String[]{"sh", "-c", p.cmd}, PROBE_TIMEOUT_MS);
                // ★ 判定必须在 render() 之前取：render 会往 capped 追加提示，
                //   拿渲染后的文本比 expect 会把「提示」当成命令输出。
                // ★ 可信度唯一来源是 trustLevel（和 EXEC2 共用），
                //   这里不再自己拼 status/cut/abandoned 三个条件。
                String raw = r.capped.data().trim();
                int trust = trustLevel(r);
                String verdict;
                if (trust == TRUST_FAILED) {
                    verdict = "⚠ 未测到：命令未能启动（这不是能力问题）";
                    untested++;
                } else if (trust == TRUST_TIMEOUT) {
                    verdict = "⚠ 未测到：超时";
                    untested++;
                } else if (trust == TRUST_INCOMPLETE) {
                    verdict = "⚠ 未测到：输出不完整";
                    untested++;
                } else if (p.expect != null) {
                    if (p.expect.equals(raw)) {
                        verdict = "✔ 符合预期（" + clipVerdict(raw) + "）";
                        ok++;
                    } else {
                        verdict = "✘ 与预期不符：期望 " + p.expect
                                + "，实得 " + clipVerdict(raw);
                        bad++;
                    }
                } else if (p.expectDenied) {
                    boolean denied = containsDenied(raw);
                    verdict = denied ? "✔ 观测到拒绝"
                            : "✘ 未观测到拒绝迹象：" + clipVerdict(raw);
                    if (denied) ok++; else bad++;
                } else {
                    verdict = "ℹ 仅展示（" + clipVerdict(raw) + "）";
                    info++;
                }
                // 展示文本走唯一入口 render()，不再自己拼
                String display = render(r, PROBE_TIMEOUT_MS, p.cmd);
                sb.append("\n[").append(p.name).append("]\n");
                sb.append("  判定: ").append(verdict).append("\n");
                sb.append("  $ ").append(p.cmd).append("\n");
                sb.append("  ").append(display.trim().replace("\n", "\n  "))
                  .append("\n");
            }
            sb.append("\n── 判定汇总：符合 ").append(ok)
              .append(" / 不符 ").append(bad)
              .append(" / 未测到 ").append(untested)
              .append(" / 仅展示 ").append(info)
              .append("（共 ").append(ps.length).append(" 项）──\n");
            if (untested > 0) {
                sb.append("  ⚠ 有 ").append(untested)
                  .append(" 项**没测到**，上面的能力结论不成立；\n")
                  .append("    别把超时/启动失败当成「shell 做不到」。\n");
            }
            return sb.toString();
        }

        /** 判定行里别塞进一大段输出，只看前 60 字符。 */
        static String clipVerdict(String s) {
            if (s == null || s.isEmpty()) return "（空）";
            String one = s.replace("\n", " | ");
            return one.length() > 60 ? one.substring(0, 60) + "…" : one;
        }

        /** 拒绝迹象：不同 ROM 措辞不同，多收几种；命中即算观测到。 */
        static boolean containsDenied(String s) {
            if (s == null) return false;
            String l = s.toLowerCase(java.util.Locale.ROOT);
            return l.contains("denied") || l.contains("read-only")
                || l.contains("not permitted") || l.contains("permission")
                || l.contains("no such file") || l.contains("operation not permitted");
        }

        static final class Probe {
            final String name;
            final String cmd;
            final String expect;        // ★ 真的用于断言，不是「预留」
            final boolean expectDenied; // 名字写「应失败」的，真的去判

            Probe(String name, String cmd, String expect, boolean expectDenied) {
                this.name = name;
                this.cmd = cmd;
                this.expect = expect;
                this.expectDenied = expectDenied;
            }
        }
    }

    /** app_process 环境下 android.util.Log 不一定可用，回退到 stdout。 */
    static final class Log {
        static void i(String m) { emit("I", m); }
        static void w(String m) { emit("W", m); }
        static void e(String m) { emit("E", m); }
        static void d(String m) { emit("D", m); }

        private static void emit(String lvl, String m) {
            System.out.println("[ServerMain " + lvl + "] " + m);
        }
    }

    /**
     * 审计日志 —— 记录每条经本服务执行的命令。
     *
     * 为什么要有: 这条通道权限不小，使用者应当能回看"到底跑过什么"。
     * 只存最近 50 条，仅内存，不落盘，进程退出即消失。
     */
    static final class Audit {
        private static final int MAX = 50;
        private static final java.util.List<String> LOG =
                java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
        private static int sSeq;

        /**
         * ★ 整个方法体必须在**同一把锁**里。
         *
         * Binder 的 onTransact 跑在线程池里，多条命令会并发进来。原来
         * `++sSeq` 是裸 int 自增（读-改-写三步，非原子），
         * `while (LOG.size() > MAX) LOG.remove(0)` 是 check-then-act ——
         * synchronizedList 只保证**单个方法**原子，不保证这一串。
         * 结果是审计日志序号重复/跳号，还可能在并发 remove 时抛
         * IndexOutOfBoundsException。dump() 已经 synchronized(LOG)，
         * 这里必须对齐，否则读写用的不是同一把锁。
         */
        /**
         * ★ tag 由 **trust** 直接生成，不再拿 ExecStatus 推第二遍。
         *
         * 这是第 46 项「判定权交回服务端」的最后一公里：render() 里
         * `trustLevel(res)` 早就算好了，却一直把 `st` 单独传进来。
         * 而 ExecStatus 只有 OK / TIMEOUT / FAILED 三态 ——
         * **INCOMPLETE（截断 / 行数到顶 / 放弃读线程）在审计里完全不可见**：
         * 一条输出只剩前 100 行的命令，和一条完整成功的命令，
         * `shelluid log` 里都长 `#N [12ms]`，看不出区别。
         */
        static void add(String cmd, String result, long costMs, int trust) {
            synchronized (LOG) {
                String one = cmd.length() > 200
                        ? cmd.substring(0, 200) + "…" : cmd;
                String r = result == null ? "" : result;
                if (r.length() > 160) {
                    r = r.substring(0, 160) + "…";
                }
                String tag = trust == TRUST_FULL ? ""
                           : trust == TRUST_INCOMPLETE ? " INCOMPLETE"
                           : trust == TRUST_TIMEOUT ? " TIMEOUT"
                           : " FAILED";
                LOG.add("#" + (++sSeq) + " [" + costMs + "ms" + tag + "]\n"
                        + "  $ " + one.replace("\n", " ") + "\n"
                        + "  → " + r.replace("\n", " | "));
                while (LOG.size() > MAX) {
                    LOG.remove(0);
                }
            }
        }

        static String dump() {
            StringBuilder sb = new StringBuilder();
            synchronized (LOG) {
                if (LOG.isEmpty()) {
                    return "（暂无记录）";
                }
                    sb.append("── 服务端审计日志（最近 ").append(LOG.size())
                  .append(" 条，仅内存）──\n");
                int ab = CmdOutput.abandonedCount();
                sb.append("累计放弃读线程 ").append(ab).append(" 次");
                if (ab > 0) {
                    sb.append("（每次会残留 daemon 读线程与 fd，"
                            + "孤儿后台进程持有管道时无法回收）");
                }
                if (ab >= 10) {
                    sb.append("  ⚠ 建议 restart 服务端");
                }
                sb.append("\n\n");
                for (String e : LOG) {
                    sb.append(e).append("\n\n");
                }
            }
            return sb.toString();
        }
    }

    /** 服务端自述信息，版本对不上时给用户看。 */
    static final class BuildVersion {
        static String info() {
            StringBuilder sb = new StringBuilder();
            sb.append("protocol=").append(PROTOCOL_VERSION);
            sb.append(" uid=").append(Process.myUid());
            sb.append(" pid=").append(Process.myPid());
            try {
                sb.append(" sdk=").append(android.os.Build.VERSION.SDK_INT);
            } catch (Throwable ignored) {
                // app_process 早期环境可能拿不到
            }
            return sb.toString();
        }
    }

    /**
     * 以 shell 身份反射调用。
     *
     * ── 为什么这条通道能调隐藏 API ──
     *
     * Android 的隐藏 API 限制（自 Android 9 起）是通过给**应用进程**
     * 设置 hidden API policy 实现的，zygote fork 应用进程时按
     * targetSdkVersion 决定检查强度。
     *
     * 而本进程是 `adb shell app_process` 直接起来的 —— 不是 zygote
     * fork 的应用进程，没有走 specialize 那套，所以那层检查不适用。
     *
     * **但我不打算只靠推理下结论。** 下面 hiddenStatus() 会真的去
     * 反射几个必定存在且不在 SDK 里的静态无参方法，用结果说话 ——
     * 这跟 App 端 `hidden test` 的思路一致: 不看状态看事实。
     *
     * ── 权限仍然来自 shell UID ──
     *
     * 绕过的是**编译期/链接期的 API 可见性检查**，不是运行时的权限校验。
     * 反射调到一个需要 signature 权限的方法，照样抛 SecurityException。
     */
    static final class Reflect {

        /** 自检目标: 都是索引里确认存在的静态无参 @hide 方法。 */
        private static final String[][] PROBES = {
            {"android.app.ActivityManager", "isLowRamDeviceStatic"},
            {"android.app.ActivityManager", "staticGetMemoryClass"},
            {"android.app.ActivityManager", "isSystemReady"},
            {"android.os.Process", "getFreeMemory"},
            {"android.os.UserHandle", "getCallingAppId"},
        };

        static String hiddenStatus() {
            StringBuilder sb = new StringBuilder();
            sb.append("── 本进程的隐藏 API 限制：实测 ──\n\n");
            sb.append("  进程 uid=").append(Process.myUid()).append("\n");
            sb.append("  启动方式 app_process（非 zygote fork 的应用进程）\n\n");
            sb.append("  逐个反射已知的 @hide 静态无参方法:\n\n");
            int ok = 0;
            int fail = 0;
            for (String[] p : PROBES) {
                String r = invokeStatic(p[0], p[1]);
                boolean good = r != null && !r.startsWith("✘");
                if (good) {
                    ok++;
                } else {
                    fail++;
                }
                sb.append("    ").append(good ? "✔" : "✘").append(' ')
                  .append(p[0].substring(p[0].lastIndexOf('.') + 1))
                  .append('.').append(p[1]).append("()  →  ")
                  .append(r == null ? "null" : r.replace("\n", " | ")).append("\n");
            }
            sb.append("\n  成功 ").append(ok).append(" / 失败 ").append(fail).append("\n\n");
            if (fail == 0) {
                sb.append("  结论: 隐藏 API 限制**不适用**于本进程，\n");
                sb.append("  可以直接反射调用，不需要 setHiddenApiExemptions。\n");
            } else if (ok == 0) {
                sb.append("  结论: 全部失败 —— 说明限制是生效的，\n");
                sb.append("  或者这些类在本 ROM 上被裁剪了。\n");
            } else {
                sb.append("  结论: 部分可用。失败的那些可能是被厂商裁剪，\n");
                sb.append("  不一定是限制导致 —— 看具体报错区分。\n");
            }
            sb.append("\n  ⚠ 注意: 绕过的是 API **可见性**检查，不是权限校验。\n");
            sb.append("    反射调一个需要 signature 权限的方法，照样抛\n");
            sb.append("    SecurityException —— 那部分没有任何变化。\n");
            return sb.toString();
        }

        /** 批量跑 ArgTargets.ALL 中的无参目标，按类分组输出。 */
        static String probeAll() {
            Capped out = new Capped(false);
            out.note("── 批量探测：静态无参非 void 的隐藏方法 ──\n\n");
            out.note("  共 " + ArgTargets.ALL.length + " 个目标（统一表）\n\n");

            int ok = 0;
            int fail = 0;
            String lastCls = null;
            for (String[] t : ArgTargets.ALL) {
                String cls = t[0];
                String method = t[1];
                // 统一表里含各种参数个数，probe 只跑无参的
                if (t[3] != null && !t[3].isEmpty()) {
                    continue;
                }
                String r = invokeStatic(cls, method);
                boolean good = r != null && !r.startsWith("✘");
                if (good) {
                    ok++;
                } else {
                    fail++;
                }
                if (!cls.equals(lastCls)) {
                    out.line("\n【" + cls + "】\n");
                    lastCls = cls;
                }
                out.line("  " + (good ? "✔" : "✘") + ' ' + method + " → "
                        + (good ? r.replace("\n", " | ") : r) + '\n');
            }
            out.note("\n  成功 " + ok + " / 失败 " + fail + "\n");
            out.note("\n── 说明 ──\n\n");
            out.note("  失败通常有三种原因，看报错区分:\n\n");
            out.note("    ✘ 找不到类      → 该类不在 app_process 的 classpath\n");
            out.note("    ✘ 找不到方法    → ROM 厂商裁剪了这个 API\n");
            out.note("    ✘ 其他异常      → 隐藏 API 限制生效，或需要权限\n");
            return out.finish();
        }

        /**
         * 通用调用：任意个数的简单类型参数。
         *
         * types / vals 都用逗号分隔，个数必须一致。
         * 这是 callN 命令的后端 —— 统一表 ArgTargets 里有 20 个多参方法，
         * 只有单参入口是调不到的。
         */
        static String invokeStaticN(String className, String methodName,
                                    String types, String vals) {
            // ★ 必须用同源 ArgCodec，不能 split(",")。
            //   String 实参里含逗号时，旧写法要么拒绝、要么静默错位。
            String[] ts = ArgCodec.split(types);
            String[] vs = ArgCodec.split(vals);
            if (ts.length != vs.length) {
                return "✘ 参数个数不符: 类型 " + ts.length + " 个，值 "
                        + vs.length + " 个";
            }
            if (ts.length > 6) {
                return "✘ 参数太多（最多 6 个）";
            }
            Object[] argv = new Object[ts.length];
            Class<?>[] pts = new Class<?>[ts.length];
            for (int i = 0; i < ts.length; i++) {
                String t = ts[i].trim();
                try {
                    switch (t) {
                        case "int":
                            pts[i] = int.class;
                            argv[i] = Integer.valueOf(vs[i]);
                            break;
                        case "long":
                            pts[i] = long.class;
                            argv[i] = Long.valueOf(vs[i]);
                            break;
                        case "float":
                            pts[i] = float.class;
                            argv[i] = Float.valueOf(vs[i]);
                            break;
                        case "double":
                            pts[i] = double.class;
                            argv[i] = Double.valueOf(vs[i]);
                            break;
                        case "boolean":
                            pts[i] = boolean.class;
                            argv[i] = Boolean.valueOf(vs[i]);
                            break;
                        case "String":
                        case "CharSequence":
                            pts[i] = String.class;
                            argv[i] = vs[i];
                            break;
                        default:
                            return "✘ 不支持的类型: " + t;
                    }
                } catch (Throwable e) {
                    return "✘ 第 " + (i + 1) + " 个参数转换失败: " + vs[i]
                            + " → " + t;
                }
            }
            try {
                Class<?> c = Class.forName(className);
                java.lang.reflect.Method m = c.getDeclaredMethod(methodName, pts);
                m.setAccessible(true);
                Object v = m.invoke(null, argv);
                return String.valueOf(v);
            } catch (ClassNotFoundException e) {
                return "✘ 找不到类: " + className;
            } catch (NoSuchMethodException e) {
                return "✘ 找不到方法: " + methodName + "(" + types + ")";
            } catch (Throwable t) {
                return "✘ " + t.getClass().getSimpleName() + ": "
                        + String.valueOf(t.getMessage());
            }
        }

        /** 调静态单参方法。argType 决定怎么把 argVal 转实参。 */
        static String invokeStatic1(String className, String methodName,
                                    String argType, String argVal) {
            Object arg;
            try {
                if ("int".equals(argType)) {
                    arg = Integer.valueOf(argVal);
                } else if ("long".equals(argType)) {
                    arg = Long.valueOf(argVal);
                } else if ("float".equals(argType)) {
                    arg = Float.valueOf(argVal);
                } else if ("double".equals(argType)) {
                    arg = Double.valueOf(argVal);
                } else if ("boolean".equals(argType)) {
                    arg = Boolean.valueOf(argVal);
                } else {
                    arg = argVal;                 // String / CharSequence
                }
            } catch (Throwable t) {
                return "✘ 参数转换失败: " + argVal + " → " + argType;
            }
            try {
                Class<?> c = Class.forName(className);
                Class<?> pt = ("int".equals(argType)) ? int.class
                        : ("long".equals(argType)) ? long.class
                        : ("float".equals(argType)) ? float.class
                        : ("double".equals(argType)) ? double.class
                        : ("boolean".equals(argType)) ? boolean.class
                        : String.class;
                java.lang.reflect.Method m = c.getDeclaredMethod(methodName, pt);
                m.setAccessible(true);
                Object v = m.invoke(null, arg);
                return String.valueOf(v);
            } catch (ClassNotFoundException e) {
                return "✘ 找不到类: " + className;
            } catch (NoSuchMethodException e) {
                return "✘ 找不到方法: " + methodName + "(" + argType + ")";
            } catch (Throwable t) {
                return "✘ " + t.getClass().getSimpleName() + ": "
                        + String.valueOf(t.getMessage());
            }
        }

        /**
         * 遍历取值范围，跑全部单参解码器。
         *
         * 这才是单参方法的价值所在 —— 单个调用意义不大，
         * **遍历一遍就得到官方判定表**。
         */
        static String probeArgRange(int lo, int hi) {
            if (hi < lo) {
                int t = lo; lo = hi; hi = t;
            }
            Capped out = new Capped(false);
            int requested = hi;
            // 范围收窄必须**显式告知**，不能悄悄改了用户请求的范围
            if (hi - lo > 64) {
                hi = lo + 64;
                out.note("⚠ 请求范围 " + lo + " … " + requested
                        + "（跨度 " + (requested - lo + 1) + "）超过单次上限 65，\n");
                out.note("  已收窄到 " + lo + " … " + hi
                        + "。需要更大范围请分段跑。\n\n");
            }
            out.note("── 单参解码器遍历 " + lo + " … " + hi + " ──\n");
            out.note("  目标 " + ArgTargets.ALL.length + " 个（统一表）\n\n");

            // 只跑 int/long 参数的（能遍历的）
            int ran = 0;
            int ok = 0;
            for (String[] t : ArgTargets.ALL) {
                String arg = t[3];
                if (arg == null || arg.isEmpty() || arg.contains(",")) {
                    continue;        // 只跑单参
                }
                if (!"int".equals(arg) && !"long".equals(arg)) {
                    continue;        // String 参数没法遍历，跳过
                }
                ran++;
                String shortName = t[0].substring(t[0].lastIndexOf('.') + 1);
                out.line("【" + shortName + '.' + t[1] + "】\n");
                for (int v = lo; v <= hi; v++) {
                    String r = invokeStatic1(t[0], t[1], arg, String.valueOf(v));
                    if (r != null && !r.startsWith("✘")) {
                        ok++;
                    }
                    out.line("    " + v + " → "
                            + (r == null ? "null" : r.replace("\n", " | "))
                            + '\n');
                }
                out.line("\n");
            }
            out.note("\n  跑了 " + ran + " 个方法，成功 " + ok + " 次\n");
            out.note("\n  String 参数的方法无法遍历，用\n");
            out.note("  shelluid call1 <类> <方法> <类型> <值> 单独调。\n");
            return out.finish();
        }

        // ── 字段 ──

        /**
         * 读静态字段。
         *
         * **读字段没有副作用**，所以不像方法那样需要按名字过滤危险词。
         * 这是 FieldTargets 敢收 3343 个的原因。
         */
        /**
         * 原生库只读观测。
         *
         * ── 只读承诺 ──
         * 不建软链、不复制库、不改 LD_LIBRARY_PATH、不装包。
         * 只列目录、读 ELF .dynamic。需要修环境请用包管理器。
         *
         * 为什么走 shell 通道: 普通 App 读不到 /system/lib64 等目录，
         * 而 shell UID 能读 —— 和 ssaid 一样，差异来自进程身份。
         */
        private static final String[] LIB_DIRS = {
            "/system/lib64", "/system/lib",
            "/vendor/lib64", "/vendor/lib",
            "/apex/com.android.runtime/lib64",
            "/data/local/tmp",
            "/data/data/com.termux/files/usr/lib",
        };

        static String libInfo(String path) {
            Capped out = new Capped(false);
            out.note("── 原生库只读观测（shell 进程视角）──\n\n");
            out.note("  不建软链 / 不复制 / 不改 LD_LIBRARY_PATH —— 只读。\n\n");

            if (path != null && !path.isEmpty()) {
                java.io.File f = new java.io.File(path);
                out.note("  文件: " + f.getAbsolutePath() + "\n");
                if (!f.isFile()) {
                    out.note("  ✘ 不是普通文件或读不到。\n");
                    return out.finish();
                }
                out.note("  大小: " + f.length() + " 字节\n\n");
                String parsed = ElfInfo.parse(f);
                for (String ln : parsed.split("\n")) {
                    out.line("  " + ln + "\n");
                }
                out.note("\n── 名词对照 ──\n\n");
                out.note("  DT_SONAME  = 库自己的规范名（如 libtalloc.so.2）\n");
                out.note("  DT_NEEDED  = 依赖者运行时要找的名字\n");
                out.note("  linker name = 编译期 -ltalloc 找的无版本软链\n");
                out.note("  ★ 改文件名不会改 DT_NEEDED。\n");
                return out.finish();
            }

            // 没给路径 → 扫常见库目录，只看 talloc 相关的名字
            out.note("  未指定文件，扫描常见库目录（只读）:\n\n");
            int hits = 0;
            for (String d : LIB_DIRS) {
                java.io.File dir = new java.io.File(d);
                java.io.File[] fs = dir.listFiles();
                if (fs == null) {
                    out.line("  " + d + "  → 读不到 / 不存在\n");
                    continue;
                }
                int soCount = 0;
                StringBuilder found = new StringBuilder();
                for (java.io.File f : fs) {
                    String n = f.getName();
                    if (!n.contains(".so")) {
                        continue;
                    }
                    soCount++;
                    if (!n.contains("talloc")) {
                        continue;
                    }
                    hits++;
                    String kind = classify(f);
                    found.append("      ").append(kind).append("  ").append(n);
                    if (kind.startsWith("→")) {
                        try {
                            found.append("  →  ")
                                 .append(f.getCanonicalFile().getName());
                        } catch (Throwable ignored) {
                            // canonical 拿不到就只显示名字
                        }
                    }
                    found.append('\n');
                }
                out.line("  " + d + "  （.so* " + soCount + " 个）\n");
                // ★ found 里可能有多行，整块塞给 line() 会让 Capped
                //   把它当成"1 行"，截断统计就偏了。逐行交出去。
                if (found.length() > 0) {
                    for (String ln : found.toString().split("\n")) {
                        out.line(ln + "\n");
                    }
                }
            }
            out.note("\n  含 talloc 的条目共 " + hits + " 个。\n\n");
            if (hits == 0) {
                out.note("  这些目录里没有 talloc —— 它可能在应用私有目录，\n");
                out.note("  由 App 在运行时建软链并设 LD_LIBRARY_PATH。\n\n");
            }
            out.note("── 三种名字，别混 ──\n\n");
            out.note("  libtalloc.so.2.0.1   real name，真实文件（runtime 包）\n");
            out.note("  libtalloc.so.2        SONAME，加载器按 DT_NEEDED 找它\n");
            out.note("  libtalloc.so          linker name，dev 包给 -ltalloc 用\n\n");
            out.note("  cannot find -ltalloc            → 缺 dev 软链\n");
            out.note("  cannot open libtalloc.so.2      → 缺 runtime 文件\n");
            out.note("  给个路径可读 ELF: shelluid lib /path/to/libproot.so\n");
            return out.finish();
        }

        /** 区分真实文件 / 软链 / 悬空软链。 */
        private static String classify(java.io.File f) {
            try {
                boolean isLink = !f.getAbsolutePath()
                        .equals(f.getCanonicalPath());
                if (!f.exists()) {
                    return "✘ 悬空软链";
                }
                return isLink ? "→ 软链    " : "  真实文件";
            } catch (Throwable t) {
                return "✘ 无法解析";
            }
        }

        static String readField(String className, String fieldName) {
            try {
                Class<?> c = Class.forName(className);
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object v = f.get(null);
                if (v == null) {
                    return "null";
                }
                if (v instanceof Object[]) {
                    return java.util.Arrays.toString((Object[]) v);
                }
                return String.valueOf(v);
            } catch (ClassNotFoundException e) {
                return "✘ 找不到类: " + className;
            } catch (NoSuchFieldException e) {
                return "✘ 找不到字段: " + fieldName;
            } catch (Throwable t) {
                return "✘ " + t.getClass().getSimpleName() + ": "
                        + String.valueOf(t.getMessage());
            }
        }

        /**
         * 批量读。两个过滤条件都可为空。
         *
         * 排版输出比原始格式更占空间，所以这里也要受体积上限约束 ——
         * 且不静默截断，末尾会明确写出"还有 N 条没显示"。
         */
        static String readAllFields(String clsFilter, String nameFilter) {
            Capped out = new Capped(false);
            out.note("── 静态字段批量读取 ──\n\n");
            out.note("  目标 " + FieldTargets.ALL.length + " 个\n");
            if (clsFilter != null && !clsFilter.isEmpty()) {
                out.note("  类名含: \"" + clsFilter + "\"\n");
            }
            if (nameFilter != null && !nameFilter.isEmpty()) {
                out.note("  字段名含: \"" + nameFilter + "\"\n");
            }
            out.note("\n");

            int matched = 0;
            int ok = 0;
            int fail = 0;
            String lastCls = null;
            for (String[] t : FieldTargets.ALL) {
                if (clsFilter != null && !clsFilter.isEmpty()
                        && !t[0].contains(clsFilter)) {
                    continue;
                }
                if (nameFilter != null && !nameFilter.isEmpty()
                        && !t[1].contains(nameFilter)) {
                    continue;
                }
                matched++;
                String r = readField(t[0], t[1]);
                boolean good = r != null && !r.startsWith("✘");
                if (good) {
                    ok++;
                } else {
                    fail++;
                }
                StringBuilder one = new StringBuilder();
                if (!t[0].equals(lastCls)) {
                    one.append("\n【").append(t[0]).append("】\n");
                    lastCls = t[0];
                }
                one.append("  ").append(good ? "✔" : "✘").append(' ')
                   .append(t[1]).append(" = ")
                   .append(r.replace("\n", " | ")).append('\n');
                out.line(one.toString());
            }

            out.note("\n  匹配 " + matched + " 个（成功 " + ok
                    + " / 失败 " + fail + "）\n");
            if (out.cut) {
                out.note("  加类名或字段名过滤缩小范围，例如:\n");
                out.note("    shelluid fields AppOpsManager OPSTR\n");
            }
            return out.finish();
        }

        /**
         * 反查：给一个值，找哪些字段等于它。
         *
         * 这是"看到 dumpsys 里的 2 或 "android:gps"，想知道叫什么"的
         * 反向用法 —— 和 App 端 explain 的思路一致，但在 shell 侧
         * 覆盖 3343 个字段，比 App 端全。
         */
        static String findFieldValue(String query) {
            if (query == null || query.isEmpty()) {
                return "✘ 缺查询值";
            }
            Capped out = new Capped(false);
            out.note("── 反查 \"" + query + "\" ──\n\n");
            int hit = 0;
            for (String[] t : FieldTargets.ALL) {
                String r = readField(t[0], t[1]);
                if (r == null || r.startsWith("✘")) {
                    continue;
                }
                if (r.equals(query)) {
                    hit++;
                    if (hit <= 40) {
                        out.line("  " + t[0] + '.' + t[1] + " = " + r + '\n');
                    }
                }
            }
            if (hit == 0) {
                out.note("  没有字段的值等于它。\n");
            } else if (hit > 40) {
                out.note("\n  （共 " + hit
                        + " 个，只显示前 40 个 —— 换个更特异的值）\n");
            } else {
                out.note("\n  共 " + hit + " 个。\n");
            }
            return out.finish();
        }

        /**
         * 列举隐藏嵌套类，并逐个 Class.forName 看能不能加载。
         *
         * **只探测是否能加载，不实例化、不调用任何方法** ——
         * 列出"这个类是否存在"这个事实本身没有副作用。
         *
         * 区分"能加载"和"加载不到"很重要: 反射报
         * ClassNotFoundException 时，你得知道到底是类名写错了，
         * 还是这个类在本 ROM 上根本不存在（厂商裁剪 / 不在 classpath）。
         */
        static String listClasses(String filter) {
            Capped out = new Capped(false);
            out.note("── 隐藏嵌套类 ──\n\n");
            out.note("  共 " + ClassTargets.ALL.length + " 个\n");
            if (filter != null && !filter.isEmpty()) {
                out.note("  过滤: 类名含 \"" + filter + "\"\n");
            }
            out.note("\n");

            int ok = 0;
            int fail = 0;
            for (String fq : ClassTargets.ALL) {
                if (filter != null && !filter.isEmpty()
                        && !fq.contains(filter)) {
                    continue;
                }
                String r;
                try {
                    Class<?> c = Class.forName(fq);
                    r = c.getName();
                    ok++;
                } catch (Throwable t) {
                    r = "✘ " + t.getClass().getSimpleName();
                    fail++;
                }
                out.line("  " + (r.startsWith("✘") ? "✘" : "✔") + ' '
                        + fq + '\n');
            }
            out.note("\n  能加载 " + ok + " / 加载不到 " + fail + "\n");
            out.note("\n── 说明 ──\n\n");
            out.note("  ✘ 通常有两种原因:\n");
            out.note("    ClassNotFoundException → 不在 app_process 的 classpath\n");
            out.note("    NoClassDefFoundError   → 依赖的类缺失\n");
            out.note("\n  类名必须用 $ 连宿主（AppOpsManager$OpEntry），\n");
            out.note("  写成 . 或只用简单名都会找不到。\n");
            return out.finish();
        }

        /**
         * 批量探测，返回机器可解析的原始结果。
         *
         * 格式: 每行 `fq|method|1|value`（1=成功）或 `fq|method|0|err`
         *
         * 为什么要有这个: `probe` 返回的是给人看的排版文本，App 端没法
         * 从中提取结构化结果做**两端对比**。对比才是这条通道价值
         * 的真正证明 —— 同一个方法，App 进程调不了、shell 进程能调。
         *
         * 分隔符用 | 而不是 : 或空格，因为 Java 类名不含 |，
         * 而返回值里可能含冒号和空格。
         */
        static String probeRaw() {
            Capped out = new Capped(true);
            for (String[] t : ArgTargets.ALL) {
                if (t[3] != null && !t[3].isEmpty()) {
                    continue;             // 只跑无参的
                }
                String r = invokeStatic(t[0], t[1]);
                boolean good = r != null && !r.startsWith("✘");
                out.line(t[0] + '|' + t[1] + '|' + (good ? '1' : '0')
                        + '|' + (r == null ? "null" : r.replace("\n", " "))
                        + '\n');
            }
            return out.finish();
        }

        /**
         * 批量读字段，返回与 probeRaw 同格式的原始结果。
         *
         * 为什么要单独加: cmp 原本只比 82 个无参方法，样本太小。
         * 字段有 3343 个 —— 样本大 40 倍，结论更可信。
         */
        static String fieldsRaw() {
            Capped out = new Capped(true);
            for (String[] t : FieldTargets.ALL) {
                String r = readField(t[0], t[1]);
                boolean good = r != null && !r.startsWith("✘");
                out.line(t[0] + '|' + t[1] + '|' + (good ? '1' : '0')
                        + '|' + (r == null ? "null" : r.replace("\n", " "))
                        + '\n');
            }
            return out.finish();
        }

        static String invokeStatic(String className, String methodName) {
            if (className == null || methodName == null) {
                return "✘ 缺类名或方法名";
            }
            try {
                Class<?> c = Class.forName(className);
                java.lang.reflect.Method m = c.getDeclaredMethod(methodName);
                m.setAccessible(true);
                Object v = m.invoke(null);
                return String.valueOf(v);
            } catch (ClassNotFoundException e) {
                return "✘ 找不到类: " + className;
            } catch (NoSuchMethodException e) {
                return "✘ 找不到方法: " + methodName + "()";
            } catch (Throwable t) {
                return "✘ " + t.getClass().getSimpleName() + ": "
                        + String.valueOf(t.getMessage());
            }
        }
    }
}
