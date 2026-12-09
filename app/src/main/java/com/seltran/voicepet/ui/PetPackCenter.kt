package com.seltran.voicepet.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingDivider
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.components.SettingsPrimaryButton
import com.seltran.ui.components.SettingsSecondaryButton
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.voicepet.core.PetPack
import com.seltran.voicepet.core.PetPackAssets
import com.seltran.voicepet.core.PetPackCatalog
import com.seltran.voicepet.core.VoicePetPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 导入方式：文件选择器 / 链接下载。授权确认之后才真正发起。 */
private enum class PackImportKind { FILE, URL }

/**
 * 宠物包中心（对齐旧版 `PetSettingsScreen` 的「宠物包（形象）」一节）。
 *
 * 三块：
 *  ① 随 APK 内置的角色（一键使用 / 重新安装，附「形象来源」一行）
 *  ② 导入：从文件选 zip / 从链接下载（含可选 SHA-256 校验）
 *  ③ 已安装列表：切换、删除、展开**形象授权**
 *
 * 🔴 导入前必须先过一次「形象授权确认」：宠物包是第三方美术资源，
 * 用户得自己保证有使用权，这是我们能提供这类功能的前提。
 * 另外每个包都挂了 `attribution` 入口 —— 作者的署名与条款必须能被看到，
 * 而不是埋在 zip 里的 pet.json 里谁也看不见。
 */
