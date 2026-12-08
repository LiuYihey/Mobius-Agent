package com.mobius.agent.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.FishBrain
import com.mobius.agent.ai.FishMood
import com.mobius.agent.ai.FishMoodResolver
import com.mobius.agent.ai.FishStateEngine
import com.mobius.agent.ai.MemoryEngine
import com.mobius.agent.data.local.entity.ChatConversationEntity
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.data.local.entity.FishStateEntity
import com.mobius.agent.plugin.ChatActionSpec
import com.mobius.agent.plugin.PluginHostApi
import com.mobius.agent.plugin.PluginManifest
import com.mobius.agent.plugin.PluginRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 对话页 UI 状态
 */
data class ChatUiState(
    /** 当前输入框内容 */
    val input: String = "",
    /** 待发送的图片（从相册选好，还没配文 / 还没发） */
    val pendingImageUri: android.net.Uri? = null,
    /** 是否正在等待大肥鱼回复 */
    val isReplying: Boolean = false,
    /**
     * 行动层是否正在执行工具（做插件、自检、查数据……）
     *
     * true 时等待气泡固定显示「大肥鱼工作中」；
     * false 时显示「思考中 / 发呆中 / 摸鱼中」这类日常句子。
     */
    val isWorking: Boolean = false,
    /** 流式回复的实时文本（打字机效果） */
    val streamingText: String = "",
    /** 错误提示 */
    val errorMessage: String? = null,
    /** 是否已完成配置 API */
    val isConfigured: Boolean = false,
    /** 大肥鱼当前状态分档 */
    val moodTier: FishMood.Tier = FishMood.Tier.SHY,
    /** 当前状态描述 */
    val moodDescription: String = "",
    /** 大肥鱼的名字（用户起的） */
    val fishName: String = "大肥鱼",
    /** 好感度 */
    val affinity: Int = 0,
    /** 好感度档位标题 */
    val affinityTitle: String = "初次见面"
) {
    /**
     * 是否可以发送
     *
     * 必须包含 [isConfigured]：没配 API Key 时点发送只会弹一句「请先配置 API」，
     * 用户白等一趟。直接不让点更干脆。
     */
    val canSend: Boolean
        get() = (input.isNotBlank() || pendingImageUri != null) && !isReplying && isConfigured
}

/**
 * 聊天页里打开的插件动作
 */
data class OpenedChatAction(
    val pluginId: String,
    val title: String,
    val html: String,
    val manifest: PluginManifest
)

