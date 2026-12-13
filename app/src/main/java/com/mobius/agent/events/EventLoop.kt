package com.mobius.agent.events

import com.mobius.agent.data.local.entity.EventEntity
import java.time.Instant
import java.time.LocalDate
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

    /**
     * 下一次触发时刻；0 = 不再重复
     *
     * 从**计划时刻**（[EventEntity.atMillis]）起逐周期推进到 firedAt 之后：
     * 系统晚拉起一次不能把用户设的时刻冲掉（「晚上 8 点交房租」下个月还是晚上 8 点），
     * 也不能因为晚触发一次就永久漂移。和 [com.mobius.agent.ai.TimerScheduler.nextAt] 同一套算法。
     */
    suspend fun nextAt(event: EventEntity, firedAt: Long): Long {
        if (event.repeatRule == EventEntity.REPEAT_CYCLE) {
            val next = cyclePredictor.nextStartMillis() ?: return 0L
            // 「经期快到了」比「经期第一天」早两天。标题是 CyclePredictor 写死的两选一，
            // 原来用 `contains("前")` 判断，而标题里根本没有「前」字 → 两条提醒会挤在同一时刻
            return if (event.title == CyclePredictor.TITLE_SOON) {
                next - CyclePredictor.SOON_LEAD_DAYS * DAY_MS
            } else {
                next
            }
        }

        val zone = ZoneId.systemDefault()
        val base = Instant.ofEpochMilli(event.atMillis).atZone(zone)
        val time = base.toLocalTime()
        val step: (LocalDate) -> LocalDate = when (event.repeatRule) {
            EventEntity.REPEAT_DAILY -> { date -> date.plusDays(1) }
            EventEntity.REPEAT_MONTHLY -> { date -> date.plusMonths(1) }
            EventEntity.REPEAT_YEARLY -> { date -> date.plusYears(1) }
            else -> return 0L
        }

        var nextDate = step(base.toLocalDate())
        var next = nextDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
        while (next <= firedAt) {
            nextDate = step(nextDate)
            next = nextDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
        }
        return next
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
