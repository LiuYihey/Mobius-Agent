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
 *
 * 循环有轮数硬上限（首轮 / 主动 12 轮、后台造插件 40 轮），
 * 连续只读不开口超过 4 轮就强制收尾 —— 不让「一直在查」把用户晾在一边。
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
        /** 主动 / 事件链路的硬上限：这类消息只是说一句话，不能无限查下去 */
        private const val MAX_ROUNDS = 12

        /** 连续只读这么多轮还没动手 → 强制走收尾 */
        private const val MAX_IDLE_ROUNDS = 4

        private const val CORE_FIRST_TURN_PROMPT = """你是大肥鱼，正在直接和对方聊天。
固定上下文里的人格、用户画像、记忆和当前状态都属于你；用自然、简短、符合人格的中文直接回复。
你可以在需要真实数据时使用只读工具，也可以在对方明确需要新插件时提出提案。
不要在正文里描述工具或内部过程，不要重复历史，不要编造没有查到的数据。"""

        /**
         * 造插件专用 system prompt
         *
         * 刻意不带人格、用户画像、记忆 —— 上下文只有任务本身，agent 才不会跑偏。
         * 只说「先读什么、用哪套工具、怎么交付」，不写流程口号，也不写禁止补丁。
         */
        private const val PLUGIN_BUILD_PROMPT = """你是一个插件开发 agent，正在后台把一个**已经得到用户确认**的插件做出来。

动手之前先读两份内置文档：plugin.skill（数据该配什么图、布局与配色硬规则）和
plugin.guide（manifest 骨架、页面协议、宿主数据接口、最小模板）。

造新插件：代码写进草稿，不直接安装。
- plugin.draft.write 落盘，长页面可以分几次写（append 追加）
- plugin.draft.read 查看已经落盘的内容
- plugin.draft.edit 改其中一段
- plugin.draft.test 跑测试（manifest 校验、页面协议、离屏渲染、工具试跑）
- 测试通过后 plugin.draft.publish 推送进工作区；没通过就改草稿再测

改已装插件：先读 plugin.update.skill（说明书），再 plugin.update(id) 打开更新会话 ——
只有它能把已装插件的完整代码读进草稿；读完看清结构，再改、测、推。

接口要设计好：插件的数据读写能力要在 manifest 的 queries / tools / capabilities 里声明完整，
以后别的 agent 才能直接读写它，而不是每次都改代码。

草稿测过、推过之后调用 report_to_user，用一句自然的话告诉用户结果；
实在做不出来就 plugin.draft.discard 把草稿扔掉，再如实汇报卡在哪。"""
    }

    /**
     * 当前工具箱
     *
     * 不能只建一次：装/删插件会改变可用工具，
     * 每轮对话现建一次才能「装完插件立刻多出工具」。
     */
    private suspend fun currentTools(session: PluginBuildSession? = null): List<FishTool> = FishToolkit.build(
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
    ) + pluginAgentTools.tools(session) + FishTool(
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

    /**
     * 首轮工具：除了动手写插件之外的全套
     *
     * 造插件、改插件只能在用户点「让它做」之后的后台 loop 里做 ——
     * 首轮工具表里干脆不给草稿工具，模型看不见就不会去试，
     * 也就没有「首轮不能写」这种绕口令。
     */
    private suspend fun firstTurnTools(): List<FishTool> = currentTools().filterNot { tool ->
        PluginAgentTools.isBuildTool(tool.name)
    }

    /**
     * 造插件专用 loop
     *
     * 和日常对话 loop 只有三处不同：上下文只聚焦任务本身（不带人格和用户画像）、
     * 工具是全套工作区工具、除了 report_to_user 之外都不进聊天。
     * 用户点「让它做」直接进这里，不再靠模型自己调交接工具。
     *
     * 草稿没测过、没推过之前，report_to_user 会被闸门拒绝 —— 任务只能以「测过并推送」结束。
     */
    suspend fun runPluginBuild(task: String): BackgroundOutcome = withContext(Dispatchers.IO) {
        val config = aiConfigStore.config.value
        if (!config.isValid) {
            return@withContext BackgroundOutcome(emptyList(), emptyList(), "没有配置 AI")
        }
        val session = PluginBuildSession()
        val messages = mutableListOf(
            LlmMessage("system", PLUGIN_BUILD_PROMPT),
            LlmMessage("user", task)
        )
        BackgroundWorkLoop.run(
            model = LlmAgentTurnModel,
            config = config,
            messages = messages,
            toolsForRound = { backgroundTools(session) },
            isReadOnly = ::isReadOnlyTool,
            executeTool = { tools, call -> executeAgentTool(tools, call) },
            reportGate = { pluginAgentTools.reportBlocker(session) },
            onStage = {}
        )
    }

    /** 后台工作工具；report 由执行循环拦截。 */
    private suspend fun backgroundTools(session: PluginBuildSession): List<FishTool> =
        currentTools(session) + FishToolkit.reportToUserTool()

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

        val session = PluginBuildSession()
        val promptTools = currentTools(session)
        val pluginContext = pluginAgentTools.contextFor(userPrompt)

        val messages = mutableListOf<LlmMessage>()
        messages += LlmMessage("system", buildSystemPrompt(systemPrompt, extraContext, pluginContext, promptTools))
        messages += LlmMessage("user", userPrompt)

        var chosenMood: String? = null
        var rounds = 0
        var idleRounds = 0
        var forceClosing = false
        var finalText = ""
        // 同一个调用不重复执行：模型偶尔会把刚做过的查询再发一遍，
        // 不拦的话它会在原地打转，永远给不出正文。
        val seenCalls = mutableSetOf<String>()

        // 轮数有硬上限：到点 / 一直只读不开口，都强制走一次「不给工具」的收尾。
        while (true) {
            if (rounds >= MAX_ROUNDS) {
                forceClosing = true
                break
            }
            rounds++
            // 每轮重建：这一轮里刚装的插件，下一轮就该有它的工具
            val tools = currentTools(session)
            val turn = LlmClient.chatOnceWithTools(config, messages, tools)

            when (turn) {
                is LlmTurn.Text -> {
                    finalText = turn.content
                    break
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
                    var produced = false
                    turn.calls.forEach { call ->
                        if (!seenCalls.add(call.name + "|" + FishToolkit.canonicalArgs(call.arguments))) {
                            messages += LlmMessage(
                                role = "tool",
                                content = "（这个刚做过，结果在上面的消息里，不用重复做）",
                                toolCallId = call.id
                            )
                            return@forEach
                        }

                        val tool = tools.firstOrNull { it.name == call.name }
                        val result = if (tool == null) {
                            "没有这个工具。"
                        } else {
                            runCatching { tool.executor(call.arguments) }
                                .getOrElse { "工具执行失败: ${it.message}" }
                        }

                        // set_mood 的参数就是状态词 —— 记下来，显示到状态胶囊
                        if (call.name == FishToolkit.TOOL_SET_MOOD) {
                            val mood = FishToolkit.stringArg(call.arguments, "mood").trim()
                            if (MoodStore.isAcceptableMood(mood)) {
                                chosenMood = mood
                                // 落盘 —— 首页胶囊读的就是它
                                moodStore.set(mood)
                            }
                        }
                        if (!isReadOnlyTool(call)) produced = true

                        messages += LlmMessage(
                            role = "tool",
                            content = clipToolResult(result),
                            toolCallId = call.id
                        )
                    }
                    idleRounds = if (produced) 0 else idleRounds + 1
                    if (idleRounds >= MAX_IDLE_ROUNDS) {
                        forceClosing = true
                        break
                    }
                }
            }
        }

        // 收尾：这回不给工具，它只能说话 —— 不让「一直在查」变成永远沉默。
        if (forceClosing && finalText.isBlank()) {
            finalText = runCatching {
                when (val closing = LlmClient.chatOnceWithTools(
                    config,
                    messages + LlmMessage("user", "（系统）现在直接回复对方一句自然的话，不要再调用工具。"),
                    emptyList()
                )) {
                    is LlmTurn.Text -> closing.content
                    is LlmTurn.ToolCalls -> ""
                }
            }.getOrElse {
                android.util.Log.w("FishAgent", "收尾那一轮失败：${it.message}")
                ""
            }
        }

        AgentResult(finalText, chosenMood, null)
    }

    /** 第一轮：人格与记忆已由 FishBrain 放进 extraContext，这里直接生成用户可见回答。 */
    suspend fun runFirstTurn(
        userPrompt: String,
        extraContext: String,
        configOverride: AiConfig?,
        imageBase64: String?,
        imageMime: String,
        onChunk: (String) -> Unit,
        onReset: () -> Unit = {},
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
            onReset = onReset,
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
            val mood = FishToolkit.stringArg(call.arguments, "mood").trim()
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
     * 首轮 / 后台工作轮的 system prompt
     *
     * 刻意不挂人格、记忆、用户画像、世界感知 —— 那些只属于对话层。
     * 这里只需要：任务、工具、现在几点。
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
            append("不得因为看到熬夜、待办等其它线索就临时换题。对方确认之后才动手写。")
            append("\n\n【本轮边界】")
            if (firstTurn) {
                append("这是第一轮，直接输出对方能看到的自然回复。")
                append("普通问候、闲聊和不需要事实的问题，直接回答后结束，不要为了做事而调工具。")
                append("需要真实数据时只调用只读工具，查完直接回答。")
                append("要造新插件或改现有插件：这一轮只能 plugin.propose 提个提案，等对方点「让它做」，")
                append("之后会在后台 loop 里真正动手 —— 本轮工具表里没有草稿工具。")
                append("提案和回复写在同一轮：先写好要对对方说的话，再调 plugin.propose，本轮就结束。")
            } else {
                append("这是后台工作轮，你的正文和工具过程不会显示给对方。")
                append("按任务把事情做完；无需汇报时直接结束，不要为了收尾而写总结。")
                append("只有结果值得追加一条聊天消息时才调用 report_to_user；")
                append("首轮已经说过的内容、set_mood 等隐藏状态更新和重复结果不要汇报。")
            }
        }
    }

    /** 纯查询工具：重复调用不产生新信息，收敛检测据此判断 */
    private fun isReadOnlyTool(call: ToolCall): Boolean = when (call.name) {
        FishToolkit.TOOL_TODAY_FOCUS,
        FishToolkit.TOOL_APP_USAGE,
        FishToolkit.TOOL_MEAL_STATUS,
        FishToolkit.TOOL_TODO_STATUS,
        FishToolkit.TOOL_CHAT_HISTORY,
        FishToolkit.TOOL_WORK_HISTORY,
        FishToolkit.TOOL_CONTEXT_WIKI,
        FishToolkit.TOOL_TIMER_LIST,
        FishToolkit.TOOL_CYCLE_STATUS,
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
