package com.seltran.data

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * 上游 终端运行时 —— **Alpine Linux 3.24 rootfs + proot + 真 PTY，独立实现**。
 *
 * 完整链路（自研实现）：
 *   1) linkNativeLibs(): nativeLibraryDir 的交叉编译工具链（bash/busybox/proot/loader/talloc）
 *      无条件建链到 usr/bin（静态 ET_EXEC，软链失败退实体拷贝 —— 云手机 FS 兼容）
 *   2) createBusyboxSymlinks(): usr/bin 下铺 busybox applet 链
 *   3) extractAssets(): Alpine Linux 3.24 aarch64 rootfs tarball 按 lastUpdateTime+ASSET_VERSION 拷入
 *   4) writeCommonScript(): common.sh（install_alpine）
 *   5) prepareGuestRootfs(): 宿主侧用 cy-bash 跑 install_alpine 解压（不开 proot，无 PEEKDATA 问题）
 *   6) buildProotLaunch(): proot -r rootfs ... /bin/sh -l ...（proot 作为 PTY 直接子进程）
 *   7) Pty.start(proot...) → fallback 600ms 验活 → 回落系统 shell 打屏
 *
 * 关键铁律：proot 必须是 PTY 的**直接**子进程，不能经宿主 bash 中转，
 * 否则 loader 注入 PEEKDATA 失败 → 黑屏。静态 ET_EXEC 不能被 isPieElf 门控误判跳过建链。
 */
object TtyBridge {

    data class State(
        val busy: Boolean = false,
        val exit: Int? = null,
        val output: String = "",
        val outputLen: Int = 0,
    )

    @Volatile
    var lastError: String = ""
        private set

    /**
     * 启动阶段文案（终端启动态显示用）。
     * 首次进入要解压 Alpine rootfs，真机 30~90 秒，光转圈用户只会判定「终端坏了」。
     */
    @Volatile
    var stage: String = ""
        private set

    /**
     * shell 是否真的响应过探针。这是**唯一可信**的就绪判据：
     * ptyAlive 只说明进程在，不说明它在读 stdin；之前 UI 用宿主伪造的欢迎语充当就绪，
     * 于是出现「看起来好了、敲什么都没反应」。
     */
    @Volatile
    var shellReady: Boolean = false
        private set

    private var ctx: Context? = null
    private val lock = Any()
    private val readLock = Any()
    private var pty: Pty? = null
    private val outBuf = StringBuilder()
    private var initSwept = false

    // ---- 会话状态机（独立设计：哨兵退出码协议）----
    // 终端是常驻 shell：写入一条命令后，shell 继续执行、PTY 持续吐输出，
    // 必须有个可靠的信号告诉宿主「这条命令跑完了，退出码是多少」。
    // 方案：run() 在命令尾部追加一条 printf，打印带唯一序号的真实退出码 $?；
    // poll() 扫到该标记即 busy=false + exit=rc。比提示符正则可靠（提示符会
    // 被程序输出伪装、PS1 可变），标记是宿主自己注入的、不会与业务输出冲突。
    @Volatile private var busy = false
    @Volatile private var lastExit: Int? = null
    private var seq = 0L                 // 命令序号，标记自带，防旧标记误匹配
    private val pendingSalt = HashMap<Long, String>()   // seq → 本条命令的哨兵盐
    private val runLock = Any()          // run() 状态机互斥：busy 检查+置位+seq 自增必须原子
    @Volatile private var startingPid = -1   // 正在启动、尚未成为正式会话的 pty（清扫跳过它）
    private var cmdStartMs = 0L          // 命令起始时间，用于超时兜底
    @Volatile private var lastOutputAt = 0L   // 最后一次读到字节的时刻（判断「静默多久」）
    @Volatile private var lastCmd = ""        // 最近一条命令的首行（诊断/忙时提示用）
    private const val CMD_TIMEOUT_MS = 120_000L   // 单命令 2 分钟超时兜底（旧值 10 分钟，卡住时像死了）

    /**
     * 启动探针：**输入与输出必须是两个不同的字符串**。
     * PTY 开了 ECHO，宿主写进去的命令行会被行规程原样回显。如果拿命令行本身当成功标志，
     * 那么即使 shell 根本没读 stdin，光靠回显也会把它判成「就绪」——
     * 这和之前恒真的 ptyAlive 是同一种假信号。
     * 输入 `printf 'RDY_%d
' 4242`，回显含 `RDY_%d` 但**不含** `RDY_4242`；
     * 只有 shell 真的执行了 printf，才会出现 [PROBE_OUT]。
     */
    private const val PROBE_OUT = "RDY_4242"
    private const val PROBE_CMD = "printf 'RDY_%d\\n' 4242\n"

    private val filesDir: File get() = ctx!!.filesDir
    private val usrDir: File get() = File(filesDir, "usr")
    private val binDir: File get() = File(usrDir, "bin")
    private val nativeLibDir: String get() = ctx!!.applicationInfo.nativeLibraryDir
    private val sharedHostDir: String get() = ctx!!.getExternalFilesDir(null)?.absolutePath
        ?: File(filesDir, "shared").apply { mkdirs() }.absolutePath

