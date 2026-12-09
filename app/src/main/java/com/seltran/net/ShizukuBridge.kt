package com.seltran.net

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Shizuku 真实集成桥。
 * ── 为什么整段改写 ──
 * 这里原来是自造的一套：执行走 `moe.shizuku.server.IShizukuService.Stub.newProcess`，
 * 可用性只看一次性 `Shizuku.pingBinder()`。两个后果都在真机上出现过：
 *
 *  1. `IShizukuService.newProcess` 是 **Shizuku 服务端的私有 AIDL**，方法表随管理器版本变，
 *     对不上就抛 TransactionException，表现出来就是「授权了但什么都执行不了」；
 *  2. 只 ping 一次，Shizuku 服务晚于本 App 启动时永远显示未运行 —— 用户得反复杀进程重启。
 * 早期版本跑通的做法是：**反射 SDK 自带的 `Shizuku.newProcess`**（不碰服务端私有 AIDL），
 * 并且用 `addBinderReceivedListener` / `addBinderDeadListener` 跟着 binder 生死走。
 * 这里逐条对齐，唯一保留的自造部分是管道读取（并发读 + 真超时 + destroy，
 * 见 [exec] 注释：顺序 readText 会死锁，把 Shizuku 的进程句柄一起拖死）。
 *
 * 前置条件（缺一不可，都在 AndroidManifest.xml 里）：
 *  · `moe.shizuku.manager.permission.API` + `API_V23` 两条 uses-permission
 *    —— 缺了管理器不会把本应用列进可授权列表，现象是「Shizuku 里看不到 Seltran」；
 *  · `rikka.shizuku.ShizukuProvider`（authorities `${applicationId}.shizuku`）。
 */
object ShizukuBridge {

    private const val TAG = "CY-Shizuku"
    private const val REQUEST_CODE = 9201

    /**
     * Shizuku 管理器的包名。顺序 = 探测顺序：先 v12+ 主流包，再 v11 及更早的旧包。
     *
     * 🔴 这些字符串**必须**与 AndroidManifest.xml 里的 `<queries>` 一一对应。
     *    targetSdk≥30 时包里没声明 query 的包名，`getPackageInfo` / `getLaunchIntentForPackage`
     *    一律当「不存在」——用户装了 Shizuku，本应用也永远判成未安装。
     */
    private val MANAGER_PACKAGES = arrayOf(
        "moe.shizuku.privileged.api", // v12+ / 主流 fork（含国内商店版）
        "moe.shizuku.manager",          // v11 及更早的旧包名
    )

    /** 授权请求的 action（**协议常量**，v12+ 依然以 moe.shizuku.manager. 为前缀）。 */
    private const val ACTION_REQUEST_PERMISSION = "moe.shizuku.manager.intent.action.REQUEST_PERMISSION"

    /**
     * 授权请求的终态。
     *
     * 四种状态对应四种**完全不同的用户动作**，混成一句「未授权」只会让人乱翻设置：
     *  · [GRANTED]        —— 完事
     *  · [DENIED]         —— 用户在 Shizuku 授权框里点了拒绝，再点一次还能弹
     *  · [NEED_START]     —— 装了，但 Shizuku 服务没跑（没开无线调试/root）；已顺手把 Shizuku 拉到前台
     *  · [NOT_INSTALLED]  —— 真没装（首页可见性已修，这里现在可信）
     */
    enum class GrantState { GRANTED, DENIED, NEED_START, NOT_INSTALLED }

    // ══════════════════ binder 生死监听（只注册一次）══════════════════

