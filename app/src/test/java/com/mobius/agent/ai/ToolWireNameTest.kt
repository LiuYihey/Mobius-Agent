package com.mobius.agent.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 上线工具名
 *
 * 接口只认 `^[a-zA-Z0-9_-]+$`，带点号的插件工具名（todo.add）必须换成上线名再发，
 * 模型回传时再换回真实名 —— 否则整条请求会被 400 拒掉。
 */
class ToolWireNameTest {

    private fun tool(name: String) = FishTool(
        name = name,
        description = name,
        parameters = JSONObject(),
        executor = { "ok:$name" }
    )

    private val tools = listOf(
        tool("today_focus"),
        tool("todo.add"),
        tool("plugin.draft.open")
    )

    @Test
    fun wireNameKeepsOnlyAllowedChars() {
        assertEquals("today_focus", FishToolkit.wireToolName("today_focus"))
        assertEquals("todo_add", FishToolkit.wireToolName("todo.add"))
        assertEquals("plugin_draft_open", FishToolkit.wireToolName("plugin.draft.open"))
        assertEquals("a-b_1", FishToolkit.wireToolName("a-b.1"))
    }

    @Test
    fun schemaSendsWireNames() {
        val schema = FishToolkit.toJsonSchema(tools)
        val names = (0 until schema.length()).map {
            schema.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertEquals(listOf("today_focus", "todo_add", "plugin_draft_open"), names)
    }

    @Test
    fun returnedNameMapsBackToRealTool() {
        assertEquals("todo.add", FishToolkit.realToolName("todo_add", tools))
        assertEquals("todo.add", FishToolkit.realToolName("todo.add", tools))
        assertEquals("today_focus", FishToolkit.realToolName("today_focus", tools))
        assertEquals("unknown_tool", FishToolkit.realToolName("unknown_tool", tools))
    }
}
