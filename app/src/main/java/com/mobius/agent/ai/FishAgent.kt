package com.mobius.agent.ai

import android.content.Context
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.data.repository.TodoRepository
import com.mobius.agent.data.repository.UserProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 大肥鱼的 agent 运行时
 *
 * 负责跑「模型 → 调工具 → 把结果喂回模型 → 直到模型给最终答案」这个循环。
 *
 * 为什么要有这一层
 * ----------------
 * 之前的 [FishBrain] 只会「一次性问一次模型」——
 * 世界信息全靠 [WorldContextProvider.describe] 拼在 prompt 里。
 *
 * 现在大肥鱼有了**自己的工具**（[FishToolkit]）：
 * - 自己决定要不要查「今天专注了多久」
 * - 自己决定要不要查「今天用了哪些 App」
 * - 自己决定要不要查「我今天吃了多少饭、饿不饿」
 * - 自己给自己定一个状态词（`set_mood`）
 *
 * 工具的**执行权在本地代码**，模型只能请求 —— 数据永远从本地出。
 */
class FishAgent(
    private val context: Context,
    private val aiConfigStore: AiConfigStore,
    private val fishRepository: FishRepository,
    private val statsRepository: StatsRepositoryImpl,
    private val worldContextProvider: WorldContextProvider,
    private val moodStore: MoodStore,
    private val todoRepository: TodoRepository,
    private val userProfileRepository: UserProfileRepository,
    private val pluginAgentTools: PluginAgentTools,
    private val eventDao: com.mobius.agent.data.local.dao.EventDao,
    private val eventScheduler: com.mobius.agent.events.EventScheduler,
    private val timerScheduler: TimerScheduler,
    private val cycleDao: com.mobius.agent.data.local.dao.CycleDao,
    private val cyclePredictor: com.mobius.agent.events.CyclePredictor,
    private val chatDao: com.mobius.agent.data.local.dao.ChatDao,
    private val conversationManager: ConversationManager,
    private val workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao
) {

    companion object {
        /** 最多跑几轮工具调用（防止模型无限循环调工具） */
        const val MAX_TOOL_ROUNDS = 12

        private const val CORE_FIRST_TURN_PROMPT = """你是大肥鱼，正在直接和对方聊天。
固定上下文里的人格、用户画像、记忆和当前状态都属于你；用自然、简短、符合人格的中文直接回复。
你可以在需要真实数据时使用只读工具，也可以在对方明确需要新插件时提出提案。
不要在正文里描述工具或内部过程，不要重复历史，不要编造没有查到的数据。"""

        private const val CORE_BACKGROUND_PROMPT = """你是大肥鱼的后台工作层，只负责完成首轮已经答应对方的任务。
你没有新的用户消息需要寒暄，也不要把执行过程写成给对方的聊天消息。
按需读取 Wiki 和插件规范，使用真实工具完成并验证；不要污染用户数据，不要为了汇报而汇报。"""
    }

    /**
     * 当前工具箱
     *
     * 不能只建一次：装/删插件会改变可用工具，
     * 每轮对话现建一次才能「装完插件立刻多出工具」。
     */
    private suspend fun currentTools(): List<FishTool> = FishToolkit.build(
        context = context,
        statsRepository = statsRepository,
        fishRepository = fishRepository,
        worldProvider = worldContextProvider,
        todoRepository = todoRepository,
        userProfileRepository = userProfileRepository,
        eventDao = eventDao,
        eventScheduler = eventScheduler,
        timerScheduler = timerScheduler,
        cycleDao = cycleDao,
        cyclePredictor = cyclePredictor,
        chatHistorySearch = ::searchPreviousChat,
        contextWiki = { topic -> AgentContextWiki.read(topic) }
    ) + pluginAgentTools.tools() + FishTool(
        name = FishToolkit.TOOL_WORK_HISTORY,
        description = "只有用户追问上次的操作过程、插件改动或失败原因时，才检索当前会话最近的工作日志。" +
            "普通聊天和结果汇报不要调用。",
        parameters = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject().put(
                    "query",
                    JSONObject().put("type", "string").put("description", "可选的筛选关键词")
                )
            ),
        executor = { args ->
            val conversationId = conversationManager.currentId.value
            val query = args.optString("query").trim()
            val logs = workLogDao.getRecentByConversation(conversationId, 3)
                .filter { query.isBlank() || it.userRequest.contains(query) || it.summary.contains(query) }
            if (logs.isEmpty()) "没有检索到相关工作记录。" else logs.asReversed().joinToString("\n") { log ->
                "对方要求：${log.userRequest.take(200)}\n结果：${log.summary.take(500)}"
            }
        }
    )

    /** 首轮只给对话/查询/交接/提案工具；写操作在后台才出现。 */
    private suspend fun firstTurnTools(): List<FishTool> {
        val allowed = currentTools().filter { tool ->
            isReadOnlyTool(ToolCall("", tool.name, JSONObject())) ||
                tool.name == PluginAgentTools.TOOL_PLUGIN_DATA ||
                tool.name == PluginAgentTools.TOOL_PLUGIN_PROPOSE
        }
        return allowed + FishToolkit.beginBackgroundWorkTool()
    }

    /** 后台工作工具；report 由执行循环拦截。 */
    private suspend fun backgroundTools(): List<FishTool> =
        currentTools() + FishToolkit.reportToUserTool()

    /** 跨会话按需检索；返回的是少量事实，不是重新注入整段旧会话。 */
    private suspend fun searchPreviousChat(query: String): String {
        val currentId = conversationManager.currentId.value
        val rows = chatDao.searchPreviousConversations(
            currentConversationId = currentId,
            query = query,
            limit = 8
        )
        if (rows.isEmpty()) return "其它会话里没有搜到包含「$query」的原文。"
        return rows.reversed().joinToString("\n") { message ->
            val who = if (message.role == "USER") "对方" else "大肥鱼"
            "$who：${message.content.take(500)}"
        }
    }

    /**
     * 跑一次带工具的对话
     *
     * @param systemPrompt 角色设定
     * @param userPrompt 用户/系统给的一句话
     * @param extraContext 额外的事实（世界感知等），会拼进 system
     * @return 模型的最终文本 + 期间选定的状态词
     */
    suspend fun run(
        systemPrompt: String,
        userPrompt: String,
        extraContext: String = ""
    ): AgentResult = withContext(Dispatchers.IO) {
        val config = aiConfigStore.config.value
        if (!config.isValid) {
            return@withContext AgentResult("", null, "没有配置 AI")
        }

        val promptTools = currentTools()
        val pluginContext = pluginAgentTools.contextFor(userPrompt)

        val messages = mutableListOf<LlmMessage>()
        messages += LlmMessage("system", buildSystemPrompt(systemPrompt, extraContext, pluginContext, promptTools))
        messages += LlmMessage("user", userPrompt)

        var chosenMood: String? = null
        var rounds = 0

        while (rounds < MAX_TOOL_ROUNDS) {
            rounds++
            // 每轮重建：这一轮里刚装的插件，下一轮就该有它的工具
            val tools = currentTools()
            val turn = LlmClient.chatOnceWithTools(config, messages, tools)

            when (turn) {
                is LlmTurn.Text -> {
                    return@withContext AgentResult(turn.content, chosenMood, null)
                }

                is LlmTurn.ToolCalls -> {
                    // 1) 先把模型的 tool_calls 记进 messages。
                    //    必须**带 tool_calls 数组本身**，只写一句文字模型认不出来，
                    //    后面的 tool 消息就会因为找不到 id 被拒（MiniMax 报 2013）。
                    messages += LlmMessage(
                        role = "assistant",
                        content = "",
                        toolCalls = turn.calls
                    )

                    // 2) 执行每个工具，把结果作为 tool 消息喂回去
                    //    （每条必须带 tool_call_id）
                    turn.calls.forEach { call ->
                        val tool = tools.firstOrNull { it.name == call.name }
                        val result = if (tool == null) {
                            "没有这个工具。"
                        } else {
                            runCatching { tool.executor(call.arguments) }
                                .getOrElse { "工具执行失败: ${it.message}" }
                        }

                        // set_mood 的参数就是状态词 —— 记下来，显示到状态胶囊
                        if (call.name == FishToolkit.TOOL_SET_MOOD) {
                            val mood = call.arguments.optString("mood").trim()
                            if (MoodStore.isAcceptableMood(mood)) {
                                chosenMood = mood
                                // 落盘 —— 首页胶囊读的就是它
                                moodStore.set(mood)
                            }
                        }

                        messages += LlmMessage(
                            role = "tool",
                            content = result,
                            toolCallId = call.id
                        )
                    }
                }
            }
        }

        // 跑满轮数还没拿到文本 —— 让模型用现有信息给个答复
        val final = runCatching {
            LlmClient.chatOnce(config, messages)
        }.getOrDefault("")
        AgentResult(final, chosenMood, null)
    }

    /** 第一轮：人格与记忆已由 FishBrain 放进 extraContext，这里直接生成用户可见回答。 */
    suspend fun runFirstTurn(
        userPrompt: String,
        extraContext: String,
        configOverride: AiConfig?,
        imageBase64: String?,
        imageMime: String,
        onChunk: (String) -> Unit,
        onStage: (AgentStage) -> Unit
    ): FirstTurnOutcome = withContext(Dispatchers.IO) {
        val config = configOverride ?: aiConfigStore.config.value
        if (!config.isValid) {
            return@withContext FirstTurnOutcome("", error = "尚未配置 AI API")
        }
        val tools = firstTurnTools()
        val pluginContext = pluginAgentTools.contextFor(userPrompt)
        val messages = mutableListOf<LlmMessage>(
            LlmMessage(
                "system",
                buildCoreSystemPrompt(
                    CORE_FIRST_TURN_PROMPT,
                    extraContext,
                    pluginContext,
                    tools,
                    firstTurn = true
                )
            ),
            LlmMessage("user", userPrompt, imageBase64 = imageBase64, imageMime = imageMime)
        )
        FirstTurnLoop.run(
            model = LlmAgentTurnModel,
            config = config,
            messages = messages,
            tools = tools,
            isReadOnly = ::isReadOnlyTool,
            executeTool = { tool, call -> executeAgentTool(tools, call, tool) },
            onChunk = onChunk,
            onStage = onStage
        )
    }

    /** 后台工作轮：只执行任务并收集 report，普通正文不会进入聊天。 */
    suspend fun runBackgroundWork(
        task: String,
        extraContext: String,
        configOverride: AiConfig?,
        onStage: (AgentStage) -> Unit
    ): BackgroundOutcome = withContext(Dispatchers.IO) {
        val config = configOverride ?: aiConfigStore.config.value
        if (!config.isValid) return@withContext BackgroundOutcome(error = "尚未配置 AI API")
        val initialTools = backgroundTools()
        val messages = mutableListOf<LlmMessage>(
            LlmMessage(
                "system",
                buildCoreSystemPrompt(
                    CORE_BACKGROUND_PROMPT,
                    extraContext,
                    pluginAgentTools.contextFor(task),
                    initialTools,
                    firstTurn = false
                )
            ),
            LlmMessage("user", task)
        )
        BackgroundWorkLoop.run(
            model = LlmAgentTurnModel,
            config = config,
            messages = messages,
            toolsForRound = { backgroundTools() },
            executeTool = { tools, call -> executeAgentTool(tools, call) },
            onStage = onStage
        )
    }

    private suspend fun executeAgentTool(
        tools: List<FishTool>,
        call: ToolCall,
        knownTool: FishTool? = null
    ): String {
        if (call.name == FishToolkit.TOOL_REPORT_TO_USER) return "汇报已加入聊天。"
        val tool = knownTool ?: tools.firstOrNull { it.name == call.name }
        val result = if (tool == null) {
            "没有这个工具。"
        } else {
            runCatching { tool.executor(call.arguments) }
                .getOrElse { "工具执行失败: ${it.message}" }
        }
        if (call.name == FishToolkit.TOOL_SET_MOOD) {
            val mood = call.arguments.optString("mood").trim()
            if (MoodStore.isAcceptableMood(mood)) moodStore.set(mood)
        }
        android.util.Log.d(
            "FishAgent",
            "call=${call.name} args=${call.arguments.toString().take(120)} " +
                "resultLen=${result.length}"
        )
        return result
    }

    /**
     * 跑一轮「核心会话（行动层）」
     *
     * 这是「会话 / 对话分离」的执行层：
     * - 核心会话**不带人格卡、记忆、用户画像**，只负责把事做完；
     * - 它对用户说的每一句话都必须调用 [FishToolkit.TOOL_REPLY_TO_USER]；
     * - 一旦模型调用它，就把 content（事实要点）交给 [writeDialog]，
     *   由对话层加载人格等上下文生成真正的用户可见回复。
     *
     * 这样聊天页永远看不到工具调用、自检数字这类过程内容，
     * 又不需要额外做一次意图分类 —— 模型自己用工具决定「说完」的时刻。
     *
     * @param coreSystemPrompt 行动层系统提示（不含性格）
     * @param userPrompt 用户原话
     * @param extraContext 行动层额外事实（最近对话、之前的工作等）
     * @param onStage 阶段回调：THINKING = 等待/思考，WORKING = 正在执行工具
     * @param writeDialog 对话层生成器：入参是行动层交给用户的要点与执行记录
     */
    suspend fun runCoreWithReply(
        coreSystemPrompt: String,
        userPrompt: String,
        extraContext: String = "",
        configOverride: AiConfig? = null,
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        onStage: (AgentStage) -> Unit = {},
        writeDialog: suspend (summary: String) -> String
    ): CoreRunResult = withContext(Dispatchers.IO) {
        val config = configOverride ?: aiConfigStore.config.value
        if (!config.isValid) {
            return@withContext CoreRunResult("", null, "没有配置 AI", emptyList(), "")
        }

        // 行动层不需要「安静收尾」；它必须通过 reply_to_user 收尾
        val tools = currentTools() + FishToolkit.replyToUserTool()
        val pluginContext = pluginAgentTools.contextFor(userPrompt)

        val messages = mutableListOf<LlmMessage>()
        messages += LlmMessage(
            "system",
            buildCoreSystemPrompt(coreSystemPrompt, extraContext, pluginContext, tools)
        )
        messages += LlmMessage(
            role = "user",
            content = userPrompt,
            imageBase64 = imageBase64,
            imageMime = imageMime
        )

        val steps = mutableListOf<WorkStep>()
        var chosenMood: String? = null
        var rounds = 0
        var idleRounds = 0
        val seenReads = mutableSetOf<String>()
        var lastText = ""

        // 先进入「思考/发呆」阶段 —— 纯闲聊时这就是全部等待时间
        onStage(AgentStage.THINKING)

        while (rounds < MAX_TOOL_ROUNDS) {
            rounds++
            // 最后一轮前强提醒：必须收尾，避免把执行细节当成最终答复
            if (rounds == MAX_TOOL_ROUNDS - 1) {
                messages += LlmMessage(
                    "user",
                    "（系统）现在必须调用 reply_to_user 收尾：把做完的事、结果和需要对方知道的事" +
                        "写进 content，不要再调用其它工具。"
                )
            }
            // 用流式接口跑行动层：回调留空（过程不给用户看），
            // 但连接会持续收到心跳/增量，避免长任务被整体读超时掐断。
            val turn = LlmClient.chatStreamWithTools(config, messages, tools) { /* 行动层不产生可见流 */ }
            val desc = when (turn) {
                is StreamTurn.Text -> "textLen=${turn.content.length}"
                is StreamTurn.ToolCalls -> "calls=" + turn.calls.map { it.name }
            }
            android.util.Log.d(
                "FishAgent",
                "core round=$rounds turn=${turn.javaClass.simpleName} $desc"
            )

            when (turn) {
                is StreamTurn.Text -> {
                    // 模型没用 reply_to_user，直接把文本当成要点交给对话层
                    lastText = turn.content.trim()
                    break
                }

                is StreamTurn.ToolCalls -> {
                    // assistant 必须带 tool_calls 数组，tool 必须带 tool_call_id
                    messages += LlmMessage(
                        role = "assistant",
                        content = "",
                        toolCalls = turn.calls
                    )

                    var produced = false
                    var replyContent: String? = null

                    turn.calls.forEach { call ->
                        if (call.name == FishToolkit.TOOL_REPLY_TO_USER) {
                            // 唯一面向用户的出口：记下要点，回一条 tool 消息保证协议完整
                            val content = call.arguments.optString("content").trim()
                            if (content.isNotEmpty()) replyContent = content
                            messages += LlmMessage(
                                role = "tool",
                                content = "已转交对话层。",
                                toolCallId = call.id
                            )
                            return@forEach
                        }

                        val tool = tools.firstOrNull { it.name == call.name }
                        val readOnly = isReadOnlyTool(call)
                        // 同一个查询重复调只回一句「刚查过」，不重复执行 ——
                        // 这是防打转，不是限制查什么
                        val repeated =
                            readOnly && !seenReads.add(call.name + "|" + call.arguments)
                        val result = when {
                            repeated ->
                                "（这条刚查过，结果在上面的消息里，不用重复查）"

                            tool == null -> "没有这个工具。"

                            else -> runCatching { tool.executor(call.arguments) }
                                .getOrElse { "工具执行失败: ${it.message}" }
                        }
                        if (!readOnly) produced = true
                        // 只要开始执行工具，对话页就切到「大肥鱼工作中」
                        onStage(AgentStage.WORKING)
                        android.util.Log.d(
                            "FishAgent",
                            "core call=${call.name} args=${call.arguments.toString().take(120)} " +
                                "resultLen=${result.length}"
                        )

                        if (call.name == FishToolkit.TOOL_SET_MOOD) {
                            val mood = call.arguments.optString("mood").trim()
                            if (MoodStore.isAcceptableMood(mood)) {
                                chosenMood = mood
                                moodStore.set(mood)
                            }
                        }

                        steps += WorkStep(
                            tool = call.name,
                            arguments = call.arguments.toString(),
                            result = result
                        )
                        messages += LlmMessage(
                            role = "tool",
                            content = result,
                            toolCallId = call.id
                        )
                    }

                    // 模型这一轮已经决定「对用户说话」：完成收尾，进入对话层
                    val summary = replyContent
                    if (summary != null) {
                        onStage(AgentStage.THINKING)
                        val dialog = runCatching {
                            writeDialog(summary)
                        }.getOrElse {
                            android.util.Log.w("FishAgent", "对话层生成失败", it)
                            ""
                        }
                        return@withContext CoreRunResult(
                            dialogText = dialog,
                            mood = chosenMood,
                            error = null,
                            steps = steps.toList(),
                            summary = summary
                        )
                    }

                    // 收敛检测：连续几轮只有只读调用，就在工具结果里提醒一次该动手了
                    idleRounds = if (produced) 0 else idleRounds + 1
                    if (idleRounds >= 2) {
                        val hint = if (idleRounds >= 4) {
                            "【提示】不要再查了，现在必须交付：plugin.create(manifest, html) " +
                                "或 plugin.update(id, manifest)。"
                        } else {
                            "【提示】信息已经够了，下一步直接动手写：plugin.create / plugin.update。"
                        }
                        val last = messages.lastOrNull()
                        if (last != null && last.role == "tool" && "【提示】" !in last.content) {
                            messages[messages.lastIndex] =
                                last.copy(content = last.content + "\n" + hint)
                        }
                    }
                }
            }
        }

        // 跑满轮数 / 模型直接回了正文：把最后的文本或执行记录当要点
        val summary = lastText.ifBlank { summarizeSteps(steps) }
        if (summary.isBlank()) {
            return@withContext CoreRunResult(
                dialogText = "",
                mood = chosenMood,
                error = "模型没有给出回复",
                steps = steps.toList(),
                summary = ""
            )
        }
        onStage(AgentStage.THINKING)
        val dialog = runCatching { writeDialog(summary) }
            .getOrElse {
                android.util.Log.w("FishAgent", "对话层生成失败", it)
                ""
            }
        CoreRunResult(
            dialogText = dialog,
            mood = chosenMood,
            error = null,
            steps = steps.toList(),
            summary = summary
        )
    }

    /**
     * 对话层：把行动层的事实，按人格卡写成用户可见的回复
     *
     * 这一次调用**不带工具** —— 它只负责说话，不负责做事。
     * 因此不会产生任何副作用，也不会把技术细节漏进聊天。
     */
    suspend fun streamDialog(
        config: AiConfig,
        systemPrompt: String,
        userPrompt: String,
        extraContext: String = "",
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val messages = mutableListOf<LlmMessage>()
        val system = if (extraContext.isBlank()) systemPrompt else "$systemPrompt\n\n$extraContext"
        messages += LlmMessage("system", system)
        messages += LlmMessage(
            role = "user",
            content = userPrompt,
            imageBase64 = imageBase64,
            imageMime = imageMime
        )
        LlmClient.chatStream(config, messages, onChunk)
    }

    /**
     * system prompt 里额外挂一段「你可以用这些工具」
     */
    private fun buildSystemPrompt(
        base: String,
        extraContext: String,
        pluginContext: String,
        tools: List<FishTool>
    ): String {
        val toolLines = tools.joinToString("\n") { "- ${it.name}：${it.description}" }
        return buildString {
            append(base)
            if (extraContext.isNotBlank()) {
                append("\n\n")
                append(extraContext)
            }
            if (pluginContext.isNotBlank()) {
                append("\n\n")
                append(pluginContext)
            }
            append("\n\n")
            append("【现在】")
            append(nowText())
            append("\n\n")
            append("你可以用下面这些工具了解情况（需要时才调，不用问用户）：\n")
            append(toolLines)
            append("\n\n任务超过三步时，先用 set_plan 列出步骤，做完一步更新一次；")
            append("简单的事直接做，不要为了走流程多绕几轮。")
            append("\n\n想给自己定一个此刻的状态时，调用 set_mood，")
            append("参数 mood 填 2~6 个字，用你自己的话，别用系统词表。")
            append("\n\n【按需 Wiki】详细规则用 context.wiki 读取，不要预设自己已经记得所有接口。")
        }
    }

    /**
     * 行动层的 system prompt
     *
     * 刻意不挂人格、记忆、用户画像、世界感知 ——
     * 那些只属于对话层。行动层只需要：任务、工具、现在几点。
     */
    private fun buildCoreSystemPrompt(
        base: String,
        extraContext: String,
        pluginContext: String,
        tools: List<FishTool>,
        firstTurn: Boolean = false
    ): String {
        val toolLines = tools.joinToString("\n") { "- ${it.name}：${it.description}" }
        return buildString {
            append(base)
            if (extraContext.isNotBlank()) {
                append("\n\n")
                append(extraContext)
            }
            if (pluginContext.isNotBlank()) {
                append("\n\n")
                append(pluginContext)
            }
            append("\n\n【现在】")
            append(nowText())
            append("\n\n你可以用下面这些工具（需要时才调，不用问对方）：\n")
            append(toolLines)
            append("\n\n任务超过三步时，先用 set_plan 列出步骤，做完一步更新一次；")
            append("简单的事直接做，不要为了走流程多绕几轮。")
            append("\n\n【按需 Wiki，不重复累积】")
            append("提醒/唤醒、插件数据、旅行、主动事件的详细规则用 context.wiki 读取；")
            append("插件开发规范用 plugin.guide，视觉范式用 plugin.skill。只在当前任务需要时读对应一篇。")
            append("旧会话细节用 chat_history 检索；当前对话摘要和记忆已经提供的内容不要重复查。")
            append("\n\n【插件边界】")
            append("发现对方需要新能力时，plugin.propose 的 name/plan 必须与本轮用户请求和已确认事实一致；")
            append("不得因为看到熬夜、待办等其它线索就临时换题。对方确认之后才 plugin.create。")
            append("\n\n【本轮边界】")
            if (firstTurn) {
                append("这是第一轮，直接输出对方能看到的自然回复，不要调用 reply_to_user。")
                append("普通问候、闲聊和不需要事实的问题，直接回答后结束，不要为了做事而调工具。")
                append("需要真实数据时只调用只读工具，查完直接回答；需要创建、修改、删除、提醒、")
                append("插件安装/更新或 set_mood 等写操作时，先写一句自然回应，再调用 begin_background_work；")
                append("回应留在正文里，task 只写目标和已知信息，不要重复回应。不要在本轮直接调用写工具。")
                append("插件提案 plugin.propose 可以在本轮调用，因为它只征求用户确认，不会改业务数据。")
            } else {
                append("这是后台工作轮，你的正文和工具过程不会显示给对方。")
                append("按任务把事情做完；无需汇报时直接结束，不要为了收尾而写总结。")
                append("只有结果值得追加一条聊天消息时才调用 report_to_user；")
                append("首轮已经说过的内容、set_mood 等隐藏状态更新和重复结果不要汇报。")
            }
        }
    }

    /** 没有显式要点时，用执行记录拼一句事实摘要交给对话层 */
    private fun summarizeSteps(steps: List<WorkStep>): String =
        steps.takeLast(8)
            .joinToString("\n") { "${it.tool}：${it.result.take(200)}" }

    /** 纯查询工具：重复调用不产生新信息，收敛检测据此判断 */
    private fun isReadOnlyTool(call: ToolCall): Boolean = when (call.name) {
        FishToolkit.TOOL_TODAY_FOCUS,
        FishToolkit.TOOL_APP_USAGE,
        FishToolkit.TOOL_MEAL_STATUS,
        FishToolkit.TOOL_TODO_STATUS,
        FishToolkit.TOOL_CHAT_HISTORY,
        FishToolkit.TOOL_WORK_HISTORY,
        FishToolkit.TOOL_CONTEXT_WIKI,
        // 列计划不是进展 —— 连续列计划和查询一样会打转
        FishToolkit.TOOL_SET_PLAN -> true

        else -> pluginAgentTools.isReadOnlyCall(call.name, call.arguments)
    }

    /** 当前时刻：模型要算「10 分钟后」和判断早中晚，必须知道现在几点 */
    private fun nowText(): String =
        java.text.SimpleDateFormat("yyyy年M月d日 HH:mm EEEE", java.util.Locale.CHINA)
            .format(java.util.Date())
}

