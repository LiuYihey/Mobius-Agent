package com.mobius.agent.ai

import android.content.Context
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.entity.AgentTimerEntity
import com.mobius.agent.data.local.entity.EventEntity
import com.mobius.agent.data.repository.FishRepository
import com.mobius.agent.data.repository.StatsRepositoryImpl
import com.mobius.agent.data.repository.TodoRepository
import com.mobius.agent.data.repository.UserProfileRepository
import com.mobius.agent.events.EventScheduler
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 大肥鱼可以自己调用的工具
 *
 * 用户要求（2026-11-18）：
 * > 「图3中吃的很饱的状态变更成大肥鱼自己选择的状态词汇，
 * > 大肥鱼可以选择自己的情绪和状态，这是一个大肥鱼可以使用的agent tool，
 * > 大肥鱼还有tool可以知道用户今天专注了多久，
 * > 同时使用本机哪些软件多长的时间，帮助用户复盘今日手机使用。
 * > 大肥鱼今天吃了多少饭也会记在心里，太久没吃饭了就会饿饿。」
 *
 * 为什么要做成 tool 而不是直接把数据塞进 prompt
 * ------------------------------------------------
 * 之前的做法（[WorldContextProvider.describe]）是把所有世界信息**一次性**
 * 拼成一段话塞进 system prompt。那是「我告诉你这些事实」，
 * 模型只能被动接收，状态词也是从固定四选一里挑。
 *
 * 做成 tool 之后：
 * - **模型自己决定要看什么**。问「我今天用手机多久」时它去调
 *   `app_usage`，问「我饿了没」时它去调 `meal_status`。
 *   不相关的工具不调，省 token 也省模型注意力。
 * - **状态词是模型自己写的**。`set_mood` 工具的参数就是状态词本身，
 *   模型根据它看到的事实挑一个合适的说法 ——
 *   不再是「吃得很饱 / 饿了 / 精神不错」这种机器词表。
 *
 * 工具调用的执行方是**本地代码**，不是模型 ——
 * 模型只能「请求」查数据，数据始终从本地 Room / UsageStats 出。
 */
data class FishTool(
    /** 工具名（英文，模型用） */
    val name: String,
    /** 给模型看的中文说明 */
    val description: String,
    /** 参数的 JSON Schema（OpenAI 兼容格式） */
    val parameters: JSONObject,
    /** 真正执行 */
    val executor: suspend (JSONObject) -> String
)

/**
 * 工具调用轮次里的一次调用
 */
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: JSONObject
)

/**
 * 一次模型回复的结果
 *
 * 模型可能只回文本，也可能回 tool_calls（要继续调工具）。
 */
sealed interface LlmTurn {
    /** 模型回了一段文本，没有要调工具 */
    data class Text(
        val content: String,
        /** 思考模式的推理内容；带 tools 的后续请求必须原样回传，否则接口 400 */
        val reasoningContent: String = ""
    ) : LlmTurn

    /** 模型要调工具 */
    data class ToolCalls(
        val calls: List<ToolCall>,
        /** 同一轮的推理内容，回传时必须带上 */
        val reasoningContent: String = ""
    ) : LlmTurn
}

/**
 * 大肥鱼的工具箱
 *
 * 目前提供四个工具：
 * - [TOOL_TODAY_FOCUS] 今天专注了多久
 * - [TOOL_APP_USAGE] 今天用了哪些 App、多久（手机使用复盘）
 * - [TOOL_MEAL_STATUS] 今天吃了多少饭、饿不饿
 * - [TOOL_SET_MOOD] 自己选一个状态词（写进状态胶囊）
 */
object FishToolkit {

    /** 今天专注了多久 */
    const val TOOL_TODAY_FOCUS = "today_focus"

    /** 今天的 App 使用情况 */
    const val TOOL_APP_USAGE = "app_usage"

    /** 今天的饭量 / 饿不饿 */
    const val TOOL_MEAL_STATUS = "meal_status"

    /** 自己选状态词 */
    const val TOOL_SET_MOOD = "set_mood"

    /** 今天还有什么没做完 */
    const val TOOL_TODO_STATUS = "todo_status"

    /** 读 / 改用户基本信息（城市、生日） */
    const val TOOL_PROFILE = "profile"

    /** 按需检索旧会话；不把全部历史重新塞回上下文 */
    const val TOOL_CHAT_HISTORY = "chat_history"

    /** 按需检索当前会话的工作日志 */
    const val TOOL_WORK_HISTORY = "work_history"

    /** 按需读取场景 / 数据接口 Wiki */
    const val TOOL_CONTEXT_WIKI = "context.wiki"

    /** 设一条事件提醒 */
    const val TOOL_SET_REMINDER = "set_reminder"

    /** 查看用户的事件提醒（拿 id、时间、重复规则） */
    const val TOOL_REMINDER_LIST = "reminder_list"

    /** 修改已有的事件提醒 */
    const val TOOL_REMINDER_UPDATE = "reminder_update"

    /** 删除已有的事件提醒 */
    const val TOOL_REMINDER_DELETE = "reminder_delete"

    /** 自己决定下一次什么时候被唤醒（可以挂多个） */
    const val TOOL_SET_WAKEUP = "set_wakeup"

    /** 看自己挂了哪些 timer */
    const val TOOL_TIMER_LIST = "timer_list"

    /** 取消一个 timer */
    const val TOOL_TIMER_CANCEL = "timer_cancel"

