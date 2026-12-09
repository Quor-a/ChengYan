package com.seltranbox.channel

/** L0 通道接口：上层 API 不变，换通道只换实现。 */
interface ChannelProvider {
    val id: String
    fun available(): Boolean
    fun rootNode(): UiNode?
    fun tap(x: Int, y: Int): Boolean
    fun gesture(points: List<Pair<Int, Int>>, durationMs: Long): Boolean
    fun capture(): ScreenFrame?
    fun launchApp(pkg: String): Boolean
    fun shell(cmd: String, timeoutMs: Long): ShellResult
    fun release(runId: String) {}
}

data class ScreenFrame(val width: Int, val height: Int, val rotation: Int, val handle: String)
data class ShellResult(val code: Int, val stdout: String, val stderr: String)

/** 控件树节点（ui.read 返回，供 PC 调试桥 /hierarchy 与选择器使用）。 */
data class UiNode(
    val id: String = "", val text: String = "", val desc: String = "",
    val cls: String = "", val bounds: List<Int> = emptyList(),
    val clickable: Boolean = false, val children: List<UiNode> = emptyList(),
)

/** 无障碍通道：委托系统服务，服务被回收时 available() 返回 false，宿主提示用户重开。 */
class AccessibilityChannel(
    private val serviceProvider: () -> SeltranBoxAccessibilityService? = {
        SeltranBoxAccessibilityService.INSTANCE
    },
) : ChannelProvider {
    override val id = "accessibility"
    override fun available() = serviceProvider() != null
    override fun rootNode() = serviceProvider()?.currentRoot()
    override fun tap(x: Int, y: Int) = serviceProvider()?.tap(x, y) ?: false
    override fun gesture(points: List<Pair<Int, Int>>, durationMs: Long): Boolean {
        val s = serviceProvider() ?: return false
        val (a, b) = if (points.size >= 2) points.first() to points.last() else return false
        return s.swipe(a.first, a.second, b.first, b.second, durationMs)
    }
    override fun capture(): ScreenFrame? = null   // 截图走 MediaProjection / 无障碍截图通道
    override fun launchApp(pkg: String): Boolean {
        // 用 Intent 启动；真机需处理 Android 11+ 包可见性
        return false
    }
    override fun shell(cmd: String, timeoutMs: Long) =
        ShellResult(-1, "", "无障碍通道不提供 Shell")
}

/** MediaProjection 通道：授权令牌不缓存，每次会话重新向用户申请。 */
class MediaProjectionChannel(
    private val requestPermission: () -> Boolean,
) : ChannelProvider {
    override val id = "mediaProjection"
    override fun available() = requestPermission()
    override fun rootNode(): UiNode? = null
    override fun tap(x: Int, y: Int) = false
    override fun gesture(points: List<Pair<Int, Int>>, durationMs: Long) = false
    override fun capture(): ScreenFrame? = null   // 由 ImageReader/VirtualDisplay 填充
    override fun launchApp(pkg: String) = false
    override fun shell(cmd: String, timeoutMs: Long) = ShellResult(-1, "", "截图通道不提供 Shell")
}

/** Shizuku 通道：需用户激活无线调试/电脑授权，危险能力 shell 必须二次确认。 */
class ShizukuChannel : ChannelProvider {
    override val id = "shizuku"
    override fun available() = false              // 接入 dev.rikka.shizuku:api 后实现
    override fun rootNode(): UiNode? = null
    override fun tap(x: Int, y: Int) = false
    override fun gesture(points: List<Pair<Int, Int>>, durationMs: Long) = false
    override fun capture(): ScreenFrame? = null
    override fun launchApp(pkg: String) = false
    override fun shell(cmd: String, timeoutMs: Long) =
        ShellResult(-1, "", "Shizuku 未连接或命令未通过白名单")
}

/** 通道降级顺序：控制类优先无障碍，截图单独走 MediaProjection，高权限 Shell 走 Shizuku。 */
object ChannelRouter {
    fun pick(channels: List<ChannelProvider>, api: String): ChannelProvider? = when {
        api.startsWith("screen.") -> channels.firstOrNull { it.id == "mediaProjection" && it.available() }
        api == "shell.exec" -> channels.firstOrNull { it.id == "shizuku" && it.available() }
        else -> channels.firstOrNull { it.id == "accessibility" && it.available() }
    }
}
