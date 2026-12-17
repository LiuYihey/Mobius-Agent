package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 历史图片重传策略 + FISH 生图摘要格式的纯 JVM 单测。
 * 这两块是「省 token / 旧图不重传」和「历史检索能查到生图」的边界，不能靠装机肉眼回归。
 */
class HistoryImagePolicyTest {

    @Test
    fun `small window retransmits every image`() {
        // 窗口只有 3 条：全部落在最近 10 条内
        assertTrue(FishBrain.shouldRetransmitImage(0, 3))
        assertTrue(FishBrain.shouldRetransmitImage(2, 3))
    }

    @Test
    fun `only the tail ten messages are retransmitted in a full window`() {
        val count = 20
        // 下标 0..9 是更旧的消息（含第 10 条，距离尾部恰好 10 条之外）—— 不重传
        assertFalse(FishBrain.shouldRetransmitImage(0, count))
        assertFalse(FishBrain.shouldRetransmitImage(9, count))
        // 下标 10..19 是最近 10 条 —— 重传
        assertTrue(FishBrain.shouldRetransmitImage(10, count))
        assertTrue(FishBrain.shouldRetransmitImage(19, count))
    }

    @Test
    fun `window between ten and twenty keeps exactly the tail`() {
        val count = 14
        assertFalse(FishBrain.shouldRetransmitImage(3, count))
        assertTrue(FishBrain.shouldRetransmitImage(4, count))
        assertTrue(FishBrain.shouldRetransmitImage(13, count))
    }

    @Test
    fun `generated image note has stable prefix and closes the parenthesis`() {
        val note = FishBrain.generatedImageNote("  一只戴礼帽的猫  ")
        assertTrue(note.startsWith(FishBrain.GENERATED_IMAGE_NOTE_PREFIX))
        assertTrue(note.endsWith("）"))
        assertTrue(note.contains("一只戴礼帽的猫"))
        // 首尾空白必须被收掉，不能把空格存进摘要
        assertFalse(note.contains("  一只"))
    }

    @Test
    fun `generated image note truncates overly long prompts to 120 chars`() {
        val longPrompt = "猫".repeat(500)
        val note = FishBrain.generatedImageNote(longPrompt)
        // 长度 = 固定前缀 + 截断后的 120 字 + 收尾全角括号
        assertEquals(FishBrain.GENERATED_IMAGE_NOTE_PREFIX.length + 120 + 1, note.length)
    }
}
