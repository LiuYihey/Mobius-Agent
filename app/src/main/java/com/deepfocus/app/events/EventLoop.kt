package com.deepfocus.app.events

import com.deepfocus.app.ai.FishBrain
import com.deepfocus.app.ai.FishNotifier
import com.deepfocus.app.data.local.entity.EventEntity
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 事件回路
 *
 * 到点之后跑一次「带事件的系统提示」，让她用自己的口吻说一句话；
 * 同时写进聊天记录并弹一条通知 —— 用户回来能看到，不是一次性丢失的提醒。
 *
 * **不做免打扰顺延**：用户主动说「X 分钟后提醒我」就是要在那个时刻被提醒。
 * 以前这里会把夜里到点的事件悄悄改到次日 08:00，工作区看起来像「时间被重置」，
 * 而且到点没有任何消息 —— 这是 bug，不是产品行为。
 */
@Singleton
class EventLoop @Inject constructor(
    private val fishBrain: FishBrain,
    private val fishNotifier: FishNotifier,
    private val cyclePredictor: CyclePredictor
) {

    data class Outcome(
        val text: String? = null
    )

    /**
     * 处理一个到点的事件
     *
     * @param event 已确认到达触发时刻
     */
    suspend fun fire(event: EventEntity): Outcome {
        val text = speak(event) ?: fallbackLine(event)

        // 先落聊天，再发通知：通知可能被系统折叠、被用户划掉，或者没有权限；
        // 聊天里的这句才是「她确实说过」的凭证。
        insertQuietly(text)
        fishNotifier.notifyProactive(
            title = "大肥鱼",
            body = text
        )

        return Outcome(text = text)
    }

    /** 下一次触发时刻；0 = 不再重复 */
    suspend fun nextAt(event: EventEntity, firedAt: Long): Long {
        return when (event.repeatRule) {
            EventEntity.REPEAT_DAILY -> firedAt + DAY_MS
            EventEntity.REPEAT_YEARLY -> plusMonths(firedAt, 12)
            EventEntity.REPEAT_MONTHLY -> plusMonths(firedAt, 1)
            EventEntity.REPEAT_CYCLE -> {
                val next = cyclePredictor.nextStartMillis()
                when {
                    next == null -> 0L
                    event.title.contains("前") -> next - DAY_MS
                    else -> next
                }
            }

            else -> 0L
        }
    }

    private suspend fun speak(event: EventEntity): String? {
        val note = event.note?.takeIf { it.isNotBlank() }
        val hint = buildString {
            append("现在是提醒时间，事件是「${event.title}」。")
            if (note != null) append("你之前记着：$note。")
            append("用你自己的话说一句，20 字以内，不要通知腔。")
        }
        return runCatching { fishBrain.speakForEvent(event.title, hint) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun fallbackLine(event: EventEntity): String {
        val note = event.note?.takeIf { it.isNotBlank() }
        return if (note != null) "${event.title}。$note" else "记着今天：${event.title}。"
    }

    private suspend fun insertQuietly(text: String) {
        runCatching { fishBrain.pushAssistantMessage(text, "EVENT") }
    }

    private fun plusMonths(millis: Long, months: Long): Long {
        val date = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        return date.plusMonths(months)
            .atTime(9, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
