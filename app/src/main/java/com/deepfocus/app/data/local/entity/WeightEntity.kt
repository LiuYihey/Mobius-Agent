package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次体重记录
 *
 * 宿主表：体重插件由 agent 现造（不预装），
 * 插件删了重造，历史曲线还在。
 */
@Entity(
    tableName = "weights",
    indices = [Index(value = ["recordedAt"])]
)
data class WeightEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 公斤 */
    val kg: Double,

    val recordedAt: Long,

    val note: String? = null,

    val createdAt: Long = System.currentTimeMillis()
)
