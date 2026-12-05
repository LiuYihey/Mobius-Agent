package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mobius.agent.data.local.entity.AgentTimerEntity
import kotlinx.coroutines.flow.Flow

/**
 * agent timer DAO —— 支持同时挂多个 timer
 */
@Dao
interface AgentTimerDao {

    @Insert
    suspend fun insert(timer: AgentTimerEntity): Long

    @Query("SELECT * FROM agent_timers WHERE state = 'PENDING' ORDER BY atMillis ASC")
    fun observePending(): Flow<List<AgentTimerEntity>>

    @Query("SELECT * FROM agent_timers WHERE state = 'PENDING' ORDER BY atMillis ASC")
    suspend fun pending(): List<AgentTimerEntity>

    @Query("SELECT * FROM agent_timers WHERE id = :id")
    suspend fun getById(id: Long): AgentTimerEntity?

    /** 到点了：一次性 timer 标记已触发；重复 timer 排下一次 */
    @Query("UPDATE agent_timers SET state = :state, firedAt = :now, atMillis = :nextAt WHERE id = :id")
    suspend fun markFired(id: Long, state: String, now: Long, nextAt: Long)

    @Query("UPDATE agent_timers SET state = 'CANCELLED' WHERE id = :id")
    suspend fun cancel(id: Long)

    @Query("UPDATE agent_timers SET state = 'CANCELLED' WHERE state = 'PENDING' AND name = :name")
    suspend fun cancelByName(name: String): Int

    @Query("DELETE FROM agent_timers WHERE state != 'PENDING' AND createdAt < :before")
    suspend fun purgeOld(before: Long)
}
