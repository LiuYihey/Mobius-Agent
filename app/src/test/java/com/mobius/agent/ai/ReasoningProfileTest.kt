package com.mobius.agent.ai

import com.mobius.agent.data.local.entity.AgentTimerEntity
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
    fun `deepseek history always carries reasoning_content on every assistant message`() {
        val body = LlmClient.buildRequestBody(
            config = config("https://api.deepseek.com/v1", "deepseek-flash"),
            messages = listOf(
                LlmMessage("user", "你好"),
                LlmMessage("assistant", "嗨"),
                LlmMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(
                        ToolCall("c1", "today.focus", JSONObject())
                    )
                ),
                LlmMessage("tool", "30 分钟", toolCallId = "c1"),
                LlmMessage("user", "我专注了多久")
            ),
            stream = true
        )
        val messages = JSONObject(body).getJSONArray("messages")
        val plainAssistant = messages.getJSONObject(1)
        assertTrue(plainAssistant.has("reasoning_content"))
        assertEquals("", plainAssistant.optString("reasoning_content"))
        val toolAssistant = messages.getJSONObject(2)
        assertTrue(toolAssistant.has("reasoning_content"))
        assertEquals("", toolAssistant.optString("reasoning_content"))
        // 用户消息不应该被塞 reasoning_content
        assertTrue(!messages.getJSONObject(0).has("reasoning_content"))
    }

    @Test
    fun `minimax only sends reasoning_content when it is non blank`() {
        val body = LlmClient.buildRequestBody(
            config = config("https://api.minimax.cn/v1", "MiniMax-M4"),
            messages = listOf(
                LlmMessage("assistant", "嗨"),
                LlmMessage("assistant", "在想", reasoningContent = "推理")
            ),
            stream = true
        )
        val messages = JSONObject(body).getJSONArray("messages")
        assertTrue(!messages.getJSONObject(0).has("reasoning_content"))
        assertEquals("推理", messages.getJSONObject(1).optString("reasoning_content"))
    }

    @Test
    fun `deepseek web search is only enabled for official api with deepseek flash`() {
        assertTrue(
            LlmClient.supportsDeepSeekWebSearch(config("https://api.deepseek.com", "deepseek-flash"))
        )
        assertTrue(
            LlmClient.supportsDeepSeekWebSearch(config("https://api.deepseek.com/v1", "deepseek-flash"))
        )
        // 其它模型、中转站、其它厂商都不加
        assertTrue(
            !LlmClient.supportsDeepSeekWebSearch(config("https://api.deepseek.com", "deepseek-chat"))
        )
        assertTrue(
            !LlmClient.supportsDeepSeekWebSearch(config("https://my-proxy.example.com/v1", "deepseek-flash"))
        )
        assertTrue(
            !LlmClient.supportsDeepSeekWebSearch(config("https://api.minimax.cn/v1", "MiniMax-M4"))
        )
    }

    @Test
    fun `web search server tool is appended only when supported and tools are present`() {
        val localTool = FishTool(
            name = FishToolkit.TOOL_TODAY_FOCUS,
            description = "today focus",
            parameters = JSONObject().put("type", "object").put("properties", JSONObject()),
            executor = { "ok" }
        )
        val supported = LlmClient.buildRequestBody(
            config = config("https://api.deepseek.com", "deepseek-flash"),
            messages = listOf(LlmMessage("user", "今天天气怎么样")),
            stream = true,
            tools = listOf(localTool)
        )
        val supportedTools = JSONObject(supported).getJSONArray("tools")
        assertEquals(2, supportedTools.length())
        assertEquals("deepseek_web_search", supportedTools.getJSONObject(1).optString("type"))
        assertTrue(!JSONObject(supported).has("tool_choice"))

        val unsupported = LlmClient.buildRequestBody(
            config = config("https://api.deepseek.com", "deepseek-chat"),
            messages = listOf(LlmMessage("user", "今天天气怎么样")),
            stream = true,
            tools = listOf(localTool)
        )
        val unsupportedTools = JSONObject(unsupported).getJSONArray("tools")
        assertEquals(1, unsupportedTools.length())
        assertEquals("auto", JSONObject(unsupported).optString("tool_choice"))
    }

    @Test
    fun `hourly timer repeat steps by fixed interval`() {
        assertEquals(3_600_000L, AgentTimerEntity.hourlyStepMillis("hourly"))
        assertEquals(7_200_000L, AgentTimerEntity.hourlyStepMillis("hourly:2"))
        assertEquals(0L, AgentTimerEntity.hourlyStepMillis("hourly:0"))
        assertEquals(0L, AgentTimerEntity.hourlyStepMillis("daily"))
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