@Composable
internal fun PetPackCenter(
    context: Context,
    scope: CoroutineScope,
    packDir: String?,
    onOpenLicense: () -> Unit,
) {
    var packs by remember { mutableStateOf<List<PetPack.LoadedPack>>(emptyList()) }
    var broken by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var builtins by remember { mutableStateOf<List<PetPackAssets.BuiltinEntry>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var attribution by remember { mutableStateOf<Pair<String, PetPack.Attribution>?>(null) }
    var confirmKind by remember { mutableStateOf<PackImportKind?>(null) }
    var showUrl by remember { mutableStateOf(false) }

    suspend fun rescan(): List<PetPack.LoadedPack> = withContext(Dispatchers.IO) {
        val (ok, bad) = PetPack.scan(context)
        packs = ok
        broken = bad
        ok
    }

    LaunchedEffect(Unit) {
        builtins = withContext(Dispatchers.IO) {
            runCatching { PetPackAssets.builtinCatalog(context) }.getOrDefault(emptyList())
        }
        rescan()
    }

    /** 安装 → 重新扫描 → 切到新包 → 给一句结果。任一步失败都如实说原因。 */
    fun install(busyText: String, block: () -> String) {
        if (busy != null) return
        busy = busyText
        status = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block() } }
            val list = rescan()
            r.onSuccess { dir ->
                VoicePetPrefs.setPackDir(context, dir)
                val name = list.firstOrNull { it.dirName == dir }?.manifest?.displayName ?: dir
                status = "已安装并启用「$name」"
            }.onFailure {
                status = "失败：${it.message ?: it.javaClass.simpleName}"
            }
            busy = null
        }
    }

    val zipPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        install("正在导入宠物包…") { PetPackCatalog.installFromUri(context, uri) }
    }

    // ① 内置角色
    SettingsCard {
        if (builtins.isEmpty()) {
            Text(
                "内置角色包读取失败（assets/pets 为空或 pet.json 损坏）。",
                fontSize = 12.sp, color = Ink3,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
        builtins.forEachIndexed { i, entry ->
            val installedDir = packs.firstOrNull { it.manifest.id == entry.id }?.dirName
            val selected = packDir != null && installedDir == packDir
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.displayName, fontSize = 15.sp, color = Ink)
                        Text(
                            "${entry.animationCount} 段动画 · 随 APK 内置" +
                                (if (installedDir != null) " · 已安装" else " · 未安装"),
                            fontSize = 11.sp, color = Ink3,
                        )
                    }
                    if (selected) Text("使用中", fontSize = 11.sp, color = Ink2)
                }
                if (entry.description.isNotBlank()) {
                    Text(entry.description, fontSize = 11.sp, color = Ink3, lineHeight = 15.sp)
                }
                entry.attribution?.let { at ->
                    AttributionLink(at) { attribution = entry.displayName to at }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    SettingsPrimaryButton(
                        text = if (selected) "重新应用" else "使用",
                        modifier = Modifier.weight(1f),
                    ) {
                        install("正在启用内置角色…") {
                            PetPackCatalog.installBuiltin(context, entry.assetDir, entry.id)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    SettingsSecondaryButton("重新安装", Modifier.weight(1f)) {
                        install("正在重装内置角色…") {
                            PetPackCatalog.installBuiltin(context, entry.assetDir, entry.id, force = true)
                        }
                    }
                }
            }
            if (i != builtins.lastIndex) SettingDivider()
        }
    }

    // ② 导入
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth()) {
                SettingsPrimaryButton("从文件导入 zip", Modifier.weight(1f)) {
                    confirmKind = PackImportKind.FILE
                }
                Spacer(Modifier.width(8.dp))
                SettingsSecondaryButton("从链接安装", Modifier.weight(1f)) {
                    confirmKind = PackImportKind.URL
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "选 zip 或填直链：App 自己下载 / 解压 / 校验并立即启用，不用把文件放到任何目录。",
                fontSize = 11.sp, color = Ink3, lineHeight = 15.sp,
            )
            busy?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 11.sp, color = Ink2)
            }
            status?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it, fontSize = 11.sp,
                    color = if (it.startsWith("失败")) Err else Ink2,
                    lineHeight = 15.sp,
                )
            }
        }
    }

    // ③ 已安装
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        Text(
            "已安装（${packs.size}）",
            fontSize = 12.sp, color = Ink3,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
        if (packs.isEmpty()) {
            Text(
                "还没有可用的宠物包。点上面「使用」启用内置角色，或导入一个 zip。",
                fontSize = 11.sp, color = Ink3, lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 12.dp),
            )
        }
        packs.forEachIndexed { i, pk ->
            val selected = packDir == pk.dirName
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).pressable(onClick = {
                            scope.launch { VoicePetPrefs.setPackDir(context, pk.dirName) }
                        })
                    ) {
                        Text(
                            pk.manifest.displayName,
                            fontSize = 15.sp,
                            color = if (selected) Ink else Ink2,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        )
                        Text(
                            "${pk.manifest.id} · ${pk.manifest.animations.size} 段动画" +
                                if (selected) " · 使用中" else "",
                            fontSize = 11.sp, color = Ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        "删除",
                        fontSize = 12.sp, color = Err,
                        modifier = Modifier
                            .pressable(onClick = {
                                val name = pk.manifest.displayName
                                scope.launch {
                                    withContext(Dispatchers.IO) { PetPack.delete(context, pk.dirName) }
                                    if (selected) VoicePetPrefs.setPackDir(context, null)
                                    status = "已删除「$name」"
                                    rescan()
                                }
                            })
                            .padding(start = 10.dp, top = 4.dp, bottom = 4.dp),
                    )
                }
                val at = pk.manifest.attribution
                if (at != null) {
                    AttributionLink(at) { attribution = pk.manifest.displayName to at }
                } else {
                    // 包里没写 attribution 并不代表没有版权，只代表这份包没给署名信息。
                    // 不假装没有这回事：直接标出来，让用户自己确认使用权。
                    Text(
                        "形象授权 · 未声明（请自行确认使用权）",
                        fontSize = 10.sp, color = Err,
                        modifier = Modifier.padding(top = 5.dp, bottom = 2.dp),
                    )
                }
            }
            if (i != packs.lastIndex) SettingDivider()
        }
        if (broken.isNotEmpty()) {
            SettingDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text("无法加载的目录（${broken.size}）", fontSize = 11.sp, color = Err)
                broken.forEach { (dir, why) ->
                    Text("$dir：$why", fontSize = 10.sp, color = Ink4, lineHeight = 14.sp)
                }
            }
        }
    }

    // ④ 许可入口
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        SettingNavRow(
            title = "形象授权与开源许可",
            subtitle = "第三方组件清单、内置形象的原作者与许可条款",
        ) { onOpenLicense() }
    }

    if (packDir == null) {
        SettingsHint("当前用内置角色包。导入新包后会自动切过去，想换回来在上面「使用」一下即可。")
    } else if (packDir.isEmpty()) {
        SettingsHint("当前没有启用角色包，宠物用矢量形象。")
    }

    // 授权详情
    attribution?.let { (packName, at) ->
        PackAttributionDialog(
            packName = packName,
            at = at,
            onDismiss = { attribution = null },
            onOpenLicense = onOpenLicense,
        )
    }

    // 导入前授权确认
    confirmKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { confirmKind = null },
            title = { Text("形象授权确认", fontSize = 16.sp) },
            text = {
                Column(Modifier.height(300.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "宠物包里的角色形象属于原作者，不是本应用的素材。导入前请确认：\n\n" +
                            "1. 你拥有该形象的使用权，或已获得作者授权；\n" +
                            "2. 不会把导入的形象用于商业用途（除非原许可允许）；\n" +
                            "3. 保留包内 pet.json 的 attribution 字段 —— 它是署名的唯一凭据；\n" +
                            "4. 二次分发时按原许可标注来源。\n\n" +
                            "内置角色「大肥鱼」是社区二创形象，许可 CC BY-NC-SA 4.0（署名 · 非商业 · 相同方式共享）。",
                        fontSize = 12.sp, color = Ink2, lineHeight = 18.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmKind = null
                    when (kind) {
                        PackImportKind.FILE -> zipPicker.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                            )
                        )
                        PackImportKind.URL -> showUrl = true
                    }
                }) { Text("我已确认") }
            },
            dismissButton = { TextButton(onClick = { confirmKind = null }) { Text("取消") } },
        )
    }

    if (showUrl) {
        UrlInstallDialog(
            onDismiss = { showUrl = false },
            onInstall = { url, sha ->
                showUrl = false
                install("正在下载并安装…") { PetPackCatalog.installFromUrl(context, url, sha) }
            },
        )
    }
}

