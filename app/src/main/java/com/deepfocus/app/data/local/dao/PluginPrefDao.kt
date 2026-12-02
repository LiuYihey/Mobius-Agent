package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.PluginPrefEntity

/**
 * 插件私有键值 DAO
 *
 * 命名空间由 `pluginId` 天然隔离，插件之间读不到彼此的键。
 */
@Dao
interface PluginPrefDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(pref: PluginPrefEntity)

    @Query("SELECT value FROM plugins_prefs WHERE pluginId = :pluginId AND prefKey = :key LIMIT 1")
    suspend fun get(pluginId: String, key: String): String?

    @Query("SELECT * FROM plugins_prefs WHERE pluginId = :pluginId")
    suspend fun getAllForPlugin(pluginId: String): List<PluginPrefEntity>

    @Query("DELETE FROM plugins_prefs WHERE pluginId = :pluginId")
    suspend fun deleteAllForPlugin(pluginId: String)
}
