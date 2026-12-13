package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.mobius.agent.data.local.entity.FishMemoryEntity
import kotlinx.coroutines.flow.Flow

/**
 * 大肥鱼记忆 DAO
 */
@Dao
interface FishMemoryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(memory: FishMemoryEntity): Long

    @Update
    suspend fun update(memory: FishMemoryEntity)

    @Delete
    suspend fun delete(memory: FishMemoryEntity)

    @Query("DELETE FROM fish_memories WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 全部记忆，按创建时间倒序（记忆管理页用） */
    @Query("SELECT * FROM fish_memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<FishMemoryEntity>>

    /** 全部记忆（含候选），用于提炼时查重 */
    @Query("SELECT * FROM fish_memories ORDER BY createdAt DESC")
    suspend fun getAll(): List<FishMemoryEntity>

    /** 已确认的记忆（参与对话注入） */
    @Query("SELECT * FROM fish_memories WHERE status = :status ORDER BY isPinned DESC, lastRecalledAt DESC")
    suspend fun getByStatus(status: String = FishMemoryEntity.STATUS_CONFIRMED): List<FishMemoryEntity>

    /** 旧版本留下的候选条目：升级后直接生效，用户可在记忆页删除。 */
    @Query("UPDATE fish_memories SET status = 'CONFIRMED' WHERE status = 'CANDIDATE'")
    suspend fun promoteLegacyCandidates(): Int

    @Query("UPDATE fish_memories SET status = :status WHERE id = :id")
    suspend fun setStatus(id: Long, status: String)

    @Query("SELECT COUNT(*) FROM fish_memories WHERE status = :status")
    suspend fun countByStatus(status: String): Int

    /** 清空全部记忆 */
    @Query("DELETE FROM fish_memories")
    suspend fun clearAll()

    /**
     * 删除某个会话产生的记忆
     *
     * 用户删掉一段对话时，这段对话里抽出来的记忆要一起消失 ——
     * 否则大肥鱼会一边说「我不记得了」一边又提起被删掉的事。
     */
    @Query("DELETE FROM fish_memories WHERE conversationId = :conversationId")
    suspend fun deleteByConversation(conversationId: Long)

    /**
     * 清掉「不属于任何会话」的老记忆
     *
     * MIGRATION_17_18 只回填了 `chat_messages.conversationId`，
     * 老记忆的 conversationId 仍是 NULL —— 删「最早的那段对话」（id=1）时一起清掉，
     * 否则删完它还能提起被删掉的事。
     */
    @Query("DELETE FROM fish_memories WHERE conversationId IS NULL")
    suspend fun deleteOrphaned()

    /** 记录一次复述：更新最后复述时间与次数 */
    @Query("UPDATE fish_memories SET lastRecalledAt = :now, recallCount = recallCount + 1 WHERE id IN (:ids)")
    suspend fun markRecalled(ids: List<Long>, now: Long = System.currentTimeMillis())
}
