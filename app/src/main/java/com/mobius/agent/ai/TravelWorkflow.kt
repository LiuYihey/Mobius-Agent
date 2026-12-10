package com.mobius.agent.ai

import android.util.Log
import com.mobius.agent.data.FishOutfit
import com.mobius.agent.data.PersonaProfile
import com.mobius.agent.travel.GeoTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 赛博旅游工作流
 *
 * 大肥鱼出门旅行的「导演组」—— 三个角色分工把一趟旅行攒出来。
 *
 * ## 为什么拆三个角色
 *
 * 一个 prompt 扛「去哪 + 发生什么 + 它怎么反应」三件事，质量会塌 ——
 * 出来的东西千篇一律，像填空题。拆开之后：
 * - **目的地 Agent** 只管挑地方
 * - **事件构造器** 只管用第三人称把那个地方白描成一件看得见的具体的事
 * - **角色 Agent** 只管以它的视角把这件事讲出来（先反应，再写日记）
 *
 * 事件和反应分开是为了**随机性**：世界先白描出来，它怎么理解、怎么反应
 * 是另一层，组合起来每趟都不一样。
 *
 * 三个都是「短 prompt + 短输出」，一次旅行的 token 花费是可控的。
 *
 * ## token 与真实性的平衡
 *
 * - 三次调用**全是短输出**（几十到一两百字），不是长篇大论
 * - 中间两步**不传历史**，只传上一步的结果 —— 上下文短，费用低
 * - 目的地由**模型自己选**（不是本地模板库），所以每趟都不一样
 * - 去过的地方会降低权重 —— 不会每次都去同一个地方
 * - 装扮牵引冷暖倾向 —— 冬装往北走，常服往南走
 */
