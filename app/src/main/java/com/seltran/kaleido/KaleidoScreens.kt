package com.seltran.kaleido

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.auto.ui.AutoCard
import com.seltran.auto.ui.AutoChip
import com.seltran.auto.ui.AutoEmpty
import com.seltran.auto.ui.AutoGhostBtn
import com.seltran.auto.ui.AutoIconBtn
import com.seltran.auto.ui.AutoLabel
import com.seltran.auto.ui.AutoMainBtn
import com.seltran.auto.ui.AutoMeta
import com.seltran.kaleidobox.android.KaleidoBoxHost
import com.seltran.kaleidobox.android.ui.KaleidoCompose
import com.seltran.kaleidobox.core.registry.PackageRecord
import com.seltran.kaleidobox.samples.KaleidoCatalog
import com.seltran.kaleidobox.core.ui.UiAction
import com.seltran.kaleidobox.core.util.Json
import com.seltran.ui.theme.Accent
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Line
import com.seltran.ui.theme.OnAccent
import com.seltran.ui.theme.Paper
import com.seltran.ui.theme.Paper2
import com.seltran.ui.theme.Paper3
import com.seltran.ui.theme.TintErr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 工具包运行器（KaleidoBox）—— Seltran 侧的界面。
 * 三件事都在这一页里闭环：
 *   1. **运行器状态**：JVM/Dex 引擎、已装包数、可调用单元数（AI 走同一个运行期）；
 *   2. **已装工具包**：点开就是"一个 App"的全屏界面（插件自己的 UI 树），可卸载；
 *   3. **工具包目录**：内置可一键装入（APK 逆向 /
 *      世界书）。
 * 视觉上刻意跟「定时任务 / 工作流」两页同一套语言：纸面卡片 + 细描边 + 深色主按钮，
 * 插件内部由 KaleidoCompose 渲染 UI 树，配色在这里通过 [KaleidoScheme] 一次性对齐
 * Seltran 的纸/墨系，模块本身不认识 Seltran 的颜色 token。
 */
