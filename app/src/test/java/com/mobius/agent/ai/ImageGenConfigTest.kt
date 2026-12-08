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
    fun `disabled image provider is not ready even with a stored key`() {
        val config = ImageGenConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "image-model",
            enabled = false
        )
        assertFalse(config.isValid && config.enabled)
    }

    @Test
    fun `complete enabled provider allows the optional paint step`() {
        val config = ImageGenConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "image-model"
        )
        assertTrue(config.isValid && config.enabled)
    }
}