class TravelWorkflow @javax.inject.Inject constructor(
    private val aiConfigStore: AiConfigStore
) {

    companion object {
        private const val TAG = "TravelWorkflow"

        /** 标题最长几个字 —— 太长卡片里排不下 */
        private const val MAX_TITLE_LENGTH = 16

        /**
         * 旅行工作流单次调用的 token 上限
         *
         * 不能沿用聊天配置的 1024：MiniMax-M3.1-Flash 这类**推理模型**
         * 会先花几百到一两千 token 思考，1024 时 finish_reason=length，
         * content 直接是空串（实测「事件」步骤必空）。
         * 事件 / 日记这两步的思考更长（实测事件步骤烧满 4096 还没写正文），
         * 所以给到 8192 —— 思考 + JSON 都留足空间。
         */
        private const val JSON_MAX_TOKENS = 8192

        /**
         * 旅行三步的读超时
         *
         * 推理模型一次要跑一两分钟，聊天那条 120s 的读超时会把它掐掉
         * （实测筹备直接失败、走规则文案）。筹备有 10 分钟窗口，放宽到 5 分钟。
         */
        private const val JSON_READ_TIMEOUT_MS = 300_000
    }

    /**
     * 跑一趟完整的旅行（手动触发 / 游历本里的「现在就去」）
     *
     * 自动触发的那条路不走这里 —— 见 [prepare]：
     * 目的地由用户或它在出发前就定了，筹备阶段只跑 plot → reaction → 日记。
     */
    suspend fun runTrip(
        outfit: FishOutfit,
        visited: List<String>,
        persona: PersonaProfile,
        city: String? = null
    ): TravelStory = withContext(Dispatchers.IO) {
        val config = requireConfig()

        // ── ① 目的地：本地加权随机，不消耗模型调用 ──
        val destination = randomDestination(city, visited)

        // ── ②③④ 筹备：情节 → 反应 → 日记 ──
        val prepared = prepareInternal(config, destination, outfit, persona)

        TravelStory(
            title = prepared.diary.title.ifBlank { destination.name },
            destination = destination.name,
            content = prepared.diary.content,
            mood = prepared.diary.mood,
            people = prepared.plot.people,
            photoIdea = prepared.plot.photoIdea
        )
    }

    /** 本地随机目的地与距离档位；去过的地方只降权，不禁用。 */
    private fun randomDestination(city: String?, visited: List<String>): TravelDestination {
        val point = GeoTable.randomDestination(city, visited)
        val from = GeoTable.find(city)
        return TravelDestination(
            name = point.name,
            reason = "",
            suggestedMinutes = from?.let {
                GeoTable.suggestMinutes(GeoTable.distanceKm(it, point))
            }
        )
    }

    /**
     * 用户手动输入地点时，让 agent 估一个赛博旅行档位。
     * 已知坐标优先本地距离；未知趣味地点由模型给出合理分钟数。
     */
    suspend fun suggestDuration(
        destination: String,
        city: String?
    ): TravelDurationSuggestion = withContext(Dispatchers.IO) {
        val config = requireConfig()
        val prompt = """
你是赛博旅行的时长策划。只输出 JSON，不要解释。
用户当前城市：${city?.ifBlank { "未知" } ?: "未知"}
目的地：$destination

这是压缩时间的赛博旅行，不是现实交通导航。五个档位只能是 20、30、40、50、60：
20 = 周边城市；30 = 国内远端或邻近地区；40 = 短途跨国；
50 = 东南亚、海岛或更远的地方；60 = 极地、跨洲或地球另一端。
距离示例（以杭州为参照）：上海约 180km → 20；北京约 1120km → 30；
京都约 1550km → 40；巴厘岛约 4500km → 50；格陵兰约 9500km → 60。
如果是「二舅家」这类无法定位但有故事感的地点，按 40–60 的中档处理。
输出：{"minutes":40,"reason":"一句不超过 24 字的理由"}
minutes 只能是上述五个整数之一。
        """.trimIndent()
        val raw = chatJson(config, "旅行时长", prompt)
        val obj = extractJson(raw)
        val minutes = GeoTable.normalizeTier(parseMinutes(obj, raw))
        TravelDurationSuggestion(
            minutes = minutes,
            reason = obj?.optString("reason")?.trim().orEmpty()
        )
    }

    /**
     * 筹备一趟已经定好目的地的旅行
     *
     * 三步不变：plot（当地血肉）→ reaction（她读到这趟经历的反应）→ 日记。
     * 目的地不在这里挑 —— 出发前已经定了，中途不许改。
     */
    suspend fun prepare(
        destination: TravelDestination,
        outfit: FishOutfit,
        persona: PersonaProfile
    ): TravelPrepared = withContext(Dispatchers.IO) {
        prepareInternal(requireConfig(), destination, outfit, persona)
    }

    private suspend fun prepareInternal(
        config: AiConfig,
        destination: TravelDestination,
        outfit: FishOutfit,
        persona: PersonaProfile
    ): TravelPrepared {
        val plot = buildEvent(config, destination, outfit, persona)
        val reaction = writeReaction(config, destination, plot, outfit, persona)
        val diary = writeDiary(config, destination, plot, reaction, persona)
        return TravelPrepared(
            destination = destination,
            plot = plot,
            reaction = reaction,
            diary = diary
        )
    }

    private fun requireConfig(): AiConfig {
        val config = aiConfigStore.config.value
        if (!config.isValid) {
            throw AiException("没有配置 AI，无法开始旅行")
        }
        return config
    }

    /**
     * 事件步用的人设：只交代名字、性格和称呼
     *
     * 事件是第三人称白描，模型只要知道出场的是谁、怎么称呼同行的人；
     * 语气是后面两步的事。**不传 identity** —— 实测把整段自我定位塞进来，
     * 推理模型会把预算全烧在「它到底是谁」上（8k token 还没写正文）。
     */
    private fun personaForEvent(persona: PersonaProfile): String = """
名字：${persona.name}
性格：${persona.traits}
它称呼同行的人为「${persona.userAlias}」
""".trimIndent()

    /** 反应 / 日记步用的人设：带上说话风格，语气才和聊天里是同一只鱼 */
    private fun personaForVoice(persona: PersonaProfile): String = """
名字：${persona.name}
它是谁：${persona.identity}
性格：${persona.traits}
说话风格：${persona.speechStyle}
它称呼对方为「${persona.userAlias}」
""".trimIndent()

    /**
     * ② 事件构造器
     *
     * 把「冰岛」变成「它在冰岛的黑沙滩上遇到了一只把自己埋在沙里的海豹」。
     *
     * 这一步是**上帝视角的第三人称白描** —— 只写看得见的世界（场景、人物、
     * 动作、对话、意外），它心里怎么想留给下一步。要求里塞了当地的风土人情、
     * 历史、传说、景点，事件才有血肉。
     */
    private suspend fun buildEvent(
        config: AiConfig,
        destination: TravelDestination,
        outfit: FishOutfit,
        persona: PersonaProfile
    ): TravelEvent {
        val place = destination.name + destination.reason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        val prompt = """
你是一个旅行文学的「事件编剧」。请只输出 JSON，不要任何解释。

地点：$place
出场角色：
${personaForEvent(persona)}
它穿着${outfit.displayName}（${outfit.description}）。

请围绕这个地点，用**上帝视角、第三人称**白描一件它在那里真实可能遇到的小事。
要求：
1. 要有当地的血肉 —— 风土人情、历史背景、有趣的传说、具体的景点或当地人
2. 要小而具体，不要「看风景」这种空话，最好有一个人或一个意外
3. 要有人物 —— 它遇到了谁
4. 只写看得见的世界：场景、人物、动作、对话、意外
5. 逻辑要连贯：起因、转折、结果要接得上

输出格式（严格 JSON，一行）：
{"event":"两三句话说清这件小事的经过","people":"它遇到的人","photoIdea":"这一刻拍什么"}
""".trimIndent()

        val raw = chatJson(config, "事件", prompt)

        return parseEvent(raw)
    }

    /**
     * ③ 角色反应
     *
     * 这一步是**它以自己的视角看世界**：看到场景、遇到的人和刚发生的事之后，
     * 心里怎么想、嘴上怎么说、手上怎么做。
     *
     * 交付后整段注入聊天上下文，用户追问「那边冷不冷」时，
     * 它带着这份反应继续聊，而不是重新编一遍。
     */
    private suspend fun writeReaction(
        config: AiConfig,
        destination: TravelDestination,
        plot: TravelEvent,
        outfit: FishOutfit,
        persona: PersonaProfile
    ): String {
        val prompt = """
你是下面这个角色。你刚看到、经历了下面这件事，请写出你此刻的心理活动和具体反应。

角色：
${personaForVoice(persona)}
地点：${destination.name}
刚发生的事：${plot.event}
你穿着${outfit.displayName}。

要求：
- 第一人称，像在心里嘀咕，不要「我觉得」开头的总结句
- 写你**怎么看这件事**：心里怎么想、嘴上怎么说、手上怎么做
- 40 字以内，1~2 句
- 用你自己的语气，符合人设

输出格式（严格 JSON，一行）：
{"reaction":"你的反应"}
""".trimIndent()

        val raw = chatJson(config, "反应", prompt)
        return extractJson(raw)?.optString("reaction")?.trim().orEmpty()
    }

    /**
     * ④ 角色 Agent
     *
     * 用第一人称写成日记。
     *
     * 日记是写给自己看的，可以比平时聊天舒展 —— 场景、经过、心里的起伏都写出来，
     * 但别写成作文。同时把心情和遇到的人单独摘出来，供日记本展示。
     */
    private suspend fun writeDiary(
        config: AiConfig,
        destination: TravelDestination,
        event: TravelEvent,
        reaction: String,
        persona: PersonaProfile
    ): TravelDiary {
        val prompt = """
你是下面这个角色，现在在写自己的旅行日记：

角色：
${personaForVoice(persona)}
地点：${destination.name}
刚发生的事：${event.event}
遇到的人：${event.people.ifBlank { "没遇到什么人" }}
你当时的反应：${reaction.ifBlank { "自己回想" }}

请写这篇日记：
- **第一人称**（我 / 我们）
- 用你自己的语气，符合上面的人设；日记是写给自己看的，可以比平时聊天舒展
- 篇幅可以比原来舒展一些，5 到 8 句话就够：把场景、经过和心里的起伏写出来，别铺陈成作文
- 从具体经历和当时的反应自然收尾，不总结中心思想
- 逻辑要连贯：事情怎么来的、怎么变的、怎么收的，前后要接得上
- 心情可以是疲惫、惊喜、想家、释然、好奇等，也可以只是余味；没有明显心情时不用硬填

输出格式（严格 JSON，一行）：
{"title":"日记标题，不超过${MAX_TITLE_LENGTH}字","content":"日记正文","mood":"可选的心情词，没有就留空"}
""".trimIndent()

        val raw = chatJson(config, "日记", prompt)

        return parseDiary(raw, destination)
    }

    // ── 解析 ──

    /**
     * 跑一次「只输出 JSON」的短调用
     *
     * 模型偶尔会返回空内容（实测偶发一次，后面的日记就退化成通用模板）。
     * 空内容重试一次 —— 只在失败时多花一次 token，正常路径不加钱。
     */
    private suspend fun chatJson(config: AiConfig, step: String, prompt: String): String {
        // 推理模型要留够思考空间，否则 content 会是空串（见 JSON_MAX_TOKENS）
        val jsonConfig = if (config.maxTokens < JSON_MAX_TOKENS) {
            config.copy(maxTokens = JSON_MAX_TOKENS)
        } else {
            config
        }
        repeat(2) { attempt ->
            val raw = LlmClient.chatOnce(
                config = jsonConfig,
                messages = listOf(
                    LlmMessage("system", "你只输出 JSON，不要多余的话。"),
                    LlmMessage("user", prompt)
                ),
                readTimeoutMs = JSON_READ_TIMEOUT_MS
            )
            if (raw.isNotBlank()) return raw
            Log.w(TAG, "$step 步骤返回空内容（第 ${attempt + 1} 次）")
        }
        return ""
    }

    /** JSON 字段优先；即使模型把 JSON 写坏或给出 45 这类数字，也能恢复并收敛到五档。 */
    private fun parseMinutes(obj: JSONObject?, raw: String): Int? {
        val jsonValue = obj?.optInt("minutes")?.takeIf { it > 0 }
            ?: obj?.optString("minutes")?.toIntOrNull()
        if (jsonValue != null) return jsonValue
        return Regex("\"minutes\"\\s*:\\s*\"?(\\d{1,3})").find(raw)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?:minutes|建议时长|时长)\\D{0,20}(\\d{1,3})")
                .find(raw)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun parseEvent(raw: String): TravelEvent {
        val obj = extractJson(raw)
        return TravelEvent(
            event = obj?.optString("event")?.trim().orEmpty(),
            people = obj?.optString("people")?.trim().orEmpty(),
            photoIdea = obj?.optString("photoIdea")?.trim().orEmpty()
        )
    }

    private fun parseDiary(raw: String, destination: TravelDestination): TravelDiary {
        val obj = extractJson(raw)
        val content = obj?.optString("content")?.trim().orEmpty()
        return TravelDiary(
            title = obj?.optString("title")?.trim().orEmpty().take(MAX_TITLE_LENGTH),
            content = content,
            mood = obj?.optString("mood")?.trim().orEmpty()
        )
    }

    /**
     * 从模型输出里抠出 JSON
     *
     * 模型经常在 JSON 外面套一层 ```json 或者加两句解释，
     * 所以这里找第一个 `{` 和最后一个 `}` 之间的部分。
     */
    private fun extractJson(raw: String): JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) {
            Log.w(TAG, "模型输出里没有 JSON：$raw")
            return null
        }
        return runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrElse {
            Log.w(TAG, "JSON 解析失败：$raw")
            null
        }
    }
}

