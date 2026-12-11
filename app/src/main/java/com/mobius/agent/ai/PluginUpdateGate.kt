package com.mobius.agent.ai

import com.mobius.agent.plugin.PluginDraftStore

/**
 * 一次造 / 改插件后台 loop 的会话状态
 *
 * 三件事要跟着这一轮走，不能跨轮继承：
 * - 读过哪些 skill（说明书）；
 * - 动过哪些草稿；
 * - 给哪些已装插件开过更新会话。
 */
class PluginBuildSession {
    /** 本轮读过的 skill 名 */
    val skillsRead = mutableSetOf<String>()

    /** 本轮动过的草稿 id */
    val touchedDrafts = mutableSetOf<String>()

    /** 本轮通过 plugin.update 打开的更新会话 */
    val updateSessions = mutableSetOf<String>()
}

/**
 * 改已装插件的闸门判定
 *
 * 全是纯函数：结构上保证「先读说明书 → 开更新会话 → 读完整代码 → 落盘 → 测试 → 推送 → 汇报」，
 * 不靠提示词里写禁令。
 */
object PluginUpdateGate {

    /** 更新会话的说明书 */
    const val SKILL_UPDATE = "plugin-update"

    /** 可视化范式与配色那份 skill */
    const val SKILL_VIZ = "plugin-viz"

    /** 草稿里还留着、没推走的东西 */
    data class PendingDraft(
        val id: String,
        val test: PluginDraftStore.TestRecord?,
        val fingerprint: String
    )

    /** 动手写页面之前必须先读可视化 skill（配色与范式都在里面） */
    fun skillBlocker(vizSkillRead: Boolean): String? =
        if (vizSkillRead) null else "先读 plugin.skill（可视化范式与配色），再动手写。"

    /** 开更新会话之前，必须先读说明书、而且这个插件确实装着 */
    fun updateBlocker(skillRead: Boolean, installed: Boolean): String? = when {
        !installed -> "工作区里没有这个插件。改已装插件先 plugin.list 看 id；新插件直接 plugin.draft.write。"
        !skillRead -> "先读说明书 plugin.update.skill：读完才知道改一个已装插件要走哪几步。"
        else -> null
    }

    /** 动已装插件的草稿之前，必须已经开了更新会话 */
    fun sessionBlocker(installed: Boolean, updateOpen: Boolean): String? =
        if (installed && !updateOpen) {
            "这是已经装着的插件：先读 plugin.update.skill，再 plugin.update(id) 打开更新会话，" +
                "才能读到它的完整代码并改它。"
        } else {
            null
        }

    /** 汇报闸门：本次动过的草稿必须测过、推过 */
    fun reportBlocker(pending: List<PendingDraft>): String? {
        val first = pending.firstOrNull() ?: return null
        val blocker = PluginDraftStore.publishBlocker(first.test, first.fingerprint)
        return if (blocker != null) {
            "草稿 ${first.id} 还没过关：$blocker 先把草稿测过再汇报。"
        } else {
            "草稿 ${first.id} 测试通过了，但还没推送：先 plugin.draft.publish 推送进工作区，再汇报。"
        }
    }
}