/** 一行「形象授权 · 许可名」入口，点开看完整署名与条款。 */
@Composable
private fun AttributionLink(at: PetPack.Attribution, onClick: () -> Unit) {
    Text(
        "形象授权 · " + at.licenseName.ifBlank { "未声明" } + " ▸",
        fontSize = 10.sp, color = Ink4,
        modifier = Modifier.pressable(onClick).padding(top = 5.dp, bottom = 2.dp),
    )
}

/** 形象授权详情：作者、许可、原仓库、修改说明、notice（作者的附加要求，必须原样展示）。 */
@Composable
private fun PackAttributionDialog(
    packName: String,
    at: PetPack.Attribution,
    onDismiss: () -> Unit,
    onOpenLicense: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("形象授权 · $packName", fontSize = 16.sp) },
        text = {
            Column(Modifier.height(380.dp).verticalScroll(rememberScrollState())) {
                if (at.authors.isNotEmpty()) {
                    Text("作者", fontSize = 11.sp, color = Ink3)
                    at.authors.forEach { a ->
                        Text(
                            "· ${a.name}" + (if (a.role.isNotBlank()) "（${a.role}）" else "") +
                                (if (a.url.isNotBlank()) "\n  ${a.url}" else ""),
                            fontSize = 11.sp, color = Ink2, lineHeight = 16.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                if (at.licenseName.isNotBlank()) {
                    Text("许可：${at.licenseName}", fontSize = 11.sp, color = Ink2, lineHeight = 16.sp)
                }
                if (at.licenseUrl.isNotBlank()) {
                    Text(at.licenseUrl, fontSize = 10.sp, color = Ink4, lineHeight = 15.sp)
                }
                if (at.sourceUrl.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("原仓库：${at.sourceUrl}", fontSize = 11.sp, color = Ink2, lineHeight = 16.sp)
                }
                if (at.modifications.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text("修改说明", fontSize = 11.sp, color = Ink3)
                    Text(at.modifications, fontSize = 11.sp, color = Ink2, lineHeight = 16.sp)
                }
                if (at.notice.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text("作者声明", fontSize = 11.sp, color = Ink3)
                    Text(at.notice, fontSize = 11.sp, color = Ink2, lineHeight = 16.sp)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "完整开源许可声明（第三方组件 + 内置形象）见「设置 → 关于 Seltran → 开源许可」。",
                    fontSize = 10.sp, color = Ink4, lineHeight = 15.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onOpenLicense() }) { Text("开源许可声明") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 从链接安装：直链 + 可选 SHA-256。校验失败会明确报「sha256 不符」，不会静默装上。 */
@Composable
private fun UrlInstallDialog(
    onDismiss: () -> Unit,
    onInstall: (String, String?) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从链接安装", fontSize = 16.sp) },
        text = {
            Column {
                Text(
                    "填宠物包 zip 的直链。会先下载到缓存、校验大小（≤200MB）与可选 sha256，再解压安装。",
                    fontSize = 11.sp, color = Ink3, lineHeight = 16.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    label = { Text("zip 直链（http/https）", fontSize = 12.sp) },
                    singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sha, onValueChange = { sha = it },
                    label = { Text("SHA-256（可选，建议填）", fontSize = 12.sp) },
                    singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = url.isNotBlank(),
                onClick = { onInstall(url.trim(), sha.trim().ifBlank { null }) },
            ) { Text("安装") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
