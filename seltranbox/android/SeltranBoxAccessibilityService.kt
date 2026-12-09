@file:Suppress("unused")
package com.seltranbox.channel

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicReference

/** 不可变控件节点快照：AccessibilityNodeInfo 不能跨线程长期持有，必须转成数据类。 */
data class UiNode(
    val id: String?, val text: String?, val desc: String?, val className: String?,
    val bounds: IntArray, val clickable: Boolean, val scrollable: Boolean,
    val children: List<UiNode> = emptyList(),
) {
    companion object {
        fun from(n: AccessibilityNodeInfo, depth: Int = 0): UiNode {
            val r = android.graphics.Rect()
            n.getBoundsInScreen(r)
            val kids = if (depth < 12) (0 until n.childCount).mapNotNull { i ->
                n.getChild(i)?.let { from(it, depth + 1) }
            } else emptyList()
            return UiNode(
                n.viewIdResourceName, n.text?.toString(), n.contentDescription?.toString(),
                n.className?.toString(), intArrayOf(r.left, r.top, r.right, r.bottom),
                n.isClickable, n.isScrollable, kids,
            )
        }
    }
    fun flatten(): List<UiNode> = listOf(this) + children.flatMap { it.flatten() }
}

/** L0 通道层：无障碍。只做快照/去抖/手势，不执行脚本逻辑。 */
class SeltranBoxAccessibilityService : AccessibilityService() {

    private val snapshot = AtomicReference<UiNode?>(null)
    private val debounce = Handler(Looper.getMainLooper())
    private val refresh = Runnable { rootInActiveWindow?.let { snapshot.set(UiNode.from(it)) } }

    override fun onServiceConnected() {
        super.onServiceConnected()
        INSTANCE = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Binder 回调线程：80ms 去抖合并，避免动画期间拿到半截控件树
        debounce.removeCallbacks(refresh)
        debounce.postDelayed(refresh, 80)
    }

    override fun onInterrupt() { snapshot.set(null) }
    override fun onDestroy() { INSTANCE = null; super.onDestroy() }

    fun currentRoot(): UiNode? = snapshot.get() ?: rootInActiveWindow?.let { UiNode.from(it) }

    fun findNode(predicate: (UiNode) -> Boolean): UiNode? =
        currentRoot()?.flatten()?.firstOrNull(predicate)

    /** 操作兜底链：ACTION_CLICK → 可点击父链 → 坐标手势。 */
    fun clickNode(node: UiNode): Boolean {
        val raw = rootInActiveWindow ?: return tap(center(node))
        val target = findRaw(raw, node.id, node.text) ?: return tap(center(node))
        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var p = target.parent
        while (p != null) {
            if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            p = p.parent
        }
        return tap(center(node))
    }

    fun tap(x: Int, y: Int): Boolean {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(p, 0, 60)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(p, 0, durationMs)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun center(n: UiNode) = intArrayOf((n.bounds[0] + n.bounds[2]) / 2, (n.bounds[1] + n.bounds[3]) / 2)
        .let { it[0] to it[1] }
    private fun tap(c: Pair<Int, Int>) = tap(c.first, c.second)

    private fun findRaw(root: AccessibilityNodeInfo, id: String?, text: String?): AccessibilityNodeInfo? {
        if (id != null && root.viewIdResourceName == id) return root
        if (text != null && root.text?.toString() == text) return root
        for (i in 0 until root.childCount) {
            val hit = root.getChild(i)?.let { findRaw(it, id, text) }
            if (hit != null) return hit
        }
        return null
    }

    companion object {
        @Volatile var INSTANCE: SeltranBoxAccessibilityService? = null
        fun isEnabled(): Boolean = INSTANCE != null
    }
}
