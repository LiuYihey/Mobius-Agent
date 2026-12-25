package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.ChatMessageEntity
import kotlinx.coroutines.flow.Flow

/**
 * 聊天消息 DAO
 *
 * 消息按**会话**（conversationId）分组 —— 「开启新对话」只是开一段新线程，
 * 旧消息不删，只是归到别的会话里。
 *
 * **排序一律用自增 id，不用 createdAt。**
 * 用户改系统时间 / 时区、NTP 校正、测试环境改时钟，都会让墙钟时间前后跳；
 * 按时间排会让刚发的消息插到几天前的位置，聊天页滚到底也看不到 —— 实测踩过。
 * id 是插入顺序，不管时钟怎么变都稳定。
 */
@Dao
interface ChatDao {

    /**
     * 观察某个会话里**用户可见**的消息（按插入顺序）。
     * SYSTEM 只作为后续对话的上下文事件，不是气泡；否则旅行结束、投喂等
     * 内部事件会以固定句式出现在聊天页。
     */
    @Query(
        "SELECT * FROM chat_messages WHERE conversationId = :conversationId " +
            "AND role != 'SYSTEM' ORDER BY id ASC"
    )
    fun observeVisibleByConversation(conversationId: Long): Flow<List<ChatMessageEntity>>

    /**
     * 观察某会话里最近 N 条（用于构建上下文窗口）
     *
     * 只取 id > [afterId] 的 —— 早于压缩水位的消息已经被摘要吃掉了，
     * 不再重复喂给模型（这就是「上下文不过载」的执行点）。
     */
    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId AND id > :afterId ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentByConversation(conversationId: Long, afterId: Long, limit: Int): List<ChatMessageEntity>

    /**
     * 今天这个会话里它最近主动发过的消息（主动开口 / 到点提醒 / 后台汇报，最新的 limit 条，
     * 调用方按时间正序展示）
     *
     * 从新到旧取，避免一天里主动消息较多时只拿到最早的 10 条、漏掉刚刚说过的话。
     * 这些「什么时候主动说过什么」由上下文说明统一交代，不再往历史 assistant 正文里贴标记。
     */
    @Query(
        "SELECT * FROM chat_messages WHERE conversationId = :conversationId " +
            "AND role = 'FISH' AND kind IN ('PROACTIVE', 'EVENT', 'REPORT') AND createdAt >= :since " +
            "ORDER BY id DESC LIMIT :limit"
    )
    suspend fun getProactiveSince(
        conversationId: Long,
        since: Long,
        limit: Int = 10
    ): List<ChatMessageEntity>

    /**
     * 清掉旧版历史回放塞进 FISH 消息正文开头的括号旁白
     *
     * 旧版 buildHistory 会给主动消息拼「（你主动发的）/（你之前到点提醒对方发的）/
     * （你后台任务完成后发给对方的）」前缀，模型照抄后直接说给了用户。这些行既污染气泡，
     * 又继续在上下文里教模型模仿；升级后一次性把开头的标记剥掉（SUBSTR 下标按字符算）。
     */
    @Query(
        "UPDATE chat_messages SET content = CASE " +
            "WHEN content LIKE '（你主动发的）%' THEN SUBSTR(content, 8) " +
            "WHEN content LIKE '（你之前到点提醒对方发的）%' THEN SUBSTR(content, 14) " +
            "ELSE SUBSTR(content, 16) END " +
            "WHERE role = 'FISH' AND (" +
            "content LIKE '（你主动发的）%' OR " +
            "content LIKE '（你之前到点提醒对方发的）%' OR " +
            "content LIKE '（你后台任务完成后发给对方的）%')"
    )
    suspend fun stripLeakedProactiveAnnotations(): Int

    /**
     * 观察最新一条大肥鱼说的话。
     *
     * 桌宠用它把 AI 的台词顶到气泡上：用户不用打开 App，
     * 就能在桌面上看到大肥鱼说了什么。
     *
     * kind 过滤掉 SYSTEM —— 系统事件不该用气泡播报。
     */
    @Query(
        "SELECT * FROM chat_messages WHERE role = 'FISH' AND kind != 'SYSTEM' " +
            "AND kind != 'PROPOSAL' ORDER BY id DESC LIMIT 1"
    )
    fun observeLatestFishMessage(): Flow<ChatMessageEntity?>

    /**
     * 取某会话的全部消息（按插入顺序）
     *
     * 用来压交接笔记 —— 一段对话结束时，把它读一遍压成几百字。
     */
    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY id ASC")
    suspend fun getByConversationForSummary(conversationId: Long): List<ChatMessageEntity>

    /**
     * 跨会话检索历史事实：仅返回用户可见的真实对话，不检索 SYSTEM 事件、
     * 工作记录或提案标记。当前会话由压缩窗口负责，不重复走这里。
     */
    @Query(
        "SELECT * FROM chat_messages WHERE conversationId != :currentConversationId " +
            "AND role IN ('USER', 'FISH') AND content LIKE '%' || :query || '%' " +
            "ORDER BY id DESC LIMIT :limit"
    )
    suspend fun searchPreviousConversations(
        currentConversationId: Long,
        query: String,
        limit: Int
    ): List<ChatMessageEntity>

    /**
     * 当前会话内按关键词检索
     *
     * 上下文窗口只留最近 20 条、超过 40 条还会压缩成摘要；
     * 不给这条通道的话，「我们前面在讨论 X 吗」永远搜不到 —— 压缩过的原文既不在上下文里、
     * 也不在跨会话检索里（那条 SQL 明确排除了当前会话）。
     */
    @Query(
        "SELECT * FROM chat_messages WHERE conversationId = :conversationId " +
            "AND role IN ('USER', 'FISH') AND content LIKE '%' || :query || '%' " +
            "ORDER BY id DESC LIMIT :limit"
    )
    suspend fun searchInConversation(
        conversationId: Long,
        query: String,
        limit: Int
    ): List<ChatMessageEntity>

    /** 插入消息 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ChatMessageEntity): Long

    /** 更新消息正文（目前用于持久化插件提案的已确认/已拒绝状态） */
    @Query("UPDATE chat_messages SET content = :content WHERE id = :id")
    suspend fun updateContent(id: Long, content: String)

    /** 按主键删除一条消息；发送失败重试时用于移除上一条失败的 USER 气泡。 */
    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 一次性清理旧版本由提案按钮自动写入的固定句式，不碰普通对话。 */
    @Query(
        "DELETE FROM chat_messages WHERE " +
            "(role = 'USER' AND content LIKE '好，做吧：「%」') OR " +
            "content LIKE '（用户暂时不需要「%」这个插件）'"
    )
    suspend fun deleteLegacyProposalChatter(): Int

    /** 清理旧版本自动写入聊天表的旅行固定播报；游历本不依赖这些消息。 */
    @Query("DELETE FROM chat_messages WHERE kind = 'TRAVEL' AND role = 'SYSTEM'")
    suspend fun deleteLegacyTravelEvents(): Int

    /** 一次性清理旧版事件提醒生成失败时写入的硬编码兜底文案；聊天页只保留 agent 自己生成的消息。 */
    @Query(
        "DELETE FROM chat_messages WHERE kind = 'EVENT' AND role = 'FISH' " +
            "AND content LIKE '到点了：%'"
    )
    suspend fun deleteLegacyEventFallback(): Int

    /** 删除某个会话的全部消息（用户删会话时用） */
    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun deleteByConversation(conversationId: Long)
}
