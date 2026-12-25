package com.mobius.agent.ai

/**
 * 一次「它自己醒来」的来源
 *
 * 不管是抛硬币、自己的 timer、事件提醒、工作区事件还是被投喂，
 * 都走同一个 agent loop、同一套上下文（人格 + 世界状态 + 用户画像 + 记忆 + 会话历史 + 当前时间），
 * 不再为不同来源维护不同的 prompt / 输出模式。
 *
 * 这里只描述「这一轮是怎么开始的」这个事实；具体说什么、做什么，
 * 由 agent 结合上下文自己判断 —— 不再塞写死的问候、问吃饭、随机动机。
 * 醒来这一轮到点就要留下一句话，不再有「保持安静」的出口。
 */
sealed class AgentWake(
    /** 写进聊天记录的消息 kind：主动开口是 PROACTIVE，事件提醒是 EVENT */
    val kind: String,
    /** 工作日志里的标题 */
    val logTitle: String
) {
    /** 抛硬币到点：自己在某个作息窗口里醒来看看 */
    class Idle(val windowId: String) : AgentWake("PROACTIVE", "自己醒来（$windowId）")

    /** 自己给自己挂的 timer 到点 */
    class Timer(val name: String, val reason: String) : AgentWake("PROACTIVE", "timer 到点：$name")

    /** 自己为某件具体的事设的提醒到点：必须围绕这件事说一句 */
    class EventReminder(val title: String, val hint: String) : AgentWake("EVENT", "事件提醒：$title")

    /** 对方在插件页面里自己动了手 */
    class WorkspaceEvent(
        val pluginName: String,
        val pluginId: String,
        val facts: String
    ) : AgentWake("PROACTIVE", "工作区事件：$pluginName")

    /** 对方投喂了大白饭 */
    class Feed(val food: String) : AgentWake("PROACTIVE", "被投喂")
}

/**
 * 主动轮的「情境说明」
 *
 * 放在 user 角色里交给统一的 agent loop。它不是台词、不是动机抽卡，
 * 只是告诉它有这样一个时刻，并引导它自己把上下文串起来思考。
 */
object AutonomousPrompt {

    /**
     * @param webSearchEnabled 当前配置支持联网搜索时才引导它查天气等实时信息，
     *   否则它查不了还容易被引导去编天气
     */
    fun situation(wake: AgentWake, webSearchEnabled: Boolean = false): String = buildString {
        appendLine("（此刻没有对方新发来的消息。下面是你自己的处境说明，不是对方在跟你说话。）")
        when (wake) {
            is AgentWake.Idle -> {
                appendLine("你在这个时刻自己醒来。先看看现在的情况，再用一句话跟对方说点什么，或者顺手做点什么。")
                if (webSearchEnabled) {
                    appendLine("如果现在是清晨、对方大概刚起床：先联网查一下对方所在城市今天的天气，主动给一句贴心的天气预报；")
                    appendLine("会下雨、下雪、大风或明显降温升温的话，顺口提醒带伞、加衣或防晒。")
                }
            }

            is AgentWake.Timer -> {
                appendLine("你之前给自己定了一个 timer「${wake.name}」，现在到点了。")
                if (wake.reason.isNotBlank()) appendLine("当时留的由头：${wake.reason}")
                if (wake.reason.contains("顺延到起床")) {
                    appendLine("这个 timer 原本落在睡眠时间，已经顺延到起床后；按现在的真实时间判断，别把它当成深夜。")
                }
                appendLine("先看看现在的真实情况，接下来做什么、怎么说由你自己决定；到点这一轮要跟对方说一句，不要沉默。")
                if (webSearchEnabled) {
                    appendLine("如果现在是清晨或这个 timer 跟早上/起床有关：可以顺手联网查一下对方所在城市今天的天气，附一句贴心的天气提醒（下雨提醒带伞、降温提醒加衣）。")
                }
            }

            is AgentWake.EventReminder -> {
                appendLine("你之前为「${wake.title}」设的提醒现在到点了。")
                if (wake.hint.isNotBlank()) appendLine(wake.hint)
                appendLine("这次到点提醒要围绕这件事，用你自己的语气说一句；不要通知腔，也不要沉默。")
            }

            is AgentWake.WorkspaceEvent -> {
                appendLine("对方刚在插件「${wake.pluginName}」（${wake.pluginId}）里自己动手做了这些操作：")
                appendLine(wake.facts)
                appendLine()
                appendLine("看看这些变化意味着什么：之前的结论、趋势、预测还成立吗？需要就重新查真实数据、")
                appendLine("挂 timer 之后再看、给对方设提醒，或用 plugin.data 更新插件数据；")
                appendLine("想改插件页面/逻辑就 plugin.propose 提个提案，对方确认后后台再做。最后用一句简短的话回应，这次不要沉默。")
            }

            is AgentWake.Feed -> {
                val foodLabel = if (wake.food.isNotBlank()) "（${wake.food}）" else ""
                appendLine("对方刚刚投喂了你一碗大白饭$foodLabel。")
                appendLine("开心地回应一句：短、暖、像真的吃到东西了；不要复述请求或写长段落。")
            }
        }
        appendLine()
        appendLine("【先自己想一想，不要套模板】")
        appendLine("把你手里的信息放在一起看：")
        appendLine("· 对方是谁、最近在忙什么、心情可能怎么样（画像、记忆、最近聊天、今天的专注和屏幕使用、")
        appendLine("  待办、提醒、经期 / 体重 / 记账 / 重要日子 / 工作区记录等，需要时先调用工具查真实数据）；")
        appendLine("· 你们聊到哪了、答应过什么、还有什么没收尾；")
        appendLine("· 现在几点、这个时间点适合说什么、不适合说什么；")
        appendLine("· 接下来今天、明天或更远一点，对方可能需要什么提醒、照顾或准备；")
        appendLine("· 以你的性格，此刻最自然的一句话或一个举动是什么。")
        appendLine("需要的话先做：查事实、给自己挂 timer（set_wakeup）、给对方设提醒（set_reminder）、")
        appendLine("写进长期记忆（memory_write）、给自己定状态 / 换心里话、用 plugin.data 读写插件数据等；")
        appendLine("需要改动插件页面或逻辑时用 plugin.propose 提提案（对方确认后才会动手写）。")
        appendLine("最后再决定怎么开口：简短、自然、像你自己会说的话；不要复述上面的分析，不要解释你在做什么。")
        appendLine("每句话尽量落在眼前具体的事上，不要只因为时间到了就套一句空泛的话。")
        appendLine("这次需要留下一句回应，不要沉默。")
    }
}
