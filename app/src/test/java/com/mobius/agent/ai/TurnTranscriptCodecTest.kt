package com.mobius.agent.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTranscriptCodecTest {

    @Test
    fun `assistant tool call and tool result round trip with reasoning`() {
        val transcript = listOf(
            LlmMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(
                    ToolCall(
                        id = "call_1",
                        name = "todo.add",
                        arguments = JSONObject().put("content", "喝水")
                    )
                ),
                reasoningContent = "先帮他记个待办"
            ),
            LlmMessage(
                role = "tool",
                content = "已记录",
                toolCallId = "call_1"
            )
        )

        val encoded = TurnTranscriptCodec.encode(transcript)
        assertNotNull(encoded)
        val decoded = TurnTranscriptCodec.decode(encoded)

        assertEquals(2, decoded.size)
        val assistant = decoded[0]
        assertEquals("assistant", assistant.role)
        assertEquals("先帮他记个待办", assistant.reasoningContent)
        assertEquals(1, assistant.toolCalls?.size)
        assertEquals("call_1", assistant.toolCalls?.get(0)?.id)
        assertEquals("todo.add", assistant.toolCalls?.get(0)?.name)
        assertEquals("喝水", assistant.toolCalls?.get(0)?.arguments?.optString("content"))

        val tool = decoded[1]
        assertEquals("tool", tool.role)
        assertEquals("call_1", tool.toolCallId)
        assertEquals("已记录", tool.content)
    }

    @Test
    fun `empty transcript encodes to null and blanks decode to empty`() {
        assertNull(TurnTranscriptCodec.encode(emptyList()))
        assertTrue(TurnTranscriptCodec.decode(null).isEmpty())
        assertTrue(TurnTranscriptCodec.decode("").isEmpty())
        assertTrue(TurnTranscriptCodec.decode("not-json").isEmpty())
    }

    @Test
    fun `image mime follows file extension`() {
        assertEquals("image/png", FishBrain.imageMimeForPath("/cache/a.PNG"))
        assertEquals("image/webp", FishBrain.imageMimeForPath("/cache/a.webp"))
        assertEquals("image/gif", FishBrain.imageMimeForPath("/cache/a.gif"))
        assertEquals("image/jpeg", FishBrain.imageMimeForPath("/cache/a.jpg"))
        assertEquals("image/jpeg", FishBrain.imageMimeForPath(null))
    }
}
