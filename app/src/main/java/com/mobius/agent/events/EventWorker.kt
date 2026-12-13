package com.mobius.agent.events

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mobius.agent.ai.Mailbox
import com.mobius.agent.ai.MailboxRunner
import com.mobius.agent.data.local.dao.EventDao
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * 事件提醒 Worker
 *
 * 一条一次性任务对应一个事件；到点后**往信箱投一封「事件提醒」的信**，
 * 由 [MailboxRunner] 排队处理（生成它的话 → 落聊天 → 必要时弹通知）。
 *
 * 以前这里直接调 agent：和用户消息、timer 同时到就会两轮 agent 互相踩。
 *
 * 防重：`lastFiredAt >= atMillis` 直接跳过（重进、重启、系统补跑都算）。
 */
@HiltWorker
class EventWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val eventDao: EventDao,
    private val eventLoop: EventLoop,
    private val scheduler: EventScheduler,
    private val mailbox: Mailbox,
    private val mailboxRunner: MailboxRunner
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(EventScheduler.KEY_EVENT_ID, 0L)
        if (id <= 0L) return Result.success()

        val event = eventDao.getById(id) ?: return Result.success()
        val now = System.currentTimeMillis()

        // 还没到点（系统提前拉起）：重排，不算触发
        if (event.atMillis > now + 2000L) {
            scheduler.scheduleAll()
            return Result.success()
        }

        // 已经触发过（同一 atMillis 不重复）
        if (event.lastFiredAt >= event.atMillis) return Result.success()

        return try {
            mailbox.postEventTimerDue(
                eventId = event.id,
                atMillis = event.atMillis,
                title = event.title,
                kind = event.kind,
                note = event.note,
                notifyBeforeMin = event.notifyBeforeMin
            )
            val next = eventLoop.nextAt(event, now)
            if (next > now) {
                eventDao.markFired(id = event.id, firedAt = now, nextAtMillis = next)
            } else {
                // 一次性提醒：已经兑现，删除，不再留在工作区
                eventDao.deleteById(event.id)
            }
            scheduler.scheduleAll()
            mailboxRunner.start()
            mailboxRunner.kick()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("EventWorker", "事件触发失败，稍后重试：${e.message}")
            Result.retry()
        }
    }
}
