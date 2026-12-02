package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 用户画像（单行，id 固定 1）
 *
 * **只放结构化字段** —— 「我不喜欢香菜」这类自由偏好仍然走
 * `fish_memories`，不往这张表里塞。塞进来的必须是能算的东西：
 * 城市（算距离）、生日（算岁数）、周期（算下次）、作息（挑唤醒时机）。
 */
@Entity(tableName = "user_profile")
data class UserProfileEntity(
    @PrimaryKey
    val id: Int = 1,

    /** 所在城市（引导必填） */
    val city: String,

    /** 城市纬度（M2 的 GeoTable 解析；暂时 0 = 未知） */
    val lat: Double = 0.0,

    /** 城市经度 */
    val lon: Double = 0.0,

    /** 生日：月（选填） */
    val birthdayMonth: Int? = null,

    /** 生日：日（选填） */
    val birthdayDay: Int? = null,

    /** 是否开启经期关注（选填） */
    val cycleEnabled: Boolean = false,

    /** 默认周期天数 */
    val cycleDefaultLength: Int = 28,

    /** 免打扰开始（HH:mm） */
    val quietStart: String = "23:30",

    /** 免打扰结束（HH:mm） */
    val quietEnd: String = "08:00",

    /** 平时几点醒（选填，影响主动唤醒时机） */
    val wakeAt: String? = null,

    /** 平时几点睡（选填） */
    val sleepAt: String? = null,

    /** 希望大肥鱼怎么称呼自己（选填） */
    val nickname: String? = null,

    /** 自定义的自我介绍，会注入聊天上下文（选填） */
    val aboutMe: String? = null,

    val updatedAt: Long = System.currentTimeMillis()
)
