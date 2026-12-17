package com.mobius.agent.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.AiException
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
    /** 错误条上是否显示「重试」（发送失败且载荷可原样重发） */
    val canRetry: Boolean = false,
    /** 是否已完成配置 API */
    val isConfigured: Boolean = false,
    /** 大肥鱼的名字（用户起的） */
    val fishName: String = "大肥鱼",
    /** 正在后台制作的插件名；null = 当前没有造插件任务 */
    val buildingPluginName: String? = null,
    /** 造插件任务的提案原会话 id */
    val buildingConversationId: Long = 0L,
    /** 当前会话里已经发出、还在信箱排队等回复的消息（本地临时展示） */
    val queuedOutgoing: List<QueuedOutgoing> = emptyList()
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

/** 当前会话里已发出、还在信箱排队等回复的消息（仅在本地临时展示） */
data class QueuedOutgoing(
    val token: Long,
    val text: String,
    val hasImage: Boolean = false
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

    /** 造插件 Job：与普通聊天 streamingJob 分开，切会话 / 其它会话排队都不影响它 */
    private var buildJob: Job? = null

    /** 防止已停止的旧请求把迟到 chunk/finally 写在新一轮。 */
    private var requestGeneration = 0L

    /** 排队中的提案确认（它正在回话时点的） */
    private data class PendingProposal(
        val messageId: Long,
        val proposalId: String,
        val name: String,
        val reason: String,
        val plan: String,
        /** 提案卡所在会话：构建汇报必须固定落回这里，不能用「当前会话」 */
        val conversationId: Long,
        /** 点确认前的原始卡片正文（无 accepted 状态），中断时把卡片回退成可重点 */
        val originalContent: String
    )

    /** 提案确认排队：回复期间点了几张卡就排几封，**回复正常结束后**一封封送 */
    private val pendingProposals = ArrayDeque<PendingProposal>()

    /** 本次进程里已经处理过的提案消息，防止重组前的极快连点重复发送。 */
    private val handledProposalMessages = mutableSetOf<Long>()

    /** 正在造的那一张提案：用户点停止时，它的卡片也要回退成可重新点击 */
    private var activeProposal: PendingProposal? = null

    /** 最近一次失败 / 用户停止的发送载荷，供错误条「重试」原样重发 */
    private sealed interface FailedSend {
        val text: String
        val userMessageId: Long
        /** 发送时绑定的会话：导航切走后错误条和重试都不能跨会话生效 */
        val conversationId: Long

        data class Text(
            override val text: String,
            override val userMessageId: Long = 0L,
            override val conversationId: Long = 0L
        ) : FailedSend

        data class ImageUri(
            val uri: android.net.Uri,
            override val text: String,
            override val userMessageId: Long = 0L,
            override val conversationId: Long = 0L
        ) : FailedSend

        data class EncodedImage(
            val encoded: com.mobius.agent.util.ImageEncoding.Encoded,
            override val text: String,
            override val userMessageId: Long = 0L,
            override val conversationId: Long = 0L
        ) : FailedSend
    }

    private var failedSend: FailedSend? = null

    /** 造插件期间排队的发送：消息已进信箱，等前面的任务完成后按原会话处理 */
    private class QueuedTurn(
        val token: Long,
        val conversationId: Long,
        val text: String,
        val hasImage: Boolean,
        val imageUri: android.net.Uri? = null
    ) {
        @Volatile var encoded: com.mobius.agent.util.ImageEncoding.Encoded? = null
        @Volatile var running: Boolean = false
        @Volatile var working: Boolean = false
        @Volatile var replyReceived: Boolean = false
        @Volatile var userMessageId: Long = 0L
        @Volatile var buffer: String = ""
    }

    private val queuedTurns = java.util.concurrent.CopyOnWriteArrayList<QueuedTurn>()
    private val queuedJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    @Volatile private var runningQueuedTurn: QueuedTurn? = null
    private var queuedTokenSeq = 0L

    /** 在途普通发送的载荷与已落库 USER 消息 id；用户点停止时据此保留重试入口。 */
    @Volatile
    private var inFlightSend: FailedSend? = null

    @Volatile
    private var inFlightUserMessageId: Long = 0L

    @Volatile
    private var inFlightReplyReceived: Boolean = false

    init {
        viewModelScope.launch {
            aiConfigStore.config.collect { config ->
                _uiState.update { it.copy(isConfigured = config.isValid && config.enabled) }
            }
        }
        // 排队提案不再用「isReplying 变 false」全局自动放行：
        // 停止 / 切会话 / 发送失败都会让 isReplying 变 false，旧逻辑会在这些
        // 中断场景下误开建、甚至把提案送到另一个会话。
        // 现在只在聊天轮 / 造插件轮**正常完成**的位置显式 pumpNextProposal()。
        refreshMood()
    }

    /** 更新输入框 */
    fun updateInput(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    /** 错误提示看过了就收掉（同时撤掉重试动作与载荷） */
    fun clearError() {
        failedSend = null
        _uiState.update { it.copy(errorMessage = null, canRetry = false) }
    }

    private fun currentConversation(): Long = fishBrain.currentConversationId.value

    /**
     * 导航 / 换会话时清掉旧会话的失败重试载荷与错误条：
     * 否则错误条还挂着时切走，点「重试」会删掉旧会话的 USER 行、把消息发进新会话。
     */
    private fun clearRetryState() {
        failedSend = null
        _uiState.update { it.copy(errorMessage = null, canRetry = false) }
    }

    private fun hasBackgroundWork(): Boolean =
        activeProposal != null || runningQueuedTurn != null || queuedTurns.isNotEmpty()

    private fun shouldQueueSend(@Suppress("UNUSED_PARAMETER") conversationId: Long): Boolean =
        activeProposal != null || runningQueuedTurn != null || queuedTurns.isNotEmpty()

    private fun queueVisibleFor(conversationId: Long): List<QueuedOutgoing> =
        queuedTurns
            .filter { it.conversationId == conversationId && !it.running }
            .map { QueuedOutgoing(it.token, it.text, it.hasImage) }

    /**
     * 按当前会话重算「进行中 / 排队中 / 造插件提示」三类视图状态。
     *
     * 造插件任务全局继续跑，但只有原会话显示工作中的停止按钮；
     * 其它会话不显示全局「工作中」，而是显示提示条并允许继续留言排队。
     */
    private fun refreshTransientUi() {
        val currentId = currentConversation()
        val build = activeProposal
        val running = runningQueuedTurn?.takeIf { it.running && it.conversationId == currentId }
        val buildHere = build != null && build.conversationId == currentId
        val isReplying: Boolean
        val isWorking: Boolean
        val streamingText: String
        when {
            running != null -> {
                isReplying = true
                isWorking = running.working
                streamingText = running.buffer
            }
            buildHere -> {
                isReplying = true
                isWorking = true
                streamingText = ""
            }
            else -> {
                isReplying = false
                isWorking = false
                streamingText = ""
            }
        }
        val queued = queueVisibleFor(currentId)
        _uiState.update {
            it.copy(
                isReplying = isReplying,
                isWorking = isWorking,
                streamingText = streamingText,
                buildingPluginName = build?.name,
                buildingConversationId = build?.conversationId ?: 0L,
                queuedOutgoing = queued
            )
        }
    }

    private fun withUserMessageId(payload: FailedSend, id: Long): FailedSend = when (payload) {
        is FailedSend.Text -> payload.copy(userMessageId = id)
        is FailedSend.ImageUri -> payload.copy(userMessageId = id)
        is FailedSend.EncodedImage -> payload.copy(userMessageId = id)
    }

    /** 正在跑的排队消息被点停止时，给错误条保留一份可重试载荷 */
    private fun snapshotRunningQueuedTurn(conversationId: Long): FailedSend? {
        val turn = runningQueuedTurn ?: return null
        if (!turn.running || turn.conversationId != conversationId || turn.replyReceived) return null
        val id = turn.userMessageId
        return when {
            turn.encoded != null ->
                FailedSend.EncodedImage(turn.encoded!!, turn.text, id, turn.conversationId)
            turn.imageUri != null ->
                FailedSend.ImageUri(turn.imageUri, turn.text, id, turn.conversationId)
            else -> FailedSend.Text(turn.text, id, turn.conversationId)
        }
    }

    /** 发送消息（纯文字，或「图片 + 可选配文」）。 */
    fun send(replaceUserMessageId: Long = 0L) {
        val full = _uiState.value.input.trim()
        val image = _uiState.value.pendingImageUri
        if (_uiState.value.isReplying) return

        val truncated = full.length > MAX_INPUT_CHARS
        val text = if (truncated) full.take(MAX_INPUT_CHARS) else full

        if (image != null) {
            sendImage(image, text, truncated, replaceUserMessageId)
            return
        }
        if (full.isEmpty()) return
        val conversationId = currentConversation()
        if (shouldQueueSend(conversationId)) {
            enqueueTextSend(text, truncated, conversationId, replaceUserMessageId)
            return
        }
        // 用户主动发起新一轮：旧的失败重试载荷作废
        failedSend = null
        inFlightSend = FailedSend.Text(text, conversationId = conversationId)
        inFlightUserMessageId = 0L
        inFlightReplyReceived = false

        _uiState.update {
            it.copy(
                input = "",
                isReplying = true,
                isWorking = false,
                streamingText = "",
                canRetry = false,
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
            )
        }

        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            // 只有 submit 正常返回才允许放行排队提案；异常 / 取消一律不放行
            var completedNormally = false
            var persistedUserMessageId = 0L
            try {
                if (replaceUserMessageId > 0L) {
                    fishBrain.deleteMessage(replaceUserMessageId)
                }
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
                    },
                    onFirstReply = {
                        inFlightReplyReceived = true
                    },
                    onUserMessagePersisted = { id ->
                        persistedUserMessageId = id
                        inFlightUserMessageId = id
                    }
                )
                completedNormally = true
                if (requestId == requestGeneration && reply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "这次没收到回复，再说一次试试") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "发送失败", e)
                // 旧一轮迟到的失败不能写到新一轮上
                if (requestId == requestGeneration) {
                    // 失败不能把排队的提案带起来：回退卡片，让用户自己决定要不要再点
                    abortPendingProposals(includeActive = false)
                    val retryable = (e as? AiException)?.retryable ?: true
                    if (retryable) {
                        // 原文回填输入框，错误条给「重试」—— 不用等 5 秒错误消失后重打
                        failedSend = FailedSend.Text(
                            text,
                            persistedUserMessageId.takeIf { it > 0L } ?: replaceUserMessageId,
                            conversationId.takeIf { it > 0L } ?: currentConversation()
                        )
                        _uiState.update {
                            it.copy(
                                errorMessage = friendlyError(e),
                                input = text,
                                canRetry = true
                            )
                        }
                    } else {
                        // 例如「它还在忙这一条」：消息已在后台跑，重试只会重复发送
                        _uiState.update { it.copy(errorMessage = friendlyError(e), canRetry = false) }
                    }
                }
            } finally {
                if (requestId == requestGeneration) {
                    inFlightSend = null
                    inFlightUserMessageId = 0L
                    inFlightReplyReceived = false
                    _uiState.update { it.copy(isReplying = false, isWorking = false, streamingText = "") }
                }
                refreshMood()
                // 正常说完才放行排队提案；停止时 generation 已变，失败时 completedNormally=false
                if (completedNormally && requestId == requestGeneration) pumpNextProposal()
            }
        }
    }

    /**
     * 导航 / 生命周期造成的内部停止：不保留「重试」，避免旧会话的未完成载荷
     * 在新切到的会话里重发。用户在聊天页点停止按钮走 [onStopClicked]。
     */
    fun stopReplying() {
        cancelActiveWork()
        clearRetryState()
    }

    /** 用户主动点停止：普通聊天保留可重试入口；造插件则只回退提案卡。 */
    fun onStopClicked() {
        val currentId = currentConversation()
        val stoppingBuild = activeProposal != null
        val stoppedSend = if (!stoppingBuild) {
            if (!inFlightReplyReceived) {
                inFlightSend?.let { payload -> withUserMessageId(payload, inFlightUserMessageId) }
                    ?: snapshotRunningQueuedTurn(currentId)
            } else null
        } else null

        cancelActiveWork()

        if (!stoppingBuild && stoppedSend != null) {
            failedSend = stoppedSend
            val imageUri = (stoppedSend as? FailedSend.ImageUri)?.uri
            _uiState.update {
                it.copy(
                    errorMessage = "已停止，这条还没收到回复；点「重试」可以再发一次。",
                    canRetry = true,
                    input = stoppedSend.text,
                    pendingImageUri = imageUri
                )
            }
        }
    }

    /** 停止当前流式 Job 与信箱工作，并回退所有未完成提案卡。 */
    private fun cancelActiveWork() {
        requestGeneration++
        // 顺序敏感：必须先拍回退名单再 cancel()。Main.immediate 下 cancel() 可能同步跑完
        // streamingJob 的 finally，把 activeProposal 置空；若先 cancel 再 abort，
        // 正在造的那张提案卡会漏掉回退，永远停在 accepted 死状态。
        abortPendingProposals(includeActive = true)
        activeProposal = null
        streamingJob?.cancel()
        streamingJob = null
        buildJob?.cancel()
        buildJob = null
        mailboxRunner.stopCurrentUserWork()
        // 被停止的排队轮由它自己的 finally 收尾；这里先清掉视图引用阻止迟到回调再写 UI。
        runningQueuedTurn = null
        inFlightSend = null
        inFlightUserMessageId = 0L
        inFlightReplyReceived = false
        // 停止属于中断：排队提案不自动开建，正在造的也已被取消。
        refreshTransientUi()
    }

    /**
     * 撤下还没完成的提案确认：清空排队，把卡片从 accepted 回退成无状态原文，
     * 并从防连点集合里移除 —— 否则卡片永远不能再点。
     *
     * @param includeActive 是否连正在造的那张一起回退（仅用户主动停止时为 true；
     * 普通发送失败时 activeProposal 本来就是 null）。
     */
    private fun abortPendingProposals(includeActive: Boolean) {
        val queued = pendingProposals.toList()
        pendingProposals.clear()
        val targets = if (includeActive) queued + listOfNotNull(activeProposal) else queued
        android.util.Log.i(
            "ChatViewModel",
            "中断回退提案卡 ${targets.size} 张（含进行中=$includeActive，排队=${queued.size}）"
        )
        targets.forEach { p ->
            handledProposalMessages.remove(p.messageId)
            viewModelScope.launch {
                runCatching { fishBrain.updateMessageContent(p.messageId, p.originalContent) }
            }
        }
    }

    /** 一轮正常结束后，放行排队中的下一张提案卡 */
    private fun pumpNextProposal() {
        if (_uiState.value.isReplying || hasBackgroundWork()) return
        val next = pendingProposals.removeFirstOrNull() ?: return
        sendProposalConfirm(next)
    }

    /** 错误条「重试」：在新发送轮内删掉上一条失败 USER 行，再按原载荷完整重发。 */
    fun retryLast() {
        if (_uiState.value.isReplying) return
        val payload = failedSend ?: return
        val currentId = currentConversation()
        // 重试载荷带会话归属：不在原会话时丢弃，避免删错旧会话消息 / 发串会话
        if (payload.conversationId > 0L && payload.conversationId != currentId) {
            failedSend = null
            _uiState.update {
                it.copy(
                    errorMessage = "这条消息是在另一个对话里失败的，请切回原对话再试。",
                    canRetry = false
                )
            }
            return
        }
        failedSend = null
        when (payload) {
            is FailedSend.Text -> {
                _uiState.update { it.copy(errorMessage = null, canRetry = false, input = payload.text) }
                send(payload.userMessageId)
            }
            is FailedSend.ImageUri -> {
                _uiState.update { it.copy(errorMessage = null, canRetry = false) }
                sendImage(payload.uri, payload.text, replaceUserMessageId = payload.userMessageId)
            }
            is FailedSend.EncodedImage -> {
                _uiState.update { it.copy(errorMessage = null, canRetry = false) }
                resendEncodedImage(payload.encoded, payload.text, payload.userMessageId)
            }
        }
    }

    private fun enqueueTextSend(
        text: String,
        truncated: Boolean,
        conversationId: Long,
        replaceUserMessageId: Long = 0L
    ) {
        failedSend = null
        val token = ++queuedTokenSeq
        val turn = QueuedTurn(token, conversationId, text, hasImage = false)
        queuedTurns.add(turn)
        _uiState.update {
            it.copy(
                input = "",
                pendingImageUri = null,
                canRetry = false,
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
            )
        }
        if (currentConversation() == conversationId) refreshTransientUi()
        startQueuedTurn(turn, replaceUserMessageId)
    }

    private fun enqueueImageSend(
        uri: android.net.Uri,
        text: String,
        truncated: Boolean,
        conversationId: Long,
        replaceUserMessageId: Long = 0L
    ) {
        failedSend = null
        val token = ++queuedTokenSeq
        val turn = QueuedTurn(token, conversationId, text, hasImage = true, imageUri = uri)
        queuedTurns.add(turn)
        _uiState.update {
            it.copy(
                input = "",
                pendingImageUri = null,
                canRetry = false,
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
            )
        }
        if (currentConversation() == conversationId) refreshTransientUi()
        val job = viewModelScope.launch {
            var completedNormally = false
            try {
                if (replaceUserMessageId > 0L) {
                    turn.userMessageId = replaceUserMessageId
                    fishBrain.deleteMessage(replaceUserMessageId)
                }
                val encoded = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.mobius.agent.util.ImageEncoding.encode(appContext, uri)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("ChatViewModel", "排队发图编码失败", e)
                    null
                }
                if (encoded == null) {
                    if (currentConversation() == conversationId) {
                        failedSend = FailedSend.ImageUri(uri, text, replaceUserMessageId, conversationId)
                        _uiState.update {
                            it.copy(
                                input = text,
                                pendingImageUri = uri,
                                canRetry = true,
                                errorMessage = "这张图读不出来，换一张或点重试"
                            )
                        }
                    }
                    return@launch
                }
                turn.encoded = encoded
                submitQueuedTurn(turn)
                completedNormally = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "排队发图失败", e)
                onQueuedTurnFailure(turn, e)
            } finally {
                cleanupQueuedTurn(turn, completedNormally)
            }
        }
        queuedJobs[token] = job
    }

    private fun enqueueEncodedImageSend(
        encoded: com.mobius.agent.util.ImageEncoding.Encoded,
        text: String,
        conversationId: Long,
        replaceUserMessageId: Long = 0L
    ) {
        failedSend = null
        val token = ++queuedTokenSeq
        val turn = QueuedTurn(token, conversationId, text, hasImage = true)
        turn.encoded = encoded
        queuedTurns.add(turn)
        _uiState.update {
            it.copy(
                input = "",
                pendingImageUri = null,
                canRetry = false,
                errorMessage = null
            )
        }
        if (currentConversation() == conversationId) refreshTransientUi()
        startQueuedTurn(turn, replaceUserMessageId)
    }

    private fun startQueuedTurn(turn: QueuedTurn, replaceUserMessageId: Long = 0L) {
        val job = viewModelScope.launch {
            var completedNormally = false
            try {
                if (replaceUserMessageId > 0L) {
                    turn.userMessageId = replaceUserMessageId
                    fishBrain.deleteMessage(replaceUserMessageId)
                }
                submitQueuedTurn(turn)
                completedNormally = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "排队消息失败", e)
                onQueuedTurnFailure(turn, e)
            } finally {
                cleanupQueuedTurn(turn, completedNormally)
            }
        }
        queuedJobs[turn.token] = job
    }

    private suspend fun submitQueuedTurn(turn: QueuedTurn) {
        val encoded = turn.encoded
        mailboxRunner.submitUserMessage(
            text = if (encoded != null) turn.text.ifBlank { "看看这张图" } else turn.text,
            imageBase64 = encoded?.base64,
            imageMime = encoded?.mime ?: "image/jpeg",
            imagePath = encoded?.localPath,
            displayText = if (encoded != null) turn.text else null,
            conversationId = turn.conversationId,
            onChunk = { delta ->
                synchronized(turn) { turn.buffer = turn.buffer + delta }
                if (isViewingQueuedTurn(turn)) {
                    _uiState.update { it.copy(streamingText = turn.buffer, isReplying = true) }
                }
            },
            onReset = {
                synchronized(turn) { turn.buffer = "" }
                if (isViewingQueuedTurn(turn)) {
                    _uiState.update { it.copy(streamingText = "") }
                }
            },
            onWorking = { working ->
                turn.working = working
                if (isViewingQueuedTurn(turn)) {
                    _uiState.update { it.copy(isWorking = working) }
                }
            },
            onFirstReply = { turn.replyReceived = true },
            onUserMessagePersisted = { id -> onQueuedUserMessagePersisted(turn, id) }
        )
    }

    private fun isViewingQueuedTurn(turn: QueuedTurn): Boolean =
        turn.running && runningQueuedTurn === turn && currentConversation() == turn.conversationId

    private fun onQueuedUserMessagePersisted(turn: QueuedTurn, id: Long) {
        turn.userMessageId = id
        turn.running = true
        runningQueuedTurn = turn
        queuedTurns.remove(turn)
        if (currentConversation() == turn.conversationId) refreshTransientUi()
    }

    private fun onQueuedTurnFailure(turn: QueuedTurn, e: Exception) {
        if (currentConversation() != turn.conversationId) return
        abortPendingProposals(includeActive = false)
        val retryable = (e as? AiException)?.retryable ?: true
        if (!retryable) {
            _uiState.update { it.copy(errorMessage = friendlyError(e), canRetry = false) }
            return
        }
        val failedId = turn.userMessageId.takeIf { it > 0L } ?: 0L
        failedSend = when {
            turn.encoded != null ->
                FailedSend.EncodedImage(turn.encoded!!, turn.text, failedId, turn.conversationId)
            turn.imageUri != null ->
                FailedSend.ImageUri(turn.imageUri, turn.text, failedId, turn.conversationId)
            else -> FailedSend.Text(turn.text, failedId, turn.conversationId)
        }
        _uiState.update {
            it.copy(
                errorMessage = friendlyError(e),
                input = turn.text,
                pendingImageUri = if (turn.encoded == null) turn.imageUri else null,
                canRetry = true
            )
        }
    }

    private fun cleanupQueuedTurn(turn: QueuedTurn, completedNormally: Boolean) {
        queuedTurns.remove(turn)
        queuedJobs.remove(turn.token)
        if (runningQueuedTurn === turn) runningQueuedTurn = null
        if (currentConversation() == turn.conversationId) refreshTransientUi()
        // 排队任务都清空后才放行下一张提案卡
        if (completedNormally && !hasBackgroundWork() && !_uiState.value.isReplying) {
            pumpNextProposal()
        }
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
    fun sendImage(
        uri: android.net.Uri,
        text: String = "",
        truncated: Boolean = false,
        replaceUserMessageId: Long = 0L
    ) {
        if (_uiState.value.isReplying) return
        val sendConversationId = currentConversation()
        if (shouldQueueSend(sendConversationId)) {
            enqueueImageSend(uri, text, truncated, sendConversationId, replaceUserMessageId)
            return
        }
        failedSend = null
        inFlightSend = FailedSend.ImageUri(uri, text, conversationId = sendConversationId)
        inFlightUserMessageId = 0L
        inFlightReplyReceived = false
        _uiState.update {
            it.copy(
                isReplying = true,
                isWorking = false,
                streamingText = "",
                canRetry = false,
                errorMessage = if (truncated) "太长了，只发了前 $MAX_INPUT_CHARS 字" else null
            )
        }

        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            if (replaceUserMessageId > 0L) {
                try {
                    fishBrain.deleteMessage(replaceUserMessageId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("ChatViewModel", "重试前删除旧图片消息失败", e)
                    failedSend = FailedSend.ImageUri(uri, text, replaceUserMessageId, sendConversationId)
                    _uiState.update {
                        it.copy(
                            isReplying = false,
                            input = text,
                            pendingImageUri = uri,
                            canRetry = true,
                            errorMessage = "旧消息没删掉，为避免重复气泡暂时不能重试。"
                        )
                    }
                    return@launch
                }
            }
            // 编码失败（含 IO 异常）统一按 null 处理；取消必须原样抛出
            val encoded = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.mobius.agent.util.ImageEncoding.encode(appContext, uri)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "图片编码失败", e)
                null
            }
            if (encoded == null) {
                // 读图失败：配文和图都留在输入区，错误条给重试，用户不用重打配文
                failedSend = FailedSend.ImageUri(uri, text, conversationId = sendConversationId)
                inFlightSend = null
                inFlightUserMessageId = 0L
                inFlightReplyReceived = false
                _uiState.update {
                    it.copy(
                        isReplying = false,
                        input = text,
                        pendingImageUri = uri,
                        canRetry = true,
                        errorMessage = "这张图读不出来，换一张或点重试"
                    )
                }
                return@launch
            }
            // 编码成功才清空输入框和待发图片：读不出来的时候配文要留着，
            // 不然用户得把刚才那段话重打一遍。
            _uiState.update { it.copy(input = "", pendingImageUri = null) }
            runImageTurn(encoded, text, requestId, replaceUserMessageId = 0L, conversationId = sendConversationId)
        }
    }

    /** 用已编码好的图片载荷直接重发（错误条「重试」），不必重新读 Uri / 压缩 */
    private fun resendEncodedImage(
        encoded: com.mobius.agent.util.ImageEncoding.Encoded,
        text: String,
        replaceUserMessageId: Long = 0L
    ) {
        if (_uiState.value.isReplying) return
        val sendConversationId = currentConversation()
        if (shouldQueueSend(sendConversationId)) {
            enqueueEncodedImageSend(encoded, text, sendConversationId, replaceUserMessageId)
            return
        }
        _uiState.update {
            it.copy(
                isReplying = true,
                isWorking = false,
                streamingText = "",
                canRetry = false,
                errorMessage = null,
                input = "",
                pendingImageUri = null
            )
        }
        val requestId = ++requestGeneration
        streamingJob = viewModelScope.launch {
            runImageTurn(encoded, text, requestId, replaceUserMessageId, sendConversationId)
        }
    }

    /**
     * 图片消息的实际提交与收尾，sendImage 与重试共用同一条路径。
     * 调用方负责创建 streamingJob 与 requestId。
     */
    private suspend fun runImageTurn(
        encoded: com.mobius.agent.util.ImageEncoding.Encoded,
        text: String,
        requestId: Long,
        replaceUserMessageId: Long = 0L,
        conversationId: Long = 0L
    ) {
        var completedNormally = false
        var persistedUserMessageId = 0L
        inFlightSend = FailedSend.EncodedImage(encoded, text, conversationId = conversationId)
        inFlightUserMessageId = 0L
        inFlightReplyReceived = false
        try {
            if (replaceUserMessageId > 0L) {
                fishBrain.deleteMessage(replaceUserMessageId)
            }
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
                },
                onFirstReply = {
                    inFlightReplyReceived = true
                },
                onUserMessagePersisted = { id ->
                    persistedUserMessageId = id
                    inFlightUserMessageId = id
                }
            )
            completedNormally = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatViewModel", "发图失败", e)
            if (requestId == requestGeneration) {
                abortPendingProposals(includeActive = false)
                val retryable = (e as? AiException)?.retryable ?: true
                if (retryable) {
                    // 已编码的字节直接留着重试，不再依赖临时 Uri 授权
                    failedSend = FailedSend.EncodedImage(
                        encoded,
                        text,
                        persistedUserMessageId.takeIf { it > 0L } ?: replaceUserMessageId,
                        conversationId.takeIf { it > 0L } ?: currentConversation()
                    )
                    _uiState.update {
                        it.copy(
                            errorMessage = friendlyError(e),
                            input = text,
                            canRetry = true
                        )
                    }
                } else {
                    _uiState.update { it.copy(errorMessage = friendlyError(e), canRetry = false) }
                }
            }
        } finally {
            if (requestId == requestGeneration) {
                inFlightSend = null
                inFlightUserMessageId = 0L
                inFlightReplyReceived = false
                _uiState.update { it.copy(isReplying = false, isWorking = false, streamingText = "") }
            }
            refreshMood()
            if (completedNormally && requestId == requestGeneration) pumpNextProposal()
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
        clearRetryState()
        // 还在回话 / 正在造插件时先停：否则回复会落进旧会话，在界面上「凭空消失」
        if (_uiState.value.isReplying || activeProposal != null) stopReplying()
        viewModelScope.launch {
            fishBrain.startNewConversation()
            _uiState.update {
                it.copy(isWorking = false, streamingText = "", errorMessage = null)
            }
            refreshTransientUi()
        }
    }

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    fun deleteConversation(id: Long) {
        clearRetryState()
        if (_uiState.value.isReplying || activeProposal != null) stopReplying()
        viewModelScope.launch {
            fishBrain.deleteConversation(id)
            _uiState.update { it.copy(errorMessage = null) }
            refreshTransientUi()
        }
    }

    /** 切回某段对话；造插件是后台长任务，跨会话继续，REPORT 固定送回原会话。 */
    fun switchConversation(id: Long) {
        // 失败载荷 / 错误条属于旧会话，切走就清掉，避免跨会话重试发串。
        clearRetryState()
        // 只停止普通聊天轮；activeProposal 存在说明正在造插件，切会话不能打断它。
        if (_uiState.value.isReplying && activeProposal == null) stopReplying()
        viewModelScope.launch {
            fishBrain.switchConversation(id)
            refreshTransientUi()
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
        content: String,
        originalContent: String
    ) {
        if (messageId <= 0L || !handledProposalMessages.add(messageId)) return
        // 提案卡属于用户当前正在看的会话；构建汇报以后固定落回这个 id，
        // 即使用户造插件期间切走会话也不串。
        val conversationId = currentConversationId.value
        val pending = PendingProposal(
            messageId = messageId,
            proposalId = proposalId,
            name = name,
            reason = reason,
            plan = plan,
            conversationId = conversationId,
            originalContent = originalContent
        )
        android.util.Log.i(
            "ChatViewModel",
            "确认插件提案 $proposalId：$name（会话 $conversationId）"
        )
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        if (_uiState.value.isReplying || hasBackgroundWork()) {
            pendingProposals.addLast(pending)
            return
        }
        sendProposalConfirm(pending)
    }

    /**
     * 点「让它做」之后直接起后台造插件 loop
     *
     * 不再走聊天首轮：上下文只有提案本身，工具是全套工作区工具，
     * 做完后由 loop 里的 report_to_user 把结果写进**提案原会话**。
     */
    private fun sendProposalConfirm(pending: PendingProposal) {
        if (_uiState.value.isReplying || hasBackgroundWork()) {
            pendingProposals.addFirst(pending)
            return
        }
        if (!aiConfigStore.config.value.enabled) {
            _uiState.update { it.copy(errorMessage = "已关闭，去设置里打开") }
            // 没真正开建：卡片回退成可点击，别留在 accepted 死状态
            handledProposalMessages.remove(pending.messageId)
            viewModelScope.launch {
                runCatching { fishBrain.updateMessageContent(pending.messageId, pending.originalContent) }
            }
            return
        }
        activeProposal = pending
        _uiState.update { it.copy(errorMessage = null) }
        // 只让提案原会话进入「工作中」；其它会话继续可发送，留言会在信箱里排队。
        refreshTransientUi()
        buildJob = viewModelScope.launch {
            // 只有构建正常结束才放行队列里的下一张；停止 / 失败都不放行
            var completedNormally = false
            try {
                // 造插件也投进信箱排队：不经过信箱锁的话，会和主动行为同时跑两轮 agent。
                val built = mailboxRunner.submitPluginBuild(
                    proposalId = pending.proposalId,
                    name = pending.name,
                    reason = pending.reason,
                    plan = pending.plan,
                    conversationId = pending.conversationId,
                    onWorking = { working ->
                        // 只有还在原会话看的时候才更新「工作中」；切到别的会话时该会话应可留言
                        if (activeProposal === pending &&
                            currentConversation() == pending.conversationId
                        ) {
                            _uiState.update { it.copy(isWorking = working) }
                        }
                    }
                )
                if (activeProposal === pending && !built) {
                    // 构建明确失败：卡片回退成原始可点击状态，用户可直接点「让它做」重做。
                    abortPendingProposals(includeActive = true)
                    _uiState.update {
                        it.copy(errorMessage = "这次没做成，点卡片上的「让它做」可以再试一次")
                    }
                } else if (built) {
                    // 只有真正构建成功才放行排队的下一张；失败不能把队列误带起来。
                    completedNormally = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "造插件失败", e)
                if (activeProposal === pending) {
                    abortPendingProposals(includeActive = true)
                    _uiState.update {
                        it.copy(
                            errorMessage = "${friendlyError(e)} 卡片已恢复，可点「让它做」再试一次。"
                        )
                    }
                }
            } finally {
                if (activeProposal === pending) activeProposal = null
                buildJob = null
                refreshTransientUi()
                if (completedNormally && !hasBackgroundWork() && !_uiState.value.isReplying) {
                    pumpNextProposal()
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
