package com.mobius.agent.ai

import com.mobius.agent.data.local.dao.FishMemoryDao
import com.mobius.agent.data.local.entity.FishMemoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/** 记事本作者：人类手写，或大肥鱼在用户要求 / 自己判断需要时写 */
enum class MemoryNoteAuthor(val kind: String) {
    HUMAN(FishMemoryEntity.KIND_NOTE_HUMAN),
    FISH(FishMemoryEntity.KIND_NOTE_FISH)
}

/**
 * 大肥鱼的记忆引擎
 *
 * 长期记忆是一本**人类和大肥鱼共用的记事本**（类似 agent always-on 的 memory.md）：
 * - 人类可以在「大肥鱼的记忆」页直接写一条，也可以删掉记错的；
 * - 大肥鱼可以通过 memory_write 工具写；用户明确说「记住 / 请牢记 / 写入记忆」时，
 *   本地也兜底直接写一条，避免模型漏调工具；
 * - 内容不限：约定、事件、偏好、称呼、待办约定、关于你们之间的事都可以记，不限于用户喜好；
 * - 写进记事本的条目全部原文保留、每轮都带进上下文，不再按半衰期衰减或被规则筛掉。
 *
 * 旧版自动提炼出来的事实（RELATION / TASK / TODAY）继续兼容展示和注入，
 * 不再从新消息里自动提炼，避免把闲聊硬变成偏好档案。
 */
