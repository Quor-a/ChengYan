package com.seltran.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * 内置浏览器的**引擎层**。
 * 渲染只用**系统渲染**（Android System WebView / Blink）。保留 [BrowserEngine] 这层抽象，
 * 是为了让界面与 AI 自动化都不直接绑死 WebView 的调用细节；实现只有一份：ChromiumEngine。
 * 站点兼容性不打"换内核"这张牌，而是三个可切换的网络变量，见 [BrowserNet] 与 [BrowserCerts]：
 * UA（移动/桌面/自定义）、客户端证书（mTLS）、TLS 校验策略。
 */
data class LoadResult(val ok: Boolean, val url: String, val title: String, val reason: String = "")

/**
 * 一个可被 UI 承载、可被 AI 驱动的浏览器会话。
 * 实现类持有真实的 WebView，由 Compose 的 AndroidView 挂载；
 * [view] 只创建一次并复用 —— 切标签时把同一个实例重新挂上去，页面状态不会丢。
 */
interface BrowserEngine {

    val url: String
    val title: String
    val canGoBack: Boolean
    val canGoForward: Boolean
    val loading: Boolean

    /** 原生 View（WebView），只创建一次、切标签时复用。 */
    fun view(): android.view.View

    /**
     * 视图代号：渲染进程崩溃后引擎会**换一个新 WebView**，Compose 的 AndroidView
     * 只在 factory 里取一次 view，不重新组合就会一直挂着已经 destroy 的旧实例（白屏）。
     * UI 侧用它做 key，代号一变就重新挂载。
     */
    val viewGeneration: Int

    /** 主线程调用：导航到 url（自动补 https、把搜索词送进默认搜索引擎）。 */
    fun load(url: String)

    fun goBack(): Boolean
    fun goForward(): Boolean
    fun reload()
    fun stopLoading()

    /** 等待本次导航结束（含超时）。必须可重复调用。 */
    suspend fun awaitIdle(timeoutMs: Long = 20_000L): LoadResult

    /**
     * 等页面**静下来**，不要求发生跳转。
     * 点击链接 / 回车提交之后用它：慢站会在这里把新页面等出来，
     * 而"点了但页面没动"也能被如实区分开 —— 否则下一步 read 会读到上一页。
     */
    suspend fun settle(timeoutMs: Long = 6_000L): LoadResult

    /**
     * 在页面里执行一段 JS，返回**原始字符串结果**（JSON 文本或字符串字面量）。
     * 主线程执行；失败返回 null 并把原因写进 [lastError]。
     */
    suspend fun eval(script: String): String?

    /** 读取页面快照（标题/网址/正文/链接/表单控件）。 */
    suspend fun snapshot(maxChars: Int = 4000): PageSnapshot

    /** 应用 UA / 安全策略等改动（证书切换、TLS 策略变更后调用）。 */
    fun applyNetSettings()

    fun destroy()

    var lastError: String
}

