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
    fun `travel event prompt asks for a real culture detail`() {
        val prompt = TravelPrompts.event("扬州瘦西湖")
        assertTrue(prompt.contains("\"culture\""))
        assertTrue(prompt.contains("文化看点"))
        assertTrue(prompt.contains("来历"))
        assertTrue(prompt.contains("不要贪多"))
    }

    @Test
    fun `travel reaction prompt avoids repeating the same motif`() {
        val prompt = TravelPrompts.reaction("扬州瘦西湖", "看了五亭桥的桥洞", "五亭桥有十五个桥洞")
        assertTrue(prompt.contains("不要复述原句"))
        assertTrue(prompt.contains("同一个动作、数字或梗"))
        assertTrue(prompt.contains("五亭桥有十五个桥洞"))
    }

    @Test
    fun `travel diary prompt carries real trip context and drops persona voice`() {
        val prompt = TravelPrompts.diary(
            destination = "京都",
            event = "在清水寺的舞台上听人讲了一段木结构的历史。",
            culture = "清水寺的舞台不用一根钉子，靠榫卯咬合。",
            people = "老大和一位讲解员",
            reaction = "原来木头也能撑这么久。"
        )
        assertTrue(prompt.contains("大肥鱼") && prompt.contains("老大"))
        assertTrue(prompt.contains("清水寺"))
        assertTrue(prompt.contains("清水寺的舞台不用一根钉子"))
        assertTrue(prompt.contains("不要受任何聊天人设或人格卡影响"))
        assertTrue(prompt.contains("不需要刻意发生意外或反转"))
        assertFalse(prompt.contains("说话风格："))
    }

    @Test
    fun `travel diary prompt enforces paragraphs, culture and anti repetition`() {
        val prompt = TravelPrompts.diary(
            destination = "京都",
            event = "在清水寺的舞台上听人讲了一段木结构的历史。",
            culture = "清水寺的舞台不用一根钉子，靠榫卯咬合。",
            people = "老大和一位讲解员",
            reaction = "原来木头也能撑这么久。"
        )
        assertTrue(prompt.contains("3~4 段"))
        assertTrue(prompt.contains("空行分段"))
        assertTrue(prompt.contains("获得感"))
        assertTrue(prompt.contains("反重复"))
        assertTrue(prompt.contains("不要把前文写过的动作、数字、对话再重复一遍"))
        assertTrue(prompt.contains("不要照抄"))
        assertTrue(prompt.contains("标题"))
    }

    @Test
    fun `diary paragraphs are normalized to blank line separated blocks`() {
        val formatted = formatDiaryParagraphs("  第一段\n第二段\n\n\n第三段  \n")
        org.junit.Assert.assertEquals("第一段\n\n第二段\n\n第三段", formatted)
        org.junit.Assert.assertEquals("只有一段", formatDiaryParagraphs("只有一段"))
        org.junit.Assert.assertEquals("", formatDiaryParagraphs("  \n\n "))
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
