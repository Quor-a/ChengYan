@file:OptIn(ExperimentalMaterial3Api::class)

package com.seltran.ui.screens

/*
 * 输入框模型选择器 —— 结构与功能照旧版的ModelSheetContent 来（2026-12-06 用户裁定：
 * 「模型选择器你还是看旧版怎么做吧，UI 自己的功能看他的」）。
 *
 * 旧版的模型面板就五段，顺序和语义完全照搬：
 *   ① 标题（SheetHeader）
 *   ② 「从 API 拉取可用模型」手动拉取行 —— 打开面板**只读本地缓存、不自动联网**，
 *      点这一行才请求，结果持久化缓存（旧版 v396 起就是这个语义）
 *   ③ 拉取状态：失败原因 / 「只有当前配置」的提示
 *   ④ 分组列表：每组一个圆点 + 组名，组内每行 = 左侧字母块 + 名称/描述 + 右侧单选圈，
 *      选中行才有强调底色与描边。分组顺序：当前配置 → 已保存预设 → 自建供应商 → API 拉取
 *   ⑤ 「前往完整模型配置」入口 + 底部「当前使用：xxx」
 *
 * 选中语义也照旧版的id 前缀分支：
 *   · 普通模型（当前配置 / API 拉取）→ 只换 model 字段，其余配置一律不动
 *   · __profile__ → 套用整套已保存预设
 *   · __custom__  → 回填自建供应商的 Base URL / 默认模型，厂商标记 OTHER
 * 选完即收起面板（旧版是 `sheet = null`）。
 *
 * 🔴 上一版坏在哪：把「手动填模型名」做成了面板主路径，还把「当前配置」做成一个点下去
 *    什么都不做的假按钮；分组概念完全没有，全是平铺的列表，所以看着乱。
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.core.model.SeltranSavedProfile
import com.seltran.core.network.SeltranModelInfo
import com.seltran.core.network.SeltranModelListResult
import com.seltran.ui.ChatViewModel
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.*
import kotlinx.coroutines.launch

/** 面板里的一行模型。id 带前缀的走「整套切换」，不带的只换模型名。 */
private data class PickerModel(
    val id: String,
    val name: String,
    val desc: String,
    val mark: String,
    val contextLength: Int = 0,
)

private data class PickerGroup(val title: String, val models: List<PickerModel>, val isCurrent: Boolean = false)

/**
 * 输入框底栏的模型选择按钮。
 *
 * 30dp 图标按钮，和「+」「工具」「工作区」完全同规格（最小存在感）；
 * 按压走全 App 统一的 [pressable]。
 */
@Composable
fun ModelPickerBar(
    vm: ChatViewModel,
    onClick: () -> Unit,
    context: android.content.Context? = null,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Paper3,
        modifier = modifier.size(30.dp).pressable(onClick, context),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Tune, "选择模型", Modifier.size(16.dp), tint = Ink2)
        }
    }
}

/**
 * 模型选择面板。
 *
 * @param onOpenModelConfig 「前往完整模型配置」—— 旧版这一行是打开独立模型配置屏，
 *        不在面板里内联 provider + id 表单。
 */
