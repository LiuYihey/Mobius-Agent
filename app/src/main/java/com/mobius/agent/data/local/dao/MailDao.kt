package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mobius.agent.data.local.entity.MailEntity
import kotlinx.coroutines.flow.Flow

/**
 * 信箱里还排在队里的用户消息投影
 *
 * 只需要展示用的字段；不把整段 payload 里的图片 base64 拿出来解析。
 */
data class PendingUserMail(
    val id: Long,
    val payload: String,
    val createdAt: Long
)

/**
 * agent 信箱 DAO
 *
 * 关键操作是 [claim]：在一个事务里「挑出待处理 → 逐封原子领取」，
 * 领取用 `UPDATE ... WHERE state = 'PENDING'` 的影响行数判断，
 * 所以即使两个消费者同时跑（进程内循环 + WorkManager 拉起的新进程），
 * 同一封信也只会被一个人领走。
 */
@Dao
abstract class MailDao {

    /** 投信；[MailEntity.sourceKey] 重复时静默忽略（返回 -1） */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIgnore(mail: MailEntity): Long

    @Query("SELECT * FROM agent_mailbox WHERE sourceKey = :sourceKey LIMIT 1")
    abstract suspend fun findBySourceKey(sourceKey: String): MailEntity?

    /** 还在排队时改内容（合并同一插件的多次写操作） */
    @Query("UPDATE agent_mailbox SET payload = :payload WHERE id = :id AND state = 'PENDING'")
    abstract suspend fun updatePayload(id: Long, payload: String): Int

    @Query(
        "SELECT * FROM agent_mailbox WHERE state = 'PENDING' " +
            "ORDER BY priority ASC, createdAt ASC LIMIT :limit"
    )
    abstract suspend fun pending(limit: Int): List<MailEntity>

    /** 观察还在排队的用户消息（聊天页据此展示「消息排队中」占位气泡） */
    @Query(
        "SELECT id, payload, createdAt FROM agent_mailbox " +
            "WHERE kind = 'USER_MESSAGE' AND state = 'PENDING' " +
            "ORDER BY priority ASC, createdAt ASC"
    )
    abstract fun observePendingUserMessages(): Flow<List<PendingUserMail>>

    /** 原子领取：只有还在 PENDING 的才会被领走 */
    @Query(
        "UPDATE agent_mailbox SET state = 'LEASED', leasedAt = :now, attempts = attempts + 1 " +
            "WHERE id = :id AND state = 'PENDING'"
    )
    abstract suspend fun lease(id: Long, now: Long): Int

    /**
     * 领取一批待处理的信
     *
     * @return 真正被自己领走的那些（可能比候选少 —— 被别人抢先领走的会漏掉）
     */
    @Transaction
    open suspend fun claim(limit: Int, now: Long): List<MailEntity> {
        val leased = mutableListOf<MailEntity>()
        pending(limit).forEach { candidate ->
            if (lease(candidate.id, now) > 0) {
                leased += candidate.copy(state = MailEntity.STATE_LEASED, leasedAt = now)
            }
        }
        return leased
    }

    /** 收尾：标记成功或失败 */
    @Query("UPDATE agent_mailbox SET state = :state, finishedAt = :now, note = :note WHERE id = :id")
    abstract suspend fun finish(id: Long, state: String, now: Long, note: String?)

    /**
     * 消费者死了（领走太久没动静）：普通事件退回待处理。
     * 用户消息可能已经落库并执行了一部分写操作，不能整轮重放。
     */
    @Query(
        "UPDATE agent_mailbox SET state = 'PENDING' WHERE state = 'LEASED' " +
            "AND kind != 'USER_MESSAGE' AND leasedAt < :staleBefore"
    )
    abstract suspend fun reclaimStale(staleBefore: Long): Int

    /** 已开始执行的用户轮在进程死亡后终止，避免重复用户消息和重复写操作。 */
    @Query(
        "UPDATE agent_mailbox SET state = 'DEAD', finishedAt = :now, " +
            "note = '进程中断，未自动重放' WHERE state = 'LEASED' " +
            "AND kind = 'USER_MESSAGE' AND leasedAt < :staleBefore"
    )
    abstract suspend fun failStaleUserMessages(staleBefore: Long, now: Long): Int

    /** 清掉已经处理完的老信，别让表无限长大 */
    @Query("DELETE FROM agent_mailbox WHERE state = 'DONE' AND finishedAt < :before")
    abstract suspend fun purgeDone(before: Long)

    /**
     * 用户开口了 → 把排队的 wakeup 顶掉
     *
     * wakeup 是「我等会儿自己再看一眼」；
     * 用户既然已经开口了，那一眼就没必要单独看 —— 让位给用户。
     * 事件 timer（不能漏的事）不受影响。
     */
    @Query(
        "UPDATE agent_mailbox SET state = 'DEAD', note = '用户消息插队', finishedAt = :now " +
            "WHERE kind = 'WAKEUP_DUE' AND state = 'PENDING'"
    )
    abstract suspend fun supersedePendingWakeups(now: Long): Int
}
