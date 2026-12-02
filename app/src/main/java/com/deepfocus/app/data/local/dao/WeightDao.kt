package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.deepfocus.app.data.local.entity.WeightEntity
import kotlinx.coroutines.flow.Flow

/**
 * 体重 DAO
 *
 * 宿主表：体重插件由 agent 现造，历史数据不随插件走。
 */
@Dao
interface WeightDao {

    @Insert
    suspend fun insert(weight: WeightEntity): Long

    /** 最近 N 条（曲线用，按时间正序返回，画图直接能用） */
    @Query(
        "SELECT * FROM (SELECT * FROM weights ORDER BY recordedAt DESC LIMIT :limit) " +
            "ORDER BY recordedAt ASC"
    )
    fun observeRecent(limit: Int = 30): Flow<List<WeightEntity>>

    @Query("SELECT * FROM weights ORDER BY recordedAt DESC LIMIT 1")
    suspend fun latest(): WeightEntity?

    /** 全量（正序），给 agent 读数据点 / 插件画曲线用 */
    @Query("SELECT * FROM weights ORDER BY recordedAt ASC")
    suspend fun getAll(): List<WeightEntity>

    @Query("DELETE FROM weights WHERE id = :id")
    suspend fun deleteById(id: Long)
}
