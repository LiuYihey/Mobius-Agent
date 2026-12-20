package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.LedgerEntryEntity
import com.mobius.agent.data.local.entity.LedgerRuleEntity

/**
 * 记账 DAO
 *
 * 宿主表 —— 记账插件可以删了重造，账目不动。
 */
@Dao
interface LedgerDao {

    // ===== 账目 =====

    @Insert
    suspend fun insertEntry(entry: LedgerEntryEntity): Long

    @Query("SELECT * FROM ledger_entries WHERE occurredAt >= :from AND occurredAt < :to ORDER BY occurredAt DESC")
    suspend fun entriesBetween(from: Long, to: Long): List<LedgerEntryEntity>

    /** 区间内按分类汇总（分） */
    @Query(
        "SELECT category AS category, SUM(amountCents) AS total FROM ledger_entries " +
            "WHERE occurredAt >= :from AND occurredAt < :to GROUP BY category ORDER BY total DESC"
    )
    suspend fun sumByCategory(from: Long, to: Long): List<CategorySum>

    /** 区间内总额（分） */
    @Query("SELECT COALESCE(SUM(amountCents), 0) FROM ledger_entries WHERE occurredAt >= :from AND occurredAt < :to")
    suspend fun totalBetween(from: Long, to: Long): Long

    @Query("UPDATE ledger_entries SET category = :category WHERE id = :id")
    suspend fun updateCategory(id: Long, category: String)

    @Query(
        "UPDATE ledger_entries SET amountCents = :amountCents, note = :note, " +
            "category = :category, occurredAt = :occurredAt WHERE id = :id"
    )
    suspend fun updateEntry(
        id: Long,
        amountCents: Long,
        note: String,
        category: String,
        occurredAt: Long
    )

    @Query("DELETE FROM ledger_entries WHERE id = :id")
    suspend fun deleteEntryById(id: Long)

    @Query("SELECT * FROM ledger_entries WHERE id = :id LIMIT 1")
    suspend fun entryById(id: Long): LedgerEntryEntity?

    // ===== 归类规则 =====

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRule(rule: LedgerRuleEntity)

    @Query("SELECT * FROM ledger_rules")
    suspend fun allRules(): List<LedgerRuleEntity>
}

/** 按分类汇总的一行 */
data class CategorySum(
    val category: String,
    val total: Long
)