/**
 * 目的地
 */
data class TravelDestination(
    /** 地点名 */
    val name: String,
    /** 为什么想去 */
    val reason: String,
    /** agent 建议的五档时长；null 表示交给本地距离计算 */
    val suggestedMinutes: Int? = null
)

/** 手动输入目的地时的时长建议。 */
data class TravelDurationSuggestion(
    val minutes: Int?,
    val reason: String
)

/**
 * 旅行中发生的事件
 */
data class TravelEvent(
    /** 发生了什么（第三人称白描，不含心理活动） */
    val event: String,
    /** 遇到了谁 */
    val people: String,
    /** 如果这一刻要拍照，会拍什么 */
    val photoIdea: String
)

/**
 * 角色写的日记
 */
data class TravelDiary(
    /** 标题 */
    val title: String,
    /** 正文 */
    val content: String,
    /** 心情 */
    val mood: String
)

/**
 * 一趟旅行筹备出来的全部素材
 */
data class TravelPrepared(
    val destination: TravelDestination,
    /** 故事情节（当地血肉 / 人物 / 拍照构想） */
    val plot: TravelEvent,
    /** 她读到这趟经历时的反应（交付后注入聊天上下文） */
    val reaction: String,
    /** 日记正文（只给界面看，不进上下文） */
    val diary: TravelDiary
)

/**
 * 一趟旅行攒出来的素材
 */
data class TravelStory(
    /** 日记标题 */
    val title: String,
    /** 目的地 */
    val destination: String,
    /** 日记正文（第一人称） */
    val content: String,
    /** 她的心情 */
    val mood: String,
    /** 遇到的人 */
    val people: String,
    /** 生图的画面构想（自拍 / 他拍 / 漫画） */
    val photoIdea: String
)
