package com.mobius.agent.ai

/**
 * 记忆事实筛选与人称规范化。
 *
 * 纯 Kotlin、无 Android 依赖，可直接运行 JVM 测试。
 * 新记忆只接收可识别的稳定事实；旧记录只做可靠转换，无法解析时保留原文。
 */
object MemoryFactNormalizer {

    const val PROMPT_PERSON_RULE =
        "人称约定：对方=用户，你=大肥鱼；这些是关于对方的事实，不要说成你自己。"

    private const val MIN_LENGTH = 4
    private const val MAX_LENGTH = 40

    private enum class Person { FIRST, SECOND, THIRD }

    private enum class FactType {
        IDENTITY,
        NAME,
        RESIDENCE,
        PREFERENCE,
        HABIT,
        ONGOING,
        EDUCATION,
        STUDY,
        AGE,
        BIRTHDAY,
        PROFILE,
        EMPLOYMENT
    }

    private data class Rule(
        val prefix: String,
        val type: FactType,
        /** 前缀本身即可构成完整事实，例如“我在找工作”。 */
        val standalone: Boolean = false,
        /** 是否允许后缀；“我熬夜了”不能被当成稳定习惯。 */
        val allowSuffix: Boolean = true
    )

    /** 只匹配句首，长前缀优先。 */
    private val RULES = listOf(
        Rule("我的名字叫", FactType.NAME),
        Rule("我的名字是", FactType.NAME),
        Rule("我的生日是", FactType.BIRTHDAY),
        Rule("我的生日在", FactType.BIRTHDAY),
        Rule("我的工作是", FactType.PROFILE),
        Rule("我的专业是", FactType.PROFILE),
        Rule("我的生日", FactType.BIRTHDAY),
        Rule("我的工作", FactType.PROFILE),
        Rule("我的专业", FactType.PROFILE),
        Rule("我最近在准备", FactType.ONGOING),
        Rule("我最近在学", FactType.STUDY),
        Rule("我最近在读", FactType.EDUCATION),
        Rule("我最近在找工作", FactType.ONGOING, standalone = true),
        Rule("我最近在实习", FactType.ONGOING, standalone = true),
        Rule("我最近在", FactType.ONGOING),
        Rule("我正在准备", FactType.ONGOING),
        Rule("我正在学", FactType.STUDY),
        Rule("我正在读", FactType.EDUCATION),
        Rule("我在准备", FactType.ONGOING),
        Rule("我在找工作", FactType.ONGOING, standalone = true),
        Rule("我在面试", FactType.ONGOING, standalone = true),
        Rule("我在实习", FactType.ONGOING, standalone = true),
        Rule("我在做", FactType.ONGOING),
        Rule("我在学", FactType.STUDY),
        Rule("我在读", FactType.EDUCATION),
        Rule("我工作在", FactType.RESIDENCE),
        Rule("我住在", FactType.RESIDENCE),
        Rule("我最喜欢", FactType.PREFERENCE),
        Rule("我不喜欢", FactType.PREFERENCE),
        Rule("我不能吃", FactType.PREFERENCE),
        Rule("我受不了", FactType.PREFERENCE),
        Rule("我从来不", FactType.HABIT),
        Rule("我从不", FactType.HABIT),
        Rule("我习惯于", FactType.HABIT),
        Rule("我习惯", FactType.HABIT),
        Rule("我每天", FactType.HABIT),
        Rule("我每晚", FactType.HABIT),
        Rule("我每周", FactType.HABIT),
        Rule("我每个", FactType.HABIT),
        Rule("我通常", FactType.HABIT),
        Rule("我一般", FactType.HABIT),
        Rule("我平时", FactType.HABIT),
        Rule("我平常", FactType.HABIT),
        Rule("我总是", FactType.HABIT),
        Rule("我经常", FactType.HABIT),
        Rule("我一直", FactType.HABIT),
        Rule("我长期", FactType.HABIT),
        Rule("我熬夜", FactType.HABIT, standalone = true, allowSuffix = false),
        Rule("我加班", FactType.HABIT, standalone = true, allowSuffix = false),
        Rule("我早起", FactType.HABIT, standalone = true, allowSuffix = false),
        Rule("我上班", FactType.HABIT, standalone = true, allowSuffix = false),
        Rule("我下班", FactType.HABIT, standalone = true, allowSuffix = false),
        Rule("我最爱", FactType.PREFERENCE),
        Rule("我喜欢", FactType.PREFERENCE),
        Rule("我讨厌", FactType.PREFERENCE),
        Rule("我不爱", FactType.PREFERENCE),
        Rule("我不怕", FactType.PREFERENCE),
        Rule("我怕", FactType.PREFERENCE),
        Rule("我不吃", FactType.PREFERENCE),
        Rule("我忌口", FactType.PREFERENCE, standalone = true),
        Rule("我打算", FactType.ONGOING),
        Rule("我今年", FactType.AGE),
        Rule("我生日是", FactType.BIRTHDAY),
        Rule("我生日在", FactType.BIRTHDAY),
        Rule("我生日", FactType.BIRTHDAY),
        Rule("我叫", FactType.NAME),
        Rule("我学", FactType.STUDY),
        Rule("我刚离职", FactType.EMPLOYMENT, standalone = true, allowSuffix = false),
        Rule("我裸辞", FactType.EMPLOYMENT, standalone = true, allowSuffix = false),
        Rule("我是", FactType.IDENTITY)
    ).sortedByDescending { it.prefix.length }

