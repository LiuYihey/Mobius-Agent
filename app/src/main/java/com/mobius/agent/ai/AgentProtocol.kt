package com.mobius.agent.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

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

/**
 * 带瞬时网络错误重试的模型网关
 *
 * 用在后台工作轮这类「这一轮内部文本不可见」的场景：
 * 网络断了重试整轮不会出现重复气泡，也不影响已经落盘的草稿和工具结果。
 */
class RetryingAgentTurnModel(
    private val delegate: AgentTurnModel,
    private val networkRetry: NetworkRetry
) : AgentTurnModel {
    override suspend fun stream(
        config: AiConfig,
        messages: List<LlmMessage>,
        tools: List<FishTool>,
        onChunk: (String) -> Unit
    ): StreamTurn = networkRetry.execute {
        delegate.stream(config, messages, tools, onChunk)
    }
}

data class FirstTurnOutcome(
    val visibleText: String,
    val steps: List<WorkStep> = emptyList(),
    val error: String? = null,
    /** 最终回复那一轮的推理内容；下一轮带 tools 回传历史时必须原样带回 */
    val reasoningContent: String? = null,
    /** 本轮隐藏工具链（assistant tool_calls + tool 结果），落库供下一轮回放 */
    val transcript: List<LlmMessage> = emptyList()
)

data class BackgroundOutcome(
    val reports: List<String> = emptyList(),
    val steps: List<WorkStep> = emptyList(),
    val error: String? = null
)

/**
 * 工具结果回灌前的统一截断
 *
 * 插件页源码、整份工作记录这类结果动辄几万字，整段塞回 messages
 * 会把上下文一次性顶爆，后面每一轮都在为它付费。
 */
internal const val TOOL_RESULT_LIMIT = 6_000

/**
 * 固定文档类工具：返回的是接口契约 / 规范，必须完整进上下文，不参与截断。
 *
 * 实测 `plugin.guide` 有 6907 字，被 6000 字截断后模板只剩一半
 * （`__dfHandleTool` / `load()` 和单文件约束都丢了），模型照着残缺模板写插件。
 */
private val DOCUMENT_TOOLS = setOf(
    PluginAgentTools.TOOL_PLUGIN_GUIDE,
    PluginAgentTools.TOOL_PLUGIN_SKILL,
    PluginAgentTools.TOOL_UPDATE_SKILL,
    PluginAgentTools.TOOL_HOST_DESCRIBE
)

internal fun clipToolResult(result: String, toolName: String = ""): String =
    if (toolName in DOCUMENT_TOOLS || result.length <= TOOL_RESULT_LIMIT) result
    else result.take(TOOL_RESULT_LIMIT) + "\n（已截断）"

/**
 * 首轮协议：
 * - 普通文本直接结束；
 * - 只读/提案调用后继续生成最终答复；
 * - begin_background_work 立即结束首轮，把 task 交给后台；
 * - 未授权的写调用绝不执行，只回一条协议错误让模型改用交接工具。
 *
 * ## 正文只认「结束这一轮」的那一轮
 *
 * 模型在调工具的那一轮经常顺手写一段正文，等结果回来又写一遍。
 * 两段都流给用户就变成车轱辘话（实测同一件事说了两遍）。
 * 所以每轮自己攒一份正文：只有结束循环的那一轮才落库，
 * 中间轮已经流出去的字用 [onReset] 撤掉。
 *
 * ## 同一个调用不重复执行
 *
 * 模型偶尔会把同一个调用再发一次（实测 plugin.propose 连发两次 → 两张一样的卡片）。
 * 同一轮 run 里 name+参数 完全相同的调用只执行一次，第二次回一句「刚做过」。
 */
object FirstTurnLoop {

    /** 硬上限：首轮只是回一句话，不能让模型无限查下去 */
    private const val MAX_ROUNDS = 12

    /** 连续只读这么多轮还没动手 → 强制走收尾 */
    private const val MAX_IDLE_ROUNDS = 4

