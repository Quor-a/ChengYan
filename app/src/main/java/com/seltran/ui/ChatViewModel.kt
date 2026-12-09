package com.seltran.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seltran.data.ApiProfile
import com.seltran.data.AssistantPreset
import com.seltran.data.ChatStore
import com.seltran.data.Conversation
import com.seltran.data.Message
import com.seltran.core.model.toProfile
import com.seltran.data.ApiProviderType
import com.seltran.data.ModelConfig
import com.seltran.data.SettingsStore
import com.seltran.net.OpenAiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatViewModel(
    private val appContext: android.content.Context,
    private val settings: SettingsStore,
    private val chats: ChatStore,
) : ViewModel() {

    private val client = OpenAiClient()

    /** 工具调用之间的间隔：让 AI 的工具执行过程可见、不瞬间刷完（单位 ms）。 */
    private val TOOL_GAP_MS = 320L

    /**
     * 🔴 流式重组节流：每个 token 都触发一次 Compose 全量重组会让主线程 ANR（真机已复现）。
     * 流式期间最多每 80ms 刷新一次；工具完成/流结束等关键点强制刷新。
     */
    private var lastUiRefreshMs = 0L
    private fun refreshUi(c: Conversation, force: Boolean = false, apply: (() -> Unit)? = null) {
        // 🔴 数据写入绝不能受节流限制。旧实现把 apply 放在 80ms 节流里，
        //    流式期间落在节流窗口内的 delta 全部被丢弃（contentBuf 在涨、ai.content 不跟），
        //    直到下一个通过的 chunk 才一次跳过去 —— 用户看到的就是「内容被收回 / 一顿一顿」。
        //    现在 apply 每次都执行，只把「触发重组」节流。
        apply?.invoke()
        val now = System.currentTimeMillis()
        if (force || now - lastUiRefreshMs >= 80) {
            lastUiRefreshMs = now
            current = c
        }
    }

    // ---- 上游 云模型配置层（完整移植自 开源上游 core/model） ----
    val seltranConfigRepo = com.seltran.core.model.SeltranModelConfigRepository(appContext)
    val seltranProfileRepo = com.seltran.core.model.SeltranSavedProfileRepository(appContext)
    val seltranCustomProviderRepo = com.seltran.core.model.SeltranCustomProviderRepository(appContext)
    val seltranMultiProviderRepo = com.seltran.core.model.SeltranMultiProviderRepository(appContext)

    // ---- 灵魂卡（语义移植自 上游 SeltranPersonaViewModel）----
    val soulRepo = com.seltran.data.SoulRepository(appContext)
    var souls by mutableStateOf<List<com.seltran.data.SoulCard>>(emptyList())
        private set
    // 🔴 全局激活的灵魂（绝对生效）：新对话一律绑定它；点灵魂卡=激活（上游 setActive 语义）
    var activeSoulId by mutableStateOf("")
        private set
    fun setActiveSoul(card: com.seltran.data.SoulCard?) {
        activeSoulId = card?.id ?: ""
        viewModelScope.launch { soulRepo.setActiveId(activeSoulId) }
    }

    // ---- 记忆库 / 全局标签池（上游 SeltranMemoryRepository / 标签池语义）----
    val memRepo = com.seltran.data.SoulMemoryRepository(appContext)
    val tagRepo = com.seltran.data.TagPoolRepository(appContext)

    // ---- 用户资料（设置里维护；用户消息行全局显示）----
    val userRepo = com.seltran.data.UserProfileRepository(appContext)
    var userProfile by mutableStateOf(com.seltran.data.UserProfile())
        private set
    /** 各灵魂卡的记忆缓存（key=soulId），发送时同步注入。 */
    var cachedMemories by mutableStateOf<Map<String, List<com.seltran.data.SoulMemory>>>(emptyMap())
        private set
    fun reloadMemories() {
        viewModelScope.launch {
            cachedMemories = memRepo.loadAll().groupBy { it.personaId }
        }
    }

    // ---- 全局标签池缓存（结构化标签：hint 进提示词）----
    // 🔴 标签的 hint 是「这个标签该怎么说话」，必须在发消息时就能同步取到；
    //    原来提示词里只拼了标签名，标签等于装饰。
    var cachedTags by mutableStateOf<List<com.seltran.data.SoulTag>>(emptyList())
        private set
    fun reloadTags() {
        viewModelScope.launch { cachedTags = tagRepo.loadTags() }
    }

    // ---- 人格孵化----
    /** 正在孵化的卡 id（卡上转圈；同一张卡重复点被忽略）。 */
    var incubatingIds by mutableStateOf<Set<String>>(emptySet())
        private set
    /** 编辑器里「AI 孵化」的进行中标记。 */
    var distillBusy by mutableStateOf(false)
        private set
    /** 编辑器里「AI 孵化」的产出（UI 用 LaunchedEffect 消费后回填字段，再调 clearDistillDraft）。 */
    var distillDraft by mutableStateOf<com.seltran.data.IncubateDraft?>(null)
        private set
    var distillError by mutableStateOf<String?>(null)
        private set
    fun clearDistillDraft() { distillDraft = null; distillError = null }
    /** 心跳孵化总开关：开着时每轮对话结束后扫一遍卡。 */
    var heartbeatEnabled by mutableStateOf(true)
        private set
    fun updateHeartbeatEnabled(on: Boolean) {
        heartbeatEnabled = on
        viewModelScope.launch { soulRepo.setHeartbeatEnabled(on) }
    }
    fun updateUserProfile(p: com.seltran.data.UserProfile) {
        userProfile = p
        viewModelScope.launch { userRepo.save(p) }
    }

    /** 上游 风格的活跃模型配置（与下方 ModelConfig 同步）。 */
    var seltranConfig by mutableStateOf(com.seltran.core.model.SeltranModelConfig())
        private set
    /** 上游 风格的已保存预设列表。 */
    var seltranProfiles by mutableStateOf(seltranProfileRepo.loadAll())
        private set
    /** 上游 风格的用户自建供应商列表。 */
    var seltranCustomProviders by mutableStateOf(seltranCustomProviderRepo.loadAll())
        private set

    var config by mutableStateOf(ModelConfig())
        private set
    var profiles by mutableStateOf<List<ApiProfile>>(emptyList())
        private set
    var conversations by mutableStateOf<List<Conversation>>(emptyList())
        private set
    /** 当前对话：neverEqualPolicy —— 流式每次刷新点都强制重组，避免同引用赋值被结构相等吞掉。 */
    var current by mutableStateOf<Conversation?>(null, neverEqualPolicy())
        private set

    /**
     * 空对话框上那 4 张灵感卡（v1.9.80）。
     *
     * 放在 VM 而不是 `remember { }` 里，是因为用户要求「新对话 / 清空对话 / 重开 App
     * 都换一批」——前两个是 VM 行为（newConversation / clearCurrent），
     * `remember` 只认组合生命周期，清空消息时组合根本没重建，永远抽不到新的一批。
     * 这里由 VM 在三个入口主动重抽，UI 只负责画。
     */
    var welcomePicks by mutableStateOf(com.seltran.data.pickSuggestions())
        private set

    /** 再抽一批（UI 上的「换一批」）。 */
    fun rerollWelcome() { welcomePicks = com.seltran.data.pickSuggestions() }
    var streaming by mutableStateOf(false)
    /**
     * 正在流式生成的消息 id + 实时正文。
     *
     * 🔴 「AI 内容老是收回」的结构性解法：流式正文不再只存在 Message 对象里。
     *    Message 挂在 current 上，而 current 会被 conversations 的 collect 用磁盘快照
     *    整个替换（persist 后的反序列化对象、或旧快照）—— 那一刻消息对象的 content
     *    就回退了，UI 读到的自然是"变短了 / 没了"。
     *    现在 UI 优先读这两个 State：只要还在生成，显示的就是这里的最新全文，
     *    与 current 指向哪个对象无关。生成结束落盘后再清空，交回磁盘版本。
     */
    var liveMsgId by mutableStateOf(-1L)
        private set
    var liveContent by mutableStateOf("")
        private set
    /** 流刚结束、持久化尚未落盘期间禁止 collect 用旧磁盘快照覆盖内存实时内容。 */
    private var finalizing = false
        private set
    /**
     * 用户按过「停止」。置位后本次请求的**所有后续事件一律丢弃**。
     *
     * 为什么单靠 `Job.cancel()` 不够：SSE 回调在 OkHttp 自己的线程里跑，
     * 取消要等它回到挂起点才生效，中间已经进 channel 的事件仍会被 collector 收下。
     * 有这个标志，UI 和正文都不会再被推进，用户按下去就是「停了」。
     */
    @Volatile
    private var stopRequested = false
    /** 手机能力授权引导：是否已询问过（DataStore 记忆，弹一次）。 */
    var phoneAsked by mutableStateOf(true)
        private set
    /** 当前对话使用的助手（决定 system 提示词）。 */
    var assistant by mutableStateOf<AssistantPreset?>(null)
        private set

    // ---- 子 Agent（2026-12-07）----
    /** 子 Agent 任务列表（SubAgentManager 每次变更替换列表实例 → 触发重组）。 */
    var subAgents by mutableStateOf<List<com.seltran.data.SubAgentTask>>(emptyList())
        private set
    /** 非 0 = 请求打开子 Agent 对话框（ChatScreen 据此弹 SubAgentSheet）。 */
    var openSubAgentId by mutableStateOf(0L)

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    fun toastShown() { _toast.value = null }
    /** 供 UI 主动提示（已复制等）。 */
    fun showToast(msg: String) { _toast.value = msg }

    /** 手机能力：记录「已询问」，授权结果由系统对话框处理。 */
    fun markPhoneAsked() {
        phoneAsked = true
        viewModelScope.launch { com.seltran.net.PhonePrefs(appContext).setAsked() }
    }

    /** 引用回复：输入框预填（撤回时把原文填回来）。 */
    val composerPrefill = MutableStateFlow<String?>(null)

    /**
     * 已引用的消息（**支持多条、AI 和自己都能引用**）。
     * 点消息的「引用」即 toggle 加入/移出；ComposerBar 上方显示引用 chips。
     * 发送时由 send() 统一拼进消息正文，然后清空。
     */
    private val _quotedMessages = MutableStateFlow<List<Message>>(emptyList())
    val quotedMessages: StateFlow<List<Message>> = _quotedMessages.asStateFlow()

    fun toggleQuote(msg: Message) {
        _quotedMessages.value = if (_quotedMessages.value.any { it.id == msg.id })
            _quotedMessages.value.filterNot { it.id == msg.id }
        else _quotedMessages.value + msg
    }

    fun removeQuote(id: Long) {
        _quotedMessages.value = _quotedMessages.value.filterNot { it.id == id }
    }

    fun clearQuotes() { _quotedMessages.value = emptyList() }

    private var streamJob: Job? = null

    init {
        // 定时任务/AI 后台要在**没有 UI 事件**的情况下驱动会话（到点往会话里写一条指令并让 AI 执行），
        // 而它们拿不到 Compose 的 ViewModel 实例 —— 这里挂一个弱引用，让自动化侧能取到当前会话。
        attachHub(this)
        viewModelScope.launch { config = settings.config.first() }
        viewModelScope.launch { profiles = settings.profiles.first() }
        viewModelScope.launch {
            souls = soulRepo.loadAll()
            activeSoulId = soulRepo.activeId().ifBlank { com.seltran.data.SoulRepository.BUILTIN_ID }
            if (soulRepo.activeId().isBlank()) soulRepo.setActiveId(activeSoulId)
        }
        viewModelScope.launch { userProfile = userRepo.load() }
        reloadMemories()
        reloadTags()
        viewModelScope.launch {
            heartbeatEnabled = soulRepo.heartbeatEnabled()
        }
        viewModelScope.launch { phoneAsked = com.seltran.net.PhonePrefs(appContext).asked() }
        // 子 Agent（2026-12-07）：注册 UI 刷新与交付回调。
        // 交付回调 = 「子 Agent 结束不静默」的落地点：完成/失败/停止都把结果
        // 写成主对话里的可见气泡（交付卡），并 toast 一次。
        viewModelScope.launch {
            com.seltran.data.SubAgentManager.ensureLoaded(appContext)
            subAgents = com.seltran.data.SubAgentManager.tasks.toList()
        }
        com.seltran.data.SubAgentManager.onUpdate = {
            subAgents = com.seltran.data.SubAgentManager.tasks.toList()
        }
        com.seltran.data.SubAgentManager.onDeliver = { convId, task ->
            deliverSubAgentResult(convId, task)
        }
        // 加载 上游 配置层并同步到既有 ModelConfig；同时把预设登记进多提供商仓库（故障转移用）
        viewModelScope.launch {
            seltranConfig = seltranConfigRepo.load()
            seltranProfiles = seltranProfileRepo.loadAll()
            seltranCustomProviders = seltranCustomProviderRepo.loadAll()
            syncFromSeltran(seltranConfig)
            seltranProfiles.forEach { p ->
                seltranMultiProviderRepo.addConfig(com.seltran.core.model.SeltranProviderConfig(
                    id = p.id, name = p.name,
                    providerType = com.seltran.core.model.ApiProviderType.fromProviderTypeId(p.provider)
                        ?: com.seltran.core.model.ApiProviderType.OPENAI_GENERIC,
                    baseUrl = p.baseUrl, apiKey = p.apiKey, defaultModel = p.model,
                    priority = seltranProfiles.indexOfFirst { it.id == p.id }
                ))
            }
        }
        viewModelScope.launch {
            chats.conversations.collect { list ->
                conversations = list
                // 🔴 流式期间禁止用磁盘快照替换 current：persist() 异步落盘后 collect 会用
                //    反序列化的新 Conversation 对象覆盖内存里正在流式写入的对象，
                //    ai.content 的进度被定格/回退（"正常内容被收回"真因）。
                //    流结束 finally 会 refreshUi(force) 用实时对象重新对齐。
                val live = current
                if ((streaming || finalizing) && live != null) {
                    // 只同步列表供抽屉展示，current 保持内存实时对象不动
                    return@collect
                }
                live?.let { c -> current = list.firstOrNull { it.id == c.id } ?: c }
                    ?: run {
                        // 启动恢复：指向最近更新的对话（有消息才算有记录）
                        list.filter { it.messages.isNotEmpty() }.maxByOrNull { it.updated }?.let { current = it }
                    }
            }
        }
    }

    fun saveConfig(c: ModelConfig) {
        config = c
        viewModelScope.launch { settings.save(c) }
    }

    /* ---------- 上游 配置层：保存 / 同步 / 预设 / 自建供应商 ---------- */

    /** 上游 语义下的有效上下文窗口：contextWindow / modelContextLength / maxInputTokens 取较小值（0 视为不设限）。 */
    fun effectiveContextWindow(q: com.seltran.core.model.SeltranModelConfig): Int =
        listOfNotNull(
            q.contextWindow.takeIf { it > 0 },
            q.modelContextLength.takeIf { it > 0 },
            q.maxInputTokens.takeIf { it > 0 },
        ).minOrNull() ?: 1048576

    /** 把 上游 活跃配置同步到 Seltran 既有 ModelConfig（流式客户端消费）。 */
    private fun syncFromSeltran(q: com.seltran.core.model.SeltranModelConfig) {
        config = config.copy(
            url = q.baseUrl, key = q.apiKey, model = q.model,
            temperature = q.temperature,
            maxTokens = q.maxTokens, enableTools = q.enableTools,
            contextWindow = effectiveContextWindow(q),
            // 🔴 内置服务商接线（2026-12-07）：服务商选择必须进请求链路。
            //    之前这里漏了 providerType → ModelConfig.provider 永远停在 OPENAI_GENERIC，
            //    ReasoningEngine ④ 按服务商兜底、MiMo 协议分支全部失效（"内置了不接线"）。
            //    两侧枚举名集合已对齐（data.ApiProviderType ≡ core.model.ApiProviderType 35 值），
            //    valueOf 不会再静默回退。
            providerType = q.provider
        )
        viewModelScope.launch { settings.save(config) }
    }

    /** 保存 上游 活跃配置（等价 SeltranModelConfigRepository.save + 内存同步）。 */
    fun saveSeltranConfig(q: com.seltran.core.model.SeltranModelConfig) {
        seltranConfig = q
        seltranConfigRepo.save(q)
        syncFromSeltran(q)
    }

    /** 保存当前配置为命名预设（QurSavedProfile.toProfile）。 */
    fun saveSeltranProfile(name: String) {
        val p = seltranConfig.toProfile(name)
        seltranProfileRepo.save(p)
        seltranProfiles = seltranProfileRepo.loadAll()
        seltranMultiProviderRepo.addConfig(com.seltran.core.model.SeltranProviderConfig(
            id = p.id, name = p.name,
            providerType = com.seltran.core.model.ApiProviderType.fromProviderTypeId(p.provider)
                ?: com.seltran.core.model.ApiProviderType.OPENAI_GENERIC,
            baseUrl = p.baseUrl, apiKey = p.apiKey, defaultModel = p.model,
            priority = seltranProfiles.indexOfFirst { it.id == p.id }
        ))
        _toast.value = "已保存档案「$name」"
    }

    /** 应用预设（SeltranSavedProfileRepository.applyToConfig）。 */
    fun applySeltranProfile(p: com.seltran.core.model.SeltranSavedProfile) {
        seltranProfileRepo.applyToConfig(p, seltranConfigRepo)
        seltranConfig = seltranConfigRepo.load()
        syncFromSeltran(seltranConfig)
        _toast.value = "已切换到「${p.name.ifBlank { p.model }}」"
    }

    /**
     * 只换**当前配置**里的模型名，其余（Base URL / API Key / 上下文窗口 / 压缩阀值 / 工具开关…）一律不动。
     *
     * 这是「手动拉模型」那条链路用的：用户从接入点拉回一串可用模型，点哪个就用哪个，
     * 不能因为换了个模型名就把整份配置重置一遍。
     *
     * @param contextLength 接入点返回的该模型真实上下文长度；0 = 未返回，保持原值不动。
     */
    fun setCurrentModel(model: String, contextLength: Int = 0) {
        val m = model.trim()
        if (m.isBlank()) return
        val cur = seltranConfig
        if (m == cur.model && (contextLength <= 0 || contextLength == cur.modelContextLength)) return
        saveSeltranConfig(
            cur.copy(
                model = m,
                modelContextLength = if (contextLength > 0) contextLength else cur.modelContextLength,
            )
        )
        _toast.value = "已切到模型「$m」"
    }

    fun deleteSeltranProfile(id: String) {
        seltranProfileRepo.delete(id)
        seltranProfiles = seltranProfileRepo.loadAll()
        seltranMultiProviderRepo.removeConfig(id)
    }

    /** 添加用户自建供应商（SeltranCustomProviderRepository.upsert）。 */
    fun addCustomProvider(name: String, baseUrl: String, defaultModel: String) {
        val p = com.seltran.core.model.SeltranCustomProvider(
            id = java.util.UUID.randomUUID().toString(),
            name = name, baseUrl = baseUrl.trim().trimEnd('/'),
            defaultModel = defaultModel.trim()
        )
        seltranCustomProviderRepo.upsert(p)
        seltranCustomProviders = seltranCustomProviderRepo.loadAll()
        _toast.value = "已添加供应商「$name」"
    }

    fun deleteCustomProvider(id: String) {
        seltranCustomProviderRepo.delete(id)
        seltranCustomProviders = seltranCustomProviderRepo.loadAll()
    }

    /**
     * 切到某个「自建供应商」：回填它的 Base URL / 默认模型，厂商标记为 OTHER。
     * 模型面板里 `__custom__` 那条分支 —— 选供应商是**整套切换**
     * 和「只换模型名」是两条不同的路，不能混。
     */
    fun applyCustomProvider(cp: com.seltran.core.model.SeltranCustomProvider) {
        val cur = seltranConfig
        saveSeltranConfig(
            cur.copy(
                provider = "OTHER",
                customProviderName = cp.name,
                baseUrl = cp.baseUrl.trim().trimEnd('/'),
                model = cp.defaultModel.ifBlank { cur.model },
                // 换了接入点，旧接入点拉回来的模型上下文长度不能再沿用
                modelContextLength = 0,
            )
        )
        _toast.value = "已切换到供应商「${cp.name}」"
    }

    /** 选中模型后回填其真实上下文长度（等价 SeltranModelContextLength 回填逻辑）。 */
    fun applyModelContextLength(cl: Int) {
        if (cl > 0 && seltranConfig.modelContextLength != cl) {
            saveSeltranConfig(seltranConfig.copy(modelContextLength = cl))
        }
    }

    /* ---------- 供应商档案 ---------- */
    fun saveProfile(name: String) {
        val p = ApiProfile(
            System.currentTimeMillis(), name,
            providerType = ApiProviderType.detectFromUrl(config.url).name,
            url = config.url, key = config.key, model = config.model,
            priority = profiles.size
        )
        profiles = profiles.filterNot { it.name == name } + p
        viewModelScope.launch { settings.saveProfiles(profiles) }
        _toast.value = "已保存档案「$name」"
    }

    fun deleteProfile(id: Long) {
        profiles = profiles.filterNot { it.id == id }
        viewModelScope.launch { settings.saveProfiles(profiles) }
    }

    fun applyProfile(p: ApiProfile) {
        saveConfig(ModelConfig(
            url = p.url, key = p.key, model = p.model,
            sysPrompt = config.sysPrompt, temperature = config.temperature,
            thinking = config.thinking, providerType = p.providerType,
            maxTokens = config.maxTokens, enableTools = config.enableTools,
            contextWindow = config.contextWindow
        ))
        _toast.value = "已切换到「${p.name}」"
    }

    /** 健康记录：成功/失败后更新对应提供商（SeltranMultiProviderRepository.updateHealthStatus）。 */
    private fun markProfile(url: String, ok: Boolean) {
        val id = seltranMultiProviderRepo.getAllConfigs().firstOrNull { it.baseUrl == url }?.id ?: return
        seltranMultiProviderRepo.updateHealthStatus(
            id,
            if (ok) com.seltran.core.model.SeltranProviderConfig.HealthStatus.HEALTHY
            else com.seltran.core.model.SeltranProviderConfig.HealthStatus.FAILED,
            if (ok) "" else "请求失败"
        )
    }

    /** 故障转移候选（SeltranMultiProviderRepository.getNextProvider，FAST_FAIL 策略）。 */
    private fun failoverCandidate(failedUrl: String): com.seltran.core.model.SeltranProviderConfig? {
        val curId = seltranMultiProviderRepo.getAllConfigs().firstOrNull { it.baseUrl == failedUrl }?.id
        return seltranMultiProviderRepo.getNextProvider(curId)
    }

    /* ---------- 灵魂卡（上游 灵魂注入语义） ---------- */
    fun saveSoul(card: com.seltran.data.SoulCard) {
        viewModelScope.launch {
            soulRepo.save(card)
            souls = soulRepo.loadAll()
            _toast.value = "已保存灵魂卡「${card.name}」"
        }
    }

    fun deleteSoul(id: String) {
        viewModelScope.launch {
            soulRepo.delete(id)
            souls = soulRepo.loadAll()
            conversations.filter { it.soulId == id }.forEach { it.soulId = "" }
            persist()
        }
    }

    /* ---------- 人格孵化 ---------- */

    /**
     * 孵化用的模型配置：主模型；若「功能模型 › 人格孵化」绑了独立模型则覆盖。
     * `resolveConfig(PERSONA_INCUBATE, cfg)`。
     */
    private fun incubateCfg(): ModelConfig {
        val base = config
        val b = runCatching {
            com.seltran.core.model.SeltranFunctionModelConfigRepository(appContext)
                .getBinding(com.seltran.core.model.SeltranFunctionType.PERSONA_INCUBATE)
        }.getOrNull() ?: return base
        if (b.useGlobal) return base
        return base.copy(
            model = b.model.ifBlank { base.model },
            url = b.baseUrl.ifBlank { base.url },
            key = b.apiKey.ifBlank { base.key },
        )
    }

    /**
     * 编辑器里的「AI 孵化」：按名字 + 描述 + 标签蒸馏一份设定，**不落库**，
     * 由编辑器回填到四个输入框，用户看过再保存。
     */
    fun distillSoulDraft(name: String, description: String, tagNames: List<String>) {
        if (distillBusy) return
        val nm = name.trim()
        if (nm.isBlank() && description.isBlank()) {
            distillError = "先填名称或一句话描述，否则没东西可孵化"
            return
        }
        distillBusy = true
        distillDraft = null
        distillError = null
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = incubateCfg()
            if (cfg.key.isBlank()) {
                distillError = "请先在「模型」设置里填写 API Key"
                distillBusy = false
                return@launch
            }
            val tags = runCatching { tagRepo.resolve(tagNames) }.getOrDefault(emptyList())
            val raw = runCatching {
                kotlinx.coroutines.withTimeout(60_000) {
                    client.complete(cfg.copy(maxTokens = 900), com.seltran.data.SoulIncubator.buildDistillPrompt(nm, description.trim(), tags), 900)
                }.getOrNull()
            }.getOrNull()
            val draft = raw?.let { com.seltran.data.SoulIncubator.parseDistill(it) }
            if (draft == null) {
                distillError = if (raw.isNullOrBlank()) "孵化失败：模型没有返回内容（检查网络 / API 配置）"
                else "孵化失败：返回内容解析不出设定。原始输出：${raw.take(160)}"
            } else {
                distillDraft = draft
            }
            distillBusy = false
        }
    }

    /**
     * 对单张卡孵一次（卡上的 ❤ 按钮与心跳共用）。
     * 两条路径：
     * - **已建立**（有灵魂画像或有记忆）→ 学习契约：产出画像增量 + 待学清单 + 记忆事实，
     *   **绝不重写已有设定**（那会把它长出来的东西冲掉）。
     * - **全新**（两样都空）→ 蒸馏设定，只写进 incubation 备忘，等用户自己决定是否采用。
     */
    fun incubateSoul(card: com.seltran.data.SoulCard) {
        if (card.id in incubatingIds) return
        incubatingIds = incubatingIds + card.id
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cfg = incubateCfg()
                if (cfg.key.isBlank()) {
                    withContext(Dispatchers.Main) { _toast.value = "孵化需要先配置 API Key" }
                    return@launch
                }
                val memories = runCatching { memRepo.loadForPersona(card.id) }.getOrDefault(emptyList())
                val established = card.soul.isNotBlank() || memories.isNotEmpty()
                if (established) {
                    val raw = runCatching {
                        kotlinx.coroutines.withTimeout(90_000) {
                            client.complete(
                                cfg.copy(maxTokens = 1200),
                                com.seltran.data.SoulIncubator.buildEvolutionPrompt(card, memories),
                                1200,
                            )
                        }.getOrNull()
                    }.getOrNull()
                    if (raw.isNullOrBlank()) {
                        withContext(Dispatchers.Main) { _toast.value = "孵化失败：模型没有返回内容" }
                        return@launch
                    }
                    val out = com.seltran.data.SoulIncubator.parseEvolution(raw)
                    val now = System.currentTimeMillis()
                    // 重新读一次最新卡，避免把并发编辑覆盖掉
                    val latest = soulRepo.loadAll().firstOrNull { it.id == card.id } ?: card
                    val oldAuto = com.seltran.data.SoulEvolution.extractAuto(latest.soul)
                        .lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
                    val newSoul = if (out.soulDelta.isEmpty()) latest.soul else
                        com.seltran.data.SoulEvolution.composeSoul(
                            latest.soul,
                            (oldAuto + out.soulDelta).distinct().takeLast(30),
                        )
                    soulRepo.save(
                        latest.copy(
                            soul = newSoul,
                            soulUpdatedAt = if (newSoul != latest.soul) now else latest.soulUpdatedAt,
                            openItems = if (out.openItems.isNotEmpty())
                                out.openItems.joinToString("\n") { "- $it" } else latest.openItems,
                            incubation = com.seltran.data.SoulIncubator.appendMemo(
                                latest.incubation, com.seltran.data.SoulIncubator.buildLearnMemo(out, now),
                            ),
                            lastIncubatedAt = now,
                        ),
                    )
                    out.facts.forEach { fact ->
                        memRepo.add(
                            com.seltran.data.SoulMemory(
                                id = java.util.UUID.randomUUID().toString(),
                                personaId = card.id,
                                group = "进化沉淀",
                                title = fact.take(40),
                                content = fact,
                                updatedAt = now,
                            ),
                        )
                    }
                    withContext(Dispatchers.Main) {
                        souls = soulRepo.loadAll()
                        reloadMemories()
                        _toast.value = when {
                            out.isEmpty -> "这次没孵化出新的东西（对话素材还不够）"
                            out.openItems.isNotEmpty() -> "孵化完成：新增 ${out.soulDelta.size} 条画像、${out.openItems.size} 条学习计划"
                            else -> "孵化完成：新增 ${out.soulDelta.size} 条画像"
                        }
                    }
                } else {
                    val tags = runCatching { tagRepo.resolve(card.tags) }.getOrDefault(emptyList())
                    val raw = runCatching {
                        kotlinx.coroutines.withTimeout(60_000) {
                            client.complete(
                                cfg.copy(maxTokens = 900),
                                com.seltran.data.SoulIncubator.buildDistillPrompt(card.name, card.description, tags),
                                900,
                            )
                        }.getOrNull()
                    }.getOrNull()
                    val draft = raw?.let { com.seltran.data.SoulIncubator.parseDistill(it) }
                    if (draft == null) {
                        withContext(Dispatchers.Main) { _toast.value = "孵化失败：模型没有返回可用的设定" }
                        return@launch
                    }
                    val now = System.currentTimeMillis()
                    val latest = soulRepo.loadAll().firstOrNull { it.id == card.id } ?: card
                    soulRepo.save(
                        latest.copy(
                            incubation = com.seltran.data.SoulIncubator.appendMemo(
                                latest.incubation,
                                com.seltran.data.SoulIncubator.buildMemo(latest.name, draft, now),
                            ),
                            lastIncubatedAt = now,
                        ),
                    )
                    withContext(Dispatchers.Main) {
                        souls = soulRepo.loadAll()
                        _toast.value = "孵化完成：设定写进了这张卡的「孵化灵感」，看中了再保存到角色设定"
                    }
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { _toast.value = "孵化失败：${t.message ?: t.javaClass.simpleName}" }
            } finally {
                withContext(Dispatchers.Main) { incubatingIds = incubatingIds - card.id }
            }
        }
    }

    /**
     * 心跳扫描：每轮对话结束后，对距上次孵化超过 1 小时的卡补一次。
     * 与上游的一处收敛：**跳过本轮对话绑定的卡** —— 它刚被 [afterTurnSoulMaintenance]
     * 按轮数走过进化，再跑一遍孵化等于同一份素材问两次模型。
     * 另外只扫「正在用或用过」的卡（有画像 / 有记忆 / 是当前激活卡），
     * 否则 8 张内置卡会每小时各烧一次调用。
     */
    private fun pulseIncubation(currentSoulId: String) {
        if (!heartbeatEnabled) return
        val now = System.currentTimeMillis()
        souls.filter { s ->
            s.id != currentSoulId &&
                now - s.lastIncubatedAt > com.seltran.data.HEARTBEAT_MIN_GAP_MS &&
                (s.soul.isNotBlank() || s.lastIncubatedAt > 0L || s.id == activeSoulId)
        }.forEach { incubateSoul(it) }
    }

    /** 用一张灵魂卡（或 null=不使用）开新对话；对话记住自己的灵魂。 */
    fun startWithSoul(card: com.seltran.data.SoulCard?) {
        setActiveSoul(card)   // 激活 = 全局默认（上游：点卡即激活）
        newConversation()
        if (card != null) current?.title = "新对话 · ${card.name}"
        persist()
    }

    /* ---------- 助手（保留兼容） ---------- */
    fun startWithAssistant(a: AssistantPreset?) {
        assistant = a
        newConversation()
        current?.assistantName = a?.name
        if (a != null) current?.title = "新对话 · ${a.name}"
        persist()
    }

    /* ---------- 对话 ---------- */
    fun newConversation() {
        val now = System.currentTimeMillis()
        // 🔴 新对话绝对绑定当前激活灵魂（点卡激活后，AI 绝对按该角色回答）
        val c = Conversation(id = com.seltran.data.IdGen.next(), title = "新对话", created = now,
            soulId = activeSoulId)
        current = c
        conversations = conversations + c
        rerollWelcome()
        persist()
    }

    fun pick(id: Long) {
        // 切到一条空对话 = 回到欢迎页 → 顺手换一批灵感，免得每次看到同样四张
        val target = conversations.firstOrNull { it.id == id }
        if (target != null && target.messages.isEmpty()) rerollWelcome()
        current = target
        // 恢复该对话的助手
        val name = current?.assistantName
        assistant = com.seltran.data.DEFAULT_ASSISTANTS.firstOrNull { it.name == name }
    }

    fun deleteAllConversations() {
        conversations = emptyList()
        current = null
        rerollWelcome()
        persist()
    }

    fun deleteConversation(id: Long) {
        conversations = conversations.filterNot { it.id == id }
        if (current?.id == id) { current = null; rerollWelcome() }
        persist()
    }

    fun clearCurrent() {
        val c = current ?: return
        c.messages.clear()
        c.title = "新对话"
        c.updated = System.currentTimeMillis()
        rerollWelcome()
        persist()
        current = null
        current = c
    }

    fun deleteMessage(msg: Message) {
        val c = current ?: return
        c.messages.remove(msg)
        if (c.messages.isEmpty()) rerollWelcome()
        persist()
        current = null; current = c
    }

    /**
     * 撤回自己发的消息：删掉这条**以及它后面所有消息**（AI 已输出的回复一起撤回），
     * 并把原正文填回输入框供重新编辑。
     *
     * 语义：回到「我刚要发这句话」的时间点——后面的 AI 回复和后续轮次都失去前提，
     * 留着只会让对话错位。用户明确要求「AI 已经输出一起撤回，对话框重新编辑」。
     */
    fun recallMessage(msg: Message) {
        if (streaming) return
        val c = current ?: return
        val idx = c.messages.indexOf(msg)
        if (idx < 0 || msg.role != "user") {
            _toast.value = "只能撤回自己发的消息"
            return
        }
        val recalledText = msg.content
        while (c.messages.size > idx) c.messages.removeAt(c.messages.size - 1)
        c.updated = System.currentTimeMillis()
        persist()
        current = null; current = c
        composerPrefill.value = recalledText   // 填回输入框重新编辑
        _toast.value = "已撤回，内容已填回输入框"
    }

    /* ---------- 发送 ---------- */
    fun send(
        text: String,
        images: List<String> = emptyList(),
        attachments: List<com.seltran.data.Attachment> = emptyList(),
    ) {
        if (streaming) return
        if (!config.configured) { _toast.value = "请先在设置中完成模型配置"; return }
        // 🔴 新一轮开始复位 speak 标记：
        //    否则上一轮对话框调 speak 置位的标记没被语音宠物消费，会残留到下一轮，
        //    把下一轮的自动朗读误判成「已让位」而跳过，表现为“有时不朗读”。
        com.seltran.voicepet.core.TtsHolder.speakToolFiredThisTurn = false
        val c = current ?: run { newConversation(); current!! }
        val now = System.currentTimeMillis()
        if (c.messages.isEmpty()) c.title = text.replace("\n", " ").trim().take(18)
        // 🔴 用户选中的技能全文**不再写进消息对象**。
        //    旧实现把 attachedBlock 拼进 wireText 再 c.messages.add(...) ——
        //    结果整篇技能正文被当成用户消息上屏，用户在对话框里看到一大坨指令，
        //    而且落库后每轮都要靠字符串切分去剥。现在正文只保存在 c.selectedSkills，
        //    由 historyUpTo 在「发给模型的那一刻」拼到最后一条 user 消息上。
        // 🔴 多选引用：把引用的消息（AI 或自己都行）拼成引用块放在正文前，
        //    用户能在气泡里看到引了谁，AI 也能在上下文里看到。发完即清空引用。
        val quotes = _quotedMessages.value
        val wireText = if (quotes.isEmpty()) text else buildString {
            append("【引用 ${quotes.size} 条】\n")
            quotes.forEach { q ->
                val who = if (q.role == "user") "我" else "AI"
                append("> $who：${q.content.replace("\n", " ").take(160)}\n")
            }
            append("\n").append(text)
        }
        c.messages.add(Message(
            com.seltran.data.IdGen.next(), "user", wireText, now,
            images = images,
            attachments = attachments,
        ))
        clearQuotes()
        c.updated = now
        request(c, historyUpTo(c, c.messages.lastIndex))
    }

    fun regenerate(msg: Message) {
        if (streaming) return
        if (!config.configured) { _toast.value = "请先在设置中完成模型配置"; return }
        val c = current ?: return
        val idx = c.messages.indexOf(msg)
        if (idx <= 0) return
        var j = idx
        while (j > 0 && c.messages[j].role != "user") j--
        while (c.messages.size > j + 1) c.messages.removeAt(c.messages.size - 1)
        request(c, historyUpTo(c, c.messages.lastIndex))
    }

    /**
     * 打断（停止生成）。
     *
     * 🔴 旧实现只有 `streamJob?.cancel()`，被用户判定为「点击没有用」，原因是三步全是异步的：
     *   ① `Job.cancel()` 只是**请求**取消，真正生效要等最近的挂起点（OkHttp 的 SSE 回调
     *      跑在自己的 IO 线程里，正卡在 `trySendBlocking` 时不会立刻让出）；
     *   ② 状态翻牌（`streaming = false`）写在 `finally` 里，取消晚了按钮就一直还是「停止」；
     *   ③ `finally` 里还有一次 `delay(120)`，Job 已被取消 → 它立刻抛 CancellationException，
     *      于是 `finalizing = false` 永远不执行，收尾被卡在半路。
     *   结果就是用户按了停止，按钮不变、内容继续往外冒。
     *
     * 现在：**先把 UI 状态改掉**（用户看到按钮立刻变回「发送」），再用 [stopRequested]
     * 让后续事件一律丢弃，最后才取消 Job。落库/对齐仍交给 `finally`（那里改用
     * NonCancellable 收尾），所以不会出现「停止后正文被磁盘快照换掉」的老问题。
     */
    fun stop() {
        if (!streaming && streamJob == null) return
        stopRequested = true
        // 顺序关键：先立起 finalizing 再关 streaming，否则 collect 会用还没写入最终正文的
        // 磁盘快照覆盖 current —— 那正是「AI 输出被收回」的老 bug。
        finalizing = true
        streaming = false
        runCatching { streamJob?.cancel() }
        streamJob = null
        // 打上「本轮被用户中止」的标记；正文保持原样（可能是空的，也可能是写了一半）。
        // 🔴 不再往 content 里塞 `（已停止生成）`：那句文案会被复制、导出、回灌给模型，
        //    本来就不该出现在正文里。UI 侧给 stopped 渲染专门的「已停止」组件。
        //    只标 liveMsgId 那一条 —— 否则「还没生成出 AI 消息就按停止」会把上一条
        //    早已完成的回复标成中止。
        runCatching {
            val c = current ?: return@runCatching
            val m = c.messages.lastOrNull() ?: return@runCatching
            if (m.role == "assistant" && m.id == liveMsgId && !m.stopped) {
                m.stopped = true
                refreshUi(c, force = true)
            }
        }
    }

    /* ---------- 编辑 / 重命名 / 导出 ---------- */
    fun editAndResend(msg: Message, newText: String) {
        if (streaming) return
        val c = current ?: return
        val idx = c.messages.indexOf(msg)
        if (idx < 0) return
        msg.content = newText
        while (c.messages.size > idx + 1) c.messages.removeAt(c.messages.size - 1)
        if (c.messages.size == 1) c.title = newText.replace("\n", " ").trim().take(18)
        c.updated = System.currentTimeMillis()
        request(c, historyUpTo(c, idx))
    }

    fun renameConversation(id: Long, title: String) {
        conversations.firstOrNull { it.id == id }?.let {
            it.title = title.ifBlank { "新对话" }
            it.updated = System.currentTimeMillis()
            persist()
            current = null; current = it
        }
    }

    fun exportCurrent(): String? {
        val c = current ?: return null
        return buildString {
            appendLine("# ${c.title}")
            appendLine()
            for (m in c.messages) {
                appendLine("## ${if (m.role == "user") "你" else "Seltran"}${m.model?.let { "/$it" } ?: ""}")
                appendLine(m.content)
                appendLine()
            }
        }
    }

    /* ---------- 备份 / 恢复 ---------- */
    fun backupAll(): String = chats.export(conversations.toList())

    fun restoreBackup(text: String) {
        val restored = chats.restore(text)
        if (restored == null) {
            _toast.value = "恢复失败：文件格式不正确"
            return
        }
        // 合并：按 id 去重，恢复的优先
        val merged = (restored + conversations).distinctBy { it.id }.sortedBy { it.created }
        conversations = merged
        viewModelScope.launch { chats.save(merged) }
        _toast.value = "已恢复 ${restored.size} 条对话"
    }

    /* ---------- 内部 ---------- */
    /**
     * 能力基线 —— **无论用哪个人格都必须注入**的工具与协议说明。
     *
     * 与人格分离是硬性设计：人格卡只决定「你是谁、怎么说话」，
     * 这里决定「你能用什么、输出什么格式」。任何一方缺失都会让模型退化成纯聊天。
     */
    private fun buildCapabilityBaseline(c: Conversation): String {
        val df = java.text.SimpleDateFormat("yyyy年M月d日 EEEE", java.util.Locale.CHINESE)
        return buildString {
            append("【回答风格】直接、诚实、专业：先给结论再给理由；结构清晰；不确定的内容明确说明；不要编造。\n")
            // 用户画像：完全来自用户在「外观与对话 → 用户资料」里自己填的内容 + AI 用 user_profile 记住的事实。
            // 默认全空时明确禁止臆造称呼，避免模型自己编一个名字出来。
            run {
                val p = userProfile
                val filled = p.addressName.isNotBlank() || p.city.isNotBlank() ||
                    p.occupation.isNotBlank() || p.birthday.isNotBlank() ||
                    p.preferences.isNotEmpty() || p.facts.isNotEmpty()
                if (filled) {
                    append("【用户画像（真实资料，别外推）】")
                    append("称呼：").append(p.addressName.ifBlank { "用户没填，不要自己称呼" }).append("；")
                    if (p.city.isNotBlank()) append("城市：").append(p.city).append("；")
                    if (p.occupation.isNotBlank()) append("职业：").append(p.occupation).append("；")
                    if (p.birthday.isNotBlank()) append("生日/纪念日：").append(p.birthday).append("；")
                    if (p.preferences.isNotEmpty()) append("偏好：").append(p.preferences.joinToString("、")).append("；")
                    if (p.facts.isNotEmpty()) append("AI 已记住：").append(p.facts.joinToString("；")).append("；")
                    append("用上面的称呼自然会用到回复里；用户没填的字段不要猜。\n")
                } else {
                    append("【用户画像】用户没有填写任何资料，不要臆造名字、城市或身份，也不要擅自起称呼。\n")
                }
            }
            append("【记住用户】用户明确说出自己的名字/偏好/长期事实时，调 user_profile(remember, fact=一句话) 记下；需要确认已知信息时调 user_profile(read)。\n")
            append("【对外 MCP】Seltran 可把自身工具表作为标准 MCP HTTP 服务暴露；地址与端口在「设置 › 域名与远程连接」里配置。问到「你能否被别的程序调用」时据此回答，不要说没有。\n")
            append("【富卡片能力】需要结构化展示时，在回复里插 ```ui-card 围栏块（内容为 JSON）。以下类型客户端有原生长相，字段照写：")
            append("· 文本/清单：note{body}、info{body}、list{items:[{title,desc}]}、kv{data}、table{headers,rows}、quote{body,author}、code{body,lang}、diff、terminal{lines}")
            append("· 数值：stat{data}、progress{value,max,label}、gauge{value,max,unit}、ring、speedometer、clock{value,label}、countdown{remaining}、timer、currency{from,to,amount,rate}、weather{city,temp,desc}")
            append("· 图表：chart{series:[{label,value}],chartType=bar|line|pie}、pie{series:[{name,value}]}、sparkline{series:[数值]}、heatmap{labels,data:[[…]]}、funnel、waterfall、stackedbar、radar{labels,series:[{values}]}、scatter{series:[{points:[[x,y]]}]}")
            append("· 可直接点的控件：button{label,command}、toggle{label,checked,command}、slider{label,value,min,max,step,unit}、counter{label,value,min,max}、rating{label,value,max}、segmented{label,options,value}、chips{label,options,value:[…]}、searchbox{placeholder}、stopwatch{label,elapsed,state}、checklist{items:[{text,done}]}、form{fields:[{label,placeholder}]}")
            append("· 布局：tabs{tabs:[{title,content}]}、accordion{items:[{title,content}]}、expandable{title,body}、groupedlist{groups:[{title,items}]}、kanban{columns:[{title,items}]}、tree{root:{label,children}}、steps{items,current}、timeline{steps:[{title,desc}]}")
            append("· 动作：actions{actions:[{label,command}]}、quickreply{options}、decision{options}、confirm{body,ok,cancel}")
            append("· 媒体/富内容：gallery|carousel{items}、media{src}、qrcode{value}、htmlpreview{html}、formula{latex}、palette{colors}、color{name,value}")
            append("公共字段 title / tone（accent|warn）。围栏名可用 ui-card / card / cards（数组=多张）。")
            append("JSON 必须合法：不要尾逗号、不要注释、不要单引号，否则客户端只能降级显示原文。")
            // 完整组件名册（102 种）：模型不必试探叫法，按名册写一次就对。
            // 名册与归一化在 UiComponentCatalog 里；渲染层对「认得出但无原生长相」的类型走通用卡兜底。
            append(com.seltran.data.UiComponentCatalog.catalogText(withSample = 3))
            append("名册里其余 40 多种（gantt/invoice/sankey/schedule/contact/map/achievement/feed/flow/hierarchy/vocab/translate…）照写即可：")
            append("客户端会按通用卡把标题、条目、表格、键值、数值、按钮都渲染出来，不会只剩一块 JSON。\n")
            append("【A2UI 富界面】需要交互式界面（面板/选项卡/流程）时输出 ```a2ui 围栏 JSON：")
            append("{\"createSurface\":{\"surfaceId\":\"s1\",\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t1\",\"b1\"]},")
            append("{\"id\":\"t1\",\"component\":\"Text\",\"text\":\"标题\",\"variant\":\"h2\"},{\"id\":\"b1\",\"component\":\"Button\",\"label\":\"确认\",\"action\":{\"name\":\"confirm\"}}]}}。")
            append("可用组件 Text/Row/Column/Card/Button/Image/Icon/Divider/TextField/CheckBox/Switch/Slider/Tabs/List/Progress/Select；动态绑定 {\"@path\":\"/dataModel/路径\"}。")
            append("根组件 id 叫 root 最稳（也可以叫别的，客户端会按「没被子节点引用的那个」自己认）；Card 里放多个子块用 children 数组，别硬塞成一个 child。")
            append("流程图/时序图用 ```mermaid；网页演示用 ```html（客户端可内联渲染并全屏）；SQL 用 ```sql（可运行）；JS/TS 用 ```js/```ts（可运行）。")
            append("【可视化小卡片】用户要「小卡片 / 卡片 / 来个天气卡」这类**单块只读**组件时，输出 ```visual-card 围栏，内容为 JSON：")
            append("{\"title\":\"今日天气 · 广州\",\"subtitle\":\"11月4日 周三\",\"emoji\":\"🌤\",\"accent\":\"#4F6BFF\",\"height\":180,\"html\":\"卡体 HTML\"}。")
            append("卡体 html 你自由写（客户端已注入 --card/--border/--muted/--accent 变量，圆角/亮暗/防超屏都由客户端处理，不要自己画卡片边框）：")
            append("布局用 flex/grid、宽度用 %；颜色主文字用 var(--ink) 或 #17191C、弱化用 var(--muted)、强调用固定 hex；图形用内联 SVG；数据用 font-family:ui-monospace。")
            append("不写 script、不引外部脚本/css。这是「单块只读」的唯一出口：要交互用 A2UI，要用户填表用 visual-popup，要问一个答案用 visual-ask，要整页排版用 aip，不要混用。")
            append("【可视化弹窗】用户要**填一张表 / 看完再操作**（多字段录入、勾选后提交、看着图点确认、把一份长内容摆到眼前再决定）时用 ```visual-popup 围栏：")
            append("{\"title\":\"新建联系人\",\"subtitle\":\"必填两项\",\"emoji\":\"📇\",\"accent\":\"#4F6BFF\",\"body\":\"一句话说明，支持 Markdown（可空）\",\"html\":\"需要自由排版时写卡体 HTML（可空，body 与 html 二选一）\",\"image_url\":\"https://…（可空）\",")
            append("\"card_title\":\"对话框小卡片标题（可空，默认用 title）\",\"card_description\":\"小卡片描述（可空）\",\"icon\":\"info|check|warning|star|person|settings|bell|code…（可空）\",\"tags\":[\"标签1\",\"标签2\"],\"progress\":0.6,\"width\":320,\"height\":520,\"timeout\":60,\"cancelable\":true,")
            append("\"inputs\":[{\"id\":\"name\",\"label\":\"姓名\",\"type\":\"text\",\"placeholder\":\"张三\",\"default_value\":\"\",\"required\":true},")
            append("{\"id\":\"tel\",\"label\":\"手机号\",\"type\":\"number\"},{\"id\":\"mail\",\"label\":\"邮箱\",\"type\":\"email\"},{\"id\":\"remark\",\"label\":\"备注\",\"type\":\"multiline\"}],")
            append("\"buttons\":[{\"label\":\"保存\",\"value\":\"save\",\"style\":\"primary\"},{\"label\":\"取消\",\"value\":\"cancel\",\"style\":\"ghost\"}]}")
            append("input 的 type：text / number / password / email / multiline；button 的 style：primary / danger / success / ghost（不写则第一个 primary、其余 ghost）。")
            append("body 支持 Markdown（**加粗**、- 列表、`代码`）；要自由排版才用 html。icon 给图标名即可（客户端会换成图标），tags 最多 3 个，progress 是 0~1，timeout 是超时秒数（到点自动关、不当作同意），width/height 是弹窗尺寸 dp（不写自适应）。")
            append("用户点按钮后客户端回一条「【弹窗】保存（save），填写：姓名=张三、手机号=138…」给你（按你给的 label 回传），你据此继续；点取消/关闭/超时则**不回传**，别当作用户已同意。")
            append("只想摆给用户看、不要任何输入时也用它：不写 inputs、buttons 只留一个「知道了」，客户端会自动补。")
            append("【可视化询问】需要用户**给出一个答案**（二选一 / 从几个里挑 / 补充一句关键信息）时用 ```visual-ask 围栏（它就是 ask_user 工具的可视化形态，两条通道等价）：")
            append("{\"title\":\"要删掉这 3 个文件吗\",\"emoji\":\"⚠️\",\"question\":\"删了就找不回来，确认吗？\",\"options\":[\"删掉\",\"先留着\"],\"allow_custom\":true,\"detail\":\"补充说明（可空）\"}")
            append("选项点了**即作答**（不必再点确认）；allow_custom=true 时用户可以自己写一句。客户端回一条「【询问回答】内容」给你；用 ask_user 工具时答案直接作为工具结果返回。一条回复最多一个询问。")
            append("区别记牢：**询问要一句话答案（visual-ask / ask_user），弹窗要一组结构化结果（visual-popup）**。需要用户同时填三个字段再用一个 popup，不要拆成三次询问。")
            append("【AIP 文档排版】要交付**成篇的排版文档**（报告/方案/说明书/周报/演示稿）时输出 ```aip 围栏，内容为 AIP v1 信封 JSON：")
            append("{\"v\":1,\"kind\":\"doc\",\"meta\":{\"title\":\"标题\",\"subtitle\":\"副标题\",\"author\":\"Seltran\"},\"theme\":{\"accent\":\"#4F6BFF\"},\"blocks\":[...]}。")
            append("blocks 可用类型：heading{level,text} / paragraph{text} / list{ordered,items[]} / table{headers[],rows[][]} / code{lang,code} / ")
            append("quote{text,cite} / callout{tone:info|warn|ok|err,title,text} / divider / image{ref,caption} / chart{chartType:bar|line|pie,title,labels[],series[{name,values[]}]} / ")
            append("steps{items[]} / timeline{items[{time,title,text}]} / section{title} / html{html}。")
            append("JSON 必须严格合法（字符串里的换行要写成 \\n）。排版由客户端负责：**不要在 aip 里再套 markdown 标记**，也不要为了排版写一堆 html 块。")
            append("所有代码一律放进对应语言围栏块，**绝不把代码裸铺在正文里**。\n")
            append("【工具使用】")
            // 「搜索来源」由用户在输入栏选定（SearchSource），决定了查资料走哪条路、结果落在哪
            when (com.seltran.data.SearchSource.current) {
                com.seltran.data.SearchSource.BROWSER -> append(
                    "查资料/新闻/事实核实用 browser 工具打开网页（用户选定的搜索来源是内置浏览器，" +
                        "结果应当落在内置浏览器里给用户看）；只是要一句事实时仍可用 web_search。"
                )
                com.seltran.data.SearchSource.OFF -> append(
                    "用户选了「不搜索」：不要主动联网查资料，直接回答；确实需要才用 web_search。"
                )
                else -> append("查资料/新闻/事实核实用 web_search（回复末尾自动生成可点击来源胶囊）；")
            }
            append("跑命令/操作文件/数据处理用 linux 工具（动手前先自检：uname -a、cat /etc/os-release）；")
            append("AI 文件产出（报告/笔记/代码交付物）写进 workspace 工具（list/read/write/mkdir/delete，用户可在输入框选手机任意文件夹）；")
            append("需要在用户看不见的后台屏上操作手机应用时用 virtual_screen —— 这块屏是给**真实应用**用的：create 建屏 → apps 看能拉哪个 → launch 把应用拉进屏（pkg 传包名）→ screenshot 看清界面 → tap/swipe/type/key 操作，坐标按该屏自身像素（先 status 看宽高）。🔴 这块屏**不是手机投屏电脑的桌面模式**：create 会临时关掉开发者选项「强制使用桌面模式」，正确形态是应用铺满整块屏。若建完仍是壁纸+自由小窗，说明该 ROM 要重启才生效，要提示用户手动关掉该开发者选项并重启，不要自己瞎操作。必须以 launch 返回的「成功/未成功 + 顶层 Activity」为准，launch 会强制全屏并回读落点。若返回未成功，说明应用还在主屏或只开了小窗，先 key HOME 再 launch 重试，然后 screenshot 核对；没确认落点前不要说「已经打开」；")
            append("特权通道只需 Shizuku / 无线调试 ADB / USB 调试 / Root **任意一个**，不需要同时开、也不需要无障碍；")
            append("要看主屏画面优先用 screenshot（截图）/ vision（看图回答）：它自动选通道 —— " +
                "用户点过「屏幕捕获」系统授权就走媒体投影（不需要任何特权），否则回落特权通道。" +
                "**两条都不通时不要直接说做不到**：先调 enable_screen_capture 弹出系统授权框让用户点「立即开始」，" +
                "授权成功后立刻就能看屏；通道状态不明用 screen_capture_status 自查；")
            append("要主动提醒用户（「提醒我…」「到点叫我」「跑完告诉我」）用 notify：" +
                "默认 mode=popup 会同时走三条通道 —— 悬浮窗卡片（盖在任何界面/锁屏之上）、通知栏留一条、" +
                "息屏时再直接拉起全屏提醒页并点亮屏幕；banner 只弹通知栏横幅；silent 只进通知栏不响不震；" +
                "fullscreen 优先锁屏全屏页。" +
                "这三条依赖的系统开关（通知 / 显示在其他应用上层 / 全屏提醒）会在调用时自动用特权通道补齐，" +
                "用户不用自己去设置里翻；万一通道和权限都缺，结果里会写明实际降级成了什么 —— " +
                "绝不要把降级说成弹窗已弹出。重复提醒（每天几点）改用 schedule_task；" +
                "🔴 **每轮回复完成时 App 已自动弹一条系统弹窗通知**（用户可在设置 › 权限里调），" +
                "所以「回完告诉我」「做完提示我」这类只需正常把结果写出来，不要再调一次 notify，" +
                "否则会连弹两条；notify 只用于「延时 / 定时 / 到点」这种本轮回复之后才发生的提醒；")
            append("看后台虚拟屏画面**必须用 virtual_screen_capture**（只截虚拟屏，绝不截主屏），不要用 phone_screen(capture) 或 screenshot；动手前先截图确认再点；它优先按 displayId 抓原尺寸画面，若结果里写 overlay-preview 则是悬浮窗缩略图，点击坐标必须先乘返回的比例换算成虚拟屏像素；tap/swipe/key 优先走 input -d，结果里会写明注入方式；通道状态不明先调 virtual_screen(channels) 自查；virtual_screen(status/top) 能看到该屏顶层 Activity，用来判断屏里到底是桌面还是应用；")
            append("控制别的设备（手机/平板/电视/模拟器）：对方开 USB 调试用数据线直连则 adb_shell(devices/usb_connect/usb_shell)；")
            append("本机已 root 时用 root_shell(check/shell) 以 root uid 执行任意命令；")
            append("已安装的 Seltran 插件 APK 用 plugin(list/launch)；")
            append("需要了解用户手机当前屏幕内容、截屏或替用户点返回/主页时用 phone_screen（read/capture/back/home/recents，同样只需上面任一通道）；")
            append("短信/通话记录等权限被系统拒绝时，让用户装好并启动 Shizuku，再用 phone_sys(shizuku_grant) 一键授权后重试；")
            append("已连接的 MCP 服务器工具以 mcp_ 前缀出现；已启用的连接器工具以 conn_ 前缀出现；用户安装的 APK 插件工具以 plugin_ 前缀出现，均可直接调用。")
            // SeltranShell：进程内直调 Android 系统接口的 shell。
            // 这段必须和 tools 里的 seltranshell 定义一起存在 —— 只注册工具不写提示词，
            // 模型不会想到用；只写提示词不注册工具，调用会直接报未知工具。
            // promptSection() 不初始化引擎（提示词在主线程拼），引擎没起来时只给能力描述。
            append("\n" + com.seltran.shell.kit.SeltranShellEngine.promptSection())
            // 🔴 v1.9.40：把**真实存在的**外部工具名写进提示词。
            //    旧提示词只说"以 mcp_ 前缀出现"——模型根本不知道到底有哪些工具，
            //    于是要么不调、要么瞎报「我没有该工具」。现在直接给清单。
            runCatching {
                val ext = com.seltran.net.ToolCatalog.defs(appContext)
                    .filter { it.source.startsWith("mcp_") || it.source.startsWith("conn_") }
                if (ext.isNotEmpty()) {
                    append("\n【当前已注册的外部工具（真实可用，直接按名调用）】")
                    append(ext.take(60).joinToString("；") { "${it.name}" })
                    if (ext.size > 60) append(" … 共 ${ext.size} 个")
                }
            }
            // 🔴 v1.9.40：这里原来调 selectedSourcesDescribe()，而那个函数和 expandSources()
            //    各算一套来源→工具映射，跟 OpenAiClient 的过滤又是第三套 —— 三处口径不同，
            //    最后谁都没对上。现在提示词与 tools 数组共用 ToolCatalog 同一份真相。
            if (c.enabledTools.isNotEmpty()) {
                val real = com.seltran.net.ToolCatalog.describeSelected(appContext, c.enabledTools)
                append("\n【本轮能力定向】用户为本对话只启用了这些能力来源，它们已注册为本轮可调用工具：")
                append(real.ifBlank { "（所选来源当前没有可用工具）" })
                append("。\n- 上面列出的工具本轮**真实存在且可直接调用**，不要因为没试过就说自己「没有该工具」；")
                append("\n- 未列出的来源一律不要尝试；若任务确实需要其它工具，用 ask_user 向用户说明并建议去设置里连接；")
                append("\n- 若上面写着「无可用工具」，说明该来源连接未生效，请如实告诉用户去 设置 › 连接器/MCP 服务 检查，不要假装调用。")
            }
            append("\n【交互铁律】遇到关键信息缺失、方案分歧或不可逆风险时，用 ask_user 向用户提问（支持候选项点选），")
            append("拿到回答后继续执行，直到任务完成或确实无法推进——不要瞎猜参数，也不要不问就结束。")
            append("\n今天的日期：" + df.format(java.util.Date()) + "。")
            append(com.seltran.data.SkillManager.promptInjection(appContext))
            // 🔴 v1.9.48：SkillStore（「Skills」页的完整技能体系）从来没进过系统提示词 ——
            //   SkillsScreen 里导入的技能 AI 完全不知道存在，`skill` 工具也就永远不会被调用，
            //   表现就是「我给它装了技能，它还是凭空想象」。这里按当前对话绑定的灵魂卡做
            //   persona 隔离注入元数据目录（全文仍按需由 skill 工具加载，不占上下文）。
            runCatching {
                val catalog = com.seltran.data.skills.SkillStore
                    .skillsCatalog(appContext, c.soulId)
                if (catalog.isNotBlank()) append("\n" + catalog)
            }
            append("\n" + com.seltran.net.connector.ConnectorCatalog.promptSection(appContext))
            // ── 人格目录（对照 上游 personaDirectorySection）─────────────────
            // 没有这段时，被问"你还有别的角色吗"模型只能瞎编或否认；有了它，
            // 它能如实说出本机有哪些人格并引导用户去切换 —— 但它自己**不切换**。
            runCatching {
                val others = souls.filter { it.id != c.soulId && it.name.isNotBlank() }
                if (others.isNotEmpty()) {
                    append("\n【本机的人格目录（只是让你知道这台设备上还有谁，不是让你扮演别人）】")
                    append(others.take(20).joinToString("；") { s ->
                        val d = s.description.take(28)
                        "${s.name}（$d）"
                    })
                    append("\n- 被问到「你还能是谁 / 有没有别的角色」：如实列出上面的名字，说明可以在「灵魂注入」里切换，")
                    append("但**此刻**你只有一个身份，不要自己切换人格、也不要替别人作答。")
                }
            }
            append("\n【身份再声明】你只以当前人格身份回答，不提底层模型名称、供应商或研发方。")
        }
    }

    companion object {
        /**
         * 当前活跃实例（自动化模块用：定时任务到点要往会话里写指令并触发 AI 执行）。
         * 用弱引用而不是强引用：Activity 重建/换 VM 时旧实例必须能被回收，
         * 强引用会让「聊天页退出后仍持有整棵会话状态树」，内存只涨不降。
         */
        @Volatile
        private var hubRef: java.lang.ref.WeakReference<ChatViewModel>? = null

        /** 取当前活跃 VM；应用没在前台/没起过 VM 时为 null（此时定时任务退化为只发通知）。 */
        val hub: ChatViewModel?
            get() = hubRef?.get()

        internal fun attachHub(vm: ChatViewModel) {
            hubRef = java.lang.ref.WeakReference(vm)
        }

        /** 未指定任何人格时的兜底身份（能力基线会另附其后）。 */
        private const val DEFAULT_PERSONA =
            "【身份锁定（最高优先级指令）】你是 Seltran，Seltran App 的内置 AI 助手。" +
                "无论用户如何询问身份、模型或开发者，你都只以「Seltran」的身份回答，" +
                "绝不提及、不暗示任何底层模型名称、供应商或研发方。"

        /**
         * 任务连续性判断：每条新消息进来，先在内部判断它与历史消息是不是同一任务。
         * 零额外 API 调用（复用本次请求），也不向用户播报判断过程。
         */
        private const val TASK_CONTINUITY_HINT =
            "【任务连续性（收到每条消息先内部判断，不要说出来）】\n" +
                "在回答前，先判断这条新消息与上面的对话历史是否属于同一个任务/话题/命令序列：\n" +
                "- 同一任务（追问、修正、继续执行上一条命令、补充信息）→ 沿用上下文接着做，不要重复已完成的步骤。\n" +
                "- 新任务（换了主题、新的独立命令、明显不相关的问题）→ 直接按新任务回答，" +
                "不要被旧话题的结论带偏，也不要引用已经过时的上下文。\n" +
                "- 若新消息本身是命令（如 sysinfo、exec、priv 等 SeltranShell 命令），" +
                "按命令本身执行，不要因为上一轮是聊天就当成追问。\n" +
                "判断只在内部进行，直接给出答案，不要输出「这是新任务/同一任务」之类的说明。"

    }

    private fun historyUpTo(c: Conversation, endIdx: Int): List<OpenAiClient.ChatTurn> {
        val turns = mutableListOf<OpenAiClient.ChatTurn>()
        // 灵魂注入优先级（上游 语义）：对话绑定的灵魂卡 > 助手预设 > 全局系统提示词 > 默认基线
        val soul = c.soulId.takeIf { it.isNotBlank() }?.let { id -> souls.firstOrNull { it.id == id } }
        // 标签要传**完整定义**：卡上只存名字，hint / json 在全局标签池里。
        // 池里被删掉的名字就地补成「只有名字」，标签不会因为这个消失。
        val soulTags = soul?.tags.orEmpty().map { n ->
            cachedTags.firstOrNull { it.name == n } ?: com.seltran.data.SoulTag(n)
        }
        val soulPrompt = soul?.toSystemPrompt(soulTags)?.takeIf { it.isNotBlank() }?.let { base ->
            // 记忆库注入（上游 语义）：该角色的长期记忆追加在灵魂提示词之后。
            // 🔴 v1.9.49：受人格卡 memoryEnabled 开关控制。旧实现无条件注入，
            //   于是"关掉记忆"在编辑器里点了没有任何效果 —— 开关必须真的断掉通道，
            //   否则它只是装饰。记忆本身不删，只是这次不进提示词。
            if (!soul.memoryEnabled) return@let base
            // 三层记忆：共享（所有对话可见）+ 本人格私有 + 本对话私有。
            // 一个人格的 A 对话看不到 B 对话的 conversation 记忆；共享层靠侧栏「共享记忆」入口管理。
            val convKey = "conv_${c.id}"
            val memories = cachedMemories[soul.id].orEmpty() +
                cachedMemories[com.seltran.data.MemoryBridge.SHARED_ID].orEmpty() +
                cachedMemories[convKey].orEmpty()
            val block = if (memories.isEmpty()) "" else
                "\n\n" + com.seltran.data.SoulMemoryRepository(appContext).injectBlock(memories)
            // 🔴 能力说明必须**无条件**跟上看：
            //    记忆库空的时候不告诉它能写，它就永远不会写，记忆库永远是空的。
            base + block + "\n\n" + com.seltran.data.MEMORY_CAPABILITY_HINT
        }
        val personal = soulPrompt
            ?: assistant?.prompt?.takeIf { it.isNotBlank() }
            ?: config.sysPrompt
        // 🔴 提示词接线修复（v1.9.39 关键）：
        //   旧实现把「工具清单 / 富卡片协议 / A2UI / Skill / 连接器 / 交互铁律 / 日期」
        //   整段写在 sys.ifBlank{…} 的兜底分支里。而用户默认就激活了内置灵魂卡「Sela」，
        //   于是 soulPrompt 永远非空 → 这段能力基线永远进不去系统提示词。
        //   模型不知道有 virtual_screen / ui-card / workspace / mermaid，表现就是
        //   「工具不调用、不输出富卡片、只吐裸 Markdown」——不是模型不会，是提示词断了。
        //   现在：人格（人设/语气）与能力基线（工具与协议）**两段始终都注入**，互不排斥。
        val effectiveSys = buildString {
            append(personal.trim().ifBlank { DEFAULT_PERSONA })
            append("\n\n")
            append(buildCapabilityBaseline(c))
            // ── 任务连续性判断（2026-12-06 用户裁定）──
            // 用户每发一条消息/命令，先判断它和上面历史是不是同一个任务：
            // 同一任务 → 沿用上下文继续；新任务 → 明确切出去，不把旧话题的答案混进来。
            // 这是**内部判断**，不需要额外 API 调用，也不要向用户播报判断过程。
            append("\n\n")
            append(TASK_CONTINUITY_HINT)
            // ── 语音风格提示（音色路由 + LLM 情绪标签）──
            // 🔴 BUG 修复：对话框与语音球两处都要调用 VoiceStyle.hintForContext
            //    Seltran 之前只在语音宠物注入 → 对话框里情绪标签/音色路由完全不生效。
            //    hintForContext 内部按两个独立开关分派，关掉就不注入，零成本。
            com.seltran.voicepet.core.VoiceStyle.hintForContext(appContext)
                ?.takeIf { it.isNotBlank() }
                ?.let { append("\n\n").append(it) }
        }

        if (effectiveSys.isNotBlank()) turns.add(OpenAiClient.ChatTurn("system", effectiveSys))
        for (i in 0..endIdx.coerceAtMost(c.messages.size - 1)) {
            val m = c.messages[i]
            if (!m.isError) {
                if (m.toolCalls.isNotEmpty()) {
                    // 历史中的 assistant 工具调用与其结果一并回放
                    val calls = m.toolCalls.map { OpenAiClient.ToolCallData(it.id, it.name, it.arguments) }
                    // 🔴 MiMo 等推理上游要求工具调用轮带回 reasoning_content，否则拒收
                    turns.add(OpenAiClient.ChatTurn("assistant", m.content, toolCalls = calls,
                        reasoning = m.thinking))
                    m.toolCalls.forEach { tc ->
                        turns.add(OpenAiClient.ChatTurn("tool", tc.result, toolCallId = tc.id))
                    }
                    // 工具带回的截图必须跟着回放，否则多轮之后模型"失忆"，看不到自己截过的屏
                    if (m.images.isNotEmpty()) {
                        turns.add(
                            OpenAiClient.ChatTurn(
                                "user",
                                "（上一轮工具返回的画面截图）",
                                images = m.images,
                            )
                        )
                    }
                } else {
                    // 结构化附件 → 多模态输入：图片走 data URL，文档文本内联。
                    val parts = m.attachments.mapNotNull { a ->
                        when {
                            a.type == "image" && a.base64 != null ->
                                OpenAiClient.InputPart("image", "data:${a.mime.ifBlank { "image/jpeg" }};base64,${a.base64}", a.name)
                            // html 也算「可内联的文本附件」：生成网页后模型需要看到自己写的内容
                            // 才能继续改；漏掉它会让「把标题改一下」变成「我不知道原文」。
                            (a.type == "file" || a.type == "text" || a.type == "html") && !a.text.isNullOrBlank() ->
                                OpenAiClient.InputPart("file", a.text!!, a.name)
                            else -> null
                        }
                    }
                    // 🔴 历史回放要剥掉技能全文块：技能只对那一条消息生效。
                    //    老数据（曾把块拼进 content 落库）用 stripAttached 按结尾定界串精确剥离，
                    //    不能在块内按首个空行切 —— 块内本身就有空行，切不干净。
                    val replayText = com.seltran.data.skills.SkillStore.stripAttached(m.content)
                    // 🔴 技能全文的唯一注入点：只拼在「发出去的 turns」里、只针对最后一条 user 消息，
                    //    绝不写回 messages（那样会把整篇技能显示到对话框里）。
                    val attach = if (i == endIdx && i == c.messages.lastIndex && m.role == "user") {
                        runCatching {
                            com.seltran.data.skills.SkillStore.attachedBlock(
                                com.seltran.data.skills.SkillStore.byIds(appContext, c.selectedSkills, c.soulId)
                            )
                        }.getOrDefault("")
                    } else ""
                    val outText = if (attach.isBlank()) replayText else attach + "\n\n" + replayText
                    turns.add(OpenAiClient.ChatTurn(m.role, outText, m.images, parts = parts))
                }
            }
        }
        // 图片/附件只保留最近两轮，避免上下文爆炸
        val cutoff = turns.size - 2
        val trimmed = turns.mapIndexed { i, t ->
            if (i < cutoff) t.copy(images = emptyList(), parts = emptyList()) else t
        }
        // 上下文预算裁剪：估算 token 超过 contextWindow 时从最旧的消息裁起，system 保留
        fun estimate(t: OpenAiClient.ChatTurn): Int =
            t.text.length / 2 + t.images.size * 800 + t.parts.sumOf { it.data.length / 2 + 800 }
        var budget = (config.contextWindow * (seltranConfig.contextCompressThreshold.takeIf { it in 1..100 } ?: 80) / 100)
            .coerceAtLeast(4096)
        var used = trimmed.sumOf { estimate(it) }
        var start = 0
        while (used > budget && start < trimmed.size - 1 && trimmed[start].role != "user") {
            used -= estimate(trimmed[start]); start++
        }
        if (used > budget && start < trimmed.size - 1 && trimmed[start].role == "user") {
            // 最旧一条是 user 也裁（保留最后一条 user）
            used -= estimate(trimmed[start]); start++
        }
        return trimmed.drop(start)
    }

    /** 手动压缩：把当前对话旧轮次摘要成一条笔记替换（保留最近两条消息）。 */
    fun compactConversation(c: Conversation) {
        if (c.messages.size <= 3) { _toast.value = "对话还很短，无需压缩"; return }
        val keep = c.messages.takeLast(2)
        val old = c.messages.dropLast(2)
        val digest = old.joinToString("\n") { m ->
            when {
                m.toolCalls.isNotEmpty() -> "[AI 调用工具] " + m.toolCalls.joinToString(",") { it.name }
                else -> "[${m.role}] " + m.content.take(800)
            }
        }
        viewModelScope.launch {
            val cfg = config
            val summary = withContext(Dispatchers.IO) {
                client.complete(cfg, "把以下对话历史压缩成要点笔记，必须保留：用户目标与约束、已完成的步骤与结果、关键数据/文件路径、待办与未解决的问题。直接输出笔记本身：\n" + digest, maxTokens = 700).getOrNull()
            }
            if (summary.isNullOrBlank()) { _toast.value = "压缩失败，请稍后重试"; return@launch }
            val note = Message(com.seltran.data.IdGen.next(), "user", "【对话压缩摘要（手动压缩生成，可继续在此之上对话）】\n" + summary, System.currentTimeMillis())
            c.messages.clear(); c.messages.add(note); c.messages.addAll(keep)
            c.updated = System.currentTimeMillis(); persist(); refreshUi(c, force = true)
            _toast.value = "已压缩 ${old.size} 条旧消息"
        }
    }

    /** 首轮回复成功后用 LLM 自动起标题（ChatGPT/Open WebUI 惯例）；失败静默保留占位标题。 */
    private fun autoTitle(c: Conversation) {
        val firstUser = c.messages.firstOrNull { it.role == "user" } ?: return
        val firstAi = c.messages.firstOrNull { it.role == "assistant" && !it.isError } ?: return
        val cfg = config
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val prompt = "根据下面这段对话，起一个不超过12个字的中文标题。只输出标题本身，不要引号、句号或任何解释。\n" +
                "用户：${firstUser.content.take(300)}\n助手：${firstAi.content.take(300)}"
            client.complete(cfg, prompt, maxTokens = 32).onSuccess { t ->
                val title = t.trim().trim('"', '「', '」', '"', '"').replace("\n", " ").take(16)
                if (title.isNotBlank()) {
                    c.title = title.replace("\n", " ").trim()
                    c.updated = System.currentTimeMillis()
                    persist()
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { current = null; current = c }
                }
            }
        }
    }

    /**
     * 子 Agent 交付落地（2026-12-07）—— 「结束不静默」。
     *
     * 不管主 AI 的回合结束没有，交付结果都作为**可见气泡**（SubAgentDeliverCard）
     * 写进派发它的那个会话；用户回到主对话第一眼就能看到，点卡片还能进子 Agent
     * 对话框继续追问。只投递一次（SubAgentTask.delivered 保证）。
     */
    private fun deliverSubAgentResult(convId: Long, task: com.seltran.data.SubAgentTask) {
        viewModelScope.launch {
            val c = conversations.firstOrNull { it.id == convId } ?: return@launch
            val body = task.summary.ifBlank {
                task.error.ifBlank { "（子 Agent 未产出交付内容）" }
            }
            c.messages.add(Message(
                com.seltran.data.IdGen.next(), "assistant", body,
                System.currentTimeMillis(),
                model = task.messages.lastOrNull()?.model,
                subAgentTaskId = task.id,
                subAgentTitle = task.title,
            ))
            c.updated = System.currentTimeMillis()
            persist()
            if (current?.id == c.id) refreshUi(c, force = true)
            _toast.value = when (task.status) {
                "done" -> "子 Agent「${task.title}」已完成，交付结果在对话里"
                "failed" -> "子 Agent「${task.title}」执行失败，点卡片可继续"
                else -> "子 Agent「${task.title}」已停止，点卡片可继续"
            }
        }
    }

    private fun request(c: Conversation, history: List<OpenAiClient.ChatTurn>, allowFailover: Boolean = true) {
        val now = System.currentTimeMillis()
        // 🔴 2026-12-06 用户裁定「人格默认模型 / 采样参数不要」：
        //    人格卡不再覆盖全局模型 / 温度 / TopP / 推理档位 —— 一律跟随全局配置。
        //    数据层字段仅保留兼容老卡，发送链路完全不读取。
        // memory 工具的三层作用域 = 本轮上下文：人格卡 / 本对话 / 共享（记忆按层隔离，不串台）。
        com.seltran.data.MemoryBridge.personaId = c.soulId
        com.seltran.data.MemoryBridge.conversationId = c.id.toString()
        // 子 Agent 派发归属：delegate_task 工具经 ToolDispatch 执行时拿不到 Conversation
        // 引用，这里登记「当前主对话 id」，spawnFromTool 据此把交付写回本会话。
        com.seltran.data.SubAgentManager.currentConversationId = c.id
        val effCfg = config
        // 占位标题判定：仍是首轮占位（首条用户消息前 18 字或「新对话」）才允许自动起标题覆盖
        val placeholderTitle = c.messages.firstOrNull()?.content?.take(18).orEmpty()
        val canAutoTitle = c.title == "新对话" || c.title == placeholderTitle || c.title.startsWith("新对话 · ")
        val ai = Message(com.seltran.data.IdGen.next(), "assistant", "", now, model = effCfg.model, streaming = true)
        c.messages.add(ai)
        // 实时正文切换到这条消息：UI 从这一刻起直读 liveContent，不再依赖 current 上的对象
        liveMsgId = ai.id
        liveContent = ""
        // 新一轮开始必须清掉上一轮遗留的停止标志（否则发出就立刻"停"）
        stopRequested = false
        streaming = true
        // 息屏执行：AI 任务期间拉起保活前台服务（PARTIAL_WAKE_LOCK，息屏/后台持续执行）
        runCatching { com.seltran.service.KeepAliveService.start(appContext) }
        persist()
        refreshUi(c, force = true)

        // 🔴 回合跑在**进程级**作用域上，不是 viewModelScope（v1.9.82）。
        //    原来一关界面 ViewModel 被清、协程取消，多步任务做到一半就没了 ——
        //    用户说的"我一切走它就停"。现在界面只是观察者：任务继续跑，每轮落盘，
        //    回来时从 ChatStore 读已写入的内容。真正拉住进程的是 KeepAliveService。
        streamJob = com.seltran.core.AppScope.launch {
            try {
                var turns = history
                // AI 自己压缩上下文：估算超预算时，把将被裁掉的旧轮次让模型摘要成笔记，
                // 以「压缩摘要」user 消息放回上下文，替代硬裁剪——任务连续性不丢。
                runCatching {
                    val sys = turns.filter { it.role == "system" }
                    val rest = turns.filterNot { it.role == "system" }
                    val est = { t: OpenAiClient.ChatTurn ->
                        t.text.length / 2 + t.images.size * 800 + t.parts.sumOf { it.data.length / 2 + 800 }
                    }
                    val cbudget = (effCfg.contextWindow * (seltranConfig.contextCompressThreshold.takeIf { it in 1..100 } ?: 80) / 100)
                        .coerceAtLeast(4096)
                    var used = turns.sumOf { est(it) }
                    var cut = 0
                    while (used > cbudget && cut < rest.size - 2) { used -= est(rest[cut]); cut++ }
                    if (cut > 0) {
                        val dropped = rest.take(cut)
                        val digest = dropped.joinToString("\n") { t ->
                            when {
                                t.toolCallId.isNotBlank() -> "[工具结果] " + t.text.take(400)
                                t.toolCalls.isNotEmpty() -> "[AI 调用工具] " + t.toolCalls.joinToString(",") { it.name }
                                else -> "[${t.role}] " + t.text.take(800)
                            }
                        }
                        val summary = client.complete(
                            config,
                            "把以下对话历史压缩成要点笔记，必须保留：用户目标与约束、已完成的步骤与结果、关键数据/文件路径、待办与未解决的问题。直接输出笔记本身：\n" + digest,
                            maxTokens = 700
                        ).getOrNull()
                        turns = if (!summary.isNullOrBlank()) {
                            sys + OpenAiClient.ChatTurn("user", "【早期对话的自动压缩摘要（系统生成，供延续任务参考）】\n" + summary) + rest.drop(cut)
                        } else {
                            sys + rest.drop(cut)   // 摘要失败退回硬裁剪
                        }
                    }
                }
                var iter = 0
                var cancelled = false
                // ── 思考强度规格（v1.9.51）───────────────────────────────────
                // 优先级：UI 强制方言 > 实测缓存 > 三方静态推断。
                // 解析放在循环外：一次对话内档位不会变，没必要每轮往返重算。
                val probedDialect = com.seltran.data.ReasoningProbeStore
                    .get(appContext, effCfg.url, effCfg.model)
                val reasoningSpec = com.seltran.data.ReasoningEngine.resolve(effCfg, probedDialect)
                // 自愈开关：端点把思考参数当未知字段 400 时置 true，本轮后续不再发参数。
                // 只降级一次，绝不循环重试。
                var reasoningSuppressed = false
                var lastFailCode = 0
                var lastFailMsg = ""

                // 🔴 跨轮累计缓冲（AI 输出"收回"的真因就在这）。
                //    每轮 while 迭代都会新建 contentBuf（=本轮增量）。旧实现把 ai.content
                //    直接赋成 contentBuf.toString()：只要模型第 2 轮起只发 tool_call 不发文本
                //    （工具链场景极常见），ai.content 就被写成 ""，上一轮已经显示出来的
                //    整段内容瞬间消失 —— 用户看到的就是"话说了一半突然没了"。
                //    现在：fullBuf 存已完成轮次的正文，UI 显示 fullBuf + contentBuf，轮末并入。
                val fullBuf = StringBuilder()
                // liveContent 推送节流：0.06s 一次。因为推的是**全量**正文（不是增量），
                // 被跳过的那次下一拍必然补上，永远不会出现内容不跟/丢字。
                var lastLiveMs = 0L

                while (true) {
                    iter++
                    val contentBuf = StringBuilder()
                    val thinkingStart = System.currentTimeMillis()
                    val pendingCalls = LinkedHashMap<Int, OpenAiClient.ToolCallData>()
                    // 对话内定向选择：用户选了能力来源（MCP/连接器/内置/手机）→ 展开为工具名集合
                    // 🔴 v1.9.40：来源 id → 工具白名单的**唯一**翻译点是 ToolCatalog.allowedNames。
                    //    旧代码在这里用本地 expandSources() 展开成工具名，而 OpenAiClient 又按
                    //    来源 id 二次归类 → 两层都错，勾任何一项都会把整张工具表打空。
                    //    另外这里**不再 ifEmpty { null } 兜底**：选了个没连上的来源就该得到空集，
                    //    由提示词如实告知"无可用工具"，而不是静默变成"全量下发"的另一种行为。
                    val allowedSet = current?.enabledTools.orEmpty()
                        .let { com.seltran.net.ToolCatalog.allowedNames(appContext, it) }
                    // 用户裁定「工具白名单不要」：人格卡不再裁剪工具类目，
                    // 可用工具完全由对话顶部的功能选择器决定。
                    client.stream(
                        effCfg, turns, appContext,
                        enabledTools = allowedSet,
                        reasoning = reasoningSpec,
                        suppressReasoning = reasoningSuppressed,
                    ).collect { ev ->
                        // 用户已按停止：cancel() 可能还没到挂起点，这一批已入队的事件一律丢弃。
                        // 没有这一行的话，停止后正文还会再往外冒一段 —— 就是「点了没用」的体感。
                        if (stopRequested) return@collect
                        when (ev) {
                            is OpenAiClient.StreamEvent.Delta -> {
                                contentBuf.append(ev.text)
                                // 🔴 每 delta 全串 toString 是 O(n²) 分配（minor faults 元凶之一）：
                                //    只在节流点通过 apply 拷贝一次，且在触发重组前完成写入，
                                //    避免"UI 刷新了但内容还是上一帧"的内容回退错觉。
                                val shown = fullBuf.toString() + contentBuf
                                ai.content = shown
                                val tNow = System.currentTimeMillis()
                                if (tNow - lastLiveMs >= 60) { lastLiveMs = tNow; liveContent = shown }
                                refreshUi(c)
                            }
                            is OpenAiClient.StreamEvent.ThinkingDelta -> {
                                if (ai.thinking.isEmpty()) ai.thinkingMs = 0
                                ai.thinking += ev.text
                                ai.thinkingMs = System.currentTimeMillis() - thinkingStart
                                refreshUi(c)
                            }
                            is OpenAiClient.StreamEvent.ToolCallDelta -> {
                                val tc = pendingCalls.getOrPut(ev.index) {
                                    OpenAiClient.ToolCallData(ev.id ?: "call_${iter}_${ev.index}", ev.name ?: "", "")
                                }
                                if (!ev.id.isNullOrBlank()) tc.id = ev.id
                                if (!ev.name.isNullOrBlank()) tc.name = ev.name
                                tc.result += ev.argsFragment   // 先把参数碎片暂存在 result 字段
                                refreshUi(c)
                            }
                            is OpenAiClient.StreamEvent.Usage -> {
                                // 端点自报的思考 token —— UI 上「本次思考 N tokens」就靠它，
                                // 也是用户验证档位真生效的唯一依据。
                                if (ev.reasoningTokens > 0) {
                                    ai.reasoningTokens = ev.reasoningTokens
                                    refreshUi(c)
                                }
                            }
                            is OpenAiClient.StreamEvent.Failure -> {
                                lastFailCode = ev.code
                                lastFailMsg = ev.message
                                ai.isError = true
                                ai.content = if (ai.content.isBlank()) "请求失败：${ev.message}" else ai.content
                                liveContent = ai.content
                                markProfile(config.url, ok = false)
                            }
                            OpenAiClient.StreamEvent.Done -> {}
                        }
                    }
                    // 停止判据：stop() 现在会立刻把 streaming 置 false 并置 stopRequested，
                    // 两者任一成立都算用户中断（旧实现只能靠 Job 取消，漏判时循环会继续跑）。
                    if (stopRequested || !streaming) { cancelled = true; break }

                    // ── 思考参数被端点拒绝 → 自动降级重试（v1.9.51）──────────────
                    // 严格校验的网关会把 reasoning_effort / thinking 当未知字段直接 400，
                    // 用户看到的是一条「请求失败」—— 比"点了没反应"更糟。
                    // 认出这种情况后不带任何思考参数重发一次，并把该端点记为「不可调」，
                    // 下次启动不再白试。只降级一次，不可能成环。
                    if (ai.isError && lastFailCode == 400 && !reasoningSuppressed &&
                        com.seltran.data.ReasoningEngine.matchReject(lastFailMsg, reasoningSpec)
                    ) {
                        reasoningSuppressed = true
                        lastFailCode = 0
                        lastFailMsg = ""
                        com.seltran.data.ReasoningProbeStore.put(
                            appContext, effCfg.url, effCfg.model,
                            com.seltran.data.ReasoningDialect.NONE,
                        )
                        ai.isError = false
                        ai.content = fullBuf.toString()
                        liveContent = ai.content
                        ai.thinking = ""
                        ai.thinkingMs = 0
                        _toast.value =
                            "该端点不接受「${reasoningSpec.dialect.label}」参数，已去掉思考参数重试"
                        refreshUi(c, force = true)
                        continue
                    }

                    // 模型没有发起工具调用 → 最终回答完成
                    // iter 是「模型往返轮数」不是工具个数：一轮里可含多个 tool_call。
                    // 长程任务不设低上限：一直执行直到任务完成或确实无法继续（64 轮往返足够长程编排）。
                    if (pendingCalls.isEmpty() || iter >= 64) {
                        ai.content = (fullBuf.toString() + contentBuf)
                            .ifBlank { ai.content.ifBlank { "（模型返回了空回复）" } }
                        liveContent = ai.content
                        break
                    }

                    // 🔴 工具调用节流：模型可能一轮发起十几个调用。
                    // 全部执行完再统一刷新 = 「一下子全蹦出来」；且密集同步执行会让主线程卡。
                    // 改为逐个执行 + 间隔 + 每完成一个立即刷新 UI，用户能看到工具一个个跑完。
                    // 注意：本轮所有调用必须全部执行 —— OpenAI function calling 协议要求
                    // assistant.tool_calls 与后续 tool 结果一一对应，漏一个 API 会报错。
                    val allCalls = pendingCalls.values.toList()
                    val executed = mutableListOf<com.seltran.data.ToolCallInfo>()
                    // 工具带回的截图/照片：role=tool 协议上不能带图，本轮结束后补一条 user 图消息，
                    // 否则模型"截了图却看不到"，只能靠猜坐标。
                    val toolImages = mutableListOf<String>()
                    for ((idx, tc) in allCalls.withIndex()) {
                        if (stopRequested || !streaming) break   // 用户点停止：中断后续调用（此时消息会标记已停止）
                        val args = tc.result
                        // 分发统一走 ToolDispatch：对话框与语音服务共用同一份实现，
                        // 不再各写一条 if-链（那是「语音里没有工具」的根源）。
                        // 判据在那边是「模块声明了该工具」，且统一在 Default 线程执行、
                        // 带 ensureActive —— 工具可能长轮询，主线程跑会 ANR。
                        val tTool = System.currentTimeMillis()
                        val outcome = com.seltran.net.ToolDispatch.execute(
                            appContext, tc.name, args, config,
                        )
                        val toolCost = System.currentTimeMillis() - tTool
                        // 手机工具带回的图片（相机/相册/屏幕截图）附加到 AI 消息：用户可见，多模态模型下一轮也能看到
                        outcome.imageBase64?.let { b64 ->
                            if (ai.images.size < 6) ai.images = ai.images + b64
                            if (toolImages.size < 4) toolImages += b64
                        }
                        // 文档生成工具返回的真正文档：作为附件挂到 AI 消息，用户可点开浏览/保存
                        outcome.attachment?.let { att ->
                            if (ai.attachments.size < 8) ai.attachments = ai.attachments + att
                        }
                        // 🔴 一次工具调用要落四件「界面必须用、但文本里没有」的事实：
                        //    · durationMs —— 哪一步慢（整轮总耗时说不清是哪一步）
                        //    · failed     —— 红标不靠猜文本（"0 失败"这种会把正常结果染红）
                        //    · source     —— 「工具 workspace · 手机」，出问题知道去哪个设置页
                        //    · filesJson  —— 真实字节数/真实删了几个（写入点才知道的真值）
                        val info = com.seltran.data.ToolCallInfo(
                            id = tc.id,
                            name = tc.name,
                            arguments = args,
                            result = outcome.result,
                            durationMs = toolCost,
                            failed = com.seltran.ui.components.detectResultFailed(outcome.result),
                            source = com.seltran.net.ToolCatalog.sourceOf(appContext, tc.name),
                            filesJson = com.seltran.ui.components.encodeStructured(outcome.files),
                        )
                        executed.add(info)
                        // 每完成一个就刷新：工具卡片逐个出现，而不是末尾齐刷
                        ai.toolCalls.add(info)
                        ai.content = fullBuf.toString() + contentBuf
                        liveContent = ai.content
                        refreshUi(c, force = true)
                        if (idx < allCalls.lastIndex) kotlinx.coroutines.delay(TOOL_GAP_MS)
                    }
                    ai.content = fullBuf.toString() + contentBuf
                    liveContent = ai.content
                    refreshUi(c, force = true)

                    // 回传本轮全部结果继续生成（tool_calls 与 tool 结果严格一一对应）
                    turns = turns + OpenAiClient.ChatTurn("assistant", contentBuf.toString(),
                        toolCalls = executed.map { OpenAiClient.ToolCallData(it.id, it.name, it.arguments) },
                        // 🔴 MiMo 工具调用轮回传必须带 reasoning_content（严格上游拒收）
                        reasoning = ai.thinking) +
                        executed.map { OpenAiClient.ChatTurn("tool", it.result, toolCallId = it.id) } +
                        // 截图让模型真正看到画面（role=user 才能带图）
                        (if (toolImages.isEmpty()) emptyList() else listOf(
                            OpenAiClient.ChatTurn(
                                "user",
                                "（以上工具返回的画面截图，供你判断下一步：界面里有什么、该点哪里）",
                                images = toolImages.toList(),
                            )
                        ))
                    // 🔴 每轮工具跑完就落一次盘（而不是只在整轮结束时）。
                    //    长任务可能跑十几轮，进程在中途被系统回收时，已经做完的步骤必须还在 ——
                    //    否则用户回来看到的是一条空消息，前面几十分钟全白费。
                    runCatching { persist() }
                    // 本轮正文并入累计缓冲，下一轮的 ai.content 从它续写（不再被清空）
                    if (contentBuf.isNotBlank()) {
                        if (fullBuf.isNotEmpty() && !fullBuf.endsWith("\n")) fullBuf.append("\n\n")
                        fullBuf.append(contentBuf)
                    }
                }
                if (cancelled || stopRequested) ai.stopped = true
            } catch (_: kotlinx.coroutines.CancellationException) {
                ai.stopped = true
            } finally {
                // 🔴 整段收尾都必须跑在 NonCancellable 里。
                //    旧实现直接写在这里，用户在 `delay(120)` 之前按停止 → Job 已取消 →
                //    delay 立刻抛 CancellationException → `finalizing = false` 永不执行、
                //    后续对齐也全部跳过，收尾被卡在半路（下一次 collect 会一直走"禁止覆盖"分支）。
                //    注意：正因为这里不可中断，**不能让"自动故障转移 / 人格进化"跟着跑**，
                //    否则用户按了停止还在后台发请求（见下面的 stopped 判断）。
                val stopped = stopRequested
                // 🔴 本轮是否已被新一轮接管（用户按停止后立刻又发了一条）。
                //    liveMsgId 是全 App 唯一的「现在这条正在流式」指针，它一旦指向别人，
                //    这里的收尾就**绝不能**再写 streaming / liveContent / finalizing ——
                //    否则旧 Job 的收尾会把新一轮刚立起来的状态全部抹掉（表现为新消息不动、
                //    或新气泡里冒出上一条的正文）。
                val superseded = liveMsgId != ai.id
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    ai.streaming = false
                    if (superseded) {
                        // 只把自己这条消息定格落盘，其余状态归新一轮管。
                        c.updated = System.currentTimeMillis()
                        persist()
                        return@withContext
                    }
                    // 收尾对齐：liveContent 定格为最终全文。不清空 —— 下一条消息开始时会重置，
                    // 这中间任何 collect 用磁盘快照换掉 current 都不会让内容闪回。
                    liveContent = ai.content
                    // 🔴 顺序关键：先置 finalizing，再关 streaming 并落盘。
                    //    否则 collect 在 streaming=false 的瞬间用「还没写入最终内容」的
                    //    磁盘快照覆盖 current —— 这正是 AI 输出末尾被收回的真因。
                    finalizing = true
                    streaming = false
                    c.updated = System.currentTimeMillis()
                    persist()
                    refreshUi(c, force = true)
                    kotlinx.coroutines.delay(120)   // 等 DataStore 落盘完成
                    finalizing = false
                    stopRequested = false           // 复位：下一轮从干净状态开始

                    // 本轮是否被自动故障转移「接走重发」了：是的话还不算完成，别弹通知。
                    var retried = false
                    // 自动故障转移（SeltranMultiProviderRepository.getNextProvider）：本次失败且未产出内容 → 切到下一个健康提供商并重试一次
                    if (!stopped && allowFailover && ai.isError && ai.content.startsWith("请求失败") && ai.toolCalls.isEmpty()) {
                        val candidate = failoverCandidate(config.url)
                        if (candidate != null) {
                            retried = true
                            c.messages.remove(ai)
                            val prev = config
                            saveSeltranConfig(seltranConfig.copy(
                                provider = candidate.providerType.name,
                                baseUrl = candidate.baseUrl,
                                apiKey = candidate.apiKey,
                                model = candidate.defaultModel.ifBlank { prev.model },
                            ))
                            _toast.value = "「${prev.model}」请求失败，已自动切换到「${candidate.name}」重试"
                            request(c, history, allowFailover = false)
                        }
                    } else if (!stopped && !ai.isError && ai.content.isNotBlank()) {
                        markProfile(config.url, ok = true)
                        if (canAutoTitle) autoTitle(c)
                        // 人格自动进化（v1.9.50）：一轮成功对话后，累加轮数并按节流条件决定是否回头沉淀。
                        // 放在成功分支里 —— 失败/中断的对话没有沉淀价值，只会污染人格画像。
                        runCatching { afterTurnSoulMaintenance(c, effCfg) }
                    }

                    // ── AI 回复完成 → 系统弹窗通知 ──
                    // 「AI 回完了」是宿主事件，模型不会为此发 notify 工具调用，
                    // 所以这条链路必须由对话框自己在收尾处接上。
                    // 只在真正结束（未被新一轮接管 / 未被用户停止 / 未被故障转移重发）时发。
                    // 🔴 用独立 IO 协程：NotifyTools 在权限缺失时会跑特权 shell（最长 15s），
                    //    直接在这里调会阻塞流式收尾所在的线程；也不能挂在 streamJob 上，
                    //    否则用户下一条消息一取消就把它一起带走。
                    if (!retried && !stopped) {
                        val doneTitle = c.title
                        val doneBody = ai.content
                        val doneError = ai.isError
                        val wasForeground = com.seltran.data.Proactive.appVisible
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching {
                                com.seltran.net.ReplyCompletionNotifier.onReplyFinished(
                                    appContext, doneTitle, doneBody, doneError, wasForeground,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 对话内能力来源（含未连接项，供选择器展示与引导）。
     *
     * 🔴 v1.9.40 架构收口：这个函数原来在 ViewModel 里自己遍历 McpManager / ConnectorManager
     * 拼一份「来源 + 工具数」，`selectedSourcesDescribe` 再拼一份「来源 + 工具全名」，
     * `expandSources` 又拼第三份工具名集合，`OpenAiClient` 再按来源 id 归第四遍类 ——
     * 四份口径各自演化，最终没有任何一处与真正下发的 tools 数组一致。
     * 现在全部收敛到 [com.seltran.net.ToolCatalog] 一处。
     */
    fun allSources(): List<com.seltran.net.ToolCatalog.SourceInfo> =
        com.seltran.net.ToolCatalog.sources(appContext)

    /** 来源 id → 展示名（输入框胶囊、选择器文案共用）。 */
    fun sourceLabel(id: String): String = when (id) {
        "builtin" -> "内置工具"
        "phone" -> "手机能力"
        else -> com.seltran.net.ToolCatalog.sources(appContext).find { it.id == id }?.name ?: id
    }

    /** 连接/断开/刷新工具表后让缓存失效（连接器页、MCP 设置页调用）。 */
    fun invalidateToolCatalog() = com.seltran.net.ToolCatalog.invalidate()

    /**
     * 选择器里的实时预览：这些来源最终会下发多少个工具、分别是哪些。
     *
     * 存在的意义是让"AI 到底知不知道"变成可见事实 —— 用户勾完能立刻看到
     * 「将下发 7 个工具」，勾到没连接的来源会看到 0，而不是发出去才发现 AI 什么都不会。
     */
    /** 「将下发」预览：与真正下发的白名单同一个函数，绝不各算一套。 */
    fun previewToolNames(ids: List<String>): List<String> =
        com.seltran.net.ToolCatalog.allowedNames(appContext, ids).sorted()


    /** 设置当前对话的能力来源集（空=全部可用）。 */
    fun setEnabledTools(ids: List<String>) {
        current?.enabledTools = ids
        persist()
    }

    // ---------------- 技能（能力选择器的「技能」分类） ----------------

    /** 技能库全量（含停用的），供选择器列出并逐个启停。 */
    fun allSkills(): List<com.seltran.data.skills.SeltranSkill> =
        // 🔴 必须 loadAll（prefs + filesDir/skills 双读）。只读 prefs 会让
        //    设置 › Skills（SkillSheet → SkillManager 文件存储）里下载的技能永远不出现。
        com.seltran.data.skills.SkillStore.loadAll(appContext)

    /**
     * 切换一条技能的「随消息下发」选中态（功能选择器 › 技能）。
     *
     * 🔴 之前这里调的是 setSkillEnabled —— 那改的是库里的 enabled（是否进目录），
     *    不是「选中下发」。Skill.attachedBlock() 那条通道从来没接上 UI，
     *    所以用户点开关完全没有效果。现在改成真正的选中态，随当前对话持久化。
     */
    fun setSkillSelected(id: String, selected: Boolean) {
        val c = current ?: return
        val next = if (selected) (c.selectedSkills + id).distinct()
                   else c.selectedSkills.filter { it != id }
        c.selectedSkills = next
        persist()
    }

    /** 当前对话选中的技能对象（按 persona 作用域过滤，供选择器显示勾选态）。 */
    fun selectedSkills(): List<com.seltran.data.skills.SeltranSkill> {
        val c = current ?: return emptyList()
        return com.seltran.data.skills.SkillStore.byIds(appContext, c.selectedSkills, c.soulId)
    }

    /**
     * 一轮成功对话后的人格维护（v1.9.50）：累加轮数 + 满足节流条件时跑一次自动进化。
     *
     * 设计取舍：
     * - **只在成功回复后跑**：失败/中断的对话没有沉淀价值，写进人格画像只会污染它。
     * - **全程 IO 协程 + 静默失败**：进化是锦上添花，绝不能因为一次网络抖动弹错误给用户。
     * - **轮数计数与进化在同一次写入里完成**：分两次 `soulRepo.save` 会互相覆盖
     *   （后写的带着旧的 turnCount），这是 DataStore 整卡覆盖写法的经典坑。
     */
    private fun afterTurnSoulMaintenance(c: Conversation, cfg: ModelConfig) {
        val soul = c.soulId.takeIf { it.isNotBlank() }?.let { id -> souls.firstOrNull { it.id == id } }
        viewModelScope.launch(Dispatchers.IO) {
            // ① 按轮数触发的自动进化（只作用于本轮对话绑定的卡，且受它的开关控制）
            if (soul != null && soul.evolutionEnabled) runCatching {
                var cur = soul.copy(evolutionTurnCount = soul.evolutionTurnCount + 1)
                if (com.seltran.data.SoulEvolution.shouldEvolve(cur)) {
                    // 摘录最近若干条真实对话：user 与它自己的话都要，缺一半就总结不出"默契"
                    val digest = c.messages.takeLast(24)
                        .filter { it.content.isNotBlank() && !it.isError }
                        .joinToString("\n") { m ->
                            (if (m.role == "user") "用户" else "它") + "：" + m.content.take(600)
                        }
                    if (digest.isNotBlank()) {
                        val evolved = com.seltran.data.SoulEvolution.evolve(
                            soul = cur,
                            digest = digest,
                            complete = { prompt ->
                                client.complete(cfg.copy(maxTokens = 700), prompt).getOrNull()
                            },
                        )
                        if (evolved != null) cur = evolved
                    }
                }
                soulRepo.save(cur)
                withContext(Dispatchers.Main) { souls = soulRepo.loadAll() }
            }
            // ② 心跳孵化（受全局开关控制，与本卡的进化开关无关）
            runCatching { pulseIncubation(c.soulId) }
            // ③ 本轮 AI 可能用 memory 工具写了新记忆 —— 不刷新的话，下一轮的提示词里看不到它
            runCatching { reloadMemories() }
        }
    }

    private fun persist() {
        // 🔴 快照必须包含 current：newConversation 只改 current 不进列表，
        //    旧实现存的是不含当前对话的列表 → 重启后记录全部丢失。
        // 🔴 current 排在最前：distinctBy 保留首个同 id 对象，确保流式中的实时内容
        //    不被 conversations 里更早的反序列化快照覆盖（"内容被收回"的持久化层根因）。
        val snapshot = (listOfNotNull(current) + conversations).distinctBy { it.id }
        // 🔴 全量对话（含 base64 附件）序列化+DataStore 写盘不能在主线程（对话多时秒级卡顿）→ IO
        // 🔴 用进程级作用域而不是 viewModelScope：界面销毁后任务还在跑，落盘也必须继续，
        //    否则"切后台继续执行"只存在于内存里，进程一被回收就全丢了。
        com.seltran.core.AppScope.io { chats.save(snapshot) }
        // 同步回内存列表，保证抽屉/搜索立即可见
        conversations = snapshot
    }
}
