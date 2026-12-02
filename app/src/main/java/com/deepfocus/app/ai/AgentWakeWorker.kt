package com.deepfocus.app.ai

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Agent 自管理唤醒的一次性任务
 *
 * 与旧的 [ProactiveWorker] 不同：
 * - 不是固定周期，而是 [WakeSchedule] 按 agent 指定的时刻排的一次性任务；
 * - 跑完必须留下下一轮计划，否则循环就断了。
 */
@HiltWorker
class AgentWakeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val wakeSchedule: WakeSchedule,
    private val scheduler: ProactiveScheduler,
    private val aiConfigStore: AiConfigStore
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val name = inputData.getString("name").orEmpty().ifBlank { "看看情况" }
        val reason = inputData.getString("reason").orEmpty()
        val by = inputData.getString("by").orEmpty().ifBlank { "agent" }
        Log.i(TAG, "timer 到点：$name（$reason，by=$by）")

        // 先记下这一版计划；收尾时只清「还是这一版」的计划。
        val planVersion = wakeSchedule.beginBackgroundTurn()

        val config = aiConfigStore.config.value
        if (!config.isValid || !config.enabled) {
            // 没有模型可用来兑现这句话，清掉这条 timer，避免工作区里永远挂着一条不会响的记录
            Log.i(TAG, "没有可用的 AI 配置，timer 结束")
            wakeSchedule.markFiredIf(planVersion)
            wakeSchedule.finishTurn(planVersion)
            return Result.success()
        }

        return try {
            // timer 到点必醒，但说不说由 agent 自己决定（stay_silent）。
            // agent 自己设的 timer 会把说出口的话同时发到通知栏。
            scheduler.tickOnce(
                timerName = name,
                timerReason = reason,
                force = true,
                notify = by == "agent"
            )
            // 这一轮跑完才清计划：中途抛错还能 retry，不会悄悄丢提醒
            wakeSchedule.markFiredIf(planVersion)
            wakeSchedule.finishTurn(planVersion)
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "唤醒处理失败：${e.message}", e)
            // 保留计划，交给 WorkManager 的 retry 再试一次
            wakeSchedule.finishTurn(planVersion)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "AgentWakeWorker"
    }
}