    suspend fun run(
        model: AgentTurnModel,
        config: AiConfig,
        messages: MutableList<LlmMessage>,
        tools: List<FishTool>,
        /** 每轮重建工具表（装完插件那一轮的新工具下一轮就能用）；不传就固定用 [tools] */
        toolsForRound: (suspend () -> List<FishTool>)? = null,
        isReadOnly: (ToolCall) -> Boolean,
        executeTool: suspend (FishTool?, ToolCall) -> String,
        /** 工具执行后额外追加的消息（例如照镜子工具把参考图作为多模态消息喂回模型） */
        extraMessagesForCall: suspend (ToolCall, String) -> List<LlmMessage> = { _, _ -> emptyList() },
        onChunk: (String) -> Unit,
        onReset: () -> Unit = {},
        onStage: (AgentStage) -> Unit = {}
    ): FirstTurnOutcome {
        val steps = mutableListOf<WorkStep>()
        val seenCalls = mutableSetOf<String>()
        // 本轮真正发回给模型的 assistant/tool 消息：UI 不显示，但必须落库供下一轮回放
        val transcript = mutableListOf<LlmMessage>()
        var lastText = ""
        var idleRounds = 0
        var rounds = 0

        // 轮数有硬上限：到点就跳出去走收尾，不让「查资料」变成永动机。
        while (true) {
            if (rounds >= MAX_ROUNDS) break
            rounds++
            onStage(AgentStage.THINKING)
            val roundTools = toolsForRound?.invoke() ?: tools
            val round = StringBuilder()
            val turn = model.stream(config, messages, roundTools) { delta ->
                round.append(delta)
                onChunk(delta)
            }
            android.util.Log.d(
                "FirstTurnLoop",
                "round=$rounds turn=${turn.javaClass.simpleName} textLen=${round.length} " +
                    "calls=" + (turn as? StreamTurn.ToolCalls)?.calls?.map { it.name }
            )
            when (turn) {
                is StreamTurn.Text -> {
                    val text = round.toString().ifBlank { turn.content }
                    if (text.isNotBlank()) {
                        return FirstTurnOutcome(
                            visibleText = text,
                            steps = steps.toList(),
                            reasoningContent = turn.reasoningContent.ifBlank { null },
                            transcript = transcript.toList()
                        )
                    }
                    // 这一轮没开口：跳出去走「必须开口」收尾
                    break
                }

                is StreamTurn.ToolCalls -> {
                    val roundText = round.toString().ifBlank { turn.content }
                    // 思考模式：带 tools 的后续请求必须回传这一轮的 reasoning_content，否则接口 400
                    val assistantMessage = LlmMessage(
                        "assistant",
                        turn.content,
                        toolCalls = turn.calls,
                        reasoningContent = turn.reasoningContent.ifBlank { null }
                    )
                    messages += assistantMessage
                    transcript += assistantMessage
                    var terminal = false
                    var silentTerminal = false
                    var produced = false

                    for (call in turn.calls) {
                        if (!seenCalls.add(call.name + "|" + FishToolkit.canonicalArgs(call.arguments))) {
                            val duplicate = LlmMessage(
                                role = "tool",
                                content = "（这个刚做过，结果在上面的消息里，不用重复做）",
                                toolCallId = call.id
                            )
                            messages += duplicate
                            transcript += duplicate
                            continue
                        }

                        val tool = roundTools.firstOrNull { it.name == call.name }
                        onStage(AgentStage.WORKING)
                        val result = executeTool(tool, call)
                        steps += WorkStep(call.name, call.arguments.toString(), result)

                        // 终止型工具（提案）：执行完就结束本轮，不再让模型接着写 ——
                        // 回复永远是它自己写的那段，不会被工具话术改写。
                        // 但 tool 结果仍要补齐并记进 transcript：否则协议里 tool_calls 缺配对结果，
                        // 下一轮回放历史时整条 assistant 消息会被接口拒绝。
                        if (tool != null && FirstTurnPlanner.isTerminal(call)) {
                            terminal = true
                            if (FirstTurnPlanner.isSilent(call)) silentTerminal = true
                            val toolMessage = LlmMessage(
                                role = "tool",
                                content = clipToolResult(result, call.name),
                                toolCallId = call.id
                            )
                            messages += toolMessage
                            transcript += toolMessage
                            continue
                        }

                        if (!isReadOnly(call)) produced = true
                        val toolMessage = LlmMessage(
                            role = "tool",
                            content = clipToolResult(result, call.name),
                            toolCallId = call.id
                        )
                        messages += toolMessage
                        transcript += toolMessage
                        val extras = extraMessagesForCall(call, result)
                        messages += extras
                        // 带图的多模态额外消息不落库（体积大且只在当轮有效）
                        transcript += extras.filter { it.imageBase64 == null }
                    }
                    onStage(AgentStage.THINKING)

                    if (terminal) {
                        val proposed = turn.calls.any { it.name == PluginAgentTools.TOOL_PLUGIN_PROPOSE }
                        return FirstTurnOutcome(
                            // 主动醒来时它可以选择保持安静：本轮不产出任何聊天消息；
                            // 但摆了提案卡片说明这轮有产出，不能当安静吞掉正文
                            visibleText = if (silentTerminal && !proposed) "" else roundText,
                            steps = steps.toList(),
                            reasoningContent = turn.reasoningContent.ifBlank { null },
                            transcript = transcript.toList()
                        )
                    }
                    // 这一轮只是查资料：正文等结果回来再写一遍。
                    // 已经流出去的那段要撤掉，否则用户会看到同一件事说两遍。
                    if (roundText.isNotBlank()) onReset()
                    lastText = roundText

                    // 连续两轮只在查资料：它多半是想动手造插件，而首轮造不了
                    idleRounds = if (produced) 0 else idleRounds + 1
                    if (idleRounds >= 2) {
                        val last = messages.lastOrNull()
                        if (last != null && last.role == "tool" && "【提示】" !in last.content) {
                            messages[messages.lastIndex] = last.copy(
                                content = last.content +
                                    "\n【提示】要造新插件或改现有插件，只能 plugin.propose 提个提案" +
                                    "（对方点「让它做」后会在后台真正动手）；其它事直接回答。"
                            )
                        }
                    }
                    // 一直只读不开口：强制收尾，别让用户干等
                    if (idleRounds >= MAX_IDLE_ROUNDS) break
                }
            }
        }

        // 收尾：模型一直在调工具 / 最后一轮没开口。
        // 这回不给工具，它只能说话 —— 用户看到的每一句都是它自己写的，没有写死的兜底文案。
        val closing = StringBuilder()
        val finalTurn = model.stream(
            config,
            messages + LlmMessage("user", "（系统）现在直接回复对方一句自然的话，不要再调用工具。"),
            emptyList()
        ) { delta ->
            closing.append(delta)
            onChunk(delta)
        }
        val finalText = closing.toString()
            .ifBlank { (finalTurn as? StreamTurn.Text)?.content.orEmpty() }
        val closingReasoning = (finalTurn as? StreamTurn.Text)
            ?.reasoningContent
            ?.takeIf { it.isNotBlank() }
            ?: (transcript.lastOrNull()?.takeIf { it.role == "assistant" }?.reasoningContent)
        return FirstTurnOutcome(
            visibleText = finalText.ifBlank { lastText },
            steps = steps.toList(),
            error = if (finalText.isBlank() && lastText.isBlank()) "首轮查询未能完成" else null,
            reasoningContent = closingReasoning,
            transcript = transcript.toList()
        )
    }
}

