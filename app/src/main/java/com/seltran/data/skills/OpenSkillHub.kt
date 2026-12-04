package com.seltran.data.skills

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * ★ 开源技能市场（Open Skill Hub）★（忠实移植自 开源上游 的 ClusterOpenSkillHub.kt）
 *
 * 技能全部来自开源社区 / 本地导入，App 不随包附带任何技能。
 *
 * ## 数据来源（全部实测存在）
 * - `anthropics/skills`：`skills/<name>/SKILL.md`
 * - `obra/superpowers`：`skills/<name>/SKILL.md`
 * - `ComposioHQ/awesome-claude-skills`：根目录 + `document-skills/`
 *
 * 它们的 front-matter（`--- / name: / description: / ---`）与 [SkillStore.parseSkillMd]
 * **完全兼容**，所以拉下来即可直接落库，无需转换层。
 *
 * ## 为什么走 GitHub API 而不是 raw.githubusercontent.com
 * 实测 raw 域在部分网络下返回空体，而 `api.github.com/repos/{o}/{r}/contents/{path}`
 * 稳定返回 JSON（含 base64 `content`）→ 统一走 contents API（匿名有配额）。
 *
 * ## 诚实性铁律
 * 网络失败/限流/技能不存在，一律返回**明确中文原因**，
 * 绝不返回空列表让上层误判成「开源社区没有这个技能」。
 */
object OpenSkillHub {

    private const val TAG = "OpenSkillHub"

    /** 单个 SKILL.md 正文上限（GitHub contents API 对 >1MB 文件不返回 content）。 */
    private const val MAX_MD_CHARS = 120_000

    private const val API_BASE = "https://api.github.com"

    /**
     * 开源技能源目录。[path] 是**相对仓库根的目录**，列目录与拼 SKILL.md 路径都用它。
     * 🔴 [path] 为空（仓库根）时**不能**拼出 `contents//` —— 实测 GitHub 对双斜杠
     * 返回 302 跳转丢掉 `?ref=`，所以这里对空 path 单独处理。
     */
    data class Source(
        val id: String,
        val label: String,
        val owner: String,
        val repo: String,
        val ref: String,
        val path: String,
        val note: String,
    ) {
        val slug: String get() = "$owner/$repo"

        fun contentsApiPath(): String {
            val p = path.trim('/')
            return if (p.isEmpty()) "/repos/$owner/$repo/contents?ref=$ref"
            else "/repos/$owner/$repo/contents/$p?ref=$ref"
        }

        /** 该源下某个技能目录的 SKILL.md API 路径。 */
        fun skillMdApiPath(dir: String): String {
            val p = path.trim('/')
            val base = if (p.isEmpty()) "/repos/$owner/$repo/contents" else "/repos/$owner/$repo/contents/$p"
            return "$base/$dir/SKILL.md?ref=$ref"
        }
    }

    /** 内置开源源（实测存在的四个）。 */
    val SOURCES: List<Source> = listOf(
        Source(
            id = "anthropics-skills",
            label = "Anthropic 官方技能集",
            owner = "anthropics", repo = "skills", ref = "main", path = "skills",
            note = "官方出品：前端设计、文档（docx/pptx/xlsx/pdf）、品牌规范、算法艺术、网页工件构建等",
        ),
        Source(
            id = "obra-superpowers",
            label = "Superpowers 技能集",
            owner = "obra", repo = "superpowers", ref = "main", path = "skills",
            note = "工程方法论：头脑风暴、写计划、TDD、系统化调试、代码评审、子智能体编排等",
        ),
        Source(
            id = "composio-awesome",
            label = "Composio 技能集",
            // 🔴 实测该仓默认分支是 master 不是 main（写 main 会 404）
            owner = "ComposioHQ", repo = "awesome-claude-skills", ref = "master", path = "",
            note = "内容写作、竞品广告拆解、图片增强、发票/档案整理、简历生成等",
        ),
        Source(
            id = "composio-docs",
            label = "Composio 文档技能集",
            owner = "ComposioHQ", repo = "awesome-claude-skills", ref = "master", path = "document-skills",
            note = "文档四件套的独立镜像（docx / pdf / pptx / xlsx），适合文档与办公类任务",
        ),
    )

    fun sourceById(id: String): Source? = SOURCES.firstOrNull { it.id == id }