/** 页面快照：AI 一次动作批次里最常用的"看页面"形式。 */
data class PageSnapshot(
    val url: String,
    val title: String,
    val ready: String,
    val text: String,
    val links: List<LinkInfo>,
    val inputs: List<InputInfo>,
    val error: String = "",
) {
    data class LinkInfo(val text: String, val href: String)
    data class InputInfo(val tag: String, val type: String, val name: String, val placeholder: String, val value: String)

    fun toJson(): String = buildString {
        append("{\"url\":").append(q(url))
        append(",\"title\":").append(q(title))
        append(",\"ready\":").append(q(ready))
        append(",\"text\":").append(q(text))
        append(",\"links\":[")
        links.forEachIndexed { i, l ->
            if (i > 0) append(',')
            append("{\"text\":").append(q(l.text)).append(",\"href\":").append(q(l.href)).append('}')
        }
        append("],\"inputs\":[")
        inputs.forEachIndexed { i, f ->
            if (i > 0) append(',')
            append("{\"tag\":").append(q(f.tag)).append(",\"type\":").append(q(f.type))
            append(",\"name\":").append(q(f.name)).append(",\"placeholder\":").append(q(f.placeholder))
            append(",\"value\":").append(q(f.value)).append('}')
        }
        append(']')
        if (error.isNotBlank()) append(",\"error\":").append(q(error))
        append('}')
    }

    private fun q(s: String): String = buildString {
        append('"')
        s.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ' || c.code == 0x2028 || c.code == 0x2029) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}

/** 一个标签页：绑定一条引擎会话，标题/网址随导航更新（Compose 可观察）。 */
class BrowserTab(val key: Long = System.nanoTime()) {
    /** 必须是可观察状态：否则界面拿到了引擎也不会重组，表现为一直白屏。 */
    var engine: BrowserEngine? by mutableStateOf(null)
    var title by mutableStateOf("新标签页")
    var url by mutableStateOf("")
    var progress by mutableStateOf(0f)
    var loading by mutableStateOf(false)
    var errorText by mutableStateOf("")

    /** UI 侧回收：真正释放 WebView 与内核资源。 */
    fun release() {
        runCatching { engine?.destroy() }
        engine = null
    }
}

/**
 * 宿主 Activity 的弱引用。
 * 系统能力里有一类**必须有 Activity 才能起**：系统证书选择器（KeyChain）、
 * 文件选择器、下载落盘权限确认。AI 工具跑在应用上下文里拿不到这些，
 * 所以由 MainActivity 在 onCreate/onDestroy 里挂上/摘掉。
 */
object BrowserHost {
    private var ref: WeakReference<android.app.Activity>? = null

    fun attach(a: android.app.Activity) { ref = WeakReference(a) }
    fun detach() { ref = null }
    fun activity(): android.app.Activity? = ref?.get()?.takeIf { !it.isFinishing }
}

/** 一次下载记录（AI 可读，用户也能在面板里看到）。 */
class DownloadItem(
    val id: Long,
    val url: String,
    val fileName: String,
    val mime: String,
    val bytes: Long,
    val at: Long = System.currentTimeMillis(),
) {
    var state by mutableStateOf("下载中")
}

/**
 * 浏览器的**呈现形态**。
 * 三个可见形态共用**同一份** WebView 实例与同一份标签状态 —— 全屏页、小窗、悬浮球只是
 * 同一块画布的三个位置/尺寸，切换时页面不重载、登录态不丢、AI 的自动化也不会被打断。
 * - [FULL]   全屏页（叠在界面栈里，顶栏 + 地址栏 + 底栏）
 * - [MINI]   小窗：可拖动、可缩放，标题条上三颗按钮（全屏 / 收成球 / 关闭）
 * - [BUBBLE] 悬浮球：只剩一个地球图标，AI 跑自动化时它就悬在那里呼吸
 * - [HIDDEN] 不显示（引擎仍在，随时可被 AI 或用户唤起）
 */
enum class Presence { HIDDEN, FULL, MINI, BUBBLE }

/**
 * 浏览器**全局状态**（进程级单例）。
 * 为什么是单例而不是 ViewModel：AI 工具的调用点在 `ToolDispatch`，它拿不到任何
 * Compose 的 ViewModel；而界面又必须能把"用户手动打开的浏览器"和"AI 驱动的浏览器"
 * 变成同一个实例 —— 否则 AI 读的和用户看的不是同一个页面。
 */
object BrowserHub {

    /**
     * 进程级作用域：开发工具/抓包的注入、抓取任务的推进这类"不依附任何 Composable"
     * 的工作走这里。挂在 Main.immediate 上，所有 WebView 调用天然在主线程。
     */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    internal fun scopeLaunch(block: suspend CoroutineScope.() -> Unit) {
        scope.launch { block() }
    }

    val tabs = mutableStateListOf<BrowserTab>()
    var activeIndex by mutableStateOf(-1)
        private set

    /** 界面是否在组合中（false 时 AI 动作需要先请 UI 打开浏览器）。 */
    var screenVisible by mutableStateOf(false)

    /** AI 请求打开浏览器（MainActivity 监听并压栈成全屏页）。 */
    var openRequest by mutableStateOf(false)

    /** AI 请求界面打开某个设置面板："certs" / "net"。界面消费后清空。 */
    var panelRequest by mutableStateOf<String?>(null)

    /** 下载记录（最近的在前）。 */
    val downloads = mutableStateListOf<DownloadItem>()

    // ── 形态与几何 ──────────────────────────────────────────────────
    // 全屏页不自己挂 WebView：它只把"内容区在窗口里的位置"报给 [fullRect]，
    // 由 BrowserOverlay 把唯一那份宿主摆上去。这样全屏/小窗/球之间只是改矩形，
    // 不存在 WebView 换宿主（换宿主会丢页面、且容易 parent 冲突）。

    /** 当前呈现形态。 */
    var presence by mutableStateOf(Presence.HIDDEN)

    /** 全屏页内容区的窗口坐标（px，由 BrowserScreen 上报）。 */
    var fullRect by mutableStateOf(IntRect.Zero)

    /** 小窗矩形（窗口坐标，px，含标题条与底条）；null = 还没算过默认值。 */
    var miniRect by mutableStateOf<IntRect?>(null)

    /** 悬浮球圆心（窗口坐标，px）与半径（px）；圆心 x<0 = 还没摆过。 */
    var bubbleX by mutableStateOf(-1f)
    var bubbleY by mutableStateOf(-1f)
    var bubbleRadius by mutableStateOf(0f)

    /** AI 请求界面把浏览器展开成全屏页（面板/证书选择器必须全屏才点得到）。 */
    var fullRequest by mutableStateOf(false)

    /** 用户正在拖小窗/球：期间宿主跟手，不做位移动画。 */
    var dragging by mutableStateOf(false)

    /** AI 正在执行自动化：球与小窗据此显示活动指示。 */
    var agentBusy by mutableStateOf(false)

    /** AI 当前这一步的动作名（"click"、"read"…），给用户看"它在干什么"。 */
    var agentLabel by mutableStateOf("")

    val activeTab: BrowserTab?
        get() = tabs.getOrNull(activeIndex)

    val activeEngine: BrowserEngine?
        get() = activeTab?.engine

    /**
     * 幂等地把浏览器准备到"能干活"的状态：证书/网络仓库加载、保证有标签、保证有内核。
     * 全屏页与小窗/球的宿主都会调它 —— 谁先进入组合谁负责把引擎建起来，
     * 后进入的一方拿到同一个实例。
     */
    fun ensureReady(ctx: Context) {
        BrowserCerts.init(ctx)
        BrowserNet.init(ctx)
        if (tabs.isEmpty()) newTab()
        else if (activeIndex < 0) select(0)
        val t = activeTab ?: return
        if (t.engine == null) {
            val e = ChromiumEngine(ctx)
            e.onProgress = { p -> t.progress = p / 100f; t.loading = p < 100 }
            t.engine = e
            if (t.url.isBlank()) e.load(StartPage.url()) else e.load(t.url)
        }
    }

    /** 收成悬浮球（保留页面，不卸载内核）。 */
    fun toBubble() {
        if (activeTab == null) { presence = Presence.HIDDEN; return }
        presence = Presence.BUBBLE
    }

    /** 展开成小窗。 */
    fun toMini() {
        if (activeTab == null) { presence = Presence.HIDDEN; return }
        presence = Presence.MINI
    }

    /** 展开成全屏页（由界面压栈配套）。 */
    fun toFull() {
        if (activeTab == null) { presence = Presence.HIDDEN; return }
        presence = Presence.FULL
    }

    /** 彻底关掉浏览器：释放内核、清空标签、隐藏。 */
    fun dismiss() {
        presence = Presence.HIDDEN
        agentBusy = false
        agentLabel = ""
        reset()
    }

    /** 用户/AI 打开一个新标签页并返回它。 */
    fun newTab(url: String = ""): BrowserTab {
        val t = BrowserTab()
        if (url.isNotBlank()) {
            t.url = url
            t.title = url
        }
        tabs.add(t)
        activeIndex = tabs.lastIndex
        return t
    }

    /**
     * 打开一个 URL —— **AI 工具、系统 ACTION_VIEW（默认浏览器）、对话框搜索来源共用的唯一入口**。
     *
     * 之前只有 `newTab()` 这种裸原语：调用方各自拼 `newTab(url) + fullRequest = true`，
     * 而 `openRequest` 有消费方（MainActivity 轮询）却**没有任何置位方**，导致
     * 「在浏览器里打开」这条链路一直缺一块。这里补齐。
     *
     * 幂等：默认复用当前标签导航（浏览器的常规行为），`newTab = true` 才开新标签。
     * 界面未进入组合时只把 URL 记在标签上，等 `ensureReady()` 一进来就 load 这个 URL。
     */
    fun openUrl(url: String, newTab: Boolean = false) {
        val target = url.trim()
        if (target.isBlank()) return
        val t = if (newTab || activeTab == null) newTab(target) else activeTab ?: newTab(target)
        if (!newTab && t !== activeTab) activeIndex = tabs.indexOf(t)
        t.url = target
        if (t.title.isBlank()) t.title = target
        t.engine?.load(target)
        fullRequest = true
        openRequest = true
    }

    /** 用内置浏览器搜一个词（对话框「搜索来源 = 内置浏览器」走这里）。 */
    fun search(query: String, newTab: Boolean = false) {
        val q = query.trim()
        if (q.isBlank()) return
        openUrl(BrowserAutomation.normalizeUrl(q), newTab)
    }

    fun closeTab(tab: BrowserTab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tab.release()
        tabs.removeAt(i)
        if (tabs.isEmpty()) {
            activeIndex = -1
        } else {
            activeIndex = activeIndex.coerceAtMost(tabs.lastIndex)
            if (i <= activeIndex) activeIndex = (activeIndex - 1).coerceAtLeast(0)
        }
    }

    fun select(index: Int) {
        if (index in tabs.indices) activeIndex = index
    }

    fun reset() {
        tabs.forEach { it.release() }
        tabs.clear()
        activeIndex = -1
    }
}