    private val QUESTION_MARKERS = listOf(
        "吗", "什么", "怎么", "怎样", "为什么", "如何", "是否",
        "是不是", "有没有", "能不能", "可不可以", "该不该", "要不要",
        "哪里", "哪儿", "哪个", "哪些", "谁", "多少", "几岁", "几点",
        "几个", "干嘛", "干什么", "做什么"
    )

    private val TRANSIENT_MARKERS = listOf(
        "今天", "今晚", "昨天", "明天", "后天", "刚才", "刚刚",
        "这次", "那次", "这回", "那回", "这周", "本周", "上周", "下周",
        "这个月", "上个月", "下个月", "后来", "然后", "接着", "于是"
    )

    private val COMPLETED_ACTION_MARKERS = listOf(
        "发过", "发给", "发送", "告诉", "买过", "去过", "做过", "看过",
        "吃过", "喝过", "写过", "读过", "听过", "说过", "参加过",
        "面试过", "工作过", "住过", "学过", "做完", "写完", "看完",
        "吃完", "喝完", "买完", "忙完"
    )

    private val IMMEDIATE_ACTION_MARKERS = listOf(
        "吃饭", "早饭", "午饭", "晚饭", "做饭", "洗澡", "睡觉",
        "出门", "回家", "看电视", "玩手机", "打游戏", "写作业", "做作业"
    )

    private val EDUCATION_MARKERS = listOf(
        "研", "本科", "硕士", "博士", "大学", "学院", "学校", "学位",
        "大一", "大二", "大三", "大四"
    )

    private val IDENTITY_MARKERS = listOf(
        "学生", "研究生", "博士", "硕士", "本科", "大学生", "中学生",
        "小学生", "老师", "教师", "教授", "医生", "护士", "工程师",
        "程序员", "开发者", "设计师", "画家", "作家", "编辑", "记者",
        "律师", "会计", "审计", "警察", "军人", "消防员", "司机",
        "厨师", "服务员", "工人", "农民", "商人", "老板", "经理",
        "总监", "主管", "职员", "公务员", "自由职业", "创业者",
        "创始人", "主播", "博主", "模特", "演员", "歌手", "工作者",
        "男生", "女生", "男孩", "女孩", "男人", "女人", "普通人",
        "爸爸", "妈妈", "父亲", "母亲", "哥哥", "姐姐", "弟弟",
        "妹妹", "朋友", "同学", "同事", "室友", "邻居", "用户",
        "玩家", "猫奴", "铲屎官"
    )

    private val NON_IDENTITY_WORDS = listOf(
        "工作", "事情", "东西", "问题", "消息", "微信", "邮件", "作业",
        "任务", "方案", "文件", "图片", "视频", "礼物", "快递",
        "大肥鱼", "助手", "机器人", "人工智能", "模型"
    )

    private val STABLE_TRAIT_MARKERS = listOf(
        "喜欢", "爱", "讨厌", "怕", "习惯", "经常", "总是", "从不", "每天"
    )

    private val UNSAFE_NAME_CHARS = charArrayOf(
        '给', '把', '被', '让', '帮', '替', '向', '去', '来', '做',
        '吃', '看', '听', '说', '读', '写', '买', '送', '拿', '放',
        '跑', '跳', '打', '骂', '哭', '笑', '我', '你', '他', '她', '它'
    )

