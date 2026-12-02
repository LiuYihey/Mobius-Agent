package com.deepfocus.app.ai

import com.deepfocus.app.data.local.dao.LedgerDao
import com.deepfocus.app.data.local.entity.LedgerRuleEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记账归类
 *
 * 顺序：规则表 → 模型 → 其他。
 * 规则优先是为了「越用越准、越用越省钱」：
 * 同一个词用户纠正过一次，以后就不该再问模型。
 */
@Singleton
class LedgerClassifier @Inject constructor(
    private val ledgerDao: LedgerDao,
    private val aiConfigStore: AiConfigStore
) {

    companion object {
        /** 固定 8 类，不随意扩张 */
        val CATEGORIES = listOf("餐饮", "交通", "购物", "居住", "娱乐", "医疗", "学习", "其他")
    }

    suspend fun classify(note: String): String {
        val text = note.trim()
        if (text.isEmpty()) return "其他"

        // 1) 规则表：最长命中的关键词优先（「午饭」比「饭」准）
        val rules = runCatching { ledgerDao.allRules() }.getOrDefault(emptyList())
        val hit = rules
            .filter { it.keyword.isNotBlank() && text.contains(it.keyword) }
            .maxByOrNull { it.keyword.length }
        if (hit != null && hit.category in CATEGORIES) return hit.category

        // 2) 模型兜底（短调用；失败就归「其他」，绝不阻塞记账）
        val config = aiConfigStore.config.value
        if (!config.isValid) return "其他"

        val answer = runCatching {
            LlmClient.chatOnce(
                config = config.copy(maxTokens = 64),
                messages = listOf(
                    LlmMessage("system", "你只回一个类别名，不要解释。"),
                    LlmMessage(
                        "user",
                        "把这条消费归到下面 8 类之一：\n" +
                            "${CATEGORIES.joinToString(" / ")}\n" +
                            "只回类别名。\n备注：$text"
                    )
                )
            ).trim()
        }.getOrNull().orEmpty()

        return CATEGORIES.firstOrNull { answer.contains(it) } ?: "其他"
    }

    /**
     * 用户改了分类：记住这个备注 → 分类，下次直接命中
     */
    suspend fun rememberRule(note: String, category: String) {
        val keyword = note.trim()
        if (keyword.isEmpty() || category !in CATEGORIES) return
        ledgerDao.putRule(LedgerRuleEntity(keyword = keyword, category = category))
    }
}
