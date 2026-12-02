package com.deepfocus.app.events

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.deepfocus.app.data.local.dao.EventDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 事件提醒调度
 *
 * 每个事件一条**一次性** WorkManager 任务，到点由系统拉起。
 * 和随机主动唤醒是两套：这条链路回答的是「到点必须找你」。
 *
 * 重排策略：每次任何事件变化后调 [scheduleAll]，
 * 用 unique work 的 REPLACE 覆盖同一事件名的旧任务，天然幂等。
 */
@Singleton
class EventScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val eventDao: EventDao
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val KEY_EVENT_ID = "eventId"
        private const val WORK_PREFIX = "deep_focus_event_"
    }

    /** 给所有还没有到点的事件排上任务 */
    suspend fun scheduleAll() {
        val now = System.currentTimeMillis()
        eventDao.getAll().forEach { event ->
            // 已经过点的事件也要排（延迟 0）：否则设备关过机、改过时区之后，
            // 它们会永远停在过去，既不会触发也不会消失。
            val delay = (event.atMillis - now).coerceAtLeast(0L)

            val request = OneTimeWorkRequestBuilder<EventWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_EVENT_ID to event.id))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_PREFIX + event.id,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    /** 非 suspend 场景用（Application 启动、插件写入后） */
    fun scheduleAllAsync() {
        scope.launch { runCatching { scheduleAll() } }
    }

    /** 删除事件时取消它的任务 */
    fun cancel(eventId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_PREFIX + eventId)
    }
}
