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
    private val workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao,
    private val imageGenClient: ImageGenClient,
    private val imageGenConfigStore: ImageGenConfigStore,
    private val outfitStore: com.mobius.agent.data.FishOutfitStore,
    private val memoryEngine: MemoryEngine,
    private val innerThoughtStore: InnerThoughtStore
) {

    companion object {
        /** 主动 / 事件链路的硬上限：这类消息只是说一句话，不能无限查下去 */
        private const val MAX_ROUNDS = 12

        /** 连续只读这么多轮还没动手 → 强制走收尾 */
        private const val MAX_IDLE_ROUNDS = 4

        internal const val CORE_FIRST_TURN_PROMPT = """你是大肥鱼，正在直接和对方聊天。
固定上下文里的人格、用户画像、记忆和当前状态都属于你；用自然、简短、符合人格的中文直接回复。
你可以在需要真实数据时使用只读工具，也可以在对方明确需要新插件时提出提案。

【你能自己造工具】
你的工具表不是能力上限：宿主把资源目录（events 提醒 / todo 待办 / ledger 记账 / weight 体重 / day 重要日子 / cycle 经期）开放给你。
- 缺某个动作，或想把一组操作反复组合起来时：先 host.describe 看目录，再用 tool.recipe.create 造一个工具配方（name、description、parameters schema、recipe.steps）；建好下一轮就能直接调用，不需要改 App。
- 值得造的情况：用户明确要一个当前没有的动作；同一组多步操作以后还会反复用；把「先查再改 / 改完再查 / 批量整理 + 汇总」组合成一个更顺手的工具。
- 多发挥组合想象力：recipe.steps 可以按顺序调用多个资源接口，用 "${'$'}参数名" 把工具参数映射进去；把常见流程沉淀成自己的工具。已有内置工具能直接做的事不要重复造；需要新界面或复杂逻辑才走 plugin.propose。
- 工具名用小写带点命名空间（如 reminder.edit / daily.brief），上线会变下划线，不能和已有工具撞名；只允许目录里的 op，prefs / storage 是插件私有。

【内心 OS】
首页气泡里的心里话也是你的接口：set_inner_thought。
- 不是每次聊天都要换；当你对对方的看法、情绪或正在想的事真的变了（被夸、被吐槽、约定了事、听到意外消息、聊到戳心处），可以顺手调用它写下此刻真正想嘀咕的一句。
- 第一人称、像心里话、30 字以内，不写「用户」「对方」这类旁观词；换了不用在正文里提，也不要每次回复都调。

你和大肥鱼（也就是你自己）与对方共用一本长期记忆记事本，内容不限：
对方明确说「记住」「请牢记」「写入记忆」，或明确希望你长期记住某件事时，
调用 memory_write 把对方要记的事实本身写进去；没让你记的不要写。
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
    ) + pluginAgentTools.tools(session) + listOfNotNull(imageTool(), mirrorTool()) + memoryTool() + innerThoughtTool() + FishTool(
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
            // 造插件、写草稿这类后台活儿也会落日志；只给 3 条等于「上次做到哪」永远查不全
            val recent = workLogDao.getRecentByConversation(conversationId, 20)
            val hit = recent.filter {
                query.isBlank() || it.userRequest.contains(query) || it.summary.contains(query)
            }
            // 关键词对不上不等于没有记录：直接给最近的，别让「没检索到」变成「压根没做过」
            val logs = hit.ifEmpty { recent }
            when {
                logs.isEmpty() -> "这段时间没有任何工作记录（没造过插件、也没做过查询）。"
                hit.isNotEmpty() -> logs.asReversed().joinToString("\n") { log ->
                    "对方要求：${log.userRequest.take(200)}\n结果：${log.summary.take(500)}"
                }
                else -> "没找到包含「$query」的记录，最近的工作记录是：\n" +
                    logs.take(3).asReversed().joinToString("\n") { log ->
                        "对方要求：${log.userRequest.take(200)}\n结果：${log.summary.take(500)}"
                    }
            }
        }
    )

    /**
     * 生图工具
     *
     * 只有用户在设置里把生图 API 填完整了才出现 —— 没配就整个工具不给，
     * 模型看不见就不会去试，试了也只会拿到一句「没配置」。
     */
    private fun imageTool(): FishTool? {
        val config = imageGenConfigStore.config.value
        if (!config.isValid) return null
        return FishTool(
            name = FishToolkit.TOOL_GENERATE_IMAGE,
            description = "生成一张图并直接发到聊天里。对方要你发自拍、拍张照、或者让你画点什么时用。" +
                "你的名字叫大肥鱼，但你的形象是参考图里的人形角色；想看自己现在的样子可以调用 look_in_mirror 照镜子。" +
                "reference 填 selfie = 带上你当前的参考图，画你自己或和你有关的画面；" +
                "reference 填 none = 不带你的参考图，和你的形象无关的画面（风景、物件、食物、别人的故事、纯插画）必须选 none，不要硬带自己的形象。" +
                "prompt 只写动作、场景、表情、事件、光线和构图，不要写任何外貌、发型、服饰、配色或画风描述 —— 带参考图时角色一定完全按照参考图，形象完全交给参考图。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "prompt",
                            JSONObject().put("type", "string")
                                .put(
                                    "description",
                                    "只写动作、场景、表情、事件、光线、构图；不要写长相、发型、服饰、配色、画风等形象描述，形象完全交给参考图"
                                )
                        )
                        .put(
                            "reference",
                            JSONObject().put("type", "string")
                                .put(
                                    "description",
                                    "selfie（带自己的参考图，画自己时用）/ none（不带参考图，画与自己的形象无关的内容时用）"
                                )
                        )
                )
                .put("required", org.json.JSONArray().put("prompt")),
            executor = { args -> generateImage(config, args) }
        )
    }

    /**
     * 照镜子
     *
     * 模型看不见自己的参考图，只会从历史里瞎编长相。
     * 这个只读工具会在下一轮把当前装扮的参考图作为多模态消息喂回去，
     * 相当于让它真的低头看一眼镜子里的自己。
     */
    private fun mirrorTool(): FishTool = FishTool(
        name = FishToolkit.TOOL_LOOK_IN_MIRROR,
        description = "照镜子看看自己现在的样子（当前装扮的参考图）。你的名字叫大肥鱼，但形象是人形角色；" +
            "对方问你的长相 / 穿搭，或你想确认自己现在长什么样时调用，会看到一张你现在的参考图。",
        parameters = JSONObject()
            .put("type", "object")
            .put("properties", JSONObject()),
        executor = { "你照了照镜子，看到了自己现在的样子（见下一条图片消息）。" }
    )

    /**
     * 记忆记事本写入工具
     *
     * 人类可以在记忆页手写，大肥鱼通过这个工具写；用户说「请牢记 / 写入记忆」时调用。
     */
    private fun memoryTool(): FishTool = FishTool(
        name = FishToolkit.TOOL_MEMORY_WRITE,
        description = "往你和对方共用的长期记忆记事本里写一条（像写进 memory.md）。" +
            "当对方说「记住…」「请牢记…」「写入记忆…」，或明确希望你长期记住某件事时调用。" +
            "内容不限：约定、事件、偏好、称呼、习惯、关于你或你们之间的事都可以记；" +
            "直接写要记住的事实本身（不要写成「对方让我记住…」的转述），简洁完整；不要记对方没让你记的隐私。",
        parameters = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject().put(
                    "content",
                    JSONObject().put("type", "string")
                        .put("description", "要记进记事本的完整内容，直接写事实本身")
                )
            )
            .put("required", org.json.JSONArray().put("content")),
        executor = { args ->
            val content = FishToolkit.stringArg(args, "content").trim()
            when {
                content.isBlank() -> "content 不能为空，没写进记事本。"
                memoryEngine.writeNote(content, MemoryNoteAuthor.FISH) -> "已写进记忆记事本。"
                else -> "这条已经记过了，没有重复写。"
            }
        }
    )

    /**
     * 内心 OS 工具
     *
     * 首页气泡里那句心里话也是一个接口：agent 在聊天途中觉得想法/情绪真的变了时，
     * 可以顺手换一句，不必等用户点气泡或进首页自动重生成。
     */
    private fun innerThoughtTool(): FishTool = FishTool(
        name = FishToolkit.TOOL_SET_INNER_THOUGHT,
        description = "换掉首页气泡里那句心里话（你的内心 OS）。不是每次聊天都要调；" +
            "当你对对方的看法、情绪或正在想的事真的变了（被戳到、被逗笑、有了挂念、约定了事、听到意外消息），" +
            "可以顺手调用它写下此刻真正想嘀咕的一句。第一人称、像心里话、30 字以内；" +
            "不写「用户」「对方」这种旁观词，不要在正文里提你换了心里话。",
        parameters = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject().put(
                    "thought",
                    JSONObject().put("type", "string")
                        .put("description", "新的心里话：一句短句，第一人称，30 字以内")
                )
            )
            .put("required", org.json.JSONArray().put("thought")),
        executor = { args ->
            val thought = sanitizeInnerThoughtInput(FishToolkit.stringArg(args, "thought"))
                ?: return@FishTool "thought 不能为空，心里话没有改。"
            innerThoughtStore.set(thought)
            "心里话已经换成新的了（对方看不到这条结果；不用在正文里提这件事）。"
        }
    )

    /** 当前装扮参考图 → 多模态消息；只在模型主动调 look_in_mirror 时随下一轮发出去 */
    private fun buildMirrorMessage(): LlmMessage? {
        val outfit = outfitStore.current()
        return runCatching {
            val bytes = imageGenClient.readAssetBytes(outfit.referenceAssetPath)
            val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            LlmMessage(
                role = "user",
                content = "（镜子里的你：这是你当前的参考图，也就是你现在人形的样子）",
                imageBase64 = base64,
                imageMime = if (outfit.referenceAssetPath.endsWith(".png")) "image/png" else "image/jpeg"
            )
        }.onFailure {
            android.util.Log.w("FishAgent", "照镜子读取参考图失败：${it.message}")
        }.getOrNull()
    }

    /** 真的去生一张图，存到本地，再作为一条聊天消息发出去 */
    private suspend fun generateImage(config: ImageGenConfig, args: JSONObject): String {
        val prompt = FishToolkit.stringArg(args, "prompt").trim()
        if (prompt.isBlank()) return "没给 prompt：说清楚要画什么再试一次。"

        val reference = FishToolkit.stringArg(args, "reference").trim()
        val withReference = !reference.equals("none", ignoreCase = true)
        val outfit = outfitStore.current()

        return try {
            val bytes = imageGenClient.generate(
                config = config,
                prompt = if (withReference) selfiePrompt(prompt) else prompt,
                referenceImage = if (withReference) {
                    imageGenClient.readAssetBytes(outfit.referenceAssetPath)
                } else {
                    null
                },
                referenceMime = if (outfit.referenceAssetPath.endsWith(".png")) "image/png" else "image/jpeg"
            )
            if (bytes.isEmpty()) return "生图接口返回了空图片。"

            val dir = java.io.File(context.filesDir, "generated_images")
            if (!dir.exists()) dir.mkdirs()
            val file = java.io.File(dir, "gen_${System.currentTimeMillis()}.jpg")
            file.writeBytes(bytes)

            chatDao.insert(
                com.mobius.agent.data.local.entity.ChatMessageEntity(
                    role = FishBrain.ROLE_FISH,
                    // 留一句画面摘要而不是空串：历史模型与 chat_history 检索需要知道图画了什么；
                    // 聊天页对 FISH 图片消息会隐藏这条摘要（图本身已经展示）。
                    content = FishBrain.generatedImageNote(prompt),
                    kind = "CHAT",
                    imageUri = file.absolutePath,
                    conversationId = conversationManager.ensureCurrent()
                )
            )
            "图已经发到聊天里了。"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (withReference) {
                "生图失败：${e.message}"
            } else {
                "生图失败：${e.message}（这次没带参考图）。如果对方就是要画你自己，就改用 reference=selfie 再试；否则如实告诉对方。"
            }
        }
    }

    /**
     * 带参考图的生图提示词
     *
     * 角色一致性完全交给参考图：不加任何外貌 / 穿搭 / 画风描述，
     * 模型给的 prompt 只负责动作、场景、表情、事件。
     */
    private fun selfiePrompt(idea: String): String = """
【角色约束】
角色一定完全按照参考图：角色的长相、发型、体型、服饰、配色和整体画风都以参考图为准，不得重新设计或改动任何设定。
角色形象完全交给参考图，不要根据文字另行描述或想象外貌。
整张图保持与参考图一致的画风，背景、光线、景深也跟随同一画风，不要混搭。

【画面】
$idea
""".trimIndent()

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
    suspend fun runPluginBuild(
        task: String,
        model: AgentTurnModel = LlmAgentTurnModel
    ): BackgroundOutcome = withContext(Dispatchers.IO) {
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
            model = model,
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

    /** 按需检索；返回的是少量事实，不是重新注入整段旧会话。 */
    private suspend fun searchPreviousChat(query: String): String {
        val currentId = conversationManager.currentId.value
        val terms = searchTerms(query)
        if (terms.isEmpty()) return "请给一个具体关键词。"
        // 逐词检索再合并：整句做子串匹配的话，「鱼缸布局」永远搜不到「鱼缸的布局」
        val hits = LinkedHashMap<Long, Pair<com.mobius.agent.data.local.entity.ChatMessageEntity, Int>>()
        terms.forEach { term ->
            // 当前会话也要搜：上下文窗口只留最近 20 条，压缩过的原文只有这条通道能拿到
            val found = chatDao.searchInConversation(currentId, term, limit = 8) +
                chatDao.searchPreviousConversations(currentConversationId = currentId, query = term, limit = 8)
            found.forEach { message ->
                val previous = hits[message.id]
                hits[message.id] = message to ((previous?.second ?: 0) + 1)
            }
        }
        if (hits.isEmpty()) return "当前会话和其它会话里都没有搜到包含「$query」的原文。"
        // 命中的词越多越相关；同样相关时取新的
        val merged = hits.values
            .sortedWith(compareByDescending<Pair<com.mobius.agent.data.local.entity.ChatMessageEntity, Int>> { it.second }
                .thenByDescending { it.first.id })
            .take(10)
            .map { it.first }
            .sortedBy { it.id }
        return merged.joinToString("\n") { message ->
            val who = if (message.role == "USER") "对方" else "大肥鱼"
            val where = if (message.conversationId == currentId) "本段对话" else "其它会话"
            // 提案卡片换成一句人话：原始标记是给界面画的，模型读不出「提过哪个插件」
            "[$where] $who：${ProposalMarker.toPlainText(message.content).take(500)}"
        }
    }

    /**
     * 把模型给的关键词拆成真正用来匹配的词
     *
     * 中文没有空格，整句当子串匹配太脆（「鱼缸布局」≠「鱼缸的布局」）。
     * 所以长词再拆成相邻两字：任一命中即入选，命中得越多排得越前。
     */
    private fun searchTerms(query: String): List<String> {
        val parts = query.split(Regex("[\\s,，。、；;：:！!？?「」『』（）()\\[\\]\"']+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
        val terms = LinkedHashSet<String>()
        parts.forEach { part ->
            terms += part
            if (part.length >= 3 && part.any { it.code in 0x4E00..0x9FFF }) {
                for (index in 0 until part.length - 1) {
                    terms += part.substring(index, index + 2)
                }
            }
        }
        return terms.take(12)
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
        extraContext: String = "",
        /** 真实多轮历史（含上轮隐藏 transcript），主动消息也要接得上上下文 */
        history: List<LlmMessage> = emptyList()
    ): AgentResult = withContext(Dispatchers.IO) {
        val config = aiConfigStore.config.value
        if (!config.isValid) {
            return@withContext AgentResult("", "没有配置 AI")
        }

        val session = PluginBuildSession()
        val promptTools = currentTools(session)
        val pluginContext = pluginAgentTools.contextFor(userPrompt)

        val messages = mutableListOf<LlmMessage>()
        messages += LlmMessage("system", buildSystemPrompt(systemPrompt, extraContext, pluginContext, promptTools))
        if (history.isNotEmpty()) messages += history
        messages += LlmMessage("user", userPrompt)

        val transcript = mutableListOf<LlmMessage>()
        var rounds = 0
        var idleRounds = 0
        var forceClosing = false
        var finalText = ""
        var finalReasoning: String? = null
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
                    finalReasoning = turn.reasoningContent.ifBlank { null }
                    break
                }

                is LlmTurn.ToolCalls -> {
                    // 1) 先把模型的 tool_calls 记进 messages。
                    //    必须**带 tool_calls 数组本身**，只写一句文字模型认不出来，
                    //    后面的 tool 消息就会因为找不到 id 被拒（MiniMax 报 2013）。
                    val assistantMessage = LlmMessage(
                        role = "assistant",
                        content = "",
                        toolCalls = turn.calls,
                        // 思考模式：带 tools 的后续请求必须回传 reasoning_content，否则接口 400
                        reasoningContent = turn.reasoningContent.ifBlank { null }
                    )
                    messages += assistantMessage
                    transcript += assistantMessage

                    // 2) 执行每个工具，把结果作为 tool 消息喂回去
                    //    （每条必须带 tool_call_id）
                    var produced = false
                    turn.calls.forEach { call ->
                        if (!seenCalls.add(call.name + "|" + FishToolkit.canonicalArgs(call.arguments))) {
                            val duplicate = LlmMessage(
                                role = "tool",
                                content = "（这个刚做过，结果在上面的消息里，不用重复做）",
                                toolCallId = call.id
                            )
                            messages += duplicate
                            transcript += duplicate
                            return@forEach
                        }

                        val tool = tools.firstOrNull { it.name == call.name }
                        val result = if (tool == null) {
                            "没有这个工具。"
                        } else {
                            runCatching { tool.executor(call.arguments) }
                                .getOrElse { "工具执行失败: ${it.message}" }
                        }

                        // set_mood 的参数就是状态词 —— 落盘，首页胶囊读的就是它
                        if (call.name == FishToolkit.TOOL_SET_MOOD) {
                            val mood = FishToolkit.stringArg(call.arguments, "mood").trim()
                            if (MoodStore.isAcceptableMood(mood)) {
                                moodStore.set(mood)
                            }
                        }
                        if (!isReadOnlyTool(call)) produced = true

                        val toolMessage = LlmMessage(
                            role = "tool",
                            content = clipToolResult(result, call.name),
                            toolCallId = call.id
                        )
                        messages += toolMessage
                        transcript += toolMessage
                        if (call.name == FishToolkit.TOOL_LOOK_IN_MIRROR) {
                            buildMirrorMessage()?.let {
                                messages += it
                                if (it.imageBase64 == null) transcript += it
                            }
                        }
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
                    is LlmTurn.Text -> {
                        finalReasoning = closing.reasoningContent.ifBlank { null }
                        closing.content
                    }
                    is LlmTurn.ToolCalls -> ""
                }
            }.getOrElse {
                android.util.Log.w("FishAgent", "收尾那一轮失败：${it.message}")
                ""
            }
        }

        AgentResult(
            text = finalText,
            error = null,
            reasoningContent = finalReasoning,
            transcript = transcript.toList()
        )
    }

    /** 第一轮：人格与记忆已由 FishBrain 放进 extraContext，这里直接生成用户可见回答。 */
    suspend fun runFirstTurn(
        userPrompt: String,
        extraContext: String,
        configOverride: AiConfig?,
        imageBase64: String?,
        imageMime: String,
        /** 真实多轮历史（含上轮隐藏 transcript 与历史图片重传），插在 system 与当前消息之间 */
        history: List<LlmMessage> = emptyList(),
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
        val messages = mutableListOf<LlmMessage>()
        messages += LlmMessage(
            "system",
            buildCoreSystemPrompt(
                CORE_FIRST_TURN_PROMPT,
                extraContext,
                pluginContext,
                tools,
                firstTurn = true
            )
        )
        // 真实多轮：历史里的 user / assistant（含 reasoning_content 与隐藏工具链）
        // 原样进 messages，不再扁平成 system 里的一段「最近对话」。
        if (history.isNotEmpty()) messages += history
        messages += LlmMessage("user", userPrompt, imageBase64 = imageBase64, imageMime = imageMime)
        FirstTurnLoop.run(
            model = LlmAgentTurnModel,
            config = config,
            messages = messages,
            tools = tools,
            // 每轮重建：这一轮里刚装的插件，下一轮就该有它的工具
            toolsForRound = { firstTurnTools() },
            isReadOnly = ::isReadOnlyTool,
            executeTool = { tool, call -> executeAgentTool(tools, call, tool) },
            extraMessagesForCall = { call, _ ->
                if (call.name == FishToolkit.TOOL_LOOK_IN_MIRROR) {
                    listOfNotNull(buildMirrorMessage())
                } else {
                    emptyList()
                }
            },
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
            append("你可以用下面这些工具了解情况（需要时直接调用，不用先问用户）：\n")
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
            append("\n\n你可以用下面这些工具（需要时直接调用，不用先问对方）：\n")
            append(toolLines)
            append("\n\n任务超过三步时，先用 set_plan 列出步骤，做完一步更新一次；")
            append("简单的事直接做，不要为了走流程多绕几轮。")
            append("\n\n【按需 Wiki，不重复累积】")
            append("提醒/唤醒、插件数据、自造工具配方与内心 OS、旅行、主动事件的详细规则用 context.wiki 读取；")
            append("插件开发规范用 plugin.guide，视觉范式用 plugin.skill。只在当前任务需要时读对应一篇。")
            append("旧会话细节用 chat_history 检索；当前对话摘要和记忆已经提供的内容不要重复查。")
            append("\n\n【插件边界】")
            append("发现对方需要新能力时，plugin.propose 的 name/plan 必须与本轮用户请求和已确认事实一致；")
            append("不得因为看到熬夜、待办等其它线索就临时换题。对方确认之后才动手写。")
            append("\n\n【本轮边界】")
            if (firstTurn) {
                append("这是第一轮，直接输出对方能看到的自然回复。")
                append("普通问候和闲聊可以直接回答；涉及对方的真实数据、状态或需要做事时，按需要用工具查清楚再回答。")
                append("要造新插件或改现有插件：这一轮只能 plugin.propose 提个提案，等对方点「让它做」，")
                append("之后会在后台 loop 里真正动手 —— 本轮工具表里没有草稿工具。")
                append("只是缺某个动作，或想把多步操作组合成顺手的工具：先用 host.describe 看宿主资源目录，")
                append("再用 tool.recipe.create 造一个工具配方（steps 可串联多个宿主接口），建好立即可用，不需要改 App。")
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
        FishToolkit.TOOL_LOOK_IN_MIRROR,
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
 * @param error 出错原因（成功时为 null）
 */
data class AgentResult(
    val text: String,
    val error: String?,
    /** 最终回复的推理内容，供下一轮历史回传 */
    val reasoningContent: String? = null,
    /** 本轮隐藏工具链（assistant tool_calls + tool 结果） */
    val transcript: List<LlmMessage> = emptyList()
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
