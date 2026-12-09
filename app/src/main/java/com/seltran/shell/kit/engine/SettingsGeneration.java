package com.seltran.shell.kit.engine;

/**
 * Settings generation（变更计数）—— 由 tools/gen_generation.py 生成。
 *
 * 来源: GenerationRegistry.java
 * 不要手工编辑。
 *
 * ── 这是个很特别的设计 ──
 *
 * Settings 不只返回值，还能返回一个**跨进程共享的计数器**，
 * 用来判断「我上次读之后这个值变过没有」。
 *
 * 触发: call() 的 extras 里带 _track_generation=true
 *
 * 服务端往返回的 Bundle 里塞三样:
 *
 *     _track_generation  → MemoryIntArray（ashmem 共享内存）
 *     _generation_index  → int，该键在数组里的下标
 *     _generation       → int，当前值
 *
 * MemoryIntArray 是 **ashmem 共享内存**，客户端拿到后可以直接读，
 * 值变了立刻可见，**不需要再发 Binder 调用**。
 *
 * ── 容量上限 ──
 *
 *     最多 38 个共享内存块
 *     满了 → addGenerationData 直接 return（**静默降级**）
 *
 * ── 陷阱 ──
 *
 * 只有「已登记的键」有独立计数。未预定义且未设置的键
 * 共用一个 generation（addGenerationDataForUnsetSettings）。
 * 所以用它判断「某个冷门键变没变」不可靠。
 */
public final class SettingsGeneration {

    /** 最多多少个共享内存块 */
    public static final int MAX_NUM_BACKING_STORE = 38;
    /** 是否用 MemoryIntArray（ashmem 共享内存）传计数 */
    public static final boolean USES_ASHMEM = true;

    /** 触发键（放 extras 里） */
    public static final String TRACK_KEY = "_track_generation";
    /** 返回: 该键在共享数组里的下标 */
    public static final String INDEX_KEY = "_generation_index";
    /** 返回: 当前 generation 值 */
    public static final String GEN_KEY = "_generation";

    private SettingsGeneration() { }
}
