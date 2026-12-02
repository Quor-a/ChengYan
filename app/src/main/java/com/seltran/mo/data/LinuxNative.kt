package com.seltran.mo.data

/**
 * Seltran mo Linux —— JNI 声明（libchlinux.so，Rust 内核 + ARM64 二进制翻译引擎）。
 *
 * 会话式 API：AI 通过单工具 `linux` 自主编排长程任务——run 启动、poll 轮询、
 * wait 等退出；客户端不内置任何固定编排流程。
 *
 * ## 这里刻意**没有** `init { System.loadLibrary(...) }`
 *
 * 类初始化抛异常后 ART 会把本类永久标记 erroneous，之后每次访问都是
 * `NoClassDefFoundError: com.seltran.mo.data.LinuxNative`，同一进程内无法恢复
 * （2026-11-26 真机事故：一次 dlopen 失败就把整个终端永久打死）。
 * 加载改由 [NativeLib] 负责（可重试、三通路兜底、失败原因全文保留），
 * 所有调用点必须先 `NativeLib.ensure(ctx)`。
 */
internal object LinuxNative {

    /**
     * 建立原生日志通道：把 fd 2 接进 logcat **和** native 内存环形缓冲。
     *
     * 必须先调（so 加载成功后立刻调）。App 进程的 stderr 默认指向 `/dev/null`，
     * 不接出来，native 侧所有诊断——Tier1 为什么回落、ELF/mmap 为什么失败、
     * panic 在哪一行——在真机上全部丢失。JNI_OnLoad 里也做了兜底（幂等）。
     */
    external fun init()

    /** 创建会话（busybox 已装载、rootfs = dataDir/rootfs）；返回 machine 句柄，负数=失败。 */
    external fun start(dataDir: String): Long

    /** 在会话里执行一条命令（busybox applet 形式）；返回任务号，-3=忙。 */
    external fun exec(machine: Long, cmd: String): Long

    /** 轮询：返回 JSON {busy, exit?, output}（环形缓冲最新 384KB）。 */
    external fun poll(machine: Long): String?

    /** 释放会话。 */
    external fun stop(machine: Long)

    /**
     * 原生侧自检：`abi=... window=ok|failed tier1=... machines=...`
     *
     * `window` 是 Tier1 恒等映射窗口（0x400000..64MB）在**真实 App 进程**里能否预留
     * 成功——这是「原生执行」能否成立的前提，也是 VMM 里测不出来的一项。
     */
    external fun info(): String?

    /**
     * 最近一次失败的完整原因（多行；空串 = 没有失败）。
     *
     * 以前 native 只回 `-3` 这种码，真实原因（busybox 读不出来 / ELF 解析失败 /
     * mmap 拿不到窗口）被 `map_err(|_| ..)` 吞掉，只能靠猜。现在全在这里。
     */
    external fun lastError(): String?

    /**
     * 最近的**原生**日志（stderr 捕获，`max` 字节上限）。
     *
     * 与 `info()` 一起构成「不连电脑也能看见真话」的闭环：Tier1 回落原因、
     * panic 位置、`[ch-native]` 诊断全在里面。
     */
    external fun logTail(max: Int): String?

    // ---- 真终端：PTY 主端协议（宿主只喂字节 / 取输出）----
    /** 打开 console，返回 id（负数为失败）。 */
    external fun openConsole(machine: Long, row: Int, col: Int): Long

    /** 往主端喂字节；返回线路规程产生的信号号之和（2=SIGINT）。 */
    external fun feed(machine: Long, data: String): Int

    /** 取 guest 输出（含 ECHO）；没有输出时为空串。 */
    external fun takeOutput(machine: Long, max: Int): String?

    external fun resizeConsole(machine: Long, row: Int, col: Int): Int
    external fun closeConsole(machine: Long)
}
