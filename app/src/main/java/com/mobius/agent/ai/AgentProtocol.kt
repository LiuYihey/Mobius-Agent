package com.mobius.agent.ai

/** 可替换的模型网关；生产实现走 LlmClient，测试使用脚本化响应。 */
interface AgentTurnModel {
    suspend fun stream(
        config: AiConfig,
        messages: List<LlmMessage>,
        tools: List<FishTool>,
        onChunk: (String) -> Unit
    ): StreamTurn
}

object LlmAgentTurnModel : AgentTurnModel {
    override suspend fun stream(
        config: AiConfig,
        messages: List<LlmMessage>,
        tools: List<FishTool>,
        onChunk: (String) -> Unit
    ): StreamTurn = LlmClient.chatStreamWithTools(config, messages, tools, onChunk)
}

data class FirstTurnOutcome(
    val visibleText: String,
    val backgroundTask: String? = null,
    val steps: List<WorkStep> = emptyList(),
    val error: String? = null
)

data class BackgroundOutcome(
    val reports: List<String> = emptyList(),
    val steps: List<WorkStep> = emptyList(),
    val error: String? = null
)

/**
 * 首轮协议：
 * - 普通文本直接结束；
 * - 只读/提案调用后继续生成最终答复；
 * - begin_background_work 立即结束首轮，把 task 交给后台；
 * - 未授权的写调用绝不执行，只回一条协议错误让模型改用交接工具。
 */
object FirstTurnLoop {
    const val MAX_READ_ROUNDS = 5

    suspend fun run(
        model: AgentTurnModel,
        config: AiConfig,
        messages: MutableList<LlmMessage>,
        tools: List<FishTool>,
        isReadOnly: (ToolCall) -> Boolean,
        executeTool: suspend (FishTool?, ToolCall) -> String,
        onChunk: (String) -> Unit,
        onStage: (AgentStage) -> Unit = {}
    ): FirstTurnOutcome {
        val steps = mutableListOf<WorkStep>()
        val visible = StringBuilder()
        var lastText = ""
        var rounds = 0

        while (rounds < MAX_READ_ROUNDS) {
            rounds++
            onStage(AgentStage.THINKING)
            val turn = model.stream(config, messages, tools) { delta ->
                visible.append(delta)
                onChunk(delta)
            }
            when (turn) {
                is StreamTurn.Text -> {
                    lastText = turn.content
                    return FirstTurnOutcome(
                        visibleText = visible.toString().ifBlank { turn.content },
                        steps = steps.toList()
                    )
                }

                is StreamTurn.ToolCalls -> {
                    if (turn.content.isNotBlank() && visible.isEmpty()) {
                        visible.append(turn.content)
                        onChunk(turn.content)
                    }
                    messages += LlmMessage("assistant", turn.content, toolCalls = turn.calls)
                    var handoffTask: String? = null
                    var handoffAck: String? = null
                    val handoffCalls = turn.calls.count { FirstTurnPlanner.isHandoff(it) }

                    for (call in turn.calls) {
                        if (FirstTurnPlanner.isHandoff(call)) {
                            if (handoffCalls > 1) {
                                messages += LlmMessage(
                                    role = "tool",
                                    content = "一轮只能交接一个后台任务。请把多个目标合并成一个 task 后重新调用。",
                                    toolCallId = call.id
                                )
                                continue
                            }
                            val ack = FirstTurnPlanner.ack(call)
                            val hasVisibleWords = visible.toString()
                                .replace(Regex("\\[表情:[^\\]]+\\]"), "")
                                .isNotBlank()
                            if (!hasVisibleWords && ack.isBlank()) {
                                messages += LlmMessage(
                                    role = "tool",
                                    content = "ack 不能为空。先用一到两句自然中文回应对方，" +
                                        "把这句话放入 ack，然后再次调用交接工具。",
                                    toolCallId = call.id
                                )
                                continue
                            }
                            handoffTask = FirstTurnPlanner.backgroundTask(call)
                            handoffAck = ack
                            messages += LlmMessage(
                                role = "tool",
                                content = "好的，先回应对方，然后开始后台任务。",
                                toolCallId = call.id
                            )
                            continue
                        }

                        val readOnly = isReadOnly(call)
                        if (FirstTurnPlanner.isWriteDenied(call, readOnly)) {
                            messages += LlmMessage(
                                role = "tool",
                                content = "首轮不能执行写操作。请调用 begin_background_work，" +
                                    "把自然回应放入 ack、任务目标放入 task；不要再次直接调用这个写工具。",
                                toolCallId = call.id
                            )
                            continue
                        }

                        val tool = tools.firstOrNull { it.name == call.name }
                        val result = executeTool(tool, call)
                        steps += WorkStep(call.name, call.arguments.toString(), result)
                        messages += LlmMessage(role = "tool", content = result, toolCallId = call.id)
                    }

                    if (handoffTask != null) {
                        val ack = handoffAck.orEmpty()
                        if (visible.isBlank() && ack.isNotBlank()) {
                            visible.append(ack)
                            onChunk(ack)
                        }
                        return FirstTurnOutcome(
                            visibleText = visible.toString(),
                            backgroundTask = handoffTask,
                            steps = steps.toList()
                        )
                    }
                    lastText = turn.content
                }
            }
        }

        return FirstTurnOutcome(
            visibleText = visible.toString().ifBlank { lastText },
            steps = steps.toList(),
            error = if (visible.isBlank()) "首轮查询未能完成" else null
        )
    }
}

