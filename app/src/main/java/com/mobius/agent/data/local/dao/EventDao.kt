package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mobius.agent.data.local.entity.EventEntity
import kotlinx.coroutines.flow.Flow

/**
 * 事件提醒 DAO
 *
 * 这条链路回答的是「到点必须找你」，不是「我现在想不想说话」。
 */
@Dao
interface EventDao {

    @Insert
    suspend fun insert(event: EventEntity): Long

    /** 工作区展示用：atMillis = 0 是历史遗留的「已触发一次性提醒」空壳，不再显示 */
    @Query("SELECT * FROM events WHERE atMillis > 0 ORDER BY atMillis ASC")
    fun observeAll(): Flow<List<EventEntity>>

    @Query("SELECT * FROM events ORDER BY atMillis ASC")
    suspend fun getAll(): List<EventEntity>

    @Query("SELECT * FROM events WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): EventEntity?

    /** 触发后：记下时间并重排下一次（yearly / cycle 由调用方算好新时刻） */
    @Query("UPDATE events SET lastFiredAt = :firedAt, atMillis = :nextAtMillis WHERE id = :id")
    suspend fun markFired(id: Long, firedAt: Long, nextAtMillis: Long)

    @Query("UPDATE events SET atMillis = :atMillis, notifyBeforeMin = :notifyBeforeMin, note = :note WHERE id = :id")
    suspend fun reschedule(id: Long, atMillis: Long, notifyBeforeMin: Int, note: String?)

    /** agent / 用户改提醒：标题、时间、重复规则、提前量、备注一起更新 */
    @Query(
        "UPDATE events SET title = :title, atMillis = :atMillis, repeatRule = :repeatRule, " +
            "notifyBeforeMin = :notifyBeforeMin, note = :note WHERE id = :id"
    )
    suspend fun updateEvent(
        id: Long,
        title: String,
        atMillis: Long,
        repeatRule: String,
        notifyBeforeMin: Int,
        note: String?
    )

    /** 删插件时按 owner 清理它设的提醒 */
    @Query("DELETE FROM events WHERE ownerPluginId = :pluginId")
    suspend fun deleteByOwner(pluginId: String)

    /** 删掉宿主维护的经期提醒（重新对账前先清干净） */
    @Query("DELETE FROM events WHERE kind = 'cycle' AND ownerPluginId IS NULL")
    suspend fun deleteHostCycleEvents()

    @Query("DELETE FROM events WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 事件回路按标题查重（避免同一天重复建） */
    @Query("SELECT * FROM events WHERE title = :title AND kind = :kind LIMIT 1")
    suspend fun findByTitle(title: String, kind: String): EventEntity?

    /**
     * 只查宿主维护的那一条
     *
     * 经期对账用它：插件自己建的事件即使同名同 kind 也不能被宿主改时间或删掉。
     */
    @Query("SELECT * FROM events WHERE title = :title AND kind = :kind AND ownerPluginId IS NULL LIMIT 1")
    suspend fun findHostByTitle(title: String, kind: String): EventEntity?
}