    private val EVENT_PREFIXES = listOf("给", "把", "被", "让", "帮", "替", "向")
    private val WHITESPACE = Regex("\\s+")
    private val AGE = Regex("(\\d{1,3}|[一二三四五六七八九十百两零〇]{1,4})岁?")

    /**
     * 严格规范化新事实；无法确认时返回 null。
     * 已规范化的“对方……”允许幂等通过，供 extract → remember 复用。
     */
    fun normalizeNewFact(raw: String): String? = normalize(raw, allowSecondPerson = true)

    fun normalizeForStorage(raw: String): String? = normalizeNewFact(raw)

    /** 旧记录展示/注入：可靠转换，无法解析时原样返回。 */
    fun normalizeForDisplay(raw: String): String {
        if (raw.trimStart().startsWith("对方")) return raw
        return normalize(raw, allowSecondPerson = true) ?: raw
    }

    fun normalizeLegacy(raw: String): String = normalizeForDisplay(raw)

    /** 查重键：统一人称、标点和空白，兼容新旧人称混存。 */
    fun duplicateKey(raw: String): String {
        val compact = normalizeForDisplay(raw).filter { it.isLetterOrDigit() }
        return compact
            .removePrefix("对方")
            .removePrefix("我")
            .removePrefix("你")
    }

    private fun normalize(raw: String, allowSecondPerson: Boolean): String? {
        val text = prepare(raw) ?: return null
        if (text.length !in MIN_LENGTH..MAX_LENGTH || isQuestion(text)) return null

        val person = detectPerson(text, allowSecondPerson) ?: return null
        val firstPersonText = when (person) {
            Person.FIRST -> text
            Person.SECOND -> "我" + text.substring(1)
            Person.THIRD -> "我" + text.substring(2)
        }

        val allergySuffix = allergySuffix(firstPersonText)
        val rule: Rule
        var body: String
        if (allergySuffix != null) {
            rule = Rule("我", FactType.PREFERENCE)
            body = allergySuffix
        } else {
            rule = RULES.firstOrNull { firstPersonText.startsWith(it.prefix) } ?: return null
            body = firstPersonText.substring(rule.prefix.length)
        }

        if (body.endsWith("了") && allowsChangeParticle(rule.type)) {
            body = body.dropLast(1)
        }
        if (body.isBlank() && !rule.standalone) return null
        if (body.isNotEmpty() && !rule.allowSuffix) return null

        val factText = rule.prefix + body
        if (!isSafeTemporalFact(factText, rule.type)) return null
        if (!isValidBody(rule.type, body)) return null

        return toThirdPerson(
            factText = factText,
            person = person,
            standalone = body.isBlank() && rule.standalone
        )
    }

    private fun prepare(raw: String): String? {
        if (raw.isBlank() || raw.any { it == '?' || it == '？' || it == '\n' || it == '\r' }) {
            return null
        }

        var text = raw.trim()
        text = text.trimEnd('。', '！', '!', '；', ';', '，', ',', '、').trim()
        if (text.isEmpty()) return null
        if (text.drop(1).any { it in "，,。！!；;、" }) return null
        return WHITESPACE.replace(text, " ").trim()
    }

    private fun isQuestion(text: String): Boolean {
        if (text.endsWith("吗") || text.endsWith("呢")) return true
        if (QUESTION_MARKERS.any { text.contains(it) }) {
            // “我喜欢什么都试试”是陈述句；不能因“什么”一律误杀。
            val embeddedIndefinite = text.contains("什么都") ||
                text.contains("什么也") || text.contains("什么都会")
            if (!embeddedIndefinite) return true
        }
        return text.endsWith("么") || text.endsWith("吧")
    }

    private fun detectPerson(text: String, allowSecondPerson: Boolean): Person? = when {
        text.startsWith("我") -> Person.FIRST
        text.startsWith("对方") -> Person.THIRD
        allowSecondPerson && text.startsWith("你") -> Person.SECOND
        else -> null
    }

    /** 返回“我”之后的过敏描述；不是明确过敏句时返回 null。 */
    private fun allergySuffix(text: String): String? {
        if (!text.endsWith("过敏") || text.length > 16) return null
        if (text == "我过敏") return "过敏"

        val allergen = when {
            text.startsWith("我对") -> text.removePrefix("我对").removeSuffix("过敏")
            text.startsWith("我") -> text.removePrefix("我").removeSuffix("过敏")
            else -> return null
        }
        if (allergen.isBlank() || allergen.length > 12) return null
        return text.substring(1)
    }

