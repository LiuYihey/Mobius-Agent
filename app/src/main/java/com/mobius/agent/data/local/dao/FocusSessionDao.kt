package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.FocusSessionEntity

/**
 * 专注会话的数据访问对象（DAO）
 * 提供对 focus_sessions 表的插入、更新和查询操作
 */
@Dao
interface FocusSessionDao {

    /**
     * 插入一条专注会话记录
     * @param entity 待插入的会话实体
     * @return 新插入记录的 ID
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: FocusSessionEntity): Long

    /**
     * 更新指定会话的结束时间和时长
     * @param id 会话 ID
     * @param endTime 结束时间戳（毫秒）
     * @param duration 会话时长（秒）
     */
    @Query("UPDATE focus_sessions SET endTime = :endTime, durationSeconds = :duration WHERE id = :id")
    suspend fun updateEndTime(id: Long, endTime: Long, duration: Int)

    /**
     * 查询指定时间范围内的专注会话列表
     * @param start 起始时间戳（毫秒）
     * @param end 结束时间戳（毫秒）
     * @return 符合条件的会话列表
     */
    @Query("SELECT * FROM focus_sessions WHERE startTime BETWEEN :start AND :end ORDER BY startTime DESC")
    suspend fun getSessionsByDateRange(start: Long, end: Long): List<FocusSessionEntity>

    /**
     * 与区间有交集的会话（跨零点的会话按区间裁剪后计入）
     *
     * [getSessionsByDateRange] 按开始时刻归属，适合趋势图按日聚合；
     * 算「今天专注了多久」要用这个 —— 23:50 开始、00:30 结束的那一段
     * 只该算今天这 30 分钟，而不是整段丢掉。
     */
    @Query("SELECT * FROM focus_sessions WHERE startTime <= :end AND (endTime IS NULL OR endTime >= :start) ORDER BY startTime DESC")
    suspend fun getSessionsOverlapping(start: Long, end: Long): List<FocusSessionEntity>

    /**
     * 查找尚未结束的会话（endTime 为 null）
     *
     * 用途：Activity 被系统回收后重建 → 新的 FocusViewModel 接管原会话，
     * 需要找到原来那一行才能在结束时正确回填时长，不留 endTime=null 的孤儿行。
     */
    @Query("SELECT * FROM focus_sessions WHERE endTime IS NULL ORDER BY startTime DESC LIMIT 1")
    suspend fun getOpenSession(): FocusSessionEntity?
}
