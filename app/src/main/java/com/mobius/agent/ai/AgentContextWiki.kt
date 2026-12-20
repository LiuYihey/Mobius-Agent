package com.mobius.agent.ai

/**
 * 按需读取的上下文 Wiki。
 *
 * 核心 system prompt 只保留入口索引；详细接口、插件数据协议和场景提示
 * 不随每一轮重复发送。工具结果只存在于当次行动循环，不写入聊天历史。
 */
object AgentContextWiki {

    fun read(topic: String): String = when (topic.trim().lowercase()) {
        "", "index", "wiki" -> INDEX
        "reminder", "timer", "wakeup" -> REMINDER
        "plugin_data", "data", "storage" -> PLUGIN_DATA
        "travel", "trip" -> TRAVEL
        "proactive", "event" -> PROACTIVE
        else -> "没有这个条目。先读 context.wiki(topic=index)，再选择需要的主题。"
    }

    private val INDEX = """
【上下文 Wiki 入口】
需要细节时只读当前任务相关的一篇，不要为了“以防万一”全部读取：
- reminder：set_reminder / reminder_list / reminder_update / reminder_delete / set_wakeup / timer_list / timer_cancel 的区别、相对时间和重复规则。
- plugin_data：plugin.data、宿主存储、页面 queries/tools 与数据边界。
- travel：目的地、五档时长、最后 10 分钟筹备与交付边界。
- proactive：事件、投喂、工作区变化与主动消息的触发约束。
插件开发完整规范仍用 plugin.guide；页面视觉范式用 plugin.skill。
""".trimIndent()

    private val REMINDER = """
【提醒与唤醒】
- 用户说“10 分钟后 / 明天 / 到点提醒我”：调用 set_reminder，afterMinutes 可直接给相对分钟数；创建成功会返回提醒 id。
- 要改已有提醒（改时间 / 标题 / 重复 / 提前量 / 备注）：先 reminder_list 拿 id，再 reminder_update；只传要改的字段。
- 要取消提醒：reminder_delete（按 id 或完整标题）；不确定 id 先 reminder_list。经期提醒由经期记录自动推算，不能直接改删。
- set_wakeup 是 agent 自己稍后查看情况；用户要的提醒不要用它代替。timer_list / timer_cancel 管的是 agent 自己的 timer。
- wakeup 可能被后续用户消息插队作废；事件 reminder 到点必须说话。
- 不要在没有创建/修改/删除成功时声称已经办好。
""".trimIndent()

    private val PLUGIN_DATA = """
【插件数据边界】
- 日常读写优先 plugin.data(id, name, params)。宿主认识的接口只要插件 capabilities 允许就能直接调用，不要求 manifest 逐条列出 actions；
  manifest 的 queries / tools 主要用于页面自己的声明和自定义页面工具。
- 待办：todo.listToday / todo.add / todo.update / todo.setDone / todo.setZone / todo.remove。
- 记账：ledger.list / ledger.summary / ledger.sumByCategory / ledger.add / ledger.update / ledger.setCategory / ledger.remove。
- 体重：weight.list / weight.summary / weight.add / weight.update / weight.remove。
- 重要日子 / 经期 / 偏好 / 私有存储：day.*、cycle.*、prefs.get / prefs.set、storage.list / storage.put / storage.remove。
- storage.list(collection) 返回 {items:[…]}，每条带 _id；删除用 storage.remove(id)。
- 先查再改，不写假数据做自检；宿主接口以 plugin.guide 的完整清单为准。
- 页面协议、manifest 骨架和完整模板用 plugin.guide，不在每轮系统提示里重复。
""".trimIndent()

    private val TRAVEL = """
【赛博旅行】
- 目的地可由用户指定，也可从本地国内外景点池加权随机；去过的地方只降权，不禁用。
- 五档为 20 / 30 / 40 / 50 / 60 分钟，按真实距离粗分；未知趣味地点可由 agent 给 40–60 的建议。
- 所有档位出发即在途；最后 10 分钟开始体验设计 → reaction → 日记与配图筹备，到点交付。
- 旅游不带人格卡：就是大肥鱼和老大真的去旅行了；以真实旅行体验设计师的视角讲好文化 / 历史 / 人文 / 风景，不刻意制造意外。
- 提前结束则整趟作废；日记给用户看，reaction 只作为后续上下文事实。
""".trimIndent()

    private val PROACTIVE = """
【主动消息】
- 随机抛硬币、wakeup、事件 timer、工作区/投喂事件就是“该开口”的触发；不要再选择沉默。
- 先看与触发原因相关的真实数据，再用自己的语气说一句；不要通知腔，不要复述事件 JSON。
- 同一来源的短时间事件会合并；不要因为一次写操作连续刷多条消息。
- 主动消息和后台工作记录都不伪造用户气泡；只有真实用户输入才进入 USER 对话历史。
""".trimIndent()
}
