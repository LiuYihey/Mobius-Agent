package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.mobius.agent.data.local.dao.AgentTimerDao
import com.mobius.agent.data.local.entity.AgentTimerEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * agent 的 timer 调度 —— 可以同时挂很多个
 *
 * 以前全局只有一个 timer（[WakeSchedule]），新的会把旧的覆盖掉。
 * 经期这种「提前几天关心 + 到点提醒 + 之后回访」的事天然要好几个 timer，
 * 所以改成一行一个 timer：想挂几个挂几个，能列出来看，也能单独取消。
 *
 * 到点不直接跑 agent：只往信箱投一封 [com.mobius.agent.data.local.entity.MailKind.TIMER_DUE]，
 * 由 [MailboxRunner] 排队处理（避免和用户消息、事件提醒抢）。
 */
@Singleton
class TimerScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val timerDao: AgentTimerDao
) {

    companion object {
        private const val TAG = "TimerScheduler"
        const val KEY_TIMER_ID = "timerId"
        private const val WORK_PREFIX = "agent_timer_"

        /** 已触发 / 已取消的 timer 留多久（7 天） */
        private const val TIMER_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

        /** 最短 1 分钟，最长 30 天 */
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 30 * 24 * 60
    }

    /** agent 指定「多少分钟后」 */
    suspend fun setAfter(
        minutes: Int,
        name: String,
        reason: String,
        repeatRule: String = AgentTimerEntity.REPEAT_NONE,
        by: String = "agent"
    ): AgentTimerEntity = setAt(
        atMillis = System.currentTimeMillis() + minutes.coerceIn(MIN_MINUTES, MAX_MINUTES) * 60_000L,
        name = name,
        reason = reason,
        repeatRule = repeatRule,
        by = by
    )

    /** agent 指定「哪个时刻」 */
    suspend fun setAt(
        atMillis: Long,
        name: String,
        reason: String,
        repeatRule: String = AgentTimerEntity.REPEAT_NONE,
        by: String = "agent"
    ): AgentTimerEntity {
        val now = System.currentTimeMillis()
        // 睡觉时间不排主动醒来：顺延到 07:00
        val requestedSleep = SleepWindow.isSleeping(atMillis)
        val target = if (requestedSleep) SleepWindow.nextWakeAt(atMillis) else atMillis
        val at = target.coerceIn(now + MIN_MINUTES * 60_000L, now + MAX_MINUTES * 60_000L)
        val finalName = name.trim().ifBlank { reason.trim().ifBlank { "看看情况" } }
        val finalReason = reason.trim().ifBlank { finalName } +
            if (requestedSleep) "（睡眠时间，顺延到起床）" else ""

        val timer = AgentTimerEntity(
            name = finalName,
            reason = finalReason,
            atMillis = at,
            repeatRule = repeatRule,
            createdBy = by
        )
        val id = timerDao.insert(timer)
        val saved = timer.copy(id = id)
        enqueue(saved)
        Log.i(TAG, "挂了 timer #${id}「$finalName」@ $at（$repeatRule）")
        return saved
    }

    /** 取消一个 timer */
    suspend fun cancel(id: Long): Boolean {
        val timer = timerDao.getById(id) ?: return false
        if (timer.state != AgentTimerEntity.STATE_PENDING) return false
        timerDao.cancel(id)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_PREFIX + id)
        return true
    }

    /** 按名字取消（agent 记不住 id 时用） */
    suspend fun cancelByName(name: String): Int {
        val count = timerDao.cancelByName(name.trim())
        if (count > 0) sync()
        return count
    }

    suspend fun pending(): List<AgentTimerEntity> = timerDao.pending()

    fun observePending() = timerDao.observePending()

    /** 把所有还没到点的 timer 重新排上（开机 / 进程重启 / 改过时间之后） */
    suspend fun sync() {
        // 顺手清掉早已触发 / 取消的历史 timer —— 不清的话这张表会无限增长
        runCatching { timerDao.purgeOld(System.currentTimeMillis() - TIMER_RETENTION_MS) }
        timerDao.pending().forEach { enqueue(it) }
    }

    /**
     * 重复 timer 的下一次时刻；0 = 不再重复
     *
     * 从计划时刻起**逐周期推进**到 firedAt 之后：系统晚拉起一次
     * 不能让重复 timer 永久失效（对齐 [com.mobius.agent.events.EventLoop]）。
     */
    fun nextAt(timer: AgentTimerEntity, firedAt: Long): Long {
        // 小时级重复按固定间隔推进（不受时区 / 夏令时影响）
        val hourlyStep = AgentTimerEntity.hourlyStepMillis(timer.repeatRule)
        if (hourlyStep > 0L) {
            var next = timer.atMillis + hourlyStep
            if (next <= firedAt) {
                val steps = (firedAt - timer.atMillis) / hourlyStep + 1
                next = timer.atMillis + steps * hourlyStep
            }
            return next
        }
        val zone = ZoneId.systemDefault()
        val base = Instant.ofEpochMilli(timer.atMillis).atZone(zone)
        val time = base.toLocalTime()
        var nextDate = when (timer.repeatRule) {
            AgentTimerEntity.REPEAT_DAILY -> base.toLocalDate().plusDays(1)
            AgentTimerEntity.REPEAT_WEEKLY -> base.toLocalDate().plusWeeks(1)
            AgentTimerEntity.REPEAT_MONTHLY -> base.toLocalDate().plusMonths(1)
            AgentTimerEntity.REPEAT_YEARLY -> base.toLocalDate().plusYears(1)
            else -> return 0L
        }
        var next = nextDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
        while (next <= firedAt) {
            nextDate = when (timer.repeatRule) {
                AgentTimerEntity.REPEAT_DAILY -> nextDate.plusDays(1)
                AgentTimerEntity.REPEAT_WEEKLY -> nextDate.plusWeeks(1)
                AgentTimerEntity.REPEAT_MONTHLY -> nextDate.plusMonths(1)
                else -> nextDate.plusYears(1)
            }
            next = nextDate.atTime(time).atZone(zone).toInstant().toEpochMilli()
        }
        return next
    }

    private fun enqueue(timer: AgentTimerEntity) {
        val delay = (timer.atMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<TimerWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_TIMER_ID to timer.id))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_PREFIX + timer.id,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
