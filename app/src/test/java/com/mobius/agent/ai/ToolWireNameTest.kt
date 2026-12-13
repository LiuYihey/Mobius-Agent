package com.mobius.agent.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上线前的工具清单
 *
 * 接口只认 `^[a-zA-Z0-9_-]+$` 的工具名、只认 `required` 是字符串数组的 schema ——
 * 两条都踩过（用户真机两次 400）。这里守住出口：名字上线、schema 规范化。
 */
class ToolWireNameTest {

    private fun tool(name: String, parameters: JSONObject = JSONObject()) = FishTool(
        name = name,
        description = name,
        parameters = parameters,
        executor = { "ok:$name" }
    )

    private val tools = listOf(
        tool("today_focus"),
        tool("todo.add"),
        tool("plugin.draft.open")
    )

    private fun sentParameters(schema: JSONArray, index: Int): JSONObject =
        schema.getJSONObject(index).getJSONObject("function").getJSONObject("parameters")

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

    @Test
    fun wireNamesDedupe() {
        val clashing = listOf(tool("todo.add"), tool("todo_add"))
        val names = FishToolkit.wireNames(clashing)
        assertEquals("todo_add", names["todo.add"])
        assertEquals("todo_add_2", names["todo_add"])
        // 上线名 todo_add 归第一个工具（todo.add）；第二个被挤到 todo_add_2
        assertEquals("todo.add", FishToolkit.realToolName("todo_add", clashing))
        assertEquals("todo_add", FishToolkit.realToolName("todo_add_2", clashing))
    }

    @Test
    fun requiredMustBeArrayOrAbsent() {
        val bad = tool(
            "today_focus",
            JSONObject()
                .put("type", "object")
                .put("properties", JSONObject())
                .put("required", JSONObject())   // ← 修复前 emptySchema() 的写法
        )
        val empty = tool(
            "app_usage",
            JSONObject().put("type", "object").put("properties", JSONObject())
                .put("required", JSONArray())
        )
        val good = tool(
            "todo.add",
            JSONObject()
                .put("type", "object")
                .put("properties", JSONObject().put("content", JSONObject().put("type", "string")))
                .put("required", JSONArray().put("content"))
        )
        val schema = FishToolkit.toJsonSchema(listOf(bad, empty, good))
        assertFalse(sentParameters(schema, 0).has("required"))
        assertFalse(sentParameters(schema, 1).has("required"))
        assertEquals("content", sentParameters(schema, 2).getJSONArray("required").getString(0))
    }

    @Test
    fun nestedRequiredIsFixedToo() {
        val tool = tool(
            "plugin.draft.write",
            JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "parts",
                        JSONObject()
                            .put("type", "array")
                            .put(
                                "items",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject())
                                    .put("required", JSONObject())
                            )
                    )
                )
        )
        val params = sentParameters(FishToolkit.toJsonSchema(listOf(tool)), 0)
        val items = params.getJSONObject("properties").getJSONObject("parts").getJSONObject("items")
        assertFalse(items.has("required"))
    }

    @Test
    fun topLevelIsAlwaysObjectWithProperties() {
        val bare = tool("meal_status")   // parameters 完全没写
        val params = sentParameters(FishToolkit.toJsonSchema(listOf(bare)), 0)
        assertEquals("object", params.getString("type"))
        assertTrue(params.get("properties") is JSONObject)
    }
}
