package com.mobius.agent.data

/**
 * 待办分区：重要 / 佛系
 *
 * 关键词表必须和待办插件 `assets/plugins/com.mobius.todo/ui/index.html` 里的
 * `HOT_WORDS` 保持一致 —— 桌宠气泡和插件界面看到的是同一套分区。
 */
object TodoZones {

    private val HOT_WORDS = listOf(
        "论文", "作业", "考试", "汇报", "会议", "截止", "提交", "复习",
        "检查", "答辩", "实验", "报告", "面试", "体检", "缴费", "报名"
    )

    /** 这条待办是否属于「重要」区 */
    fun isHot(content: String): Boolean {
        val text = content.trim()
        return HOT_WORDS.any { text.contains(it) }
    }
}
