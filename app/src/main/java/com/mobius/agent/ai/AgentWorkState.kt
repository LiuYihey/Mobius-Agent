package com.mobius.agent.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 后台 agent loop 的进程级状态。
 *
 * 聊天页可能切 Tab 或重建 ViewModel，因此不能只把“工作版”放在页面 remember 里。
 * 同一会话理论上由 MailboxRunner 串行处理，计数仍可覆盖多个后台来源。
 */
object AgentWorkState {
    private val activeConversations = MutableStateFlow<Set<Long>>(emptySet())
    val workingConversationIds: StateFlow<Set<Long>> = activeConversations.asStateFlow()

    fun start(conversationId: Long) {
        activeConversations.value = activeConversations.value + conversationId
    }

    fun finish(conversationId: Long) {
        activeConversations.value = activeConversations.value - conversationId
    }

    fun isWorking(conversationId: Long?): Boolean =
        conversationId != null && conversationId in activeConversations.value
}
