package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.deepfocus.app.data.local.entity.CycleEntity

/**
 * 经期记录 DAO
 *
 * 预测（`CyclePredictor`）只读最近几次，取周期均值。
 */
@Dao
interface CycleDao {

    @Insert
    suspend fun insert(cycle: CycleEntity): Long

    /** 最近几次记录（预测用，按开始日倒序） */
    @Query("SELECT * FROM cycles ORDER BY startDate DESC LIMIT :limit")
    suspend fun recent(limit: Int = 6): List<CycleEntity>

    @Query("SELECT * FROM cycles ORDER BY startDate DESC")
    suspend fun getAll(): List<CycleEntity>

    @Query("DELETE FROM cycles WHERE id = :id")
    suspend fun deleteById(id: Long)
}
