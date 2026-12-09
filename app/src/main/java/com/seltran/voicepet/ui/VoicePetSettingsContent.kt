package com.seltran.voicepet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SettingActionRow
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.components.SettingSwitchRow
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingsHint
import com.seltran.ui.components.SettingsSegTabs
import com.seltran.ui.components.pressable
import com.seltran.ui.theme.Err
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4
import com.seltran.ui.theme.Paper2
import com.seltran.voicepet.core.PetPack
import com.seltran.voicepet.core.VoicePetActions
import com.seltran.voicepet.core.VoicePetPrefs
import com.seltran.voicepet.core.VoicePetState
import com.seltran.voicepet.service.VoicePetService
import kotlinx.coroutines.launch

/**
 * 悬浮宠物设置页 —— 章节对齐旧版 `PetSettingsScreen`：
 * 显示 → 行为 → 宠物外观 → 互动动作 → 宠物角色 → 语音。
 *
 * **这一页只管宠物本身**：显示/点击/长按/气泡/思考匹配/大小/动作间隔/互动动作。
 * 语音引擎、端点、音色、音色路由全在「语音服务」子页——两页各管一件事，
 * 不在两处各放一份开关（那是上一版"改一处不生效另一处"的根源）。
 */
@Composable
fun VoicePetSettingsContent(
    context: Context,
    onOpenServiceSettings: () -> Unit = {},
    onOpenLicense: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val prefs by VoicePetPrefs.flow(context).collectAsState(initial = VoicePetPrefs.Prefs())
    var placeMode by remember { mutableStateOf(com.seltran.voicepet.core.PetPlacement.mode(context)) }

    // 桌面上长按菜单也能改模式：那边改完回到设置页，分段控件要跟着走
    androidx.compose.runtime.LaunchedEffect(VoicePetState.placeMode, VoicePetState.shown) {
        if (VoicePetState.shown) placeMode = VoicePetState.placeMode
    }

    var addDialog by remember { mutableStateOf(false) }
    var exportMsg by remember { mutableStateOf<String?>(null) }

    /** 改了服务要立刻知道的偏好（点击/长按），把快照刷过去。 */
    fun pushRefresh() {
        if (VoicePetState.shown) VoicePetService.send(context, VoicePetActions.ACTION_REFRESH)
    }

    // 实时预览：直接复用悬浮窗那套（真实角色包优先），设置页看到的就是窗里那只
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VoicePetOverlay()
        Spacer(Modifier.height(4.dp))
        Text("点宠物说话 · 拖动可移动 · 甩一下就是扔出去", fontSize = 11.sp, color = Ink2)
    }
    Spacer(Modifier.height(16.dp))

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {

        // ── 显示 ──
        SettingsGroupTitle("显示")
        SettingsCard {
            SettingSwitchRow(
                title = "悬浮宠物",
                subtitle = "在任意界面显示宠物，点它开始语音对话",
                checked = prefs.enabled,
            ) { v ->
                scope.launch { VoicePetPrefs.setEnabled(context, v) }
                if (v) {
                    // 先过权限代理：Service 里弹不了悬浮窗授权页
                    runCatching {
                        context.startActivity(
                            android.content.Intent(context, VoicePetPermissionActivity::class.java)
                                .putExtra(VoicePetPermissionActivity.EXTRA_WANT_SHOW, true)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                } else {
                    VoicePetService.send(context, VoicePetActions.ACTION_HIDE)
                }
            }
            SettingSwitchRow(
                title = "轻点宠物说话",
                subtitle = "关闭后点它不会开口，只做动画",
                checked = prefs.tapToTalk,
            ) { v ->
                scope.launch { VoicePetPrefs.setTapToTalk(context, v) }
                pushRefresh()
            }
            SettingSwitchRow(
                title = "长按宠物互动",
                subtitle = "长按弹出互动菜单，AI 会回应你的抚摸",
                checked = prefs.longPressInteract,
            ) { v ->
                scope.launch { VoicePetPrefs.setLongPressInteract(context, v) }
                pushRefresh()
            }
            SettingSwitchRow(
                title = "状态气泡播报",
                subtitle = "展示思考 / 工具 / 生成状态与回复文字",
                checked = prefs.bubbleEnabled,
            ) { v -> scope.launch { VoicePetPrefs.setBubbleEnabled(context, v) } }
            // 「自动朗读回复」不在这页：它属于语音行为，和旧版一样放在「语音服务 → 语音设置」，
            // 两处各放一份开关的结果就是改一处不生效另一处。
        }

        // ── 行为 ──
        SettingsGroupTitle("行为")
        SettingsCard {
            // 位置模式：这就是「能不能漂浮」的开关。
            // physics = 站在桌面底部、会自己走、能被扔出去；freeroam = 屏幕内自由漂浮；pinned = 钉住不动。
            SettingsSegTabs(
                labels = PET_MODE_LABELS,
                index = petModeIndexOf(placeMode),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            ) { i ->
                placeMode = petModeAt(i)
                com.seltran.voicepet.core.PetPlacement.setMode(context, placeMode)
                // 立刻让服务重读，不用等下次重启
                VoicePetService.send(context, VoicePetActions.ACTION_REFRESH)
            }
            SettingSwitchRow(
                title = "显示思考匹配",
                subtitle = "AI 思考中时同步播放思考动画",
                checked = prefs.thinkMatch,
            ) { v -> scope.launch { VoicePetPrefs.setThinkMatch(context, v) } }
        }
        SettingsHint("物理活动：受重力站在桌面底部，会自己走动，可被拖起来甩出去。自由漂浮：在屏幕内游走。固定位置：只跟着手指走。")

        // ── 宠物外观 ──
        SettingsGroupTitle("宠物外观")
        SettingsCard {
            // 滑块用本地状态即时跟手，松手才落盘：DataStore 每帧写一次会把主线程拖住
            var scaleLocal by remember { mutableStateOf(prefs.petScale) }
            var intervalLocal by remember { mutableStateOf(prefs.actionIntervalSec.toFloat()) }
            androidx.compose.runtime.LaunchedEffect(prefs.petScale) { scaleLocal = prefs.petScale }
            androidx.compose.runtime.LaunchedEffect(prefs.actionIntervalSec) {
                intervalLocal = prefs.actionIntervalSec.toFloat()
            }
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(
                    "宠物大小：${(scaleLocal * 100).toInt()}%",
                    fontSize = 13.sp, color = Ink,
                )
                Slider(
                    value = scaleLocal,
                    onValueChange = { scaleLocal = it },
                    onValueChangeFinished = {
                        scope.launch { VoicePetPrefs.setPetScale(context, scaleLocal) }
                    },
                    valueRange = VoicePetPrefs.SCALE_MIN..VoicePetPrefs.SCALE_MAX,
                )
                Spacer(Modifier.height(6.dp))
                Text("动作间隔：${intervalLocal.toInt()} 秒", fontSize = 13.sp, color = Ink)
                Slider(
                    value = intervalLocal,
                    onValueChange = { intervalLocal = it },
                    onValueChangeFinished = {
                        scope.launch {
                            VoicePetPrefs.setActionIntervalSec(context, intervalLocal.toInt())
                        }
                    },
                    valueRange = VoicePetPrefs.INTERVAL_MIN.toFloat()..120f,
                )
            }
        }
        SettingsHint("动作间隔是空闲时随机播待机小动作的平均间隔，越小越活泼。")

        // ── 互动动作 ──
        SettingsGroupTitle("互动动作")
        SettingsCard {
            val builtin = VoicePetState.interactions
            if (builtin.isEmpty()) {
                Text(
                    "内置互动动作还没加载（宠物包未就绪时会这样）。",
                    fontSize = 12.sp, color = Ink2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            } else {
                Text(
                    "内置 ${builtin.size} 条：${builtin.joinToString("、") { it.label }}",
                    fontSize = 11.sp, color = Ink4, lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            // 自定义互动：用户加的，可以删
            prefs.customInteractions.forEach { item ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.label, fontSize = 15.sp, color = Ink)
                        Text(
                            buildString {
                                append(item.animation?.takeIf { it.isNotBlank() } ?: "不播专属动画")
                                append(" · ")
                                append(item.prompt.take(24))
                            },
                            fontSize = 11.sp, color = Ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        "删除",
                        fontSize = 13.sp, color = Err,
                        modifier = Modifier
                            .pressable({
                                scope.launch { VoicePetPrefs.removeCustomInteraction(context, item.id) }
                            })
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
            SettingActionRow(
                title = "新增互动动作",
                subtitle = "自定义一个触发词，长按菜单里就能点",
            ) { addDialog = true }
        }
        SettingsHint("内置互动随宠物包走、不可删；这里新增的会和内置的一起出现在长按菜单里。")

        // ── 宠物角色（宠物包中心）──
        SettingsGroupTitle("宠物角色")
        PetPackCenter(
            context = context,
            scope = scope,
            packDir = prefs.packDir,
            onOpenLicense = onOpenLicense,
        )
        SettingsHint("角色资源来自宠物包（pet.json + 分片雪碧图），按状态播帧。安装完成立即启用，不用重启。")

        SettingsCard {
            SettingActionRow(
                title = "导出当前角色配置",
                subtitle = exportMsg ?: "把当前宠物包的 pet.json 复制到剪贴板（含形象授权字段）",
            ) {
                exportMsg = runCatching { exportPackJson(context, prefs.packDir) }
                    .getOrElse { "导出失败：${it.message}" }
            }
        }

        // ── 语音 ──
        Spacer(Modifier.height(14.dp))
        SettingsGroupTitle("语音")
        SettingsCard {
            SettingNavRow(
                title = "语音服务",
                subtitle = "语音合成 / 语音识别 / 语音设置",
            ) { onOpenServiceSettings() }
        }

        Spacer(Modifier.height(16.dp))
        SettingsHint("端侧离线识别（Sherpa-NCNN）未包含在本版本。语音走系统引擎或云端接口两条路。")
        Spacer(Modifier.height(18.dp))
    }

    if (addDialog) {
        AddInteractionDialog(context) { addDialog = false }
    }
}

/**
 * 新增自定义互动。
 *
 * 字段和宠物包里的 `interactions` 一一对应：触发词（label）/ 动画 / 提示语（发给 AI 的话）。
 * 动画从**当前宠物包真实的动画名**里选，不从别处编——选一个不存在的名字只会静音。
 */
@Composable
private fun AddInteractionDialog(context: Context, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var anim by remember { mutableStateOf<String?>(null) }
    var animPicker by remember { mutableStateOf(false) }
    val anims = VoicePetState.animationNames

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增互动动作", fontSize = 16.sp) },
        text = {
            Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = label, onValueChange = { label = it },
                    label = { Text("触发词", fontSize = 12.sp) },
                    placeholder = { Text("如：讲个笑话", fontSize = 12.sp) },
                    singleLine = true, textStyle = TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it },
                    label = { Text("提示语（发给 AI）", fontSize = 12.sp) },
                    placeholder = { Text("留空则把触发词直接发给 AI", fontSize = 12.sp) },
                    minLines = 2, maxLines = 4, textStyle = TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(Paper2)
                        .pressable({ animPicker = !animPicker })
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("动画", fontSize = 13.sp, color = Ink)
                        Text(
                            anim ?: "选一个宠物包里的动画（可不选）",
                            fontSize = 11.sp, color = Ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(if (animPicker) "收起" else "选择", fontSize = 12.sp, color = Ink4)
                }
                if (animPicker) {
                    if (anims.isEmpty()) {
                        Text(
                            "宠物包还没加载，先回设置页看一眼预览。",
                            fontSize = 11.sp, color = Ink4,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        Column(
                            Modifier.fillMaxWidth().height(200.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(top = 6.dp),
                        ) {
                            anims.forEach { a ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .pressable({ anim = a })
                                        .padding(vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier.width(6.dp).height(6.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(if (anim == a) Ink else Ink4)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        a, fontSize = 12.sp,
                                        color = if (anim == a) Ink else Ink3,
                                        fontWeight = if (anim == a) FontWeight.Medium else FontWeight.Normal,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = label.isNotBlank(),
                onClick = {
                    scope.launch {
                        VoicePetPrefs.addCustomInteraction(
                            context,
                            PetPack.Interaction(
                                id = "custom_${System.currentTimeMillis()}",
                                label = label.trim(),
                                animation = anim,
                                prompt = prompt.trim().ifBlank { label.trim() },
                                enabled = true,
                            ),
                        )
                    }
                    onDismiss()
                },
            ) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 把**当前启用**的宠物包 pet.json 复制到剪贴板，返回一句可直接显示的结果。 */
private fun exportPackJson(context: Context, packDir: String?): String {
    val all = PetPack.scan(context).first
    val pack = all.firstOrNull { it.dirName == packDir } ?: all.firstOrNull()
        ?: return "没有找到已安装的宠物包"
    val f = java.io.File(PetPack.packDir(context, pack.dirName), "pet.json")
    if (!f.exists()) return "宠物包缺少 pet.json"
    val text = f.readText()
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("pet.json", text))
    return "已复制 pet.json（${text.length} 字）"
}
