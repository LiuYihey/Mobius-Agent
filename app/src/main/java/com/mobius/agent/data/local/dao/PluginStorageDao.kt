package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mobius.agent.data.local.entity.PluginStorageEntity

/**
 * 插件私有集合 DAO
 */
@Dao
interface PluginStorageDao {

    @Insert
    suspend fun insert(doc: PluginStorageEntity): Long

    /** 分页读（新的在前）；total 用 [count] 拿 */
    @Query(
        "SELECT * FROM plugin_storage WHERE pluginId = :pluginId AND collection = :collection " +
            "ORDER BY updatedAt DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun list(
        pluginId: String,
        collection: String,
        limit: Int = 500,
        offset: Int = 0
    ): List<PluginStorageEntity>

    /** 集合里的全部行（新的在前）—— 摘要聚合要统计全量，不能被分页截断 */
    @Query(
        "SELECT * FROM plugin_storage WHERE pluginId = :pluginId AND collection = :collection " +
            "ORDER BY updatedAt DESC"
    )
    suspend fun listAll(pluginId: String, collection: String): List<PluginStorageEntity>

    @Query(
        "SELECT COUNT(*) FROM plugin_storage WHERE pluginId = :pluginId AND collection = :collection"
    )
    suspend fun count(pluginId: String, collection: String): Int

    /** 按 id 直接取一行（删除确认文案要用，不能靠翻前 500 行去找） */
    @Query(
        "SELECT * FROM plugin_storage WHERE pluginId = :pluginId AND collection = :collection AND id = :id LIMIT 1"
    )
    suspend fun getById(pluginId: String, collection: String, id: Long): PluginStorageEntity?

    @Query("DELETE FROM plugin_storage WHERE pluginId = :pluginId")
    suspend fun deleteAllForPlugin(pluginId: String)

    /** 删掉集合里的某一行（页面/agent 都需要能删） */
    @Query("DELETE FROM plugin_storage WHERE id = :id AND pluginId = :pluginId")
    suspend fun deleteById(pluginId: String, id: Long): Int
}
