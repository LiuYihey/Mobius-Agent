package com.mobius.agent.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningProfileTest {

    private fun config(
        baseUrl: String,
        model: String,
        providerId: String = AiProviders.CUSTOM_ID
    ) = AiConfig(baseUrl = baseUrl, apiKey = "test", model = model, providerId = providerId)

    @Test
    fun `deepseek is detected by base url or model name`() {
        assertEquals(
            ReasoningProfile.DEEPSEEK,
            LlmClient.reasoningProfile(config("https://api.deepseek.com", "deepseek-flash"))
        )
        // 中转地址：baseUrl 不含 deepseek，但模型名能认出来
        assertEquals(
            ReasoningProfile.DEEPSEEK,
            LlmClient.reasoningProfile(config("https://my-proxy.example.com/v1", "deepseek-flash"))
        )
    }

    @Test
    fun `minimax is detected by base url or model name`() {
        assertEquals(
            ReasoningProfile.MINIMAX,
            LlmClient.reasoningProfile(config("https://api.minimax.cn/v1", "MiniMax-M4"))
        )
        assertEquals(
            ReasoningProfile.MINIMAX,
            LlmClient.reasoningProfile(config("https://my-proxy.example.com/v1", "MiniMax-M4"))
        )
    }

    @Test
    fun `unknown custom endpoint gets no reasoning fields unless preset declares one`() {
        assertEquals(
            ReasoningProfile.NONE,
            LlmClient.reasoningProfile(config("https://api.openai.com/v1", "gpt-4o-mini"))
        )
        assertEquals(
            ReasoningProfile.DEEPSEEK,
            LlmClient.reasoningProfile(
                config("https://my-proxy.example.com/v1", "custom-model", AiProviders.DEEPSEEK.id)
            )
        )
    }

    @Test
    fun `reasoning_details text is flattened`() {
        val delta = JSONObject().put(
            "reasoning_details",
            JSONArray()
                .put(JSONObject().put("text", "先想"))
                .put(JSONObject().put("text", "一步"))
        )
        assertEquals("先想一步", LlmClient.reasoningDetailsText(delta))
        assertEquals("", LlmClient.reasoningDetailsText(null))
    }

    @Test
    fun `document tools are never truncated but data tools still are`() {
        val long = "规".repeat(7_000)
        // plugin.guide 实测 6907 字：文档类必须原样进上下文，模板才不会被砍掉一半
        assertEquals(long, clipToolResult(long, PluginAgentTools.TOOL_PLUGIN_GUIDE))
        assertEquals(long, clipToolResult(long, PluginAgentTools.TOOL_PLUGIN_SKILL))

        val clipped = clipToolResult(long, FishToolkit.TOOL_TODAY_FOCUS)
        assertTrue(clipped.length < long.length)
        assertTrue(clipped.contains("已截断"))
    }
}
