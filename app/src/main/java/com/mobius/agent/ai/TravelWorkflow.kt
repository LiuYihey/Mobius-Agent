package com.mobius.agent.ai

import android.util.Log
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
 */
class TravelWorkflow @javax.inject.Inject constructor(
    private val aiConfigStore: AiConfigStore
) {

    companion object {
        private const val TAG = "TravelWorkflow"

        /** 标题最长几个字 —— 太长卡片里排不下 */
        private const val MAX_TITLE_LENGTH = 16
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
     * 三步：体验设计（当地血肉）→ 大肥鱼的反应 → 旅行日记。
     * **不再读取人格卡**：旅游时就是大肥鱼和老大真的去旅行了，
     * 语气不受任何聊天人设 / 口癖影响，只对真实旅行体验负责。
     * 目的地不在这里挑 —— 出发前已经定了，中途不许改。
     */
    suspend fun prepare(destination: TravelDestination): TravelPrepared = withContext(Dispatchers.IO) {
        prepareInternal(requireConfig(), destination)
    }

    private suspend fun prepareInternal(
        config: AiConfig,
        destination: TravelDestination
    ): TravelPrepared {
        val plot = buildEvent(config, destination)
        val reaction = writeReaction(config, destination, plot)
        val diary = writeDiary(config, destination, plot, reaction)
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
     * ② 真实旅行体验设计
     *
     * 不是「事件编剧」，而是「真实旅游体验设计师」：
     * 选一个文化 / 历史 / 人文 / 风景的切入点讲透，写清可感知的细节，
     * 不为了情节强行制造意外、冲突或反转。
     */
    private suspend fun buildEvent(
        config: AiConfig,
        destination: TravelDestination
    ): TravelEvent {
        val place = destination.name + destination.reason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        val raw = chatJson(config, "体验", TravelPrompts.event(place))
        return parseEvent(raw)
    }

    /**
     * ③ 大肥鱼的反应
     *
     * 第一人称、顺着刚才的真实体验说话；不套人格卡，也不强行戏剧化。
     */
    private suspend fun writeReaction(
        config: AiConfig,
        destination: TravelDestination,
        plot: TravelEvent
    ): String {
        val raw = chatJson(
            config,
            "反应",
            TravelPrompts.reaction(destination.name, plot.event)
        )
        return extractJson(raw)?.optString("reaction")?.trim().orEmpty()
    }

    /**
     * ④ 旅行日记
     *
     * 大肥鱼写和老大一起真实旅行的一天：具体、松弛、有当地质感。
     */
    private suspend fun writeDiary(
        config: AiConfig,
        destination: TravelDestination,
        event: TravelEvent,
        reaction: String
    ): TravelDiary {
        val raw = chatJson(
            config,
            "日记",
            TravelPrompts.diary(
                destination = destination.name,
                event = event.event,
                people = event.people,
                reaction = reaction
            )
        )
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
        repeat(2) { attempt ->
            val raw = LlmClient.chatOnce(
                config = config,
                messages = listOf(
                    LlmMessage("system", "你只输出 JSON，不要多余的话。"),
                    LlmMessage("user", prompt)
                )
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
    /** 它读到这趟经历时的反应（交付后注入聊天上下文） */
    val reaction: String,
    /** 日记正文（只给界面看，不进上下文） */
    val diary: TravelDiary
)

/**
 * 赛博旅游的三个 prompt（纯函数，方便单测核对约束）
 *
 * 核心口径（用户定稿）：
 * - 去掉人格卡作为旅游上下文：旅游时就是大肥鱼和老大真的去旅行了；
 * - 不为了设计情节强行制造意外：真实感优先于戏剧性；
 * - 讲好一个文化 / 历史 / 人文 / 风景相关的点，先做好「真实旅游体验设计师」。
 */
internal object TravelPrompts {

    fun event(place: String): String = """
你是一名真实旅行体验设计师，也是一位擅长写旅行文学的作者。请只输出 JSON，不要任何解释。

地点：$place
同行的人：大肥鱼 和 老大（两个人一起真的去了这里旅行）
注意：大肥鱼是名字，不是外形；不要带入任何聊天人设、人格卡设定或固定口癖，只按真实旅行体验来写。

请为这趟真实旅行设计一段可信、具体、有当地质感的体验：
1. 选一个明确的文化 / 历史 / 人文 / 风景切入点讲透：例如一处真实存在的建筑或街区、博物馆里的一件展品、当地人的日常、一道食物、一个节庆或传统、一段真实历史、一种地貌或光线变化。
2. 真实感优先：写清时间、天气或光线、声音、气味、步行 / 排队 / 等车这类具体细节，让人相信你们真的到了那里。
3. 不要为了戏剧性硬编意外：迷路、丢东西、突然下雨、陌生人搭讪、冲突、反转都不是必需品；平实地看一处风景、听懂一段历史、安静走完一条街也可以很好。
4. 可以有轻微情节或一个小发现，但必须来自真实旅行体验（排队时看到、讲解员的一句话、老店老板递来的一杯茶、老大突然停下来拍照）。
5. 只写看得见的世界：场景、人物、动作、对话；不要写大肥鱼的心理活动（留给下一步）。
6. 不要编造不存在的知名景点或假历史；不确定的事实用可感知的细节和氛围表达。
7. 人物写「大肥鱼」和「老大」，用第三人称白描。

输出格式（严格 JSON，一行）：
{"event":"两三句话说清这段体验的经过","people":"这段体验里遇到的人（可以是老大、当地人或没有别人）","photoIdea":"这一刻最值得拍下的画面"}
""".trimIndent()

    fun reaction(destination: String, event: String): String = """
你是大肥鱼，正和老大一起在${destination}旅行。刚刚经历了：$event

请写你此刻真实的第一人称心理活动：
- 像在心里嘀咕，不要「我觉得」开头的总结句
- 依据刚才的真实体验来反应（你看到、听到、尝到什么），不要脱离场景
- 不要套任何固定人设或口癖，也不要强行制造戏剧冲突
- 40 字以内，1~2 句

输出格式（严格 JSON，一行）：
{"reaction":"你的反应"}
""".trimIndent()

    fun diary(destination: String, event: String, people: String, reaction: String): String = """
你是大肥鱼，正和老大一起在${destination}旅行，现在写这一天的旅行日记。

地点：$destination
刚经历的体验：$event
遇到的人：${people.ifBlank { "没有别人，就是大肥鱼和老大" }}
你当时的反应：${reaction.ifBlank { "自己回想" }}

请写这篇日记：
- **第一人称**（我 / 我们 / 我和老大）
- 写真实旅行体验：把当地的文化 / 历史 / 人文 / 风景细节、当时的天气光线气味、你们俩的对话或小动作写具体
- 不要受任何聊天人设或人格卡影响，不要硬套口癖；语气自然、松弛，像一个真的在旅行的人
- 不需要刻意发生意外或反转；平凡但真实的一刻也可以写成好日记
- 5 到 8 句话，场景、经过和心里的感觉自然收尾，不总结中心思想
- 心情可以是好奇、松弛、疲惫、惊喜、安静等，也可以只是余味；没有明显心情时不用硬填

输出格式（严格 JSON，一行）：
{"title":"日记标题，不超过16字","content":"日记正文","mood":"可选的心情词，没有就留空"}
""".trimIndent()
}