    private fun allowsChangeParticle(type: FactType): Boolean =
        type == FactType.IDENTITY || type == FactType.AGE || type == FactType.EMPLOYMENT

    private fun isSafeTemporalFact(text: String, type: FactType): Boolean {
        if (TRANSIENT_MARKERS.any { text.contains(it) }) return false
        if (COMPLETED_ACTION_MARKERS.any { text.contains(it) }) return false

        if (text.contains("了")) {
            val habitualAdjustment = type == FactType.HABIT &&
                (text.startsWith("我习惯了") || text.startsWith("我习惯于"))
            if (!habitualAdjustment) return false
        }
        return true
    }

    private fun isValidBody(type: FactType, body: String): Boolean {
        if (body.length > 30) return false
        return when (type) {
            FactType.IDENTITY -> isValidIdentity(body)
            FactType.NAME -> isValidName(body)
            FactType.EDUCATION -> EDUCATION_MARKERS.any { body.contains(it) }
            FactType.AGE -> AGE.matches(body)
            FactType.ONGOING -> isValidOngoing(body)
            FactType.STUDY -> body.isNotBlank() && !startsEventChain(body)
            FactType.RESIDENCE,
            FactType.PREFERENCE,
            FactType.HABIT,
            FactType.BIRTHDAY,
            FactType.PROFILE,
            FactType.EMPLOYMENT -> true
        }
    }

    private fun isValidOngoing(body: String): Boolean {
        if (IMMEDIATE_ACTION_MARKERS.any { body.contains(it) }) return false
        return !startsEventChain(body)
    }

    private fun startsEventChain(body: String): Boolean =
        EVENT_PREFIXES.any { body.startsWith(it) } ||
            body.contains("自认为") || body.contains("我觉得") || body.contains("我认为")

    private fun isValidIdentity(body: String): Boolean {
        if (body.isBlank() || body.length > 20 || startsEventChain(body)) return false
        if (body.contains("认为") || body.contains("觉得") || body.contains("发给")) {
            return false
        }

        val noun = body.removeDeterminers()
        if (noun.isBlank()) return false

        if (noun.startsWith("做")) {
            return noun.endsWith("的") && noun.length in 3..18
        }
        if (noun.endsWith("的人")) {
            return noun.length <= 20 && STABLE_TRAIT_MARKERS.any { noun.contains(it) }
        }
        if (noun.endsWith("工作的") || noun.endsWith("上学的")) {
            return noun.length <= 20
        }
        if (IDENTITY_MARKERS.any { noun.contains(it) }) return true

        // 未登录姓名通常很短；含“的”的长描述需命中上面的显式形式。
        if (noun.length !in 2..4 || noun.contains('的')) return false
        if (NON_IDENTITY_WORDS.any { noun.contains(it) }) return false
        return noun.none { it in UNSAFE_NAME_CHARS }
    }

    private fun isValidName(body: String): Boolean {
        if (body.length !in 1..12) return false
        if (NON_IDENTITY_WORDS.any { body.contains(it) }) return false
        return body.none { it in UNSAFE_NAME_CHARS || it == '了' || it == '过' }
    }

    private fun String.removeDeterminers(): String {
        for (determiner in listOf("一名", "一个", "一位")) {
            if (startsWith(determiner)) return removePrefix(determiner)
        }
        return this
    }

    private fun toThirdPerson(
        factText: String,
        person: Person,
        standalone: Boolean
    ): String? {
        if (standalone) return "对方" + factText.substring(1)

        var rest = factText.substring(1)
        if (person == Person.SECOND) {
            // 句首锚点中的“你的”在匹配时统一转换成了“我的”；只还原这一处。
            if (rest.startsWith("我的")) {
                rest = "对方的" + rest.removePrefix("我的")
            }
            rest = rest.replace("你自己", "对方自己")
            // 句内残留的“我/你”可能指向对话另一方，归属不明确时保留原文。
            if (rest.contains("你") || rest.contains("我")) return null
        } else {
            rest = rest
                .replace("我的", "对方的")
                .replace("我自己", "对方自己")
                .replace("我家", "对方家")
            if (rest.contains("我")) return null
        }
        return "对方$rest"
    }
}
