package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalMarkerTest {

    private fun marker(
        id: String = "com.mobius.fishtank",
        name: String = "鱼缸",
        status: String? = null
    ): String {
        val json = buildString {
            append("{\"id\":\"$id\",\"name\":\"$name\",\"reason\":\"页面组件有紊乱\"")
            if (status != null) append(",\"status\":\"$status\"")
            append("}")
        }
        return "⟦plugin-proposal:$json⟧"
    }

    @Test
    fun `plain text without a marker stays untouched`() {
        assertEquals("今天也在。", ProposalMarker.toPlainText("今天也在。"))
        assertEquals(false, ProposalMarker.contains("今天也在。"))
    }

    @Test
    fun `pending card keeps the plugin name and id`() {
        val text = ProposalMarker.toPlainText(marker())
        assertTrue(text.contains("鱼缸"))
        assertTrue(text.contains("com.mobius.fishtank"))
        assertTrue(text.contains("还在等对方点确认"))
        // 原始标记不该漏给模型
        assertTrue(!text.contains("⟦plugin-proposal:"))
    }

    @Test
    fun `accepted and dismissed cards carry their status`() {
        assertTrue(ProposalMarker.toPlainText(marker(status = "accepted")).contains("让它做"))
        assertTrue(ProposalMarker.toPlainText(marker(status = "dismissed")).contains("先不用"))
    }

    @Test
    fun `card mixed with a sentence keeps the sentence`() {
        val text = ProposalMarker.toPlainText("我给你提个想法～" + marker())
        assertTrue(text.startsWith("我给你提个想法～"))
        assertTrue(text.contains("鱼缸"))
    }

    @Test
    fun `broken json degrades to a plain note`() {
        val text = ProposalMarker.toPlainText("⟦plugin-proposal:{不是 json}⟧")
        assertTrue(text.contains("插件提案卡"))
        assertTrue(!text.contains("⟦plugin-proposal:"))
    }
}