    fun init(context: Context) {
        ctx = context.applicationContext
        // 🔴 幂等：MainActivity 组合内会重复调用 init，每次都新开 executor 全扫 /proc（且可能误杀）
        if (initSwept) return
        initSwept = true
        // App 一启动就清旧账：上一版泄漏的 proot/ash 在 App 升级后仍然驻留（同 uid），
        // 拖满 load（真机 load 9.1 ANR）。不能等用户打开终端（ensure()）才清——
        // 用户可能一直停在聊天页，旧进程照样把主线程饿死。
        java.util.concurrent.Executors.newSingleThreadExecutor().execute {
            runCatching { val n = killOrphanRuntimes(); if (n > 0) lastError = "启动自检: 清理残留运行时进程 $n 个" }
        }
    }
    private var initialized = false

    // ---------------- 初始化（照 TerminalEnvironment.initializeEnvironment）----------------

    private fun ensureInit(): Boolean {
        if (initialized) return true
        synchronized(lock) {
            if (initialized) return true
            try {
                createDirectories()
                linkNativeLibs()
                createBusyboxSymlinks()
                extractAssets()
                writeCommonScript()
                initialized = true
                return true
            } catch (e: Throwable) {
                lastError = "环境初始化失败：${e::class.simpleName} ${e.message}"
                return false
            }
        }
    }

    private fun createDirectories() {
        usrDir.mkdirs()
        binDir.mkdirs()
        File(filesDir, "tmp").mkdirs()
        File(filesDir, "proot_home").mkdirs()
    }

    /** 无条件建链：静态 ET_EXEC 由内核 binfmt_elf 直接映射，不经动态链接器。 */
    private fun linkNativeLibs() {
        val nl = File(nativeLibDir)
        if (!nl.isDirectory) { lastError = "nativeLibraryDir 不存在：$nativeLibDir"; return }

        fun linkOne(libName: String, linkName: String) {
            val src = File(nativeLibDir, libName)
            val dst = File(binDir, linkName)
            if (!src.exists()) return
            val ok = runCatching {
                Files.deleteIfExists(dst.toPath())
                src.setExecutable(true, false)
                Files.createSymbolicLink(dst.toPath(), src.toPath())
                dst.exists() && dst.canExecute()
            }.getOrDefault(false)
            if (!ok) runCatching {
                Files.deleteIfExists(dst.toPath())
                src.copyTo(dst, overwrite = true)
                dst.setExecutable(true, false)
            }
        }

        linkOne("libbusybox.so", "busybox")
        // cy-bash 是终端自己的 bash，独立命名避免与其它子系统抢路径。
        linkOne("libbash.so", "cy-bash")
        linkOne("libbash.so", "bash")
        linkOne("libproot.so", "proot")
        linkOne("libloader.so", "loader")
        linkOne("liblibtalloc.so.2.so", "libtalloc.so.2")
        linkOne("libsudo.so", "sudo")
    }

    private fun createBusyboxSymlinks() {
        val links = listOf(
            "awk", "ash", "basename", "bzip2", "curl", "cp", "chmod", "cut", "cat", "du", "dd",
            "find", "grep", "gzip", "hexdump", "head", "id", "lscpu", "mkdir", "realpath", "rm",
            "sed", "stat", "sh", "tr", "tar", "uname", "xargs", "xz", "xxd"
        )
        val busybox = File(binDir, "busybox")
        for (name in links) {
            val dst = File(binDir, name)
            try {
                Files.deleteIfExists(dst.toPath())
                val target = if (busybox.parentFile == dst.parentFile) Paths.get(busybox.name) else busybox.toPath()
                Files.createSymbolicLink(dst.toPath(), target)
            } catch (_: Throwable) {}
        }
    }

