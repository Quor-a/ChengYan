package com.seltran.net

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 在线更新：从 GitHub Releases 取最新版本。
 *
 * ## 三条设计取向来自 ZorvAI 的 UpdateManager（这些是踩出来的，不是抄外形）
 *
 * 1. **把结论做成类型，不靠字符串前缀判相位。**
 *    ZorvAI 旧实现在"本版没配发布源"时抛异常，消息里带内部标识符，调用方只能
 *    靠 `text.startsWith("…")` 猜现在该显示什么，结果用户点一次「检查更新」先看到
 *    「已是最新」、半秒后满屏红字。这里 [Result] 直接是四个互斥状态，界面按类型分支。
 *
 * 2. **「还没有发布」与「检查失败」是两件不同的事。**
 *    前者是中性事实（不需要用户做什么）；后者需要重试或看网络。文案与配色都不同，
 *    绝不能把 404 说成「检查失败，请稍后重试」——那会让用户以为是自己网络的问题。
 *
 * 3. **只信可校验的产物。** 下载后按 GitHub 提供的 `digest: sha256:…` 校验；
 *    没有摘要的资产照旧下载但会明确标注"未校验"，不假装安全。
 *
 * ## 不做什么
 *
 * 不请求任何统计、不上报安装 ID、不静默检查。只在用户点「检查更新」时发一次
 * `GET /repos/…/releases/latest`（未登录 60 次/小时/IP，一个人手动点根本用不完）。
 * 仓库地址与包名一致，换成自建源只需改 [REPO]。
 */
object UpdateChecker {

    /** GitHub 仓库（与 README / 关于页一致）。 */
    private const val REPO = "Quor-a/ChengYan"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    /** 与 [com.seltran.BuildConfig.VERSION_NAME] 对齐的 UA，GitHub 要求带 UA。 */
    private fun userAgent(version: String) = "Seltran/$version (Android; +https://github.com/$REPO)"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 严格超时：检查更新是"点一下就要有回执"的动作，不能挂在后台转圈
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    /** 一次可下载的发布版本。 */
    data class Release(
        val version: String,
        val tag: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long,
        /** 形如 `sha256:abcd…`；为空表示该资产没有摘要（老 Release 或手工上传）。 */
        val digest: String,
        val publishedAt: String,
    ) {
        val sizeText: String
            get() = when {
                apkSize <= 0 -> "大小未知"
                apkSize >= 1024L * 1024L -> "%.1f MB".format(apkSize / 1024f / 1024f)
                else -> "%d KB".format(apkSize / 1024)
            }

        /** GitHub 的 publishedAt 是 ISO8601 UTC，只取日期部分给界面看。 */
        val dateText: String get() = publishedAt.take(10)
    }

    /** 检查结论：四个互斥状态，界面按类型走，不解析文案。 */
    sealed interface Result {
        /** 已是最新。 */
        data class UpToDate(val current: String) : Result

        /** 有新版可装。 */
        data class Available(val current: String, val release: Release) : Result

        /** 仓库还没有任何 Release（刚重建仓库时就是这一种，属于中性事实）。 */
        data class NoRelease(val current: String) : Result

        /** 真的失败了：网络、限流、解析。文案已经是用户能读懂的句子。 */
        data class Failed(val reason: String) : Result
    }

    /**
     * 查最新 Release。挂起在主线程外跑，异常一律收敛成 [Result.Failed]。
     *
     * @param currentVersion 当前 versionName，用于比较。
     */
    suspend fun check(currentVersion: String): Result = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(API)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", userAgent(currentVersion))
            .build()

