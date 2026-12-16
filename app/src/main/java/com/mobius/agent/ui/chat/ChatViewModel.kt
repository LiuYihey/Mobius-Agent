package com.mobius.agent.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.FishBrain
import com.mobius.agent.data.local.entity.ChatConversationEntity
import com.mobius.agent.data.local.entity.ChatMessageEntity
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
    /** 大肥鱼的名字（用户起的） */
    val fishName: String = "大肥鱼"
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
 * 对话 ViewModel
 *
 * 承接原统计页的位置：现在这一页是「大肥鱼与你聊天」。
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val fishBrain: FishBrain,
    private val mailboxRunner: com.mobius.agent.ai.MailboxRunner,
    private val aiConfigStore: AiConfigStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {

    companion object {
        /** 单条输入上限：再长就不是「一句话」了，模型也吃不完 */
        private const val MAX_INPUT_CHARS = 4000
    }

    /** 全部消息 */
    val messages: StateFlow<List<ChatMessageEntity>> = fishBrain.observeMessages()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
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

    /** 防止已停止的旧请求把迟到 chunk/finally 写在新一轮。 */
    private var requestGeneration = 0L

    /** 排队中的提案确认（它正在回话时点的） */
    private data class PendingProposal(
        val messageId: Long,
        val proposalId: String,
        val name: String,
        val reason: String,
        val plan: String
    )

    /** 提案确认排队：回复期间点了几张卡就排几封，回完一封送一封 */
    private val pendingProposals = ArrayDeque<PendingProposal>()

    /** 本次进程里已经处理过的提案消息，防止重组前的极快连点重复发送。 */
    private val handledProposalMessages = mutableSetOf<Long>()

    init {
        viewModelScope.launch {
            aiConfigStore.config.collect { config ->
                _uiState.update { it.copy(isConfigured = config.isValid && config.enabled) }
            }
        }
        // 它说完话后，把排队的提案确认逐个送出去
        viewModelScope.launch {
            _uiState.collect { state ->
                if (!state.isReplying) {
                    val pending = pendingProposals.removeFirstOrNull()
                    if (pending != null) {
                        sendProposalConfirm(
                            pending.messageId,
                            pending.proposalId,
                            pending.name,
                            pending.reason,
                            pending.plan
                        )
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

    /** 错误提示看过了就收掉 */
    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /** 发送消息（纯文字，或「图片 + 可选配文」） */
    fun send() {
        val full = _uiState.value.input.trim()
        val image = _uiState.value.pendingImageUri
        if (_uiState.value.isReplying) return

        val truncated = full.length > MAX_INPUT_CHARS
        val text = if (truncated) full.take(MAX_INPUT_CHARS) else full

        if (image != null) {
            sendImage(image, text, truncated)
            return
        }
        if (full.isEmpty()) return

        _uiState.update {
            it.copy(
                input = "",
                isReplying = true,
                isWorking = false,
                streamingText = "",
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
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
                    // 模型在调工具那一轮顺手写的正文要撤掉：等结果回来它会重写一遍
                    onReset = {
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = "") }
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
                if (requestId == requestGeneration && reply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "这次没收到回复，再说一次试试") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "发送失败", e)
                // 旧一轮迟到的失败不能写到新一轮上
                if (requestId == requestGeneration) {
                    _uiState.update {
                        it.copy(errorMessage = friendlyError(e))
                    }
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
     * 发一张图给它看
     *
     * 图片先压小、落一份到私有目录，再把 base64 随消息送进模型 ——
     * 模型是真的「看到」这张图，不是只收到一个文件路径。
     *
     * @param uri Photo Picker 返回的图片 Uri
     * @param text 可选的配文（为空就只发图）
     * @param truncated 配文是否被截断过（提示用户）
     */
    fun sendImage(uri: android.net.Uri, text: String = "", truncated: Boolean = false) {
        if (_uiState.value.isReplying) return
        _uiState.update {
            it.copy(
                isReplying = true,
                isWorking = false,
                streamingText = "",
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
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
                // 编码成功才清空输入框和待发图片：读不出来的时候配文要留着，
                // 不然用户得把刚才那段话重打一遍。
                _uiState.update { it.copy(input = "", pendingImageUri = null) }

                mailboxRunner.submitUserMessage(
                    text = text.ifBlank { "看看这张图" },
                    imageBase64 = encoded.base64,
                    imageMime = encoded.mime,
                    imagePath = encoded.localPath,
                    // 气泡里只显示用户真打过的字；只发图时是空串
                    displayText = text,
                    onChunk = { delta ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = it.streamingText + delta) }
                        }
                    },
                    onReset = {
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(streamingText = "") }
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
        // 域名解析失败的原文是「Unable to resolve host "xxx": No address associated with hostname」，
        // 里面没有 "UnknownHost" 这个词（那是类名），只看 message 会漏判，
        // 结果把英文原文直接摆给用户 —— 这里按类型和原文一起认。
        val host = Regex("Unable to resolve host \"([^\"]+)\"").find(raw)?.groupValues?.getOrNull(1)
        return when {
            e is java.net.UnknownHostException ||
                raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("No address associated with hostname", ignoreCase = true) ->
                if (host != null) {
                    "连不上 $host：域名解析失败。检查一下网络 / 代理 / VPN，" +
                        "或到「设置 → 大肥鱼 AI」换一个地址。"
                } else {
                    "连不上 AI 服务：域名解析失败，检查一下网络或换个地址。"
                }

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

    /**
     * 开启新对话
     *
     * 旧对话**归档**（不删），并压一张交接笔记 ——
     * 它还记得刚才聊过什么，但上下文不会越滚越大。
     */
    fun startNewConversation() {
        // 还在回话时先停：否则这条回复会落进旧会话，在界面上「凭空消失」
        if (_uiState.value.isReplying) stopReplying()
        viewModelScope.launch {
            fishBrain.startNewConversation()
            _uiState.update {
                it.copy(isWorking = false, streamingText = "", errorMessage = null)
            }
        }
    }

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    fun deleteConversation(id: Long) {
        if (_uiState.value.isReplying) stopReplying()
        viewModelScope.launch {
            fishBrain.deleteConversation(id)
            _uiState.update { it.copy(errorMessage = null) }
        }
    }

    /** 切回某段对话 */
    fun switchConversation(id: Long) {
        if (_uiState.value.isReplying) stopReplying()
        viewModelScope.launch {
            fishBrain.switchConversation(id)
            _uiState.update { it.copy(streamingText = "", errorMessage = null) }
        }
    }

    /**
     * 用户确认了 agent 的插件提案
     *
     * 提案卡片上的「让它做」：直接起后台造插件 loop，
     * agent 收到后才会真正动手写草稿 —— 没确认不造。
     *
     * 它正在回话时不能直接发（同一时刻只允许一轮对话），
     * 这时把确认**排队**，等它说完再送出去 —— 点了不能丢。
     */
    fun confirmProposal(
        messageId: Long,
        proposalId: String,
        name: String,
        reason: String,
        plan: String,
        content: String
    ) {
        if (messageId <= 0L || !handledProposalMessages.add(messageId)) return
        android.util.Log.i("ChatViewModel", "确认插件提案 $proposalId：$name")
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        if (_uiState.value.isReplying) {
            pendingProposals.addLast(PendingProposal(messageId, proposalId, name, reason, plan))
            return
        }
        sendProposalConfirm(messageId, proposalId, name, reason, plan)
    }

    /**
     * 点「让它做」之后直接起后台造插件 loop
     *
     * 不再走聊天首轮：上下文只有提案本身，工具是全套工作区工具，
     * 做完后由 loop 里的 report_to_user 把结果写进聊天。
     */
    private fun sendProposalConfirm(
        messageId: Long,
        proposalId: String,
        name: String,
        reason: String,
        plan: String
    ) {
        if (_uiState.value.isReplying) {
            pendingProposals.addLast(PendingProposal(messageId, proposalId, name, reason, plan))
            return
        }
        if (!aiConfigStore.config.value.enabled) {
            _uiState.update { it.copy(errorMessage = "已关闭，去设置里打开") }
            return
        }
        // 造插件期间也算「回话中」：不能同时再发消息，也要有停止按钮
        _uiState.update {
            it.copy(isReplying = true, isWorking = true, streamingText = "", errorMessage = null)
        }
        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            try {
                // 造插件也投进信箱排队：不经过信箱锁的话，会和主动行为同时跑两轮 agent。
                val built = mailboxRunner.submitPluginBuild(
                    proposalId = proposalId,
                    name = name,
                    reason = reason,
                    plan = plan,
                    onWorking = { working ->
                        if (requestId == requestGeneration) {
                            _uiState.update { it.copy(isWorking = working) }
                        }
                    }
                )
                if (requestId == requestGeneration && !built) {
                    _uiState.update { it.copy(errorMessage = "这次没做成，等会儿再试一次") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "造插件失败", e)
                _uiState.update { it.copy(errorMessage = friendlyError(e)) }
            } finally {
                if (requestId == requestGeneration) {
                    _uiState.update {
                        it.copy(isReplying = false, isWorking = false, streamingText = "")
                    }
                }
            }
        }
    }

    /** 用户拒绝了提案：只收起这张卡，不写系统消息，也不打扰 agent。 */
    fun dismissProposal(messageId: Long, proposalId: String, name: String, content: String) {
        if (messageId <= 0L || !handledProposalMessages.add(messageId)) return
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        android.util.Log.i("ChatViewModel", "拒绝插件提案 $proposalId：$name")
    }

    /** 刷新顶栏要显示的名字 */
    private fun refreshMood() {
        viewModelScope.launch {
            val fishName = fishBrain.currentFishName()
            _uiState.update { it.copy(fishName = fishName) }
        }
    }
}
