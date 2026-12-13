package com.mobius.agent.data

/**
 * 待办分区：重要 / 佛系
 *
 * 关键词表必须和待办插件 `assets/plugins/com.mobius.todo/ui/index.html` 里的
 * `HOT_WORDS` 保持一致 —— 桌宠气泡和插件界面看到的是同一套分区。
 */
object TodoZones {

    /** 重要 */
    const val HOT = "hot"

    /** 佛系 */
    const val CHILL = "chill"

    private val HOT_WORDS = listOf(
        "论文", "作业", "考试", "汇报", "会议", "截止", "提交", "复习",
        "检查", "答辩", "实验", "报告", "面试", "体检", "缴费", "报名"
    )

    /** 这条待办是否属于「重要」区（只看关键词，手动分区走 [zoneOf]） */
    fun isHot(content: String): Boolean {
        val text = content.trim()
        return HOT_WORDS.any { text.contains(it) }
    }

    /**
     * 这条待办实际落在哪个区
     *
     * @param content 待办内容
     * @param manual 手动指定的分区（`hot` / `chill`），null = 没手动分过
     */
    fun zoneOf(content: String, manual: String?): String = when (manual) {
        HOT, CHILL -> manual
        else -> if (isHot(content)) HOT else CHILL
    }
}