        try {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.code == 404 -> return@withContext Result.NoRelease(currentVersion)

                    resp.code == 403 || resp.code == 429 -> {
                        // 403 在 GitHub 上几乎都是未登录限流（60/h）。说清楚，别让用户去查自己 WiFi。
                        val remaining = resp.header("X-RateLimit-Remaining")
                        return@withContext Result.Failed(
                            if (remaining == "0") "查询次数已达上限（GitHub 匿名接口每小时 60 次），过一会儿再试"
                            else "GitHub 拒绝了本次请求（HTTP 403），稍后再试",
                        )
                    }

                    !resp.isSuccessful -> return@withContext Result.Failed("GitHub 返回 HTTP ${resp.code}")

                    else -> {
                        val release = runCatching { parse(body) }.getOrNull()
                            ?: return@withContext Result.Failed("发布信息格式无法识别")
                        if (compareVersion(release.version, currentVersion) > 0) {
                            Result.Available(currentVersion, release)
                        } else {
                            Result.UpToDate(currentVersion)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Result.Failed(
                when (t) {
                    is java.net.UnknownHostException -> "网络不可用（连不上 GitHub）"
                    is java.net.SocketTimeoutException -> "连接超时，检查网络后重试"
                    else -> "检查失败：${t.javaClass.simpleName}"
                },
            )
        }
    }

    /**
     * 下载 APK 到 cacheDir。
     *
     * @param onProgress 0..100；-1 表示服务器没给 Content-Length。
     * @return 落盘文件；摘要不匹配时抛异常并删掉半成品。
     */
    suspend fun download(
        ctx: Context,
        release: Release,
        onProgress: (Int) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        require(release.apkUrl.isNotBlank()) { "这条发布没有可下载的 APK" }
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        // 先删旧的：同名残包会导致"下载完成但装的是上一版"
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val out = File(dir, release.apkName.ifBlank { "seltran-update.apk" })

        val req = Request.Builder()
            .url(release.apkUrl)
            .header("User-Agent", userAgent(release.version))
            .header("Accept", "application/octet-stream")
            .build()

        var written = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("下载失败：HTTP ${resp.code}")
            val bodyStream = resp.body?.byteStream() ?: throw IllegalStateException("下载失败：没有响应体")
            val total = resp.body?.contentLength() ?: -1L
            out.outputStream().use { fos ->
                val buf = ByteArray(64 * 1024)
                var lastPercent = -1
                while (true) {
                    val n = bodyStream.read(buf)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    written += n
                    val pct = if (total > 0) ((written * 100) / total).toInt() else -1
                    if (pct != lastPercent) {
                        lastPercent = pct
                        onProgress(pct)
                    }
                }
            }
        }
        onProgress(100)

        if (release.apkSize > 0 && written != release.apkSize) {
            out.delete()
            throw IllegalStateException("下载不完整：$written / ${release.apkSize} 字节")
        }
        val expected = release.digest.removePrefix("sha256:").trim()
        if (expected.isNotEmpty()) {
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expected, ignoreCase = true)) {
                out.delete()
                throw IllegalStateException("校验失败：文件被篡改或下载损坏")
            }
        }
        out
    }

    /**
     * 语义化版本比较：`1.9.82` vs `1.10.0`。
     *
     * 只比数字段，忽略 `v` 前缀与 `-beta` 这类预发布后缀（预发布不往正式版推）。
     * 返回 >0 表示 [a] 更新。
     */
    fun compareVersion(a: String, b: String): Int {
        fun parts(s: String): List<Int> =
            s.trim().removePrefix("v").removePrefix("V")
                .substringBefore('-').substringBefore('+')
                .split('.')
                .map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x - y
        }
        return 0
    }

    /** 解析 GitHub release JSON。字段缺失一律当空，不让解析失败毁掉整次检查。 */
    private fun parse(body: String): Release {
        val root = Json.parseToJsonElement(body).jsonObject
        fun JsonObject.str(k: String): String = this[k]?.jsonPrimitive?.content.orEmpty()

        val tag = root.str("tag_name")
        val assets = root["assets"]?.jsonArray ?: kotlinx.serialization.json.JsonArray(emptyList())
        // 优先选名字里带 release 的 APK；只有一个 apk 时就是它
        val apkAsset = assets.map { it.jsonObject }
            .filter { it.str("name").endsWith(".apk", ignoreCase = true) }
            .sortedByDescending { if (it.str("name").contains("release", true)) 1 else 0 }
            .firstOrNull()

        return Release(
            version = tag.removePrefix("v").removePrefix("V"),
            tag = tag,
            notes = root.str("body"),
            pageUrl = root.str("html_url"),
            apkUrl = apkAsset?.str("browser_download_url").orEmpty(),
            apkName = apkAsset?.str("name").orEmpty(),
            apkSize = apkAsset?.str("size")?.toLongOrNull() ?: 0L,
            digest = apkAsset?.str("digest").orEmpty(),
            publishedAt = root.str("published_at"),
        )
    }
}
