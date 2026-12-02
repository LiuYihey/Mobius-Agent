package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.deepfocus.app.data.local.entity.PluginStorageEntity

/**
 * 插件私有集合 DAO
 */
@Dao
interface PluginStorageDao {

    @Insert
    suspend fun insert(doc: PluginStorageEntity): Long

    @Query(
        "SELECT * FROM plugin_storage WHERE pluginId = :pluginId AND collection = :collection " +
            "ORDER BY updatedAt DESC LIMIT :limit"
    )
    suspend fun list(pluginId: String, collection: String, limit: Int = 500): List<PluginStorageEntity>

    @Query("DELETE FROM plugin_storage WHERE pluginId = :pluginId")
    suspend fun deleteAllForPlugin(pluginId: String)
}
