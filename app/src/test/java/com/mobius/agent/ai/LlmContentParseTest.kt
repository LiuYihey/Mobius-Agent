package com.mobius.agent.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 回复正文解析
 *
 * DeepSeek 的流式在部分分片里发 `"content": null`，而 org.json 的 `optString`
 * 会把它转成**字符串 "null"** —— 之前的 bug 就是用户收到「null加上了，今天的待办…」。
 */
class LlmContentParseTest {

    @Test
    fun nullContentIsEmpty() {
        assertEquals("", LlmClient.contentOf(JSONObject().put("content", JSONObject.NULL)))
    }

    @Test
    fun missingContentIsEmpty() {
        assertEquals("", LlmClient.contentOf(JSONObject()))
        assertEquals("", LlmClient.contentOf(null))
    }

    @Test
    fun normalContentPassesThrough() {
        assertEquals("加上了，今天的待办：买牛奶", LlmClient.contentOf(JSONObject().put("content", "加上了，今天的待办：买牛奶")))
    }

    @Test
    fun emptyStringStaysEmpty() {
        assertEquals("", LlmClient.contentOf(JSONObject().put("content", "")))
    }
}
