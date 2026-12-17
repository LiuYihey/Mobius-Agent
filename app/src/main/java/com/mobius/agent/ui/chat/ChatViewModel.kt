package com.mobius.agent.ui.chat

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.AgentTurnState
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.FishBrain
import com.mobius.agent.ai.LiveTurn
import com.mobius.agent.ai.LiveTurnKind
import com.mobius.agent.ai.MailboxRunner
import com.mobius.agent.data.local.dao.MailDao
import com.mobius.agent.data.local.dao.PendingUserMail
import com.mobius.agent.data.local.entity.ChatConversationEntity
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.util.ImageEncoding
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject

/**
 * 对话页 UI 状态
 *
 * 回复、排队、造插件进度全部来自进程级的信箱 / AgentTurnState：
 * 本 ViewModel 被销毁重建后，界面仍能接着显示正在进行的输出。
 */
data class ChatUiState(
    /** 当前输入框内容 */
    val input: String = "",
    /** 待发送的图片（从相册选好，还没配文 / 还没发） */
    val pendingImageUri: Uri? = null,
    /** 正在压缩 / 投递上一条消息 */
    val isSending: Boolean = false,
    /** 当前会话是否正在等大肥鱼回复（含造插件工作轮） */
    val isReplying: Boolean = false,
    /**
     * 行动层是否正在执行工具（查数据、做插件……）
     *
     * true 时等待气泡固定显示「大肥鱼工作中」；
     * false 时显示「思考中 / 发呆中 / 摸鱼中」这类日常句子。
     */
    val isWorking: Boolean = false,
    /** 流式回复的实时文本 */
    val streamingText: String = "",
    /** 是否已完成配置 API */
    val isConfigured: Boolean = false,
    /** 大肥鱼的名字（用户起的） */
    val fishName: String = "大肥鱼",
    /** 正在后台制作的插件名；null = 当前没有造插件任务 */
    val buildingPluginName: String? = null,
    /** 造插件任务所属会话 id */
    val buildingConversationId: Long = 0L,
    /** 当前会话里已发出、还在信箱排队等回复的消息（来自信箱 PENDING 信） */
    val queuedOutgoing: List<QueuedOutgoing> = emptyList(),
    /** 已经开跑但用户消息还没落库的临时气泡，避免排队气泡消失时闪一下 */
    val activeUserBubble: QueuedOutgoing? = null,
    /** 当前会话没有在跑，但有消息排在别的会话后面：显示「大肥鱼消息排队中…」 */
    val queuedWaiting: Boolean = false
) {
    /** 是否可以发送（没配 API 就不许点，正在回复当前会话时也不许点） */
    val canSend: Boolean
        get() = (input.isNotBlank() || pendingImageUri != null) &&
            !isReplying && !isSending && isConfigured
}

/** 排队的用户消息（本地临时展示，内容来自信箱里的 PENDING 信） */
data class QueuedOutgoing(
    val token: Long,
    val text: String,
    val hasImage: Boolean = false
)

/** 从信箱 PENDING 信的 payload 里解析出当前会话要展示的排队气泡；纯逻辑，便于单测 */
internal fun parseQueuedOutgoing(
    id: Long,
    payload: String,
    currentConversationId: Long
): QueuedOutgoing? {
    val json = runCatching { JSONObject(payload) }.getOrNull() ?: return null
    val conversationId = json.optLong("conversationId", 0L)
    if (conversationId <= 0L || conversationId != currentConversationId) return null
    val text = if (json.has("displayText")) json.optString("displayText") else json.optString("text")
    val hasImage = json.optString("imageBase64").isNotBlank() || json.optString("imagePath").isNotBlank()
    return QueuedOutgoing(token = id, text = text, hasImage = hasImage)
}

