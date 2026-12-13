package com.mobius.agent.events

import com.mobius.agent.data.local.dao.CycleDao
import com.mobius.agent.data.local.dao.EventDao
import com.mobius.agent.data.local.entity.EventEntity
import com.mobius.agent.data.repository.UserProfileRepository
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 经期预测
 *
 * 取最近 3 次的周期均值；不足 3 次用画像里的默认值；再没有就 28 天。
 * 预测只做一件事：算出下一次开始日，然后重排两条提醒。
 *
 * 提醒由宿主维护（ownerPluginId 为空）—— 经期插件可以删了重造，
 * 这两条提醒不跟着插件走，重新装回来时按 `cycles` 表对账就行。
 */
@Singleton
class CyclePredictor @Inject constructor(
    private val cycleDao: CycleDao,
    private val eventDao: EventDao,
    private val eventScheduler: EventScheduler,
    private val userProfileRepository: UserProfileRepository
) {

    /** 近 3 次均值 */
    suspend fun averageLength(): Int {
        val recent = cycleDao.recent(3).map { it.cycleLength }.filter { it in 15..90 }
        if (recent.isNotEmpty()) return recent.sum() / recent.size
        val fallback = userProfileRepository.get()?.cycleDefaultLength ?: 28
        return fallback.takeIf { it in 15..90 } ?: 28
    }

    /** 下一次开始日（早上 9 点），没有记录时返回 null */
    suspend fun nextStartMillis(): Long? {
        val latest = cycleDao.recent(1).firstOrNull() ?: return null
        val start = runCatching { LocalDate.parse(latest.startDate) }.getOrNull() ?: return null
        val next = start.plusDays(averageLength().toLong())
        return next.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /**
     * 对账：按当前预测重排两条经期提醒
     *
     * 没有记录、或预测日已经过去 → 清掉旧提醒（等用户记新的周期）。
     *
     * **不能先删再插**：那样每次进程启动都会得到新的行 id 和 `lastFiredAt = 0`，
     * 预测日已过期的用户会被反复提醒。必须走「查到就改」，保住 id 与触发记录。
     */
    suspend fun reconcile() {
        val next = nextStartMillis()
        val now = System.currentTimeMillis()
        if (next == null || next <= now) {
            removeHostCycleEvents()
            return
        }
        val soonAt = next - SOON_LEAD_DAYS * DAY_MS
        if (soonAt > now) {
            upsert(title = TITLE_SOON, atMillis = soonAt, note = "过两天你可能会不太舒服")
        } else {
            removeByTitle(TITLE_SOON)
        }
        upsert(title = TITLE_FIRST_DAY, atMillis = next, note = "今天别太勉强")
    }

    private suspend fun removeHostCycleEvents() {
        eventDao.getAll()
            .filter { it.kind == EventEntity.KIND_CYCLE && it.ownerPluginId == null }
            // 先取消已排的任务，否则它们到点还会把进程拉起来空跑一次
            .forEach { eventScheduler.cancel(it.id) }
        eventDao.deleteHostCycleEvents()
    }

    private suspend fun removeByTitle(title: String) {
        eventDao.findHostByTitle(title, EventEntity.KIND_CYCLE)?.let {
            eventScheduler.cancel(it.id)
            eventDao.deleteById(it.id)
        }
    }

    private suspend fun upsert(title: String, atMillis: Long, note: String) {
        // 只认宿主自己那一条：插件建的同名事件不能被这里改时间
        val existing = eventDao.findHostByTitle(title, EventEntity.KIND_CYCLE)
        if (existing != null) {
            eventDao.reschedule(
                id = existing.id,
                atMillis = atMillis,
                notifyBeforeMin = 0,
                note = note
            )
        } else {
            eventDao.insert(
                EventEntity(
                    title = title,
                    kind = EventEntity.KIND_CYCLE,
                    atMillis = atMillis,
                    repeatRule = EventEntity.REPEAT_CYCLE,
                    notifyBeforeMin = 0,
                    note = note,
                    ownerPluginId = null,
                    createdBy = "agent"
                )
            )
        }
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L

        /** 「经期快到了」这条提醒的标题（EventLoop 按它算提前量） */
        const val TITLE_SOON = "经期快到了"

        /** 「经期第一天」这条提醒的标题 */
        const val TITLE_FIRST_DAY = "经期第一天"

        /** 「快到了」比预测日提前几天 */
        const val SOON_LEAD_DAYS = 2
    }
}
