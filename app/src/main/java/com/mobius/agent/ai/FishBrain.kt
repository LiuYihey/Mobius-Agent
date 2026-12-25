package com.mobius.agent.ai

import com.mobius.agent.data.PersonaCardStore
import com.mobius.agent.data.PersonaProfile
import com.mobius.agent.data.local.dao.ChatConversationDao
import com.mobius.agent.data.local.dao.ChatDao
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.dao.FishStateDao
import com.mobius.agent.data.local.dao.TravelJournalDao
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.data.local.entity.FishStateEntity
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.data.repository.TodoRepository
import com.mobius.agent.util.FocusSessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.sync.withLock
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
    private val workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao,
    private val moodStore: MoodStore,
    private val networkRetry: NetworkRetry,
    private val innerThoughtStore: InnerThoughtStore,
    private val todoRepository: TodoRepository,
    private val eventDao: EventDao
) {

    /** 造插件的进程级互斥锁：同一时刻只允许一轮 */
    private val buildMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * 图片 base64 缓存：key=文件路径，value=(文件修改时间, base64)。
     * 文件没变就不重复读盘 / 压缩 / 编码；最多缓存 40 张，超出按 LRU 淘汰。
     */
    private val imageBase64Cache =
        object : android.util.LruCache<String, Pair<Long, String>>(40) {}

    companion object {
        /** 上下文窗口包含的最近消息条数 */
    const val CONTEXT_WINDOW = 20

        /** 心里话最长几个字 —— 气泡最多两行，再长就撑破舞台了 */
        const val MAX_INNER_THOUGHT_LENGTH = 40

        /** 生成首页心里话时带入的最近聊天条数 */
        const val INNER_THOUGHT_CONTEXT_MESSAGES = 10

        const val ROLE_USER = "USER"
        const val ROLE_FISH = "FISH"
        const val ROLE_SYSTEM = "SYSTEM"

        /** 只发图时写进库的占位正文（聊天页不显示这一行文字） */
        const val IMAGE_PLACEHOLDER = "[图片]"

        /** 图片消息进模型历史时的说明文字（代替空正文） */
        const val IMAGE_HISTORY_NOTE = "（对方发来一张图片）"

        /**
         * 只有最近多少条消息内的用户图片才随历史重传 base64。
         * 更早的图片只保留文字说明，避免每轮都把陈年大图重新编码进请求。
         */
        const val IMAGE_RETRANSMIT_RECENT_MESSAGES = 10

        /** FISH 生图落库摘要的固定前缀，聊天页据此隐藏重复图注，历史 / 检索仍保留全文 */
        const val GENERATED_IMAGE_NOTE_PREFIX = "（生成的图片："

        /** 按文件扩展名推断历史图片的 MIME，不能一律当 jpeg 发 */
        fun imageMimeForPath(path: String?): String {
            val ext = path?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
        }

        /** 生图消息的库内摘要：让历史模型和 chat_history 检索知道这张图画了什么 */
        fun generatedImageNote(prompt: String): String =
            GENERATED_IMAGE_NOTE_PREFIX + prompt.trim().take(120) + "）"

        /**
         * 这张历史图片要不要在本轮重传 base64：
         * 只重传窗口尾部最近 [IMAGE_RETRANSMIT_RECENT_MESSAGES] 条内的图片。
         *
         * @param indexFromOldest 该消息在当前窗口里的下标（0 = 最旧）
         * @param messageCount 当前窗口消息总数
         */
        fun shouldRetransmitImage(indexFromOldest: Int, messageCount: Int): Boolean =
            indexFromOldest >= messageCount - IMAGE_RETRANSMIT_RECENT_MESSAGES

        /** 成块的思考内容（部分推理模型会漏出来） */
        private val thinkingBlockRegex = Regex(
            "<\\s*/?\\s*(think|thinking|thought|reasoning|analysis)\\s*>",
            RegexOption.IGNORE_CASE
        )

        /**
         * 整块思考内容：`<think>…</think>` 连内容一起删
         *
         * 只剥标签的话，推理模型的思考过程会整段进气泡。
         */
        private val thinkingContentRegex = Regex(
            "<\\s*(think|thinking|thought|reasoning|analysis)\\s*>[\\s\\S]*?" +
                "<\\s*/\\s*\\1\\s*>",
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

        /** 思考块的开标签（各种变体都要认，流式守卫不能只认 `<think>`） */
        private val thinkingOpenRegex = Regex(
            "<\\s*(think|thinking|thought|reasoning|analysis)\\s*>",
            RegexOption.IGNORE_CASE
        )

        /** 角色前缀 */
        private val rolePrefixRegex = Regex(
            "^(assistant|ai|助手)\\s*[:：]\\s*",
            RegexOption.IGNORE_CASE
        )

        /** 角色前缀的候选词：行首只打出这几个字时先憋住，别让它长成前缀后撤不回来 */
        private val ROLE_PREFIXES = listOf("assistant", "ai", "助手")

        /**
         * 元信息行的开头
         *
         * 还没写到冒号时也得憋住 —— 等它长成整行再删，前面已经吐出去的字就撤不回来了。
         */
        private val metaPrefixRegex = Regex(
            "^[【\\[（(]?\\s*(系统提示|系统消息|系统指令|提示词|指令|思考过程|思维链|推理过程|" +
                "内部提示|人设说明|角色设定|上下文)",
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
     * 手边的事：今天还没做完的待办 + 接下来已设的提醒/事件
     *
     * 主动醒来时不用每次先查一遍工具，也能一眼看到「还有什么没收尾、接下来可能
     * 需要什么」；对方聊天时同样能看到，顺便避免它问「你最近有什么事吗」。
     */
    private suspend fun ongoingContext(now: Long = System.currentTimeMillis()): String {
        val lines = mutableListOf<String>()
        val todos = runCatching { todoRepository.getToday() }.getOrDefault(emptyList())
        if (todos.isEmpty()) {
            lines += "今天待办：还没有。"
        } else {
            val undone = todos.filter { !it.done }
            val done = todos.size - undone.size
            val parts = buildList {
                if (undone.isNotEmpty()) {
                    add(
                        "还没做完 ${undone.size} 条（" +
                            undone.take(6).joinToString("、") { it.content.take(24) } + "）"
                    )
                }
                if (done > 0) add("已完成 $done 条")
            }
            lines += "今天待办：" + parts.joinToString("；")
        }
        val events = runCatching { eventDao.getAll() }.getOrDefault(emptyList())
            .filter { it.atMillis >= now - 60_000L }
            .sortedBy { it.atMillis }
            .take(6)
        if (events.isEmpty()) {
            lines += "接下来没有设好的提醒/事件。"
        } else {
            val format = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
            lines += "接下来已设的提醒/事件："
            events.forEach { event ->
                lines += "- ${format.format(java.util.Date(event.atMillis))}「${event.title}」"
            }
        }
        return "【手边的事】\n" + lines.joinToString("\n")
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
     * 统一 agent loop 的「对方开口」入口：和 [runAutonomousTurn] 共用同一套
     * 人格 / 画像 / 记忆 / 世界状态上下文、同一套工具、同一个循环与落库出口。
     * 这一轮走流式输出；工具调用和步骤落在 agent_work_logs。
     *
     * @param userInput 用户输入
     * @param onChunk 流式增量文本回调
     * @param onReset 撤掉本轮已经流出去的正文（工具轮里模型顺手写的那段）
     * @param imageBase64 用户随消息发来的图片（base64，不含前缀）；为空表示纯文字
     * @param imageMime 图片 MIME
     * @param imageLocalPath 图片在本地保存的路径（只用于落库展示，不给模型）
     * @param displayContent 落库用的用户气泡正文；为空表示用 [userInput]（只发图时传空串，气泡里就不会多出没打过的话）
     * @param recordInChat 是否把当前输入写为真实用户消息；按钮的后台动作传 false
     * @param conversationId 消息绑定会话（排队消息用）；0 = 沿用当前会话
     * @return 大肥鱼的完整回复
     */
    suspend fun chat(
        userInput: String,
        onChunk: (String) -> Unit,
        onReset: () -> Unit = {},
        imageBase64: String? = null,
        imageMime: String = "image/jpeg",
        imageLocalPath: String? = null,
        displayContent: String? = null,
        onFirstReply: (String) -> Unit = {},
        recordInChat: Boolean = true,
        conversationId: Long = 0L,
        onUserMessagePersisted: ((Long) -> Unit)? = null
    ): String {
        // 0. 确定目标会话：排队消息带发送时的会话 id，处理时用户可能已切走 / 删掉；
        //    显式绑定时不能退回「处理时的当前会话」，否则会串会话。
        val boundConversation = conversationId > 0L
        if (boundConversation && conversationDao.getById(conversationId) == null) {
            throw AiException("这段对话已经删除了", retryable = false)
        }
        val targetConversationId = if (boundConversation) conversationId else conversationManager.ensureCurrent()
        val rawUserContent = displayContent ?: userInput
        // 只发图时气泡正文是空串：库里落一个占位，历史与检索才不会把这条消息整条丢掉。
        val storedUserContent = if (rawUserContent.isBlank() && imageLocalPath != null) {
            IMAGE_PLACEHOLDER
        } else {
            rawUserContent
        }

        // 1. 真实用户消息才进对话历史。按钮确认等内部动作仍交给 agent，
        //    但不伪造一条用户气泡，也不改会话标题、不触发上下文压缩。
        if (recordInChat) {
            val userMessageId = chatDao.insert(
                ChatMessageEntity(
                    role = ROLE_USER,
                    content = storedUserContent,
                    kind = "CHAT",
                    imageUri = imageLocalPath,
                    conversationId = targetConversationId
                )
            )
            onUserMessagePersisted?.invoke(userMessageId)
            // 第一句话当会话标题 —— 归档列表里一眼能认出是哪一段
            conversationManager.ensureTitle(targetConversationId, userInput)
            // 上下文压缩：这段对话太长时，把早期内容压进摘要，
            // 原文不再进上下文窗口 —— 上下文长度因此有界。
            conversationManager.compactIfNeeded(targetConversationId)
        }

        // 2. 统一上下文：人格、画像、世界状态、记忆都在这里一次加载。
        val persona = getPersona()
        // 温度由人格卡决定 —— 每张卡（内置 6 张 + 自定义）的表达力就该不同。
        val config = aiConfigStore.config.value
        require(config.isValid && config.enabled) {
            if (!config.enabled) "已关闭，去设置里打开" else "尚未配置 AI API"
        }

        val world = buildWorldContext()
        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry
        )

        // 记事本是 always-on 的 memory.md：整本注入上下文，不按相关度筛。
        // 用户明确说「记住 / 请牢记 / 写入记忆」时优先由模型调用 memory_write；
        // 模型忘调时在回复后本地兜底写一条（见下方），避免同一句话写两遍。
        val memoryContext = memoryEngine.notebookPrompt()
        val handoff = conversationManager.handoffNote(targetConversationId)
        val ownSummary = conversationManager.currentSummary(targetConversationId)
        val historySnapshot = buildHistory(targetConversationId)
        val historyMessages = historySnapshot.messages.toMutableList()
        var historyImageIndex = historySnapshot.latestImageMessageIndex
        if (recordInChat) {
            // 历史是在当前用户消息落库之后建的，最后一条 user 就是它
            val index = historyMessages.indexOfLast { it.role == "user" }
            if (index >= 0) {
                historyMessages.removeAt(index)
                if (historyImageIndex >= index) {
                    historyImageIndex = if (historyImageIndex == index) -1 else historyImageIndex - 1
                }
            }
        }
        // 最近一张发过的图随历史重传（本轮自己带了图就不用重复带）——
        // 纯文本占位只能让模型「知道发过图」，重传才能真的重看。
        // 贴回它真正所属的那条历史 user 消息上，保持多轮轮次结构不被额外的 user 消息打断。
        if (imageBase64.isNullOrBlank() && historyImageIndex in historyMessages.indices) {
            val base64 = readImageBase64(historySnapshot.latestImagePath)
            if (!base64.isNullOrBlank()) {
                val target = historyMessages[historyImageIndex]
                historyMessages[historyImageIndex] = target.copy(
                    imageBase64 = base64,
                    imageMime = imageMimeForPath(historySnapshot.latestImagePath)
                )
            }
        }

        // 3. 统一上下文（人格、画像、记忆、摘要、手边的事、当前时间）；
        //    历史以真实多轮消息进模型，不再扁平成 system 里的一段文本。
        val firstTurnContext = buildAgentContext(
            persona = persona,
            world = world,
            mood = mood,
            memoryContext = memoryContext,
            handoff = handoff,
            ownSummary = ownSummary,
            conversationId = targetConversationId
        )

        // 4. 第一轮直接回应用户；只读查询可以在这一轮完成。
        //
        // 思考块可能跨分片：按「累计原文 → 整体清洗 → 只吐新增部分」流式输出，
        // 否则推理模型的思考过程会在气泡里被逐字打出来。
        //
        // 退后台时系统可能临时限制联网：瞬时网络异常在后端退避重试，
        // 重试前把半截流式输出清掉，避免两次尝试拼在一起。
        val rawSoFar = StringBuilder()
        var emitted = ""
        val first = try {
            networkRetry.execute(
                onReset = {
                    rawSoFar.setLength(0)
                    emitted = ""
                    onReset()
                }
            ) {
                fishAgent.runFirstTurn(
                    userPrompt = userInput.ifBlank { "看看这张图" },
                    extraContext = firstTurnContext,
                    configOverride = config,
                    imageBase64 = imageBase64,
                    imageMime = imageMime,
                    history = historyMessages,
                    conversationId = targetConversationId,
                    onChunk = { delta ->
                        rawSoFar.append(delta)
                        val clean = streamSafeText(rawSoFar.toString())
                        when {
                            // 已经吐出去的字没被改写：只吐新增部分。
                            // 判据是「前缀没变」而不是「长度变长」——
                            // 以前按长度截，中间某行被清洗删掉后字符整体左移，
                            // 就会从错位的位置接着吐，用户看到的是丢字 / 重字。
                            clean.length > emitted.length && clean.startsWith(emitted) -> {
                                onChunk(clean.substring(emitted.length))
                                emitted = clean
                            }
                            // 被后来的清洗改写了（极少见）：整段撤回重来，绝不错位截取
                            !clean.startsWith(emitted) -> {
                                onReset()
                                emitted = ""
                                if (clean.isNotEmpty()) {
                                    onChunk(clean)
                                    emitted = clean
                                }
                            }
                            // 其余情况是「还在憋着」：没写完的那一行还可能长成会被删掉的东西
                        }
                    },
                    onReset = onReset,
                    // 「大肥鱼工作中」只留给造插件 / 改插件的后台 loop；
                    // 聊天首轮调生图、查数据这类工具仍按普通思考态展示。
                    onStage = {}
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 聊天页不再挂底部错误条：失败原因写进工作日志，agent 事后可用 work_history 查到
            saveWorkLog(
                conversationId = targetConversationId,
                userRequest = userInput,
                summary = "执行失败：${ErrorText.describe(e)}",
                steps = emptyList()
            )
            throw e
        }
        // 提案卡片是工具直接摆进聊天的（终止型工具），本轮可能一个字正文都没有
        val proposalProduced = first.steps.any { it.tool == PluginAgentTools.TOOL_PLUGIN_PROPOSE }
        if (!first.error.isNullOrBlank() && first.visibleText.isBlank() && !proposalProduced) {
            saveWorkLog(
                conversationId = targetConversationId,
                userRequest = userInput,
                summary = "执行失败：${first.error}",
                steps = first.steps
            )
            throw AiException(first.error)
        }

        // 模型这轮没调 memory_write 时，本地兜底把「请牢记 / 记住 / 写入记忆」的内容记进记事本
        if (recordInChat && first.steps.none { it.tool == FishToolkit.TOOL_MEMORY_WRITE }) {
            runCatching { memoryEngine.recordExplicitRequest(userInput) }
                .onFailure { android.util.Log.w("FishBrain", "写入显式记忆失败：${it.message}") }
        }

        val reply = persistVisibleReply(
            raw = first.visibleText,
            conversationId = targetConversationId,
            kind = "CHAT",
            reasoningContent = first.reasoningContent,
            transcript = first.transcript
        )
        // 刚聊完：让首页那句心里话过期，下次进首页带着这段聊天上下文重生成；
        // 但这一轮它自己用 set_inner_thought 换了心里话，就以它写的为准，别刚写完又被覆盖。
        val thoughtUpdatedByTool = first.steps.any { it.tool == FishToolkit.TOOL_SET_INNER_THOUGHT }
        if (reply.isNotBlank() && !thoughtUpdatedByTool) innerThoughtStore.invalidate()
        // 这一轮只摆了提案卡片、正文为空：也算「有可见产出」。
        // 不这样的话上层会判成「这次没收到回复」，用户明明看到卡片却还被报错。
        val visible = reply.ifBlank { if (proposalProduced) "（提案卡片已摆到聊天里）" else "" }
        // 先让调用方结束首轮等待。
        onFirstReply(visible)

        if (first.steps.isNotEmpty()) {
            saveWorkLog(
                conversationId = targetConversationId,
                userRequest = userInput,
                summary = "首轮查询",
                steps = first.steps
            )
        }

        return visible
    }

    /**
     * 造插件：用户点「让它做」之后直接起一个专注的后台 loop
     *
     * 不走聊天首轮：上下文只有任务本身（提案里的插件名 / 理由 / 方案），不带人格和用户画像；
     * 工具是全套工作区工具；只有 report_to_user 会进聊天。
     * 失败自动重试一次，不打扰用户。
     */
    suspend fun buildPlugin(
        pluginId: String,
        name: String,
        reason: String,
        plan: String,
        /** 提案卡所在会话；汇报固定落回这里。0 或已删除时分别兜底 / 静默放弃 */
        originConversationId: Long = 0L,
        onWorkingChanged: (Boolean) -> Unit = {}
    ): Boolean {
        val config = aiConfigStore.config.value
        if (!config.isValid || !config.enabled) return false
        val task = buildString {
            appendLine("插件 id：$pluginId")
            appendLine("要做的插件：$name")
            appendLine("为什么需要：$reason")
            appendLine("要做成什么样：$plan")
        }.trim()

        onWorkingChanged(true)
        // 进程级互斥：同一时刻只允许一轮造插件，
        // 否则两轮会同时往同一份草稿里写、互相踩。
        return buildMutex.withLock {
            try {
                var reports: List<String> = emptyList()
                var steps: List<WorkStep> = emptyList()
                var lastError: String? = null
                repeat(2) { attempt ->
                    if (reports.isNotEmpty()) return@repeat
                    runCatching {
                        fishAgent.runPluginBuild(
                            task = task,
                            conversationId = originConversationId,
                            model = RetryingAgentTurnModel(LlmAgentTurnModel, networkRetry)
                        )
                    }
                        .onSuccess {
                            reports = it.reports
                            steps = it.steps
                            lastError = it.error
                        }
                        .onFailure {
                            // runCatching 会连 CancellationException 一起吞掉。
                            // 用户停止 / 协程取消必须立即透传，绝不能再发起第二次重试。
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            lastError = it.message
                            android.util.Log.w("FishBrain", "造插件第 ${attempt + 1} 次失败：${it.message}")
                        }
                }
                // 汇报固定落回**提案所在的原会话**，不能用「当前会话」：
                // 串行造插件期间用户可以切走 / 新建会话，旧逻辑会把汇报丢在切走后的
                // 当前会话里，甚至因 currentId 不一致被 persistVisibleReply 直接丢弃，
                // 最终误报「这次没做成」而插件其实造好了。
                val target: Long? = when {
                    // 旧版本投出的信件没带来源会话：退回历史行为（落当前会话）
                    originConversationId == 0L -> conversationManager.currentId.value
                    conversationDao.getById(originConversationId) != null -> originConversationId
                    else -> null
                }
                if (target == null) {
                    // 明确绑定的原会话已被删除：不能写孤儿消息，
                    // 但构建本身可能成功了 —— 静默放弃交付并按成功返回，不能误报失败。
                    android.util.Log.i(
                        "FishBrain",
                        "造插件汇报丢弃：原会话 $originConversationId 不存在，pluginId=$pluginId"
                    )
                    return@withLock true
                }
                var delivered = 0
                reports.forEach {
                    // 后台交付：用户此刻可能正看着别的会话，跳过 currentId 一致性丢弃逻辑
                    if (persistVisibleReply(
                            it,
                            target,
                            "REPORT"
                        ).isNotEmpty()
                    ) delivered++
                }
                // 造插件的过程必须落工作日志：不然事后问「上次做到哪」永远是空的，
                // agent 自己也无从判断「代码那步到底启动没有」。
                saveWorkLog(
                    conversationId = target,
                    userRequest = task,
                    summary = reports.joinToString("\n").ifBlank { lastError ?: "没有产出汇报" },
                    steps = steps
                )
                if (delivered == 0) {
                    // 真实原因往上抛：UI 才能说清「卡在哪」，而不是只显示一句「这次没做成」
                    throw AiException(lastError ?: "这次没做成：后台没有产出汇报")
                }
                innerThoughtStore.invalidate()
                runCatching { conversationManager.compactIfNeeded(target) }
                true
            } finally {
                onWorkingChanged(false)
            }
        }
    }

    /**
     * 所有聊天页可见消息的唯一落库出口
     *
     * 不管这一轮是对方发消息引出的回复（CHAT）、agent 自己主动开口（PROACTIVE）、
     * 到点事件提醒（EVENT）还是后台造插件汇报（REPORT），都走这里：
     * 清洗正文、解析表情标记、连同 reasoningContent 与隐藏工具链 transcript 一起落库，
     * 这样下一轮上下文里它就是一条完整、可回放的 assistant 轮次。
     * 回复固定落回发起这一轮的 [conversationId]，不因当前会话切换而丢弃。
     */
    private suspend fun persistAssistantMessage(
        raw: String,
        conversationId: Long,
        kind: String,
        reasoningContent: String? = null,
        transcript: List<LlmMessage> = emptyList()
    ): ChatMessageEntity? {
        val cleaned = sanitizeReply(raw)
        if (cleaned.isBlank()) return null
        if (conversationDao.getById(conversationId) == null) {
            android.util.Log.w("FishBrain", "会话 $conversationId 已删除，丢弃迟到的回复")
            return null
        }
        val parsed = StickerMarker.parse(cleaned)
        // 只回了一个表情标记：正文为空但配了图，仍然要落库（气泡里只渲染表情）
        if (parsed.text.isBlank() && parsed.stickerId == null) return null
        val entity = ChatMessageEntity(
            role = ROLE_FISH,
            content = parsed.text,
            kind = kind,
            action = parsed.stickerId,
            conversationId = conversationId,
            reasoningContent = reasoningContent?.takeIf { it.isNotBlank() },
            turnTranscript = TurnTranscriptCodec.encode(transcript)
        )
        val id = chatDao.insert(entity)
        return entity.copy(id = id)
    }

    private suspend fun persistVisibleReply(
        raw: String,
        conversationId: Long,
        kind: String,
        reasoningContent: String? = null,
        transcript: List<LlmMessage> = emptyList()
    ): String {
        val message = persistAssistantMessage(raw, conversationId, kind, reasoningContent, transcript)
            ?: return ""
        // 返回值只表示「有没有产生一条可见消息」：纯表情时回 id，
        // 免得调用方把它当成「这次没收到回复」。
        return message.content.ifBlank { message.action.orEmpty() }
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

    /**
     * 统一的 agent 上下文：人格、用户画像、世界状态、记忆、摘要、当天主动记录和当前时间一次加载
     *
     * 对方发来的消息和 agent 自己主动醒来的轮次都拼这一份，不再各自维护 prompt 模板。
     */
    private suspend fun buildAgentContext(
        persona: PersonaProfile,
        world: WorldContext,
        mood: FishMood,
        memoryContext: String,
        handoff: String,
        ownSummary: String,
        conversationId: Long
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
        todayProactiveSummary(conversationId).takeIf { it.isNotBlank() }?.let {
            appendLine(it)
            appendLine()
        }
        // 历史里自己的台词原样回放、不贴括号标记；「哪些是自己主动说的」只在这里说明，
        // 免得模型把自己台词前的括号旁白当成说话习惯学过去、说给用户听。
        appendLine("【怎么读聊天记录里你自己的消息】")
        appendLine("记录里你自己的消息，有些是回复对方，有些是你自己主动开口、到点提醒或后台汇报时说的；")
        appendLine("这些都只是你说过的话，顺着往下聊就行：不要当成头一回开口，也不要重复已经说过的内容。")
        appendLine()
        appendLine("【你现在的状态】")
        appendLine(mood.description)
        appendLine(mood.actionHint)
        moodStore.mood.value?.takeIf { it.isNotBlank() }?.let {
            appendLine("你给自己定的状态词是「$it」。")
        }
        appendLine()
        appendLine(PersonaPromptBuilder.timeOfDayHint())
        appendLine()
        appendLine(ongoingContext())
        appendLine()
        appendLine("【表达】用符合人格的中文说，通常 1~3 句短句；自己主动开口时一句贴合当下的话就够。")
        appendLine("需要配图时按人格与表情清单选择，在正文最后另起一行写 [表情:id]，不必每次配图，也不要复述历史。")
        appendLine(StickerCatalog.catalogForPrompt())
    }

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
     * 统一的主动轮：agent 自己醒来时走这一条
     *
     * 和对方发消息引出的 [chat] 共用同一套上下文（人格、画像、记忆、世界状态、会话历史、当前时间）、
     * 同一个 agent loop 与同一个落库出口；不再维护单独的主动 prompt / 输出模式。
     * 说什么、做什么由它结合上下文自己判断；到点就要留下一句话，没有沉默出口。
     */
    suspend fun runAutonomousTurn(wake: AgentWake): ChatMessageEntity? {
        val persona = getPersona()
        val config = aiConfigStore.config.value
        if (!config.isValid || !config.enabled) return null

        val world = buildWorldContext()
        val conversationId = conversationManager.ensureCurrent()
        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry
        )
        val memoryContext = memoryEngine.notebookPrompt()
        val handoff = conversationManager.handoffNote(conversationId)
        val ownSummary = conversationManager.currentSummary(conversationId)
        val historySnapshot = buildHistory(conversationId)
        val history = historySnapshot.messages.toMutableList()
        // 和对方聊天一样，把窗口里最近一张历史图片随历史重传——
        // 只留「对方发来一张图片」的文字占位会让它看不到图里到底是什么
        if (historySnapshot.latestImageMessageIndex in history.indices) {
            val imageIndex = historySnapshot.latestImageMessageIndex
            val base64 = readImageBase64(historySnapshot.latestImagePath)
            if (!base64.isNullOrBlank()) {
                history[imageIndex] = history[imageIndex].copy(
                    imageBase64 = base64,
                    imageMime = imageMimeForPath(historySnapshot.latestImagePath)
                )
            }
        }
        val context = buildAgentContext(
            persona = persona,
            world = world,
            mood = mood,
            memoryContext = memoryContext,
            handoff = handoff,
            ownSummary = ownSummary,
            conversationId = conversationId
        )

        return try {
            // 主动轮失败就本轮放弃，不在信箱消费者里无限等网络（不然会堵住后面所有信）
            val outcome = fishAgent.runFirstTurn(
                userPrompt = AutonomousPrompt.situation(
                    wake,
                    webSearchEnabled = LlmClient.supportsDeepSeekWebSearch(config)
                ),
                extraContext = context,
                configOverride = config,
                imageBase64 = null,
                imageMime = "image/jpeg",
                history = history,
                conversationId = conversationId,
                onChunk = {},
                onReset = {},
                onStage = {}
            )
            if (outcome.error != null && outcome.visibleText.isBlank()) {
                saveWorkLog(
                    conversationId = conversationId,
                    userRequest = wake.logTitle,
                    summary = "执行失败：${outcome.error}",
                    steps = outcome.steps
                )
                return null
            }
            if (outcome.steps.isNotEmpty()) {
                val summary = when {
                    outcome.visibleText.isNotBlank() -> "主动轮的查询与操作"
                    outcome.steps.any { it.tool == PluginAgentTools.TOOL_PLUGIN_PROPOSE } ->
                        "主动轮摆出了插件提案"
                    else -> "主动轮未留下文字"
                }
                saveWorkLog(
                    conversationId = conversationId,
                    userRequest = wake.logTitle,
                    summary = summary,
                    steps = outcome.steps
                )
            }
            val message = persistAssistantMessage(
                raw = outcome.visibleText,
                conversationId = conversationId,
                kind = wake.kind,
                reasoningContent = outcome.reasoningContent,
                transcript = outcome.transcript
            )
            if (message != null) {
                innerThoughtStore.invalidate()
                // 主动消息也要参与上下文压缩；只聊用户轮的话，几天没人说话就会越堆越长
                runCatching { conversationManager.compactIfNeeded(conversationId) }
                    .onFailure { android.util.Log.w("FishBrain", "主动消息后压缩上下文失败：${it.message}") }
            }
            message
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FishBrain", "主动轮失败，本轮不发送：${e.message}")
            saveWorkLog(
                conversationId = conversationId,
                userRequest = wake.logTitle,
                summary = "执行失败：${ErrorText.describe(e)}",
                steps = emptyList()
            )
            null
        }
    }

    /**
     * ④ 事件驱动的主动轮
     *
     * 两类来源共用一条路，也共用统一上下文与 agent loop：
     * - `workspace`：用户在插件页面里自己动了手；
     * - `feed`：用户投喂了大白饭。
     *
     * @param source `workspace` / `feed`
     * @param events 这一批里发生的事（`{event, payload}`）
     * @return 已写入会话的主动消息；失败时返回 null
     */
    suspend fun runEventDriven(
        source: String,
        events: List<org.json.JSONObject>
    ): ChatMessageEntity? {
        val firstPayload = events.firstOrNull()?.optJSONObject("payload")
        return when (source) {
            "feed" -> runAutonomousTurn(
                AgentWake.Feed(firstPayload?.optString("food").orEmpty())
            )

            else -> {
                val pluginId = firstPayload?.optString("pluginId").orEmpty()
                val pluginName = firstPayload?.optString("pluginName").orEmpty().ifBlank { pluginId }
                val facts = events.joinToString("\n") { entry ->
                    val name = entry.optString("event")
                    val payload = entry.optJSONObject("payload")
                    val detail = payload?.optJSONObject("params")?.toString()
                        ?: payload?.toString()
                        ?: "{}"
                    "- $name：${detail.take(800)}"
                }.ifBlank { "- （没有具体内容）" }.take(4_000)
                runAutonomousTurn(AgentWake.WorkspaceEvent(pluginName, pluginId, facts))
            }
        }
    }

    /**
     * 今天已经主动说过的话（带时间）：主动开口 / 到点提醒 / 后台汇报
     *
     * 模型看不到历史消息的时间戳，也不知道哪些 assistant 消息是它自己主动发的，
     * 结果中午第二次开口时会说「我头一回冒泡」。把今天的主动记录显式列在上下文里，
     * 它才知道这是接着早上那句说，不能说「第一次」也不能重复。
     * （历史消息本身原样回放，不打「（你主动发的）」这类会被模型照抄的括号标记。）
     */
    private suspend fun todayProactiveSummary(conversationId: Long): String {
        val messages = runCatching {
            chatDao.getProactiveSince(conversationId, startOfDayMillis())
        }.getOrDefault(emptyList()).reversed()
        if (messages.isEmpty()) return ""
        val timeFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
        val lines = messages.joinToString("\n") { msg ->
            val text = msg.content.ifBlank {
                if (!msg.action.isNullOrBlank()) "（发了一个表情包）" else ""
            }.replace("\n", " ").take(80)
            "- ${timeFormat.format(java.util.Date(msg.createdAt))}：「$text」"
        }
        return buildString {
            appendLine("【你今天已经主动开口说过的话】")
            appendLine(lines)
            append("这些是你今天早些时候自己主动发的，不是对方问你的；不要把这次当成头一回开口，也不要重复上面说过的内容。")
        }
    }

    /** 把一张已经生成的提案卡片占位写进聊天（正文由 agent 工具标记决定，不是模型自由文本） */
    suspend fun pushAssistantMessage(content: String, kind: String, conversationId: Long = 0L) {
        if (content.isBlank()) return
        val target = when {
            conversationId == 0L -> conversationManager.ensureCurrent()
            conversationDao.getById(conversationId) != null -> conversationId
            // 明确绑定的原会话已删除：不写孤儿消息
            else -> return
        }
        chatDao.insert(
            ChatMessageEntity(
                role = ROLE_FISH,
                content = content,
                kind = kind,
                conversationId = target
            )
        )
    }

    /** 更新一条消息的原始正文（提案卡片状态等），不新增对话。 */
    suspend fun updateMessageContent(messageId: Long, content: String) {
        if (messageId <= 0L || content.isBlank()) return
        chatDao.updateContent(messageId, content)
    }

    /** 删除一条聊天消息；目前用于失败发送重试前移除上一条 USER 气泡。 */
    suspend fun deleteMessage(messageId: Long) {
        if (messageId > 0L) chatDao.deleteById(messageId)
    }

    /**
     * 开启新对话
     *
     * 只回到还没有对话的初始页面，不立刻建档进历史；
     * 等用户在新页面真正发出第一句话时，才创建会话并写进历史。
     * 旧对话归档（不删），压一张交接笔记给下一段用 —— 它还记得刚才聊过什么。
     */
    suspend fun startNewConversation(): Long = conversationManager.startNew()

    /** 发送前确保有一张真实会话：空草稿页的第一句话在这里才建档进历史 */
    suspend fun ensureConversationForMessage(): Long = conversationManager.ensureCurrent()

    /**
     * 一轮用户消息归属哪个会话
     *
     * 显式绑定的会话被删了就按不可重试失败处理，不能退回「当前会话」把消息发串。
     */
    suspend fun resolveTurnConversationId(requested: Long): Long {
        if (requested > 0L) {
            if (conversationDao.getById(requested) == null) {
                throw AiException("这段对话已经删除了", retryable = false)
            }
            return requested
        }
        return conversationManager.ensureCurrent()
    }

    /** 删除一段对话（连带这段对话里抽出来的记忆一起删） */
    suspend fun deleteConversation(id: Long): Long = conversationManager.delete(id)

    /** 切回某段对话 */
    suspend fun switchConversation(id: Long) = conversationManager.switchTo(id)

    /** 当前会话 id */
    val currentConversationId get() = conversationManager.currentId

    /** 全部会话（用户翻旧对话、删掉不要的） */
    fun observeConversations() = conversationManager.observeConversations()

    /** 一轮历史快照：完整模型消息 + 窗口里最近一张用户图片（用来随历史重传） */
    private data class HistorySnapshot(
        val messages: List<LlmMessage>,
        val latestImagePath: String? = null,
        /** 最近可重传用户图在 [messages] 里的下标（-1 = 没有） */
        val latestImageMessageIndex: Int = -1,
        /** 只含可见对话、不含隐藏工具链 transcript；给心里话等只读正文的场景用 */
        val visibleMessages: List<LlmMessage> = emptyList()
    )

    /**
     * 读本地图片转 base64；文件不在 / 读不出来返回 null（一张旧图不能拖垮整轮对话）。
     * 按「路径 + 文件修改时间」缓存：同一张图在连续多轮里只编码一次，
     * 图片被替换（mtime 变化）后自动失效重编。
     */
    private suspend fun readImageBase64(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val file = java.io.File(path)
                if (!file.exists()) {
                    imageBase64Cache.remove(path)
                    return@runCatching null
                }
                val modifiedAt = file.lastModified()
                imageBase64Cache.get(path)
                    ?.takeIf { it.first == modifiedAt }
                    ?.second
                    ?.let { return@runCatching it }
                android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                    .also { encoded -> imageBase64Cache.put(path, modifiedAt to encoded) }
            }.getOrNull()
        }
    }

    /**
     * 构建历史消息列表
     *
     * **只取当前会话的** —— 归档掉的旧对话不进来（它们压成了交接笔记）。
     * SYSTEM 角色的消息会被转成 user 角色的上下文描述，
     * 因为 OpenAI 兼容端点通常不接受连续多条 system 消息。
     */
    private suspend fun buildHistory(conversationId: Long = 0L): HistorySnapshot {
        val targetId = if (conversationId > 0L) conversationId else conversationManager.ensureCurrent()
        // 压缩水位之后的消息才进窗口 —— 更早的原文已经被摘要吃掉了，
        // 再喂一遍就是重复 + 上下文过载。
        val watermark = conversationDao.getById(targetId)?.compactedUpToId ?: 0L
        val recent = chatDao.getRecentByConversation(
            conversationId = targetId,
            afterId = watermark,
            limit = CONTEXT_WINDOW
        ).reversed()
        val messages = mutableListOf<LlmMessage>()
        val visibleMessages = mutableListOf<LlmMessage>()
        var latestImagePath: String? = null
        var latestImageMessageIndex = -1
        val messageCount = recent.size
        // 历史里跨天时插一条时间标记，模型才分得清「昨天聊的」和「今天聊的」
        val todayKey = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
            .format(java.util.Date())
        val dayFormat = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
        var previousDayKey: String? = null
        recent.forEachIndexed { index, msg ->
            val dayKey = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(java.util.Date(msg.createdAt))
            val dayChanged = previousDayKey != null && previousDayKey != dayKey
            val firstFromAnotherDay = previousDayKey == null && dayKey != todayKey
            if (dayChanged || firstFromAnotherDay) {
                messages += LlmMessage(
                    "user",
                    "（时间来到 ${dayFormat.format(java.util.Date(msg.createdAt))}）"
                )
            }
            previousDayKey = dayKey
            // 提案卡片换成一句人话再进历史：抹掉标记的话，模型不知道自己提过哪个插件、
            // 对方点没点，「再来一遍」「上次那个插件」就必然搞错对象。
            val raw = ProposalMarker.toPlainText(msg.content).take(2_000)
            val imagePath = msg.imageUri?.takeIf { it.isNotBlank() }
            val isGeneratedNote = msg.role == ROLE_FISH &&
                raw.trim().startsWith(GENERATED_IMAGE_NOTE_PREFIX)
            // 图片消息不能整条丢掉：用户看得见那张图，模型就必须知道它存在
            // （空正文 / 占位符换成一句说明；图文混发的在原文后补一句）。
            val imageNote = if (msg.role == ROLE_USER) IMAGE_HISTORY_NOTE else "（你之前发的一张图片）"
            val stickerNote = if (msg.role == ROLE_FISH && raw.isBlank() && !msg.action.isNullOrBlank()) {
                "（你发了一个表情包：${msg.action}）"
            } else {
                ""
            }
            val content = when {
                imagePath == null -> raw.ifBlank { stickerNote }
                // FISH 生图已有画面摘要：直接用摘要，不再叠一句重复的「你之前发的图片」
                isGeneratedNote -> raw
                raw.isBlank() || raw == IMAGE_PLACEHOLDER -> imageNote
                raw.endsWith(imageNote) -> raw
                else -> "$raw$imageNote"
            }
            if (content.isBlank()) return@forEachIndexed
            // 只有最近 N 条窗口内的用户图片才重传 base64；更早的图保留上面的文字说明即可，
            // 否则每一轮都要把窗口里所有历史大图重新编码、塞进请求体。
            val retransmitImage = imagePath != null &&
                msg.role == ROLE_USER &&
                shouldRetransmitImage(index, messageCount)
            when (msg.role) {
                ROLE_USER -> {
                    if (retransmitImage) {
                        latestImagePath = imagePath
                        latestImageMessageIndex = messages.size
                    }
                    val m = LlmMessage("user", content)
                    messages += m
                    visibleMessages += m
                }

                ROLE_FISH -> {
                    // 先回放上轮隐藏工具链（assistant tool_calls + tool 结果），
                    // 再追加最终可见回复：多轮协议与 interleaved thinking 才连续。
                    TurnTranscriptCodec.decode(msg.turnTranscript).forEach { hidden ->
                        messages += hidden
                    }
                    // 自己说过的话必须原样回放，绝不能往 assistant 正文里贴「（你主动发的）」
                    // 「（你之前到点提醒对方发的）」这类给模型看的旁白：模型会模仿上下文里
                    // 自己台词的语气，下一轮主动开口时就把括号开场白原样说给用户听。
                    // 「哪些是自己主动说的」只在上下文说明里交代（见 buildAgentContext 与当天主动摘要）。
                    val m = LlmMessage(
                        role = "assistant",
                        content = content,
                        reasoningContent = msg.reasoningContent?.takeIf { it.isNotBlank() }
                    )
                    messages += m
                    // 内心 OS 等可见文本只读正文，不带 reasoning 与隐藏工具链
                    visibleMessages += m.copy(
                        content = content,
                        reasoningContent = null,
                        toolCalls = emptyList()
                    )
                }

                // 系统事件转成 user 角色的「刚刚发生的事」。
                // 注意用词：写「系统提示」模型会把这四个字原样吐回给用户，
                // 换成生活化的说法，它就当成一件事去接话。
                ROLE_SYSTEM -> {
                    val m = LlmMessage("user", "（刚刚发生：$content）")
                    messages += m
                    visibleMessages += m
                }

                else -> Unit
            }
        }
        return HistorySnapshot(
            messages = messages,
            latestImagePath = latestImagePath,
            latestImageMessageIndex = latestImageMessageIndex,
            visibleMessages = visibleMessages
        )
    }

    /**
     * 流式安全文本
     *
     * 已经写完的行照常清理；**最后一行还没写完时，只有在它不可能被改写的情况下才吐出去**
     * （不会长成元信息行 / 思考标签 / 角色前缀，粗体标记也没打一半）。
     * 这样既保住了打字机效果（常见的一句回复没有换行，必须能边收边显示），
     * 又保证吐出去的部分永远不会被后来的清洗改写。
     */
    private fun streamSafeText(raw: String): String {
        if (raw.isEmpty()) return ""
        var limit = raw.length
        // 未闭合的思考块：从开标签起全部憋住，闭合后整块删
        val open = thinkingOpenRegex.findAll(raw).lastOrNull()
        if (open != null) {
            val closed = Regex("<\\s*/\\s*${open.groupValues[1]}\\s*>", RegexOption.IGNORE_CASE)
                .find(raw, open.range.last + 1) != null
            if (!closed) limit = open.range.first
        }
        if (limit <= 0) return ""
        val head = raw.substring(0, limit)
        val lastNewline = head.lastIndexOf('\n')
        val done = if (lastNewline >= 0) head.substring(0, lastNewline + 1) else ""
        val partial = head.substring(lastNewline + 1)
        return cleanLines(done) + if (mayStillBeRewritten(partial)) "" else cleanPartialLine(partial)
    }

    /** 清理已经写完的行：整块思考、元信息行、粗体、角色前缀 */
    private fun cleanLines(text: String): String {
        if (text.isEmpty()) return ""
        return text
            .replace(thinkingContentRegex, "")
            .replace(thinkingBlockRegex, "")
            .split('\n')
            .map { it.replace(boldMarkRegex, "").replace(rolePrefixRegex, "") }
            .filterNot { it.isNotEmpty() && metaLineRegex.matches(it.trim()) }
            .joinToString("\n")
    }

    /** 清理还没写完的那一行：和写完之后的结果保持一致，只少一层「整行删除」 */
    private fun cleanPartialLine(line: String): String = line
        .replace(thinkingContentRegex, "")
        .replace(thinkingBlockRegex, "")
        .replace(boldMarkRegex, "")
        .replace(rolePrefixRegex, "")

    /**
     * 这一行还没写完，但它有没有可能长成会被删掉 / 被改写的东西
     *
     * 会 → 整行憋到换行再定；不会 → 照常流出去。
     */
    private fun mayStillBeRewritten(partial: String): Boolean {
        val text = partial.trimStart()
        if (text.isEmpty()) return false
        // 标签只打了一半：整块都可能被删
        val lt = text.lastIndexOf('<')
        if (lt >= 0 && text.indexOf('>', lt) < 0) return true
        // 可能长成元信息行（提示词标题之类）
        if (metaPrefixRegex.containsMatchIn(text)) return true
        // 粗体标记只打了一半
        if (text.endsWith("*")) return true
        // 可能长成角色前缀（assistant: / ai: / 助手:）
        return ROLE_PREFIXES.any { it.startsWith(text, ignoreCase = true) }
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
            .replace(thinkingContentRegex, "")
            .replace(thinkingBlockRegex, "")
            .split('\n')
            .map { it.trim().replace(boldMarkRegex, "").replace(rolePrefixRegex, "") }
            .filterNot { it.isNotEmpty() && metaLineRegex.matches(it) }
            .joinToString("\n")
            .trim()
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

        // 最近一次旅行 —— 它记得自己去过哪、玩得开不开心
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
            travelDestination = latestTrip?.destination,
            travelMood = latestTrip?.mood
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

    /**
     * 一句「心里话」—— 首页气泡显示的那一句
     *
     * **prompt 里必须告诉它对方看不到这句话**：只有知道没人会读，
     * 它才会写真实的心理活动，而不是对着用户寒暄。
     *
     * 不落聊天记录、不发通知、不进信箱队列 —— 纯展示。
     *
     * @return 一句话；没配 AI / 调用失败时返回 null（调用方回落到本地台词）
     */
    suspend fun thinkInnerThought(): String? {
        val persona = getPersona()
        val config = aiConfigStore.config.value
        if (!config.isValid || !config.enabled) return null

        val world = buildWorldContext()
        val mood = FishMoodResolver.resolve(
            affinity = currentAffinity(),
            satiety = world.satiety,
            isHungry = world.isHungry
        )
        val selfMood = moodStore.mood.value?.takeIf { it.isNotBlank() }
        // 首页气泡不是脱离聊天的自言自语：带上记事本、当前会话摘要和最近聊天原文，
        // 刚聊完的事、情绪和没说完的话都能自然接上。
        val memoryContext = memoryEngine.notebookPrompt()
        val conversationId = conversationManager.currentId.value
        val recentChat = if (conversationId > 0L) {
            // 只看可见对话：隐藏工具链是给模型续协议用的，不该混进心里话的上下文
            buildHistory(conversationId).visibleMessages.takeLast(INNER_THOUGHT_CONTEXT_MESSAGES)
        } else {
            emptyList()
        }
        val ownSummary = if (conversationId > 0L) {
            conversationManager.currentSummary(conversationId)
        } else {
            ""
        }
        val handoff = if (conversationId > 0L) {
            conversationManager.handoffNote(conversationId)
        } else {
            ""
        }

        val system = buildString {
            append(PersonaPromptBuilder.build(persona, describeWorld(world, persona), memoryContext))
            appendLine()
            append(buildInnerThoughtContextBlock(recentChat, ownSummary, handoff))
            appendLine("【这一条不是对话】")
            appendLine("对方看不到这句话，也没有人在问你问题。你不用回复谁，也不用打招呼。")
            appendLine("只写你此刻真正的心里活动：在想什么、心里是什么感觉、或者在小声嘀咕什么。")
            appendLine("要求：一句话，30 个字以内；不用句号；不解释、不问候、不提问；")
            appendLine("不许提「对方看不到」「心里话」这类说法本身，也不要写括号里的动作描写。")
            appendLine("只输出这一句话本身。")
        }
        val trigger = buildString {
            appendLine(PersonaPromptBuilder.timeOfDayHint())
            appendLine()
            if (conversationId > 0L) {
                appendLine(ongoingContext())
                appendLine()
            }
            appendLine("【你现在的状态】")
            appendLine(mood.description)
            appendLine(mood.actionHint)
            if (selfMood != null) {
                appendLine("你给自己定的状态词是「$selfMood」。")
            }
            appendLine()
            appendLine("（现在是独处时刻：结合最近和对方聊的事、时间和手边的事，写一句你此刻真正的心里话。）")
        }

        return runCatching {
            val raw = LlmClient.chatOnce(
                config,
                listOf(
                    LlmMessage("system", system),
                    LlmMessage("user", trigger)
                )
            )
            sanitizeInnerThought(raw).takeIf { it.isNotBlank() }
        }.onFailure {
            // 失败不打扰用户（气泡回落到本地台词），但要留痕，不然「怎么还是本地那句」查不到原因
            android.util.Log.w("FishBrain", "生成心里话失败：${it.message}")
        }.getOrNull()
    }

    /** 心里话只留一句：去思考块、去角色前缀、去引号、限长 */
    private fun sanitizeInnerThought(raw: String): String {
        val cleaned = sanitizeReply(raw)
        val firstLine = cleaned.split('\n')
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return firstLine
            .removeSurrounding("「", "」")
            .removeSurrounding("“", "”")
            .removeSurrounding("\"")
            .trim()
            .take(MAX_INNER_THOUGHT_LENGTH)
    }
}

/** 首页心里话的上下文块：当前摘要 + 上一段索引 + 最近聊天原文（纯逻辑，便于单测） */
internal fun buildInnerThoughtContextBlock(
    recent: List<LlmMessage>,
    ownSummary: String,
    handoff: String
): String = buildString {
    if (ownSummary.isNotBlank()) {
        appendLine("【这段对话前面聊到哪了】")
        appendLine(ownSummary)
        appendLine()
    }
    if (handoff.isNotBlank()) {
        appendLine("【上一段对话的记忆索引】")
        appendLine(handoff)
        appendLine()
    }
    if (recent.isNotEmpty()) {
        appendLine("【最近和对方的聊天】")
        recent.forEach { message ->
            val role = if (message.role == "user") "对方" else "你之前说"
            appendLine("$role：${message.content.take(600)}")
        }
        appendLine("心里话要和你最近聊的内容、关系状态有联系：可以顺着刚聊的话题、情绪或没说完的事嘀咕一句，")
        appendLine("也可以自然延伸，但不要完全脱离最近对话，也不要复述聊天原文。")
        appendLine()
    }
}
