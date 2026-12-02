package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.ImportantDayEntity
import kotlinx.coroutines.flow.Flow

/**
 * 重要日子 DAO
 *
 * 写入后由宿主重排 `events`；插件删了再装，宿主按这张表对账。
 */
@Dao
interface ImportantDayDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(day: ImportantDayEntity): Long

    @Query("SELECT * FROM important_days ORDER BY month ASC, day ASC")
    fun observeAll(): Flow<List<ImportantDayEntity>>

    @Query("SELECT * FROM important_days ORDER BY month ASC, day ASC")
    suspend fun getAll(): List<ImportantDayEntity>

    @Query("SELECT * FROM important_days WHERE type = :type")
    suspend fun getByType(type: String): List<ImportantDayEntity>

    @Delete
    suspend fun delete(day: ImportantDayEntity)

    @Query("DELETE FROM important_days WHERE id = :id")
    suspend fun deleteById(id: Long)
}