/**
 * 一次 agent 运行的结果
 *
 * @param text 模型的最终文本
 * @param mood 模型自己选的状态词（null 表示这次没选）
 * @param error 出错原因（成功时为 null）
 */
data class AgentResult(
    val text: String,
    val mood: String?,
    val error: String?
)

/**
 * 核心会话当前阶段
 *
 * - [THINKING] 等待模型思考 / 已交给对话层组织语言
 * - [WORKING]  正在执行工具（查数据、做插件、自检……）
 */
enum class AgentStage {
    THINKING,
    WORKING
}

/**
 * 核心会话里的一步操作
 *
 * 只用于两处：
 * 1. 存进独立的工作记录表（聊天页永远不显示）；
 * 2. 交给对话层做背景，让它知道刚刚发生了什么。
 */
data class WorkStep(
    val tool: String,
    val arguments: String,
    val result: String
)

/**
 * 一次「核心会话 + 对话层」运行的结果
 *
 * @param dialogText 对话层生成的用户可见回复
 * @param mood 行动层顺带选定的状态词
 * @param error 出错原因（成功时为 null）
 * @param steps 执行记录（工作过程）
 * @param summary 行动层交给对话层的事实要点
 */
data class CoreRunResult(
    val dialogText: String,
    val mood: String?,
    val error: String?,
    val steps: List<WorkStep>,
    val summary: String
)
