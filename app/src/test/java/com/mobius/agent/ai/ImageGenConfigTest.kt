package com.mobius.agent.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenConfigTest {
    @Test
    fun `missing key disables image generation without affecting text diary`() {
        val config = ImageGenConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "",
            model = "image-model"
        )
        assertFalse(config.isValid)
    }

    @Test
    fun `complete provider allows the optional paint step`() {
        val config = ImageGenConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "image-model"
        )
        assertTrue(config.isValid)
    }

    @Test
    fun `blank model or address is not ready`() {
        assertFalse(ImageGenConfig(baseUrl = "", apiKey = "k", model = "m").isValid)
        assertFalse(ImageGenConfig(baseUrl = "https://example.invalid/v1", apiKey = "k", model = "").isValid)
    }
}
