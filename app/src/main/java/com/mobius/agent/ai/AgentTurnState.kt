package com.mobius.agent.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** 当前正在跑的这一轮属于哪类任务 */
enum class LiveTurnKind {
    /** 普通聊天回复 */
    CHAT,
    /** 用户点「让它做」后的造插件任务 */
    PLUGIN_BUILD
}

/**
 * 正在进行的 agent 回合（进程级，不随聊天页销毁 / 切会话消失）
 *
 * @param token 回合标识，用来挡住上一轮的迟到回调
 * @param conversationId 这一轮固定归属的会话
 * @param userText 本轮用户发的话（用于首条消息落库前的占位气泡）
 * @param hasImage 本轮是否带图
 * @param userMessagePersisted 用户消息是否已经落库；落库后界面改读聊天记录，避免重复气泡
 * @param working 行动层是否正在执行工具
 * @param streamingText 已经清洗过的、可以直接显示在流式气泡里的正文
 * @param title 造插件时显示的任务名
 */
data class LiveTurn(
    val token: Long,
    val conversationId: Long,
    val kind: LiveTurnKind,
    val userText: String = "",
    val hasImage: Boolean = false,
    val userMessagePersisted: Boolean = true,
    val working: Boolean = false,
    val streamingText: String = "",
    val title: String? = null
)

/**
 * 当前活跃 agent 回合的唯一真源
 *
 * 信箱是所有 agent 工作的唯一队列；界面无论切到哪个会话、是否被系统重建，
 * 都只是订阅这里的状态 —— 回复本体在信箱协程里继续跑并最终落库，
 * 所以「切会话回来接着看」「退后台回来还能看到结果」都不依赖 ViewModel 存活。
 */
@Singleton
class AgentTurnState @Inject constructor() {

    private val sequence = AtomicLong(0L)

    private val _active = MutableStateFlow<LiveTurn?>(null)
    val active: StateFlow<LiveTurn?> = _active.asStateFlow()

    fun startConversationTurn(
        conversationId: Long,
        userText: String,
        hasImage: Boolean
    ): Long {
        val token = sequence.incrementAndGet()
        _active.value = LiveTurn(
            token = token,
            conversationId = conversationId,
            kind = LiveTurnKind.CHAT,
            userText = userText,
            hasImage = hasImage,
            userMessagePersisted = false,
            working = false,
            streamingText = ""
        )
        return token
    }

    fun startPluginBuild(conversationId: Long, name: String): Long {
        val token = sequence.incrementAndGet()
        _active.value = LiveTurn(
            token = token,
            conversationId = conversationId,
            kind = LiveTurnKind.PLUGIN_BUILD,
            userMessagePersisted = true,
            working = true,
            title = name
        )
        return token
    }

    fun markUserMessagePersisted(token: Long) {
        _active.update { current ->
            if (current?.token == token) current.copy(userMessagePersisted = true) else current
        }
    }

    fun appendChunk(token: Long, delta: String) {
        if (delta.isEmpty()) return
        _active.update { current ->
            if (current?.token == token && current.kind == LiveTurnKind.CHAT) {
                current.copy(streamingText = current.streamingText + delta)
            } else {
                current
            }
        }
    }

    fun resetStream(token: Long) {
        _active.update { current ->
            if (current?.token == token && current.kind == LiveTurnKind.CHAT) {
                current.copy(streamingText = "")
            } else {
                current
            }
        }
    }

    fun setWorking(token: Long, working: Boolean) {
        _active.update { current ->
            if (current?.token == token) current.copy(working = working) else current
        }
    }

    fun finish(token: Long) {
        _active.update { current ->
            if (current?.token == token) null else current
        }
    }
}
