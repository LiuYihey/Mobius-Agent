package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenPayloadTest {

    private fun h3Config() = ImageGenConfig(
        providerId = "minimax",
        baseUrl = "https://api.minimax.cn/v1",
        apiKey = "test-key",
        model = "MiniMax-H3-Image"
    )

    @Test
    fun `H3 text only posts to images generations with size instead of legacy fields`() {
        val config = h3Config()
        val endpoints = ImageGenPayload.textOnlyEndpoints(config)
        assertEquals(listOf("https://api.minimax.cn/v1/images/generations"), endpoints)

        val body = ImageGenPayload.textOnlyBody(config, "a red apple on the table", "3:4", "1K")
        assertEquals("MiniMax-H3-Image", body.getString("model"))
        assertEquals("a red apple on the table", body.getString("prompt"))
        assertEquals("880x1184", body.getString("size"))
        assertEquals("url", body.getString("response_format"))
        assertFalse(body.has("aspect_ratio"))
        assertFalse(body.has("area"))
    }

    @Test
    fun `H3 reference edit keeps images data uri and uses size`() {
        val body = ImageGenPayload.referenceJsonBody(
            config = h3Config(),
            prompt = "角色一定完全按照参考图，在海边挥手",
            referenceDataUri = "data:image/png;base64,AAAA",
            aspectRatio = "3:4",
            area = "1K"
        )
        assertEquals("880x1184", body.getString("size"))
        assertEquals("data:image/png;base64,AAAA", body.getJSONArray("images").getJSONObject(0).getString("image_url"))
        assertFalse(body.has("aspect_ratio"))
        assertFalse(body.has("area"))
    }

    @Test
    fun `legacy minimax keeps old image_generation protocol`() {
        val config = ImageGenConfig(
            providerId = "minimax",
            baseUrl = "https://api.minimax.cn/v1",
            apiKey = "k",
            model = "image-01"
        )
        assertEquals(
            listOf("https://api.minimax.cn/v1/image_generation"),
            ImageGenPayload.textOnlyEndpoints(config)
        )
        val body = ImageGenPayload.textOnlyBody(config, "a cat", "3:4", "1K")
        assertEquals("3:4", body.getString("aspect_ratio"))
        assertEquals("1K", body.getString("area"))
        assertFalse(body.has("size"))
    }

    @Test
    fun `openai style generations keeps generic endpoint and no minimax fields`() {
        val config = ImageGenConfig(
            baseUrl = "https://api.openai.com/v1",
            apiKey = "k",
            model = "gpt-image-1"
        )
        assertEquals(
            listOf(
                "https://api.openai.com/v1/images/generations",
                "https://api.openai.com/v1/images/edits"
            ),
            ImageGenPayload.textOnlyEndpoints(config)
        )
        val body = ImageGenPayload.textOnlyBody(config, "a cat", "3:4", "1K")
        assertEquals("a cat", body.getString("prompt"))
        assertFalse(body.has("size"))
        assertFalse(body.has("aspect_ratio"))
        assertTrue(body.has("n"))
    }
}