    /** 查经期记录和预测（重新推理用） */
    const val TOOL_CYCLE_STATUS = "cycle_status"

    /** 复杂任务的轻量计划（只写给自己看） */
    const val TOOL_SET_PLAN = "set_plan"

    /** 后台任务值得汇报时的唯一可见出口，内容已经是用户口吻。 */
    const val TOOL_REPORT_TO_USER = "report_to_user"

    /** 自己生成一张图（自拍 / 画别的），生成后直接发进聊天 */
    const val TOOL_GENERATE_IMAGE = "generate_image"

    /** 照镜子：看自己当前的参考图，了解自己现在的形象 */
    const val TOOL_LOOK_IN_MIRROR = "look_in_mirror"

    /** 往人类与大肥鱼共用的长期记忆记事本里写一条 */
    const val TOOL_MEMORY_WRITE = "memory_write"

    /** 换一句首页气泡里的心里话（内心 OS） */
    const val TOOL_SET_INNER_THOUGHT = "set_inner_thought"

    /** 内置工具名（自造工具配方上线时不能和它们撞名） */
    val BUILTIN_TOOL_NAMES: Set<String> = setOf(
        TOOL_TODAY_FOCUS, TOOL_APP_USAGE, TOOL_MEAL_STATUS, TOOL_SET_MOOD, TOOL_TODO_STATUS,
        TOOL_PROFILE, TOOL_CHAT_HISTORY, TOOL_WORK_HISTORY, TOOL_CONTEXT_WIKI,
        TOOL_SET_REMINDER, TOOL_REMINDER_LIST, TOOL_REMINDER_UPDATE, TOOL_REMINDER_DELETE,
        TOOL_SET_WAKEUP, TOOL_TIMER_LIST, TOOL_TIMER_CANCEL, TOOL_CYCLE_STATUS, TOOL_SET_PLAN,
        TOOL_REPORT_TO_USER, TOOL_GENERATE_IMAGE, TOOL_LOOK_IN_MIRROR, TOOL_MEMORY_WRITE,
        TOOL_SET_INNER_THOUGHT
    )

