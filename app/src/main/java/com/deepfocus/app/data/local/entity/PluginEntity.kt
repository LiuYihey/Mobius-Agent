package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 已装插件的注册行
 *
 * **插件是唯一单位**，没有内置/第三方之分，也没有 enabled —— 存在即生效，删除即消失。
 * 代码在 `plugins/{id}/`，这里只存「装了什么、哪个版本、清单长什么样」。
 *
 * [manifestJson] 是 manifest 的原始 JSON（槽位、能力、工具、查询都在里面），
 * 启动时由 `PluginRegistry` 解析并登记槽位，所以这张表是工作区入口的真源。
 */
@Entity(tableName = "plugins")
data class PluginEntity(
    /** 插件 id（反向域名，如 com.deepfocus.todo） */
    @PrimaryKey
    val id: String,

    /** 语义化版本 */
    val version: String,

    /** manifest 原文 */
    val manifestJson: String,

    /** 安装时间（同序槽位按它排先后） */
    val installedAt: Long = System.currentTimeMillis()
)
