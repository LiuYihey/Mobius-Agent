package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * agent 自己定的一个 timer
 *
 * 以前全局只能挂一个 timer（新的覆盖旧的），这不够用：
 * 经期这种需要「提前几天关心 + 到点提醒 + 之后回访」的事，天然要挂好几个。
 *
 * 现在每个 timer 是一行：agent 想挂几个挂几个，可以列出来看、可以取消其中任意一个。
 * 到点由调度器把一封 [MailKind.EVENT_TIMER_DUE] 投进信箱，agent 醒来围绕这件事直接说一句。
 */
@Entity(
    tableName = "agent_timers",
    indices = [Index(value = ["atMillis"]), Index(value = ["state"])]
)
data class AgentTimerEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** timer 名字（工作区显示） */
    val name: String,

    /** 到点时给自己看的由头 */
    val reason: String,

    /** 下一次触发时刻 */
    val atMillis: Long,

    /** none / hourly / hourly:N（每 N 小时）/ daily / weekly / monthly / yearly */
    val repeatRule: String = REPEAT_NONE,

    /** agent / user */
    val createdBy: String = "agent",

    /** PENDING / FIRED / CANCELLED */
    val state: String = STATE_PENDING,

    val createdAt: Long = System.currentTimeMillis(),

    val firedAt: Long = 0L
) {
    companion object {
        const val STATE_PENDING = "PENDING"
        const val STATE_FIRED = "FIRED"

        const val REPEAT_NONE = "none"
        const val REPEAT_HOURLY = "hourly"
        const val REPEAT_DAILY = "daily"
        const val REPEAT_WEEKLY = "weekly"
        const val REPEAT_MONTHLY = "monthly"
        const val REPEAT_YEARLY = "yearly"

        /** hourly / hourly:N 的间隔毫秒；不是小时级重复返回 0 */
        fun hourlyStepMillis(rule: String): Long {
            val raw = rule.trim().lowercase()
            val hours = when {
                raw == REPEAT_HOURLY -> 1
                raw.startsWith("$REPEAT_HOURLY:") ->
                    raw.removePrefix("$REPEAT_HOURLY:").toIntOrNull() ?: 0
                else -> 0
            }
            return if (hours in 1..720) hours * 60L * 60L * 1000L else 0L
        }
    }
}
