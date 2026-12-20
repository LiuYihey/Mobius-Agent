package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.AgentToolEntity

/**
 * agent 自造工具配方 DAO
 *
 * 工具表每轮都从这张表现读 —— 新建 / 删除配方后下一轮立刻生效。
 */
@Dao
interface AgentToolDao {

    @Query("SELECT * FROM agent_tools ORDER BY id ASC")
    suspend fun getAll(): List<AgentToolEntity>

    @Query("SELECT * FROM agent_tools WHERE name = :name LIMIT 1")
    suspend fun getByName(name: String): AgentToolEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tool: AgentToolEntity): Long

    @Query("DELETE FROM agent_tools WHERE name = :name")
    suspend fun deleteByName(name: String): Int
}
