package com.deepfocus.app.ai

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * 每晚 01:00 的「入睡」任务
 *
 * 做两件事：
 * 1. 把今天的对话压成交接笔记（模型自己决定留下哪些上下文）；
 * 2. 把下一次唤醒排到 07:00，让 agent 像人一样睡到早上。
 *
 * 它和 [WakeSchedule] 是两条链：agent 的临时唤醒可以被用户消息打断，
 * 但每晚的睡眠整理必须发生。
 */
@HiltWorker
class NightlySleepWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val conversationManager: ConversationManager,
    private val wakeSchedule: WakeSchedule,
    private val aiConfigStore: AiConfigStore
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        Log.i(TAG, "入睡：整理上下文，排 07:00 起床")
        if (aiConfigStore.config.value.isValid) {
            runCatching {
                conversationManager.summarize(conversationManager.ensureCurrent())
            }.onFailure { Log.w(TAG, "睡前整理失败：${it.message}") }
        }

        // 睡到明天早上；但如果 agent 自己还留着一个 timer，就别覆盖它 ——
        // 那是它判断过「到点要看一眼」的事。没有 agent timer 时才排起床 timer。
        val pending = wakeSchedule.current()
        if (pending?.requestedBy == "agent") {
            Log.i(TAG, "agent 还有 timer（${pending.name}），今晚不覆盖")
        } else {
            wakeSchedule.setAt(
                SleepWindow.nextWakeAt(),
                name = "早上醒来看看对方",
                reason = "睡了一晚，醒来看看对方在不在、状态怎么样",
                by = "nightly"
            )
        }
        schedule(applicationContext)
        return Result.success()
    }

    companion object {
        private const val TAG = "NightlySleepWorker"

        /** WorkManager 任务名 */
        const val WORK_NAME = "infinite_agent_nightly_sleep"

        /** 排下一次 01:00 */
        fun schedule(context: Context) {
            val delay = (SleepWindow.nextSleepAt() - System.currentTimeMillis())
                .coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<NightlySleepWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