/**
 * 对话 ViewModel
 *
 * 它只做三件事：发消息（投信箱）、切会话、把进程级状态映射成界面状态。
 * 真正的 agent 生成跑在 MailboxRunner 的进程级作用域里，所以：
 * - 切到别的会话，原会话的输出不停，切回来接着看；
 * - 在别的会话发消息，进信箱排队，界面提示「大肥鱼消息排队中…」；
 * - 退后台 / Activity 重建，回来依然能看到正在输出或已经完成的结果。
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val fishBrain: FishBrain,
    private val mailboxRunner: MailboxRunner,
    private val aiConfigStore: AiConfigStore,
    private val mailDao: MailDao,
    private val agentTurnState: AgentTurnState,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    companion object {
        /** 单条输入上限：再长就不是「一句话」了，模型也吃不完 */
        private const val MAX_INPUT_CHARS = 4000
    }

    /** 当前会话的消息 */
    val messages: StateFlow<List<ChatMessageEntity>> = fishBrain.observeMessages()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** 历史会话（只含有内容的会话） */
    val conversations: StateFlow<List<ChatConversationEntity>> = fishBrain.observeConversations()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** 当前会话 id；0 = 还没开始对话的初始页 */
    val currentConversationId: StateFlow<Long> = fishBrain.currentConversationId

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private data class LiveSnapshot(
        val currentId: Long,
        val pending: List<PendingUserMail>,
        val active: LiveTurn?
    )

    init {
        viewModelScope.launch {
            aiConfigStore.config.collect { config ->
                _uiState.update { it.copy(isConfigured = config.isValid && config.enabled) }
            }
        }
        viewModelScope.launch {
            combine(
                fishBrain.currentConversationId,
                mailDao.observePendingUserMessages(),
                agentTurnState.active
            ) { currentId, pending, active ->
                LiveSnapshot(currentId, pending, active)
            }.collect { snapshot ->
                applyLiveState(snapshot)
            }
        }
        refreshMood()
    }

    /** 把「当前会话 + 信箱排队 + 正在跑的回合」映射成界面状态 */
    private fun applyLiveState(snapshot: LiveSnapshot) {
        val currentId = snapshot.currentId
        val active = snapshot.active
        val activeHere = active != null && currentId > 0L && active.conversationId == currentId
        val queued = snapshot.pending.mapNotNull { row ->
            parseQueuedOutgoing(row.id, row.payload, currentId)
        }
        val activeUserBubble = if (
            activeHere && active != null &&
            active.kind == LiveTurnKind.CHAT && !active.userMessagePersisted
        ) {
            QueuedOutgoing(
                token = -active.token,
                text = active.userText,
                hasImage = active.hasImage
            )
        } else {
            null
        }
        val building = active?.takeIf { it.kind == LiveTurnKind.PLUGIN_BUILD }
        _uiState.update {
            it.copy(
                isReplying = activeHere,
                isWorking = activeHere && active?.working == true,
                streamingText = if (activeHere && active?.kind == LiveTurnKind.CHAT) {
                    active.streamingText
                } else {
                    ""
                },
                buildingPluginName = building?.title,
                buildingConversationId = building?.conversationId ?: 0L,
                queuedOutgoing = queued,
                activeUserBubble = activeUserBubble,
                queuedWaiting = queued.isNotEmpty() && !activeHere
            )
        }
    }

    /** 更新输入框 */
    fun updateInput(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    /** 从相册选好一张图：先挂到输入框，用户可继续写配文再一起发 */
    fun attachImage(uri: Uri) {
        _uiState.update { it.copy(pendingImageUri = uri) }
    }

    /** 移除还没发出去的图片 */
    fun removePendingImage() {
        _uiState.update { it.copy(pendingImageUri = null) }
    }

    /**
     * 发送当前输入（纯文字，或「图片 + 可选配文」）
     *
     * 只负责把消息投进信箱；回复由信箱在进程级协程里跑完并落库。
     * 如果当前会话正在回话则不能发；如果别的会话在回话，这条消息会进信箱排队。
     */
    fun send() {
        val state = _uiState.value
        val full = state.input.trim()
        val image = state.pendingImageUri
        if (full.isEmpty() && image == null) return
        if (state.isReplying || state.isSending) return

        val truncated = full.length > MAX_INPUT_CHARS
        val text = if (truncated) full.take(MAX_INPUT_CHARS) else full
        if (truncated) toast("太长了，只发了前 $MAX_INPUT_CHARS 字")

        _uiState.update { it.copy(isSending = true) }
        viewModelScope.launch {
            try {
                // 空草稿页发出第一句话时，才真正创建会话并进入历史记录；
                // 先定好归属会话再编码图片，避免编码期间切会话把消息发串。
                val conversationId = fishBrain.ensureConversationForMessage()
                val encoded = if (image != null) {
                    withContext(Dispatchers.IO) { ImageEncoding.encode(appContext, image) }
                } else {
                    null
                }
                _uiState.update { it.copy(input = "", pendingImageUri = null) }
                if (encoded != null) {
                    mailboxRunner.enqueueUserMessage(
                        text = text.ifBlank { "看看这张图" },
                        imageBase64 = encoded.base64,
                        imageMime = encoded.mime,
                        imagePath = encoded.localPath,
                        displayText = text,
                        conversationId = conversationId
                    )
                } else {
                    mailboxRunner.enqueueUserMessage(
                        text = text,
                        conversationId = conversationId
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ChatViewModel", "发送失败", e)
                // 读图失败 / 投递失败：原文与图片都留在输入区，用户不用重打
                _uiState.update { it.copy(input = full, pendingImageUri = image) }
                if (image != null) toast("这张图读不出来，换一张")
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    /**
     * 用户点停止：只取消信箱里正在跑的这一轮
     *
     * 普通聊天会停止流式输出并保留已落库的用户气泡；
     * 造插件会被取消并由信箱侧把提案卡回退成可再点。
     */
    fun onStopClicked() {
        mailboxRunner.stopCurrentUserWork()
    }

    /**
     * 开启新对话
     *
     * 只是回到还没有消息的初始页面，不立刻往历史记录里塞一条空会话；
     * 旧对话归档并压交接笔记。正在生成的输出不受影响，切回旧会话还能接着看。
     */
    fun startNewConversation() {
        viewModelScope.launch {
            fishBrain.startNewConversation()
        }
    }

    /** 切回某段对话；正在生成的输出继续跑，原会话切回去能看到实时进度 */
    fun switchConversation(id: Long) {
        viewModelScope.launch {
            fishBrain.switchConversation(id)
        }
    }

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    fun deleteConversation(id: Long) {
        if (agentTurnState.active.value?.conversationId == id) {
            mailboxRunner.stopCurrentUserWork()
        }
        viewModelScope.launch {
            fishBrain.deleteConversation(id)
        }
    }

    /**
     * 用户确认了 agent 的插件提案
     *
     * 把卡片标成 accepted 并投一封造插件信进信箱排队；
     * 失败 / 停止由信箱侧自动把卡片回退成原始可再点状态。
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
        if (messageId <= 0L) return
        val conversationId = fishBrain.currentConversationId.value
        viewModelScope.launch {
            fishBrain.updateMessageContent(messageId, content)
            if (conversationId <= 0L) {
                runCatching { fishBrain.updateMessageContent(messageId, originalContent) }
                return@launch
            }
            try {
                mailboxRunner.enqueuePluginBuild(
                    pluginId = proposalId,
                    name = name,
                    reason = reason,
                    plan = plan,
                    conversationId = conversationId,
                    messageId = messageId,
                    originalContent = originalContent
                )
            } catch (e: Exception) {
                Log.w("ChatViewModel", "提交造插件任务失败", e)
                runCatching { fishBrain.updateMessageContent(messageId, originalContent) }
            }
        }
    }

    /** 用户拒绝了提案：只收起这张卡，不写系统消息，也不打扰 agent。 */
    fun dismissProposal(messageId: Long, proposalId: String, name: String, content: String) {
        if (messageId <= 0L) return
        viewModelScope.launch { fishBrain.updateMessageContent(messageId, content) }
        Log.i("ChatViewModel", "拒绝插件提案 $proposalId：$name")
    }

    /** 刷新顶栏要显示的名字 */
    private fun refreshMood() {
        viewModelScope.launch {
            val fishName = fishBrain.currentFishName()
            _uiState.update { it.copy(fishName = fishName) }
        }
    }

    private fun toast(message: String) {
        runCatching {
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }
}
