package com.seltran.voicepet.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * Seltran 悬浮宠物 + 语音服务：共享契约。
 *
 * 移植自旧版主 app 的「语音球宠物模式」，但按 Seltran 的设计语言重做：
 *   - 旧版粒子球 → Seltran 宠物（Canvas 自绘团子，状态驱动表情/动作）
 *   - 深墨蓝 + 青紫 → Seltran 浅色磨砂灰 + 白/墨强调色
 *   - 全局单例状态总线，悬浮窗与设置页读到同一份状态
 */

/** 宠物当前阶段：驱动表情、身体动作、气泡文案。 */
enum class PetPhase(val bubble: String) {
    IDLE(""),
    LISTENING("在听…"),
    THINKING("正在思考…"),
    TOOL_CALLING(""),
    GENERATING("正在生成回复…"),
    SPEAKING("正在说…"),
    DONE("回复完成"),
    PERFORMING("");
}

/** 宠物形象规格：纯数据，可 JSON 序列化（AI 可写 / 用户可导入）。 */
data class PetSpec(
    val name: String = "小墨",
    val body: List<Color> = listOf(Color(0xFF3C3F45), Color(0xFF17191C)),
    val eye: Color = Color(0xFF101215),
    val accent: Color = Color(0xFF6E737B),
    val form: String = "blob",   // blob | cat | ghost
    val size: Float = 88f,
)

/**
 * 宠物全局状态总线（进程内单例）。
 *
 * 悬浮窗、设置页、语音服务三方共用同一份 Compose Snapshot 状态，
 * 写入即触发重组，无需轮询。
 */
object VoicePetState {
    var phase by mutableStateOf(PetPhase.IDLE)
    var toolName by mutableStateOf<String?>(null)
    var status by mutableStateOf("点我说话")
    var listening by mutableStateOf(false)
    var speaking by mutableStateOf(false)
    /** 悬浮宠物当前是否真的挂在桌面上（服务活着 ≠ 窗口可见）。 */
    var shown by mutableStateOf(false)
    /** 连续对话是否进行中。 */
    var conversationActive by mutableStateOf(false)
    /** 回复完成后的庆祝气泡，短暂显示后自动清空。 */
    var celebrate by mutableStateOf<String?>(null)
    /** 形象规格（可被用户在设置页改）。 */
    var spec by mutableStateOf(PetSpec())

    /**
     * 物理姿态覆盖（walk / dragged / thrown / fall）。
     *
     * 为 null 时按 [phase] 映射对话姿态；非 null 时窗口层的物理动作优先 ——
     * 否则宠物被扔出去的时候还在摆「思考」的姿势，看着就不对。
     */
    var poseOverride by mutableStateOf<String?>(null)

    /**
     * 宠物本体的像素高度（不含气泡），由渲染层按角色包 displayHeight 换算后回填。
     * 物理层要用它算「地面」——用窗口高度算的话，气泡一出现窗口变高，宠物就被顶上去了。
     */
    var bodyHeightPx by mutableStateOf(0)

    /**
     * 临时动作：互动或待机小动作要播的具体动画名，播完自动清空。
     *
     * 优先级：物理动作（被拖/被扔/下落）> 本字段 > 对话阶段姿态。
     * 被拖起来的时候还在打哈欠，看着就不对。
     */
    var actionName by mutableStateOf<String?>(null)

    /** 宠物包里当前生效的待机小动作池 + 间隔（毫秒），由渲染层从 Manifest 回填。 */
    var ambientPool by mutableStateOf<List<String>>(emptyList())
    var ambientIntervalMs by mutableStateOf(33_000L)

    /**
     * 各位置模式的静止动作名（physics→stand / freeRoam→freeIdle / pinned→pinnedStill）。
     *
     * 宠物包 `modeProfiles[mode].baseAction` 声明了这些名字，但源实现从没读过——
     * 固定模式和漂浮模式都硬编 `stand`，包里那几套静止帧等于白送。这里由渲染层
     * 回填整张表，物理层按当前模式取，渲染层按同一张表解动画。
     */
    var baseActionByMode by mutableStateOf<Map<String, String>>(emptyMap())

    /**
     * 物理层当前的基础姿态（stand / freeIdle / pinnedStill）。
     *
     * 与 [poseOverride] 分工：poseOverride 只放「走/被拖/被扔/下落」这类瞬时动作，
     * 静止时的基础姿态放这里。空闲阶段渲染层优先用它 —— 否则三种模式在没对话时
     * 长得一模一样，用户根本看不出「固定位置」和「自由漂浮」的区别。
     */
    var basePose by mutableStateOf("stand")

    /** 当前位置模式，物理层与待机小动作池都按它取（设置页/长按菜单都会改）。 */
    var placeMode by mutableStateOf("physics")

    /** 宠物包声明的互动动作列表（点宠物弹出的菜单内容），由渲染层回填。 */
    var interactions by mutableStateOf<List<PetPack.Interaction>>(emptyList())

    /** 宠物包显示名（菜单标题用），由渲染层回填，回填前用包 id 兜底。 */
    var packName by mutableStateOf("大肥鱼")

    /** 宠物包里的全部动画名（自定义互动选动画时用），由渲染层回填。 */
    var animationNames by mutableStateOf<List<String>>(emptyList())

    /** 取某模式的基础姿态动画名，包里没声明时退回 stand。 */
    fun baseActionFor(mode: String): String = baseActionByMode[mode] ?: "stand"

    val isBusy: Boolean get() = phase != PetPhase.IDLE

    fun onListening() {
        phase = PetPhase.LISTENING
        toolName = null
        celebrate = null
        listening = true
        speaking = false
    }
    fun onThinking(tool: String? = null) {
        phase = if (tool.isNullOrBlank()) PetPhase.THINKING else PetPhase.TOOL_CALLING
        toolName = tool
        celebrate = null
        listening = false
        speaking = false
    }
    fun onGenerating() {
        phase = PetPhase.GENERATING
        toolName = null
        celebrate = null
    }
    fun onSpeaking() {
        phase = PetPhase.SPEAKING
        toolName = null
        celebrate = null
        listening = false
        speaking = true
    }
    fun onDone(summary: String? = null) {
        phase = PetPhase.DONE
        toolName = null
        listening = false
        speaking = false
        celebrate = summary?.takeIf { it.isNotBlank() } ?: "回复完成"
    }
    fun onIdle(text: String = "点我说话") {
        phase = PetPhase.IDLE
        toolName = null
        listening = false
        speaking = false
        celebrate = null
        status = text
    }
    fun onInteract(label: String) {
        phase = PetPhase.PERFORMING
        toolName = null
        status = label
        celebrate = null
    }
}

/** STT 引擎来源。端侧 Sherpa-NCNN 按用户裁定跳过。 */
object SttSource {
    const val SYSTEM = "system"   // android.speech.SpeechRecognizer
    const val CLOUD = "cloud"     // OpenAI 兼容 /audio/transcriptions
}

/** 语音服务动作（通知栏 / 设置页 / 顶栏菜单统一入口）。 */
object VoicePetActions {
    const val ACTION_TOGGLE = "com.seltran.voicepet.TOGGLE"
    const val ACTION_SHOW = "com.seltran.voicepet.SHOW"
    const val ACTION_HIDE = "com.seltran.voicepet.HIDE"
    const val ACTION_START_TALK = "com.seltran.voicepet.START_TALK"
    const val ACTION_STOP = "com.seltran.voicepet.STOP"
    const val ACTION_REFRESH = "com.seltran.voicepet.REFRESH"
    const val EXTRA_SOURCE = "source"
}
