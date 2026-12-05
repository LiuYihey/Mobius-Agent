package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一个重要日子
 *
 * 生日、纪念日、自定义日子统一在这一张表，用 [type] 区分。
 * 写入后由宿主排一条 `events` 提醒；插件删了再装回来，
 * 宿主按这张表对账，提醒自动重建。
 *
 * [year] 只有生日用得上 —— 有它才算得出「今年几岁」，说得具体。
 */
@Entity(tableName = "important_days")
data class ImportantDayEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 日子名（「妈妈的生日」） */
    val title: String,

    /** birthday / anniversary / other */
    val type: String,

    /** 1-12 */
    val month: Int,

    /** 1-31 */
    val day: Int,

    /** 年份（选填；生日填了才知道几岁） */
    val year: Int? = null,

    /** 交给它的上下文（「她不喜欢惊喜」） */
    val note: String? = null,

    /** 提前几天提醒 */
    val remindBeforeDays: Int = 3,

    /**
     * 方向：countdown = 倒数日（距离下一次发生还有几天）；countup = 正数日（从那天起已经第几天）
     *
     * 正数日必须有 [year]，否则算不出「已经多少天」。
     */
    val direction: String = DIRECTION_COUNTDOWN,

    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_BIRTHDAY = "birthday"
        const val TYPE_ANNIVERSARY = "anniversary"
        const val TYPE_OTHER = "other"

        const val DIRECTION_COUNTDOWN = "countdown"
        const val DIRECTION_COUNTUP = "countup"
    }
}
