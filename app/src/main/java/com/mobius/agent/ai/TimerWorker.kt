package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mobius.agent.data.local.dao.AgentTimerDao
import com.mobius.agent.data.local.entity.AgentTimerEntity
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * timer 到点：往信箱投一封「timer 到点」的信，然后收尾
 *
 * 它**不直接调 agent** —— 所有触发源都走信箱，由 [MailboxRunner] 排队处理。
 */
@HiltWorker
class TimerWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val timerDao: AgentTimerDao,
    private val timerScheduler: TimerScheduler,
    private val mailbox: Mailbox,
    private val mailboxRunner: MailboxRunner
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(TimerScheduler.KEY_TIMER_ID, 0L)
        val timer = timerDao.getById(id) ?: return Result.success()
        if (timer.state != AgentTimerEntity.STATE_PENDING) return Result.success()

        val now = System.currentTimeMillis()
        if (timer.atMillis > now + 2_000L) {
            // 系统提前拉起：重新排一次，别把 timer 吞掉
            timerScheduler.sync()
            return Result.success()
        }

        return try {
            mailbox.postWakeupDue(
                timerId = timer.id,
                atMillis = timer.atMillis,
                name = timer.name,
                reason = timer.reason
            )
            val next = timerScheduler.nextAt(timer, now)
            timerDao.markFired(
                id = timer.id,
                state = if (next > 0L) AgentTimerEntity.STATE_PENDING else AgentTimerEntity.STATE_FIRED,
                now = now,
                nextAt = if (next > 0L) next else timer.atMillis
            )
            timerScheduler.sync()
            mailboxRunner.kick()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 协程被取消不是失败：吞掉它会破坏结构化并发，照样往上抛
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "timer 到点处理失败：${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "TimerWorker"
    }
}
