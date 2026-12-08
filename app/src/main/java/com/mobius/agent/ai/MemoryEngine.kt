package com.mobius.agent.ai

import com.mobius.agent.data.local.dao.FishMemoryDao
import com.mobius.agent.data.local.entity.FishMemoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/**
 * 大肥鱼的记忆引擎
 *
 * 三个改造点：
 * 1. **提炼到句子级**：不再把整条消息塞进记忆，
 *    而是把「我今天要考试但我好慌」拆成「我今天要考试」这一句。
 * 2. **时效分层**：今天 / 最近几天 / 久远，
 *    久远的记忆权重压得很低，而且必须和当前话题真的相关才捞得出来。
 * 3. **自动记住**：抽出来的记忆直接进记忆，不再需要用户确认。
 *    记忆页只负责展示和删除，不设「等你点头」这一步。
 *
 * 借鉴 dsh-fish-memory 的实测参数（省 token 又保"她记得"）：
 * - 普通记忆半衰期 30 天，每轮最多注入 6 条 / 800 字
 * - 长期事实每轮固定带 2 条
 *
 * **只把「关于用户本人」的事写进长期记忆**：喜好、习惯、身份、工作特点、态度。
 * 「今天做了什么、专注了多久」这类流水账留在 chat 上下文，不写长期记忆。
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

        /** 句子分隔符：把一段话拆成一个个「一件事」 */
        private val CLAUSE_SPLITTERS = charArrayOf(
            '，', ',', '。', '！', '!', '？', '?', '；', ';', '、', '\n'
        )

        /** 多字分隔符：先替换成单字再切 */
        private val CLAUSE_PHRASES = listOf("但是", "不过", "可是", "然后", "而且")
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
     * 存一条记忆
     *
     * 重复的（同一件事说了两遍）不重复存。
     */
    suspend fun remember(memory: FishMemoryEntity): Boolean {
        // 所有新写入（包括调用方直接构造的实体）走同一严格入口。
        val content = MemoryFactNormalizer.normalizeForStorage(memory.content) ?: return false
        if (isDuplicate(content)) return false
        memoryDao.insert(memory.copy(content = content))
        return true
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
     * - 当天的事权重最高（她应该记得今天在干嘛）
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
     * 把选中的记忆渲染成 prompt 片段
     *
     * 按时效分三档写进 prompt，模型才知道哪件该现在提、哪件别主动提。
     */
    fun renderForPrompt(memories: List<FishMemoryEntity>): String {
        if (memories.isEmpty()) return ""
        val visibleMemories = memories.map { it.forDisplay() }
        val now = System.currentTimeMillis()
        val today = visibleMemories.filter { isSameDay(it.createdAt, now) }
        val recent = visibleMemories.filter {
            !isSameDay(it.createdAt, now) && ageDays(it, now) <= RECENT
        }
        val old = visibleMemories.filter { ageDays(it, now) > RECENT }

        return buildString {
            appendLine("【你记得的事】")
            appendLine(MemoryFactNormalizer.PROMPT_PERSON_RULE)
            if (today.isNotEmpty()) {
                appendLine("今天的事：")
                today.forEach { appendLine("- ${it.content}") }
            }
            if (recent.isNotEmpty()) {
                appendLine("前阵子的事：")
                recent.forEach { appendLine("- ${it.content}") }
            }
            if (old.isNotEmpty()) {
                appendLine("很久以前的事：")
                old.forEach { appendLine("- ${it.content}") }
            }
            appendLine("这些是你真的记得的、关于对方的事，不是你自己的经历；不要说成你自己。")
            appendLine("要接话的时候顺手带一句，一次最多提一件，别念档案。")
            appendLine("今天的事只在今天说；很久以前的事除非对方先开口，否则别主动提。")
            appendLine("记不清就说「诶我好像忘了…你再说一遍？」——不要编。")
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

/** 仅替换展示内容；实体身份、时间、置顶和召回字段全部保留。 */
internal fun FishMemoryEntity.forDisplay(): FishMemoryEntity =
    copy(content = MemoryFactNormalizer.normalizeForDisplay(content))
