package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTurnStateTest {

    @Test
    fun `流式片段只累加到所属会话的当前回合`() {
        val state = AgentTurnState()
        val token = state.startConversationTurn(
            conversationId = 7L,
            userText = "你好",
            hasImage = false
        )
        var active = state.active.value
        assertEquals(LiveTurnKind.CHAT, active?.kind)
        assertEquals(7L, active?.conversationId)
        assertFalse(active!!.userMessagePersisted)

        state.appendChunk(token, "大肥")
        state.appendChunk(token, "鱼来了")
        active = state.active.value
        assertEquals("大肥鱼来了", active?.streamingText)

        state.setWorking(token, true)
        assertTrue(state.active.value!!.working)

        state.resetStream(token)
        assertEquals("", state.active.value?.streamingText)

        state.markUserMessagePersisted(token)
        assertTrue(state.active.value!!.userMessagePersisted)

        state.finish(token)
        assertNull(state.active.value)
    }

    @Test
    fun `旧回合的迟到回调不会污染新回合`() {
        val state = AgentTurnState()
        val oldToken = state.startConversationTurn(1L, "旧消息", false)
        state.finish(oldToken)
        val newToken = state.startPluginBuild(2L, "习惯打卡")

        state.appendChunk(oldToken, "迟到的字")
        state.setWorking(oldToken, false)
        state.finish(oldToken)

        val active = state.active.value!!
        assertEquals(newToken, active.token)
        assertEquals(LiveTurnKind.PLUGIN_BUILD, active.kind)
        assertEquals("", active.streamingText)
        assertTrue(active.working)
        assertEquals("习惯打卡", active.title)
    }

    @Test
    fun `切到别的会话不影响活跃回合的会话归属`() {
        val state = AgentTurnState()
        val token = state.startConversationTurn(3L, "在A里说", false)
        state.appendChunk(token, "A 的回复")
        // 用户切到 B 只是界面选择，不会改动回合归属
        assertEquals(3L, state.active.value?.conversationId)
        assertEquals("A 的回复", state.active.value?.streamingText)
    }
}
