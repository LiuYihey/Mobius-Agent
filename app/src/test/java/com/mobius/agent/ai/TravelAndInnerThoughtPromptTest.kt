package com.mobius.agent.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TravelAndInnerThoughtPromptTest {

    @Test
    fun `travel event prompt is a real experience designer without persona or forced accidents`() {
        val prompt = TravelPrompts.event("京都（想去看看古寺）")
        assertTrue(prompt.contains("真实旅行体验设计师"))
        assertTrue(prompt.contains("大肥鱼") && prompt.contains("老大"))
        assertTrue(prompt.contains("文化 / 历史 / 人文 / 风景"))
        assertTrue(prompt.contains("不要为了戏剧性硬编意外"))
        assertTrue(prompt.contains("真实感优先"))
        assertFalse(prompt.contains("性格："))
        assertFalse(prompt.contains("说话风格："))
        assertFalse(prompt.contains("它称呼"))
    }

    @Test
    fun `travel diary prompt carries real trip context and drops persona voice`() {
        val prompt = TravelPrompts.diary(
            destination = "京都",
            event = "在清水寺的舞台上听人讲了一段木结构的历史。",
            people = "老大和一位讲解员",
            reaction = "原来木头也能撑这么久。"
        )
        assertTrue(prompt.contains("大肥鱼") && prompt.contains("老大"))
        assertTrue(prompt.contains("清水寺"))
        assertTrue(prompt.contains("不要受任何聊天人设或人格卡影响"))
        assertTrue(prompt.contains("不需要刻意发生意外或反转"))
        assertFalse(prompt.contains("说话风格："))
    }

    @Test
    fun `inner thought context includes recent chat and summaries`() {
        val block = buildInnerThoughtContextBlock(
            recent = listOf(
                LlmMessage("user", "今天面试好紧张"),
                LlmMessage("assistant", "先深呼吸，你准备得很充分了")
            ),
            ownSummary = "刚才在聊明天的面试准备",
            handoff = "上一段聊了毕业论文"
        )
        assertTrue(block.contains("【最近和对方的聊天】"))
        assertTrue(block.contains("对方：今天面试好紧张"))
        assertTrue(block.contains("你之前说：先深呼吸，你准备得很充分了"))
        assertTrue(block.contains("刚才在聊明天的面试准备"))
        assertTrue(block.contains("上一段聊了毕业论文"))
        assertTrue(block.contains("心里话要和你最近聊的内容"))
    }
}
