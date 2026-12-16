package com.mobius.agent.ai

import org.json.JSONObject

/**
 * 提案卡片标记 `⟦plugin-proposal:{json}⟧` 的**模型侧**读法
 *
 * 卡片是给用户看的 UI：正文里只存标记，界面把它画成一张带按钮的卡。
 * 但模型读历史时**不能把标记抹掉** —— 抹掉之后它既不知道自己提过哪个插件、
 * 也不知道对方点没点「让它做」，于是「再来一遍」「上次说的那个插件」必然搞错对象，
 * 甚至会凭空提一个毫不相干的新插件。
 *
 * 所以进上下文之前统一换成一句人话，带上名字、id 和当前状态。
 */
object ProposalMarker {

    private val PATTERN = Regex("⟦plugin-proposal:(\\{.*?\\})⟧", RegexOption.DOT_MATCHES_ALL)

    /** 标记里有没有提案卡 */
    fun contains(content: String): Boolean = content.contains("⟦plugin-proposal:")

    /**
     * 把标记换成一句模型读得懂的话；没有标记就原样返回。
     *
     * 状态三种：还没点 / 已点「让它做」/ 点了「先不用」。
     */
    fun toPlainText(content: String): String {
        if (!contains(content)) return content
        return PATTERN.replace(content) { match ->
            val json = runCatching { JSONObject(match.groupValues[1]) }.getOrNull()
                ?: return@replace "（你给对方面前摆了一张插件提案卡）"
            val name = json.optString("name").ifBlank { "未命名" }
            val id = json.optString("id").takeIf { it.isNotBlank() }?.let { "（id：$it）" }.orEmpty()
            val status = when (json.optString("status")) {
                "accepted" -> "对方已经点了「让它做」"
                "dismissed" -> "对方点了「先不用」，这张卡作废了"
                else -> "还在等对方点确认"
            }
            "（你给对方面前摆了一张插件提案卡：「$name」$id，$status）"
        }
    }
}
