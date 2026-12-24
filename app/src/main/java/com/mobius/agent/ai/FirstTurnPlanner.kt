package com.mobius.agent.ai

/** 首轮工具的协议判定。 */
object FirstTurnPlanner {
    /**
     * 终止型工具：执行完就结束本轮，结果**不回灌**给模型
     *
     * 提案卡片是工具直接摆到聊天里的，模型不需要知道工具返回了什么；
     * 回灌一句固定话术反而会让它照着改写回复（实测三次回复一字不差）。
     */
    fun isTerminal(call: ToolCall): Boolean =
        call.name == PluginAgentTools.TOOL_PLUGIN_PROPOSE ||
            call.name == FishToolkit.TOOL_STAY_SILENT

    /** 决定保持安静：本轮不发任何聊天消息 */
    fun isSilent(call: ToolCall): Boolean =
        call.name == FishToolkit.TOOL_STAY_SILENT

    fun reportContent(call: ToolCall): String =
        call.arguments.optString("content").trim()

    fun isReport(call: ToolCall): Boolean = call.name == FishToolkit.TOOL_REPORT_TO_USER
}