@Composable
fun KaleidoHomeScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var installed by remember { mutableStateOf(listOf<PackageRecord>()) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var openPkg by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var unitCount by remember { mutableStateOf(0) }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val ok = KaleidoBoot.ensure(context)
        val pkgs = if (ok) runCatching { KaleidoBoxHost.get().runtime.installedPackages() }
            .getOrElse { emptyList() } else emptyList()
        val units = if (ok) runCatching { KaleidoBoxHost.get().runtime.toolSchemas() }
            .getOrElse { emptyList() }?.size ?: 0 else 0
        withContext(Dispatchers.Main) {
            ready = ok
            installed = pkgs
            unitCount = units
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { refresh() }

    // 全屏插件界面：压在本页之上（同一路由内切换，返回先回列表）
    val pkgNow = openPkg
    BackHandler(enabled = true) {
        if (pkgNow != null) openPkg = null else onClose()
    }

    if (pkgNow != null) {
        KaleidoPluginScreen(
            pkgId = pkgNow,
            onBack = { openPkg = null },
        )
        return
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoIconBtn(Icons.Rounded.ArrowBack, "返回", size = 34.dp) { onClose() }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text("工具箱", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text(
                    "工具包运行器 · 装进来的工具包，对话里也能调",
                    fontSize = 11.sp,
                    color = Ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AutoIconBtn(
                Icons.Rounded.Refresh, "刷新", size = 34.dp,
                enabled = !busy,
            ) { scope.launch { busy = true; refresh(); busy = false } }
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ── 运行器状态 ──
            item {
                AutoCard(Modifier.padding(top = 2.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(8.dp).clip(RoundedCornerShape(4.dp))
                                    .background(if (ready) Color(0xFF3F9D66) else Ink4),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (ready) "运行器就绪" else "运行器未就绪",
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                            )
                            Spacer(Modifier.weight(1f))
                            if (busy) CircularProgressIndicator(
                                Modifier.size(13.dp), strokeWidth = 1.6.dp, color = Ink3,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        AutoMeta(
                            "引擎 进程内 JVM/Dex ｜ 已装 ${installed.size} 个工具包 ｜ " +
                                "可调用单元 $unitCount",
                        )
                        AutoMeta(
                            "工具包里的能力会作为 AI 工具自动暴露（工具名 = 包单元名）；" +
                                "插件里的「AI 助手」用的就是你对话页配的同一个模型。",
                            Modifier.padding(top = 4.dp), color = Ink4,
                        )
                    }
                }
            }
            if (note.isNotBlank()) {
                item { AutoMeta(note, Modifier.padding(horizontal = 4.dp), color = Ink2) }
            }

            // ── 已装工具包 ──
            item {
                AutoLabel("已安装", Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp))
            }
            if (installed.isEmpty()) {
                item {
                    AutoEmpty(
                        Icons.Rounded.Widgets,
                        if (ready) "还没有工具包" else "运行器没起来",
                        if (ready) "从下面的目录里装一个；装好就能打开用，也能让 AI 直接调"
                        else "初始化异常，点右上角刷新重试一次",
                    )
                }
            } else {
                items(installed, key = { it.id }) { rec ->
                    InstalledCard(
                        rec = rec,
                        busy = busy,
                        onOpen = { openPkg = rec.id },
                        onUninstall = {
                            scope.launch {
                                busy = true
                                val out = withContext(Dispatchers.IO) {
                                    runCatching { KaleidoBoxHost.get().runtime.uninstall(rec.id) }
                                }
                                note = if (out.isSuccess) "已卸载 ${rec.id}" else "卸载失败：${out.exceptionOrNull()?.message}"
                                refresh()
                                busy = false
                            }
                        },
                    )
                }
            }

            // ── 目录 ──
            item {
                AutoLabel("工具包目录", Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp))
            }
            val entryIds = installed.map { it.id }.toSet()
            items(KaleidoCatalog.entries, key = { "cat_" + it.id }) { entry ->
                AutoCard {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                entry.displayName,
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            AutoChip(entry.kindLabel, selected = false, onClick = {})
                        }
                        AutoMeta(entry.descZh, Modifier.padding(top = 5.dp), color = Ink3)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (entry.id in entryIds) {
                                AutoGhostBtn("已安装") {}
                                AutoMainBtn("打开") { openPkg = entry.id }
                            } else {
                                AutoMainBtn(if (busy) "安装中…" else "安装", enabled = !busy) {
                                    scope.launch {
                                        busy = true
                                        val out = withContext(Dispatchers.IO) {
                                            runCatching {
                                                com.seltran.kaleidobox.android.KaleidoBoxBridge
                                                    .installCatalogEntry(context, entry.id)
                                            }
                                        }
                                        val kv = out.getOrNull()
                                        note = when {
                                            out.isFailure -> "安装失败：${out.exceptionOrNull()?.message}"
                                            kv == null -> "安装失败（无返回）"
                                            kv is com.seltran.kaleidobox.core.model.KValue.Obj &&
                                                kv.value["ok"]?.asBoolOr() == true ->
                                                "已装 ${entry.displayName}"
                                            else -> "安装失败：${kv.asString().take(180)}"
                                        }
                                        refresh()
                                        busy = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledCard(
    rec: PackageRecord,
    busy: Boolean,
    onOpen: () -> Unit,
    onUninstall: () -> Unit,
) {
    val m = rec.manifest
    val title = pickTitle(m.name, rec.id)
    val surfaces = m.ui.size
    AutoCard {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text("v${m.version}", fontSize = 11.sp, color = Ink4)
            }
            AutoMeta(
                buildString {
                    append("单元 ${m.units.size}")
                    if (surfaces > 0) append(" ｜ 界面 $surfaces 个")
                    append(" ｜ ${sourceLabel(rec)}")
                },
                Modifier.padding(top = 4.dp), color = Ink3,
            )
            val units = m.units.take(3).joinToString("、") { it.name }
            if (units.isNotBlank()) {
                AutoMeta(
                    units + if (m.units.size > 3) " 等" else "",
                    Modifier.padding(top = 3.dp), color = Ink4,
                )
            }
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (surfaces > 0) {
                    AutoMainBtn("打开") { onOpen() }
                } else {
                    AutoMeta("这个包没有界面，只能用它的单元（对话里让 AI 调）", color = Ink4)
                }
                AutoIconBtn(
                    Icons.Rounded.Delete, "卸载", size = 32.dp,
                    tint = Ink4, enabled = !busy, onClick = onUninstall,
                )
            }
        }
    }
}

/** 全屏承载某个工具包的 UI 表面（插件 = 一个 App）。 */
@Composable
fun KaleidoPluginScreen(
    pkgId: String,
    initialSurface: String? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 初始化与渲染都必须离开主线程：renderSurface 执行的是插件自己的代码
    // （可能读盘、调宿主能力、跑几十毫秒），在组合期同步调用会直接卡住 UI。
    // 同时异常不能再被 getOrNull() 吞掉 —— 以前任何渲染异常都只显示
    // "这个工具包没有可显示的界面"，用户根本看不到真实原因。
    var runtime by remember(pkgId) {
        mutableStateOf<com.seltran.kaleidobox.core.KaleidoRuntime?>(null)
    }
    var manifest by remember(pkgId) {
        mutableStateOf<com.seltran.kaleidobox.core.model.KaleidoManifest?>(null)
    }
    var bootError by remember(pkgId) { mutableStateOf("") }
    var renderError by remember(pkgId) { mutableStateOf("") }
    var surfaceId by remember(pkgId) { mutableStateOf(initialSurface) }
    var uiState by remember(pkgId) { mutableStateOf<Map<String, Any?>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var note by remember(pkgId) { mutableStateOf("") }
    var retry by remember(pkgId) { mutableStateOf(0) }

    // -- 通用「插件要一个文件」通道 --
    // 插件没有 Activity，开不了系统文件选择器；运行器的动作回调也不能同步等结果（会 ANR）。
    // 约定：插件在返回的状态里写 `needFile = "json@<唯一令牌>"`，运行器看到就开选择器，
    // 读成文本后以 `filePicked` 动作把内容回灌给插件。令牌每次请求都不一样，
    // 所以「用户取消了」不会变成死循环重开，而再点一次导入又能重新拉起。
    var pickHandled by remember(pkgId) { mutableStateOf("") }

    // 所有动作（节点点击 / 选完文件回灌）都走这一条：串行、失败给原因、结果写回 uiState。
    val applyAction: (com.seltran.kaleidobox.core.ui.UiAction) -> Unit = { act ->
        if (!busy) {
            busy = true
            scope.launch {
                val out = withContext(Dispatchers.IO) {
                    runCatching { runtime?.dispatchUiAction(pkgId, act) }
                }
                val ns = out.getOrNull()
                    ?.let { Json.fromK(it) as? Map<*, *> }
                    ?.mapKeys { it.key.toString() }
                withContext(Dispatchers.Main) {
                    if (ns != null) {
                        uiState = ns
                        note = ""
                    } else {
                        // 插件的 onAction 出错时以前是"点了没反应"，现在把原因摆出来
                        val why = out.exceptionOrNull()?.message
                            ?: (out.getOrNull()?.asString()?.take(200) ?: "无返回")
                        note = "操作失败：" + why
                    }
                    busy = false
                }
            }
        }
    }

    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            note = "没有选择文件"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: ByteArray(0)
                    val name = runCatching {
                        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (i >= 0 && c.moveToFirst()) c.getString(i) else ""
                        }
                    }.getOrNull().orEmpty()
                    name to bytes
                }.getOrElse { "" to ByteArray(0) }
            }
            val name = loaded.first
            val bytes = loaded.second
            busy = false
            if (bytes.isEmpty()) {
                note = "读不到文件内容（可能不是文本文件，或没有读取权限）"
            } else if (bytes.size > 4 * 1024 * 1024) {
                note = "文件太大（超过 4MB），请选小一点的文本 / JSON"
            } else {
                applyAction(
                    com.seltran.kaleidobox.core.ui.UiAction(
                        surfaceId = surfaceId ?: "",
                        nodeId = "external",
                        actionId = "filePicked",
                        payload = mapOf("value" to String(bytes, Charsets.UTF_8), "name" to name),
                        // 状态必须带回去：不带的话插件拿到的是空 state，页签/搜索词会被重置
                        state = uiState,
                    ),
                )
            }
        }
    }

    // 插件请求文件 -> 按 needFile 里的类型拉起选择器（令牌去重，避免重复弹）
    val needFile = (uiState["needFile"] as? String).orEmpty()
    LaunchedEffect(needFile) {
        if (needFile.isBlank()) {
            pickHandled = ""
            return@LaunchedEffect
        }
        if (pickHandled == needFile) return@LaunchedEffect
        pickHandled = needFile
        val kind = needFile.substringBefore('@')
        val mimes = when (kind) {
            "json" -> arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")
            "image" -> arrayOf("image/*")
            else -> arrayOf("text/plain", "application/json", "application/octet-stream", "*/*")
        }
        runCatching { pickFile.launch(mimes) }.onFailure { note = "打不开文件选择器：" + (it.message ?: "") }
    }

    LaunchedEffect(pkgId, retry) {
        val boot = withContext(Dispatchers.IO) {
            runCatching {
                KaleidoBoot.ensure(context)
                val rt = KaleidoBoxHost.get().runtime
                val m = rt.installedPackages().firstOrNull { it.id == pkgId }?.manifest
                rt to m
            }
        }
        boot.onSuccess { pair ->
            runtime = pair.first
            manifest = pair.second
            bootError = if (pair.second == null) "这个工具包不在已安装列表里（可能已被卸载）" else ""
            if (surfaceId == null) surfaceId = pair.second?.ui?.firstOrNull()?.id
        }.onFailure {
            bootError = it.message ?: it.javaClass.simpleName
        }
    }

    val surfaces = manifest?.ui ?: emptyList()
    val sid = surfaceId

    // 渲染：只依赖 (runtime, 表面, 状态)，任何一个变了就重算 —— 每次都在 IO 上
    val rendered by produceState<Pair<com.seltran.kaleidobox.core.ui.UiNode?, String>>(
        initialValue = Pair(null as com.seltran.kaleidobox.core.ui.UiNode?, ""),
        runtime, sid, uiState,
    ) {
        val rt = runtime
        val s = sid
        if (rt == null || s == null) {
            value = Pair(null, "")
            return@produceState
        }
        val out = withContext(Dispatchers.IO) { runCatching { rt.renderSurface(pkgId, s, uiState) } }
        value = out.fold(
            onSuccess = { Pair(it, "") },
            onFailure = { Pair(null, it.message ?: it.javaClass.simpleName) },
        )
    }
    val node = rendered.first
    renderError = rendered.second

    BackHandler { onBack() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoIconBtn(Icons.Rounded.ArrowBack, "返回", size = 34.dp) { onBack() }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    pickTitle(manifest?.name, pkgId),
                    fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildString {
                        append(pkgId)
                        manifest?.let { append(" ｜ v${it.version}") }
                    },
                    fontSize = 11.sp, color = Ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.width(34.dp))
        }

        // 多表面：横排胶囊切换（与工作流/定时的胶囊同一套样式）
        if (surfaces.size > 1) {
            LazyRow(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(surfaces, key = { it.id }) { s ->
                    AutoChip(
                        pickTitle(s.title, s.id),
                        selected = s.id == surfaceId,
                        onClick = {
                            if (s.id != surfaceId) {
                                surfaceId = s.id
                                uiState = emptyMap()
                            }
                        },
                    )
                }
            }
        }

        Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 14.dp)) {
            when {
                runtime == null && bootError.isBlank() -> CenterHint("正在启动运行器…", null)
                runtime == null -> CenterHint(
                    "运行器没起来",
                    bootError + "\n可以点下面的重试；仍然失败就返回再进一次",
                    retryLabel = "重试",
                    onRetry = { retry++ },
                )
                node == null && (renderError.isNotBlank() || bootError.isNotBlank()) -> CenterHint(
                    "界面渲染失败",
                    (if (bootError.isBlank()) renderError else bootError).take(600),
                    retryLabel = "重试",
                    onRetry = { retry++ },
                )
                node == null -> CenterHint(
                    "这个工具包没有可显示的界面",
                    "它的能力仍然可用：在对话里让 AI 调用它的单元（工具名 = 单元名）",
                )
                // 🔴 白屏真因（v1.9.72 修）：以前这里无条件套了一层 `verticalScroll`，
                //    于是插件根节点的约束高度变成**不定**（Infinity）。内置包（APK 逆向 / 世界书）
                //    的根布局是「Column(fillMaxSize) + Scroll(weight=1f)」——
                //    Compose 在不定高约束下给 weight 分配 0 高度，整棵树塌成 0 → 打开一片白。
                //    现在：插件自己带竖向滚动就给它**确定高度**（填满剩余空间，让它自己滚）；
                //    不带滚动的老插件才由宿主套滚动（约束仍有界，weight 不会再塌）。
                else -> Column(
                    Modifier.fillMaxSize()
                        .then(
                            if (node != null && node.hasOwnVScroll()) Modifier
                            else Modifier.verticalScroll(rememberScrollState())
                        )
                        .padding(bottom = 24.dp),
                ) {
                    // 插件 UI 树由 KaleidoCompose 渲染：配色在这里一次性对齐 Seltran 纸墨系，
                    // 模块本身不依赖 Seltran 的颜色 token（可单独复用）。
                    MaterialTheme(colorScheme = KaleidoScheme) {
                        KaleidoCompose.Render(
                            node = node,
                            state = uiState,
                            surfaceId = sid ?: "",
                            onAction = applyAction,
                        )
                    }
                    if (busy) {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                Modifier.size(12.dp), strokeWidth = 1.4.dp, color = Ink3,
                            )
                            Spacer(Modifier.width(6.dp))
                            AutoMeta("执行中…", color = Ink4)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 插件树里是否**自己带竖向滚动**。
 * 有的话宿主就不能再套 `verticalScroll`：一层不定高约束会让插件内部的 `weight(1f)`
 * 分到 0 高度（Compose 的硬规则），整棵树渲染成空气 —— 内置包白屏就是这么来的。
 */
private fun com.seltran.kaleidobox.core.ui.UiNode.hasOwnVScroll(): Boolean {
    if (this is com.seltran.kaleidobox.core.ui.UiNode.Scroll && vertical) return true
    if (this is com.seltran.kaleidobox.core.ui.UiNode.Lazy && vertical) return true
    return children().any { it.hasOwnVScroll() }
}

@Composable
private fun CenterHint(
    title: String,
    sub: String?,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, fontSize = 14.sp, color = Ink2, fontWeight = FontWeight.Medium)
        if (sub != null) {
            Spacer(Modifier.height(6.dp))
            Text(sub, fontSize = 11.5.sp, color = Ink4, lineHeight = 17.sp)
        }
        if (retryLabel != null && onRetry != null) {
            Spacer(Modifier.height(12.dp))
            AutoGhostBtn(retryLabel, onClick = onRetry)
        }
    }
}

/**
 * 插件 UI 树的配色：把 MaterialTheme 的 colorScheme 换成 Seltran 的纸/墨/描边。
 * 为什么要这一层：KaleidoBox 的渲染器（模块内）只认 MaterialTheme 语义色 ——
 * 这样它既能独立复用，又能被宿主"一键换皮"。插件里那些 `surface` / `primary` /
 * `outline` 用法，落在这套色板上就是 Seltran 卡片的样子。
 */
private val KaleidoScheme = lightColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    primaryContainer = AccentSoft,
    onPrimaryContainer = AccentInk,
    secondary = Ink2,
    onSecondary = OnAccent,
    // 🔴 secondaryContainer 以前没写 → 落到 M3 基线的淡紫 #E8DEF8。
    //    所有 TONAL 按钮（插件里绝大多数动作都是 TONAL）因此全是紫药丸。
    secondaryContainer = AccentSoft,
    onSecondaryContainer = AccentInk,
    tertiary = Ink2,
    onTertiary = OnAccent,
    tertiaryContainer = Paper2,
    onTertiaryContainer = Ink,
    background = Paper,
    onBackground = Ink,
    surface = Paper3,
    onSurface = Ink,
    surfaceVariant = Paper2,
    onSurfaceVariant = Ink2,
    outline = Ink.copy(alpha = 0.22f),
    outlineVariant = Ink.copy(alpha = 0.10f),
    error = Err,
    onError = OnAccent,
    errorContainer = TintErr,
    onErrorContainer = Err,
    inverseSurface = Ink,
    inverseOnSurface = OnAccent,
)

/** 多语言标题：按当前语言逐级回退（zh → en → 首个）。 */
private fun pickTitle(m: Map<String, String>?, fallback: String): String {
    if (m.isNullOrEmpty()) return fallback
    val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
    return m[lang] ?: m["zh"] ?: m["zh-CN"] ?: m["en"] ?: m.values.firstOrNull() ?: fallback
}

private fun sourceLabel(rec: PackageRecord): String = when (rec.source) {
    com.seltran.kaleidobox.core.registry.InstallSource.BUILTIN -> "内置"
    com.seltran.kaleidobox.core.registry.InstallSource.MARKET -> "目录装入"
    com.seltran.kaleidobox.core.registry.InstallSource.DEV_HOTRELOAD -> "开发热载"
    com.seltran.kaleidobox.core.registry.InstallSource.MIGRATED_TOOLPKG -> "旧包迁移"
    else -> "侧载"
}