    /** 空 schema（无参数工具用）—— 没有必填项就别写 `required`（写了也必须是数组，见 [normalizeSchema]） */
    private fun emptySchema(): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject())

    /**
     * 构造工具箱
     *
     * @param context 用于读 UsageStats
     * @param statsRepository 读专注时长
     * @param fishRepository 读饭量 / 好感度
     * @param worldProvider 采集 App 使用情况
     */
    fun build(
        context: Context,
        statsRepository: StatsRepositoryImpl,
        fishRepository: FishRepository,
        worldProvider: WorldContextProvider,
        todoRepository: TodoRepository,
        userProfileRepository: UserProfileRepository,
        eventDao: EventDao,
        eventScheduler: EventScheduler,
        timerScheduler: TimerScheduler,
        cycleDao: com.mobius.agent.data.local.dao.CycleDao,
        cyclePredictor: com.mobius.agent.events.CyclePredictor,
        chatHistorySearch: suspend (String) -> String = { "历史检索不可用。" },
        contextWiki: suspend (String) -> String = { "没有这个 Wiki 条目。" }
    ): List<FishTool> = listOf(
        FishTool(
            name = TOOL_CHAT_HISTORY,
            description = "按关键词检索真实聊天原文，**本段对话和别的会话都会搜**。" +
                "对方问「我们前面在讨论 X 吗」「上次说的那个插件」这类问题时必须调用 —— " +
                "上下文窗口只留最近 20 条，早些的原文只有这里能拿到；传入关键词，返回少量相关原文。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "query",
                        JSONObject()
                            .put("type", "string")
                            .put("description", "具体关键词，例如 论文、答辩、维生素、京都")
                    )
                )
                .put("required", org.json.JSONArray().put("query")),
            executor = { args ->
                val query = FishToolkit.stringArg(args, "query").trim()
                if (query.isBlank()) "请给一个具体关键词。" else chatHistorySearch(query)
            }
        ),
        FishTool(
            name = TOOL_CONTEXT_WIKI,
            description = "按需读取某类工具或场景的详细说明，避免把所有接口文档常驻上下文。" +
                "topic 可选：reminder、plugin_data、travel、proactive；不确定时先读 index。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "topic",
                        JSONObject()
                            .put("type", "string")
                            .put("description", "index / reminder / plugin_data / travel / proactive")
                    )
                )
                .put("required", org.json.JSONArray().put("topic")),
            executor = { args -> contextWiki(FishToolkit.stringArg(args, "topic").trim()) }
        ),
        FishTool(
            name = TOOL_TODAY_FOCUS,
            description = "查用户今天总共专注了多久。返回分钟数、几段、以及最长的一段。",
            parameters = emptySchema(),
            executor = {
                val millis = statsRepository.getTodayFocusDurationMillis()
                val minutes = TimeUnit.MILLISECONDS.toMinutes(millis)
                buildString {
                    append("今天一共专注了 ")
                    if (minutes == 0L) append("还没满一分钟")
                    else append("$minutes 分钟")
                    append("。")
                }
            }
        ),
        FishTool(
            name = TOOL_APP_USAGE,
            description = "查用户今天用了哪些 App、各用了多久。用来帮用户复盘手机使用情况。",
            parameters = emptySchema(),
            executor = {
                val usage = worldProvider.collectAppUsage()
                if (usage.isEmpty()) {
                    "今天还没查到 App 使用记录（可能没给「使用情况访问」权限）。"
                } else {
                    val total = usage.sumOf { it.durationMillis }
                    val totalMin = TimeUnit.MILLISECONDS.toMinutes(total)
                    buildString {
                        append("今天总共用了手机 $totalMin 分钟，前几名是：")
                        usage.take(5).forEach {
                            append(" ${it.appName} ${TimeUnit.MILLISECONDS.toMinutes(it.durationMillis)} 分钟")
                        }
                        append("。")
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_MEAL_STATUS,
            description = "查大肥鱼自己今天吃了多少饭、距上次吃饭多久了、饿不饿。",
            parameters = emptySchema(),
            executor = {
                val todayFeeds = fishRepository.getTodayFeedCount()
                val state = fishRepository.getCurrentFishState()
                val lastFed = state?.lastFedAt ?: 0L
                val hours = if (lastFed <= 0L) {
                    -1L
                } else {
                    TimeUnit.MILLISECONDS.toHours(System.currentTimeMillis() - lastFed)
                }
                buildString {
                    append("今天吃了 $todayFeeds 顿。")
                    if (hours < 0) {
                        // 从没喂过是新伙伴的正常初始状态，不算饿 ——
                        // 和 FishStateEngine.isHungry / WorldContextProvider 的判定保持一致，
                        // 否则模型会照这句话一开口就讨饭。
                        append("你还没吃过东西，不过现在不饿。")
                    } else {
                        append("距上次吃饭过了 $hours 小时，")
                        append(if (state?.let { FishStateEngine.isHungry(it, System.currentTimeMillis()) } == true) {
                            "你已经饿了。"
                        } else {
                            "还不饿。"
                        })
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_SET_MOOD,
            description = "给自己定一个此刻的状态词，会显示在首页的状态胶囊上。" +
                "用你自己的话，比如「吃撑了」「有点想你」「困得睁不开眼」。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "mood",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "此刻的状态词，2~6 个字")
                        )
                )
                .put("required", org.json.JSONArray().put("mood")),
            executor = { args ->
                val mood = stringArg(args, "mood").trim()
                when {
                    mood.isEmpty() -> "没给状态词。"
                    !MoodStore.isAcceptableMood(mood) ->
                        "这个状态词太长了，缩到 ${MoodStore.MAX_MOOD_LENGTH} 个字以内再给我。"
                    else -> "好，就叫「$mood」。"
                }
            }
        ),
        FishTool(
            name = TOOL_TODO_STATUS,
            description = "查用户今天的待办：哪些还没做完、哪些做完了。" +
                "催用户之前先查一下，别催错事。",
            parameters = emptySchema(),
            executor = {
                val undone = todoRepository.getTodayUndone()
                val all = todoRepository.getToday()
                if (all.isEmpty()) {
                    "用户今天没写任何待办。"
                } else {
                    buildString {
                        append("今天一共 ${all.size} 件事，做完了 ${all.size - undone.size} 件。")
                        if (undone.isNotEmpty()) {
                            append("还没做完的是：")
                            undone.take(5).forEach { append(" ${it.content}") }
                            append("。")
                        }
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_PROFILE,
            description = "查或改用户的基本信息（所在城市、生日、称呼、自我介绍）。" +
                "不传参数 = 读；传了字段才改。改完会返回最新的一条。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "city",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "所在城市，例如「杭州」")
                        )
                        .put(
                            "birthdayMonth",
                            JSONObject()
                                .put("type", "integer")
                                .put("description", "生日月份 1-12")
                        )
                        .put(
                            "birthdayDay",
                            JSONObject()
                                .put("type", "integer")
                                .put("description", "生日日期 1-31")
                        )
                        .put(
                            "nickname",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "用户希望你叫他什么")
                        )
                        .put(
                            "aboutMe",
                            JSONObject()
                                .put("type", "string")
                                .put("description", "用户的一段自我介绍")
                        )
                )
                .put("required", org.json.JSONArray()),
            executor = { args ->
                val city = stringArg(args, "city").trim()
                val month = if (args.has("birthdayMonth")) args.optInt("birthdayMonth") else 0
                val day = if (args.has("birthdayDay")) args.optInt("birthdayDay") else 0

                if (city.isNotEmpty()) userProfileRepository.setCity(city)
                if (month in 1..12 && day in 1..31) {
                    userProfileRepository.setBirthday(month, day)
                }
                // 空白串（含 JSON null 变成的 "null"）不覆盖原值：模型没给内容就不该把用户填的清掉
                stringArg(args, "nickname").trim().takeIf { it.isNotEmpty() }
                    ?.let { userProfileRepository.setNickname(it) }
                stringArg(args, "aboutMe").trim().takeIf { it.isNotEmpty() }
                    ?.let { userProfileRepository.setAboutMe(it) }

                val profile = userProfileRepository.get()
                val profileCity = profile?.city.orEmpty()
                buildString {
                    append("所在城市：")
                    if (profileCity.isBlank()) append("还没填。") else append("$profileCity。")
                    val m = profile?.birthdayMonth
                    val d = profile?.birthdayDay
                    if (m != null && d != null) {
                        append("生日：$m 月 $d 日。")
                    } else {
                        append("生日还没填。")
                    }
                    val nickname = profile?.nickname.orEmpty()
                    if (nickname.isNotBlank()) append("称呼：$nickname。")
                    val about = profile?.aboutMe.orEmpty()
                    if (about.isNotBlank()) append("自我介绍：$about")
                }
            }
        ),
        FishTool(
            name = TOOL_SET_REMINDER,
            description = "给用户设一条事件提醒（生日、交房租、约会、X 分钟后做某事……）。" +
                "**用户让你到点提醒他时必须用这个**；只在嘴上答应、不建事件，到点不会有任何消息。" +
                "相对时间用 afterMinutes（例如 10）；绝对时刻用 at（「yyyy-MM-dd HH:mm」或毫秒时间戳）；" +
                "repeat 可选 none/daily/yearly/monthly；notifyBeforeMin 是提前多少分钟。到点你会用自己的话说一句。" +
                "创建成功会返回提醒 id；之后要改时间/内容用 reminder_update，要取消用 reminder_delete，不确定 id 先 reminder_list。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("title", JSONObject().put("type", "string").put("description", "提醒什么事"))
                        .put(
                            "afterMinutes",
                            JSONObject().put("type", "integer")
                                .put("description", "多少分钟后提醒，例如 10 / 30 / 120")
                        )
                        .put("at", JSONObject().put("type", "string").put("description", "yyyy-MM-dd HH:mm 或毫秒时间戳"))
                        .put("repeat", JSONObject().put("type", "string").put("description", "none / daily / yearly / monthly"))
                        .put("note", JSONObject().put("type", "string").put("description", "交给你的上下文"))
                        .put("notifyBeforeMin", JSONObject().put("type", "integer").put("description", "提前多少分钟"))
                )
                .put("required", org.json.JSONArray().put("title")),
            executor = { args ->
                val title = stringArg(args, "title").trim()
                if (title.isEmpty()) return@FishTool "需要 title"
                val rawAt = stringArg(args, "at").trim()
                val afterMinutes = args.optInt("afterMinutes", 0)

                val now = System.currentTimeMillis()
                val target = when {
                    rawAt.isNotEmpty() -> parseReminderTime(rawAt)
                        ?: return@FishTool "时间看不懂，用「yyyy-MM-dd HH:mm」、毫秒时间戳，或直接给 afterMinutes"

                    afterMinutes > 0 -> now + afterMinutes * 60_000L
                    else -> return@FishTool "给我 afterMinutes（多少分钟后），或者 at（具体时刻）"
                }
                if (target <= now) return@FishTool "这个时间已经过去了，换一个"

                val lead = args.optInt("notifyBeforeMin", 0).coerceIn(0, 7 * 24 * 60)
                val repeat = stringArg(args, "repeat").trim().let {
                    if (it in listOf(
                            EventEntity.REPEAT_NONE,
                            EventEntity.REPEAT_DAILY,
                            EventEntity.REPEAT_YEARLY,
                            EventEntity.REPEAT_MONTHLY
                        )
                    ) it else EventEntity.REPEAT_NONE
                }
                val note = stringArg(args, "note").takeIf { it.isNotBlank() }

                val id = eventDao.insert(
                    EventEntity(
                        title = title,
                        kind = EventEntity.KIND_CUSTOM,
                        atMillis = target - lead * 60_000L,
                        repeatRule = repeat,
                        notifyBeforeMin = lead,
                        note = note,
                        ownerPluginId = null,
                        createdBy = "agent"
                    )
                )
                eventScheduler.scheduleAllAsync()
                "好，记下了：$title（提醒 #$id，${formatWakeTime(target)}" +
                    (if (repeat != EventEntity.REPEAT_NONE) "，按 ${repeatLabel(repeat)} 重复" else "") + "）。"
            }
        ),
        FishTool(
            name = TOOL_REMINDER_LIST,
            description = "看用户现在记着哪些事件提醒（不是 agent 自己的 timer）：返回每条提醒的 id、标题、" +
                "下次触发时间、重复规则、提前量、备注。修改或删除提醒前先用它拿到 id。",
            parameters = emptySchema(),
            executor = {
                val events = eventDao.getAll().filter { it.atMillis > 0 }
                if (events.isEmpty()) {
                    "现在没有记着的提醒。"
                } else {
                    events.joinToString("\n") { event ->
                        buildString {
                            append("#${event.id}「${event.title}」${formatWakeTime(event.atMillis)}")
                            if (event.repeatRule != EventEntity.REPEAT_NONE) {
                                append("（${repeatLabel(event.repeatRule)}）")
                            }
                            if (event.notifyBeforeMin > 0) append(" 提前${event.notifyBeforeMin}分钟")
                            if (event.kind == EventEntity.KIND_CYCLE) append(" [经期自动推算]")
                            if (!event.note.isNullOrBlank()) append(" —— ${event.note}")
                        }
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_REMINDER_UPDATE,
            description = "修改一条已经存在的事件提醒：按 id（推荐，先用 reminder_list 查）或完整标题定位。" +
                "只传要改的字段，没传的保持原值；改时间用 afterMinutes（从现在起多少分钟后）或 at（「yyyy-MM-dd HH:mm」或毫秒时间戳）；" +
                "repeat 可选 none/daily/yearly/monthly；note 传空串可清空备注。经期提醒由经期记录自动推算，不能直接改。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("id", JSONObject().put("type", "integer").put("description", "提醒 id，从 reminder_list 看"))
                        .put("title", JSONObject().put("type", "string").put("description", "新标题；不传保持原样"))
                        .put("afterMinutes", JSONObject().put("type", "integer").put("description", "改成多少分钟后提醒"))
                        .put("at", JSONObject().put("type", "string").put("description", "改成具体时刻：yyyy-MM-dd HH:mm 或毫秒时间戳"))
                        .put("repeat", JSONObject().put("type", "string").put("description", "none / daily / yearly / monthly"))
                        .put("note", JSONObject().put("type", "string").put("description", "交给你的上下文，空串清空"))
                        .put("notifyBeforeMin", JSONObject().put("type", "integer").put("description", "提前多少分钟"))
                )
                .put("required", org.json.JSONArray()),
            executor = { args ->
                val event = resolveReminder(eventDao, args)
                    ?: return@FishTool "没找到这条提醒；先用 reminder_list 看 id。"
                if (event.kind == EventEntity.KIND_CYCLE) {
                    return@FishTool "经期提醒是按经期记录自动推算的，不能直接改；要调整请改经期记录。"
                }
                val now = System.currentTimeMillis()
                val oldTarget = event.atMillis + event.notifyBeforeMin * 60_000L
                val rawAt = stringArg(args, "at").trim()
                val afterMinutes = args.optInt("afterMinutes", 0)
                val newTarget = when {
                    rawAt.isNotEmpty() -> parseReminderTime(rawAt)
                        ?: return@FishTool "时间看不懂，用「yyyy-MM-dd HH:mm」、毫秒时间戳，或给 afterMinutes"
                    afterMinutes > 0 -> now + afterMinutes * 60_000L
                    else -> oldTarget
                }
                if (newTarget <= now) return@FishTool "这个时间已经过去了，换一个"
                val newLead = if (args.has("notifyBeforeMin")) {
                    args.optInt("notifyBeforeMin", 0).coerceIn(0, 7 * 24 * 60)
                } else {
                    event.notifyBeforeMin
                }
                val newRepeat = if (args.has("repeat")) {
                    normalizeEventRepeat(stringArg(args, "repeat"), event.repeatRule)
                } else {
                    event.repeatRule
                }
                val newTitle = stringArg(args, "title").trim().ifBlank { event.title }
                val newNote = if (args.has("note")) stringArg(args, "note").trim().ifBlank { null } else event.note
                val newAt = newTarget - newLead * 60_000L
                eventDao.updateEvent(event.id, newTitle, newAt, newRepeat, newLead, newNote)
                eventScheduler.scheduleAllAsync()
                "改好了：提醒 #${event.id}「$newTitle」${formatWakeTime(newTarget)}" +
                    (if (newRepeat != EventEntity.REPEAT_NONE) "，按 ${repeatLabel(newRepeat)} 重复" else "") +
                    (if (newLead > 0) "，提前${newLead}分钟" else "") + "。"
            }
        ),
        FishTool(
            name = TOOL_REMINDER_DELETE,
            description = "删掉一条已经存在的事件提醒：按 id（推荐，先用 reminder_list 查）或完整标题定位；标题匹配到多条会让你改用 id。" +
                "经期提醒由经期记录自动推算，不能直接删。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("id", JSONObject().put("type", "integer").put("description", "提醒 id"))
                        .put("title", JSONObject().put("type", "string").put("description", "提醒的完整标题"))
                )
                .put("required", org.json.JSONArray()),
            executor = { args ->
                val rawId = args.optLong("id", 0L)
                val rawTitle = stringArg(args, "title").trim()
                val event = when {
                    rawId > 0L -> eventDao.getById(rawId)
                    rawTitle.isNotEmpty() -> {
                        val matches = eventDao.getAll().filter { it.title.trim() == rawTitle && it.atMillis > 0 }
                        when {
                            matches.isEmpty() -> null
                            matches.size > 1 -> return@FishTool(
                                "有 ${matches.size} 条都叫「$rawTitle」，请先 reminder_list 看 id，再用 id 指定删哪一条。"
                            )
                            else -> matches.first()
                        }
                    }
                    else -> return@FishTool "给我提醒 id，或者完整标题。"
                } ?: return@FishTool "没有找到这条提醒；先用 reminder_list 看 id。"
                if (event.kind == EventEntity.KIND_CYCLE) {
                    return@FishTool "经期提醒是按经期记录自动推算的，不能直接删；要取消请调整经期记录。"
                }
                eventScheduler.cancel(event.id)
                eventDao.deleteById(event.id)
                eventScheduler.scheduleAllAsync()
                "删掉了提醒 #${event.id}「${event.title}」。"
            }
        ),
        FishTool(
            name = TOOL_SET_WAKEUP,
            description = "给自己挂一个 timer：到点醒来看看情况（不是给用户的提醒）。" +
                "**可以挂很多个** —— 一件事需要「提前几天关心 + 到点提醒 + 之后回访」时，" +
                "就分别挂三个各管一段，别都挤在一个里。" +
                "用户要的提醒一律用 set_reminder。" +
                "name 给这个 timer 起个名字（会显示在工作区，也方便你自己认）；" +
                "reason 是你留给自己醒来时的由头。" +
                "name / reason 里提到对方时，用当前称呼，不要用历史消息里的旧名字。" +
                "afterMinutes 传分钟数，例如 60；也可以用 at 传「yyyy-MM-dd HH:mm」或毫秒时间戳；" +
                "repeat 可选 none/hourly/hourly:N（每 N 小时，例如 hourly:2）/daily/weekly/monthly/yearly。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "name",
                            JSONObject().put("type", "string")
                                .put("description", "timer 的名字，例如「看看对方开始学习没」")
                        )
                        .put(
                            "afterMinutes",
                            JSONObject().put("type", "integer")
                                .put("description", "多少分钟后醒来，例如 30 / 60 / 180")
                        )
                        .put(
                            "at",
                            JSONObject().put("type", "string")
                                .put("description", "固定时刻：yyyy-MM-dd HH:mm 或毫秒时间戳")
                        )
                        .put(
                            "reason",
                            JSONObject().put("type", "string")
                                .put("description", "为什么这个时刻醒来，给自己留个由头")
                        )
                        .put(
                            "repeat",
                            JSONObject().put("type", "string")
                                .put("description", "none / hourly / hourly:N（每 N 小时）/ daily / weekly / monthly / yearly")
                        )
                )
                .put("required", org.json.JSONArray()),
            executor = { args ->
                val reason = stringArg(args, "reason").trim()
                val name = stringArg(args, "name").trim()
                    .ifBlank { reason }
                    .ifBlank { "看看情况" }
                val finalReason = reason.ifBlank { name }
                val at = stringArg(args, "at").trim()
                val minutes = args.optInt("afterMinutes", 0)
                val repeat = normalizeTimerRepeat(stringArg(args, "repeat"))

                val timer = when {
                    at.isNotEmpty() -> parseReminderTime(at)?.let {
                        timerScheduler.setAt(it, name, finalReason, repeat)
                    }

                    minutes > 0 -> timerScheduler.setAfter(minutes, name, finalReason, repeat)
                    else -> null
                }

                if (timer == null) {
                    "没看懂时间。给我 afterMinutes（分钟数），或者 at（yyyy-MM-dd HH:mm / 毫秒时间戳）。"
                } else {
                    "好，${formatWakeTime(timer.atMillis)} 以「${timer.name}」再醒来（timer #${timer.id}）。" +
                        if (repeat != AgentTimerEntity.REPEAT_NONE) "之后${timerRepeatLabel(repeat)}重复。" else ""
                }
            }
        ),
        FishTool(
            name = TOOL_TIMER_LIST,
            description = "看自己现在挂着哪些 timer（名字、到点时刻、由头）。挂重复的之前先看一眼。",
            parameters = emptySchema(),
            executor = {
                val pending = timerScheduler.pending()
                if (pending.isEmpty()) {
                    "现在没有挂着任何 timer。"
                } else {
                    pending.joinToString("\n") { timer ->
                        "#${timer.id}「${timer.name}」${formatWakeTime(timer.atMillis)}" +
                            (if (timer.repeatRule != AgentTimerEntity.REPEAT_NONE) "（${timer.repeatRule}）" else "") +
                            " —— ${timer.reason}"
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_TIMER_CANCEL,
            description = "取消一个自己挂的 timer：给 id（从 timer_list 里看），或者给 name 取消同名的。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("id", JSONObject().put("type", "integer").put("description", "timer 的 id"))
                        .put("name", JSONObject().put("type", "string").put("description", "timer 的名字"))
                )
                .put("required", org.json.JSONArray()),
            executor = { args ->
                val id = args.optLong("id", 0L)
                val name = stringArg(args, "name").trim()
                when {
                    id > 0L -> if (timerScheduler.cancel(id)) "取消掉了 timer #$id。" else "没有这个还挂着的 timer。"
                    name.isNotEmpty() -> {
                        val count = timerScheduler.cancelByName(name)
                        if (count > 0) "取消了 $count 个叫「$name」的 timer。" else "没有叫「$name」的 timer。"
                    }

                    else -> "给我 id 或者 name。"
                }
            }
        ),
        FishTool(
            name = TOOL_CYCLE_STATUS,
            description = "查经期记录和预测：最近几次的日期、周期长度、平均周期、下一次预计哪天、" +
                "以及已经排好的提醒。用户刚填了新的经期记录时，先用它重新推理，再决定要不要改提醒。",
            parameters = emptySchema(),
            executor = {
                val records = cycleDao.recent(6)
                if (records.isEmpty()) {
                    "还没有经期记录。"
                } else {
                    val next = cyclePredictor.nextStartMillis()
                    val nextText = next?.let { formatWakeTime(it) } ?: "算不出来"
                    buildString {
                        appendLine("平均周期 ${cyclePredictor.averageLength()} 天，下一次预计：$nextText。")
                        appendLine("最近的记录（从新到旧）：")
                        records.forEach { record ->
                            appendLine(
                                "- ${record.startDate} 开始，持续 ${record.periodDays} 天，" +
                                    "距上次 ${record.cycleLength} 天"
                            )
                        }
                        append("已经排好的提醒：")
                        val events = eventDao.getAll().filter { it.kind == EventEntity.KIND_CYCLE }
                        if (events.isEmpty()) {
                            append("（还没有）")
                        } else {
                            events.forEach { event ->
                                append("\n- 「${event.title}」${formatWakeTime(event.atMillis)}")
                            }
                        }
                    }
                }
            }
        ),
        FishTool(
            name = TOOL_SET_PLAN,
            description = "复杂任务（三步以上）先列计划：steps 是步骤，done 是已经做完几步。" +
                "只写给自己看，用来盯住进度；简单的事不用调。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "steps",
                            JSONObject()
                                .put("type", "array")
                                .put("items", JSONObject().put("type", "string"))
                                .put("description", "按顺序的步骤，一步一句")
                        )
                        .put(
                            "done",
                            JSONObject().put("type", "integer")
                                .put("description", "已经做完几步，从 0 开始")
                        )
                )
                .put("required", org.json.JSONArray().put("steps")),
            executor = { args ->
                val array = args.optJSONArray("steps")
                val steps = buildList {
                    if (array != null) {
                        for (i in 0 until array.length()) {
                            array.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                        }
                    }
                }
                if (steps.isEmpty()) {
                    "steps 是空的，把步骤列出来。"
                } else {
                    val done = args.optInt("done", 0).coerceIn(0, steps.size)
                    buildString {
                        append("计划：")
                        steps.forEachIndexed { index, step ->
                            append("${index + 1}) $step")
                            if (index < done) append("（已完成）")
                            append(" ")
                        }
                        val next = steps.getOrNull(done)
                        if (next == null) {
                            append("\n全部做完了，收尾。")
                        } else {
                            append("\n现在做第 ${done + 1} 步：$next")
                        }
                    }
                }
            }
        )
    )

    /** 后台 loop 的终止工具：做完之后把结果告诉用户。 */
    fun reportToUserTool(): FishTool = FishTool(
        name = TOOL_REPORT_TO_USER,
        description = "后台任务做完（或卡住）时调用，把结果告诉用户。" +
            "content 是一到两句已经组织好的中文，只说必要结果；没做完就如实说卡在哪。",
        parameters = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject().put(
                    "content",
                    JSONObject().put("type", "string")
                        .put("description", "追加到聊天里的结果汇报；不要写工具名、id 或自检数字")
                )
            )
            .put("required", org.json.JSONArray().put("content")),
        executor = { "汇报已加入聊天。" }
    )

    private suspend fun resolveReminder(eventDao: EventDao, args: JSONObject): EventEntity? {
        val id = args.optLong("id", 0L)
        if (id > 0L) return eventDao.getById(id)
        val title = stringArg(args, "title").trim()
        if (title.isEmpty()) return null
        val matches = eventDao.getAll().filter { it.title.trim() == title && it.atMillis > 0 }
        return matches.singleOrNull()
    }

    private fun normalizeEventRepeat(raw: String, fallback: String): String {
        val value = raw.trim()
        return if (value in listOf(
                EventEntity.REPEAT_NONE,
                EventEntity.REPEAT_DAILY,
                EventEntity.REPEAT_YEARLY,
                EventEntity.REPEAT_MONTHLY
            )
        ) value else fallback
    }

    private fun repeatLabel(rule: String): String = when (rule) {
        EventEntity.REPEAT_DAILY -> "每天"
        EventEntity.REPEAT_MONTHLY -> "每月"
        EventEntity.REPEAT_YEARLY -> "每年"
        EventEntity.REPEAT_CYCLE -> "按周期"
        else -> ""
    }

    /** timer 重复规则：none / hourly / hourly:N / daily / weekly / monthly / yearly */
    private fun normalizeTimerRepeat(raw: String): String {
        val value = raw.trim().lowercase().replace(" ", "")
        val hourlyStep = AgentTimerEntity.hourlyStepMillis(value)
        return when {
            value in listOf(
                AgentTimerEntity.REPEAT_NONE,
                AgentTimerEntity.REPEAT_DAILY,
                AgentTimerEntity.REPEAT_WEEKLY,
                AgentTimerEntity.REPEAT_MONTHLY,
                AgentTimerEntity.REPEAT_YEARLY
            ) -> value
            hourlyStep > 0L -> value
            else -> AgentTimerEntity.REPEAT_NONE
        }
    }

    private fun timerRepeatLabel(rule: String): String = when (rule) {
        AgentTimerEntity.REPEAT_HOURLY -> "每小时"
        AgentTimerEntity.REPEAT_DAILY -> "每天"
        AgentTimerEntity.REPEAT_WEEKLY -> "每周"
        AgentTimerEntity.REPEAT_MONTHLY -> "每月"
        AgentTimerEntity.REPEAT_YEARLY -> "每年"
        else -> {
            val hours = AgentTimerEntity.hourlyStepMillis(rule) / (60L * 60L * 1000L)
            if (hours > 0L) "每 $hours 小时" else "按 $rule "
        }
    }

    /** 解析提醒时间：毫秒数 / yyyy-MM-dd HH:mm / yyyy-MM-dd */
    private fun parseReminderTime(raw: String): Long? {
        if (raw.isBlank()) return null
        raw.toLongOrNull()?.let { return it }

        val normalized = raw.replace(' ', 'T')
        return runCatching {
            java.time.LocalDateTime.parse(normalized)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull() ?: runCatching {
            java.time.LocalDate.parse(raw)
                .atTime(9, 0)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /** 给模型回一句人话时刻：今天只报时分，跨天带月日 */
    private fun formatWakeTime(at: Long): String {
        val now = java.util.Calendar.getInstance()
        val target = java.util.Calendar.getInstance().apply { timeInMillis = at }
        val sameDay = now.get(java.util.Calendar.YEAR) == target.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == target.get(java.util.Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "M月d日 HH:mm"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault())
            .format(java.util.Date(at))
    }

    /**
     * 上线工具名
     *
     * 接口对 `tools[].function.name` 的格式要求是 `^[a-zA-Z0-9_-]+$`，
     * 而插件工具名带点号（`todo.add`、`plugin.draft.open`）—— 直接发过去，
     * MiniMax 会整条请求 400：`Invalid 'tools[1].function.name'`。
     * 这里统一把点号等非法字符换成下划线；模型回传时再用 [realToolName] 换回来。
     */
    fun wireToolName(name: String): String = name.replace(Regex("[^A-Za-z0-9_-]"), "_")

    /**
     * 真实工具名 → 上线名（去重）
     *
     * 两个工具撞到同一个上线名（`todo.add` 和 `todo_add`）时，
     * 后一个补 `_2`、`_3` —— 接口不接受重名工具。
     */
    fun wireNames(tools: List<FishTool>): Map<String, String> {
        val used = mutableSetOf<String>()
        val out = LinkedHashMap<String, String>()
        tools.forEach { tool ->
            val base = wireToolName(tool.name)
            var wire = base
            var n = 2
            while (!used.add(wire)) {
                wire = "${base}_$n"
                n++
            }
            out[tool.name] = wire
        }
        return out
    }

    /**
     * 模型回传的工具名换回真实工具名
     *
     * 先按去重后的上线名精确匹配；再兜一层「两种写法都认」——
     * 提示词里提到真实名时，模型有时会照着真实名调。
     */
    fun realToolName(returned: String, tools: List<FishTool>): String {
        wireNames(tools).entries.firstOrNull { it.value == returned }?.let { return it.key }
        return tools.firstOrNull { wireToolName(it.name) == wireToolName(returned) }?.name ?: returned
    }

    /**
     * 取字符串参数
     *
     * org.json 的 `optString` 会把 JSON `null` 变成字符串 `"null"` ——
     * 模型漏参数时写 `"mood": null`，状态词就变成「null」了。这里统一按空串处理。
     */
    fun stringArg(args: JSONObject, name: String): String =
        if (args.isNull(name)) "" else args.optString(name)

    /**
     * 工具参数的规范化字符串（键按字典序排，嵌套对象同理）
     *
     * 去重靠它：同一组参数只是键序不同（`{"a":1,"b":2}` vs `{"b":2,"a":1}`），
     * 规范化后是同一个字符串，才算「同一个调用」，不会重复执行第二遍。
     */
    fun canonicalArgs(args: JSONObject): String = buildString { appendCanonical(this, args) }

    private fun appendCanonical(sb: StringBuilder, value: Any?) {
        when (value) {
            is JSONObject -> {
                sb.append('{')
                value.keys().asSequence().toList().sorted().forEachIndexed { index, key ->
                    if (index > 0) sb.append(',')
                    sb.append(key).append(':')
                    appendCanonical(sb, value.opt(key))
                }
                sb.append('}')
            }

            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    appendCanonical(sb, value.opt(i))
                }
                sb.append(']')
            }

            else -> sb.append(value?.toString() ?: "null")
        }
    }

    /**
     * 把工具的 parameters 收拾成标准 JSON Schema
     *
     * 严格校验的接口（MiniMax 原生路径、各种网关）会逐字段查，
     * `required` 必须是**字符串数组**，写成 `{}` 直接整条请求 400：
     * `Invalid schema for function 'today_focus': at '/required': {} is not of type "array"`。
     *
     * 这里统一兜底，递归处理每一层：
     * - `required` 不是数组 / 是空数组 → 整个去掉（JSON Schema 里没有它就等于「无必填项」）；
     * - 顶层保证 `type=object` + `properties` 是对象；
     * - 嵌套对象、数组里的对象都按同样规则走一遍。
     *
     * 不管工具是内置的、插件 agent 的，还是插件 manifest 里用户自己写的，
     * 出口只有这一处，发出去的 schema 一定合规。
     */
    fun normalizeSchema(schema: JSONObject?): JSONObject {
        val out = normalizeNode(schema)
        if (out.opt("type") == null) out.put("type", "object")
        if (out.opt("properties") !is JSONObject) out.put("properties", JSONObject())
        return out
    }

    private fun normalizeNode(node: JSONObject?): JSONObject {
        val src = node ?: JSONObject()
        val out = JSONObject()
        for (key in src.keys().asSequence().toList()) {
            val value = src.opt(key)
            when {
                key == "required" -> {
                    val arr = value as? org.json.JSONArray
                    val names = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.opt(it) as? String }
                    if (names.isNotEmpty()) out.put("required", org.json.JSONArray(names))
                }
                value is JSONObject -> out.put(key, normalizeNode(value))
                value is org.json.JSONArray -> out.put(key, normalizeArray(value))
                else -> out.put(key, value)
            }
        }
        return out
    }

    private fun normalizeArray(arr: org.json.JSONArray): org.json.JSONArray {
        val out = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            out.put(if (v is JSONObject) normalizeNode(v) else v)
        }
        return out
    }

    /** 工具清单转成 OpenAI 兼容的 tools 数组（名字上线、schema 规范化） */
    fun toJsonSchema(tools: List<FishTool>): org.json.JSONArray {
        val names = wireNames(tools)
        val array = org.json.JSONArray()
        tools.forEach { tool ->
            array.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", names.getValue(tool.name))
                            .put("description", tool.description)
                            .put("parameters", normalizeSchema(tool.parameters))
                    )
            )
        }
        return array
    }
}