/** 后台 loop：内部文本不返回给聊天层，只收集 report_to_user。 */
object BackgroundWorkLoop {
    const val MAX_ROUNDS = 12

    suspend fun run(
        model: AgentTurnModel,
        config: AiConfig,
        messages: MutableList<LlmMessage>,
        toolsForRound: suspend () -> List<FishTool>,
        executeTool: suspend (List<FishTool>, ToolCall) -> String,
        onStage: (AgentStage) -> Unit = {}
    ): BackgroundOutcome {
        val steps = mutableListOf<WorkStep>()
        val reports = mutableListOf<String>()
        var rounds = 0

        while (rounds < MAX_ROUNDS) {
            rounds++
            onStage(AgentStage.WORKING)
            val tools = toolsForRound()
            val turn = model.stream(config, messages, tools) { /* 内部文本不可见 */ }
            when (turn) {
                is StreamTurn.Text -> {
                    // 后台普通文本只是内部执行结论，不进入聊天。
                    return BackgroundOutcome(reports, steps)
                }

                is StreamTurn.ToolCalls -> {
                    messages += LlmMessage("assistant", turn.content, toolCalls = turn.calls)
                    val reportCalls = turn.calls.filter { FirstTurnPlanner.isReport(it) }
                    val workCalls = turn.calls.filterNot { FirstTurnPlanner.isReport(it) }
                    // 同一轮还有写工具时，先执行工作并回传结果；不得在结果产生前结束。
                    if (workCalls.isNotEmpty()) {
                        for (call in workCalls) {
                            val result = executeTool(tools, call)
                            steps += WorkStep(call.name, call.arguments.toString(), result)
                            messages += LlmMessage(
                                role = "tool",
                                content = result,
                                toolCallId = call.id
                            )
                        }
                        for (call in reportCalls) {
                            messages += LlmMessage(
                                role = "tool",
                                content = "汇报工具必须在确认执行结果后的下一轮单独调用；本轮先不采用。",
                                toolCallId = call.id
                            )
                        }
                        continue
                    }
                    for (call in reportCalls.take(1)) {
                        val report = FirstTurnPlanner.reportContent(call)
                        if (report.isNotBlank() && reports.isEmpty()) reports += report
                        messages += LlmMessage(
                            role = "tool",
                            content = "汇报已交给对话页。",
                            toolCallId = call.id
                        )
                    }
                    if (reportCalls.isNotEmpty()) return BackgroundOutcome(reports, steps)
                }
            }
        }
        return BackgroundOutcome(
            reports,
            steps,
            if (rounds >= MAX_ROUNDS) "达到后台轮次上限" else null
        )
    }
}
