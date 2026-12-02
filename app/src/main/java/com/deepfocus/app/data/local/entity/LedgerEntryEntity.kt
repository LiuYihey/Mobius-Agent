package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一笔账
 *
 * 宿主表 —— 记账插件删了、换一个更好的版本，这笔账都还在。
 *
 * 金额用**分**存（Long），不用浮点：0.1 + 0.2 在月度汇总里会漂，
 * 记账最忌讳对不上账。
 */
@Entity(
    tableName = "ledger_entries",
    indices = [Index(value = ["occurredAt"])]
)
data class LedgerEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 金额（分），支出为正、收入为负 */
    val amountCents: Long,

    /** 一句话备注（「午饭」） */
    val note: String,

    /** 分类（餐饮 / 交通 / 购物 / 居住 / 娱乐 / 医疗 / 学习 / 其他） */
    val category: String,

    /** 这笔账发生在什么时候 */
    val occurredAt: Long,

    val createdAt: Long = System.currentTimeMillis()
)
