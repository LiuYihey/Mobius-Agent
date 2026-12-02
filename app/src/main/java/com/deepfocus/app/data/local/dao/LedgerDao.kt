package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.LedgerEntryEntity
import com.deepfocus.app.data.local.entity.LedgerRuleEntity
import kotlinx.coroutines.flow.Flow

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
    fun observeBetween(from: Long, to: Long): Flow<List<LedgerEntryEntity>>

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

    @Query("DELETE FROM ledger_entries WHERE id = :id")
    suspend fun deleteEntry(id: Long)

    @Query("UPDATE ledger_entries SET category = :category WHERE id = :id")
    suspend fun updateCategory(id: Long, category: String)

    @Query("SELECT * FROM ledger_entries WHERE id = :id LIMIT 1")
    suspend fun entryById(id: Long): LedgerEntryEntity?

    // ===== 归类规则 =====

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRule(rule: LedgerRuleEntity)

    @Query("SELECT * FROM ledger_rules WHERE keyword = :keyword LIMIT 1")
    suspend fun findRule(keyword: String): LedgerRuleEntity?

    @Query("SELECT * FROM ledger_rules")
    suspend fun allRules(): List<LedgerRuleEntity>
}

/** 按分类汇总的一行 */
data class CategorySum(
    val category: String,
    val total: Long
)
