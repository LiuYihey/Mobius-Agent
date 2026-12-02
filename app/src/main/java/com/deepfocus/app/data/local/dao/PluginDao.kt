package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.PluginEntity
import kotlinx.coroutines.flow.Flow

/**
 * 插件注册表 DAO
 *
 * 这张表是工作区入口的真源 —— 有行 = 已装 = 入口出现，
 * 没有 enabled 之类的中间态。
 */
@Dao
interface PluginDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plugin: PluginEntity)

    @Query("SELECT * FROM plugins ORDER BY installedAt ASC")
    fun observeAll(): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins ORDER BY installedAt ASC")
    suspend fun getAll(): List<PluginEntity>

    @Query("SELECT * FROM plugins WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PluginEntity?

    @Query("DELETE FROM plugins WHERE id = :id")
    suspend fun deleteById(id: String)
}
