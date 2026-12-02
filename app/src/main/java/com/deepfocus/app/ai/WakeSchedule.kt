package com.deepfocus.app.ai

import android.content.Context
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次「agent 自己排的」timer
 *
 * @param name agent 给这个 timer 起的名字，工作区会显示
 * @param reason 醒来时给自己看的由头
 */
data class WakePlan(
    val atMillis: Long,
    val name: String,
    val reason: String,
    val requestedBy: String,
    val version: Int
)

/**
 * Agent 可选的一次性自唤醒
 *
 * 主动行为的主循环是**间隔随机 + 本地掷骰**（[ProactiveScheduler] /
 * [ProactiveWorker]）—— 醒来不一定说话，保留「她自己在过日子」的随机感。
 *
 * 这里只处理另一种情况：agent 在某一轮里**主动**说「我 1 小时后想再看看」，
 * 那就按它指定的时刻单独醒一次。它是 optional 的工具（set_wakeup），
 * 不是每轮必须排的固定定时器：
 * - 没有计划 = 正常，随机唤醒照常跑；
 * - 有计划 = 到点醒一次，看到时间和自己留的由头，再决定要不要开口。
 *
 * 用户发消息不会取消已经排好的 timer：那是它自己判断「到点要再看一眼」的事，
 * 到点后由它决定说不说（stay_silent），不会被聊天悄悄取消。
 * 事件提醒仍然走 [com.deepfocus.app.events.EventScheduler]，两条链路互不覆盖。
 */
