package com.chengyan.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chengyan.app.data.ApiProfile
import com.chengyan.app.data.AssistantPreset
import com.chengyan.app.data.ChatStore
import com.chengyan.app.data.Conversation
import com.chengyan.app.data.Message
import com.chengyan.app.core.model.toProfile
import com.chengyan.app.data.ApiProviderType
import com.chengyan.app.data.ModelConfig
import com.chengyan.app.data.SettingsStore
import com.chengyan.app.net.OpenAiClient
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
     *
     * 关键修复：current 使用 neverEqualPolicy —— 旧实现给 mutableStateOf 赋同一个
     * Conversation 引用，data class 结构相等判定为 true，Compose 直接跳过重组，
     * 导致 ai.content 的实时更新刷不到界面（"对话框渲染不了"）。
     * neverEqualPolicy 保证每个刷新点的赋值必定触发一次重组。
     *
     * @param apply 刷新前执行的数据写入（如把累积文本写回 ai.content），
     *              保证重组时读到的一定是最新内容。
     */
    private var lastUiRefreshMs = 0L
    private fun refreshUi(c: Conversation, force: Boolean = false, apply: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (force || now - lastUiRefreshMs >= 80) {
            lastUiRefreshMs = now
            apply?.invoke()   // 先写数据，再触发重组
            current = c
        }
    }

    // ---- ZorvAI 云模型配置层（完整移植自 Quor-a/ZorvAI core/model） ----
    val quroConfigRepo = com.chengyan.app.core.model.QuroModelConfigRepository(appContext)
    val quroProfileRepo = com.chengyan.app.core.model.QuroSavedProfileRepository(appContext)
    val quroCustomProviderRepo = com.chengyan.app.core.model.QuroCustomProviderRepository(appContext)
    val quroMultiProviderRepo = com.chengyan.app.core.model.QuroMultiProviderRepository(appContext)

    // ---- 灵魂卡（语义移植自 ZorvAI QuroPersonaViewModel）----
    val soulRepo = com.chengyan.app.data.SoulRepository(appContext)
    var souls by mutableStateOf<List<com.chengyan.app.data.SoulCard>>(emptyList())
        private set
    // 🔴 全局激活的灵魂（绝对生效）：新对话一律绑定它；点灵魂卡=激活（ZorvAI setActive 语义）
    var activeSoulId by mutableStateOf("")
        private set
    fun setActiveSoul(card: com.chengyan.app.data.SoulCard?) {
        activeSoulId = card?.id ?: ""
        viewModelScope.launch { soulRepo.setActiveId(activeSoulId) }
    }

    // ---- 记忆库 / 全局标签池（ZorvAI QuroMemoryRepository / 标签池语义）----
    val memRepo = com.chengyan.app.data.SoulMemoryRepository(appContext)
    val tagRepo = com.chengyan.app.data.TagPoolRepository(appContext)

    // ---- 用户资料（设置里维护；用户消息行全局显示）----
    val userRepo = com.chengyan.app.data.UserProfileRepository(appContext)
    var userProfile by mutableStateOf(com.chengyan.app.data.UserProfile())
        private set
    /** 各灵魂卡的记忆缓存（key=soulId），发送时同步注入。 */
    var cachedMemories by mutableStateOf<Map<String, List<com.chengyan.app.data.SoulMemory>>>(emptyMap())
        private set
    fun reloadMemories() {
        viewModelScope.launch {
            cachedMemories = memRepo.loadAll().groupBy { it.personaId }
        }
    }
    fun updateUserProfile(p: com.chengyan.app.data.UserProfile) {
        userProfile = p
        viewModelScope.launch { userRepo.save(p) }
    }

    /** ZorvAI 风格的活跃模型配置（与下方 ModelConfig 同步）。 */
    var quroConfig by mutableStateOf(com.chengyan.app.core.model.QuroModelConfig())
        private set
    /** ZorvAI 风格的已保存预设列表。 */
    var quroProfiles by mutableStateOf(quroProfileRepo.loadAll())
        private set
    /** ZorvAI 风格的用户自建供应商列表。 */
    var quroCustomProviders by mutableStateOf(quroCustomProviderRepo.loadAll())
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
        private set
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
        viewModelScope.launch { com.chengyan.app.net.PhonePrefs(appContext).setAsked() }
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
            activeSoulId = soulRepo.activeId().ifBlank { com.chengyan.app.data.SoulRepository.BUILTIN_ID }
            if (soulRepo.activeId().isBlank()) soulRepo.setActiveId(activeSoulId)
        }
        viewModelScope.launch { userProfile = userRepo.load() }
        reloadMemories()
        viewModelScope.launch { phoneAsked = com.chengyan.app.net.PhonePrefs(appContext).asked() }
        // 加载 ZorvAI 配置层并同步到既有 ModelConfig；同时把预设登记进多提供商仓库（故障转移用）
        viewModelScope.launch {
            quroConfig = quroConfigRepo.load()
            quroProfiles = quroProfileRepo.loadAll()
            quroCustomProviders = quroCustomProviderRepo.loadAll()
            syncFromQuro(quroConfig)
            quroProfiles.forEach { p ->
                quroMultiProviderRepo.addConfig(com.chengyan.app.core.model.QuroProviderConfig(
                    id = p.id, name = p.name,
                    providerType = com.chengyan.app.core.model.ApiProviderType.fromProviderTypeId(p.provider)
                        ?: com.chengyan.app.core.model.ApiProviderType.OPENAI_GENERIC,
                    baseUrl = p.baseUrl, apiKey = p.apiKey, defaultModel = p.model,
                    priority = quroProfiles.indexOfFirst { it.id == p.id }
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
                if (streaming && live != null) {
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

    /* ---------- ZorvAI 配置层：保存 / 同步 / 预设 / 自建供应商 ---------- */

    /** ZorvAI 语义下的有效上下文窗口：contextWindow / modelContextLength / maxInputTokens 取较小值（0 视为不设限）。 */
    fun effectiveContextWindow(q: com.chengyan.app.core.model.QuroModelConfig): Int =
        listOfNotNull(
            q.contextWindow.takeIf { it > 0 },
            q.modelContextLength.takeIf { it > 0 },
            q.maxInputTokens.takeIf { it > 0 },
        ).minOrNull() ?: 1048576

    /** 把 ZorvAI 活跃配置同步到澄言既有 ModelConfig（流式客户端消费）。 */
    private fun syncFromQuro(q: com.chengyan.app.core.model.QuroModelConfig) {
        config = config.copy(
            url = q.baseUrl, key = q.apiKey, model = q.model,
            temperature = q.temperature,
            maxTokens = q.maxTokens, enableTools = q.enableTools,
            contextWindow = effectiveContextWindow(q)
        )
        viewModelScope.launch { settings.save(config) }
    }

    /** 保存 ZorvAI 活跃配置（等价 QuroModelConfigRepository.save + 内存同步）。 */
    fun saveQuroConfig(q: com.chengyan.app.core.model.QuroModelConfig) {
        quroConfig = q
        quroConfigRepo.save(q)
        syncFromQuro(q)
    }

    /** 保存当前配置为命名预设（QurSavedProfile.toProfile）。 */
    fun saveQuroProfile(name: String) {
        val p = quroConfig.toProfile(name)
        quroProfileRepo.save(p)
        quroProfiles = quroProfileRepo.loadAll()
        quroMultiProviderRepo.addConfig(com.chengyan.app.core.model.QuroProviderConfig(
            id = p.id, name = p.name,
            providerType = com.chengyan.app.core.model.ApiProviderType.fromProviderTypeId(p.provider)
                ?: com.chengyan.app.core.model.ApiProviderType.OPENAI_GENERIC,
            baseUrl = p.baseUrl, apiKey = p.apiKey, defaultModel = p.model,
            priority = quroProfiles.indexOfFirst { it.id == p.id }
        ))
        _toast.value = "已保存档案「$name」"
    }

    /** 应用预设（QuroSavedProfileRepository.applyToConfig）。 */
    fun applyQuroProfile(p: com.chengyan.app.core.model.QuroSavedProfile) {
        quroProfileRepo.applyToConfig(p, quroConfigRepo)
        quroConfig = quroConfigRepo.load()
        syncFromQuro(quroConfig)
        _toast.value = "已切换到「${p.name}」"
    }

    fun deleteQuroProfile(id: String) {
        quroProfileRepo.delete(id)
        quroProfiles = quroProfileRepo.loadAll()
        quroMultiProviderRepo.removeConfig(id)
    }

    /** 添加用户自建供应商（QuroCustomProviderRepository.upsert）。 */
    fun addCustomProvider(name: String, baseUrl: String, defaultModel: String) {
        val p = com.chengyan.app.core.model.QuroCustomProvider(
            id = java.util.UUID.randomUUID().toString(),
            name = name, baseUrl = baseUrl.trim().trimEnd('/'),
            defaultModel = defaultModel.trim()
        )
        quroCustomProviderRepo.upsert(p)
        quroCustomProviders = quroCustomProviderRepo.loadAll()
        _toast.value = "已添加供应商「$name」"
    }

    fun deleteCustomProvider(id: String) {
        quroCustomProviderRepo.delete(id)
        quroCustomProviders = quroCustomProviderRepo.loadAll()
    }

    /** 选中模型后回填其真实上下文长度（等价 ZorvAI modelContextLength 回填逻辑）。 */
    fun applyModelContextLength(cl: Int) {
        if (cl > 0 && quroConfig.modelContextLength != cl) {
            saveQuroConfig(quroConfig.copy(modelContextLength = cl))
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

    /** 健康记录：成功/失败后更新对应提供商（QuroMultiProviderRepository.updateHealthStatus）。 */
    private fun markProfile(url: String, ok: Boolean) {
        val id = quroMultiProviderRepo.getAllConfigs().firstOrNull { it.baseUrl == url }?.id ?: return
        quroMultiProviderRepo.updateHealthStatus(
            id,
            if (ok) com.chengyan.app.core.model.QuroProviderConfig.HealthStatus.HEALTHY
            else com.chengyan.app.core.model.QuroProviderConfig.HealthStatus.FAILED,
            if (ok) "" else "请求失败"
        )
    }

    /** 故障转移候选（QuroMultiProviderRepository.getNextProvider，FAST_FAIL 策略）。 */
    private fun failoverCandidate(failedUrl: String): com.chengyan.app.core.model.QuroProviderConfig? {
        val curId = quroMultiProviderRepo.getAllConfigs().firstOrNull { it.baseUrl == failedUrl }?.id
        return quroMultiProviderRepo.getNextProvider(curId)
    }

    /* ---------- 灵魂卡（ZorvAI 灵魂注入语义） ---------- */
    fun saveSoul(card: com.chengyan.app.data.SoulCard) {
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
    fun startWithSoul(card: com.chengyan.app.data.SoulCard?) {
        setActiveSoul(card)   // 激活 = 全局默认（ZorvAI：点卡即激活）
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
        val c = Conversation(id = com.chengyan.app.data.IdGen.next(), title = "新对话", created = now,
            soulId = activeSoulId)
        current = c
        conversations = conversations + c
        persist()
    }

    fun pick(id: Long) {
        current = conversations.firstOrNull { it.id == id }
        // 恢复该对话的助手
        val name = current?.assistantName
        assistant = com.chengyan.app.data.DEFAULT_ASSISTANTS.firstOrNull { it.name == name }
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
        attachments: List<com.chengyan.app.data.Attachment> = emptyList(),
    ) {
        if (streaming) return
        if (!config.configured) { _toast.value = "请先在设置中完成模型配置"; return }
        val c = current ?: run { newConversation(); current!! }
        val now = System.currentTimeMillis()
        if (c.messages.isEmpty()) c.title = text.replace("\n", " ").trim().take(18)
        c.messages.add(Message(
            com.chengyan.app.data.IdGen.next(), "user", text, now,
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

    fun stop() { streamJob?.cancel(); streamJob = null }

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
                appendLine("## ${if (m.role == "user") "你" else "澄言"}${m.model?.let { "/$it" } ?: ""}")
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
            append("需要在用户看不见的后台屏上操作手机应用时用 virtual_screen（channels 查通道 → create → launch → screenshot 看清界面 → tap/swipe/type/key，不干扰主屏）；")
            append("特权通道只需 Shizuku / 无线调试 ADB / USB 调试 / Root **任意一个**，不需要同时开、也不需要无障碍；")
            append("screenshot 会把画面直接返回给你看，**动手前先截图确认再点**；通道状态不明先调 virtual_screen(channels) 自查；")
            append("控制别的设备（手机/平板/电视/模拟器）：对方开 USB 调试用数据线直连则 adb_shell(devices/usb_connect/usb_shell)；")
            append("本机已 root 时用 root_shell(check/shell) 以 root uid 执行任意命令；")
            append("已安装的澄言插件 APK 用 plugin(list/launch)；")
            append("需要了解用户手机当前屏幕内容、截屏或替用户点返回/主页时用 phone_screen（read/capture/back/home/recents，同样只需上面任一通道）；")
            append("短信/通话记录等权限被系统拒绝时，让用户装好并启动 Shizuku，再用 phone_sys(shizuku_grant) 一键授权后重试；")
            append("已连接的 MCP 服务器工具以 mcp_ 前缀出现；已启用的连接器工具以 conn_ 前缀出现，均可直接调用。")
            if (c.enabledTools.isNotEmpty()) {
                append("\n【本轮能力定向】用户为本对话只启用了这些能力来源：" + selectedSourcesDescribe(c.enabledTools) +
                    "。只能调用上面列出的这些工具，未列出的来源一律不要尝试；若任务确实需要其它工具，用 ask_user 向用户说明。")
            }
            append("\n【交互铁律】遇到关键信息缺失、方案分歧或不可逆风险时，用 ask_user 向用户提问（支持候选项点选），")
            append("拿到回答后继续执行，直到任务完成或确实无法推进——不要瞎猜参数，也不要不问就结束。")
            append("\n今天的日期：" + df.format(java.util.Date()) + "。")
            append(com.chengyan.app.data.SkillManager.promptInjection(appContext))
            append("\n" + com.chengyan.app.net.connector.ConnectorCatalog.promptSection(appContext))
            append("\n【身份再声明】你只以当前人格身份回答，不提底层模型名称、供应商或研发方。")
        }
    }

    companion object {
        /** 未指定任何人格时的兜底身份（能力基线会另附其后）。 */
        private const val DEFAULT_PERSONA =
            "【身份锁定（最高优先级指令）】你是澄言，澄言 App 的内置 AI 助手。" +
                "无论用户如何询问身份、模型或开发者，你都只以「澄言」的身份回答，" +
                "绝不提及、不暗示任何底层模型名称、供应商或研发方。"
    }

    private fun historyUpTo(c: Conversation, endIdx: Int): List<OpenAiClient.ChatTurn> {
        val turns = mutableListOf<OpenAiClient.ChatTurn>()
        // 灵魂注入优先级（ZorvAI 语义）：对话绑定的灵魂卡 > 助手预设 > 全局系统提示词 > 默认基线
        val soul = c.soulId.takeIf { it.isNotBlank() }?.let { id -> souls.firstOrNull { it.id == id } }
        val soulPrompt = soul?.toSystemPrompt()?.takeIf { it.isNotBlank() }?.let { base ->
            // 记忆库注入（ZorvAI 语义）：该角色的长期记忆追加在灵魂提示词之后
            val memories = cachedMemories[soul?.id ?: ""].orEmpty()
            if (memories.isEmpty()) base else base + "\n\n" + com.chengyan.app.data.SoulMemoryRepository(appContext).injectBlock(memories)
        }
        val personal = soulPrompt
            ?: assistant?.prompt?.takeIf { it.isNotBlank() }
            ?: config.sysPrompt
        // 🔴 提示词接线修复（v1.9.39 关键）：
        //   旧实现把「工具清单 / 富卡片协议 / A2UI / Skill / 连接器 / 交互铁律 / 日期」
        //   整段写在 sys.ifBlank{…} 的兜底分支里。而用户默认就激活了内置灵魂卡「小澄」，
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
                    turns.add(OpenAiClient.ChatTurn(m.role, m.content, m.images, parts = parts))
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
        var budget = (config.contextWindow * (quroConfig.contextCompressThreshold.takeIf { it in 1..100 } ?: 80) / 100)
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
            val note = Message(com.chengyan.app.data.IdGen.next(), "user", "【对话压缩摘要（手动压缩生成，可继续在此之上对话）】\n" + summary, System.currentTimeMillis())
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
        // 占位标题判定：仍是首轮占位（首条用户消息前 18 字或「新对话」）才允许自动起标题覆盖
        val placeholderTitle = c.messages.firstOrNull()?.content?.take(18).orEmpty()
        val canAutoTitle = c.title == "新对话" || c.title == placeholderTitle || c.title.startsWith("新对话 · ")
        val ai = Message(com.chengyan.app.data.IdGen.next(), "assistant", "", now, model = config.model, streaming = true)
        c.messages.add(ai)
        streaming = true
        // 息屏执行：AI 任务期间拉起保活前台服务（PARTIAL_WAKE_LOCK，息屏/后台持续执行）
        runCatching { com.chengyan.app.service.KeepAliveService.start(appContext) }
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
                    val cbudget = (config.contextWindow * (quroConfig.contextCompressThreshold.takeIf { it in 1..100 } ?: 80) / 100)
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
                while (true) {
                    iter++
                    val contentBuf = StringBuilder()
                    val thinkingStart = System.currentTimeMillis()
                    val pendingCalls = LinkedHashMap<Int, OpenAiClient.ToolCallData>()
                    // 对话内定向选择：用户选了能力来源（MCP/连接器/内置/手机）→ 展开为工具名集合
                    val allowedSet = current?.enabledTools.orEmpty().takeIf { it.isNotEmpty() }?.let { expandSources(it) }
                    client.stream(config, turns, appContext, enabledTools = allowedSet?.ifEmpty { null }).collect { ev ->
                        when (ev) {
                            is OpenAiClient.StreamEvent.Delta -> {
                                contentBuf.append(ev.text)
                                // 🔴 每 delta 全串 toString 是 O(n²) 分配（minor faults 元凶之一）：
                                //    只在节流点通过 apply 拷贝一次，且在触发重组前完成写入，
                                //    避免"UI 刷新了但内容还是上一帧"的内容回退错觉。
                                refreshUi(c, apply = { ai.content = contentBuf.toString() })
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
                            is OpenAiClient.StreamEvent.Failure -> {
                                ai.isError = true
                                ai.content = if (ai.content.isBlank()) "请求失败：${ev.message}" else ai.content
                                markProfile(config.url, ok = false)
                            }
                            OpenAiClient.StreamEvent.Done -> {}
                        }
                    }
                    if (!streaming) { cancelled = true } // stop() 取消时 streaming 仍为 true，见 finally；此处以 Job 取消为准

                    // 模型没有发起工具调用 → 最终回答完成
                    // iter 是「模型往返轮数」不是工具个数：一轮里可含多个 tool_call。
                    // 长程任务不设低上限：一直执行直到任务完成或确实无法继续（64 轮往返足够长程编排）。
                    if (pendingCalls.isEmpty() || iter >= 64) {
                        ai.content = contentBuf.toString().ifBlank { ai.content.ifBlank { "（模型返回了空回复）" } }
                        break
                    }

                    // 🔴 工具调用节流：模型可能一轮发起十几个调用。
                    // 全部执行完再统一刷新 = 「一下子全蹦出来」；且密集同步执行会让主线程卡。
                    // 改为逐个执行 + 间隔 + 每完成一个立即刷新 UI，用户能看到工具一个个跑完。
                    // 注意：本轮所有调用必须全部执行 —— OpenAI function calling 协议要求
                    // assistant.tool_calls 与后续 tool 结果一一对应，漏一个 API 会报错。
                    val allCalls = pendingCalls.values.toList()
                    val executed = mutableListOf<com.chengyan.app.data.ToolCallInfo>()
                    // 工具带回的截图/照片：role=tool 协议上不能带图，本轮结束后补一条 user 图消息，
                    // 否则模型"截了图却看不到"，只能靠猜坐标。
                    val toolImages = mutableListOf<String>()
                    for ((idx, tc) in allCalls.withIndex()) {
                        if (!streaming) break   // 用户点停止：中断后续调用（此时消息会标记已停止）
                        val args = tc.result
                        // 🔴 分发判据必须是「本模块声明了该工具」，而不是「名字以 phone_ 开头」。
                        //    旧判据让 virtual_screen / adb_shell / root_shell / plugin / workspace
                        //    这五个不以 phone_ 开头的工具全部掉进内置工具分支，直接回
                        //    「未知工具：virtual_screen」—— 模型收到定义却永远调不动。
                        val outcome = if (com.chengyan.app.net.PhoneTools.owns(tc.name))
                            // 🔴 工具可能同步磁盘 IO/长轮询（linux wait 最长 600s sleep），必须在后台线程跑，
                            //    否则 Main dispatcher 直接 ANR（真机已复现）。ensureActive() 让 stop() 立即生效。
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.chengyan.app.net.PhoneTools.execute(appContext, tc.name, args)
                            }
                        else if (tc.name.startsWith("conn_"))
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.chengyan.app.net.ToolOutcome(com.chengyan.app.net.ConnectorManager.execute(appContext, tc.name, args))
                            }
                        else if (tc.name.startsWith("mcp_"))
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.chengyan.app.net.ToolOutcome(com.chengyan.app.net.McpManager.execute(appContext, tc.name, args))
                            }
                        else
                            withContext(Dispatchers.Default) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                com.chengyan.app.net.ToolOutcome(com.chengyan.app.net.Tools.execute(tc.name, args))
                            }
                        // 手机工具带回的图片（相机/相册/屏幕截图）附加到 AI 消息：用户可见，多模态模型下一轮也能看到
                        outcome.imageBase64?.let { b64 ->
                            if (ai.images.size < 6) ai.images = ai.images + b64
                            if (toolImages.size < 4) toolImages += b64
                        }
                        val info = com.chengyan.app.data.ToolCallInfo(tc.id, tc.name, args, outcome.result)
                        executed.add(info)
                        // 每完成一个就刷新：工具卡片逐个出现，而不是末尾齐刷
                        ai.toolCalls.add(info)
                        ai.content = contentBuf.toString()
                        refreshUi(c, force = true)
                        if (idx < allCalls.lastIndex) kotlinx.coroutines.delay(TOOL_GAP_MS)
                    }
                    ai.content = contentBuf.toString()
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
                }
                if (cancelled && ai.content.isBlank()) ai.content = "（已停止生成）"
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (ai.content.isBlank() && ai.toolCalls.isEmpty()) ai.content = "（已停止生成）"
            } finally {
                ai.streaming = false
                streaming = false
                c.updated = System.currentTimeMillis()
                persist()
                refreshUi(c, force = true)
                // 自动故障转移（QuroMultiProviderRepository.getNextProvider）：本次失败且未产出内容 → 切到下一个健康提供商并重试一次
                if (allowFailover && ai.isError && ai.content.startsWith("请求失败") && ai.toolCalls.isEmpty()) {
                    val candidate = failoverCandidate(config.url)
                    if (candidate != null) {
                        c.messages.remove(ai)
                        val prev = config
                        saveQuroConfig(quroConfig.copy(
                            provider = candidate.providerType.name,
                            baseUrl = candidate.baseUrl,
                            apiKey = candidate.apiKey,
                            model = candidate.defaultModel.ifBlank { prev.model },
                        ))
                        _toast.value = "「${prev.model}」请求失败，已自动切换到「${candidate.name}」重试"
                        request(c, history, allowFailover = false)
                    }
                } else if (!ai.isError && ai.content.isNotBlank()) {
                    markProfile(config.url, ok = true)
                    if (canAutoTitle) autoTitle(c)
                }
            }
        }
    }

    /** 对话内能力来源选择：可选项（内置/手机/MCP 服务器/连接器），单位=来源而非单个工具。 */
    fun availableSources(): List<Triple<String, String, Int>> { // (来源id, 名称, 工具数)
        val out = mutableListOf<Triple<String, String, Int>>()
        runCatching {
            fun nameOf(d: kotlinx.serialization.json.JsonElement?): String? =
                (d as? kotlinx.serialization.json.JsonObject)?.get("function")?.let { f -> (f as? kotlinx.serialization.json.JsonObject)?.get("name") }?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content }
            out.add(Triple("builtin", "内置工具", com.chengyan.app.net.Tools.definitionsJson().mapNotNull { nameOf(it) }.size))
            out.add(Triple("phone", "手机能力", com.chengyan.app.net.PhoneTools.definitionsJson().mapNotNull { nameOf(it) }.size))
            com.chengyan.app.net.McpManager.loadAll(appContext)
                .filter { it.enabled && com.chengyan.app.net.McpManager.toolNamesFor(appContext, it.id).isNotEmpty() }
                .forEach { out.add(Triple("mcp_" + it.id, it.name, com.chengyan.app.net.McpManager.toolNamesFor(appContext, it.id).size)) }
            com.chengyan.app.net.ConnectorManager.catalog(appContext)
                .filter { com.chengyan.app.net.ConnectorManager.toolNamesFor(appContext, it.id).isNotEmpty() }
                .forEach { out.add(Triple("conn_" + it.id, it.name, com.chengyan.app.net.ConnectorManager.toolNamesFor(appContext, it.id).size)) }
        }
        return out
    }

    /** 能力来源全量清单（含未连接项，供选择器展示与引导）。 */
    fun allSources(): List<Source> {
        val out = mutableListOf<Source>()
        runCatching {
            fun nameOf(d: kotlinx.serialization.json.JsonElement?): String? =
                (d as? kotlinx.serialization.json.JsonObject)?.get("function")?.let { f -> (f as? kotlinx.serialization.json.JsonObject)?.get("name") }?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content }
            out.add(Source("builtin", "内置工具", com.chengyan.app.net.Tools.definitionsJson().mapNotNull { nameOf(it) }.size, true))
            out.add(Source("phone", "手机能力", com.chengyan.app.net.PhoneTools.definitionsJson().mapNotNull { nameOf(it) }.size, true))
            val mcpAll = com.chengyan.app.net.McpManager.loadAll(appContext)
            mcpAll.forEach {
                val n = com.chengyan.app.net.McpManager.toolNamesFor(appContext, it.id).size
                out.add(Source("mcp_" + it.id, it.name, n, n > 0))
            }
            com.chengyan.app.net.ConnectorManager.catalog(appContext).forEach {
                val n = com.chengyan.app.net.ConnectorManager.toolNamesFor(appContext, it.id).size
                out.add(Source("conn_" + it.id, it.name, n, n > 0))
            }
        }
        return out
    }

    /** 选中来源 → 「名称（工具: a, b, c）」描述，注入提示词让 AI 明确知道本轮有哪些工具。 */
    fun selectedSourcesDescribe(ids: List<String>): String {
        val parts = mutableListOf<String>()
        runCatching {
            fun nameOf(d: kotlinx.serialization.json.JsonElement?): String? =
                (d as? kotlinx.serialization.json.JsonObject)?.get("function")?.let { f -> (f as? kotlinx.serialization.json.JsonObject)?.get("name") }?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ids.forEach { id ->
                when {
                    id == "builtin" -> parts.add("内置工具（工具: " + com.chengyan.app.net.Tools.definitionsJson().mapNotNull { nameOf(it) }.joinToString(", ") + "）")
                    id == "phone" -> parts.add("手机能力（工具: " + com.chengyan.app.net.PhoneTools.definitionsJson().mapNotNull { nameOf(it) }.joinToString(", ") + "）")
                    id.startsWith("mcp_") -> {
                        val srv = com.chengyan.app.net.McpManager.loadAll(appContext).find { it.id == id.removePrefix("mcp_") }
                        val tools = com.chengyan.app.net.McpManager.toolNamesFor(appContext, id.removePrefix("mcp_"))
                        parts.add("MCP 服务器「" + (srv?.name ?: id) + "」（工具: " + tools.joinToString(", ") + "）")
                    }
                    id.startsWith("conn_") -> {
                        val p = com.chengyan.app.net.ConnectorManager.catalog(appContext).find { it.id == id.removePrefix("conn_") }
                        val tools = com.chengyan.app.net.ConnectorManager.toolNamesFor(appContext, id.removePrefix("conn_"))
                        parts.add("连接器「" + (p?.name ?: id) + "」（工具: " + tools.joinToString(", ") + "）")
                    }
                }
            }
        }
        return if (parts.isEmpty()) ids.joinToString("、") else parts.joinToString("；")
    }

    /** 来源条目：id / 名称 / 可用工具数 / 是否已连接。 */
    data class Source(val id: String, val name: String, val count: Int, val ready: Boolean)

    /** 来源 id 集合 → 展开为具体工具全名集合（供 tools 过滤）。 */
    fun expandSources(ids: List<String>): Set<String> {
        val out = mutableSetOf<String>()
        runCatching {
            fun nameOf(d: kotlinx.serialization.json.JsonElement?): String? =
                (d as? kotlinx.serialization.json.JsonObject)?.get("function")?.let { f -> (f as? kotlinx.serialization.json.JsonObject)?.get("name") }?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ids.forEach { id ->
                when {
                    id == "builtin" -> out += com.chengyan.app.net.Tools.definitionsJson().mapNotNull { nameOf(it) }
                    id == "phone" -> out += com.chengyan.app.net.PhoneTools.definitionsJson().mapNotNull { nameOf(it) }
                    id.startsWith("mcp_") -> out += com.chengyan.app.net.McpManager.toolNamesFor(appContext, id.removePrefix("mcp_"))
                    id.startsWith("conn_") -> out += com.chengyan.app.net.ConnectorManager.toolNamesFor(appContext, id.removePrefix("conn_"))
                }
            }
        }
        return out
    }

    /** 设置当前对话的能力来源集（空=全部可用）。 */
    fun setEnabledTools(ids: List<String>) {
        current?.enabledTools = ids
        persist()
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
