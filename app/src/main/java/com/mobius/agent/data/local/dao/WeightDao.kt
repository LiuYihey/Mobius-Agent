package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mobius.agent.data.local.entity.WeightEntity

/**
 * 体重 DAO
 *
 * 宿主表：体重插件由 agent 现造，历史数据不随插件走。
 */
@Dao
interface WeightDao {

    @Insert
    suspend fun insert(weight: WeightEntity): Long

    @Query("SELECT * FROM weights ORDER BY recordedAt DESC LIMIT 1")
    suspend fun latest(): WeightEntity?

    /** 全量（正序），给 agent 读数据点 / 插件画曲线用 */
    @Query("SELECT * FROM weights ORDER BY recordedAt ASC")
    suspend fun getAll(): List<WeightEntity>

    @Query("DELETE FROM weights WHERE id = :id")
    suspend fun deleteById(id: Long)
}
