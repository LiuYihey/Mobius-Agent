package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 记账归类规则
 *
 * 「午饭 → 餐饮」这类映射。命中就不必再问模型 ——
 * 用户改过一次分类，下次同关键词直接用改过的。
 */
@Entity(tableName = "ledger_rules")
data class LedgerRuleEntity(
    /** 关键词（用户备注里出现的词） */
    @PrimaryKey
    val keyword: String,

    /** 归到哪一类 */
    val category: String,

    val updatedAt: Long = System.currentTimeMillis()
)
