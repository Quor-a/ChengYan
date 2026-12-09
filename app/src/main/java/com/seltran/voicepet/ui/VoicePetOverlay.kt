package com.seltran.voicepet.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.seltran.voicepet.core.PetPack
import com.seltran.voicepet.core.PetPackAssets
import com.seltran.voicepet.core.PetPhase
import com.seltran.voicepet.core.VoicePetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 悬浮宠物的组合入口 —— 真实宠物角色优先。
 *
 * 渲染链路与旧版桌宠/语音球宠物模式完全一致：
 *   1. 从内置包（大肥鱼）取 pet.json + 分片雪碧图；
 *   2. 按 PetPhase 映射姿态（stand/think/usetool/reply/celebrate）；
 *   3. PetSpriteFrames 从对应分片裁帧播放。
 * 只有包没装好时才回退矢量兜底形象，绝不自己另画一只。
 *
 * 除姿态映射外，这里还负责三件「包里声明了但源实现没接」的事：
 *   - 把 `modeProfiles[*].baseAction` 与 `ambientActions` 回填到状态总线；
 *   - 按 [PetPack.Manifest.ambientFor] 的间隔随机播待机小动作；
 *   - 让互动/待机动作按「帧数 × 帧时长」自动收尾，不会永远卡在那一帧。
 *
 * 点击交给外层 WindowManager 的 OnTouchListener，这里不再套 clickable。
 */
