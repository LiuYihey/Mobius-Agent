package com.mobius.agent.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * agent 自造工具配方（Tool Recipe）的纯逻辑校验
 *
 * 锁住三件事：
 * - 只有宿主资源目录里的 op 能进配方（prefs / storage 不行）
 * - `$参数名` 只能引用 schema 里声明过的参数，调用时缺省字段会跳过
 * - 能力由 op 自动推导，只读配方能被识别（收敛检测用）
 */
class ToolRecipeTest {

    private val schema: String = JSONObject()
        .put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("id", JSONObject().put("type", "integer"))
                .put("title", JSONObject().put("type", "string"))
                .put("atMillis", JSONObject().put("type", "integer"))
                .put("note", JSONObject().put("type", "string"))
        )
        .put("required", JSONArray().put("id"))
        .toString()

    private fun recipeOf(vararg steps: Pair<String, JSONObject>): String {
        val array = JSONArray()
        steps.forEach { (op, args) ->
            array.put(JSONObject().put("op", op).put("args", args))
        }
        return JSONObject().put("steps", array).toString()
    }

    private val editRecipe: String = recipeOf(
        "events.update" to JSONObject()
            .put("id", "\$id")
            .put("title", "\$title")
            .put("atMillis", "\$atMillis")
            .put("note", "\$note")
    )

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            throw AssertionError("应该被拒绝")
        } catch (_: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun parsesValidRecipeAndDerivesCapability() {
        val parsed = ToolRecipeSpec.parse("reminder.edit", "改提醒", schema, editRecipe)
        assertEquals("reminder.edit", parsed.name)
        assertEquals(setOf("db:write:events"), parsed.capabilities)
        assertEquals(1, parsed.steps.size)
        assertEquals("events.update", parsed.steps[0].op)
        assertFalse(HostResourceCatalog.isReadOp(parsed.steps[0].op))
    }

    @Test
    fun resolveArgsSubstitutesAndSkipsMissingOptional() {
        val parsed = ToolRecipeSpec.parse("reminder.edit", "改提醒", schema, editRecipe)
        val full = ToolRecipeSpec.resolveArgs(
            parsed.steps[0],
            JSONObject().put("id", 7).put("title", "喝水").put("atMillis", 123456L)
        )
        assertEquals(7, full.getInt("id"))
        assertEquals("喝水", full.getString("title"))
        assertEquals(123456L, full.getLong("atMillis"))
        // 没传的可选参数直接跳过 —— 宿主接口按「只改传入字段」处理
        assertFalse(full.has("note"))

        val minimal = ToolRecipeSpec.resolveArgs(parsed.steps[0], JSONObject().put("id", 7))
        assertTrue(minimal.has("id"))
        assertFalse(minimal.has("title"))
    }

    @Test
    fun literalArgsPassThrough() {
        val recipe = recipeOf(
            "events.update" to JSONObject().put("id", "\$id").put("note", "字面量").put("notifyBeforeMin", 5)
        )
        val parsed = ToolRecipeSpec.parse("reminder.edit", "改提醒", schema, recipe)
        val args = ToolRecipeSpec.resolveArgs(parsed.steps[0], JSONObject().put("id", 3))
        assertEquals(3, args.getInt("id"))
        assertEquals("字面量", args.getString("note"))
        assertEquals(5, args.getInt("notifyBeforeMin"))
    }

    @Test
    fun rejectsBadNamesAndReservedPrefixes() {
        assertRejected { ToolRecipeSpec.parse("reminder", "改提醒", schema, editRecipe) }
        assertRejected { ToolRecipeSpec.parse("plugin.reminder", "改提醒", schema, editRecipe) }
        assertRejected { ToolRecipeSpec.parse("tool.x", "改提醒", schema, editRecipe) }
        assertRejected { ToolRecipeSpec.parse("host.x", "改提醒", schema, editRecipe) }
        assertRejected { ToolRecipeSpec.parse("Reminder.Edit", "改提醒", schema, editRecipe) }
    }

    @Test
    fun rejectsUnknownOrPrivateOps() {
        assertRejected {
            ToolRecipeSpec.parse(
                "thing.put", "插件私有存储", schema,
                recipeOf("storage.put" to JSONObject().put("collection", "x"))
            )
        }
        assertRejected {
            ToolRecipeSpec.parse("thing.get", "插件私有偏好", schema, recipeOf("prefs.get" to JSONObject()))
        }
        assertRejected {
            ToolRecipeSpec.parse("events.explode", "不存在的操作", schema, recipeOf("events.explode" to JSONObject()))
        }
    }

    @Test
    fun rejectsUndeclaredParamReference() {
        val bad = recipeOf("events.update" to JSONObject().put("id", "\$id").put("title", "\$missing"))
        assertRejected { ToolRecipeSpec.parse("reminder.edit", "改提醒", schema, bad) }
    }

    @Test
    fun rejectsEmptyStepsAndNonObjectSchema() {
        assertRejected { ToolRecipeSpec.parse("reminder.edit", "改提醒", schema, """{"steps":[]}""") }
        assertRejected {
            ToolRecipeSpec.parse("reminder.edit", "改提醒", """{"type":"array"}""", editRecipe)
        }
    }

    @Test
    fun readOnlyRecipeDetected() {
        val parsed = ToolRecipeSpec.parse(
            "reminder.scan", "看提醒",
            JSONObject().put("type", "object").put("properties", JSONObject()).toString(),
            recipeOf("events.list" to JSONObject())
        )
        assertTrue(parsed.steps.all { HostResourceCatalog.isReadOp(it.op) })
        assertEquals(setOf("db:read:events"), parsed.capabilities)
    }

    @Test
    fun multiStepRecipeUnionsCapabilities() {
        val parsed = ToolRecipeSpec.parse(
            "reminder.edit_and_scan", "改完再查",
            schema,
            recipeOf(
                "events.update" to JSONObject().put("id", "\$id").put("note", "x"),
                "events.list" to JSONObject()
            )
        )
        assertEquals(setOf("db:write:events", "db:read:events"), parsed.capabilities)
        assertEquals(2, parsed.steps.size)
        assertFalse(parsed.steps.all { HostResourceCatalog.isReadOp(it.op) })
    }

    @Test
    fun catalogCoversAllRecipeOpsAndBlocksPrivateStorage() {
        assertTrue(HostResourceCatalog.isAllowedOp("events.update"))
        assertTrue(HostResourceCatalog.isAllowedOp("events.remove"))
        assertTrue(HostResourceCatalog.isAllowedOp("todo.update"))
        assertTrue(HostResourceCatalog.isAllowedOp("ledger.update"))
        assertTrue(HostResourceCatalog.isAllowedOp("weight.update"))
        assertFalse(HostResourceCatalog.isAllowedOp("storage.put"))
        assertFalse(HostResourceCatalog.isAllowedOp("prefs.get"))
        val described = JSONObject(HostResourceCatalog.describe())
        assertTrue(described.has("usage"))
        assertTrue(described.getJSONArray("resources").length() >= 6)
    }
}
