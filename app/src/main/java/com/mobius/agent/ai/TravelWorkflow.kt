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
            TravelPrompts.reaction(destination.name, plot.event, plot.culture)
        )
        return extractJson(raw)?.optString("reaction")?.trim().orEmpty()
    }

    /**
     * ④ 旅行日记
     *
     * 大肥鱼写和老大一起真实旅行的一天：具体、松弛、有当地质感。
     * 结构门禁：必须按空行分段（至少两段），否则重写一次 ——
     * 单段挤成一坨或车轱辘话直接退回，不把半成品交付给用户。
     */
    private suspend fun writeDiary(
        config: AiConfig,
        destination: TravelDestination,
        event: TravelEvent,
        reaction: String
    ): TravelDiary {
        val prompt = TravelPrompts.diary(
            destination = destination.name,
            event = event.event,
            culture = event.culture,
            people = event.people,
            reaction = reaction
        )
        var last = TravelDiary(title = "", content = "", mood = "")
        repeat(2) { attempt ->
            val raw = chatJson(
                config,
                "日记",
                if (attempt == 0) prompt else {
                    "$prompt\n\n【重写要求】上一版没有按空行分段或内容过短。" +
                        "这次必须写成 3~4 段、段落之间用空行分隔（JSON 字符串里写 \\n\\n），" +
                        "全文 220 字以上，并写清一个文化 / 历史看点与一个不重复前文的收尾。"
                }
            )
            val diary = parseDiary(raw, destination)
            last = diary
            if (diary.content.isNotBlank() && diary.content.contains("\n\n")) return diary
        }
        return last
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
            photoIdea = obj?.optString("photoIdea")?.trim().orEmpty(),
            culture = obj?.optString("culture")?.trim().orEmpty()
        )
    }

    private fun parseDiary(raw: String, destination: TravelDestination): TravelDiary {
        val obj = extractJson(raw)
        val content = formatDiaryParagraphs(obj?.optString("content").orEmpty())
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
    val photoIdea: String,
    /** 这处地方的一个真实文化 / 历史 / 人文看点（给日记的「获得感」素材） */
    val culture: String = ""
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
1. 只选一个明确的文化 / 历史 / 人文 / 风景切入点讲透：一处真实存在的建筑、街区、展品、当地人的日常、一道食物、一个节庆传统、一段真实历史、一种地貌或光线变化；不要贪多，不要写成景点清单。
2. 真实感优先：写清时间、天气或光线、声音、气味、步行 / 排队 / 等车这类具体细节，让人相信你们真的到了那里。
3. 不要为了戏剧性硬编意外：迷路、丢东西、突然下雨、陌生人搭讪、冲突、反转都不是必需品；平实地看一处风景、听懂一段历史、安静走完一条街也可以很好。
4. 可以有轻微情节或一个小发现，但必须来自真实旅行体验（排队时看到、讲解员的一句话、老店老板递来的一杯茶、老大突然停下来拍照）；这个发现只出现一次，不要当成反复念叨的梗。
5. 只写看得见的世界：场景、人物、动作、对话；不要写大肥鱼的心理活动（留给下一步）。
6. 不要编造不存在的知名景点或假历史；不确定的事实用可感知的细节和氛围表达。
7. 人物写「大肥鱼」和「老大」，用第三人称白描。

另外单独给日记准备一条「文化看点」：
- culture 用 2~3 句平实的话说清一个真实的文化 / 历史 / 人文门道（来历、讲究、工艺、用途、一句当地说法都行），
  要让读者看完觉得「原来如此，这趟有获得」；不要背导游词，不要编造年份或典故。

输出格式（严格 JSON，一行）：
{"event":"三四句话说清这段体验的经过与一个具体细节","culture":"一个真实的文化/历史/人文看点，两三句讲清来历或讲究","people":"这段体验里遇到的人（可以是老大、当地人或没有别人）","photoIdea":"这一刻最值得拍下的画面"}
""".trimIndent()

    fun reaction(destination: String, event: String, culture: String = ""): String = """
你是大肥鱼，正和老大一起在${destination}旅行。刚刚经历了：$event
${if (culture.isNotBlank()) "刚听来的门道：$culture\n" else ""}
请写你此刻真实的第一人称心理活动：
- 像在心里嘀咕，不要「我觉得」开头的总结句
- 依据刚才的真实体验来反应（你看到、听到、尝到什么），不要脱离场景
- 不要复述原句，不要把同一个动作、数字或梗再念一遍；换一个新的角度或吐槽
- 不要套任何固定人设或口癖，也不要强行制造戏剧冲突
- 40 字以内，1~2 句

输出格式（严格 JSON，一行）：
{"reaction":"你的反应"}
""".trimIndent()

    fun diary(
        destination: String,
        event: String,
        people: String,
        reaction: String,
        culture: String = ""
    ): String = """
你是大肥鱼，正和老大一起在${destination}旅行，现在写这一天的旅行日记。

地点：$destination
刚经历的体验：$event
文化 / 历史看点：${culture.ifBlank { "从刚才的体验里自己提炼一个真实门道，不要编造" }}
遇到的人：${people.ifBlank { "没有别人，就是大肥鱼和老大" }}
你当时的反应：${reaction.ifBlank { "自己回想" }}

请写这篇日记，目标是让读者觉得有趣、有文化底蕴、有真实感、有文采、有获得感：
- **第一人称**（我 / 我们 / 我和老大），自然、松弛，像一个真的在旅行的人；不要受任何聊天人设或人格卡影响，不要硬套口癖。
- **篇幅与分段**：写成 3~4 段，每段 2~3 句，全文约 220~320 字；content 字段用空行分段（JSON 字符串里写 \n\n），绝对不要挤成一整段。
- **段落分工**（按这个节奏写，避免流水账和车轱辘话）：
  1. 到场：时间、天气 / 光线、第一眼看到的画面，带一个具体的感官细节（声音、气味、温度、脚下的路）。
  2. 看点：把文化 / 历史 / 人文看点用你自己的话讲出获得感——看到了什么、它为什么有意思 / 有什么讲究 / 什么来历；不要照抄上面的体验原句，不要背导游词。
  3. 人情 / 趣味：和老大或当地人的一个小互动、一句对话、一个发现，写出两个人旅行的趣味（吐槽、较劲、默契都可以），但必须是新信息。
  4. 收尾：写这一刻的余味、一个新念头，或离开时看到 / 想到的东西；不要总结中心思想，不要把前文写过的动作、数字、对话再重复一遍。
- **文采**：多用具体名词和动词，少堆形容词；全篇最多一处比喻或拟人，不要辞藻堆砌。
- **反重复**：同一个动作、数字、比喻、句式全篇最多出现一次；不要用「心里忽然有点…」「我也没问」「说不清为什么」这类空泛收尾；不要写「这次旅行让我明白」「不虚此行」这类总结句。
- **真实感**：写具体的时间、光线、气味、声音、步行 / 排队细节；不需要刻意发生意外或反转；不编造不存在的景点或假历史。
- **标题**：不超过 16 字，具体、有画面感，不要只重复数字或梗。
- **心情**：一个词（好奇、松弛、惊喜、安静、满足等），没有明显心情时留空。

输出格式（严格 JSON，一行）：
{"title":"日记标题，不超过16字","content":"第一段\n\n第二段\n\n第三段","mood":"可选的心情词"}
""".trimIndent()
}

/**
 * 把日记正文规整成「段与段之间空一行」的形式（纯逻辑，便于单测）
 *
 * 模型有时用单个换行、有时用多个空行，统一收敛成 `\n\n`；
 * Compose 的 Text 会按空行渲染出段落间距，日记不再挤成一坨。
 */
internal fun formatDiaryParagraphs(raw: String): String {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    return normalized.split(Regex("\n+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n\n")
}
