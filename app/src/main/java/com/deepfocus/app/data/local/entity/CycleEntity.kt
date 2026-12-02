package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次经期记录
 *
 * 宿主表：经期插件由 agent 现造（不预装），预测逻辑在宿主
 * （`CyclePredictor` 取最近 3 次的周期均值），插件只负责记和看。
 *
 * [startDate] 存 `yyyy-MM-dd` 而不是时间戳 —— 经期按「天」算，
 * 用时间戳会在时区/夏令时上漂出一天。
 */
@Entity(
    tableName = "cycles",
    indices = [Index(value = ["startDate"])]
)
data class CycleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 这次经期开始日（yyyy-MM-dd，本地） */
    val startDate: String,

    /** 经期持续几天 */
    val periodDays: Int = 5,

    /** 这次与上次的间隔天数（第一次可填常见值） */
    val cycleLength: Int = 28,

    val createdAt: Long = System.currentTimeMillis()
)
