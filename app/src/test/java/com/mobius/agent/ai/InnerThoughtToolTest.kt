package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自造工具提示词 + 内心 OS 工具（set_inner_thought）的纯逻辑校验
 */
class InnerThoughtToolTest {

    @Test
    fun innerThoughtInputIsTrimmedAndSingleLine() {
        assertNull(sanitizeInnerThoughtInput("   \n  "))
        assertEquals("它说有点想我，我记着呢", sanitizeInnerThoughtInput("  「它说有点想我，我记着呢」  "))
        assertEquals("被夸了，有点飘", sanitizeInnerThoughtInput("\"被夸了，\n有点飘\""))
    }

    @Test
    fun innerThoughtInputIsCappedToBubbleLength() {
        val long = "一".repeat(80)
        val cleaned = sanitizeInnerThoughtInput(long)
        assertEquals(FishBrain.MAX_INNER_THOUGHT_LENGTH, cleaned?.length)
    }

    @Test
    fun corePromptTellsAgentItCanCreateToolsAndWhen() {
        val prompt = FishAgent.CORE_FIRST_TURN_PROMPT
        assertTrue(prompt.contains("你能自己造工具"))
        assertTrue(prompt.contains("host.describe"))
        assertTrue(prompt.contains("tool.recipe.create"))
        assertTrue(prompt.contains("值得造的情况"))
        assertTrue(prompt.contains("多发挥组合想象力"))
        assertTrue(prompt.contains("不需要改 App"))
    }

    @Test
    fun corePromptTellsAgentAboutInnerOsTool() {
        val prompt = FishAgent.CORE_FIRST_TURN_PROMPT
        assertTrue(prompt.contains("内心 OS"))
        assertTrue(prompt.contains("set_inner_thought"))
        assertTrue(prompt.contains("不是每次聊天都要换"))
    }

    @Test
    fun wikiToolsTopicCoversCombinationAndWhenToCreate() {
        val tools = AgentContextWiki.read("tools")
        assertTrue(tools.contains("host.describe"))
        assertTrue(tools.contains("tool.recipe.create"))
        assertTrue(tools.contains("什么时候值得造"))
        assertTrue(tools.contains("多发挥组合想象力"))
        assertTrue(tools.contains("跨资源组合"))
    }

    @Test
    fun wikiInnerThoughtTopicCoversWhenAndStyle() {
        val os = AgentContextWiki.read("inner_thought")
        assertTrue(os.contains("set_inner_thought"))
        assertTrue(os.contains("不是每次聊天都要换"))
        assertTrue(os.contains("30 字以内"))
    }

    @Test
    fun innerThoughtToolNameIsReservedForRecipes() {
        assertTrue(FishToolkit.TOOL_SET_INNER_THOUGHT in FishToolkit.BUILTIN_TOOL_NAMES)
    }
}
