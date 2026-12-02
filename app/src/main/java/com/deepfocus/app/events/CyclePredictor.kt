package com.deepfocus.app.events

import com.deepfocus.app.data.local.dao.CycleDao
import com.deepfocus.app.data.local.dao.EventDao
import com.deepfocus.app.data.local.entity.EventEntity
import com.deepfocus.app.data.repository.UserProfileRepository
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
     * 没有记录 → 清掉旧提醒（不硬编一个日期吓人）。
     */
    suspend fun reconcile() {
        eventDao.deleteHostCycleEvents()

        val next = nextStartMillis() ?: return
        val twoDaysBefore = next - 2 * DAY_MS

        upsert(
            title = "经期快到了",
            atMillis = twoDaysBefore,
            note = "过两天你可能会不太舒服"
        )
        upsert(
            title = "经期第一天",
            atMillis = next,
            note = "今天别太勉强"
        )
    }

    private suspend fun upsert(title: String, atMillis: Long, note: String) {
        val existing = eventDao.findByTitle(title, EventEntity.KIND_CYCLE)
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
    }
}