@Composable
fun VoicePetOverlay(
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = VoicePetState
    val phase = state.phase
    val spec = state.spec
    val mode = state.placeMode
    // 宠物自身的行为偏好（大小 / 动作间隔 / 气泡 / 思考匹配）实时读，
    // 设置页拖滑块这里立刻变，不用重启服务。
    val prefs by com.seltran.voicepet.core.VoicePetPrefs.flow(context)
        .collectAsState(initial = com.seltran.voicepet.core.VoicePetPrefs.Prefs())

    // 角色包解析是一次性磁盘 IO：确定该用哪个包 → 扫描 → 取 Manifest。
    //
    // 🔴 必须尊重 prefs.packDir：之前这里写死 PetPackAssets.ensure（只认内置包），
    // 于是导入的宠物包安装成功、在列表里能看到，但桌面上永远是内置那一只 ——
    // 「导入没用」的真正原因不在导入按钮，在这行。
    //   null = 没选过 → 内置包；"" = 显式不用角色包 → 矢量宠物；其它 = 那个目录。
    val loaded = produceState<PetPack.LoadedPack?>(initialValue = null, prefs.packDir) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val chosen = prefs.packDir
                if (chosen != null && chosen.isEmpty()) return@runCatching null
                val dir = chosen ?: PetPackAssets.ensure(context) ?: return@runCatching null
                PetPack.scan(context).first.firstOrNull { p -> p.dirName == dir }
            }.getOrNull()
        }
    }.value

    // 把角色包声明的东西回填给状态总线：
    //  - displayHeight → 像素高度（物理层要用它算地面，气泡不参与）
    //  - modeProfiles[*].baseAction → 各模式的静止动作名
    //  - interactions → 互动菜单内容
    val density = LocalDensity.current
    LaunchedEffect(loaded, density, prefs.petScale) {
        val m = loaded?.manifest ?: return@LaunchedEffect
        // 物理层的地面按「缩放后的本体高度」算，缩放改了要立刻回填，否则宠物会陷进屏幕底边或悬空
        val scaled = m.displayHeight * prefs.petScale
        VoicePetState.bodyHeightPx = with(density) { scaled.dp.roundToPx() }
        VoicePetState.packName = m.displayName.ifBlank { m.id }
        VoicePetState.baseActionByMode = m.modeProfiles.mapValues { it.value.baseAction }
        VoicePetState.interactions = m.interactions
            .filter { it.enabled }
            .sortedBy { it.order }
        VoicePetState.animationNames = m.animations.keys.sorted()
    }

    // 待机小动作：按当前模式取池子（包里可以给每个模式配不同池），随机间隔触发。
    // 只在宠物真的挂在桌面上、且没在对话/被拖/已有一个动作在播时触发。
    LaunchedEffect(loaded, mode, prefs.actionIntervalSec) {
        val m = loaded?.manifest ?: return@LaunchedEffect
        val amb = m.ambientFor(mode) ?: return@LaunchedEffect
        val pool = amb.actions.filter { m.animations.containsKey(it) }
        if (!amb.enabledByDefault || pool.isEmpty()) return@LaunchedEffect
        // 用户在设置页设的「动作间隔」优先；没设过就用包里声明的间隔
        val base = prefs.actionIntervalSec.coerceAtLeast(8).toLong() * 1000L
        while (true) {
            // 加 0~50% 的抖动，别让宠物像定时器一样准点抽搐
            delay(base + Random.nextLong(0L, base / 2 + 1L))
            if (!VoicePetState.shown) continue
            if (VoicePetState.isBusy || VoicePetState.conversationActive) continue
            if (VoicePetState.actionName != null || VoicePetState.poseOverride != null) continue
            VoicePetState.actionName = pool.random()
        }
    }

    // 动作收尾：按这个动画的真实时长（帧数 × 帧间隔）清空。
    // 不按真实时长的话，30 帧的长动作会被截断成半截，1 帧的动作又挂住半天。
    LaunchedEffect(state.actionName, loaded) {
        val a = state.actionName ?: return@LaunchedEffect
        val anim = loaded?.manifest?.animations?.get(a)
        val dur = if (anim == null) 900L else {
            (anim.frames.coerceAtLeast(1) * anim.frameDurationMs.coerceAtLeast(16L))
                .coerceIn(400L, 8000L)
        }
        delay(dur)
        if (state.actionName == a) state.actionName = null
    }

    // 姿态解析优先级：物理瞬时动作 > 临时动作 > 对话阶段 > 当前模式的基础姿态。
    // 最后那层是关键：空闲时用 basePose，三种模式（物理/漂浮/固定）才看得出区别。
    val phasePose = when {
        phase == PetPhase.DONE || phase == PetPhase.PERFORMING -> "celebrate"
        // 调工具的时候包里有专门的 useTool 帧（敲键盘/搬东西），不要复用 think
        phase == PetPhase.TOOL_CALLING -> if (prefs.thinkMatch) "useTool" else state.basePose
        phase == PetPhase.THINKING -> if (prefs.thinkMatch) "think" else state.basePose
        phase == PetPhase.GENERATING -> "reply"
        phase == PetPhase.SPEAKING -> "reply"
        phase == PetPhase.LISTENING -> "stand"
        else -> state.basePose
    }
    val pose = state.poseOverride ?: phasePose

    // 气泡总开关：关掉后只剩宠物本体，状态不往外冒（旧版的「状态气泡播报」）
    val bubble = if (!prefs.bubbleEnabled) null else state.celebrate
        ?: if (state.toolName != null) "正在调用 ${state.toolName}" else null
        ?: state.status

    Column(
        modifier = modifier.padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loaded != null) {
            val manifest = loaded.manifest
            // 分片选择必须跟 PetSpriteFrames 内部选动画的逻辑完全一致，
            // 否则会拿 sheet_00 的位图去裁 sheet_06 的行号，画出来是别人。
            val animName = remember(pose, loaded, state.actionName, mode) {
                state.actionName?.takeIf { manifest.animations.containsKey(it) }
                    ?: petPoseAnimationCandidates(pose, true, mode)
                        .firstOrNull { manifest.animations.containsKey(it) }
                    ?: "stand"
            }
            val sheetFile = remember(loaded, animName) {
                val anim = manifest.animations[animName]
                anim?.sheet?.let { manifest.sheets[it] }
                    ?: manifest.sheetPath
            }
            val bitmap = produceState<ImageBitmap?>(initialValue = null, loaded, sheetFile) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = PetPack.packDir(context, loaded.dirName)
                        val f = java.io.File(dir, sheetFile)
                        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap()
                        else null
                    }.getOrNull()
                }
            }.value

            if (bitmap != null) {
                PetSpriteFrames(
                    bitmap = bitmap,
                    cellWidth = manifest.cellWidth,
                    cellHeight = manifest.cellHeight,
                    displayWidth = manifest.displayWidth,
                    displayHeight = manifest.displayHeight,
                    animations = remember(loaded) {
                        manifest.animations.mapValues {
                            PetPackAnimDef(
                                it.value.row, it.value.frames,
                                it.value.frameDurationMs, it.value.playback,
                            )
                        }
                    },
                    pose = pose,
                    facingRight = true,
                    mode = mode,
                    bubbleText = bubble ?: "",
                    sheetBitmap = bitmap,
                    scale = prefs.petScale,
                    directAnim = state.actionName,
                )
            } else {
                VoicePetSprite(spec = spec, phase = phase, bubbleText = bubble, showBubble = true)
            }
        } else {
            VoicePetSprite(spec = spec, phase = phase, bubbleText = bubble, showBubble = true)
        }

        // 🔴 状态只在一个地方显示：宠物上方那只带尾巴的气泡（PetBubbleCard / VoicePetSprite）。
        // 这里原来还有一个下方胶囊，两处都读 state.status —— 于是「点我说话」上下各冒一个，
        // 用户看到的就是两只气泡。删掉这个，窗口也跟着矮一截，宠物不会被顶高。
    }
}
