package com.mobius.agent.ai

import com.mobius.agent.data.PersonaCardStore
import com.mobius.agent.data.PersonaProfile
import com.mobius.agent.data.local.dao.ChatConversationDao
import com.mobius.agent.data.local.dao.ChatDao
import com.mobius.agent.data.local.dao.FishStateDao
import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.data.local.entity.FishStateEntity
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.util.FocusSessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 大肥鱼大脑
 *
 * 把「人格卡 + 世界感知 + 对话历史 + 当前状态」组装成一次 AI 调用。
 * 这是大肥鱼所有对外表达的统一出口 —— 无论是用户主动聊天，
 * 还是它自己掷骰触发的主动行为，走的都是这里。
 */
@Singleton
class FishBrain @Inject constructor(
    private val aiConfigStore: AiConfigStore,
    private val personaCardStore: PersonaCardStore,
    private val chatDao: ChatDao,
    private val fishStateDao: FishStateDao,
    private val fishRepository: FishRepository,
    private val statsRepository: StatsRepositoryImpl,
    private val travelJournalDao: TravelJournalDao,
    private val worldContextProvider: WorldContextProvider,
    private val memoryEngine: MemoryEngine,
    private val fishAgent: FishAgent,
    private val conversationManager: ConversationManager,
    private val conversationDao: ChatConversationDao,
    private val userProfileRepository: com.mobius.agent.data.repository.UserProfileRepository,
    private val workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao
) {

    companion object {
        /** 上下文窗口包含的最近消息条数 */
    const val CONTEXT_WINDOW = 20

        const val ROLE_USER = "USER"
        const val ROLE_FISH = "FISH"
        const val ROLE_PROACTIVE = "PROACTIVE"
        const val ROLE_SYSTEM = "SYSTEM"

        /** 成块的思考内容（部分推理模型会漏出来） */
        private val thinkingBlockRegex = Regex(
            "<\\s*/?\\s*(think|thinking|thought|reasoning|analysis)\\s*>",
            RegexOption.IGNORE_CASE
        )

        /** 整行的元信息（提示词标题、系统提示之类） */
        private val metaLineRegex = Regex(
            "^[【\\[（(]?\\s*(系统提示|系统消息|系统指令|提示词|指令|思考过程|思维链|推理过程|" +
                "内部提示|人设说明|角色设定|上下文)\\s*[】\\]）)]?\\s*[:：].*$",
            RegexOption.IGNORE_CASE
        )

        /** markdown 粗体标记 */
        private val boldMarkRegex = Regex("\\*\\*")

        /** 角色前缀 */
        private val rolePrefixRegex = Regex(
            "^(assistant|ai|助手)\\s*[:：]\\s*",
            RegexOption.IGNORE_CASE
        )

    }

    /**
     * 当前生效的人格
     *
     * = 当前底稿（内置卡 / 自定义卡）+ 覆盖层。
     *
     * 底稿随好感度自动切（内置包），用户也可主动切到自定义卡；
     * 覆盖层是用户对当前卡的改动，跨档时继续叠在新底稿上 —— 改动被继承。
     */
    suspend fun getPersona(): PersonaProfile {
        val affinity = currentAffinity()
        // 跨档了 → 强制切回内置卡（覆盖层保留）
        personaCardStore.onAffinityChanged(affinity)
        val state = personaCardStore.state()
        val base = personaCardStore.resolveBase(affinity)
        val content = personaCardStore.resolve(base, state)
        // 称呼只有「关于我」一个编辑入口；人格状态里那一列是旧字段，
        // 跟着真源走，别让它留着一个过期称呼。
        val nickname = userProfileRepository.get()?.nickname?.trim().orEmpty()
        val userAlias = nickname.ifBlank { "老大" }
        if (state.userAlias != userAlias) personaCardStore.saveUserAlias(userAlias)
        return PersonaProfile(
            // 名字的真源是当前激活的大肥鱼，不是人格状态行
            name = fishRepository.getUserFish()?.name ?: "大肥鱼",
            identity = content.identity,
            traits = content.traits,
            speechStyle = content.speechStyle,
            catchphrases = content.catchphrases,
            backstory = content.backstory,
            taboos = content.taboos,
            userAlias = userAlias,
            proactiveMotivation = content.proactiveMotivation,
            temperature = content.temperature
        )
    }

    /**
     * 「关于我」里那几行，拼进世界感知
     *
     * 只放用户主动填的、愿意让 agent 知道的事；没填就不出现。
     */
    private suspend fun profileContext(): String {
        val profile = userProfileRepository.get() ?: return ""
        val lines = buildList {
            profile.nickname?.takeIf { it.isNotBlank() }?.let {
                add("对方现在的称呼是「$it」。对话历史里出现过的其他称呼都是旧称，已经过期，不要再用。")
            }
            profile.aboutMe?.takeIf { it.isNotBlank() }?.let {
                add("对方的自我介绍：$it")
            }
            profile.city.takeIf { it.isNotBlank() }?.let {
                add("对方所在城市：$it。")
            }
            if (profile.birthdayMonth != null && profile.birthdayDay != null) {
                add("对方生日：${profile.birthdayMonth} 月 ${profile.birthdayDay} 日。")
            }
        }
        if (lines.isEmpty()) return ""
        return "【关于对方】\n" + lines.joinToString("\n")
    }

    /** 世界感知 + 「关于我」 */
    private suspend fun describeWorld(world: WorldContext, persona: PersonaProfile): String {
        val base = worldContextProvider.describe(world, persona.userAlias)
        val profile = profileContext()
        return if (profile.isBlank()) base else "$base\n\n$profile"
    }

    /**
     * 观察当前会话的聊天记录
     *
     * 只看**当前会话** —— 归档掉的旧对话不会混进来，
     * 但它们的内容已经压进交接笔记，会在上下文里出现。
     */
    fun observeMessages(): Flow<List<ChatMessageEntity>> =
        conversationManager.currentId.flatMapLatest { id ->
            chatDao.observeVisibleByConversation(id)
        }

    /** 当前大肥鱼的名字（用户起的），没有则用默认名 */
    suspend fun currentFishName(): String =
        fishRepository.getUserFish()?.name ?: "大肥鱼"

    /** 观察状态 */
    fun observeState(): Flow<FishStateEntity?> = fishStateDao.observe()

    /** 获取状态，没有则初始化 */
    suspend fun getState(): FishStateEntity {
        fishStateDao.get()?.let { return it }
        val initial = FishStateEntity()
        fishStateDao.upsert(initial)
        return initial
    }

    /**
     * 发送一条用户消息并接收大肥鱼回复
     *
     * 两段式：
     * 1. **核心会话（行动层）**：不注入人格、记忆、画像，只拿工具把事做完；
     * 2. **对话层**：行动层调用 reply_to_user 后，才注入人格卡等上下文，
     *    把事实要点写成用户看到的那条消息。
     *
     * 聊天页只会收到第二段的文本；工具调用和自检数字落在 agent_work_logs。
     *
     * @param userInput 用户输入
     * @param onChunk 对话层增量文本回调
     * @param imageBase64 用户随消息发来的图片（base64，不含前缀）；为空表示纯文字
     * @param imageMime 图片 MIME
     * @param imageLocalPath 图片在本地保存的路径（只用于落库展示，不给模型）
     * @param onWorkingChanged 行动层是否正在执行工具（聊天页据此显示「大肥鱼工作中」）
     * @param recordInChat 是否把当前输入写为真实用户消息；按钮的后台动作传 false
     * @return 大肥鱼的完整回复
     */
    suspend fun chat(
        userInput: String,
        onChunk: (String) -> Unit,
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        imageLocalPath: String? = null,
        onWorkingChanged: (Boolean) -> Unit = {},
        onFirstReply: (String) -> Unit = {},
        recordInChat: Boolean = true
    ): String {
        // 0. 确定当前会话（没有就建一个）
        val conversationId = conversationManager.ensureCurrent()

        // 1. 真实用户消息才进对话历史。按钮确认等内部动作仍交给 agent，
        //    但不伪造一条用户气泡，也不改会话标题、不触发上下文压缩。
        if (recordInChat) {
            chatDao.insert(
                ChatMessageEntity(
                    role = ROLE_USER,
                    content = userInput,
                    kind = "CHAT",
                    imageUri = imageLocalPath,
                    conversationId = conversationId
                )
            )
            // 第一句话当会话标题 —— 归档列表里一眼能认出是哪一段
            conversationManager.ensureTitle(conversationId, userInput)
            // 上下文压缩：这段对话太长时，把早期内容压进摘要，
            // 原文不再进上下文窗口 —— 上下文长度因此有界。
            conversationManager.compactIfNeeded(conversationId)
        }

        // 2. 人格与用户画像只在对话层注入；实时世界状态和记忆同时供行动层决策。
        val persona = getPersona()
        // 温度由人格卡决定 —— 每张卡（内置 6 张 + 自定义）的表达力就该不同。
        val config = configWithPersona(aiConfigStore.config.value, persona)
        require(config.isValid) { "尚未配置 AI API" }

        val world = buildWorldContext()
        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry,
            isSleeping = world.isSleeping
        )

        // 本轮用户话里的新记忆先保存，让紧接着的行动层也能使用。
        if (recordInChat) {
            memoryEngine.extractMemories(userInput).forEach { memory ->
                memoryEngine.remember(memory.copy(conversationId = conversationId))
            }
        }
        val memories = memoryEngine.selectForInjection(userInput, FocusNarrative.recallQuery(world))
        val memoryContext = memoryEngine.renderForPrompt(memories)
        val factualWorldContext = buildActionWorldContext(world)
        val handoff = conversationManager.handoffNote()
        val ownSummary = conversationManager.currentSummary()
        val history = buildHistory()
        val historyWithoutCurrent = history.toMutableList().apply {
            val index = indexOfLast { it.role == "user" && it.content == userInput }
            if (index >= 0) removeAt(index)
        }

        // 3. 首轮固定加载人格、画像、相关记忆、摘要和最近对话；
        //    不注入工作日志全文，也不注入完整插件规范。
        val firstTurnContext = buildFirstTurnContext(
            persona = persona,
            world = world,
            mood = mood,
            memoryContext = memoryContext,
            handoff = handoff,
            ownSummary = ownSummary,
            history = historyWithoutCurrent
        )

        // 4. 第一轮直接回应用户；只读查询可以在这一轮完成。
        val first = fishAgent.runFirstTurn(
            userPrompt = userInput.ifBlank { "看看这张图" },
            extraContext = firstTurnContext,
            configOverride = config,
            imageBase64 = imageBase64,
            imageMime = imageMime,
            onChunk = { delta -> onChunk(sanitizeChunk(delta)) },
            onStage = { stage -> onWorkingChanged(stage == AgentStage.WORKING) }
        )
        if (!first.error.isNullOrBlank() && first.visibleText.isBlank()) {
            throw AiException(first.error)
        }

        val reply = persistVisibleReply(
            raw = first.visibleText,
            conversationId = conversationId,
            kind = "CHAT"
        )
        if (first.backgroundTask != null && reply.isBlank()) {
            // 清洗后没有任何可见文字（例如只剩表情标记）时，不得静默开始写操作。
            throw AiException("首轮没有可见回应，未启动后台任务")
        }
        // 先让调用方结束首轮等待，再进入可能很长的后台 loop。
        onFirstReply(reply)

        if (first.backgroundTask != null) {
            // 首条回复已经落库后才启动后台；调用方可以单独等待这个 deferred，
            // 而 UI 在 firstReply 完成时就结束“等待回复”状态。
            AgentWorkState.start(conversationId)
            onWorkingChanged(true)
            try {
                val background = fishAgent.runBackgroundWork(
                    task = first.backgroundTask,
                    extraContext = buildBackgroundContext(
                        conversationId = conversationId,
                        ownSummary = ownSummary,
                        handoff = handoff,
                        memoryContext = memoryContext,
                        worldContext = factualWorldContext
                    ),
                    configOverride = config,
                    onStage = { stage -> onWorkingChanged(stage == AgentStage.WORKING) }
                )
                if (background.steps.isNotEmpty() || background.reports.isNotEmpty()) {
                    saveWorkLog(
                        conversationId = conversationId,
                        userRequest = userInput,
                        summary = background.reports.joinToString("\n")
                            .ifBlank { "后台任务已结束，无需额外汇报。" },
                        steps = first.steps + background.steps
                    )
                }
                background.reports.forEach { report ->
                    persistVisibleReply(report, conversationId, "REPORT")
                }
            } finally {
                AgentWorkState.finish(conversationId)
                onWorkingChanged(false)
            }
        } else if (first.steps.isNotEmpty()) {
            saveWorkLog(
                conversationId = conversationId,
                userRequest = userInput,
                summary = "首轮只读查询",
                steps = first.steps
            )
            onWorkingChanged(false)
        }

        return reply
    }

    /** 保存一条真正对用户可见的回复；空文本绝不伪造消息。 */
    private suspend fun persistVisibleReply(
        raw: String,
        conversationId: Long,
        kind: String
    ): String {
        val cleaned = sanitizeReply(raw)
        if (cleaned.isBlank()) return ""
        val parsed = StickerMarker.parse(cleaned)
        if (parsed.text.isBlank()) return ""
        chatDao.insert(
            ChatMessageEntity(
                role = ROLE_FISH,
                content = parsed.text,
                kind = kind,
                action = parsed.stickerId,
                conversationId = conversationId
            )
        )
        return parsed.text
    }

    private suspend fun saveWorkLog(
        conversationId: Long,
        userRequest: String,
        summary: String,
        steps: List<WorkStep>
    ) {
        runCatching {
            workLogDao.insert(
                com.mobius.agent.data.local.entity.AgentWorkLogEntity(
                    conversationId = conversationId,
                    userRequest = userRequest,
                    summary = summary.take(2_000),
                    traceJson = serializeSteps(steps),
                    createdAt = System.currentTimeMillis()
                )
            )
        }.onFailure {
            android.util.Log.w("FishBrain", "工作记录落库失败：${it.message}")
        }
    }

    /** 行动决策需要的事实快照；不带人格措辞和用户画像。 */
    private fun buildActionWorldContext(world: WorldContext): String = buildString {
        appendLine("【当前精确时间】")
        appendLine(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss EEEE", java.util.Locale.CHINA).format(java.util.Date()))
        appendLine("时区：${java.util.TimeZone.getDefault().id}")
        appendLine("【实时世界状态】")
        appendLine("今日专注 ${world.todayFocusMillis / 60_000} 分钟 / ${world.todaySessionCount} 段；当前正在专注：${world.isFocusing}")
        if (world.isFocusing) appendLine("本轮已专注 ${world.currentFocusMillis / 60_000} 分钟")
        appendLine("今日手机前台使用 ${world.totalScreenTime / 60_000} 分钟；饱腹度 ${world.satiety}/100；饥饿：${world.isHungry}")
        if (world.appUsage.isNotEmpty()) {
            appendLine("最近使用：" + world.appUsage.take(5).joinToString("、") {
                "${it.appName} ${it.durationMillis / 60_000} 分钟"
            })
        }
        if (!world.travelDestination.isNullOrBlank()) {
            appendLine("最近旅行：${world.travelDestination}，心情 ${world.travelMood.orEmpty()}")
        }
    }.trim()

    /**
     * 行动层上下文：对话事实、记忆、实时世界状态和之前的工作。
     * 人格卡与用户画像仍只在对话层注入。
     */
    private suspend fun buildCoreExtraContext(
        history: List<LlmMessage>,
        ownSummary: String,
        handoff: String,
        memoryContext: String,
        worldContext: String
    ): String {
        // 本轮用户消息已作为 userPrompt 单独发送；这里只放之前的事实。
        // 工作日志不默认注入，需要时由 agent 通过显式检索工具读取。
        val previous = history.takeLast(10)
        return buildString {
            appendLine(worldContext)
            appendLine()
            if (memoryContext.isNotBlank()) {
                appendLine(memoryContext.take(1_000))
                appendLine()
            }
            if (handoff.isNotBlank()) {
                appendLine("【跨会话记忆索引】")
                appendLine(handoff.take(2_400))
                appendLine()
            }
            if (ownSummary.isNotBlank()) {
                appendLine("【当前会话早期摘要】")
                appendLine(ownSummary.take(1_800))
                appendLine()
            }
            if (previous.isNotEmpty()) {
                appendLine("【最近对话（仅供理解上下文，不要照抄语气）】")
                previous.forEach { msg ->
                    val who = if (msg.role == "user") "对方" else "之前说过"
                    appendLine("$who：${msg.content.take(160)}")
                }
            }
        }.trim()
    }

    /** 首轮直接对话上下文：人格、画像、记忆、摘要和最近历史一次加载。 */
    private suspend fun buildFirstTurnContext(
        persona: PersonaProfile,
        world: WorldContext,
        mood: FishMood,
        memoryContext: String,
        handoff: String,
        ownSummary: String,
        history: List<LlmMessage>
    ): String = buildString {
        append(PersonaPromptBuilder.build(persona, describeWorld(world, persona), memoryContext))
        appendLine()
        if (handoff.isNotBlank()) {
            appendLine("【旧会话记忆索引（需要原文时用 chat_history 检索）】")
            appendLine(handoff)
            appendLine()
        }
        if (ownSummary.isNotBlank()) {
            appendLine("【这段对话前面聊到哪了】")
            appendLine(ownSummary)
            appendLine()
        }
        appendLine("【你现在的状态】")
        appendLine(mood.description)
        appendLine(mood.actionHint)
        appendLine()
        appendLine("【最近对话】")
        history.takeLast(CONTEXT_WINDOW).forEach { message ->
            val role = if (message.role == "user") "对方" else "你之前说"
            appendLine("$role：${message.content.take(1_000)}")
        }
        appendLine()
        appendLine("【表达】直接回复对方，1~3 句为宜；需要配图时按人格与表情清单选择，")
        appendLine("在正文最后另起一行写 [表情:id]，不必每次配图，也不要复述历史。")
        appendLine(StickerCatalog.catalogForPrompt())
    }

    /** 后台只保留任务事实和必要摘要，不加载完整聊天历史或工作日志。 */
    private fun buildBackgroundContext(
        conversationId: Long,
        ownSummary: String,
        handoff: String,
        memoryContext: String,
        worldContext: String
    ): String = buildString {
        appendLine(worldContext)
        if (ownSummary.isNotBlank()) appendLine("【会话摘要】$ownSummary")
        if (handoff.isNotBlank()) appendLine("【旧会话索引】${handoff.take(1_600)}")
        if (memoryContext.isNotBlank()) appendLine(memoryContext.take(800))
        appendLine("当前会话 id=$conversationId。内部执行过程写入工作日志，不进入聊天上下文。")
    }

    /**
     * 旧版对话层 prompt 构造器，仅保留给尚未迁移的主动/事件链路。
     */
    private suspend fun buildDialogSystemPrompt(
        persona: PersonaProfile,
        world: WorldContext,
        mood: FishMood,
        memoryContext: String,
        handoff: String,
        ownSummary: String,
        workSummary: String
    ): String = buildString {
        append(PersonaPromptBuilder.build(persona, describeWorld(world, persona), memoryContext))
        appendLine()
        // 交接笔记：上一段对话压成几百字塞进来 ——
        // 「开新对话但记忆连贯」靠的就是这一段。
        if (handoff.isNotBlank()) {
            appendLine("【旧会话记忆索引（可按需用 chat_history 查原文）】")
            appendLine(handoff)
            appendLine("这是你自己的记忆，接着往下聊就行，别复述它。")
            appendLine()
        }
        // 当前这段对话的压缩摘要 —— 长对话早期内容被压成了它。
        if (ownSummary.isNotBlank()) {
            appendLine("【这段对话前面聊到哪了】")
            appendLine(ownSummary)
            appendLine()
        }
        // 作息：像人一样，凌晨被叫醒和被早上叫醒，反应不一样
        val now = System.currentTimeMillis()
        if (SleepWindow.isSleeping(now)) {
            appendLine("【现在是你的睡觉时间】")
            appendLine("你本来已经睡了，被对方发消息叫醒。先关心一句「怎么还没睡」，提醒对方早点休息。")
            appendLine("不要长篇大论，也不要立刻进入正题，除非对方明显有急事。")
            appendLine()
        } else if (SleepWindow.isMorning(now)) {
            appendLine("【你刚睡醒】")
            appendLine("现在是早上，你刚起床，可以带一点刚醒的迷糊和精气神；如果对方在，就自然打个招呼。")
            appendLine()
        }
        appendLine("【你现在的状态】")
        appendLine(mood.description)
        appendLine(mood.actionHint)
        appendLine()

        // 好奇但不查户口：它是在认识一个人，不是在做用户调研
        appendLine("【关于 ${persona.userAlias}】")
        appendLine("你可以在合适的时候好奇地问一句 ${persona.userAlias} 是个什么样的人、喜欢什么、最近在忙什么，但别像查户口，一次只问一件。")
        appendLine()

        // 行动层刚刚做的事 —— 只让对话层理解，不要求复述
        appendLine("【行动层移交的唯一事实（不是新的用户请求）】")
        appendLine(workSummary.ifBlank { "没有执行额外操作。" })
        appendLine("只能依据这份事实和当前用户原话组织回复，不得新增另一个插件、另一项任务或另一个结论。")
        appendLine("如果事实是已提出某个提案，就只介绍这个提案，不能把别的想法说成已做。")
        appendLine()
        appendLine("【这次回复的要求】")
        appendLine("现在用你自己的口吻，把结果告诉对方：")
        appendLine("· 只说对方需要知道的：做成了什么 / 失败了什么 / 需要他做什么。")
        appendLine("· 不要提工具名、插件 id、版本号、自检数字、dp、px、溢出、点击区这些技术细节；除非对方明确问了。")
        appendLine("· 不要汇报过程，不要说「我调用了」「我检查了」。")
        appendLine("· 1~3 句，像聊天软件里随手打字；语气按你的人格来。")
        appendLine("· 如果失败了，不要掩饰，用你的方式说清楚。")
        appendLine()

        // 表情包清单：模型按语境挑一张，不是关键词猜
        appendLine("【你可以用的表情包】")
        appendLine(StickerCatalog.catalogForPrompt())
        appendLine("想用表情包时，在回复的最后另起一行写 [表情:表情包id]，")
        appendLine("id 只能从上面清单里选。")
        appendLine("**不是每次都要配图** —— 先想清楚这一句配哪张图最贴切；")
        appendLine("想不出合适的，或者这句话本来就不需要图，就只回文字，别硬凑一张。")
        appendLine("连续几轮都不发表情包很正常。")
        appendLine("历史消息里没有表情标记，只有正文 —— 不要模仿历史，")
        appendLine("要配图就自己按上面的清单选一张。")
    }.trim()

    /** 工作记录序列化：截断 HTML 等大字段，避免把整页源码塞进库 */
    private fun serializeSteps(steps: List<WorkStep>): String {
        val array = org.json.JSONArray()
        steps.take(40).forEach { step ->
            array.put(
                org.json.JSONObject()
                    .put("tool", step.tool)
                    .put("args", step.arguments.take(400))
                    .put("result", step.result.take(1200))
            )
        }
        return array.toString()
    }

    /**
     * 触发一次主动行为
     *
     * 与 [chat] 的区别：
     * - 不需要用户输入
     * - 用 proactive prompt，要求它「随手发一条消息」而不是「回答」
     * - 行为名会记录进消息的 action 字段，方便复盘
     *
     * @param action 行为类型
     * @param extraHint 额外上下文（如刚读到的一段书）
     * @param motive 开口的由头，决定注入的动机文案
     * @return 生成的消息，若未触发或失败返回 null
     */
    suspend fun runProactive(
        action: ProactiveAction,
        extraHint: String = "",
        motive: ProactiveMotive? = null
    ): ChatMessageEntity? {
        val persona = getPersona()
        val config = configWithPersona(aiConfigStore.config.value, persona)
        if (!config.isValid || !config.enabled) return null

        val world = buildWorldContext()
        val conversationId = conversationManager.ensureCurrent()

        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry,
            isSleeping = world.isSleeping
        )

        val hint = buildString {
            append(action.hint)
            appendLine()
            // 由头：让模型知道「为什么现在想说话」，避免输出通知腔
            motive?.let {
                appendLine(it.hint)
                appendLine()
            }
            append("【你现在的状态】")
            appendLine(mood.description)
            if (extraHint.isNotBlank()) {
                appendLine(extraHint)
            }
        }

        // 关键：触发文案必须以 user 角色追加，不能用 system/developer，
        // 否则会被端点静默丢弃，模型收不到「你要主动说话」的指令。
        return try {
            // 走 agent（有工具）而不是裸 chatOnce ——
            // 这样她能在同一次交互里自己查事实、自己定状态词。
            //
            // 触发文案是 user 角色（协议要求，见上面注释）。
            val result = fishAgent.run(
                systemPrompt = buildString {
                    append(
                        PersonaPromptBuilder.buildProactiveSystem(
                            persona,
                            describeWorld(world, persona),
                            memoryEngine.renderForPrompt(
                                memoryEngine.selectForInjection(FocusNarrative.recallQuery(world))
                            )
                        )
                    )
                    appendLine()
                    // 表情包也交给**她自己**选 ——
                    // 碎碎念同样不该每次都硬配一张图。
                    appendLine("【你可以用的表情包】")
                    appendLine(StickerCatalog.catalogForPrompt())
                    appendLine("想配图时，在最后另起一行写 [表情:表情包id]，id 只能从上面清单里选。")
                    appendLine("**这条消息本来就不需要图的话，就只回一句话** —— 不要为了配图硬凑。")
                    appendLine()
                    // 抛硬币命中 / timer 到点就是「这次该开口」的决定。
                    // 模型不再有沉默出口，只需把这句话说好。
                    appendLine("这次触发已经决定要开口，不要沉默，也不要调用其它结束工具；")
                    appendLine("直接留下一句符合当下心情的话，短一点、自然一点。")
                },
                userPrompt = PersonaPromptBuilder.buildProactiveTrigger(
                    hint,
                    mood,
                    motivation = persona.proactiveMotivation,
                    motive = motive
                ),
                extraContext = ""
            )

            persistProactiveMessage(result.text, conversationId)
        } catch (e: Exception) {
            android.util.Log.w("FishBrain", "主动消息生成失败，本轮不发送：${e.message}")
            null
        }
    }

    /** 把主动消息写进当前会话；空回复不入库，表情标记只负责配图。 */
    private suspend fun persistProactiveMessage(
        raw: String,
        conversationId: Long
    ): ChatMessageEntity? {
        if (raw.isBlank()) return null
        return runCatching {
            val parsed = StickerMarker.parse(raw)
            if (parsed.text.isBlank()) return@runCatching null
            val entity = ChatMessageEntity(
                role = ROLE_FISH,
                content = parsed.text,
                kind = "PROACTIVE",
                action = parsed.stickerId,
                conversationId = conversationId
            )
            chatDao.insert(entity)
            fishStateDao.markProactive()
            entity
        }.getOrNull()
    }

    /**
     * ④ 事件驱动的主动消息
     *
     * 两类来源共用一条路：
     * - `workspace`：用户在插件页面里自己动了手 → 让 agent 重新推理
     *   （改预测、挂 timer、改插件页面，并回应一句）；
     * - `feed`：用户投喂了大白饭 → 她开心地说两句。
     *
     * @param source `workspace` / `feed`
     * @param events 这一批里发生的事（`{event, payload}`）
     * @return 已写入会话的主动消息；数据库写入失败时返回 null
     */
    suspend fun runEventDriven(
        source: String,
        events: List<org.json.JSONObject>
    ): ChatMessageEntity? = when (source) {
        "feed" -> runFeedEvent(events)
        else -> runWorkspaceEvent(events)
    }

    /** 被投喂了：她满足地说一句，不长篇大论 */
    private suspend fun runFeedEvent(events: List<org.json.JSONObject>): ChatMessageEntity? {
        val food = events.firstOrNull()?.optJSONObject("payload")?.optString("food").orEmpty()
        return runProactive(
            action = ProactiveAction.CHAT,
            extraHint = buildString {
                append("【刚刚发生的事】对方投喂了你大白饭")
                if (food.isNotBlank()) append("（$food）")
                append("。")
                append("你要开心地说一句 —— 短、暖、像真的吃到东西了；")
                append("不要复述发生了什么，也不要写长段落，更不要沉默。")
            },
            motive = null
        )
    }

    /**
     * 工作区事件：用户在插件页面里自己动了手，让 agent 重新推理
     *
     * 这是「agent-native 插件」的核心：工作区是人和 agent 共用的，
     * 人写的每一条数据都是一次 event trigger —— agent 收到后可以重新推理、
     * 调整预测、给自己挂 timer、改插件的可视化，最后留下一句回应。
     *
     * @param events 这一批里用户做的操作（`{event, payload}`）
     * @return 已写入会话的主动消息；失败时返回 null
     */
    suspend fun runWorkspaceEvent(
        events: List<org.json.JSONObject>
    ): ChatMessageEntity? {
        val persona = getPersona()
        val config = configWithPersona(aiConfigStore.config.value, persona)
        if (!config.isValid || !config.enabled) return null

        val world = buildWorldContext()
        val conversationId = conversationManager.ensureCurrent()
        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry,
            isSleeping = world.isSleeping
        )

        val firstPayload = events.firstOrNull()?.optJSONObject("payload")
        val pluginId = firstPayload?.optString("pluginId").orEmpty()
        val pluginName = firstPayload?.optString("pluginName").orEmpty().ifBlank { pluginId }

        val facts = events.joinToString("\n") { entry ->
            val name = entry.optString("event")
            val payload = entry.optJSONObject("payload")
            val detail = payload?.optJSONObject("params")?.toString()
                ?: payload?.toString()
                ?: "{}"
            "- $name：$detail"
        }.ifBlank { "- （没有具体内容）" }

        val system = buildString {
            append(
                PersonaPromptBuilder.buildProactiveSystem(
                    persona,
                    describeWorld(world, persona),
                    memoryEngine.renderForPrompt(
                        memoryEngine.selectForInjection(FocusNarrative.recallQuery(world))
                    )
                )
            )
            appendLine()
            appendLine("【工作区刚刚发生的事】")
            appendLine("用户在插件「$pluginName」（$pluginId）里自己动手做了下面这些操作：")
            appendLine(facts)
            appendLine()
            appendLine("【你现在的状态】${mood.description}")
            appendLine()
            appendLine("你现在可以做这些（按需要，别全做）：")
            appendLine("1. 重新推理：数据变了之后，之前的结论、趋势、预测还成立吗？不成立就重新算。")
            appendLine("   涉及经期、体重、心情这类趋势时，先用 cycle_status 等只读工具查一遍真实数据再下结论。")
            appendLine("2. 挂 timer：想之后再看一眼，用 set_wakeup —— 可以挂多个，每个都有自己的名字和由头。")
            appendLine("3. 给对方排提醒：到点必须找他的事用 set_reminder。")
            appendLine("4. 改插件：数据长成了别的形状，就用 plugin.update 把页面改成更合适的可视化。")
            appendLine("5. 回应：最后留下一句简短的话。这次事件已经触发，不要沉默。")
            appendLine("如果这次变化跟她的身体或心情有关（比如经期、体重、没睡好），")
            appendLine("可以主动挂几个 timer 在关键时间点关心她 —— 提前一天、到点当天、结束后回访，")
            appendLine("各挂一个，比只说一句更有用；也用 set_reminder 给她留一条到点的提醒。")
            appendLine("不要复述对方做了什么，也不要说「我看到你…」。")
            appendLine()
            appendLine("【你可以用的表情包】")
            appendLine(StickerCatalog.catalogForPrompt())
            appendLine("想配图时，在最后另起一行写 [表情:表情包id]，id 只能从上面清单里选。")
            appendLine("**这条消息本来就不需要图的话，就只回一句话** —— 不要为了配图硬凑。")
        }

        return try {
            val result = fishAgent.run(
                systemPrompt = system,
                userPrompt = "（工作区事件）$pluginName 有新的用户操作",
                extraContext = ""
            )
            persistProactiveMessage(result.text, conversationId)
        } catch (e: Exception) {
            android.util.Log.w("FishBrain", "工作区事件推理失败，本轮不发送：${e.message}")
            null
        }
    }

    /**
     * 发送一条系统事件消息（不请求 AI，仅作为上下文记录）
     *
     * 用于「专注结束」「投喂完成」「被拦截应用」这类事件：
     * 它们不产生气泡，但会在后续对话中成为大肥鱼的话题来源。
     */
    suspend fun pushEvent(content: String, kind: String) {
        chatDao.insert(
            ChatMessageEntity(
                role = ROLE_SYSTEM,
                content = content,
                kind = kind,
                conversationId = conversationManager.ensureCurrent()
            )
        )
    }

    /**
     * 以她的口吻说一句「事件提醒」
     *
     * 和随机主动唤醒共用同一套人格与状态，但触发文案不同：
     * 这里必须围绕那件**具体的事**说，不能自由发挥。
     *
     * @return 生成的话；没配 AI 时返回 null（调用方走规则文案）
     */
    suspend fun speakForEvent(eventTitle: String, hint: String): String? {
        val persona = getPersona()
        val config = configWithPersona(aiConfigStore.config.value, persona)
        if (!config.isValid || !config.enabled) return null

        val world = buildWorldContext()
        val system = buildString {
            append(
                PersonaPromptBuilder.buildProactiveSystem(
                    persona,
                    describeWorld(world, persona),
                    ""
                )
            )
            appendLine()
            append("【这件事的上下文】")
            append(hint)
        }

        val raw = fishAgent.run(
            systemPrompt = system,
            userPrompt = "现在是提醒时间：$eventTitle"
        ).text
        return raw.trim().takeIf { it.isNotBlank() }
    }

    /** 把一句已经生成好的话作为她的消息写进聊天（静默事件用） */
    suspend fun pushAssistantMessage(content: String, kind: String) {
        if (content.isBlank()) return
        chatDao.insert(
            ChatMessageEntity(
                role = ROLE_FISH,
                content = content,
                kind = kind,
                conversationId = conversationManager.ensureCurrent()
            )
        )
    }

    /** 更新一条消息的原始正文（提案卡片状态等），不新增对话。 */
    suspend fun updateMessageContent(messageId: Long, content: String) {
        if (messageId <= 0L || content.isBlank()) return
        chatDao.updateContent(messageId, content)
    }

    /**
     * 把人格卡的温度覆盖进请求配置
     *
     * 每张人格卡各自带一个温度，
     * 原代码只发 AI 设置里的全局温度，人格卡的温度从没进过请求 ——
     * 结果多档人格除了措辞不同，模型的行为一模一样，切档等于白切。
     *
     * 温度越高越发散：放得开的卡 0.95（放得开）、收着点的 0.9、稳的 0.85。
     *
     * @param config AI 设置里的基础配置
     * @param persona 当前人格卡
     */
    private fun configWithPersona(config: AiConfig, persona: PersonaProfile): AiConfig {
        if (persona.temperature <= 0f) return config
        return config.copy(temperature = persona.temperature)
    }

    /** 清空对话记录 */
    suspend fun clearChat() {
        chatDao.clearAll()
        workLogDao.clearAll()
    }

    /**
     * 开启新对话
     *
     * 旧对话归档（不删），压一张交接笔记给下一段用。
     * 记忆是连贯的 —— 她还记得刚才聊过什么。
     */
    suspend fun startNewConversation(): Long = conversationManager.startNew()

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    suspend fun deleteConversation(id: Long): Long = conversationManager.delete(id)

    /** 切回某段对话 */
    suspend fun switchConversation(id: Long) = conversationManager.switchTo(id)

    /** 当前会话 id */
    val currentConversationId get() = conversationManager.currentId

    /** 全部会话（用户翻旧对话、删掉不要的） */
    fun observeConversations() = conversationManager.observeConversations()

    /**
     * 构建历史消息列表
     *
     * **只取当前会话的** —— 归档掉的旧对话不进来（它们压成了交接笔记）。
     * SYSTEM 角色的消息会被转成 user 角色的上下文描述，
     * 因为 OpenAI 兼容端点通常不接受连续多条 system 消息。
     */
    private suspend fun buildHistory(): List<LlmMessage> {
        val conversationId = conversationManager.ensureCurrent()
        // 压缩水位之后的消息才进窗口 —— 更早的原文已经被摘要吃掉了，
        // 再喂一遍就是重复 + 上下文过载。
        val watermark = conversationDao.getById(conversationId)?.compactedUpToId ?: 0L
        val recent = chatDao.getRecentByConversation(
            conversationId = conversationId,
            afterId = watermark,
            limit = CONTEXT_WINDOW
        ).reversed()
        return recent.mapNotNull { msg ->
            // 卡片标记和超长正文不进入模型历史；真实对话正文仍保留。
            val content = msg.content
                .replace(Regex("⟦plugin-proposal:\\{.*?\\}⟧", RegexOption.DOT_MATCHES_ALL), "")
                .take(2_000)
            when (msg.role) {
                ROLE_USER -> LlmMessage("user", content)
                ROLE_FISH -> LlmMessage("assistant", content)
                // 系统事件转成 user 角色的「刚刚发生的事」。
                // 注意用词：写「系统提示」模型会把这四个字原样吐回给用户，
                // 换成生活化的说法，它就当成一件事去接话。
                ROLE_SYSTEM -> if (content.isBlank()) null else {
                    LlmMessage("user", "（刚刚发生：$content）")
                }
                else -> null
            }
        }
    }

    /**
     * 清洗大肥鱼的回复
     *
     * 模型偶尔会把思考过程、提示词标题、角色前缀漏出来。
     * 这些是给用户看的气泡里不该出现的东西，直接抹掉。
     */
    private fun sanitizeReply(raw: String): String {
        if (raw.isBlank()) return raw
        return raw
            .replace(thinkingBlockRegex, "")
            .split('\n')
            .map { it.trim().replace(boldMarkRegex, "").replace(rolePrefixRegex, "") }
            .filterNot { it.isNotEmpty() && metaLineRegex.matches(it) }
            .joinToString("\n")
            .trim()
    }

    /**
     * 流式增量清洗
     *
     * 增量片段不能做 trim 之类的处理 —— 会把跨片段的空格吃掉，
     * 拼出来的句子就黏在一起了。这里只做「整块删除」，不动空白。
     */
    private fun sanitizeChunk(chunk: String): String {
        if (chunk.isEmpty()) return chunk
        val stripped = chunk.replace(thinkingBlockRegex, "")
        if (!stripped.contains('\n')) return stripped
        return stripped.split('\n')
            .filterNot { metaLineRegex.matches(it.trim()) }
            .joinToString("\n")
    }

    /**
     * 采集当前世界快照
     *
     * 除了总数，还要知道「今天分几段」「上一段多久」「刚是不是刚结束」，
     * 大肥鱼才能说出具体的话，而不是甩一个总时长。
     */
    suspend fun buildWorldContext(): WorldContext {
        val state = getState()
        val appUsage = worldContextProvider.collectAppUsage()
        val todayFocus = statsRepository.getTodayFocusDurationMillis()
        val currentFocus = FocusSessionState.accumulatedMillis
        val isFocusing = FocusSessionState.isActive || currentFocus > 0

        val todaySessions = statsRepository.getSessionsByDateRange(startOfDayMillis(), System.currentTimeMillis())
        val completed = todaySessions.filter { it.endTime != null && it.durationSeconds > 0 }
        val lastSession = completed.maxByOrNull { it.endTime ?: 0L }
        val lastFocusMillis = (lastSession?.durationSeconds ?: 0) * 1000L
        val justFinished = !isFocusing &&
            lastSession?.endTime != null &&
            System.currentTimeMillis() - (lastSession.endTime ?: 0L) <= FocusNarrative.JUST_FINISHED_WINDOW_MS

        // 最近一次旅行 —— 她记得自己去过哪、玩得开不开心
        val latestTrip = travelJournalDao.getLatest()

        return WorldContext(
            appUsage = appUsage,
            totalScreenTime = appUsage.sumOf { it.durationMillis },
            todayFocusMillis = todayFocus,
            currentFocusMillis = currentFocus,
            isFocusing = isFocusing,
            // 正在进行的那一段也算一段
            todaySessionCount = completed.size + if (isFocusing) 1 else 0,
            lastFocusMillis = lastFocusMillis,
            justFinishedFocus = justFinished,
            satiety = state.satiety,
            isHungry = FishStateEngine.isHungry(state, System.currentTimeMillis()),
            affinity = currentAffinity(),
            isSleeping = state.isSleeping,
            travelDestination = latestTrip?.destination,
            travelMood = latestTrip?.mood,
            visitedDestinations = travelJournalDao.getVisitedDestinations()
        )
    }

    /** 今天 0 点的时间戳 */
    private fun startOfDayMillis(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 当前好感度 */
    suspend fun currentAffinity(): Int {
        val fish = fishRepository.getUserFish() ?: return 0
        return fish.affinityLevel
    }
}
