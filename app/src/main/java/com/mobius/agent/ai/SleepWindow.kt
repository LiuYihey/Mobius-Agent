package com.mobius.agent.ai

import java.util.Calendar

/**
 * Agent 的固定作息
 *
 * 它像人一样睡觉：01:00 入睡，07:00 起床。
 * - 睡眠时间内不主动开口（用户发消息除外）；
 * - agent 自己排的唤醒如果落在睡眠时间，顺延到 07:00；
 * - 07:00 起床后的第一次唤醒，由它自己决定说什么。
 */
object SleepWindow {

    const val START_HOUR = 1
    const val END_HOUR = 7

    /** 现在是不是睡眠时间（01:00–06:59） */
    fun isSleeping(now: Long = System.currentTimeMillis()): Boolean {
        val hour = calendar(now).get(Calendar.HOUR_OF_DAY)
        return hour in START_HOUR until END_HOUR
    }

    /** 下一次 07:00（如果现在还没到 07:00，就是今天） */
    fun nextWakeAt(now: Long = System.currentTimeMillis()): Long {
        val c = calendar(now)
        if (c.get(Calendar.HOUR_OF_DAY) >= END_HOUR) {
            c.add(Calendar.DAY_OF_YEAR, 1)
        }
        c.set(Calendar.HOUR_OF_DAY, END_HOUR)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun calendar(now: Long): Calendar =
        Calendar.getInstance().apply { timeInMillis = now }
}