@Singleton
class WakeSchedule @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "WakeSchedule"

        /** 唯一任务名：同一时刻只允许有一个待醒计划 */
        const val WORK_NAME = "infinite_agent_wake_once"

        private const val PREFS = "agent_wake_plan"
        private const val KEY_AT = "next_wake_at"
        private const val KEY_NAME = "next_wake_name"
        private const val KEY_REASON = "next_wake_reason"
        private const val KEY_BY = "next_wake_by"
        private const val KEY_VERSION = "plan_version"

        /** 最短 1 分钟（便于实测），最长 72 小时 */
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 72 * 60
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _plan = MutableStateFlow(current())

    /** 给工作区看的「它给自己定的 timer」；null = 没排 */
    val plan: StateFlow<WakePlan?> = _plan.asStateFlow()

    /**
     * 这一轮是不是「后台唤醒」
     *
     * 后台唤醒时，排下一轮要用 APPEND —— 直接 REPLACE 会把正在跑的
     * 自己取消掉（实测 WorkManager 日志出现「was cancelled」）。
     * 用户对话轮则先取消再 REPLACE，天然不会叠加。
     */
    @Volatile
    private var backgroundTurn = false

    /** 当前计划（null = 没有） */
    fun current(): WakePlan? {
        val at = prefs.getLong(KEY_AT, 0L)
        if (at <= 0L) return null
        val reason = prefs.getString(KEY_REASON, "").orEmpty()
        return WakePlan(
            atMillis = at,
            name = prefs.getString(KEY_NAME, "").orEmpty().ifBlank { reason.ifBlank { "看看情况" } },
            reason = reason,
            requestedBy = prefs.getString(KEY_BY, "agent").orEmpty(),
            version = prefs.getInt(KEY_VERSION, 0)
        )
    }

    /**
     * 用户发消息：只记录当前版本，**不取消已经排好的 timer**
     *
     * timer 是 agent 自己判断「到点要再看一眼」才排的，和用户这一轮聊天是两件事；
     * 用户说句话就把它悄悄取消，等于它答应自己的事没做到。
     * 到点它会自己判断要不要说话（stay_silent），不会硬打扰。
     */
    fun beginUserTurn(): Int {
        backgroundTurn = false
        return prefs.getInt(KEY_VERSION, 0)
    }

    /** 后台唤醒：不动当前任务（它正在跑），只记版本号 */
    fun beginBackgroundTurn(): Int {
        backgroundTurn = true
        return prefs.getInt(KEY_VERSION, 0)
    }

    /**
     * 用户改称呼：把当前计划里出现的旧称呼换成新称呼
     *
     * timer 的 name / reason 是 agent 写的文本，本身不会跟着「关于我」的昵称变；
     * 换名字时顺手把还挂着的这一条改掉，避免工作区继续显示旧称呼。
     *
     * @return 改名后的计划；没有计划或文本里没有旧称呼时返回 null
     */
    fun renameAlias(oldName: String, newName: String): WakePlan? {
        val old = oldName.trim()
        val new = newName.trim()
        if (old.isBlank() || new.isBlank() || old == new) return null
        val plan = current() ?: return null
        val name = plan.name.replace(old, new)
        val reason = plan.reason.replace(old, new)
        if (name == plan.name && reason == plan.reason) return null
        return setAt(plan.atMillis, name, reason, plan.requestedBy)
    }

    /** agent 指定「多少分钟后」 */
    fun setAfter(
        minutes: Int,
        name: String,
        reason: String,
        by: String = "agent"
    ): WakePlan {
        val safe = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)
        return setAt(
            System.currentTimeMillis() + safe * 60_000L,
            name,
            reason,
            by
        )
    }

    /** agent 指定「哪个时刻」 */
    fun setAt(
        atMillis: Long,
        name: String,
        reason: String,
        by: String = "agent"
    ): WakePlan {
        val now = System.currentTimeMillis()
        // 睡眠时间不排主动醒来：顺延到 07:00（用户消息不受这个限制）
        val requestedSleep = SleepWindow.isSleeping(atMillis)
        val target = if (requestedSleep) SleepWindow.nextWakeAt(atMillis) else atMillis
        val at = target.coerceIn(
            now + MIN_MINUTES * 60_000L,
            now + MAX_MINUTES * 60_000L
        )
        val finalName = name.trim().ifBlank { reason.trim().ifBlank { "看看情况" } }
        val finalReason = reason.trim().ifBlank { finalName }
        val sleepNote = if (requestedSleep) "（睡眠时间，顺延到起床）" else ""
        val version = prefs.getInt(KEY_VERSION, 0) + 1
        prefs.edit()
            .putLong(KEY_AT, at)
            .putString(KEY_NAME, finalName)
            .putString(KEY_REASON, finalReason + sleepNote)
            .putString(KEY_BY, by)
            .putInt(KEY_VERSION, version)
            .apply()

        enqueue(at, finalName, finalReason + sleepNote, by)
        val plan = WakePlan(at, finalName, finalReason + sleepNote, by, version)
        _plan.value = plan
        Log.i(TAG, "排下一次醒来：${at}（$finalName / $finalReason，by=$by，v$version）")
        return plan
    }

    /**
     * 一轮结束
     *
     * 只把「这一轮算不算后台唤醒」的状态复位 ——
     * **不再兜底排下一次**。主动节奏交给随机调度器；
     * agent 这一轮里调了 set_wakeup 就按它的计划走，没调就没有一次性唤醒。
     */
    fun finishTurn(beforeVersion: Int): WakePlan? {
        backgroundTurn = false
        return if (prefs.getInt(KEY_VERSION, 0) != beforeVersion) {
            current().also { _plan.value = it }
        } else {
            null
        }
    }

    /**
     * Worker 跑完：清掉已触发的计划
     *
     * 只在版本号没变时清。它可能在这一轮里又调了 set_wakeup 排了新的 timer，
     * 那个新计划不能被这一轮的收尾误删。
     *
     * @return true = 清掉了；false = 计划已经被新的一轮替换
     */
    fun markFiredIf(version: Int): Boolean {
        if (prefs.getInt(KEY_VERSION, 0) != version) return false
        prefs.edit()
            .putLong(KEY_AT, 0L)
            .remove(KEY_NAME).remove(KEY_REASON).remove(KEY_BY)
            .apply()
        _plan.value = null
        return true
    }

    private fun enqueue(atMillis: Long, name: String, reason: String, by: String) {
        val delay = (atMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<AgentWakeWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    "name" to name,
                    "reason" to reason,
                    "by" to by
                )
            )
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            // 后台唤醒里排下一轮要「接在正在跑的这一轮后面」，
            // 不能 REPLACE —— 那会把自己取消掉。
            if (backgroundTurn) ExistingWorkPolicy.APPEND_OR_REPLACE
            else ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
