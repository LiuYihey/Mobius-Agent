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
        val executed = mutableListOf<String>()
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "你好")),
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, call -> executed += call.name; "ok" },
            onChunk = {}
        )
        assertEquals("今天也在。", outcome.visibleText)
        assertNull(outcome.error)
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
        assertEquals(2, model.calls)
    }

    @Test
    fun `mirror image is appended after the tool result for the next round`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call(FishToolkit.TOOL_LOOK_IN_MIRROR))),
                StreamTurn.Text("看到了，我穿着冬装。")
            )
        )
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "照照镜子")),
            tools = listOf(tool(FishToolkit.TOOL_LOOK_IN_MIRROR)),
            isReadOnly = { true },
            executeTool = { _, _ -> "你照了照镜子" },
            extraMessagesForCall = { toolCall, _ ->
                if (toolCall.name == FishToolkit.TOOL_LOOK_IN_MIRROR) {
                    listOf(LlmMessage("user", "镜子里的你", imageBase64 = "AAAA", imageMime = "image/png"))
                } else {
                    emptyList()
                }
            },
            onChunk = {}
        )
        assertEquals("看到了，我穿着冬装。", outcome.visibleText)
        val secondRound = model.requests[1]
        val toolIndex = secondRound.indexOfLast { it.role == "tool" }
        val mirrorIndex = secondRound.indexOfLast { it.imageBase64 == "AAAA" }
        assertTrue("参考图消息跟在工具结果后面", mirrorIndex > toolIndex && toolIndex >= 0)
    }

    @Test
    fun `tool round text is withdrawn and only the closing round is visible`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(call(FishToolkit.TOOL_TODAY_FOCUS)),
                    content = "我先查一下。"
                ),
                StreamTurn.Text("今天专注了 30 分钟。")
            )
        )
        var resets = 0
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "我专注多久")),
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, _ -> "30 分钟" },
            onChunk = {},
            onReset = { resets++ }
        )
        assertEquals("今天专注了 30 分钟。", outcome.visibleText)
        assertEquals(1, resets)
    }

    @Test
    fun `proposal is terminal and its result never reaches the model`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            PluginAgentTools.TOOL_PLUGIN_PROPOSE,
                            JSONObject()
                                .put("id", "com.mobius.sleep")
                                .put("name", "睡眠")
                                .put("reason", "你最近老熬夜")
                        )
                    ),
                    content = "老大，睡眠插件我给你造。"
                )
            )
        )
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "做个睡眠插件")),
            tools = listOf(tool(PluginAgentTools.TOOL_PLUGIN_PROPOSE)),
            isReadOnly = { false },
            executeTool = { _, _ -> "提案卡片已经摆到聊天里了" },
            onChunk = {}
        )
        assertEquals("老大，睡眠插件我给你造。", outcome.visibleText)
        assertEquals(1, model.calls)
        // 终止型工具的结果不回灌给模型：模型没有机会照着工具话术改写回复
        assertTrue(model.requests.last().none { it.role == "tool" })
        // 但落库的隐藏 transcript 必须补齐 assistant tool_calls 与配对的 tool 结果，
        // 否则下一轮回放历史时协议缺配对，接口会直接拒绝
        assertEquals(2, outcome.transcript.size)
        assertEquals("assistant", outcome.transcript[0].role)
        assertEquals("tool", outcome.transcript[1].role)
        assertEquals(
            PluginAgentTools.TOOL_PLUGIN_PROPOSE,
            outcome.transcript[0].toolCalls?.firstOrNull()?.name
        )
        assertEquals("提案卡片已经摆到聊天里了", outcome.transcript[1].content)
    }

    @Test
    fun `autonomous wake never offers a silent exit`() {
        val prompts = listOf(
            AutonomousPrompt.situation(AgentWake.Idle("morning")),
            AutonomousPrompt.situation(AgentWake.Timer("看看情况", "到点看看")),
            AutonomousPrompt.situation(AgentWake.EventReminder("提醒", "到点了"))
        )
        prompts.forEach { prompt ->
            assertTrue(prompt.contains("先自己想一想"))
            assertTrue(!prompt.contains("stay_silent"))
            assertTrue(prompt.contains("不要沉默"))
            // 不再写死早上问候 / 中午晚上问吃了没
            assertTrue(!prompt.contains("早上好"))
            assertTrue(!prompt.contains("吃了没"))
        }
    }

    @Test
    fun `morning wake guides proactive weather forecast only when web search is available`() {
        val withSearch = AutonomousPrompt.situation(
            AgentWake.Idle("morning"),
            webSearchEnabled = true
        )
        assertTrue(withSearch.contains("天气"))
        assertTrue(withSearch.contains("带伞"))
        assertTrue(
            AutonomousPrompt.situation(
                AgentWake.Timer("早安", "叫他起床"),
                webSearchEnabled = true
            ).contains("天气")
        )
        val withoutSearch = AutonomousPrompt.situation(
            AgentWake.Idle("morning"),
            webSearchEnabled = false
        )
        assertTrue(!withoutSearch.contains("天气"))
    }

    @Test
    fun `tool list no longer exposes stay_silent`() {
        assertTrue("stay_silent" !in FishToolkit.BUILTIN_TOOL_NAMES)
        assertTrue(!FirstTurnPlanner.isTerminal(call("stay_silent")))
    }

    @Test
    fun `final reasoning and hidden transcript survive the turn`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(call(FishToolkit.TOOL_TODAY_FOCUS)),
                    reasoningContent = "先查今天专注"
                ),
                StreamTurn.Text("今天专注了 30 分钟。", reasoningContent = "查到了，直接告诉他")
            )
        )
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "我专注多久")),
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, _ -> "30 分钟" },
            onChunk = {}
        )
        assertEquals("查到了，直接告诉他", outcome.reasoningContent)
        assertEquals(2, outcome.transcript.size)
        assertEquals("先查今天专注", outcome.transcript[0].reasoningContent)
        assertEquals("30 分钟", outcome.transcript[1].content)
    }

    @Test
    fun `the same call is executed only once`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call(FishToolkit.TOOL_TODAY_FOCUS))),
                StreamTurn.ToolCalls(listOf(call(FishToolkit.TOOL_TODAY_FOCUS))),
                StreamTurn.Text("查完了。")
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
        assertEquals("查完了。", outcome.visibleText)
    }

    @Test
    fun `silent tool round falls back to a closing turn without tools`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(listOf(call(FishToolkit.TOOL_TODAY_FOCUS))),
                StreamTurn.Text(""),
                StreamTurn.Text("今天专注了 30 分钟。")
            )
        )
        val outcome = FirstTurnLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "我专注多久")),
            tools = listOf(tool(FishToolkit.TOOL_TODAY_FOCUS)),
            isReadOnly = { true },
            executeTool = { _, _ -> "30 分钟" },
            onChunk = {}
        )
        // 收尾那一轮不给工具，模型只能说话
        assertEquals("今天专注了 30 分钟。", outcome.visibleText)
        assertNull(outcome.error)
        assertEquals(3, model.calls)
    }

    @Test
    fun `background ordinary text produces no report`() = runBlocking {
        // 模型一直只说话、不汇报：循环不能因为「它开口了」就收工，
        // 那样调用方只会看到「没做成」，任务等于压根没开始 —— 会被一直催到上限。
        val turns = mutableListOf<StreamTurn>()
        repeat(8) { turns += StreamTurn.Text("内部执行结论，不可见") }
        val model = ScriptedModel(turns)
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            isReadOnly = { false },
            executeTool = { _, call -> error("不应执行 ${call.name}") }
        )
        assertTrue(outcome.reports.isEmpty())
        // 没汇报就必须带出原因，不能静默失败
        assertTrue(!outcome.error.isNullOrBlank())
        assertEquals(8, model.calls)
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
            isReadOnly = { false },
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
            isReadOnly = { false },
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
    fun `background loop keeps going until the model reports`() = runBlocking {
        val turns = mutableListOf<StreamTurn>()
        repeat(8) { turns += StreamTurn.ToolCalls(listOf(call("draft.write", JSONObject().put("n", it), id = "call-$it"))) }
        turns += StreamTurn.ToolCalls(
            listOf(
                call(
                    FishToolkit.TOOL_REPORT_TO_USER,
                    JSONObject().put("content", "做完了。")
                )
            )
        )
        val model = ScriptedModel(turns)
        val executed = mutableListOf<String>()
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool("draft.write"), tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            isReadOnly = { false },
            executeTool = { _, call ->
                if (call.name == FishToolkit.TOOL_REPORT_TO_USER) error("report 由循环拦截")
                executed += call.name
                "ok"
            }
        )
        // 没有轮数上限：模型干几轮就干几轮，直到它自己汇报
        assertEquals(8, executed.size)
        assertEquals(listOf("做完了。"), outcome.reports)
        assertEquals(9, model.calls)
    }

    @Test
    fun `background loop retries transient model failure without losing progress`() = runBlocking {
        var calls = 0
        val model = object : AgentTurnModel {
            override suspend fun stream(
                config: AiConfig,
                messages: List<LlmMessage>,
                tools: List<FishTool>,
                onChunk: (String) -> Unit
            ): StreamTurn {
                calls++
                // 第一次：正常执行一步写入；第二次：连接失败；第三次：模型看到失败说明后继续汇报
                if (calls == 2) error("connection reset")
                if (calls == 3) {
                    assertTrue(messages.any { it.role == "user" && it.content.contains("连接问题") })
                    return StreamTurn.ToolCalls(
                        listOf(
                            call(
                                FishToolkit.TOOL_REPORT_TO_USER,
                                JSONObject().put("content", "做完了。")
                            )
                        )
                    )
                }
                return StreamTurn.ToolCalls(listOf(call("draft.write", JSONObject().put("n", 1))))
            }
        }
        val executed = mutableListOf<String>()
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool("draft.write"), tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            isReadOnly = { false },
            executeTool = { _, call ->
                executed += call.name
                "ok"
            }
        )
        assertEquals(3, calls)
        assertEquals(listOf("draft.write"), executed)
        assertEquals(listOf("做完了。"), outcome.reports)
    }

    @Test
    fun `report is refused while the gate is closed`() = runBlocking {
        val model = ScriptedModel(
            mutableListOf(
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_REPORT_TO_USER,
                            JSONObject().put("content", "还没测过就说完了")
                        )
                    )
                ),
                StreamTurn.ToolCalls(
                    listOf(
                        call(
                            FishToolkit.TOOL_REPORT_TO_USER,
                            JSONObject().put("content", "测过也推过了")
                        )
                    )
                )
            )
        )
        var attempts = 0
        val outcome = BackgroundWorkLoop.run(
            model = model,
            config = config,
            messages = mutableListOf(LlmMessage("user", "task")),
            toolsForRound = { listOf(tool(FishToolkit.TOOL_REPORT_TO_USER)) },
            isReadOnly = { false },
            executeTool = { _, call -> error("report 由循环拦截") },
            reportGate = {
                attempts++
                if (attempts == 1) "草稿还没测过，先 plugin.draft.test。" else null
            }
        )
        // 闸门关着时汇报被拒绝、原因回灌，循环继续；闸门开了才收下
        assertEquals(2, attempts)
        assertEquals(listOf("测过也推过了"), outcome.reports)
        assertEquals(2, model.calls)
    }
}
