package com.mobius.agent.events

import com.mobius.agent.data.local.entity.EventEntity
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 事件回路
 *
 * 事件提醒到点后由 [EventWorker] 往信箱投一封「事件提醒」的信，
 * 由 [com.mobius.agent.ai.MailboxRunner] 排队处理（生成它的话 → 落聊天 → 必要时弹通知）。
 *
 * 这里只剩一件事：算下一次什么时候再触发。
 *
 * **不做免打扰顺延**：用户主动说「X 分钟后提醒我」就是要在那个时刻被提醒。
 */
@Singleton
class EventLoop @Inject constructor(
    private val cyclePredictor: CyclePredictor
) {

    /** 下一次触发时刻；0 = 不再重复 */
    suspend fun nextAt(event: EventEntity, firedAt: Long): Long {
        return when (event.repeatRule) {
            EventEntity.REPEAT_DAILY -> firedAt + DAY_MS
            EventEntity.REPEAT_YEARLY -> plusMonths(firedAt, 12)
            EventEntity.REPEAT_MONTHLY -> plusMonths(firedAt, 1)
            EventEntity.REPEAT_CYCLE -> {
                val next = cyclePredictor.nextStartMillis() ?: return 0L
                // 「经期快到了」比「经期第一天」早两天。标题是 CyclePredictor 写死的两选一，
                // 原来用 `contains("前")` 判断，而标题里根本没有「前」字 → 两条提醒会挤在同一时刻
                if (event.title == CyclePredictor.TITLE_SOON) {
                    next - CyclePredictor.SOON_LEAD_DAYS * DAY_MS
                } else {
                    next
                }
            }

            else -> 0L
        }
    }

    private fun plusMonths(millis: Long, months: Long): Long {
        val date = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        return date.plusMonths(months)
            .atTime(9, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