/** 后台 loop：内部文本不返回给聊天层，只收集 report_to_user。 */
object BackgroundWorkLoop {

    /** 硬上限：造插件是大活儿，但也不能无限跑 */
    private const val MAX_ROUNDS = 40

    /** 连续只读这么多轮还没动手 → 收尾（后台没有可见正文，只能结束循环） */
    private const val MAX_IDLE_ROUNDS = 8

    /** 模型调用瞬时失败时，保留当前上下文原地重试的次数上限 */
    private const val MAX_MODEL_FAILURES = 2

    suspend fun run(
        model: AgentTurnModel,
        config: AiConfig,
        messages: MutableList<LlmMessage>,
        toolsForRound: suspend () -> List<FishTool>,
        isReadOnly: (ToolCall) -> Boolean,
        executeTool: suspend (List<FishTool>, ToolCall) -> String,
        /** 汇报闸门：返回非 null 就拒绝这次汇报，把原因回灌给模型继续干 */
        reportGate: suspend () -> String? = { null },
        onStage: (AgentStage) -> Unit = {}
    ): BackgroundOutcome {
        val steps = mutableListOf<WorkStep>()
        val reports = mutableListOf<String>()
        // 写操作不重复：同一个调用再发一次只会多造一份数据 / 多摆一张提案卡。
        // 只读调用不拦 —— 改完再自检一次是正常流程。
        val seenWrites = mutableSetOf<String>()
        var rounds = 0
        var idleRounds = 0
        var modelFailures = 0

        // 轮数有硬上限：干不完也得到点收尾，不能让它一直挂着。
        while (true) {
            if (rounds >= MAX_ROUNDS) break
            rounds++
            onStage(AgentStage.WORKING)
            val tools = toolsForRound()
            // 工具级错误（测试不过 / 工具抛异常）已作为 tool 结果回灌给模型，循环本来就不会停；
            // 但 HTTP 超时 / 断流这类「模型调用本身」的异常以前会直接抛出整轮，进度全丢。
            // 这里保留同一份 messages（含已执行的步骤与草稿）原地重试，并明确告诉模型从断点继续。
            val turn = try {
                model.stream(config, messages, tools) { /* 内部文本不可见 */ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                modelFailures++
                if (modelFailures > MAX_MODEL_FAILURES) throw e
                android.util.Log.w(
                    "BackgroundWorkLoop",
                    "模型调用失败（第 $modelFailures 次），保留上下文重试：${e.message}"
                )
                messages += LlmMessage(
                    role = "user",
                    content = "（系统）刚才一次调用因连接问题没有返回，已落盘的草稿和前面的工具结果都还在。" +
                        "请从现有进度继续，不要重复已经完成的写入。"
                )
                rounds-- // 重试不消耗任务轮次
                delay(1200L * modelFailures)
                continue
            }
            modelFailures = 0
            when (turn) {
                is StreamTurn.Text -> {
                    // 后台普通文本只是内部执行结论，不进入聊天。
                    // 但**不能就此收工**：模型只要有一轮「说话」而不是调工具，
                    // 整轮就结束，调用方只会看到「没做成」，任务等于没开始。
                    if (reports.isNotEmpty()) return BackgroundOutcome(reports, steps)
                    messages += LlmMessage(
                        role = "assistant",
                        content = turn.content,
                        reasoningContent = turn.reasoningContent.ifBlank { null }
                    )
                    messages += LlmMessage(
                        role = "user",
                        content = "（系统）后台这一轮没有可见输出。请继续用工具把任务做完，" +
                            "做完后再单独调用 report_to_user 汇报；实在做不了，也用 report_to_user 说明卡在哪。"
                    )
                    idleRounds += 1
                    if (idleRounds >= MAX_IDLE_ROUNDS) break
                }

                is StreamTurn.ToolCalls -> {
                    messages += LlmMessage(
                        role = "assistant",
                        content = turn.content,
                        toolCalls = turn.calls,
                        // 思考模式：带 tools 的后续请求必须回传 reasoning_content，否则接口 400
                        reasoningContent = turn.reasoningContent.ifBlank { null }
                    )
                    val reportCalls = turn.calls.filter { FirstTurnPlanner.isReport(it) }
                    val workCalls = turn.calls.filterNot { FirstTurnPlanner.isReport(it) }
                    var produced = false
                    // 同一轮还有写工具时，先执行工作并回传结果；不得在结果产生前结束。
                    if (workCalls.isNotEmpty()) {
                        for (call in workCalls) {
                            if (!isReadOnly(call) &&
                                !seenWrites.add(call.name + "|" + FishToolkit.canonicalArgs(call.arguments))
                            ) {
                                messages += LlmMessage(
                                    role = "tool",
                                    content = "（这个刚做过，结果在上面的消息里，不用重复做）",
                                    toolCallId = call.id
                                )
                                continue
                            }
                            val result = executeTool(tools, call)
                            steps += WorkStep(call.name, call.arguments.toString(), result)
                            if (!isReadOnly(call)) produced = true
                            messages += LlmMessage(
                                role = "tool",
                                content = clipToolResult(result, call.name),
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
                    } else {
                        val blocker = if (reportCalls.isNotEmpty()) reportGate() else null
                        if (blocker != null) {
                            for (call in reportCalls) {
                                messages += LlmMessage(
                                    role = "tool",
                                    content = blocker,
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
                    idleRounds = if (produced) 0 else idleRounds + 1
                    if (idleRounds >= MAX_IDLE_ROUNDS) break
                }
            }
        }
        // 没拿到汇报就把原因带出去：调用方不能再「静默失败」，
        // 否则用户只看到一句「这次没做成」，agent 事后还查不到任何记录。
        return BackgroundOutcome(
            reports = reports,
            steps = steps,
            error = if (reports.isEmpty()) {
                "后台没有产出汇报（模型只做了查询或只说话，没有真正动手）"
            } else {
                null
            }
        )
    }
}
