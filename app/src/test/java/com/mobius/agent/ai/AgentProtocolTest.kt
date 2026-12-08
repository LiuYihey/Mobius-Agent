package com.mobius.agent.ai

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProtocolTest {
    private val config = AiConfig(
        baseUrl = "https://example.invalid",
        apiKey = "test",
        model = "test-model"
    )

    private fun tool(name: String) = FishTool(
        name = name,
        description = name,
        parameters = JSONObject(),
        executor = { "ok:$name" }
    )

    private fun call(name: String, args: JSONObject = JSONObject(), id: String = name) =
        ToolCall(id, name, args)

    private class ScriptedModel(
        private val turns: MutableList<StreamTurn>
    ) : AgentTurnModel {
        val requests = mutableListOf<List<LlmMessage>>()
        var calls = 0
            private set

        override suspend fun stream(
            config: AiConfig,
            messages: List<LlmMessage>,
            tools: List<FishTool>,
            onChunk: (String) -> Unit
        ): StreamTurn {
            requests += messages.map { it.copy() }
            calls++
            val turn = turns.removeAt(0)
            if (turn is StreamTurn.Text) onChunk(turn.content)
            if (turn is StreamTurn.ToolCalls && turn.content.isNotBlank()) onChunk(turn.content)
            return turn
        }
    }

    @Test
    fun `ordinary chat ends after one text turn without tools`() = runBlocking {
        val model = ScriptedModel(mutableListOf(StreamTurn.Text("今天也在。")))
        val messages = mutableListOf(LlmMessage("user", "你好"))
        val executed = mutableListOf<String>()
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = messages,
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, call -> executed += call.name; "ok" },
            onChunk = {}
        )
        assertEquals("今天也在。", outcome.visibleText)
        assertNull(outcome.backgroundTask)
        assertEquals(1, model.calls)
        assertTrue(executed.isEmpty())
    }

    @Test
    fun `read only query is executed before direct answer`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call(FishToolkit.TOOL_TODAY_FOCUS))),
                StreamTurn.Text("今天专注了 30 分钟。")
            )
        )
        val executed = mutableListOf<String>()
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "我专注多久")),
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, call -> executed += call.name; "30 分钟" },
            onChunk = {}
        )
        assertEquals(listOf(FishToolkit.TOOL_TODAY_FOCUS), executed)
        assertEquals("今天专注了 30 分钟。", outcome.visibleText)
        assertNull(outcome.backgroundTask)
        assertEquals(2, model.calls)
    }

    @Test
    fun `write call is denied and handoff ack ends first turn before write`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call("todo.add"))),
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_BEGIN_BACKGROUND_WORK,
                            JSONObject()
                                .put("ack", "我帮你记下来。")
                                .put("task", "新增待办：买牛奶")
                        )
                    )
                )
            )
        )
        val executed = mutableListOf<String>()
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "帮我记买牛奶")),
            tools = listOf(tool("todo.add"), tool(FishToolkit.TOOL_BEGIN_BACKGROUND_WORK)),
            isReadOnly = { false },
            executeTool = { _, call -> executed += call.name; "should-not-run" },
            onChunk = {}
        )
        assertTrue("写操作不应在首轮执行：$executed", executed.isEmpty())
        assertEquals("我帮你记下来。", outcome.visibleText)
        assertTrue(outcome.backgroundTask.orEmpty().contains("买牛奶"))
        assertEquals(2, model.calls)
    }

    @Test
    fun `background ordinary text produces no report`() = runBlocking {
        val model = ScriptedModel(mutableListOf(StreamTurn.Text("内部执行结论，不可见")))
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            executeTool = { _, call -> error("不应执行 ${call.name}") }
        )
        assertTrue(outcome.reports.isEmpty())
    }

    @Test
    fun `background report is the only visible output`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call("todo.add"))),
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_REPORT_TO_USER,
                            JSONObject().put("content", "记好了，明天提醒你。")
                        )
                    )
                )
            )
        )
        val executed = mutableListOf<String>()
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool("todo.add"), tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            executeTool = { _, call ->
                if (call.name == FishToolkit.TOOL_REPORT_TO_USER) error("report 由循环拦截")
                executed += call.name
                "ok"
            }
        )
        assertEquals(listOf("todo.add"), executed)
        assertEquals(listOf("记好了，明天提醒你。"), outcome.reports)
    }

    @Test
    fun `report bundled with work is deferred until next turn`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(
                        call("todo.add"),
                        call(
                            FishToolkit.TOOL_REPORT_TO_USER,
                            JSONObject().put("content", "应该稍后再说")
                        )
                    )
                ),
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_REPORT_TO_USER,
                            JSONObject().put("content", "现在记好了")
                        )
                    )
                )
            )
        )
        val executed = mutableListOf<String>()
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool("todo.add"), tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            executeTool = { _, call ->
                if (call.name == FishToolkit.TOOL_REPORT_TO_USER) error("report 由循环拦截")
                executed += call.name
                "ok"
            }
        )
        assertEquals(listOf("todo.add"), executed)
        assertEquals(listOf("现在记好了"), outcome.reports)
        assertEquals(2, model.calls)
    }

    @Test
    fun `empty handoff ack is rejected without starting background`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_BEGIN_BACKGROUND_WORK,
                            JSONObject().put("ack", " ").put("task", "do work")
                        )
                    )
                ),
                StreamTurn.Text("我来处理。")
            )
        )
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "do it")),
            tools = listOf(tool(FishToolkit.TOOL_BEGIN_BACKGROUND_WORK)),
            isReadOnly = { false },
            executeTool = { _, _ -> "ok" },
            onChunk = {}
        )
        assertNull(outcome.backgroundTask)
        assertEquals("我来处理。", outcome.visibleText)
        assertEquals(2, model.calls)
    }

    @Test
    fun `work state finishes independently of page subscription`() {
        val id = 42L
        AgentWorkState.start(id)
        assertTrue(AgentWorkState.isWorking(id))
        AgentWorkState.finish(id)
        assertEquals(false, AgentWorkState.isWorking(id))
    }
}
