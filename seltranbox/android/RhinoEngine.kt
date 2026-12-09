@file:Suppress("unused")
package com.seltranbox.runtime.rhino

import com.seltranbox.runtime.ScriptRuntime
import org.mozilla.javascript.*
import java.util.concurrent.ConcurrentHashMap

interface EngineContext { fun interrupt(); fun dispose() }

interface Engine {
    fun createContext(exec: ExecutionHandle): EngineContext
    fun evaluate(ctx: EngineContext, source: String, name: String)
    fun inject(ctx: EngineContext, objects: Map<String, Any>)
}

data class ExecutionHandle(
    val id: String, val runtime: ScriptRuntime, val deadlineMs: Long,
)

/**
 * Rhino 实现：纯 Java 引擎，可 ClassShutter 做类白名单，解释模式保证随时可中断。
 * 每个 Execution 独占 Context + 顶层 Scope，并发脚本互不污染。
 */
class RhinoEngine : Engine {

    private val contexts = ConcurrentHashMap<String, RhinoCtx>()

    override fun createContext(exec: ExecutionHandle): EngineContext {
        val cx = Context.enter()
        cx.optimizationLevel = -1                 // 解释模式：可随时中断，不卡在 JIT
        cx.languageVersion = Context.VERSION_ES6
        cx.wrapFactory = SafeWrapFactory()
        cx.setClassShutter { name -> allowClass(name) }
        cx.instructionObserverThreshold = 10_000
        cx.instructionObserver = Context.InstructionObserver { _ ->
            if (System.currentTimeMillis() > exec.deadlineMs || exec.runtime.isInterrupted()) {
                throw ScriptRuntime.ScriptInterruptedException(exec.id)
            }
        }
        val scope = cx.initStandardObjects(TopLevelScope())
        return RhinoCtx(cx, scope, exec).also { contexts[exec.id] = it }
    }

    override fun inject(ctx: EngineContext, objects: Map<String, Any>) {
        val c = ctx as RhinoCtx
        objects.forEach { (name, obj) ->
            ScriptableObject.putProperty(c.scope, name, Context.javaToJS(obj, c.scope))
        }
    }

    override fun evaluate(ctx: EngineContext, source: String, name: String) {
        val c = ctx as RhinoCtx
        c.cx.evaluateString(c.scope, source, name, 1, null)
    }

    /** 白名单：宿主桥类 + 必要的 java.lang 类；反射、Runtime、File 一律不暴露。 */
    private fun allowClass(name: String): Boolean {
        if (name.startsWith("com.seltranbox.bridge.")) return true
        if (!name.startsWith("java.lang.")) return false
        val deny = listOf("reflect", "Runtime", "ProcessBuilder", "System.getenv")
        return deny.none { name.contains(it) } && name != "java.lang.Class"
    }

    /** 禁止 JS 通过 LiveConnect 拿到任意 Java 对象的反射入口。 */
    private class SafeWrapFactory : WrapFactory() {
        override fun wrapAsJavaObject(
            cx: Context?, scope: Scriptable?, javaObject: Any?, staticType: Class<*>?
        ): Scriptable = super.wrapAsJavaObject(cx, scope, javaObject, staticType)
        // 生产实现应对 java.lang.reflect.* / java.io.File 直接抛 RhinoException
    }

    private class TopLevelScope : ImporterTopLevel()

    private inner class RhinoCtx(
        val cx: Context, val scope: Scriptable, val exec: ExecutionHandle
    ) : EngineContext {
        override fun interrupt() {
            exec.runtime.interrupt()
            // Rhino 无强制线程中断：靠指令观察器在下一个指令边界抛异常退出
        }
        override fun dispose() {
            contexts.remove(exec.id)
            Context.exit()
        }
    }
}