    @Volatile private var binderAlive = false
    private val listenersRegistered = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 注册 binder 监听并立刻探一次。重复调用无副作用。 */
    fun ensureInit() {
        if (listenersRegistered.compareAndSet(false, true)) {
            runCatching {
                Shizuku.addBinderReceivedListener(object : Shizuku.OnBinderReceivedListener {
                    override fun onBinderReceived() { binderAlive = true }
                })
                Shizuku.addBinderDeadListener(object : Shizuku.OnBinderDeadListener {
                    override fun onBinderDead() { binderAlive = false }
                })
            }
        }
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) binderAlive = true
    }

    /** Shizuku 服务是否在运行（连得上 binder）。 */
    fun available(): Boolean = runCatching {
        ensureInit()
        if (binderAlive) return@runCatching true
        val alive = Shizuku.pingBinder()
        if (alive) binderAlive = true
        alive
    }.getOrDefault(false)

    /**
     * 是否已授权。
     * 三个判据缺一不可：binder 在、`checkSelfPermission` 为 GRANTED
     * 且服务端 uid 确实是 0 或 2000。第三条必须查 —— 某些设备上 Shizuku 起来了但
     * 降级成 adb uid，权限位看着是 granted，实际命令跑出来权限全被拒。
     */
    fun granted(): Boolean = runCatching {
        if (!available()) return@runCatching false
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return@runCatching false
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        uid == 0 || uid == 2000
    }.getOrDefault(false)

    // ══════════════════ 授权 ══════════════════

    /** 单例 listener：旧实现每点一次就 add 一个，点三次会收到三个回调且持有闭包。 */
    @Volatile private var pending: Shizuku.OnRequestPermissionResultListener? = null

    /**
     * 发起授权弹窗；结果经 onResult 回调（监听器线程回调，UI 侧自行处理线程）。
     *
     * 🔴 必须带兜底超时：Shizuku 的授权框被用户划掉 / 被系统拦掉时
     *    `onRequestPermissionResult` **永远不会回来**，旧实现会让按钮一直停在「授权中…」。
     *    超时后回查一次真实授权状态，按查到的结果收尾。
     */
    fun request(onResult: (Boolean) -> Unit) {
        val ctx = ShizukuBridgeContext.get()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun settle(ok: Boolean) {
            if (finished.compareAndSet(false, true)) onResult(ok)
        }
        runCatching {
            pending?.let { Shizuku.removeRequestPermissionResultListener(it) }
            pending = null
            val selfRemoving = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                    if (pending === this) pending = null
                    if (requestCode != REQUEST_CODE) return
                    settle(grantResult == PackageManager.PERMISSION_GRANTED)
                }
            }
            Shizuku.addRequestPermissionResultListener(selfRemoving)
            pending = selfRemoving
            Shizuku.requestPermission(REQUEST_CODE)
            // 90 秒还没回调 → 按实际权限状态收尾，别让 UI 卡住
            handler.postDelayed({ settle(granted()) }, 90_000L)
        }.onFailure {
            // Shizuku API 抛异常（管理器版本差异）时退回「拉起管理器」。
            if (pending != null) {
                runCatching { pending?.let { p -> Shizuku.removeRequestPermissionResultListener(p) } }
                pending = null
            }
            if (!launchManager(ctx)) settle(false)
        }
    }

    /**
     * 把 Shizuku 管理器拉到前台（**不是商店**）。
     *
     * 🔴 用户在设置里点「去授权」，我们要么弹 Shizuku 的授权框，要么把 Shizuku 打开让
     *    他自己看状态 —— 绝不能因为「探测不到在跑」就把人扔去应用商店：
     *    绝大多数人早就装了，被丢到商店只会以为应用坏了。旧实现正是这么干的。
     *
     * 先试授权页 action（部分版本直接落在授权列表），失败再走 launcher intent。
     */
    fun launchManager(ctx: android.content.Context?): Boolean {
        if (ctx == null) return false
        val pkg = MANAGER_PACKAGES.firstOrNull { exists(ctx, it) }
        if (pkg != null) {
            // ① 授权页（协议 action + 必须 setPackage 实际包名，否则 ActivityNotFoundException）
            val ok = runCatching {
                ctx.startActivity(
                    android.content.Intent(ACTION_REQUEST_PERMISSION)
                        .setPackage(pkg)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
            if (ok) return true
            // ② 主界面：让用户自己看到「服务未启动 / 未授权」，比什么都不做强
            val fromLauncher = runCatching {
                ctx.packageManager.getLaunchIntentForPackage(pkg)
                    ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?.let { ctx.startActivity(it); true }
                    ?: false
            }.getOrDefault(false)
            if (fromLauncher) return true
        }
        // ③ 兜底：按 ACTION_MAIN + 包名逐个显式拉起（避开 getLaunchIntentForPackage 的限制）
        return MANAGER_PACKAGES.any { p ->
            runCatching {
                ctx.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_MAIN)
                        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                        .setPackage(p)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
        }
    }

    /**
     * 统一授权入口：按**当前实际状态**决定做什么，绝不跳商店。
     *
     * 调用方只关心 [GrantState]，文案各自给（终端页 / 设置页措辞不同）。
     */
    fun authorize(onResult: (GrantState) -> Unit) {
        val ctx = ShizukuBridgeContext.get()
        when {
            granted() -> onResult(GrantState.GRANTED)
            available() -> request { ok -> onResult(if (ok) GrantState.GRANTED else GrantState.DENIED) }
            exists(ctx, MANAGER_PACKAGES[0]) || exists(ctx, MANAGER_PACKAGES[1]) -> {
                launchManager(ctx)
                onResult(GrantState.NEED_START)
            }
            else -> onResult(GrantState.NOT_INSTALLED)
        }
    }

    /** 单个包名是否存在（getPackageInfo 在包可见性受限时抛 NameNotFound，用 isSuccess 吸收）。 */
    private fun exists(ctx: android.content.Context?, pkg: String): Boolean {
        if (ctx == null) return false
        return runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    /**
     * 设备上装了 Shizuku 管理器没有。
     *
     * 必须和 [available] 分开：「没装」和「装了但服务没起来」是两种修法，
     * 笼统报一句「未运行」只会让人在设置里乱翻。
     *
     * ⚠️ 这个方法以前恒为 false —— 清单没声明 `<queries>`，Android 11+ 的包可见性
     * 让 `getPackageInfo` 对已安装的 Shizuku 也抛 NameNotFoundException。
     * 现在清单里两条包名都声明了，才是可信的。
     */
    fun installed(ctx: android.content.Context?): Boolean =
        MANAGER_PACKAGES.any { exists(ctx, it) }

    /**
     * 一行诊断，直接显示在设置卡片上。
     *
     * 有了它，用户截一张图就能看出卡在哪一环（没装 / binder 断 / 权限码 0 但 uid 不对 / 已授权），
     * 不用再靠「Shizuku 不行」这种描述去猜。
     */
    fun statusLine(ctx: android.content.Context?): String {
        val inst = installed(ctx)
        val alive = available()
        val grant = granted()
        val perm = runCatching { Shizuku.checkSelfPermission() }.getOrDefault(-1)
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        return "装了=${if (inst) "是" else "否"} · binder=${if (alive) "通" else "断"} · " +
            "授权码=$perm · 服务uid=$uid · 可用=${if (grant) "是" else "否"}"
    }

    // ══════════════════ 执行 ══════════════════

    /** 反射拿到 `Shizuku.newProcess(String[], String[], String)` —— SDK 静态方法，不碰服务端私有 AIDL。 */
    @Volatile private var newProcessMethod: java.lang.reflect.Method? = null

    private fun resolveNewProcess(): java.lang.reflect.Method {
        newProcessMethod?.let { return it }
        return Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }.also { newProcessMethod = it }
    }

    /**
     * shell uid 执行命令并捕获 stdout+stderr（阻塞；Shizuku 已授权时可用）。
     *
     * 🔴 管道必须并发读。旧实现是「先 `readText()` 读完 stdout，再读 stderr」——
     * 子进程把 stderr 写满管道缓冲（约 64KB）就阻塞在 write 上，这一侧还在等
     * stdout 的 EOF，双方互等、永不返回。本进程一卡就永久占一个线程，
     * Shizuku 那边的进程句柄也不释放，攒够了整条通道就「坏」了。
     *
     * stdin 一律接 `/dev/null`：`newProcess` 给的 stdin 是永不来数据的管道，
     * 命令里只要有一次读（read / cat / 交互式工具）就永远挂着。
     */
    fun exec(cmd: String, timeoutMs: Long = 20_000): String? {
        return runCatching {
            val p = resolveNewProcess().invoke(
                null,
                arrayOf("sh", "-c", "exec 0</dev/null; $cmd"),
                null,
                null,
            ) as Process
            try {
                val out = StringBuilder()
                val err = StringBuilder()
                val latch = java.util.concurrent.CountDownLatch(2)
                Thread({ out.append(drain(p.inputStream)); latch.countDown() }).apply {
                    isDaemon = true; name = "shizuku-exec-out"; start()
                }
                Thread({ err.append(drain(p.errorStream)); latch.countDown() }).apply {
                    isDaemon = true; name = "shizuku-exec-err"; start()
                }
                val finished = latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (!finished) {
                    runCatching { p.destroyForcibly() }
                    return@runCatching (out.toString() + err.toString()).trim() +
                        "\n（超时 ${timeoutMs}ms，已终止该进程）"
                }
                runCatching { p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
                (out.toString() + err.toString()).trim()
            } finally {
                runCatching { p.destroy() }
            }
        }.onFailure { android.util.Log.w(TAG, "Shizuku exec 失败: ${it.message}") }
            .getOrNull()
    }

    private fun drain(s: java.io.InputStream?): String {
        if (s == null) return ""
        return runCatching {
            s.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    /**
     * 通过 Shizuku 远程 shell 执行 `pm grant`。返回 (权限, 是否成功) 列表。
     *
     * 走 [exec] 而不是自己 `newProcess` + `waitFor()`：`pm grant` 失败时会把
     * `SecurityException…` 打到 stderr，自己那套既不读 stderr 也不设超时，
     * 同样会把 Shizuku 的进程句柄卡住。
     */
    fun grantSelf(packageName: String, permissions: List<String>): List<Pair<String, Boolean>> =
        permissions.map { p ->
            val out = exec("pm grant '$packageName' '$p' 2>&1; echo __rc=\$?", 15_000)
            p to (out != null && out.contains("__rc=0"))
        }
}

/**
 * 拿一个可用于 startActivity 的 Context。
 *
 * 单独放一个 object 而不是在本类里引 `SeltranApp.instance`：本类被 `net` 包外
 * （SeltranShell 引擎）调用，保持对 App 单例的最小依赖，避免初始化顺序问题。
 */
internal object ShizukuBridgeContext {
    @Volatile private var ctx: android.content.Context? = null
    fun attach(c: android.content.Context) { ctx = c.applicationContext }
    fun get(): android.content.Context? = ctx ?: com.seltran.SeltranApp.instance
}
