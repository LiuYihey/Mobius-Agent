package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryFactNormalizerTest {

    @Test
    fun `identity example is normalized to third person`() {
        assertEquals("对方是博士研究生", MemoryFactNormalizer.normalizeNewFact("我是博士研究生了"))
        assertEquals("对方是博士研究生", MemoryFactNormalizer.normalizeNewFact("我是博士研究生了。"))
    }

    @Test
    fun `preference example is normalized to third person`() {
        assertEquals("对方喜欢熬夜", MemoryFactNormalizer.normalizeNewFact("我喜欢熬夜"))
    }

    @Test
    fun `ongoing study example is normalized to third person`() {
        assertEquals("对方在读研", MemoryFactNormalizer.normalizeNewFact("我在读研"))
    }

    @Test
    fun `stable facts preferences habits and arrangements are retained`() {
        val cases = mapOf(
            "我是一名老师" to "对方是一名老师",
            "我叫小林" to "对方叫小林",
            "我住在杭州" to "对方住在杭州",
            "我最喜欢猫" to "对方最喜欢猫",
            "我不吃香菜" to "对方不吃香菜",
            "我对猫毛过敏" to "对方对猫毛过敏",
            "我每天早起" to "对方每天早起",
            "我通常十二点睡" to "对方通常十二点睡",
            "我经常加班" to "对方经常加班",
            "我在准备考研" to "对方在准备考研",
            "我在找工作" to "对方在找工作",
            "我打算学日语" to "对方打算学日语",
            "我今年25岁" to "对方今年25岁",
            "我的生日是10月1日" to "对方的生日是10月1日",
            "我的专业是计算机" to "对方的专业是计算机"
        )

        cases.forEach { (input, expected) ->
            assertEquals(input, expected, MemoryFactNormalizer.normalizeNewFact(input))
        }
    }

    @Test
    fun `complex one time event is not saved as identity`() {
        val input = "我是给他发了我自认为很好的工作"
        assertNull(MemoryFactNormalizer.normalizeNewFact(input))
        assertNull(MemoryFactNormalizer.normalizeNewFact("我是给他发了我自认为很好的工作。"))
    }

    @Test
    fun `one time events immediate actions questions and malformed facts are rejected`() {
        listOf(
            "我给他发了文件",
            "我今天加班",
            "我昨天去了北京",
            "我刚吃完晚饭",
            "我正在吃饭",
            "我在写作业",
            "我是大肥鱼",
            "我是AI助手",
            "我是",
            "我喜欢",
            "我是一个不知道该怎么描述自己的人",
            "我喜欢熬夜吗",
            "我是不是博士研究生",
            "我是谁",
            "我喜欢什么",
            "我每天几点起床",
            "我是博士研究生了吗"
        ).forEach { input ->
            assertNull(input, MemoryFactNormalizer.normalizeNewFact(input))
        }
    }

    @Test
    fun `too short too long and multi clause content is rejected`() {
        assertNull(MemoryFactNormalizer.normalizeNewFact("我喜欢"))
        assertNull(MemoryFactNormalizer.normalizeNewFact("我喜欢吃苹果，也喜欢熬夜"))
        assertNull(MemoryFactNormalizer.normalizeNewFact("我喜欢" + "很长的故事".repeat(12)))
    }

    @Test
    fun `legacy reliable second person facts are converted`() {
        assertEquals("对方喜欢熬夜", MemoryFactNormalizer.normalizeForDisplay("你喜欢熬夜"))
        assertEquals("对方是老师", MemoryFactNormalizer.normalizeForDisplay("你是老师"))
        assertEquals("对方住在杭州", MemoryFactNormalizer.normalizeForDisplay("你住在杭州"))
        assertEquals("对方的名字是小林", MemoryFactNormalizer.normalizeForDisplay("你的名字是小林"))
        assertEquals("对方喜欢熬夜", MemoryFactNormalizer.normalizeNewFact("你喜欢熬夜"))
        assertEquals("你喜欢我", MemoryFactNormalizer.normalizeForDisplay("你喜欢我"))
    }

    @Test
    fun `unparseable legacy content is preserved verbatim`() {
        listOf(
            "我是给他发了我自认为很好的工作",
            "今天发生了一件很复杂的事",
            "记得帮我看一下那个东西",
            "",
            "   "
        ).forEach { raw ->
            assertEquals(raw, MemoryFactNormalizer.normalizeForDisplay(raw))
        }
    }

    @Test
    fun `third person output and duplicate keys are idempotent`() {
        val once = MemoryFactNormalizer.normalizeForDisplay("我喜欢熬夜")
        assertEquals("对方喜欢熬夜", once)
        assertEquals(once, MemoryFactNormalizer.normalizeForDisplay(once))
        assertEquals(
            MemoryFactNormalizer.duplicateKey("我喜欢熬夜"),
            MemoryFactNormalizer.duplicateKey("对方喜欢熬夜")
        )
        assertEquals(
            MemoryFactNormalizer.duplicateKey("你喜欢熬夜"),
            MemoryFactNormalizer.duplicateKey("对方喜欢熬夜")
        )
    }

    @Test
    fun `prompt rule explicitly assigns user and fish pronouns`() {
        assertTrue(MemoryFactNormalizer.PROMPT_PERSON_RULE.contains("对方=用户"))
        assertTrue(MemoryFactNormalizer.PROMPT_PERSON_RULE.contains("你=大肥鱼"))
        assertTrue(MemoryFactNormalizer.PROMPT_PERSON_RULE.contains("不要说成你自己"))
    }
}
