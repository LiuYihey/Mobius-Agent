package com.deepfocus.app.data.local.entity

import androidx.room.Entity

/**
 * 插件私有键值
 *
 * 每个插件一个隔离命名空间（`pluginId + prefKey` 主键），
 * 插件的开关、连续天数、上次选中项这类零散状态都放这儿 ——
 * 不挤进宿主表，删插件时整片清掉。
 */
@Entity(tableName = "plugins_prefs", primaryKeys = ["pluginId", "prefKey"])
data class PluginPrefEntity(
    val pluginId: String,

    val prefKey: String,

    val value: String,

    val updatedAt: Long = System.currentTimeMillis()
)
