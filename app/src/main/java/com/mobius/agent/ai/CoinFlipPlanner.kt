package com.mobius.agent.ai

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * 抛硬币 —— 三类主动消息里的第三类
 *
 * 以前是「每 3 小时随机掷一次骰」，一天能冒好几次但毫无节奏。
 * 现在改成**按一天的作息窗口**掷：每个窗口只掷一次，掷中才调模型。
 *
 * | 窗口 | 时间 | 可以聊什么（只是提示，怎么说由它自己决定） |
 * |---|---|---|
 * | 清晨 | 07:00–09:00 | 可以打个招呼，问问今天怎么安排 |
 * | 中午 | 11:00–14:00 | 可以提醒吃午饭，好奇吃了什么 |
 * | 傍晚 | 17:00–20:00 | 可以提醒吃晚饭，问问今天怎么样 |
 * | 深夜 | 23:00–01:00 | 可以问问睡了没、提醒早点休息 |
 * | 睡觉 | 01:00–07:00 | 不掷硬币 |
 *
 * 窗口之间不掷硬币 —— 其它时间它想找你，会自己用 timer（set_wakeup）排。
 *
 * 掷骰、冷却、记账全部落盘：进程被杀也不会连着冒泡。
 */
@Singleton
class CoinFlipPlanner @Inject constructor(
    @ApplicationContext context: Context
) {

    data class Window(
        val id: String,
        val startHour: Int,
        /** 结束小时（可超过 24：深夜窗口跨零点） */
        val endHour: Int,
        val label: String,
        val hint: String
    )

    /** 掷中之后交给信箱的一封「信」 */
    data class Flip(
        val windowId: String,
        val dayKey: String,
        val action: ProactiveAction,
        val motive: ProactiveMotive?,
        val hint: String
    )

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 检查现在有没有到点的硬币要抛
     *
     * @return 掷中的话返回一封要投进信箱的信；没到点 / 没掷中返回 null
     */
    fun due(now: Long = System.currentTimeMillis()): Flip? {
        val plannedAt = prefs.getLong(KEY_NEXT_AT, 0L)
        val windowId = prefs.getString(KEY_NEXT_WINDOW, null)
        if (plannedAt <= 0L || windowId == null) {
            planNext(now)
            return null
        }
        if (now < plannedAt) return null

        val window = WINDOWS.firstOrNull { it.id == windowId } ?: run {
            planNext(now)
            return null
        }
        // 过期窗口不抛：进程被杀 / 关机补跑会让「中午那枚硬币」在凌晨落地，
        // 带着错误的时间标签开口。now 已经不在那个窗口里，或者离计划时刻太久，
        // 都直接重排，不掷骰。
        if (windowAt(now)?.id != window.id || now - plannedAt > GRACE_MS) {
            Log.i(TAG, "计划已过期，重排：$windowId @ $plannedAt")
            planNext(now)
            return null
        }
        val dayKey = dayKeyOf(plannedAt)

        // 一次性：这一窗口这一天的硬币已经抛过就不再抛
        val flipKey = "$windowId:$dayKey"
        if (prefs.getString(KEY_LAST_FLIP, null) == flipKey) {
            planNext(now)
            return null
        }
        prefs.edit().putString(KEY_LAST_FLIP, flipKey).apply()
        planNext(now)

        if (!roll()) {
            Log.d(TAG, "抛硬币没中：$windowId")
            return null
        }

        val action = pickAction()
        val motive = ProactiveMotive.pick()
        Log.i(TAG, "抛硬币命中：$windowId → ${action.name}")
        return Flip(
            windowId = windowId,
            dayKey = dayKey,
            action = action,
            motive = motive,
            hint = windowHint(window, now)
        )
    }

    /** 下一次抛硬币的时刻（工作区/调试用） */
    fun nextAt(): Long = prefs.getLong(KEY_NEXT_AT, 0L)

    /**
     * 保证有一个可用的计划
     *
     * **已经有未来的计划就留着** —— 否则每开一次 App 都重掷一次，
     * 「早上随机一个时刻」就变成了「每次开 App 都重抽」，那不叫随机，叫漂移。
     */
    fun ensurePlan(now: Long = System.currentTimeMillis()) {
        val plannedAt = prefs.getLong(KEY_NEXT_AT, 0L)
        if (plannedAt <= now) planNext(now)
    }

    /** 排下一次：找当前时间之后最近的窗口，在窗口里随机取一个时刻 */
    fun planNext(now: Long = System.currentTimeMillis()) {
        val zone = ZoneId.systemDefault()
        val nowTime = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()

        var candidate: Pair<Window, LocalDateTime>? = null
        for (dayOffset in 0..1) {
            val date = nowTime.toLocalDate().plusDays(dayOffset.toLong())
            WINDOWS.forEach { window ->
                val start = date.atTime(window.startHour % 24, 0)
                    .let { if (window.startHour >= 24) it.plusDays(1) else it }
                val end = date.atTime(window.endHour % 24, 0)
                    .let { if (window.endHour >= 24) it.plusDays(1) else it }
                val effectiveStart = if (start.isBefore(nowTime)) nowTime.plusMinutes(2) else start
                if (candidate == null && end.isAfter(effectiveStart)) {
                    candidate = window to randomBetween(effectiveStart, end)
                }
            }
            if (candidate != null) break
        }

        val (window, at) = candidate ?: return
        val atMillis = at.atZone(zone).toInstant().toEpochMilli()
        prefs.edit()
            .putLong(KEY_NEXT_AT, atMillis)
            .putString(KEY_NEXT_WINDOW, window.id)
            .apply()
        Log.i(TAG, "下一次抛硬币：${window.id} @ $at")
    }

    /** 掷骰：50% 起手，连着没中会慢慢加成（上限 80%） */
    private fun roll(): Boolean {
        val missStreak = prefs.getInt(KEY_MISS_STREAK, 0)
        val hitRate = (BASE_HIT_RATE + missStreak * MISS_BONUS).coerceAtMost(MAX_HIT_RATE)
        val hit = Random.nextFloat() * 100f <= hitRate
        prefs.edit()
            .putInt(KEY_MISS_STREAK, if (hit) 0 else missStreak + 1)
            .apply()
        return hit
    }

    private fun pickAction(): ProactiveAction {
        val candidates = listOf(
            ProactiveAction.CHAT,
            ProactiveAction.DAYDREAM,
            ProactiveAction.TODO_NAG,
            ProactiveAction.NUDGE,
            ProactiveAction.WANDER
        )
        return ProactiveAction.pick(Random)
            .takeIf { it in candidates }
            ?: candidates.first()
    }

    private fun windowHint(window: Window, now: Long): String {
        val clock = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date(now))
        return "现在是 $clock，${window.label}。${window.hint}" +
            "\n这只是可以聊的方向，不是台词 —— 用你自己的性格和语气说，" +
            "也可以说别的。这次抛硬币已经抛中，你要真的开口说一句。"
    }

    private fun randomBetween(from: LocalDateTime, to: LocalDateTime): LocalDateTime {
        val fromMillis = from.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val toMillis = to.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (toMillis <= fromMillis) return from
        return java.time.Instant.ofEpochMilli(fromMillis + Random.nextLong(toMillis - fromMillis))
            .atZone(ZoneId.systemDefault())
            .toLocalDateTime()
    }

    private fun dayKeyOf(millis: Long): String =
        java.time.Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toString()

    /** 把一封掷中的硬币转成信箱 payload（调试/日志用） */
    fun toJson(flip: Flip): JSONObject = JSONObject()
        .put("window", flip.windowId)
        .put("action", flip.action.name)
        .put("motive", flip.motive?.name ?: "")
        .put("hint", flip.hint)

    companion object {
        private const val TAG = "CoinFlip"
        private const val PREFS = "agent_coin_flip"
        private const val KEY_NEXT_AT = "next_at"
        private const val KEY_NEXT_WINDOW = "next_window"
        private const val KEY_LAST_FLIP = "last_flip"
        private const val KEY_MISS_STREAK = "miss_streak"

        private const val BASE_HIT_RATE = 50f
        private const val MISS_BONUS = 10f
        private const val MAX_HIT_RATE = 80f

        /** 计划时刻过了多久还算数：超过就作废重排，不掷过期窗口的硬币 */
        private const val GRACE_MS = 30 * 60 * 1000L

        /** 一天的四个窗口（睡觉时间 01:00–07:00 不掷） */
        val WINDOWS = listOf(
            Window(
                id = "morning",
                startHour = 7,
                endHour = 9,
                label = "清晨，你刚醒",
                hint = "可以跟对方打个招呼，问问今天怎么安排；也可以说点别的。"
            ),
            Window(
                id = "lunch",
                startHour = 11,
                endHour = 14,
                label = "中午",
                hint = "可以提醒对方记得吃午饭，好奇一下吃了什么；也可以聊点别的。"
            ),
            Window(
                id = "dinner",
                startHour = 17,
                endHour = 20,
                label = "傍晚",
                hint = "可以提醒对方记得吃晚饭，问问今天过得怎么样。"
            ),
            Window(
                id = "bedtime",
                startHour = 23,
                endHour = 25,
                label = "深夜",
                hint = "可以问问对方睡了没，提醒早点休息；语气放轻，别开新话题。"
            )
        )

        /** 现在是不是睡觉时间（不掷硬币） */
        fun isSleeping(now: Long = System.currentTimeMillis()): Boolean = SleepWindow.isSleeping(now)

        /** 当前时间落在哪个窗口里（没有就 null） */
        fun windowAt(now: Long = System.currentTimeMillis()): Window? {
            val hour = java.time.Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
            return WINDOWS.firstOrNull { window ->
                if (window.endHour > 24) hour >= window.startHour || hour < (window.endHour - 24)
                else hour >= window.startHour && hour < window.endHour
            }
        }

        /** 今天（本地日期），用于去重键 */
        fun today(): LocalDate = LocalDate.now()
    }
}