    /** 远端技能目录里的一项（尚未安装到本地）。 */
    data class RemoteEntry(
        val sourceId: String,
        val dir: String,
        val name: String,
        val description: String,
    ) {
        /** 唯一键：`源/目录`，用于本地「已安装」判定。 */
        val key: String get() = "$sourceId/$dir"
    }

    // ——————————————————————— 列目录 ———————————————————————

    /** 列出某个开源源下的全部技能。失败时返回 Result.failure，错误消息直接给人看。 */
    suspend fun listSource(context: Context, sourceId: String): Result<List<RemoteEntry>> =
        withContext(Dispatchers.IO) {
            val src = sourceById(sourceId)
                ?: return@withContext Result.failure(
                    IllegalArgumentException(
                        "没有这个开源源：$sourceId。现有源：" + SOURCES.joinToString(", ") { it.id }
                    )
                )
            val (code, body) = githubGet(src.contentsApiPath())
            if (code != 200) {
                return@withContext Result.failure(
                    IllegalStateException("读取 ${src.slug} 失败（HTTP $code）：${apiErrorOf(body)}")
                )
            }
            val arr = runCatching { org.json.JSONArray(body) }.getOrNull()
                ?: return@withContext Result.failure(
                    IllegalStateException("GitHub 返回的不是目录列表（可能被限流）：${body.take(160)}")
                )
            val out = mutableListOf<RemoteEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("type") != "dir") continue
                val dir = o.optString("name").trim()
                if (dir.isEmpty() || dir.startsWith(".")) continue
                out.add(RemoteEntry(src.id, dir, dir, ""))
            }
            Result.success(out)
        }

    /**
     * 在所有开源源里按关键词搜技能名。
     * 只匹配**目录名**（不逐个下载正文，否则 60+ 次请求既慢又耗配额）。
     */
    suspend fun searchAll(context: Context, query: String, limitPerSource: Int = 60): List<RemoteEntry> {
        val q = query.trim().lowercase()
        val out = mutableListOf<RemoteEntry>()
        SOURCES.forEach { src ->
            val r = listSource(context, src.id).getOrNull() ?: return@forEach
            val hit = if (q.isEmpty()) r else r.filter {
                it.dir.lowercase().contains(q) || it.name.lowercase().contains(q)
            }
            out += hit.take(limitPerSource)
        }
        return out
    }

    // ——————————————————————— 拉取与安装 ———————————————————————

    /**
     * 拉某个技能的 SKILL.md 原文。
     * 走 contents API 的 base64 `content` 字段（不用 raw 域）。
     * 超过 1MB 的文件 GitHub 只会给 `download_url` 不给 `content` → 明确报错。
     */
    suspend fun fetchSkillMd(sourceId: String, dir: String): Result<String> =
        withContext(Dispatchers.IO) {
            val src = sourceById(sourceId)
                ?: return@withContext Result.failure(IllegalArgumentException("没有这个开源源：$sourceId"))
            val path = src.skillMdApiPath(dir)
            val (code, body) = githubGet(path)
            if (code != 200) {
                return@withContext Result.failure(
                    IllegalStateException("拉取 ${src.slug}/$dir 失败（HTTP $code）：${apiErrorOf(body)}")
                )
            }
            val o = runCatching { JSONObject(body) }.getOrNull()
                ?: return@withContext Result.failure(IllegalStateException("响应不是 JSON：${body.take(160)}"))
            val b64 = o.optString("content", "").replace("\n", "").trim()
            if (b64.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("该 SKILL.md 没返回正文（文件可能超过 1MB，GitHub contents API 不给 content 字段）")
                )
            }
            val md = runCatching { String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
                ?: return@withContext Result.failure(IllegalStateException("base64 解码失败"))
            if (md.isBlank()) return@withContext Result.failure(IllegalStateException("技能正文为空"))
            if (md.length > MAX_MD_CHARS) {
                return@withContext Result.failure(
                    IllegalStateException("技能正文 ${md.length} 字，超过 $MAX_MD_CHARS 上限")
                )
            }
            Result.success(md)
        }

    /**
     * 从开源源安装一个技能进本地技能库。
     * id 用 `cluster_gh_<sha1(sourceId/dir)>` **稳定**，重复安装是覆盖而非堆副本。
     * @return Pair(技能, 是否为覆盖已存在)
     */
    suspend fun install(
        context: Context,
        sourceId: String,
        dir: String,
        descriptionHint: String = "",
    ): Result<Pair<SeltranSkill, Boolean>> = withContext(Dispatchers.IO) {
        val src = sourceById(sourceId)
            ?: return@withContext Result.failure(IllegalArgumentException("没有这个开源源：$sourceId"))
        val md = fetchSkillMd(sourceId, dir).getOrElse { return@withContext Result.failure(it) }
        val parsed = SkillStore.parseSkillMd(md).firstOrNull()
            ?: return@withContext Result.failure(IllegalStateException("SKILL.md 解析不出技能（缺 name front-matter？）"))
        val key = "${src.id}/$dir"
        val id = "cluster_gh_" + SeltranSkill.sha1hex(key).take(12)
        val existing = SkillStore.load(context).firstOrNull { it.id == id || (it.name == parsed.name && it.id.startsWith("cluster_gh_")) }
        val skill = parsed.copy(
            id = existing?.id ?: id,
            description = parsed.description.ifBlank { descriptionHint.ifBlank { src.label } },
            suite = "general",
            signState = "unknown",
            updatedAt = System.currentTimeMillis(),
        )
        SkillStore.addOrUpdate(context, skill)
        Log.i(TAG, "已安装开源技能 ${skill.id} / ${skill.name}（覆盖=${existing != null}）")
        Result.success(skill to (existing != null))
    }

    // ══════════ 完整安装（整目录，含 references / scripts / 资源） ══════════

    /**
     * 目录名 → 本地安全目录名（防路径穿越 / 非法字符）。返回 null 表示这个目录名不可用。
     * UI 判定「是否已装」也要用同一个函数，保证两端口径一致。
     */
    fun localDirName(dir: String): String? {
        val t = dir.trim()
        if (t.isEmpty() || t == "." || t == "..") return null
        if (t.contains('/') || t.contains('\\')) return null
        val out = t.replace(Regex("[^A-Za-z0-9._\\u4e00-\\u9fa5-]"), "-")
        return out.takeIf { it.isNotBlank() }?.take(80)
    }

    /**
     * **完整**安装一个开源技能：把远端技能目录（SKILL.md + references/ + scripts/ + 资源）
     * 整目录落地到 `filesDir/skills/<dir>/`。
     *
     * 为什么不用 contents API 逐个文件下（实测结论，别再改回去）：
     * - GitHub 的**目录列表接口不返回文件内容**（实测 anthropics/skills 的 docx 目录：
     *   has_content=false），必须每个文件再单独 GET 一次；
     * - 匿名 API 配额只有 60 次/小时，一个带 scripts 的技能就要 4~10 次，
     *   装几个技能就把配额打光，用户看到的是「下载失败 / 不完整」。
     * 所以改为下 **zipball（codeload.github.com）**：一次请求拿整仓库，
     * 而且 codeload **不占 API rate limit**；再从压缩包里只解目标目录。
     *
     * 先下到 cache 临时目录，全部成功才替换目标目录 —— 失败不会留下半截技能，
     * 也不会破坏原来已装好的那份。
     *
     * @return Pair(本地目录名, 是否覆盖了已存在的)
     */
    suspend fun installFull(
        context: Context,
        sourceId: String,
        dir: String,
    ): Result<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        val src = sourceById(sourceId)
            ?: return@withContext Result.failure(IllegalArgumentException("没有这个开源源：$sourceId"))
        val safe = localDirName(dir)
            ?: return@withContext Result.failure(IllegalArgumentException("目录名不合法：$dir"))
        val target = java.io.File(com.seltran.data.SkillManager.root(context), safe)
        val existed = target.isDirectory
        val tmp = java.io.File(context.cacheDir, "skdl_${System.currentTimeMillis()}_$safe")
        tmp.mkdirs()
        try {
            val zip = fetchRepoZip(src)
            // 仓库内的真实路径前缀用**原始**目录名（落地目录才用 safe）
            val prefix = listOf(src.path.trim('/'), dir.trim())
                .filter { it.isNotEmpty() }.joinToString("/")
            val canonicalTmp = tmp.canonicalPath
            var count = 0
            var bytes = 0L
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(zip)).use { zin ->
                var e = zin.nextEntry
                while (e != null) {
                    val raw = e.name.replace('\\', '/')
                    if (!e.isDirectory && !raw.startsWith("/") && !raw.contains("..")) {
                        // zipball 顶层是 <repo>-<ref>/，先剥掉再比目标前缀
                        val rel = raw.removePrefix(raw.substringBefore('/') + "/")
                        if (rel.startsWith("$prefix/")) {
                            val outRel = rel.removePrefix("$prefix/")
                            if (outRel.isNotBlank()) {
                                val out = java.io.File(tmp, outRel)
                                if (out.canonicalPath.startsWith(canonicalTmp)) {
                                    out.parentFile?.mkdirs()
                                    val data = zin.readBytes()
                                    out.writeBytes(data)
                                    count++
                                    bytes += data.size
                                }
                            }
                        }
                    }
                    zin.closeEntry()
                    e = zin.nextEntry
                }
            }
            if (count == 0) {
                return@withContext Result.failure(
                    IllegalStateException("仓库里没有 $prefix/ 这个目录（源可能改名或调整了结构）")
                )
            }
            val mdFile = java.io.File(tmp, "SKILL.md")
            if (!mdFile.isFile) {
                return@withContext Result.failure(
                    IllegalStateException("目录里没有 SKILL.md，不是标准技能目录")
                )
            }
            if (mdFile.readText(Charsets.UTF_8).isBlank()) {
                return@withContext Result.failure(IllegalStateException("SKILL.md 是空文件"))
            }
            // 全部拿到手才替换（整个换掉，避免残留上一次的旧文件）
            if (target.exists()) target.deleteRecursively()
            target.mkdirs()
            tmp.copyRecursively(target, overwrite = true)
            Log.i(TAG, "完整安装 $sourceId/$dir -> ${target.absolutePath}（$count 个文件 / $bytes 字节）")
            Result.success(safe to existed)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { tmp.deleteRecursively() }
        }
    }

    /** 下整个仓库的 zipball（codeload 域名，不计入 GitHub API 配额）。 */
    private fun fetchRepoZip(src: Source): ByteArray {
        val url = "https://codeload.github.com/${src.owner}/${src.repo}/zip/refs/heads/${src.ref}"
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
        }
        if (conn.responseCode !in 200..299) {
            throw java.io.IOException("下载 ${src.slug} 压缩包失败 HTTP ${conn.responseCode}")
        }
        val len = conn.contentLengthLong
        if (len > 120L * 1024 * 1024) {
            throw java.io.IOException("仓库压缩包过大（${len / 1048576} MB），已放弃")
        }
        return conn.inputStream.use { it.readBytes() }
    }

    /** 本地已安装的开源技能（按 `cluster_gh_` 前缀判定）。 */
    fun installedOpenSkills(context: Context): List<SeltranSkill> =
        SkillStore.load(context).filter { it.id.startsWith("cluster_gh_") }

    /** 某个远端条目是否已装进本地库。 */
    fun isInstalled(context: Context, e: RemoteEntry): Boolean =
        installedOpenSkills(context).any { it.id == "cluster_gh_" + SeltranSkill.sha1hex(e.key).take(12) }

    // ——————————————————————— 底层 ———————————————————————

    /**
     * GitHub contents API GET（匿名；未配 token 也可用，配额有限）。
     * 禁用 keep-alive（代理/镜像会在复用连接时提前截断响应）。
     */
    private fun githubGet(path: String): Pair<Int, String> = try {
        val url = API_BASE + path
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "Seltran")
        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        conn.setRequestProperty("Connection", "close")
        conn.connectTimeout = 15000
        conn.readTimeout = 25000
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        code to text
    } catch (e: Exception) {
        Log.w(TAG, "githubGet 失败: $path -> ${e.message}")
        -1 to (e.message ?: "网络异常")
    }

    /** 把 GitHub 的 JSON 错误体翻成人话。 */
    private fun apiErrorOf(body: String): String {
        val msg = runCatching { JSONObject(body).optString("message") }.getOrNull()
        return when {
            !msg.isNullOrBlank() -> msg
            body.isBlank() -> "无响应体（网络不通或域名不可达）"
            else -> body.take(160)
        }
    }
}
