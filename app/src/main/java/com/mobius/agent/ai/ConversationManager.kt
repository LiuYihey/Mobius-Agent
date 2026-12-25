package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.mobius.agent.data.local.AppDatabase
import com.mobius.agent.data.local.dao.ChatConversationDao
import com.mobius.agent.data.local.dao.ChatDao
import com.mobius.agent.data.local.dao.FishMemoryDao
import com.mobius.agent.data.local.entity.ChatConversationEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 会话管理
 *
 * **用户可以开启新对话，但大肥鱼的记忆是连贯的。**
 * 新对话不是「把它忘掉」，只是把上一段**归档** —— 归档的那一刻，
 * 这段对话会被压成一张**交接笔记**（handoff note），下一段对话开局时
 * 把它读回来。它还记得刚才聊过什么，但不用把原文再喂一遍。
 *
 * 做法参考 DeepSeek Harness 的开源记忆插件
 * [dsh-memory](https://github.com/haitang1/dsh-memory)（MIT）：
 * 每个 session 结束时蒸馏出一份 rollout summary，
 * 下一段对话把它注入 prompt；全局长期记忆另有自己的一本账。
 * 本项目对应：
 * - **交接笔记** = [ChatConversationEntity.summary]
 * - **长期记忆** = `fish_memories` 表（跨会话，删会话时一起删）
 *
 * 交接笔记的四个小节对齐
 * [dsh-auto-memory](https://github.com/Aik358/dsh-auto-memory) 的 handoff 结构：
 * 聊了什么 / 用户在意什么 / 约定了什么 / 还能接着说什么。
 */
@Singleton
class ConversationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val conversationDao: ChatConversationDao,
    private val chatDao: ChatDao,
    private val memoryDao: FishMemoryDao,
    private val workLogDao: com.mobius.agent.data.local.dao.AgentWorkLogDao,
    private val aiConfigStore: AiConfigStore
) {

    companion object {
        private const val TAG = "ConversationManager"

        /** 当前会话 id 存哪 —— 不能用包名（见项目规则 §4.2） */
        private const val PREFS = "mobius_chat"
        private const val KEY_CURRENT_ID = "current_conversation_id"

        /** 旧版提案按钮自动写进聊天的固定台词，只需清理一次 */
        private const val KEY_LEGACY_PROPOSAL_CHATTER_CLEANED =
            "legacy_proposal_chatter_cleaned_v1"

        /** 旧旅行播报与提案台词分开清理，老用户升级时也会执行一次。 */
        private const val KEY_LEGACY_TRAVEL_CHATTER_CLEANED =
            "legacy_travel_chatter_cleaned_v1"

        /** 旧候选记忆只需迁移一次；之后新提取的内容直接是 CONFIRMED。 */
        private const val KEY_LEGACY_MEMORIES_PROMOTED =
            "legacy_memories_promoted_v1"

        /** 旧版事件提醒失败时的硬编码兜底文案只需清理一次（聊天页只留 agent 生成消息） */
        private const val KEY_LEGACY_EVENT_FALLBACK_CLEANED =
            "legacy_event_fallback_cleaned_v1"

        /** 旧版历史回放塞进 FISH 正文的「（你主动发的）」类括号旁白只需清理一次 */
        private const val KEY_LEAKED_PROACTIVE_ANNOTATION_CLEANED =
            "leaked_proactive_annotation_cleaned_v1"

        /** 新对话的默认标题 */
        const val DEFAULT_TITLE = "新的对话"

        /** 交接笔记的字数上限（超了模型会自己收） */
        private const val SUMMARY_MAX_CHARS = 240

        /**
         * 上下文压缩阈值
         *
         * 一段对话超过这么多条，就把前面的一部分压进摘要，
         * 只留最近 [KEEP_RECENT_RAW] 条原文在上下文窗口里。
         * 这样「上下文不过载」是**结构保证**，不靠模型自觉。
         */
        private const val COMPACT_THRESHOLD = 40

        /** 原文字符预算：长消息或工具事件也不能把窗口拖到上限附近。 */
        private const val CONTEXT_CHARS_BUDGET = 18_000

        /** 压缩时保留的原文条数 */
        private const val KEEP_RECENT_RAW = 16

        /** 上下文压缩那一次摘要调用的上限：压不出来就下一轮再说 */
        private const val COMPACT_TIMEOUT_MS = 20_000L

        /**
         * 新会话第一句话等交接笔记的上限
         *
         * 交接笔记在后台压，通常用户打完招呼就压好了。
         * 真压不出来也不能让人干等 —— 超过这个时长就当没有。
         */
        private const val HANDOFF_WAIT_MS = 45_000L
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 后台压缩用的作用域
     *
     * 单例活到进程结束 —— 用户切走页面也别把正在压的交接笔记掐掉。
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 正在后台压的交接笔记：会话 id → 结果（UI 协程与信箱协程都会碰，必须并发安全） */
    private val pendingSummaries = java.util.concurrent.ConcurrentHashMap<Long, Deferred<String?>>()

    private val _currentId = MutableStateFlow(prefs.getLong(KEY_CURRENT_ID, 0L))

    init {
        // 升级后清掉旧按钮伪造的用户/系统气泡；只匹配两种固定句式。
        scope.launch {
            if (!prefs.getBoolean(KEY_LEGACY_PROPOSAL_CHATTER_CLEANED, false)) {
                val deleted = runCatching { chatDao.deleteLegacyProposalChatter() }
                    .onFailure { Log.w(TAG, "清理旧提案台词失败：${it.message}") }
                    .getOrDefault(0)
                if (deleted > 0) Log.i(TAG, "已清理 $deleted 条旧提案固定台词")
                prefs.edit().putBoolean(KEY_LEGACY_PROPOSAL_CHATTER_CLEANED, true).apply()
            }
            if (!prefs.getBoolean(KEY_LEGACY_TRAVEL_CHATTER_CLEANED, false)) {
                val deletedTravel = runCatching { chatDao.deleteLegacyTravelEvents() }
                    .onFailure { Log.w(TAG, "清理旧旅行播报失败：${it.message}") }
                    .getOrDefault(0)
                if (deletedTravel > 0) Log.i(TAG, "已清理 $deletedTravel 条旧旅行固定播报")
                prefs.edit().putBoolean(KEY_LEGACY_TRAVEL_CHATTER_CLEANED, true).apply()
            }
            if (!prefs.getBoolean(KEY_LEGACY_MEMORIES_PROMOTED, false)) {
                val promoted = runCatching { memoryDao.promoteLegacyCandidates() }
                    .onFailure { Log.w(TAG, "迁移旧候选记忆失败：${it.message}") }
                    .getOrDefault(0)
                if (promoted > 0) Log.i(TAG, "已将 $promoted 条候选记忆转为正式记忆")
                prefs.edit().putBoolean(KEY_LEGACY_MEMORIES_PROMOTED, true).apply()
            }
            if (!prefs.getBoolean(KEY_LEGACY_EVENT_FALLBACK_CLEANED, false)) {
                val deletedFallback = runCatching { chatDao.deleteLegacyEventFallback() }
                    .onFailure { Log.w(TAG, "清理旧事件提醒兜底文案失败：${it.message}") }
                    .getOrDefault(0)
                if (deletedFallback > 0) Log.i(TAG, "已清理 $deletedFallback 条旧事件提醒兜底文案")
                prefs.edit().putBoolean(KEY_LEGACY_EVENT_FALLBACK_CLEANED, true).apply()
            }
            if (!prefs.getBoolean(KEY_LEAKED_PROACTIVE_ANNOTATION_CLEANED, false)) {
                val stripped = runCatching { chatDao.stripLeakedProactiveAnnotations() }
                    .onFailure { Log.w(TAG, "清理旧主动消息括号旁白失败：${it.message}") }
                    .getOrDefault(0)
                if (stripped > 0) Log.i(TAG, "已剥掉 $stripped 条旧消息开头的括号旁白")
                prefs.edit().putBoolean(KEY_LEAKED_PROACTIVE_ANNOTATION_CLEANED, true).apply()
            }
        }
    }

    /** 当前会话 id（0 = 还没建过） */
    val currentId: StateFlow<Long> = _currentId.asStateFlow()

    /** 同一时刻只允许一次背景压缩：连发消息会触发两次并发压缩同一区间，摘要重复、水位打架 */
    private val compactMutex = Mutex()

    /** 同一时刻只允许一次「检查并创建当前会话」：并发调用会建出两个会话 */
    private val currentMutex = Mutex()

    /** 全部**有消息**的会话（按最近活动倒序）—— 用户用来翻旧对话、删掉不要的 */
    fun observeConversations(): Flow<List<ChatConversationEntity>> =
        conversationDao.observeAllWithMessages()

    /**
     * 拿到当前会话，没有就建一个
     *
     * 老的聊天记录（迁移前的那批，conversationId 为 NULL）
     * 在迁移里被归到 id = 1 的「最早的那段对话」，所以这里不会漏。
     */
    suspend fun ensureCurrent(): Long = currentMutex.withLock {
        val id = _currentId.value
        if (id != 0L && conversationDao.getById(id) != null) return@withLock id
        val created = conversationDao.insert(
            ChatConversationEntity(
                title = DEFAULT_TITLE,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
        )
        setCurrent(created)
        created
    }

    /** 切换当前会话 */
    suspend fun switchTo(id: Long) {
        if (conversationDao.getById(id) == null) return
        setCurrent(id)
        conversationDao.touch(id)
    }

    /**
     * 开启新对话
     *
     * 只是回到「还没有对话」的初始页面（currentId = 0）—— **不立刻建空会话**。
     * 用户在新页面真正发出第一句话时由 [ensureCurrent] 建档，才进入历史列表。
     *
     * 旧会话**归档**（不删），并给它压一张交接笔记；
     * 新会话从这张笔记接着聊 —— 记忆连贯，但上下文不会越滚越大。
     *
     * @return 0L，表示当前是空草稿态
     */
    suspend fun startNew(): Long {
        val previous = _currentId.value.takeIf { it != 0L }
        setCurrent(0L)

        if (previous != null) {
            val hasMessages = runCatching {
                chatDao.getByConversationForSummary(previous).any { it.role != "SYSTEM" }
            }.getOrDefault(false)
            if (hasMessages) {
                // 交接笔记在后台压 —— 压一次要走模型（推理模型要几十秒），
                // 同步等会让「新对话」按钮点下去半天没反应。
                pendingSummaries[previous] = scope.async {
                    runCatching { summarize(previous) }
                        .onFailure { Log.w(TAG, "生成交接笔记失败：${it.message}") }
                        .getOrNull()
                }
            }
        }
        return 0L
    }

    /**
     * 删除会话
     *
     * 连带删掉：这段对话的消息、这段对话里抽出来的记忆。
     * 不删记忆的话，它会一边说「不记得了」一边又提起被删掉的事。
     *
     * 四步删除放进同一个事务：中途被杀掉的话，会出现「会话没了、消息还在」
     * 或者「记忆删了、消息还在」这种半截状态。
     *
     * @param id 要删的会话 id
     * @return 删除后新的当前会话 id（删的就是当前会话时，会开一段新的）
     */
    suspend fun delete(id: Long): Long {
        val wasCurrent = _currentId.value == id
        val db = AppDatabase.getInstance(context)
        db.withTransaction {
            chatDao.deleteByConversation(id)
            memoryDao.deleteByConversation(id)
            // MIGRATION_17_18 只回填了 chat_messages.conversationId，
            // 老记忆的 conversationId 仍是 NULL —— 删「最早的那段对话」（id=1）时一起清掉，
            // 否则删完它还能提起被删掉的事。
            if (id == 1L) {
                memoryDao.deleteOrphaned()
            }
            // 工作记录与对话一起删 —— 否则删掉会话后还能从工作记录里翻到执行细节
            workLogDao.deleteByConversation(id)
            conversationDao.deleteById(id)
        }
        if (wasCurrent) {
            _currentId.value = 0L
            prefs.edit().remove(KEY_CURRENT_ID).apply()
        }
        // 删掉当前会话后回到空草稿页，不立刻造一条空记录进历史
        return _currentId.value
    }

    /**
     * 给会话补个标题
     *
     * 拿用户说的第一句话当标题 —— 比「新的对话」有辨识度，
     * 归档列表里一眼能认出是哪一段。
     */
    suspend fun ensureTitle(id: Long, fromUserMessage: String) {
        val conversation = conversationDao.getById(id) ?: return
        if (conversation.title != DEFAULT_TITLE) return
        val title = fromUserMessage.trim().take(16).replace('\n', ' ').ifBlank { DEFAULT_TITLE }
        conversationDao.saveTitle(id, title)
    }

    /**
     * 当前会话自己的摘要（上下文压缩产物）
     *
     * 一段对话太长时，早期内容被压进这里 —— 原文不再进上下文窗口，
     * 但信息还在（压成几百字）。
     */
    suspend fun currentSummary(forConversationId: Long = _currentId.value): String =
        conversationDao.getById(forConversationId)?.summary?.takeIf { it.isNotBlank() } ?: ""

    /**
     * 跨会话记忆索引：最近几段摘要各取一小段，而不是只注入最近一段。
     * 更老的细节由 agent 用 chat_history 按需检索，不把全部历史堆进 system prompt。
     */
    suspend fun handoffNote(forConversationId: Long = _currentId.value): String {
        val current = forConversationId
        val recent = conversationDao.getRecent(excludeId = current, limit = 6)
        // 刚归档的会话可能还在后台压缩；短暂等待它完成，避免开新对话立刻失忆。
        val waiting = recent.firstOrNull { pendingSummaries.containsKey(it.id) }
        if (waiting != null) {
            pendingSummaries[waiting.id]?.let { deferred ->
                withTimeoutOrNull(HANDOFF_WAIT_MS) { deferred.await() }
                pendingSummaries.remove(waiting.id)
            }
        }

        val snapshots = conversationDao.getRecent(excludeId = current, limit = 6)
        return snapshots.mapNotNull { conversation ->
            val summary = conversation.summary?.trim().orEmpty()
            if (summary.isBlank()) return@mapNotNull null
            val title = conversation.title.trim().ifBlank { "旧对话" }
            "· $title：${summary.take(500)}"
        }.take(4).joinToString("\n")
    }

    /**
     * 上下文压缩：对话太长时，把早期内容压进摘要
     *
     * 只保留最近 [KEEP_RECENT_RAW] 条原文在窗口里 ——
     * 这样即使聊了一整天，喂给模型的上下文也是有界的。
     *
     * **压到后台跑**：摘要要走模型（推理模型几十秒），串在用户发送的
     * 关键路径上就是「点发送半天没反应」。本轮仍用旧水位，下一轮才生效。
     *
     * 压缩失败不影响聊天（只是上下文会长一点）。
     */
    fun compactIfNeeded(conversationId: Long) {
        scope.launch {
            runCatching { compactMutex.withLock { compactNow(conversationId) } }
                .onFailure { Log.w(TAG, "压缩上下文失败：${it.message}") }
        }
    }

    private suspend fun compactNow(conversationId: Long) {
        val conversation = conversationDao.getById(conversationId) ?: return
        val messages = chatDao.getByConversationForSummary(conversationId)
        val estimatedChars = messages.takeLast(KEEP_RECENT_RAW + 8)
            .sumOf { it.content.length.coerceAtMost(2_000) }
        if (messages.size < COMPACT_THRESHOLD && estimatedChars < CONTEXT_CHARS_BUDGET) return

        // 条数或字符量任一超预算，都把旧原文纳入压缩；始终保留最近一段。
        val keepByCount = (messages.size - KEEP_RECENT_RAW).coerceAtLeast(0)
        var retainedChars = 0
        var keepByChars = messages.size
        for (index in messages.indices.reversed()) {
            retainedChars += messages[index].content.length.coerceAtMost(2_000)
            if (retainedChars > CONTEXT_CHARS_BUDGET) {
                keepByChars = index + 1
                break
            }
        }
        val cutoff = maxOf(keepByCount, keepByChars)
        if (cutoff <= 0 || cutoff >= messages.size) return
        val cutoffId = messages[cutoff - 1].id
        val toCompact = messages
            .filter { it.id > conversation.compactedUpToId && it.id <= cutoffId }
            // 大批量积压时分批推进水位，避免一次摘要输入过长；
            // 剩余消息仍高于水位，下一轮继续压缩，不会被静默跳过。
            .take(60)
        if (toCompact.isEmpty()) return

        // 摘要调用也要有超时：压不出来就下一轮再说，不能把后台协程一直挂着。
        withTimeoutOrNull(COMPACT_TIMEOUT_MS) { summarize(conversationId, toCompact) }
    }

    /**
     * 压交接笔记
     *
     * 让模型把这段对话压成几百字 —— 聊了什么、用户在意什么、
     * 约定了什么、还能接着说什么。
     *
     * 压不出来就返回 null（**绝不影响开新对话**）。
     *
     * @param messages 要压的消息（null = 压整段会话）
     */
    suspend fun summarize(
        conversationId: Long,
        messages: List<com.mobius.agent.data.local.entity.ChatMessageEntity>? = null
    ): String? {
        val config = aiConfigStore.config.value
        if (!config.isValid) return null

        val target = messages ?: chatDao.getByConversationForSummary(conversationId)
        if (target.isEmpty()) return null

        // 摘要输入也必须有界：只取待压缩区间的尾部，避免压缩调用本身超长。
        val compactTarget = if (target.size > 60) target.takeLast(60) else target

        val conversation = conversationDao.getById(conversationId) ?: return null
        val transcript = compactTarget.joinToString("\n") { msg ->
            val who = when (msg.role) {
                "USER" -> "用户"
                "FISH" -> when (msg.kind) {
                    "PROACTIVE" -> "大肥鱼主动说"
                    "EVENT" -> "大肥鱼到点提醒"
                    "REPORT" -> "大肥鱼汇报"
                    else -> "大肥鱼"
                }
                else -> "（发生的事）"
            }
            // 提案卡片要换成一句人话：原始标记是给界面用的，摘要模型读不出「提过哪个插件」
            val body = ProposalMarker.toPlainText(msg.content).take(120).ifBlank {
                if (msg.role == "FISH" && !msg.action.isNullOrBlank()) "（发了一个表情包）" else ""
            }
            "$who：$body"
        }

        val prompt = """
把下面这段对话压成一张**交接笔记**，用于下一段对话开头让它想起来。
要求：
1. 最多 ${SUMMARY_MAX_CHARS} 字，几句话写完
2. 只写事实，不写感想，不写「我们聊了聊」这种废话
3. 四件事各一句：刚才聊了什么 / 用户在意什么 / 约定了什么 / 还能接着说什么
4. 不写标题、不用列表符号、不加引号，直接写正文

对话记录：
$transcript
""".trimIndent()

        // 不设输出上限：模型想写多久就写多久。
        val raw = LlmClient.chatOnce(
            config = config,
            messages = listOf(
                LlmMessage("system", "你只输出正文，不要多余的话。"),
                LlmMessage("user", prompt)
            )
        ).trim()

        if (raw.isBlank()) return null

        val note = raw
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .take(SUMMARY_MAX_CHARS * 2)

        // 旧的摘要压掉，避免越攒越长
        // 新摘要描述刚刚被压缩的最新区间，放在旧摘要之后；
        // 截断时保留最新事实，而不是把新内容的前半段切掉。
        val merged = listOfNotNull(conversation.summary, note)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .takeLast(SUMMARY_MAX_CHARS * 3)

        conversationDao.saveSummary(
            id = conversationId,
            summary = merged,
            upToId = target.maxOf { it.id },
            now = System.currentTimeMillis()
        )
        return merged
    }

    private fun setCurrent(id: Long) {
        _currentId.value = id
        prefs.edit().putLong(KEY_CURRENT_ID, id).apply()
    }
}
