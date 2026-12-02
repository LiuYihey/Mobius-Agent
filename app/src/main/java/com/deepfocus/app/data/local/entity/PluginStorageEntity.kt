package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 插件私有集合
 *
 * 键值存不下的结构化数据（打卡记录、自定义字段……）放这里，
 * 一条文档一行 [docJson]，按 [collection] 分组。
 *
 * 为什么不在宿主表里加列：插件的需求千奇百怪，
 * 每来一个就往宿主表加字段，迁移会失控。私有集合让插件自理，
 * 宿主只管「隔离 + 随插件删除一起清掉」。
 */
@Entity(
    tableName = "plugin_storage",
    indices = [Index(value = ["pluginId", "collection"])]
)
data class PluginStorageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    val pluginId: String,

    /** 插件自己起的集合名 */
    val collection: String,

    /** 一条文档的 JSON */
    val docJson: String,

    val updatedAt: Long = System.currentTimeMillis()
)
