package com.mobius.agent.ai

/**
 * 大肥鱼主动行为
 *
 * 参照 dsh-speak-up（DeepSeek Harness 生态的「主动开口」插件）：
 * 主动开口必须有由头，不是「系统让我说句话」。
 *
 * 现在主动消息分三类，各走各的触发源，但都汇进同一个信箱：
 * - **事件驱动**：用户在插件页面动了手（[MailKind.PLUGIN_EVENT]）；
 * - **timer 到点**：它自己挂的 timer（[MailKind.TIMER_DUE]）；
 * - **抛硬币**：按作息窗口掷中（[MailKind.COIN_FLIP]）。
 */
enum class ProactiveAction(
    /** 该行为对应的 system prompt 指令 */
    val hint: String,
    /** 默认权重（相对值，非概率） */
    val weight: Int,
    /** 冷却时间：同一种行为在此时间内不重复触发 */
    val cooldownMillis: Long
) {
    /** 闲聊：没事找话说（摸鱼、敷衍这类是 IP 的核心人格簇） */
    CHAT(
        hint = "你现在有点无聊，想随口跟对方说句话。",
        weight = 40,
        cooldownMillis = 8 * 60 * 1000L
    ),

    /** 提醒：该专注了 */
    NUDGE(
        hint = "你想随口提一句，让对方把手上的正事做完再玩。像朋友提一嘴，别像监工。",
        weight = 20,
        cooldownMillis = 15 * 60 * 1000L
    ),

    /** 发呆：你自己在胡思乱想 */
    DAYDREAM(
        hint = "你刚才发了一会儿呆，脑子里冒出些奇怪的想法，想跟对方念叨念叨。",
        weight = 12,
        cooldownMillis = 25 * 60 * 1000L
    ),

    /** 饿了：想吃东西 */
    HUNGRY(
        // 是否真的饥饿以 WorldContext/FishMood 为准；未饥饿时不得借这个由头讨饭。
        hint = "你想随口跟对方说句话。只有当前状态确实饥饿时才可以提到大白饭，否则不要提吃饭。",
        weight = 6,
        cooldownMillis = 90 * 60 * 1000L
    ),

    /** 巡游：出去转了一圈 */
    WANDER(
        hint = "你刚才在自己的小世界里转了一圈，看到了些有意思的东西。",
        weight = 8,
        cooldownMillis = 40 * 60 * 1000L
    ),

    /** 睡觉：困了 */
    SLEEP(
        hint = "你有点困了，想眯一会儿。",
        weight = 5,
        cooldownMillis = 60 * 60 * 1000L
    ),

    /** 催办：对方今天的待办还没做完 */
    TODO_NAG(
        hint = "你想提醒对方一下今天还有什么事没做完。像朋友提一嘴，别像闹钟。",
        weight = 25,
        cooldownMillis = 30 * 60 * 1000L
    ),

    /**
     * 自己定的 timer 到点了
     *
     * 不参与随机抽卡（weight = 0）—— 只有 timer 到点那一封信会用这个由头。
     */
    CHECKIN(
        hint = "你之前给自己定了一个 timer，现在到点了，醒来看看情况。",
        weight = 0,
        cooldownMillis = 0L
    );

    companion object {
        /** 按权重随机抽一个动作 */
        fun pick(random: kotlin.random.Random = kotlin.random.Random.Default): ProactiveAction {
            val total = entries.sumOf { it.weight }
            var roll = random.nextInt(total)
            for (action in entries) {
                roll -= action.weight
                if (roll < 0) return action
            }
            return CHAT
        }
    }
}

/**
 * 开口的「由头」
 *
 * 借鉴 dsh-mnemo-proactive 的分类：主动开口必须有理由，
 * 不能是「系统让我说句话」。分类决定注入给模型的动机文案，
 * 让模型输出的是「她自己的念头」而不是「一条通知」。
 *
 * 注意：这里的 hint 是**兜底文案**。如果用户在人格卡里写了
 * 「主动开口的动机」，那一段会作为总约束追加在后面，
 * 优先级高于这里的分类 —— 用户改写动机 = 用户认领这个角色。
 */
enum class ProactiveMotive(
    /** 注入给模型的动机描述 */
    val hint: String,
    /** 权重 */
    val weight: Int
) {
    /** 情绪：心情有波动，想找对方说说 */
    EMOTION(
        hint = "你心里有点情绪，说不上来是什么就是想跟对方念叨两句。",
        weight = 20
    ),

    /** 里程碑：刚刚发生了什么值得庆祝/纪念的事 */
    MILESTONE(
        hint = "刚刚发生了一件对你来说有意义的事，你想跟对方说一声。",
        weight = 12
    ),

    /** 联想：看到了什么/想到了什么，跟对方有关 */
    ASSOCIATION(
        hint = "你刚才看到/想到一件事，脑子里一下子冒出跟对方有关的念头，就想提一嘴。",
        weight = 22
    ),

    /** 记忆：想起对方之前说过的事 */
    MEMORY(
        hint = "你忽然想起对方之前说过的一件事，想起来就顺手问一句。",
        weight = 18
    ),

    /** 沉默：太久没人理你了 */
    SILENCE(
        hint = "好久没人跟你说话了，你有点闷，想随便冒个泡。",
        weight = 28
    );

    companion object {
        /** 按权重随机抽一个由头 */
        fun pick(random: kotlin.random.Random = kotlin.random.Random.Default): ProactiveMotive {
            val total = entries.sumOf { it.weight }
            var roll = random.nextInt(total)
            for (motive in entries) {
                roll -= motive.weight
                if (roll < 0) return motive
            }
            return SILENCE
        }
    }
}
