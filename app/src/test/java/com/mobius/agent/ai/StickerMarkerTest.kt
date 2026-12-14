package com.mobius.agent.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 可见正文的标记清理
 *
 * 覆盖两类真实出现过的脏输出：
 * 1. 协议内的 `[表情:id]`（含流式打了一半）
 * 2. 模型自创的英文情绪标签，实测出现过 `...摆着～\n\n[startled]？`
 */
class StickerMarkerTest {

    private val emptyCatalog = emptyList<Sticker>()

    @Test
    fun `自创标签整行删除，不留孤立标点`() {
        val raw = "在的，老大\n\n本鲸就在这儿，尾鳍慢慢摆着～\n\n[startled]？"
        val parsed = StickerMarker.parse(raw, emptyCatalog)
        assertEquals("在的，老大\n\n本鲸就在这儿，尾鳍慢慢摆着～", parsed.text)
    }

    @Test
    fun `自创标签嵌在句中也删掉，不留双空格`() {
        val raw = "本鲸 [happy] 今天很开心"
        assertEquals("本鲸 今天很开心", StickerMarker.parse(raw, emptyCatalog).text)
    }

    @Test
    fun `正常方括号写法不能被误删`() {
        val cases = listOf(
            "看第 arr[i] 项",
            "[TODO] 明天再说",
            "见 [文档](https://example.com)",
            "[0] 号方案"
        )
        cases.forEach { raw ->
            assertEquals(raw, StickerMarker.parse(raw, emptyCatalog).text)
        }
    }

    @Test
    fun `流式打了一半的自创标签先憋住`() {
        assertEquals("尾巴摆着～", StickerMarker.stripMarkers("尾巴摆着～\n\n[startl"))
        assertEquals("尾巴摆着～", StickerMarker.stripMarkers("尾巴摆着～\n\n[startled]"))
    }

    @Test
    fun `协议内的表情标记照旧剥离`() {
        val raw = "今天好开心\n[表情:st_cheer_01]"
        val parsed = StickerMarker.parse(raw, emptyCatalog)
        assertEquals("今天好开心", parsed.text)
        assertNull(parsed.stickerId)
        assertEquals("今天好开心", StickerMarker.stripMarkers(raw))
    }
}
