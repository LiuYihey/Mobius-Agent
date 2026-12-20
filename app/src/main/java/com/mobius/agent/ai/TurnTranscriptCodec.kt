package com.mobius.agent.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一轮对话里「模型可见、UI 不可见」的隐藏 transcript 编解码
 *
 * 首轮 loop 里的 assistant tool_calls 与 tool 结果不会显示在聊天页，
 * 但下一轮必须原样回传给模型：
 * - 不回传工具链：模型忘了自己查过什么、刚做过什么，下一轮容易重复或答非所问；
 * - 不回传 reasoning_content：DeepSeek 带 tools 的请求直接 400，思维链也会断。
 *
 * 只序列化 assistant / tool 消息；带 base64 图片的额外消息不落库（体积大且只在当轮有效）。
 */
object TurnTranscriptCodec {

    fun encode(messages: List<LlmMessage>): String? {
        val array = JSONArray()
        messages.forEach { msg ->
            when (msg.role) {
                "assistant" -> {
                    val calls = msg.toolCalls
                    val hasContent = msg.content.isNotBlank()
                    val hasReasoning = !msg.reasoningContent.isNullOrBlank()
                    if (calls.isNullOrEmpty() && !hasContent && !hasReasoning) return@forEach
                    val obj = JSONObject()
                        .put("role", "assistant")
                        .put("content", msg.content)
                    if (!msg.reasoningContent.isNullOrBlank()) {
                        obj.put("reasoning_content", msg.reasoningContent)
                    }
                    if (!calls.isNullOrEmpty()) {
                        val callArray = JSONArray()
                        calls.forEach { call ->
                            callArray.put(
                                JSONObject()
                                    .put("id", call.id)
                                    .put("type", "function")
                                    .put(
                                        "function",
                                        JSONObject()
                                            .put("name", call.name)
                                            .put("arguments", call.arguments.toString())
                                    )
                            )
                        }
                        obj.put("tool_calls", callArray)
                    }
                    array.put(obj)
                }

                "tool" -> {
                    if (msg.content.isBlank() && msg.toolCallId.isNullOrBlank()) return@forEach
                    array.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", msg.toolCallId.orEmpty())
                            .put("content", msg.content)
                    )
                }
            }
        }
        return if (array.length() == 0) null else array.toString()
    }

    fun decode(json: String?): List<LlmMessage> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    when (obj.optString("role")) {
                        "assistant" -> {
                            val callsArray = obj.optJSONArray("tool_calls")
                            val calls = callsArray?.let { arr ->
                                buildList {
                                    for (j in 0 until arr.length()) {
                                        val item = arr.optJSONObject(j) ?: continue
                                        val fn = item.optJSONObject("function")
                                        val args = runCatching {
                                            JSONObject(fn?.optString("arguments").orEmpty().ifBlank { "{}" })
                                        }.getOrElse { JSONObject() }
                                        add(
                                            ToolCall(
                                                id = item.optString("id"),
                                                name = fn?.optString("name").orEmpty(),
                                                arguments = args
                                            )
                                        )
                                    }
                                }
                            }?.takeIf { it.isNotEmpty() }
                            add(
                                LlmMessage(
                                    role = "assistant",
                                    content = obj.optString("content"),
                                    toolCalls = calls,
                                    reasoningContent = obj.optString("reasoning_content")
                                        .takeIf { it.isNotEmpty() }
                                )
                            )
                        }

                        "tool" -> add(
                            LlmMessage(
                                role = "tool",
                                content = obj.optString("content"),
                                toolCallId = obj.optString("tool_call_id")
                            )
                        )
                    }
                }
            }
        }.getOrElse { emptyList() }
    }
}
