package com.mobius.agent.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedOutgoingParseTest {

    @Test
    fun `只解析属于当前会话的排队消息`() {
        val payload = """{"text":"在吗","conversationId":5}"""
        val parsed = parseQueuedOutgoing(id = 11L, payload = payload, currentConversationId = 5L)
        assertEquals(11L, parsed?.token)
        assertEquals("在吗", parsed?.text)
        assertFalse(parsed!!.hasImage)
        assertNull(parseQueuedOutgoing(id = 11L, payload = payload, currentConversationId = 6L))
        assertNull(parseQueuedOutgoing(id = 11L, payload = """{"text":"旧信"}""", currentConversationId = 5L))
    }

    @Test
    fun `带图的排队消息用 displayText 并标记 hasImage`() {
        val payload = """{"text":"看看这张图","imageBase64":"aGVsbG8=","displayText":"这是啥","conversationId":2}"""
        val parsed = parseQueuedOutgoing(id = 3L, payload = payload, currentConversationId = 2L)
        assertEquals("这是啥", parsed?.text)
        assertTrue(parsed!!.hasImage)
    }

    @Test
    fun `非法 payload 返回 null 不崩溃`() {
        assertNull(parseQueuedOutgoing(id = 1L, payload = "not json", currentConversationId = 1L))
    }
}
