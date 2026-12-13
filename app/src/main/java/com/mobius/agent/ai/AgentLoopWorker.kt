package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * agent 的后台循环（WorkManager 兜底）
 *
 * 进程被系统杀掉时，进程内的那条循环就不跑了。这个 Worker 由系统调度，
 * 每 15 分钟做三件事：
 * 1. 看抛硬币到点没 —— 到点了先本地掷骰，掷中才往信箱投信（省额度）；
 * 2. 把 agent 挂的 timer 重新排上（改过时间、关过机之后不会漏）；
 * 3. 把信箱里还没处理的信处理掉。
 *
 * 真正的处理永远在 [MailboxRunner] 里排队执行，这里只负责「投递 + 唤醒」。
 */
@HiltWorker
class AgentLoopWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val mailbox: Mailbox,
    private val mailboxRunner: MailboxRunner,
    private val coinFlipPlanner: CoinFlipPlanner,
    private val timerScheduler: TimerScheduler
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            coinFlipPlanner.due()?.let { flip ->
                mailbox.postCoinFlip(
                    windowId = flip.windowId,
                    dayKey = flip.dayKey,
                    action = flip.action.name,
                    motive = flip.motive?.name ?: "",
                    hint = flip.hint
                )
            }
            timerScheduler.sync()
            mailboxRunner.start()
            mailboxRunner.drain()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 协程被取消不是失败：吞掉它会破坏结构化并发，照样往上抛
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "后台循环异常：${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "AgentLoopWorker"
        private const val WORK_NAME = "agent_loop"
        private const val INTERVAL_MINUTES = 15L

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AgentLoopWorker>(
                INTERVAL_MINUTES, TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