@Singleton
class MemoryEngine @Inject constructor(
    private val memoryDao: FishMemoryDao
) {

    companion object {
        /** 每轮最多注入的记忆条数 */
        const val MAX_INJECT = 6

        /** 每轮最多注入的记忆总字数 */
        const val MAX_CHARS = 800

        /** 每轮固定注入的长期事实条数 */
        const val PINNED_COUNT = 2

        /** 低于此权重的记忆不再注入（衰减到底了） */
        const val MIN_WEIGHT = 0.05f

        /** 一天毫秒数 */
        private const val DAY_MS = 24 * 60 * 60 * 1000.0

        /** 最近几天（7 天内） */
        private const val RECENT = 7.0

        /** 更久一点 */
        private const val OLDER = 30.0

        /** 单条记事本内容上限（避免一整篇糊进来把上下文顶爆） */
        const val MAX_NOTE_CHARS = 2000

        /** 句子分隔符：把一段话拆成一个个「一件事」 */
        private val CLAUSE_SPLITTERS = charArrayOf(
            '，', ',', '。', '！', '!', '？', '?', '；', ';', '、', '\n'
        )

        /** 多字分隔符：先替换成单字再切 */
        private val CLAUSE_PHRASES = listOf("但是", "不过", "可是", "然后", "而且")

        /** 用户明确要求写进长期记忆的口令，例如「请牢记：下周三交论文」「帮我记住 xxx」 */
        private val EXPLICIT_REMEMBER_PATTERN = Regex(
            "^(?:(?:请|麻烦|你|帮我|帮忙|给我|一定要|千万|牢牢|好好)\\s*)*" +
                "(?:记住|牢记|记牢|记一下|写入记忆|写进记忆|记进记忆|记到记忆)" +
                "(?:一下|下来|住)?(?:吧|哦|啊)?[：:，,\\s]*(.+)$",
            RegexOption.DOT_MATCHES_ALL
        )
    }

    /**
     * 抽取值得记的事
     *
     * 纯本地规则，不调模型 —— 每次对话多一次模型调用不值当，
     * 而且规则抽出来的东西更可控。
     *
     * 所有抽出来的记忆都直接标记为 CONFIRMED —— 不再经过候选区。
     *
     * @param userInput 用户刚说的那句话
     */
    fun extractMemories(userInput: String): List<FishMemoryEntity> {
        val clauses = splitClauses(userInput)
        if (clauses.isEmpty()) return emptyList()

        val result = mutableListOf<FishMemoryEntity>()
        val keys = mutableSetOf<String>()
        for (clause in clauses) {
            val content = MemoryFactNormalizer.normalizeNewFact(clause) ?: continue
            val key = MemoryFactNormalizer.duplicateKey(content)
            // 同一条消息里的同义/重复从句只保留一条；“在读研”虽短也不能丢掉。
            if (!keys.add(key)) continue

            result += FishMemoryEntity(
                kind = FishMemoryEntity.KIND_RELATION,
                content = content,
                status = FishMemoryEntity.STATUS_CONFIRMED
            )
            if (result.size >= 2) break
        }
        return result
    }

    /**
     * 存一条旧版事实记忆（保留给旧数据兼容；新记事本写入走 [writeNote]）。
     *
     * 重复的（同一件事说了两遍）不重复存。
     */
    suspend fun remember(memory: FishMemoryEntity): Boolean {
        if (memory.isNotebookNote) {
            return writeNote(memory.content, if (memory.kind == FishMemoryEntity.KIND_NOTE_HUMAN) MemoryNoteAuthor.HUMAN else MemoryNoteAuthor.FISH)
        }
        // 所有新写入（包括调用方直接构造的实体）走同一严格入口。
        val content = MemoryFactNormalizer.normalizeForStorage(memory.content) ?: return false
        if (isDuplicate(content)) return false
        memoryDao.insert(memory.copy(content = content))
        return true
    }

    /**
     * 往记忆记事本里写一条（人类和大肥鱼共用）
     *
     * 内容不限、保留原话；重复的只留一条。记事本条目不属于某段会话，
     * 删除聊天记录不会连带把它们删掉。
     */
    suspend fun writeNote(raw: String, author: MemoryNoteAuthor): Boolean {
        val content = normalizeNote(raw) ?: return false
        if (isDuplicateNote(content)) return false
        memoryDao.insert(
            FishMemoryEntity(
                kind = author.kind,
                content = content,
                status = FishMemoryEntity.STATUS_CONFIRMED,
                isPinned = true,
                conversationId = null
            )
        )
        return true
    }

    /**
     * 识别用户明确要求记住的话并写进记事本：
     * 「请牢记…」「帮我记住…」「写入记忆：…」这类。
     *
     * 只是本地兜底，防止模型忘记调 memory_write；不是从闲聊里偷记东西。
     */
    suspend fun recordExplicitRequest(userInput: String): Boolean {
        val content = extractExplicitRememberContent(userInput) ?: return false
        return writeNote(content, MemoryNoteAuthor.FISH)
    }

    /** 记事本 prompt：所有已确认条目全量带上，记忆不再按相关度/半衰期筛 */
    suspend fun notebookPrompt(): String {
        val all = memoryDao.getByStatus(FishMemoryEntity.STATUS_CONFIRMED)
            .map { it.forDisplay() }
        return renderForPrompt(all)
    }

    /** 删除一条记错的内容。 */
    suspend fun dismiss(id: Long) = memoryDao.deleteById(id)

    /** 旧候选不再阻塞记忆，升级时一次性转为正式条目。 */
    suspend fun promoteLegacyCandidates() = memoryDao.promoteLegacyCandidates()

    /** 置顶/取消置顶（长期事实）。入参可能是展示副本，因此按 id 更新数据库原文。 */
    suspend fun togglePinned(memory: FishMemoryEntity) {
        val stored = memoryDao.getAll().firstOrNull { it.id == memory.id } ?: return
        memoryDao.update(stored.copy(isPinned = !stored.isPinned))
    }

    /**
     * 观察全部记忆。
     *
     * 仅把内容替换为安全的展示形式；id、时间、置顶和召回字段原样保留。
     * 数据库不做迁移，也不会因为 UI 收集 Flow 而改写旧记录。
     */
    fun observeAll(): Flow<List<FishMemoryEntity>> = memoryDao.observeAll().map { memories ->
        memories.map { it.forDisplay() }
    }

    /** 清空记忆 */
    suspend fun clearAll() = memoryDao.clearAll()

    /**
     * 选出本轮要注入的记忆
     *
     * 权重 = 时效 × 半衰期衰减 × 复述次数加成 × 关键词相关度。
     *
     * 召回原则：
     * - 当天的事权重最高（它应该记得今天在干嘛）
     * - 最近几天的正常
     * - 久远的必须和当前话题真的相关才捞得出来，否则不提
     * - 只捞相关的，不全量塞
     *
     * @param context 当前话题（用户刚说了什么）
     * @param stateHint 当前状态关键词（今天专注了多久、段数等）
     */
    suspend fun selectForInjection(context: String, stateHint: String = ""): List<FishMemoryEntity> {
        val confirmed = memoryDao.getByStatus(FishMemoryEntity.STATUS_CONFIRMED)
            .map { it.forDisplay() }
        if (confirmed.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        val query = listOf(context, stateHint).filter { it.isNotBlank() }.joinToString(" ")

        val scored = confirmed.mapNotNull { memory ->
            // 当天的事过期了就不该再提（昨天的考试今天别问）
            if (memory.kind == FishMemoryEntity.KIND_TODAY && !isSameDay(memory.createdAt, now)) {
                return@mapNotNull null
            }
            val relevance = relevance(memory.content, query)
            // 久远的记忆：必须真的相关才捞，否则不提
            if (ageDays(memory, now) > OLDER && relevance < 0.9f) {
                return@mapNotNull null
            }
            // 超过「最近几天」的记忆也不该无条件灌进 prompt ——
            // 否则大肥鱼会翻出一周前的旧事主动翻旧账，用户觉得它在监视。
            // 相关度得够高（≥1.0，即至少两个词命中）才值得提。
            if (ageDays(memory, now) > RECENT && relevance < 1.0f) {
                return@mapNotNull null
            }
            memory to (score(memory, relevance, now) to relevance)
        }.filter { it.second.first >= MIN_WEIGHT }
            .sortedByDescending { it.second.first }

        // 长期事实固定带 2 条（不受排序影响）
        val pinned = confirmed.filter { it.isPinned }.take(PINNED_COUNT)
        val pinnedIds = pinned.map { it.id }.toSet()

        val picked = LinkedHashSet<FishMemoryEntity>()
        var chars = 0
        for (memory in scored) {
            if (picked.size >= MAX_INJECT) break
            if (memory.first.id in pinnedIds) continue
            val len = memory.first.content.length
            if (chars + len > MAX_CHARS && picked.isNotEmpty()) continue
            picked.add(memory.first)
            chars += len
        }
        pinned.forEach { picked.add(it) }

        val result = picked.toList()
        if (result.isNotEmpty()) {
            memoryDao.markRecalled(result.map { it.id }, now)
        }
        return result
    }

    /**
     * 把记事本里的记忆渲染成 prompt 片段
     *
     * 记事本条目原文保留；旧版事实仍做一次安全展示转换。
     */
    fun renderForPrompt(memories: List<FishMemoryEntity>): String {
        if (memories.isEmpty()) return ""
        val visibleMemories = memories.map { it.forDisplay() }
        return buildString {
            appendLine("【记忆记事本】")
            appendLine("这是你和对方共用的长期记忆记事本（像 memory.md 一样）：你和她都可以把想记住的事写进来，内容不限。")
            appendLine("人称约定：对方=用户，你=大肥鱼。下面每一条都是真的记着的：")
            visibleMemories.forEach { memory ->
                val text = memory.content.replace(Regex("\\s+"), " ").trim()
                if (text.isNotEmpty()) appendLine("- $text")
            }
            appendLine("接话时顺手用上，一次最多提一件，别逐条念；记不清就说忘了，不要编。")
        }
    }

    // ===== 内部实现 =====

    /** 把一段话拆成一个个「一件事」 */
    private fun splitClauses(text: String): List<String> {
        val normalized = CLAUSE_PHRASES.fold(text) { acc, phrase -> acc.replace(phrase, "，") }
        val buffer = StringBuilder()
        val result = mutableListOf<String>()
        for (ch in normalized) {
            if (CLAUSE_SPLITTERS.contains(ch)) {
                if (buffer.isNotBlank()) result += buffer.toString()
                buffer.clear()
            } else {
                buffer.append(ch)
            }
        }
        if (buffer.isNotBlank()) result += buffer.toString()
        return result.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 查重：统一人称后比较，同一件事不记两遍 */
    private suspend fun isDuplicate(content: String): Boolean {
        val normalized = MemoryFactNormalizer.duplicateKey(content)
        if (normalized.length < 2) return false
        return memoryDao.getAll().any { existing ->
            val other = MemoryFactNormalizer.duplicateKey(existing.content)
            other == normalized || (other.contains(normalized) && normalized.length >= 6)
        }
    }

    /** 记事本查重：按统一空白后的原文比较 */
    private suspend fun isDuplicateNote(content: String): Boolean {
        val key = noteKey(content)
        return memoryDao.getAll().any { existing ->
            existing.isNotebookNote && noteKey(existing.content) == key
        }
    }

    private fun normalizeNote(raw: String): String? {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
        if (text.isEmpty()) return null
        return text.take(MAX_NOTE_CHARS)
    }

    private fun noteKey(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()

    /** 纯逻辑：从用户输入里取「请牢记 / 记住 / 写入记忆」后面的内容；不是这类请求返回 null */
    fun extractExplicitRememberContent(userInput: String): String? {
        val text = userInput.trim()
        if (text.isEmpty()) return null
        val match = EXPLICIT_REMEMBER_PATTERN.find(text) ?: return null
        val content = match.groupValues[1].trim().trim('"', '“', '”', '「', '」').trim()
        if (content.length < 2) return null
        // 问句 / 自述不算写入命令
        if (content.endsWith("吗") || content.endsWith("么") || content.endsWith("没") ||
            content.contains("记住什么") || content.contains("记住了吗")
        ) return null
        return content
    }

    /**
     * 记忆权重
     *
     * @param relevance 关键词相关度（0~1.5）
     */
    private fun score(memory: FishMemoryEntity, relevance: Float, now: Long): Float {
        // 置顶：直接给满分权重
        if (memory.isPinned) return 1.0f

        val halfLifeDays = when (memory.kind) {
            FishMemoryEntity.KIND_RELATION -> FishMemoryEntity.HALF_LIFE_DAYS_RELATION
            FishMemoryEntity.KIND_TODAY -> FishMemoryEntity.HALF_LIFE_DAYS_TODAY
            else -> FishMemoryEntity.HALF_LIFE_DAYS_TASK
        }
        val daysSinceRecall = (now - memory.lastRecalledAt) / DAY_MS
        val decay = 0.5.pow(daysSinceRecall / halfLifeDays)

        // 复述次数加成：被提起过多次的记忆更牢固（封顶 2 倍）
        val recallBoost = (1.0 + memory.recallCount * 0.15).coerceAtMost(2.0)

        return (decay * recallBoost * freshness(memory, now) * relevance).toFloat()
    }

    /**
     * 时效系数
     *
     * 今天 1.6 / 最近几天 1.0 / 更久 0.5 / 久远 0.25。
     * 久远的记忆即使被反复提起，也不该天天挂在嘴边。
     */
    private fun freshness(memory: FishMemoryEntity, now: Long): Float {
        val age = ageDays(memory, now)
        return when {
            age < 1 -> 1.6f
            age <= RECENT -> 1.0f
            age <= OLDER -> 0.5f
            else -> 0.25f
        }
    }

    /**
     * 关键词相关度
     *
     * 中文没有空格，按词切分等于没切。这里用「中文二元组」做匹配：
     * 记忆里有「今天要考试」，上下文里有「今天」，就能算沾边。
     */
    private fun relevance(content: String, query: String): Float {
        if (query.isBlank()) return 0.5f
        val grams = gramsOf(content)
        if (grams.isEmpty()) return 0.5f
        val hits = grams.count { query.contains(it) }
        return when (hits) {
            0 -> 0.3f
            1 -> 0.8f
            2 -> 1.0f
            else -> 1.4f
        }
    }

    /** 中文二元组 + 英文单词 */
    private fun gramsOf(content: String): List<String> {
        val grams = mutableSetOf<String>()
        val cjk = content.toCharArray().filter { it.code in 0x4E00..0x9FA5 }.toCharArray()
        for (i in 0 until cjk.size - 1) {
            grams += String(cjk, i, 2)
        }
        content.split(Regex("[^A-Za-z0-9]+"))
            .filter { it.length >= 3 }
            .forEach { grams += it.lowercase() }
        return grams.toList()
    }

    /** 记忆创建至今的天数 */
    private fun ageDays(memory: FishMemoryEntity, now: Long): Double =
        (now - memory.createdAt) / DAY_MS

    /** 是否同一天（按本地时区算，不能用毫秒除法，跨时区会算错） */
    private fun isSameDay(time: Long, now: Long): Boolean {
        val a = Calendar.getInstance().apply { this.timeInMillis = time }
        val b = Calendar.getInstance().apply { this.timeInMillis = now }
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    }
}

/** 仅替换展示内容；记事本条目原文保留，旧版事实才走人称规范化。 */
internal fun FishMemoryEntity.forDisplay(): FishMemoryEntity = when {
    isNotebookNote -> this
    else -> copy(content = MemoryFactNormalizer.normalizeForDisplay(content))
}