/**
 * 对话 ViewModel
 *
 * 承接原统计页的位置：现在这一页是「大肥鱼与你聊天」。
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val fishBrain: FishBrain,
    private val mailboxRunner: com.mobius.agent.ai.MailboxRunner,
    private val aiConfigStore: AiConfigStore,
    private val memoryEngine: MemoryEngine,
    private val pluginRegistry: PluginRegistry,
    private val pluginHostApi: PluginHostApi,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {

    /** 聊天页快捷动作（chat.action 槽位里的插件） */
    val chatActions: StateFlow<List<ChatActionSpec>> = pluginRegistry.observeChatActions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 打开一个动作页 */
    fun loadAction(action: ChatActionSpec, onReady: (OpenedChatAction?) -> Unit) {
        viewModelScope.launch {
            val manifest = pluginRegistry.manifestOf(action.pluginId)
            val html = pluginRegistry.pageHtml(action.pluginId, action.pageEntry)
            onReady(
                if (manifest != null && html != null) {
                    OpenedChatAction(
                        pluginId = action.pluginId,
                        title = manifest.name,
                        html = html,
                        manifest = manifest
                    )
                } else {
                    null
                }
            )
        }
    }

    /** 渲染动作页用的宿主接口 */
    fun hostApi(): PluginHostApi = pluginHostApi

    /** 全部消息 */
    val messages: StateFlow<List<ChatMessageEntity>> = fishBrain.observeMessages()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** 大肥鱼状态 */
    val fishState: StateFlow<FishStateEntity?> = fishBrain.observeState()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    /** 全部会话（翻旧对话 / 删掉不要的） */
    val conversations: StateFlow<List<ChatConversationEntity>> = fishBrain.observeConversations()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** 当前会话 id */
    val currentConversationId: StateFlow<Long> = fishBrain.currentConversationId

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    /** 当前流式请求的 Job，用于中途取消 */
    private var streamingJob: Job? = null

    /** 防止已停止的旧请求把迟到 chunk/finally 写到新一轮。 */
    private var requestGeneration = 0L

    /** 排队中的提案确认（她正在回话时点的）；Triple(消息 id, 提案 id, 插件名) */
    private var pendingProposal: Triple<Long, String, String>? = null

    /** 本次进程里已经处理过的提案消息，防止重组前的极快连点重复发送。 */
    private val handledProposalMessages = mutableSetOf<Long>()

    init {
        viewModelScope.launch {
            aiConfigStore.config.collect { config ->
                _uiState.update { it.copy(isConfigured = config.isValid) }
            }
        }
        // 她说完话后，把排队的提案确认送出去
        viewModelScope.launch {
            _uiState.collect { state ->
                if (!state.isReplying) {
                    val pending = pendingProposal
                    if (pending != null) {
                        pendingProposal = null
                        sendProposalConfirm(pending.first, pending.second, pending.third)
                    }
                }
            }
        }
        refreshMood()
    }

    /** 更新输入框 */
    fun updateInput(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    /** 发送消息（纯文字，或「图片 + 可选配文」） */
    fun send() {
        val text = _uiState.value.input.trim()
        val image = _uiState.value.pendingImageUri
        if (_uiState.value.isReplying) return

        if (image != null) {
            sendImage(image, text)
            return
        }
        if (text.isEmpty()) return

        _uiState.update {
            it.copy(
                input = "",
                isReplying = true,
                isWorking = false,
                streamingText = "",
                errorMessage = null
            )
        }

        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            try {
                // 走信箱：用户消息和主动消息、timer、事件提醒排在同一条队里，
                // 不会出现两轮 agent 同时跑。回复照旧流式吐回来。
                val reply = mailboxRunner.submitUserMessage(
                    text = text,
                    onChunk = { delta ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = it.streamingText + delta) }
                        }
                    },
                    onWorking = { working ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(isWorking = working) }
                        }
                    }
                )
                if (requestId == requestGeneration) {
                    _uiState.update {
                        it.copy(isReplying = false, isWorking = false, streamingText = "")
                    }
                }
                if (reply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "这次没收到回复，再说一次试试") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "发送失败", e)
                _uiState.update {
                    it.copy(errorMessage = friendlyError(e))
                }
            } finally {
                if (requestId == requestGeneration) {
                    _uiState.update { it.copy(isReplying = false, isWorking = false, streamingText = "") }
                }
                refreshMood()
            }
        }
    }

    /** 停止生成 */
    fun stopReplying() {
        requestGeneration++
        streamingJob?.cancel()
        streamingJob = null
        mailboxRunner.stopCurrentUserWork()
        _uiState.update { it.copy(isReplying = false, isWorking = false, streamingText = "") }
    }

    /**
     * 从相册选好一张图
     *
     * 只挂到输入框，不立即发送 —— 用户可以再输入配文，最后一起发。
     */
    fun attachImage(uri: android.net.Uri) {
        _uiState.update { it.copy(pendingImageUri = uri) }
    }

    /** 移除还没发出去的图片 */
    fun removePendingImage() {
        _uiState.update { it.copy(pendingImageUri = null) }
    }

    /**
     * 发一张图给她看
     *
     * 图片先压小、落一份到私有目录，再把 base64 随消息送进模型 ——
     * 模型是真的「看到」这张图，不是只收到一个文件路径。
     *
     * @param uri Photo Picker 返回的图片 Uri
     * @param text 可选的配文（为空就只发图）
     */
    fun sendImage(uri: android.net.Uri, text: String = "") {
        if (_uiState.value.isReplying) return
        _uiState.update {
            it.copy(
                input = "",
                pendingImageUri = null,
                isReplying = true,
                isWorking = false,
                streamingText = "",
                errorMessage = null
            )
        }

        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            try {
                val encoded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.mobius.agent.util.ImageEncoding.encode(appContext, uri)
                }
                if (encoded == null) {
                    _uiState.update {
                        it.copy(errorMessage = "这张图读不出来，换一张试试")
                    }
                    return@launch
                }

                val prompt = text.ifBlank { "看看这张图" }
                mailboxRunner.submitUserMessage(
                    text = prompt,
                    imageBase64 = encoded.base64,
                    imageMime = encoded.mime,
                    imagePath = encoded.localPath,
                    onChunk = { delta ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = it.streamingText + delta) }
                        }
                    },
                    onWorking = { working ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(isWorking = working) }
                        }
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "发图失败", e)
                _uiState.update { it.copy(errorMessage = friendlyError(e)) }
            } finally {
                if (requestId == requestGeneration) {
                    _uiState.update { it.copy(isReplying = false, isWorking = false, streamingText = "") }
                }
                refreshMood()
            }
        }
    }

    /**
     * 网络错误说人话
     *
     * 直接把 HttpURLConnection 的原文（failed to connect to /10.0.2.2...）
     * 摆给用户看，既看不懂也不知道下一步做什么。
     */
    private fun friendlyError(e: Exception): String {
        val raw = e.message.orEmpty()
        return when {
            raw.contains("failed to connect", ignoreCase = true) ||
                raw.contains("Connection refused", ignoreCase = true) ||
                raw.contains("Connection reset", ignoreCase = true) ||
                raw.contains("unexpected end of stream", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ||
                raw.contains("UnknownHost", ignoreCase = true) ->
                "连不上 AI 服务。检查一下网络，或到「设置 → 大肥鱼 AI」看看地址对不对。"

            raw.startsWith("HTTP 401") || raw.startsWith("HTTP 403") ->
                "API 密钥不对或没权限，去「设置 → 大肥鱼 AI」换一个。"

            raw.startsWith("HTTP 429") -> "调用太频繁了，过一会儿再试。"

            raw.isBlank() -> "和大肥鱼说话失败了，稍后再试试"
            else -> raw
        }
    }

    /** 清空对话记录 */
    fun clearChat() {
        viewModelScope.launch {
            fishBrain.clearChat()
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    /**
     * 开启新对话
     *
     * 旧对话**归档**（不删），并压一张交接笔记 ——
     * 她还记得刚才聊过什么，但上下文不会越滚越大。
     */
    fun startNewConversation() {
        viewModelScope.launch {
            fishBrain.startNewConversation()
            _uiState.update {
                it.copy(isWorking = false, streamingText = "", errorMessage = null)
            }
        }
    }

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    fun deleteConversation(id: Long) {
        viewModelScope.launch {
            fishBrain.deleteConversation(id)
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    /** 切回某段对话 */
    fun switchConversation(id: Long) {
        viewModelScope.launch {
            fishBrain.switchConversation(id)
            _uiState.update { it.copy(streamingText = "", errorMessage = null) }
        }
    }

    /**
     * 用户确认了 agent 的插件提案
     *
     * 提案卡片上的「让它做」：作为一条用户消息进信箱，
     * agent 收到后才会真正去 plugin.create —— 没确认不造。
     *
     * 她正在回话时不能直接发（同一时刻只允许一轮对话），
     * 这时把确认**排队**，等她说完再送出去 —— 点了不能丢。
     */
    fun confirmProposal(messageId: Long, proposalId: String, name: String, content: String) {
        if (messageId <= 0L || !handledProposalMessages.add(messageId)) return
        android.util.Log.i("ChatViewModel", "确认插件提案 $proposalId：$name")
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        if (_uiState.value.isReplying) {
            pendingProposal = Triple(messageId, proposalId, name)
            return
        }
        sendProposalConfirm(messageId, proposalId, name)
    }

    /**
     * 确认只作为后台动作交给 agent，不写入聊天历史，也不占用输入框。
     * 稳定 sourceKey 让同一张卡即使在进程重启后重复投递，也只会执行一次。
     */
    private fun sendProposalConfirm(messageId: Long, proposalId: String, name: String) {
        if (_uiState.value.isReplying) {
            pendingProposal = Triple(messageId, proposalId, name)
            return
        }
        _uiState.update {
            it.copy(
                isReplying = true,
                isWorking = false,
                streamingText = "",
                errorMessage = null
            )
        }
        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            try {
                val reply = mailboxRunner.submitUserMessage(
                    text = "【插件提案已确认】用户刚刚点击了「让它做」，" +
                        "提案 id 是 $proposalId，插件名是「$name」。" +
                        "现在直接按提案调用 plugin.create，不要再次询问是否确认；" +
                        "完成后用你自己的语气告诉用户结果。",
                    onChunk = { delta ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = it.streamingText + delta) }
                        }
                    },
                    onWorking = { working ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(isWorking = working) }
                        }
                    },
                    recordInChat = false,
                    dedupeKey = "proposal-accept:$messageId:$proposalId"
                )
                if (requestId == requestGeneration) {
                    _uiState.update {
                        it.copy(isReplying = false, isWorking = false, streamingText = "")
                    }
                }
                if (reply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "这次没收到回复，再说一次试试") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "确认插件提案失败", e)
                _uiState.update { it.copy(errorMessage = friendlyError(e)) }
            } finally {
                _uiState.update {
                    it.copy(isReplying = false, isWorking = false, streamingText = "")
                }
                refreshMood()
            }
        }
    }

    /** 用户拒绝了提案：只收起这张卡，不写系统消息，也不打扰 agent。 */
    fun dismissProposal(messageId: Long, proposalId: String, name: String, content: String) {
        if (messageId <= 0L || !handledProposalMessages.add(messageId)) return
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        android.util.Log.i("ChatViewModel", "拒绝插件提案 $proposalId：$name")
    }

    /** 刷新状态分档 */
    private fun refreshMood() {
        viewModelScope.launch {
            val state = fishBrain.getState()
            val affinity = fishBrain.currentAffinity()
            val mood = FishMoodResolver.resolve(
                affinity = affinity,
                satiety = state.satiety,
                isHungry = FishStateEngine.isHungry(state, System.currentTimeMillis()),
                isSleeping = state.isSleeping
            )
            _uiState.update {
                it.copy(
                    moodTier = mood.tier,
                    moodDescription = mood.description,
                    fishName = fishBrain.currentFishName(),
                    affinity = affinity,
                    affinityTitle = FishMoodResolver.affinityTitle(affinity)
                )
            }
        }
    }
}
