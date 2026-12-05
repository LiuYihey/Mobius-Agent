package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一条事件提醒
 *
 * 「在某件具体的事上，到点必须找你」—— 和随机主动唤醒是两套调度
 * （见 reminders-profile 设计文档），不要混。
 *
 * 没有 `enabled`：停用不是产品动作 —— 要么改时间，要么删掉。
 * 删插件时按 [ownerPluginId] 一并清掉它设的提醒。
 */
@Entity(
    tableName = "events",
    indices = [Index(value = ["atMillis"]), Index(value = ["ownerPluginId"])]
)
data class EventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 事件名（「妈妈的生日」） */
    val title: String,

    /** birthday / cycle / anniversary / custom */
    val kind: String,

    /** 下一次触发时刻 */
    val atMillis: Long,

    /** none / yearly / monthly / cycle */
    val repeatRule: String,

    /** 提前多少分钟（0 = 到点才提） */
    val notifyBeforeMin: Int = 0,

    /** 交给它的上下文 */
    val note: String? = null,

    /** 设这条提醒的插件 id（宿主/agent 直设则为 null） */
    val ownerPluginId: String? = null,

    /** user / agent */
    val createdBy: String,

    /** 上次触发时间（0 = 还没触发过），防重复 */
    val lastFiredAt: Long = 0L
) {
    companion object {
        const val REPEAT_NONE = "none"
        const val REPEAT_DAILY = "daily"
        const val REPEAT_YEARLY = "yearly"
        const val REPEAT_MONTHLY = "monthly"
        const val REPEAT_CYCLE = "cycle"

        const val KIND_BIRTHDAY = "birthday"
        const val KIND_CYCLE = "cycle"
        const val KIND_ANNIVERSARY = "anniversary"
        const val KIND_CUSTOM = "custom"
    }
}
