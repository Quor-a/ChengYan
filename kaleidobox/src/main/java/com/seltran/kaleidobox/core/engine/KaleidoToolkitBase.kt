package com.seltran.kaleidobox.core.engine

import com.seltran.kaleidobox.core.model.KValue

/**
 * Java 工具包的可继承底座。
 * 为什么需要它：Kotlin 1.9 的接口默认实现是编到 `KaleidoToolkit$DefaultImpls` 里的静态方法，
 * 接口本身在字节码层面**没有 default 方法**。于是端侧用 ecj 编译的 Java 插件如果只写
 * `implements KaleidoToolkit`，就必须自己实现 `onAppLifecycle`（否则 ecj 直接报
 * "must implement the inherited abstract method"）——正是插件模板踩过的坑。
 * 本类把 [KaleidoToolkit] 的三个方法都给成空/委托实现，Java 插件只需：
 * ```java
 * public class MyPlugin extends KaleidoToolkitBase {
 *     public KValue invoke(String fn, KValue args, InvokeContext ctx) { ... }
 * }
 * ```
 * `attach` 默认把 host 存到 [host] 字段（受保护，子类直接用），生命周期默认空实现。
 */
abstract class KaleidoToolkitBase : KaleidoToolkit {

    /** 引擎注入的宿主能力桥；子类可直接读，未注入时为 null。 */
    @JvmField
    protected var host: ToolkitHost? = null

    final override fun attach(host: ToolkitHost) {
        this.host = host
        onAttach(host)
    }

    /** 子类想在自己身上存桥时重写（可选）；默认空实现。 */
    open fun onAttach(host: ToolkitHost) {}

    override fun onAppLifecycle(event: AppLifecycle, appContext: KaleidoAppContext) {}
}
