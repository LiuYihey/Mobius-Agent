package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * agent 信箱里的一封「信」
 *
 * 所有会触发 agent 跑一轮的东西都先落成一行信，再由**唯一一个**消费者按顺序处理：
 * 用户消息、插件页面里用户的写操作、timer 到点、事件提醒到点、随机抛硬币。
 *
 * 为什么要有这一层（对齐 Anthropic《Building always-on agents》的 event inbox）：
 * - 两个事件同时到达会让两轮 agent 互相踩（竞态）；
 * - 进程被杀会丢掉还没处理的事件；
 * - 每来一个事件就跑一轮，会把用户训练成无视通知。
 *
 * 状态机：PENDING → LEASED → DONE / DEAD（失败重试用回 PENDING）。
 * [sourceKey] 唯一，天然去重：同一个来源重复投递（比如插件连点两下）只会有一封。
 */
@Entity(
    tableName = "agent_mailbox",
    indices = [
        Index(value = ["sourceKey"], unique = true),
        Index(value = ["state", "priority", "createdAt"])
    ]
)
data class MailEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 信的种类，见 [MailKind] */
    val kind: String,

    /** 去重键：同一个来源同一件事只投一次 */
    val sourceKey: String,

    /** 内容（JSON 字符串），交给 agent 的事实 */
    val payload: String,

    /** PENDING / LEASED / DONE / DEAD */
    val state: String = STATE_PENDING,

    /** 越小越先处理：0 = 用户消息，1 = 事件 timer，2 = 事件驱动，3 = wakeup，4 = 抛硬币（见 [MailKind.priorityOf]） */
    val priority: Int = PRIORITY_NORMAL,

    val createdAt: Long = System.currentTimeMillis(),

    /** 被消费者领走的时间；0 = 没被领过 */
    val leasedAt: Long = 0L,

    val finishedAt: Long = 0L,

    /** 领走次数（失败重试会累加） */
    val attempts: Int = 0,

    /** 处理结果备注（失败原因等） */
    val note: String? = null
) {
    companion object {
        const val STATE_PENDING = "PENDING"
        const val STATE_LEASED = "LEASED"
        const val STATE_DONE = "DONE"
        const val STATE_DEAD = "DEAD"

        const val PRIORITY_NORMAL = 1

        /** 领走超过这个时间还没结束 = 消费者死了，信退回待处理 */
        const val LEASE_TIMEOUT_MS = 5 * 60 * 1000L
    }
}

/**
 * 信的种类 —— agent 的五种消息
 *
 * 全部先落进信箱再处理，避免并发时两轮 agent 互相踩。
 */
object MailKind {
    /** ① 回复用户的消息 —— 优先级最高，可以把排队的 wakeup 顶掉 */
    const val USER_MESSAGE = "USER_MESSAGE"

    /** ② 自己 set 的 wakeup（agent 想稍后再看看）—— **会被用户消息插队顶掉** */
    const val WAKEUP_DUE = "WAKEUP_DUE"

    /** ③ 自己为事件设好的 timer（生日、交房租…）—— **不受其它消息影响** */
    const val EVENT_TIMER_DUE = "EVENT_TIMER_DUE"

    /** ④ 事件驱动的主动消息：工作区状态更新 / 被投喂了大白饭 */
    const val EVENT_DRIVEN = "EVENT_DRIVEN"

    /** ⑤ 随机抛硬币命中 */
    const val COIN_FLIP = "COIN_FLIP"

    /** 插件提案（等用户点「让它做」，不算消息） */
    const val PROPOSAL = "PROPOSAL"

    /** 用户确认了插件提案：开始造插件（和聊天排同一条队，同一时刻只跑一轮 agent） */
    const val PLUGIN_BUILD = "PLUGIN_BUILD"

    /**
     * 各类消息的处理优先级（越小越先）
     *
     * - 用户消息最先：它正在等你回话；
     * - 事件 timer 紧随其后：这是「不能漏」的事；
     * - 事件驱动次之：刚刚发生的变化值得马上反应；
     * - wakeup 再后：只是「想再看一眼」，用户开口就该让位；
     * - 抛硬币最后：纯随机，赶上什么算什么。
     */
    fun priorityOf(kind: String): Int = when (kind) {
        USER_MESSAGE -> 0
        PLUGIN_BUILD -> 0
        EVENT_TIMER_DUE -> 1
        EVENT_DRIVEN -> 2
        WAKEUP_DUE -> 3
        COIN_FLIP -> 4
        else -> 2
    }
}