    /** Alpine tarball 按 lastUpdateTime + ASSET_VERSION 拷入（半截包原子替换）。 */
    private fun extractAssets() {
        val assetName = ALPINE_FILENAME
        val dest = File(filesDir, assetName)
        val stamp = File(filesDir, ".assets.stamp")
        val prev = runCatching { stamp.readText() }.getOrDefault("")
        val installTime = runCatching {
            ctx!!.packageManager.getPackageInfo(ctx!!.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val av = Regex("^av=(\\d+)$", RegexOption.MULTILINE).find(prev)?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val needCopy = !prev.contains("v=$installTime") || av != ASSET_VERSION || !dest.exists() || dest.length() < 1_000_000L
        if (needCopy) {
            val tmp = File(filesDir, "$assetName.tmp")
            try {
                // AGP 把 assets/*.tar.gz 收进 APK 时去掉 .gz 后缀（rootfs.tar.gz → rootfs.tar），
                // 内容仍是 gzip 流。两个名字都试，避免真机 assets.open 抛异常。
                val names = listOf(assetName, assetName.removeSuffix(".gz"))
                val stream = names.firstNotNullOfOrNull { n ->
                    try { ctx!!.assets.open(n) } catch (_: Throwable) { null }
                } ?: throw IllegalStateException("APK 内找不到 Alpine rootfs 资产（试过 $names）")
                stream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
            } catch (e: Throwable) {
                // 瘦身包兜底：资产缺失时若设备已有解压好的 rootfs，仍可继续。
                tmp.delete()
                if (!dest.exists()) throw e
            }
        }
        runCatching { stamp.writeText("v=$installTime\nav=$ASSET_VERSION\n$assetName=${dest.length()}\n") }

        // 内置 bash + ncurses APK（离线可装，不依赖 dl-cdn 网络）
        runCatching {
            val apkDir = File(filesDir, "apk").apply { mkdirs() }
            for (name in BUNDLED_APKS) {
                val f = File(apkDir, name)
                if (f.exists() && f.length() > 10_000) continue
                val stream = try { ctx!!.assets.open("linux_env/$name") } catch (e: Throwable) {
                    try { ctx!!.assets.open(name) } catch (_: Throwable) { continue }
                }
                stream.use { input -> f.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    /** common.sh —— 宿主侧 install_alpine 解压用（纯文件操作，不开 proot）。 */
    private fun writeCommonScript() {
        val tmpDir = File(filesDir, "tmp").absolutePath
        val b = binDir.absolutePath
        val guestPath = File(usrDir, "var/lib/proot-distro/installed-rootfs/alpine").absolutePath
        val script = """
export TMPDIR=$tmpDir
export BIN=$b
export GUEST_PATH=$guestPath
export GUEST=$ALPINE_FILENAME
install_alpine(){
  mkdir -p ${'$'}GUEST_PATH 2>/dev/null
  if [ -z "${'$'}(ls -A ${'$'}GUEST_PATH)" ]; then
    echo "extracting Alpine Linux 3.24 rootfs..."
    ${'$'}BIN/busybox tar xf ${'$'}HOME/${'$'}GUEST -C ${'$'}GUEST_PATH/ >/dev/null 2>&1
    rm -f ${'$'}HOME/${'$'}GUEST
  fi
  echo 'nameserver 8.8.8.8' > ${'$'}GUEST_PATH/etc/resolv.conf 2>/dev/null
  fetch_bash
  echo PREPARE_DONE
}
# 完整 bash：Alpine minirootfs 只有 ash。解压后从官方 CDN 拉 bash + 依赖
# （readline/ncurses）解入 rootfs，之后 bash 离线可用。无网络时静默跳过。
# 🔴 解析规则：APKINDEX 优先（权威但可能滞后）、目录页兜底（可能缺包）——
#    两者实测都会临时缺数据，必须双源。
fetch_bash(){
  [ -x "${'$'}GUEST_PATH/bin/bash" ] || [ -x "${'$'}GUEST_PATH/usr/bin/bash" ] && return 0
  # 离线优先：APK 内置的 bash/ncurses apk（assets/linux_env 已拷到 filesDir/apk）
  for f in "${'$'}HOME"/apk/bash-*.apk "${'$'}HOME"/apk/libncursesw-*.apk "${'$'}HOME"/apk/ncurses-terminfo-*.apk; do
    [ -f "${'$'}f" ] || continue
    gzip -dc "${'$'}f" | busybox tar -x -C "${'$'}GUEST_PATH" 2>/dev/null
  done
  if [ -x "${'$'}GUEST_PATH/bin/bash" ] || [ -x "${'$'}GUEST_PATH/usr/bin/bash" ]; then
    echo BASH_OK
    return 0
  fi
  CDN=https://dl-cdn.alpinelinux.org/alpine/v3.24/main/aarch64
  APKIDX=${'$'}TMPDIR/APKINDEX
  # APKINDEX 尽力拉取（失败不影响，走目录页兜底）
  wget -T 10 -qO "${'$'}TMPDIR/apkidx.tar.gz" "${'$'}CDN/APKINDEX.tar.gz" 2>/dev/null \
    && busybox tar xzf "${'$'}TMPDIR/apkidx.tar.gz" -O APKINDEX > "${'$'}APKIDX" 2>/dev/null
  rm -f "${'$'}TMPDIR/apkidx.tar.gz"
  page=${'$'}(wget -T 10 -qO- "${'$'}CDN/" 2>/dev/null)
  # resolve_pkg NAME -> 文件名；APKINDEX 精确行匹配 P:NAME/V:；目录页锚定 href=" 且包名后紧跟数字（排 -dbg/-dev 等）
  resolve_pkg(){
    name=${'$'}1
    if [ -f "${'$'}APKIDX" ]; then
      v=${'$'}(grep -x -A2 "P:${'$'}name" "${'$'}APKIDX" 2>/dev/null | grep "^V:" | head -1 | cut -d: -f2)
      [ -n "${'$'}v" ] && { echo "${'$'}name-${'$'}v.apk"; return 0; }
    fi
    echo "${'$'}page" | grep -o '"'"${'$'}name"'-[0-9][^"<>]*\.apk' | sort -u | tail -1
  }
  for name in bash libncursesw ncurses-terminfo-base; do
    f=${'$'}(resolve_pkg "${'$'}name")
    [ -n "${'$'}f" ] || continue
    wget -T 10 -qO "${'$'}TMPDIR/${'$'}f" "${'$'}CDN/${'$'}f" 2>/dev/null \
      || wget -T 10 -qO "${'$'}TMPDIR/${'$'}f" "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.24/main/aarch64/${'$'}f" 2>/dev/null \
      || continue
    # 🔴 apk 是多段 gzip 拼接（签名+控制+数据），tar xzf 只解第一段必须 gzip -dc | tar
    gzip -dc "${'$'}TMPDIR/${'$'}f" | busybox tar -x -C "${'$'}GUEST_PATH" 2>/dev/null
    rm -f "${'$'}TMPDIR/${'$'}f"
  done
  if [ -x "${'$'}GUEST_PATH/bin/bash" ]; then
    echo BASH_OK
  elif [ -x "${'$'}GUEST_PATH/usr/bin/bash" ]; then
    ln -sf /usr/bin/bash "${'$'}GUEST_PATH/bin/bash" 2>/dev/null
    echo BASH_OK
  else
    echo BASH_SKIP
  fi
}
""".trimIndent()
        File(filesDir, "common.sh").writeText(script)
    }

    /** 宿主侧用 cy-bash 跑 install_alpine（不开 proot，无 PEEKDATA 问题）。 */
    private fun prepareGuestRootfs(): Boolean {
        val bash = File(binDir, "cy-bash")
        if (!bash.exists() || !bash.canExecute()) { lastError = "缺 usr/bin/cy-bash（工具链未链接）"; return false }
        return try {
            val pb = ProcessBuilder(bash.absolutePath, "-c", "source \"\$HOME/common.sh\" && install_alpine")
            pb.directory(filesDir)
            pb.environment().putAll(baseEnv())
            pb.redirectErrorStream(true)
            val p = pb.start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val ok = p.waitFor(600_000, java.util.concurrent.TimeUnit.MILLISECONDS) && p.exitValue() == 0
            if (!ok) lastError = "rootfs 解压失败：$out"
            ok
        } catch (e: Throwable) {
            lastError = "rootfs 解压异常：${e::class.simpleName} ${e.message}"
            false
        }
    }

    private fun baseEnv(): MutableMap<String, String> = mutableMapOf(
        "PATH" to "/system/bin:/system/xbin:${binDir.absolutePath}:${System.getenv("PATH") ?: ""}",
        "HOME" to filesDir.absolutePath,
        "PREFIX" to usrDir.absolutePath,
        "LD_LIBRARY_PATH" to "$nativeLibDir:${binDir.absolutePath}:/lib:/usr/lib:/usr/local/lib",
        "PROOT_LOADER" to File(binDir, "loader").absolutePath,
        "TMPDIR" to File(filesDir, "tmp").absolutePath,
        "PROOT_TMP_DIR" to File(filesDir, "tmp").absolutePath,
    )

    /** proot 作为 PTY 直接子进程。 */
    private fun buildProotLaunch(): Array<String> {
        val rootfs = File(usrDir, "var/lib/proot-distro/installed-rootfs/alpine")
        val tmpDir = File(filesDir, "tmp").absolutePath
        val sharedHome = File(filesDir, "proot_home").apply { mkdirs() }.absolutePath
        val prootBin = File(nativeLibDir, "libproot.so").absolutePath

        // guest bind 挂载点必须真实存在，否则 proot 静默跳过 → -w /root 落空 → getcwd 失败
        for (p in listOf("root", "tmp", "mnt", "mnt/shared", "root/shared", "dev", "dev/pts", "proc", "sys", "storage/emulated"))
            File(rootfs, p).mkdirs()

        val cmd = mutableListOf(
            prootBin,
            "--rootfs=${rootfs.absolutePath}",
            "--link2symlink",
            "--bind=/dev", "--bind=/dev/pts", "--bind=/dev/urandom:/dev/random",
            "--bind=/proc", "--bind=/proc/net:/proc/net", "--bind=/sys",
            "--bind=$tmpDir:/tmp", "--bind=$tmpDir:/dev/shm",
            "--bind=$sharedHome:/mnt/shared", "--bind=$sharedHome:/root/shared",
            "--bind=${filesDir.absolutePath}:/seltran",
            "-0", "-w", "/root",
            "/bin/sh", "-c",
            "echo LOGIN_SUCCESSFUL; echo TERMINAL_READY; if [ -x /bin/bash ]; then exec /bin/bash --noprofile --norc -i; else exec /bin/sh -i; fi"
        )
        return cmd.toTypedArray()
    }

    private fun prootEnv(): Map<String, String> = mapOf(
        "HOME" to "/root",
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.cargo/bin:/root/.local/bin",
        "LD_LIBRARY_PATH" to "$nativeLibDir:${binDir.absolutePath}:/lib:/usr/lib:/usr/local/lib",
        "TMPDIR" to "/tmp",
        "PROOT_TMP_DIR" to File(filesDir, "tmp").absolutePath,
        "PROOT_LOADER" to File(nativeLibDir, "libproot-loader.so").absolutePath
            .let { if (File(it).exists()) it else File(binDir, "loader").absolutePath },
        "PS1" to "seltran:\\w\\$ ",   // 固定提示符，不依赖 /etc/profile
        "SSL_CERT_FILE" to "/etc/ssl/certs/ca-certificates.crt",
        "CURL_CA_BUNDLE" to "/etc/ssl/certs/ca-certificates.crt",
    )

    private fun fallback(reason: String): Array<String> {
        val why = reason.replace("'", "").replace("\n", " ").take(160)
        return arrayOf("/system/bin/sh", "-c",
            "echo \"[Seltran] 终端启动失败：$why\"; echo '[Seltran] 回落系统 shell（功能受限）'; exec /system/bin/sh -i")
    }

    // ---------------- 对外 API（LinuxBridge 依赖）----------------

    /**
     * 建会话入口。**任何异常都不许外泄**：
     * 旧实现里 Pty.start 抛的 UnsatisfiedLinkError 一路冒到 UI，被 runCatching 接住后
     * 只剩一句「会话启动失败（-10）」—— 真正的 JNI 符号名不匹配被彻底吞掉，排查花了很久。
     */
    fun ensure(): Long = try {
        ensureInner()
    } catch (t: Throwable) {
        val frame = t.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" } ?: "-"
        lastError = "会话启动异常：${t::class.java.simpleName} ${t.message} @ $frame"
        stage = ""
        runCatching { pty?.destroyForcibly() }
        pty = null
        -10L
    }

    private fun ensureInner(): Long {
        synchronized(lock) {
            if (pty != null) {
                if (pty!!.isAlive()) return 1L
                // 旧 pty 已死（崩溃/退出）：先强杀回收整组 + 回收 fd，绝不能直接开新会话
                runCatching { pty!!.destroyForcibly() }
                pty = null
            }
            if (ctx == null) { lastError = "TtyBridge.init 未调用"; return -10L }
            stage = "初始化运行环境…"
            if (!ensureInit()) { stage = ""; return -10L }
            // 启动自检：扫杀历史泄漏的 proot/ash 进程（同 uid 可杀），防 load 累积
            val swept = killOrphanRuntimes()
            if (swept > 0) lastError = "self-check: 清理残留运行时进程 $swept 个"
        }
        // 🔴 rootfs 准备（最长 600s 阻塞）移出锁：旧实现持 lock 阻塞数分钟，
        //    restart/shutdown/其他 run 调用方全部被串行卡死。
        stage = "准备 Linux 运行环境（首次需解压根文件系统，约 30~90 秒）…"
        if (!prepareGuestRootfs()) { stage = ""; return -10L }
        synchronized(lock) {
            // 并发竞态：锁外准备期间另一线程可能已建好会话
            if (pty != null && pty!!.isAlive()) { stage = ""; return 1L }
            stage = "启动 shell…"
            // 先验原生库：装载失败是真的没救，直接报明原因（别混进「符号不对」）
            Pty.loadError?.let { e ->
                lastError = "原生 PTY 库装载失败（$e）"
                stage = ""
                return -10L
            }
            // 🔴 符号自检只做「记录」，绝不作为启动闸门。
            //    上一版把它写成 internal external → Kotlin 名字修饰成 jniSelfTest$app_release，
            //    JNI 找不到符号，于是自检本身成了故障点、终端整段被卡死在 -10。
            //    诊断代码不许有能力弄坏主链路：这里出错只写进 lastError 备注，
            //    真正的判定交给下面 Pty.start 自己抛的异常。
            val selfTestNote = runCatching { Pty.jniSelfTest() }
                .fold({ if (it == 42) "" else "jniSelfTest 返回 $it" },
                    { "jniSelfTest 异常 ${it::class.java.simpleName}" })
            if (selfTestNote.isNotBlank()) append("[selftest] $selfTestNote（不影响启动，按 forkpty 实际结果判定）\n")
            val env = prootEnv()
            val cmd = buildProotLaunch()
            // 🔴 startingPid 保护：防 init 自检清扫/上一轮 killOrphanRuntimes 误杀新 pty
            var p = try {
                Pty.start(cmd, env, filesDir)
            } catch (first: Throwable) {
                // 分清「原生库没加载」和「forkpty 真失败」：前者重试也无意义，直接报明原因
                if (first is UnsatisfiedLinkError || first is NoClassDefFoundError) {
                    lastError = "原生 PTY 库不可用（${first::class.java.simpleName}: ${first.message}）"
                    stage = ""
                    return -10L
                }
                try {
                    Pty.start(fallback(first.message ?: "forkpty 失败"), env, filesDir)
                } catch (second: Throwable) {
                    lastError = "PTY 创建失败：${second::class.java.simpleName} ${second.message}"
                    stage = ""
                    return -10L
                }
            }
            startingPid = p.pid
            try {
                // 600ms 验活：exec 失败/权限受限时立即回落，避免黑屏
                // （此前 isAlive() 恒为 true，这一步形同虚设，见 pty.c 的 waitPidTimeout 注释）
                Thread.sleep(600)
                if (!p.isAlive()) {
                    val code = runCatching { p.process.exitValue() }.getOrDefault(-1)
                    // 🔴 必须强杀整组并等死：SIGHUP 会被 proot 忽略，子进程 reparent 后成泄漏
                    runCatching { p.destroyForcibly() }
                    p = Pty.start(fallback("proot exit=$code"), env, filesDir)
                    startingPid = p.pid
                }
            } finally {
                startingPid = -1
            }

            // 🔴 不再往输出缓冲区塞宿主伪造的 "terminal ready / tip / build" 三行。
            //    那三行不是 shell 吐出来的字节，用户看到「欢迎语」就以为会话就绪，
            //    实际上 shell 可能根本没启动（或卡在 /etc/profile）——这是「终端像好了
            //    但敲什么都没反应」的观感来源（连续几轮都没定位到）。
            // 改成写一条真实探针：只有 shell 真的执行 printf、输出 PROBE_OUT 才算就绪。
            // 🔴 清掉旧缓冲：上一会话残留的 RDY_4242 会让新会话「未 probe 先就绪」。
            synchronized(readLock) {
                outBuf.setLength(0)
                rawCache = ""
                visibleCache = ""
                visibleDirty = true
            }
            shellReady = false
            runCatching {
                p.stdin.write(PROBE_CMD.toByteArray())
                p.stdin.flush()
            }
            var waited = 0
            while (waited < 3000 && !shellReady) {
                Thread.sleep(120); waited += 120
                pumpStdout()          // 不能只等 UI 轮询：ensure 阻塞期间根本没人 poll
                if (!p.isAlive()) break
            }
            if (!shellReady) {
                // 真判据不是「进程还在」而是「shell 有没有回话」。没回话就别把死会话交出去，
                // 直接落到系统 shell：功能受限，但至少敲命令一定有反应。
                val why = if (!p.isAlive()) "proot 启动探针期间已退出"
                else "shell 3 秒未响应（可能卡在 profile / rootfs 缺 shell）"
                lastError = "$why —— 已自动回落到系统 shell"
                runCatching { p.destroyForcibly() }
                p = try {
                    Pty.start(fallback(why), env, filesDir)
                } catch (t: Throwable) {
                    lastError = "回落系统 shell 也失败：${t.javaClass.simpleName} ${t.message}"
                    stage = ""
                    return -10L
                }
                shellReady = false
                runCatching {
                    p.stdin.write(PROBE_CMD.toByteArray())
                    p.stdin.flush()
                }
                var w2 = 0
                while (w2 < 1500 && !shellReady) { Thread.sleep(100); w2 += 100; pumpStdout() }
            }
            pty = p
            stage = ""
            return 1L
        }
    }

    fun run(cmd: String): Long {
        // 🔴 旧实现只在 pty==null 时 ensure：进程已死但对象还在时，直接往死 fd 写 → -10，
        //    用户连点几次都没反应。这里按真实 waitpid 判活，死了就重建一次。
        if ((pty == null || !pty!!.isAlive()) && ensure() <= 0) return -10L
        // 🔴 busy 检查+置位+seq 自增原子化：旧实现两线程（终端 UI + AI 工具循环）可同时通过
        //    if (busy)，两条命令的哨兵标记交错 → 状态机错乱。
        synchronized(runLock) {
            if (busy) {
                // 🔴 先做一次真实读取再判忙。
                // 旧实现直接 return -3：而 busy 只由 poll() 清，终端页 150ms 轮询还好，
                // 工具循环/后台路径里「标记其实已经到了但没人 poll」就会永远显示忙。
                pumpStdout()
                val hit = SessionProtocol.exitCodeOf(rawSnapshot(), seq, pendingSalt[seq].orEmpty())
                if (hit != null) {
                    lastExit = hit
                    busy = false
                    pendingSalt.remove(seq)
                } else {
                    lastError = busyReason()
                    return -3L
                }
            }
            val id = ++seq
            return try {
                // 哨兵协议：命令原样交给 shell，**另起一行**打印退出码标记（详见 SessionProtocol.wrap）。
                val salt = Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x100000))
                pendingSalt[id] = salt
                val line = SessionProtocol.wrap(cmd, id, salt)
                lastCmd = cmd.lineSequence().firstOrNull().orEmpty().take(120)
                pty!!.stdin.write(line.toByteArray())
                pty!!.stdin.flush()
                busy = true
                cmdStartMs = System.currentTimeMillis()
                lastError = ""
                id
            } catch (e: Throwable) {
                pendingSalt.remove(id)
                lastError = "写入失败：${e.message}"
                -10L
            }
        }
    }

    /** 忙时的可读原因：跑了多久、输出静默了多久、怎么脱困。绝不只给一句「尚未完成」。 */
    private fun busyReason(): String {
        val now = System.currentTimeMillis()
        val age = ((now - cmdStartMs) / 1000).coerceAtLeast(0)
        val silent = ((now - lastOutputAt) / 1000).coerceAtLeast(0)
        val head = lastCmd.ifBlank { "（未知）" }
        return "上一条命令未结束：${age}s 前已发出「$head」，输出已静默 ${silent}s。" +
            "点 ^C 中断并解锁；卡在续行提示符（>）时 ^C 会自动补一个回车复位。"
    }

    fun poll(): State {
        synchronized(readLock) {
            pumpStdout()

            // 一次 poll 只做一次全文快照：状态机扫描与显示剥离共用，
            // 空闲时 dirty=false 直接返回缓存，零大字符串分配。
            val snapshot = rawSnapshot()
            // 会话死了就不能继续显示就绪：否则用户对着空终端以为还能敲命令。
            if (shellReady && pty != null && !pty!!.isAlive()) {
                shellReady = false
                lastError = "shell 进程已退出，点「重建」重开会话"
            }
            // 扫描累积输出里的完成标记：只认当前序号，命中即翻转状态。
            if (busy) {
                val hit = SessionProtocol.exitCodeOf(snapshot, seq, pendingSalt[seq].orEmpty())
                if (hit != null) {
                    lastExit = hit
                    busy = false
                    pendingSalt.remove(seq)
                } else if (System.currentTimeMillis() - cmdStartMs > CMD_TIMEOUT_MS) {
                    // 超时兜底：命令卡死（等待输入/网络）时不能让 busy 永远为真，
                    // 否则 UI 一直「运行中」、工具的 wait 永远等下去。
                    busy = false
                    lastExit = -1
                    pendingSalt.remove(seq)
                    append("[timeout] 命令超过 ${CMD_TIMEOUT_MS / 1000}s 未完成，已解锁（可点 ^C 清掉残留）\n")
                    runCatching { pty?.stdin?.write(0x03); pty?.stdin?.flush() }
                }
            }
            if (visibleDirty) {
                visibleCache = SessionProtocol.stripMarkers(snapshot)
                visibleDirty = false
            }
            // 🔴 第一字段是 busy（命令是否还在跑），不是 pty 是否存活：
            //    旧写法把 isAlive 塞进 busy，导致状态灯永远 RUN，
            //    更致命的是 Tools.kt 的 wait 循环 `while (s.busy)` 永远等不到结束。
            return State(busy, lastExit, visibleCache, visibleCache.length)
        }
    }

    /**
     * 把 PTY 主端当前可用字节读进 outBuf。内部自己持 readLock（synchronized 可重入，
     * poll() 已持锁时再进一次无害）。
     *
     * 抽出来是因为它有两个调用者：poll()（150ms 轮询）和 run()（判忙之前先读一次，
     * 避免「标记已到但没人 poll → 永远显示忙」）。
     */
    private fun pumpStdout() {
        synchronized(readLock) {
            val p = pty ?: return
            val s = p.stdout
            try {
                // 一次 poll 最多消化 8 块：PTY 行规程会把输出拆成很多小块，
                // 旧实现每 150ms 只读一块，长命令的输出要几秒才追得上（看着像"没反应"）。
                var rounds = 0
                while (rounds++ < 8) {
                    // 🔴 优先用 native FIONREAD（Java available() 在部分 ROM 的 PTY 上恒为 0），
                    //    ioctl 不可用（-1）才回落到 Java 的实现。
                    var n = p.availableBytes()
                    if (n < 0) n = runCatching { s.available() }.getOrDefault(0)
                    if (n <= 0) break
                    val buf = ByteArray(minOf(n, 1 shl 16))
                    val got = s.read(buf)
                    if (got <= 0) break
                    append(String(buf, 0, got))
                }
            } catch (_: Throwable) {}
        }
    }

    /**
     * ^C：往 PTY 主端写 0x03，线路规程转成 SIGINT 发前台进程组；同时立即结束本命令状态。
     *
     * 旧实现只写 0x03 + 清 busy，两个洞：
     *  1. shell 卡在续行提示符（PS2 `>`，例如未闭合的引号 / heredoc）时，SIGINT 只取消当前行，
     *     提示符仍是 `>`，下一条命令会被当成续行内容拼上去 —— 必须补一个回车复位。
     *  2. pendingSalt 没清，旧标记后续到达时会被新命令的扫描误当作「本次完成」。
     */
    fun interrupt() {
        try { pty?.stdin?.write(0x03); pty?.stdin?.flush() } catch (_: Throwable) {}
        // 等 shell 处理掉 SIGINT，再补回车（若停在 PS2，回车给出干净的 PS1）。
        // 🔴 不能在调用线程里 sleep：^C 是点击事件，主线程卡 80ms 会掉帧。
        val p = pty
        if (p != null) {
            Thread {
                runCatching { Thread.sleep(80) }
                runCatching { p.stdin.write('\n'.code); p.stdin.flush() }
            }.also { it.isDaemon = true }.start()
        }
        synchronized(runLock) {
            busy = false
            pendingSalt.clear()
            lastExit = 130   // 128 + SIGINT(2)，与 POSIX shell 一致
            lastError = ""
        }
    }

    /** 显示缓存：poll 每 150ms 调一次，不能每次都把 384KB outBuf 全文 toString+扫描
     *  （真机 ANR：minor faults 69377 = 高频大字符串分配）。只在 append 置脏后重算。 */
    @Volatile private var visibleDirty = true
    private var visibleCache = ""
    private var rawCache = ""

    private fun append(s: String) {
        // 原始字节全部进 outBuf：状态机要从中扫描完成标记，绝不能在这里过滤。
        // 显示层（poll 返回 State.output）才剥掉标记回显，UI 形态无需改动。
        // 🔴 synchronized(readLock)：append 的调用方持两把不同的锁（ensure 持 lock、
        //    poll 持 readLock），旧实现 outBuf 并发 append/toString 是数据竞争。
        synchronized(readLock) {
            outBuf.append(s)
            if (outBuf.length > 384 * 1024) outBuf.delete(0, outBuf.length - 384 * 1024)
            visibleDirty = true
            lastOutputAt = System.currentTimeMillis()
            // 🔴 探针检测放在数据入缓冲处，ensure() 自己的等待循环、poll()、run() 都能命中；
            //    只在 poll() 里判会导致「poll 还没启动 → ensure 等满 3 秒误判失败」。
            if (!shellReady && s.contains("4242") && outBuf.indexOf(PROBE_OUT) >= 0) {
                shellReady = true
            }
        }
    }

    /** outBuf 的字符串快照（只在 dirty 后重算，poll 高频调用不能每次 toString 384KB）。 */
    private fun rawSnapshot(): String {
        if (visibleDirty) rawCache = outBuf.toString()
        return rawCache
    }

    /** master fd 残留字节 drain：旧命令的半截输出（如标记回显碎片）不能带进新会话。 */
    private fun drainPty() {
        val s = pty?.stdout ?: return
        try {
            var guard = 0
            while (guard++ < 64) {
                val n = s.available()
                if (n <= 0) break
                val buf = ByteArray(minOf(n, 1 shl 16))
                if (s.read(buf) <= 0) break
            }
        } catch (_: Throwable) {}
    }

    /**
     * 孤儿运行时清扫：扫 /proc 找同 uid 下残留的 proot / Alpine ash 进程并 SIGKILL。
     * 只能杀同 uid 进程（Android 内核保证），所以不会伤到系统其他进程；
     * 本 App 主进程（myPid）与当前存活 pty 一律跳过。
     * 返回杀掉的个数。
     */
    fun killOrphanRuntimes(): Int {
        val livePid = pty?.takeIf { it.isAlive() }?.pid ?: -1
        var killed = 0
        val procDir = File("/proc")
        val dirs = procDir.listFiles { f -> f.name.all { it.isDigit() } } ?: return 0
        for (d in dirs) {
            val pid = d.name.toIntOrNull() ?: continue
            if (pid == android.os.Process.myPid() || pid == livePid || pid == startingPid) continue
            val cmdline = runCatching {
                File(d, "cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ')
            }.getOrDefault("")
            if (cmdline.isEmpty()) continue
            val argv0 = cmdline.trim().substringBefore(' ')
            val base = argv0.substringAfterLast('/')
            // 🔴 精确匹配 argv[0]：旧规则 contains("ash") 会命中 cy-bash（自己的 rootfs 准备进程），
            //    contains("-l") 会命中 "ls -l" 等任意参数——真机会误杀正在解压的 prepareGuestRootfs。
            val isOrphan = base == "proot" || base == "libproot.so" ||
                base == "ash" || base == "sh" || base == "busybox"
            if (isOrphan) {
                if (runCatching { android.os.Process.killProcess(pid) }.isSuccess) killed++
            }
        }
        return killed
    }

    /** App 退出（onDestroy）调用：整组强杀 + 孤儿清扫，不留任何运行时进程。 */
    fun shutdown() {
        synchronized(lock) {
            drainPty()
            runCatching { pty?.destroyForcibly() }
            pty = null
            killOrphanRuntimes()
        }
    }

    fun restart(): Boolean {
        synchronized(lock) {
            // 1) drain master fd 残留字节（旧命令半截流）
            drainPty()
            // 2) 强杀整组 + 阻塞等待真死：旧 proot/ash 没死透就开新会话 = 每次累积一对
            val p = pty
            if (p != null) {
                val rc = runCatching { p.destroyForcibly() }.getOrDefault(-1)
                if (rc == -2) {
                    // 3s 还没死（极端）：再补一轮 SIGKILL
                    runCatching { p.destroyForcibly() }
                }
                pty = null
            }
            // 3) 自检兜底：扫杀任何历史泄漏的运行时进程
            val swept = killOrphanRuntimes()
            outBuf.setLength(0)
            visibleCache = ""
            rawCache = ""
            visibleDirty = true
            lastError = if (swept > 0) "restart: 清理残留进程 $swept 个" else ""
            shellReady = false
            initialized = false
            busy = false
            lastExit = null
            return ensure() > 0
        }
    }

    fun diag(): String = buildString {
        appendLine("runtime=Alpine Linux 3.24 rootfs + proot + real PTY")
        appendLine("[build] v${com.seltran.BuildConfig.VERSION_NAME} (${com.seltran.BuildConfig.VERSION_CODE}) · ${com.seltran.BuildConfig.BUILD_STAMP}")
        appendLine("rootfs=${File(usrDir, "var/lib/proot-distro/installed-rootfs/alpine").absolutePath}")
        appendLine("tarball=${File(filesDir, ALPINE_FILENAME).let { "${it.exists()} ${it.length()}" }}")
        appendLine("cyBash=${File(binDir, "cy-bash").let { "${it.exists()} ${it.canExecute()}" }}")
        appendLine("proot=${File(binDir, "proot").let { "${it.exists()} ${it.canExecute()}" }}")
        appendLine("loader=${File(binDir, "loader").let { "${it.exists()} ${it.canExecute()}" }}")
        // 原生库自检：只看 loadLibrary 不够（能加载但符号名不匹配照样 UnsatisfiedLinkError），
        // 真正调一次 native 才算过。装载失败与符号缺失要分开报，否则永远只看得到
        // 一句 "is the library loaded?"。
        appendLine("ptyLib=${Pty.loadError ?: "ok"}")
        appendLine("ptyJni=${runCatching { "ok(${Pty.jniSelfTest()})" }.getOrElse { "${it::class.java.simpleName}:${it.message}" }}")
        appendLine("ptyAlive=${pty?.isAlive() == true}")
        appendLine("shellReady=$shellReady probeOut=$PROBE_OUT")
        appendLine("ptyFlags=${pty?.terminalFlags() ?: -1} bytesAvail=${pty?.availableBytes() ?: -1}")
        appendLine("stage=$stage")
        appendLine("--- 会话状态机 ---")
        appendLine("busy=$busy lastExit=$lastExit seq=$seq rawLen=${outBuf.length}")
        // 忙的原因必须一次说清：命令跑多久、输出静默多久 —— 「尚未完成」这种文案无法定位问题。
        val now = System.currentTimeMillis()
        appendLine("cmdAgeS=${if (cmdStartMs > 0) (now - cmdStartMs) / 1000 else -1} " +
            "silentS=${if (lastOutputAt > 0) (now - lastOutputAt) / 1000 else -1} " +
            "pending=${pendingSalt.keys.sorted()}")
        appendLine("lastCmd=$lastCmd")
        val salt = pendingSalt[seq]
        appendLine("markerHit=" + if (salt == null) "n/a(无待判定命令)"
                   else SessionProtocol.exitCodeOf(outBuf.toString(), seq, salt).toString())
        appendLine("lastError=$lastError")
    }

    private val BUNDLED_APKS = listOf(
        "bash-5.3.9-r1.apk", "libncursesw-6.6_p20260516-r0.apk", "ncurses-terminfo-base-6.6_p20260516-r0.apk",
    )
    private const val ALPINE_FILENAME = "alpine-minirootfs-3.24.0-aarch64.tar.gz"
    private const val ASSET_VERSION = 1
}
