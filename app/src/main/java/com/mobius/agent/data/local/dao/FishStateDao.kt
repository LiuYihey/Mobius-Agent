package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.FishStateEntity
import kotlinx.coroutines.flow.Flow

/**
 * 大肥鱼状态 DAO（单条，id = 1）
 */
@Dao
interface FishStateDao {

    @Query("SELECT * FROM fish_state WHERE id = 1")
    fun observe(): Flow<FishStateEntity?>

    @Query("SELECT * FROM fish_state WHERE id = 1")
    suspend fun get(): FishStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: FishStateEntity)
}
