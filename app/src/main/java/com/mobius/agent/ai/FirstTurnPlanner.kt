package com.mobius.agent.ai

import org.json.JSONObject

/** 首轮工具权限：只读/提案可直接执行，真正的写操作必须交给后台。 */
object FirstTurnPlanner {
    fun isAllowed(call: ToolCall, readOnly: Boolean): Boolean = when (call.name) {
        FishToolkit.TOOL_BEGIN_BACKGROUND_WORK -> true
        PluginAgentTools.TOOL_PLUGIN_PROPOSE -> true
        else -> readOnly
    }

    fun backgroundTask(call: ToolCall): String = buildString {
        appendLine(call.arguments.optString("task").trim())
        appendLine("这是首轮已经告知用户要去做的事。请直接执行，不要再次询问已经明确的信息。")
        append("只在结果确实值得追加一条消息时调用 report_to_user；否则完成工具操作后直接结束。")
    }

    fun reportContent(call: ToolCall): String =
        call.arguments.optString("content").trim()

    fun isReport(call: ToolCall): Boolean = call.name == FishToolkit.TOOL_REPORT_TO_USER

    fun isHandoff(call: ToolCall): Boolean = call.name == FishToolkit.TOOL_BEGIN_BACKGROUND_WORK

    fun ack(call: ToolCall): String =
        call.arguments.optString("ack").trim()

    fun isWriteDenied(call: ToolCall, readOnly: Boolean): Boolean =
        !isAllowed(call, readOnly)
}