@Composable
fun ModelPickerSheet(
    vm: ChatViewModel,
    onDismiss: () -> Unit,
    onOpenModelConfig: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val cfg = vm.seltranConfig
    val baseUrl = cfg.baseUrl.trim().trimEnd('/')

    var fetching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SeltranModelListResult?>(null) }

    // 打开面板只读缓存，**不自动联网**（旧版 v396 起的语义）：
    // 用户点「从 API 拉取可用模型」才请求，结果按 baseUrl 持久化。
    LaunchedEffect(baseUrl) { result = vm.seltranConfigRepo.loadModelListCache(baseUrl) }

    fun pull() {
        if (baseUrl.isBlank() || fetching) return
        fetching = true
        scope.launch {
            val r = com.seltran.core.network.SeltranModelListFetcher().fetch(baseUrl, cfg.apiKey)
            result = r
            vm.seltranConfigRepo.saveModelListCache(baseUrl, r)
            fetching = false
        }
    }

    val fetchError = (result as? SeltranModelListResult.Error)?.message

    // ── 分组：当前配置 → 已保存预设 → 自建供应商 → API 拉取 ──
    val currentGroup = PickerGroup(
        title = "当前配置",
        isCurrent = true,
        models = listOf(
            PickerModel(
                id = cfg.model,
                name = cfg.model.ifBlank { "未配置模型" },
                desc = "提供商: ${cfg.provider.ifBlank { "未设置" }} · ${baseUrl.ifBlank { "未设置 Base URL" }}",
                mark = cfg.provider.firstOrNull()?.uppercase() ?: "Q",
            )
        ),
    )
    val profileGroup = vm.seltranProfiles.takeIf { it.isNotEmpty() }?.let { list ->
        PickerGroup(
            title = "已保存的模型",
            models = list.map { p ->
                PickerModel(
                    id = "__profile__${p.id}",
                    name = p.name.ifBlank { p.model },
                    desc = "${p.model} @ ${p.provider} · ${p.baseUrl.ifBlank { "未设置 Base URL" }}",
                    mark = (p.name.ifBlank { p.model }).firstOrNull()?.uppercase() ?: "S",
                )
            },
        )
    }
    val customGroup = vm.seltranCustomProviders.takeIf { it.isNotEmpty() }?.let { list ->
        PickerGroup(
            title = "自建供应商",
            models = list.map { cp ->
                PickerModel(
                    id = "__custom__${cp.id}",
                    name = cp.name.ifBlank { "未命名供应商" },
                    desc = "${cp.defaultModel.ifBlank { "（请在模型配置填写默认模型）" }} @ ${cp.baseUrl.ifBlank { "未设置 Base URL" }}",
                    mark = cp.name.firstOrNull()?.uppercase() ?: "C",
                )
            },
        )
    }
    val fetchedGroup = (result as? SeltranModelListResult.Success)?.let { ok ->
        PickerGroup(
            title = "API 拉取到的模型",
            models = ok.models.map { info ->
                PickerModel(
                    id = info.id,
                    name = info.id,
                    desc = buildString {
                        append("来自 $baseUrl")
                        if (info.contextLength > 0) append(" · 上下文 ${info.contextLength} tokens")
                    },
                    mark = info.id.firstOrNull()?.uppercase() ?: "M",
                    contextLength = info.contextLength,
                )
            },
        )
    }
    val groups = buildList {
        add(currentGroup)
        profileGroup?.let { add(it) }
        customGroup?.let { add(it) }
        fetchedGroup?.let { add(it) }
    }

    GlassSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState()).padding(bottom = 20.dp)
        ) {
            // ① 标题
            SheetHeader("选择模型", "当前配置 · 已保存 · 自建供应商 · API 拉取")

            // ② 手动拉取入口：打开面板不联网，点这一行才拉，拉到的结果本地缓存
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AccentSoft)
                    .clickable(enabled = !fetching) { pull() }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp), tint = AccentInk)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (fetching) "拉取中…" else "从 API 拉取可用模型",
                    fontSize = 13.sp, color = AccentInk, fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(15.dp), tint = Ink4)
            }
            if (baseUrl.isBlank()) {
                Text(
                    "当前配置没有填 Base URL，无法拉取模型列表。",
                    fontSize = 12.sp, color = Err, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }

            // ③ 拉取状态：失败原因 / 「只有当前配置」的提示
            if (fetchError != null) {
                Text(
                    "拉取失败：$fetchError",
                    fontSize = 12.sp, color = Err,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            if (!fetching && fetchError == null && groups.size <= 1) {
                Text(
                    "当前只有「当前配置」这一组。保存预设、自建供应商，或从 API 拉取可用模型后会出现在这里。",
                    fontSize = 12.sp, color = Ink4, lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }

            // ④ 分组列表
            groups.forEach { g ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    Box(
                        Modifier.size(7.dp).clip(CircleShape)
                            .background(if (g.isCurrent) Accent else Ink4)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        g.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = if (g.isCurrent) AccentInk else Ink,
                    )
                }
                g.models.forEach { m ->
                    val sel = when {
                        m.id.startsWith("__profile__") ->
                            vm.seltranProfiles.any { p ->
                                "__profile__${p.id}" == m.id &&
                                    p.model == cfg.model && p.baseUrl.trim().trimEnd('/') == baseUrl
                            }
                        m.id.startsWith("__custom__") ->
                            cfg.provider == "OTHER" && cfg.customProviderName == m.name
                        else -> m.id.isNotBlank() && m.id == cfg.model
                    }
                    ModelRow(
                        m = m,
                        selected = sel,
                        onClick = {
                            when {
                                m.id.startsWith("__profile__") -> {
                                    val pid = m.id.removePrefix("__profile__")
                                    vm.seltranProfiles.firstOrNull { it.id == pid }
                                        ?.let { vm.applySeltranProfile(it) }
                                }
                                m.id.startsWith("__custom__") -> {
                                    val cid = m.id.removePrefix("__custom__")
                                    vm.seltranCustomProviders.firstOrNull { it.id == cid }
                                        ?.let { vm.applyCustomProvider(it) }
                                }
                                // 普通模型（当前配置 / API 拉取）→ 只换模型名，其余配置不动
                                else -> vm.setCurrentModel(m.id, m.contextLength)
                            }
                            onDismiss()
                        },
                    )
                }
            }

            // ⑤ 前往完整模型配置（不在面板里内联 provider + id 表单）
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .border(1.dp, Line, RoundedCornerShape(12.dp))
                    .clickable { onOpenModelConfig() }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Settings, "模型配置", Modifier.size(20.dp), tint = AccentInk)
                Spacer(Modifier.width(8.dp))
                Text("前往完整模型配置", fontSize = 13.sp, color = AccentInk, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(15.dp), tint = Ink4)
            }
            Text(
                "当前使用：${cfg.model.ifBlank { "未配置模型" }}",
                fontSize = 11.sp, color = Ink4,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text(title, fontSize = 17.sp, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(subtitle, fontSize = 12.sp, color = Ink4, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 一行模型：左侧字母块 + 名称/描述 + 右侧单选圈（旧版的行结构）。 */
@Composable
private fun ModelRow(m: PickerModel, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) AccentSoft else Paper3)
            .border(1.dp, if (selected) Accent else Line, RoundedCornerShape(14.dp))
            .pressable(onClick, scale = 0.985f)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Paper2),
            contentAlignment = Alignment.Center,
        ) {
            Text(m.mark, fontSize = 15.sp, color = Ink2, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                m.name, fontSize = 14.sp, color = Ink, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                m.desc, fontSize = 11.sp, color = Ink4,
                modifier = Modifier.padding(top = 2.dp), maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(18.dp).clip(CircleShape)
                .border(2.dp, if (selected) Accent else Ink4, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(Accent))
        }
    }
}
