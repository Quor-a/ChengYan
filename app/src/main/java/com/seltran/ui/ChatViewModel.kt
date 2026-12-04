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

    /** 引用回复：长按消息菜单预填输入框的内容（ComposerBar 收集后清空）。 */
    val composerPrefill = MutableStateFlow<String?>(null)
    fun quoteReply(msg: Message) {
        val quoted = msg.content.replace("\n", " ").take(80)
        composerPrefill.value = "> $quoted\n\n"
    }

    private var streamJob: Job? = null

    init {
        viewModelScope.launch { config = settings.config.first() }
        viewModelScope.launch { profiles = settings.profiles.first() }
        viewModelScope.launch {
            souls = soulRepo.loadAll()
            activeSoulId = soulRepo.activeId().ifBlank { com.seltran.data.SoulRepository.BUILTIN_ID }
            if (soulRepo.activeId().isBlank()) soulRepo.setActiveId(activeSoulId)
        }
        viewModelScope.launch { userProfile = userRepo.load() }
        reloadMemories()
        viewModelScope.launch { phoneAsked = com.seltran.net.PhonePrefs(appContext).asked() }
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
            contextWindow = effectiveContextWindow(q)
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
        _toast.value = "已切换到「${p.name}」"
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
        persist()
    }

    fun pick(id: Long) {
        current = conversations.firstOrNull { it.id == id }
        // 恢复该对话的助手
        val name = current?.assistantName
        assistant = com.seltran.data.DEFAULT_ASSISTANTS.firstOrNull { it.name == name }
    }

    fun deleteAllConversations() {
        conversations = emptyList()
        current = null
        persist()
    }

    fun deleteConversation(id: Long) {
        conversations = conversations.filterNot { it.id == id }
        if (current?.id == id) current = null
        persist()
    }

    fun clearCurrent() {
        val c = current ?: return
        c.messages.clear()
        c.title = "新对话"
        c.updated = System.currentTimeMillis()
        persist()
        current = null
        current = c
    }

    fun deleteMessage(msg: Message) {
        val c = current ?: return
        c.messages.remove(msg)
        persist()
        current = null; current = c
    }

    /* ---------- 发送 ---------- */
    fun send(
        text: String,
        images: List<String> = emptyList(),
        attachments: List<com.seltran.data.Attachment> = emptyList(),
    ) {
        if (streaming) return
        if (!config.configured) { _toast.value = "请先在设置中完成模型配置"; return }
        val c = current ?: run { newConversation(); current!! }
        val now = System.currentTimeMillis()
        if (c.messages.isEmpty()) c.title = text.replace("\n", " ").trim().take(18)
        // 🔴 用户选中的技能全文**不再写进消息对象**。
        //    旧实现把 attachedBlock 拼进 wireText 再 c.messages.add(...) ——
        //    结果整篇技能正文被当成用户消息上屏，用户在对话框里看到一大坨指令，
        //    而且落库后每轮都要靠字符串切分去剥。现在正文只保存在 c.selectedSkills，
        //    由 historyUpTo 在「发给模型的那一刻」拼到最后一条 user 消息上。
        c.messages.add(Message(
            com.seltran.data.IdGen.next(), "user", text, now,
            images = images,
            attachments = attachments,
        ))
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
        // 没有任何正文时给一句明确的结束语，避免留下一条空白气泡。
        runCatching {
            val c = current ?: return@runCatching
            val m = c.messages.lastOrNull() ?: return@runCatching
            if (m.role == "assistant" && m.content.isBlank() && m.toolCalls.isEmpty()) {
                m.content = "（已停止生成）"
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
            append("【富卡片能力】需要结构化展示时，在回复里插 ```ui-card 围栏块（内容为 JSON）。type 可选：")
            append("note（提示，body）/list（清单，items 为 [\"…\"] 或 [{\"title\",\"desc\"}]）/kv（两列键值，data）")
            append("/stat（关键数据大字卡，data）/metric（大数字，{title,value,unit}）/status（状态徽章，items:[{label,state}]，state=ok|warn|err）")
            append("/timeline（时间线，steps:[{title,desc}]）/quote（引用，body+author）/action（行动建议，actions:[…]）/code（代码，body+lang）")
            append("/chart（条形图，series:[{label,value}]）/button_group（按钮组，buttons:[{label,action}]，点击回传给你）")
            append("/skeleton（骨架占位，rows）。公共字段 title / tone（accent|warn）。围栏名可用 ui-card / card / cards（数组=多张）。")
            append("JSON 必须合法：不要尾逗号、不要注释、不要单引号，否则客户端只能降级显示原文。\n")
            append("【A2UI 富界面】需要交互式界面（面板/选项卡/流程）时输出 ```a2ui 围栏 JSON：")
            append("{\"createSurface\":{\"surfaceId\":\"s1\",\"components\":[{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t1\",\"b1\"]},")
            append("{\"id\":\"t1\",\"component\":\"Text\",\"text\":\"标题\",\"variant\":\"h2\"},{\"id\":\"b1\",\"component\":\"Button\",\"label\":\"确认\",\"action\":{\"name\":\"confirm\"}}]}}。")
            append("可用组件 Text/Row/Column/Card/Button/Image/Divider/TextField/CheckBox/Tabs/Progress/Select；动态绑定 {\"@path\":\"/dataModel/路径\"}。")
            append("流程图/时序图用 ```mermaid；网页演示用 ```html（客户端可内联渲染并全屏）；SQL 用 ```sql（可运行）；JS/TS 用 ```js/```ts（可运行）。")
            append("所有代码一律放进对应语言围栏块，**绝不把代码裸铺在正文里**。\n")
            append("【工具使用】")
            append("查资料/新闻/事实核实用 web_search（回复末尾自动生成可点击来源胶囊）；")
            append("跑命令/操作文件/数据处理用 linux 工具（动手前先自检：uname -a、cat /etc/os-release）；")
            append("AI 文件产出（报告/笔记/代码交付物）写进 workspace 工具（list/read/write/mkdir/delete，用户可在输入框选手机任意文件夹）；")
            append("需要在用户看不见的后台屏上操作手机应用时用 virtual_screen —— 这块屏是给**真实应用**用的：create 建屏 → apps 看能拉哪个 → launch 把应用拉进屏（pkg 传包名）→ screenshot 看清界面 → tap/swipe/type/key 操作，坐标按该屏自身像素（先 status 看宽高）。🔴 这块屏**不是手机投屏电脑的桌面模式**：create 会临时关掉开发者选项「强制使用桌面模式」，正确形态是应用铺满整块屏。若建完仍是壁纸+自由小窗，说明该 ROM 要重启才生效，要提示用户手动关掉该开发者选项并重启，不要自己瞎操作。必须以 launch 返回的「成功/未成功 + 顶层 Activity」为准，launch 会强制全屏并回读落点。若返回未成功，说明应用还在主屏或只开了小窗，先 key HOME 再 launch 重试，然后 screenshot 核对；没确认落点前不要说「已经打开」；")
            append("特权通道只需 Shizuku / 无线调试 ADB / USB 调试 / Root **任意一个**，不需要同时开、也不需要无障碍；")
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
                        val d = s.description.ifBlank { roleKindLabelCn(s.roleKind) }.take(28)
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
        /** 未指定任何人格时的兜底身份（能力基线会另附其后）。 */
        private const val DEFAULT_PERSONA =
            "【身份锁定（最高优先级指令）】你是 Seltran，Seltran App 的内置 AI 助手。" +
                "无论用户如何询问身份、模型或开发者，你都只以「Seltran」的身份回答，" +
                "绝不提及、不暗示任何底层模型名称、供应商或研发方。"

        /** 分工 id → 中文（人格目录里当描述兜底用）。 */
        internal fun roleKindLabelCn(roleKind: String): String = when (roleKind.uppercase()) {
            "EXECUTOR" -> "执行者"
            "PLANNER" -> "规划者"
            "REVIEWER" -> "评审者"
            else -> "通用"
        }
    }

    private fun historyUpTo(c: Conversation, endIdx: Int): List<OpenAiClient.ChatTurn> {
        val turns = mutableListOf<OpenAiClient.ChatTurn>()
        // 灵魂注入优先级（上游 语义）：对话绑定的灵魂卡 > 助手预设 > 全局系统提示词 > 默认基线
        val soul = c.soulId.takeIf { it.isNotBlank() }?.let { id -> souls.firstOrNull { it.id == id } }
        // 🔴 v1.9.48：角色卡 = skills 聚合（上游 核心语义）。
        //   旧实现只注入人格文字，该灵魂绑定的技能从不进提示词 → 模型不知道自己"会什么手艺"，
        //   表现为「表面像这个人，但做 UI 设计还是凭空想象」。现在把该 persona 作用域内的技能名一并注入。
        val soulSkillNames = soul?.let { s ->
            runCatching {
                com.seltran.data.skills.SkillStore
                    .enabledListFor(appContext, s.id)
                    .map { it.name.ifBlank { it.id } }
            }.getOrDefault(emptyList())
        }.orEmpty()
        val soulPrompt = soul?.toSystemPrompt(soulSkillNames)?.takeIf { it.isNotBlank() }?.let { base ->
            // 记忆库注入（上游 语义）：该角色的长期记忆追加在灵魂提示词之后。
            // 🔴 v1.9.49：受人格卡 memoryEnabled 开关控制。旧实现无条件注入，
            //   于是"关掉记忆"在编辑器里点了没有任何效果 —— 开关必须真的断掉通道，
            //   否则它只是装饰。记忆本身不删，只是这次不进提示词。
            if (!soul.memoryEnabled) return@let base
            val memories = cachedMemories[soul.id].orEmpty()
            if (memories.isEmpty()) base else base + "\n\n" + com.seltran.data.SoulMemoryRepository(appContext).injectBlock(memories)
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
        }

        if (effectiveSys.isNotBlank()) turns.add(OpenAiClient.ChatTurn("system", effectiveSys))
        for (i in 0..endIdx.coerceAtMost(c.messages.size - 1)) {
            val m = c.messages[i]
            if (!m.isError) {
                if (m.toolCalls.isNotEmpty()) {
                    // 历史中的 assistant 工具调用与其结果一并回放
                    val calls = m.toolCalls.map { OpenAiClient.ToolCallData(it.id, it.name, it.arguments) }
                    turns.add(OpenAiClient.ChatTurn("assistant", m.content, toolCalls = calls))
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
                            (a.type == "file" || a.type == "text") && !a.text.isNullOrBlank() ->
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

    private fun request(c: Conversation, history: List<OpenAiClient.ChatTurn>, allowFailover: Boolean = true) {
        val now = System.currentTimeMillis()
        // ── 人格卡的模型 / 采样覆盖（v1.9.49）──────────────────────────────
        // 之前这些字段只在数据层存在，发送链路从不读取 → 编辑器里调了没反应。
        // 语义：空值/关闭 = 跟随全局（与 上游 PersonaEditDialog 的「跟随全局」一致）。
        val soulOverride = c.soulId.takeIf { it.isNotBlank() }?.let { id -> souls.firstOrNull { it.id == id } }
        val effCfg = soulOverride?.let { s ->
            var out = config
            if (s.defaultModelId.isNotBlank()) out = out.copy(model = s.defaultModelId.trim())
            if (s.temperatureEnabled) out = out.copy(temperature = s.temperature)
            if (s.topPEnabled) out = out.copy(topP = s.topP, topPEnabled = true)
            if (s.reasoningLevel.isNotBlank()) {
                // reasoningLevel 直接是标准化档位（auto/off/low/medium/high）。
                // 🔴 v1.9.51：旧映射把 medium 折成 "default"、再靠 OpenAiClient 的
                //    裸 when 落空 → 选「中」等于什么都没发。现在五档全部真实生效，
                //    由 ReasoningEngine 按方言翻译成厂商字段。
                val t = com.seltran.data.ReasoningEngine.normalizeLevel(s.reasoningLevel)
                if (t != "auto") out = out.copy(thinking = t)
            }
            out
        } ?: config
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

        streamJob = viewModelScope.launch {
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
                    // ── 人格卡工具类目白名单（v1.9.49）─────────────────────────
                    // 类目只约束**基础三组**（内置/手机/视觉生成）；MCP 服务器与连接器仍由
                    // 对话顶部的功能选择器管辖，否则人格卡会把用户刚连上的服务悄悄砍掉。
                    // ask_user 永远放行：它是"信息不够就提问"的唯一通道，砍掉只会让模型瞎猜。
                    val cats = soulOverride?.enabledToolCategories.orEmpty()
                    val finalAllowed = if (cats.isEmpty()) allowedSet else {
                        val srcOf = com.seltran.net.ToolCatalog.defs(appContext).associate { it.name to it.source }
                        allowedSet.filter { n ->
                            if (n == "ask_user") return@filter true
                            val src = srcOf[n] ?: return@filter true
                            src !in com.seltran.net.ToolCatalog.BASE_SOURCES || src in cats
                        }.toSet()
                    }
                    client.stream(
                        effCfg, turns, appContext,
                        enabledTools = finalAllowed,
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
                        // 🔴 分发判据必须是「本模块声明了该工具」，而不是「名字以 phone_ 开头」。
                        //    旧判据让 virtual_screen / adb_shell / root_shell / plugin / workspace
                        //    这五个不以 phone_ 开头的工具全部掉进内置工具分支，直接回
                        //    「未知工具：virtual_screen」—— 模型收到定义却永远调不动。
                        val outcome = if (com.seltran.net.MediaTools.owns(tc.name))
                            // 截图/看图/生图/生视频：走功能模型配置里的独立模型，必须离开主线程
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.seltran.net.MediaTools.execute(appContext, tc.name, args, config)
                            }
                        else if (com.seltran.net.PhoneTools.owns(tc.name))
                            // 🔴 工具可能同步磁盘 IO/长轮询（linux wait 最长 600s sleep），必须在后台线程跑，
                            //    否则 Main dispatcher 直接 ANR（真机已复现）。ensureActive() 让 stop() 立即生效。
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.seltran.net.PhoneTools.execute(appContext, tc.name, args)
                            }
                        else if (tc.name.startsWith("mcp_"))
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.seltran.net.ToolOutcome(com.seltran.net.McpManager.execute(appContext, tc.name, args))
                            }
                        // APK 插件工具（v1.9.50）：ContentProvider 跨进程 call 会阻塞，
                        // 必须离开主线程，且失败要如实回给模型而不是静默成功。
                        else if (com.seltran.data.PluginManager.owns(tc.name))
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.seltran.net.ToolOutcome(
                                    com.seltran.data.PluginManager.execute(appContext, tc.name, args)
                                )
                            }
                        else
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.seltran.net.ToolOutcome(com.seltran.net.Tools.execute(tc.name, args))
                            }
                        // 手机工具带回的图片（相机/相册/屏幕截图）附加到 AI 消息：用户可见，多模态模型下一轮也能看到
                        outcome.imageBase64?.let { b64 ->
                            if (ai.images.size < 6) ai.images = ai.images + b64
                            if (toolImages.size < 4) toolImages += b64
                        }
                        val info = com.seltran.data.ToolCallInfo(tc.id, tc.name, args, outcome.result)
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
                    turns = turns + OpenAiClient.ChatTurn("assistant", contentBuf.toString(), toolCalls =
                        executed.map { OpenAiClient.ToolCallData(it.id, it.name, it.arguments) }) +
                        executed.map { OpenAiClient.ChatTurn("tool", it.result, toolCallId = it.id) } +
                        // 截图让模型真正看到画面（role=user 才能带图）
                        (if (toolImages.isEmpty()) emptyList() else listOf(
                            OpenAiClient.ChatTurn(
                                "user",
                                "（以上工具返回的画面截图，供你判断下一步：界面里有什么、该点哪里）",
                                images = toolImages.toList(),
                            )
                        ))
                    // 本轮正文并入累计缓冲，下一轮的 ai.content 从它续写（不再被清空）
                    if (contentBuf.isNotBlank()) {
                        if (fullBuf.isNotEmpty() && !fullBuf.endsWith("\n")) fullBuf.append("\n\n")
                        fullBuf.append(contentBuf)
                    }
                }
                if ((cancelled || stopRequested) && ai.content.isBlank()) ai.content = "（已停止生成）"
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (ai.content.isBlank() && ai.toolCalls.isEmpty()) ai.content = "（已停止生成）"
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
                    // 自动故障转移（SeltranMultiProviderRepository.getNextProvider）：本次失败且未产出内容 → 切到下一个健康提供商并重试一次
                    if (!stopped && allowFailover && ai.isError && ai.content.startsWith("请求失败") && ai.toolCalls.isEmpty()) {
                        val candidate = failoverCandidate(config.url)
                        if (candidate != null) {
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
        if (c.soulId.isBlank()) return
        val soul = souls.firstOrNull { it.id == c.soulId } ?: return
        if (!soul.evolutionEnabled) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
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
        }
    }

    private fun persist() {
        // 🔴 快照必须包含 current：newConversation 只改 current 不进列表，
        //    旧实现存的是不含当前对话的列表 → 重启后记录全部丢失。
        // 🔴 current 排在最前：distinctBy 保留首个同 id 对象，确保流式中的实时内容
        //    不被 conversations 里更早的反序列化快照覆盖（"内容被收回"的持久化层根因）。
        val snapshot = (listOfNotNull(current) + conversations).distinctBy { it.id }
        // 🔴 全量对话（含 base64 附件）序列化+DataStore 写盘不能在主线程（对话多时秒级卡顿）→ IO
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { chats.save(snapshot) }
        // 同步回内存列表，保证抽屉/搜索立即可见
        conversations = snapshot
    }
}
