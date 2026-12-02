package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.AgentWorkLogEntity

/**
 * 工作记录 DAO
 *
 * 聊天页不读这张表 —— 它只服务于行动层上下文和问题排查。
 */
@Dao
interface AgentWorkLogDao {

    /** 记一条工作过程 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: AgentWorkLogEntity): Long

    /** 某会话最近的工作记录（新的在前） */
    @Query("SELECT * FROM agent_work_logs WHERE conversationId = :conversationId ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentByConversation(conversationId: Long, limit: Int): List<AgentWorkLogEntity>

    /** 删除某会话的全部工作记录（删会话时用） */
    @Query("DELETE FROM agent_work_logs WHERE conversationId = :conversationId")
    suspend fun deleteByConversation(conversationId: Long)

    /** 清空全部工作记录 */
    @Query("DELETE FROM agent_work_logs")
    suspend fun clearAll()
}
