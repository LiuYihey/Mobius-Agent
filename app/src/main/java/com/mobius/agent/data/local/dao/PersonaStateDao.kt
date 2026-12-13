package com.mobius.agent.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobius.agent.data.local.entity.PersonaStateEntity
import kotlinx.coroutines.flow.Flow

/**
 * 人格状态 DAO（单条，id = 1）
 *
 * 存「用户自有字段 + 覆盖层 + 底稿选择」，见 [PersonaStateEntity]。
 */
@Dao
interface PersonaStateDao {

    @Query("SELECT * FROM persona_state WHERE id = 1")
    fun observe(): Flow<PersonaStateEntity?>

    @Query("SELECT * FROM persona_state WHERE id = 1")
    suspend fun get(): PersonaStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: PersonaStateEntity)

    /**
     * 行不在就建一条空的（**不覆盖**已有行）
     *
     * 建行必须用 IGNORE：两个协程同时首次进来时，
     * 后写的整行 REPLACE 会把先写的那条冲掉。
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(state: PersonaStateEntity)

    /**
     * 只改覆盖层的 8 个字段（字段级更新）
     *
     * 整行读出来再写回去会把并发写进去的 [PersonaStateEntity.baseCardId] /
     * [PersonaStateEntity.userAlias] 冲掉。
     */
    @Query(
        "UPDATE persona_state SET identity = :identity, traits = :traits, speechStyle = :speechStyle, " +
            "catchphrases = :catchphrases, backstory = :backstory, taboos = :taboos, " +
            "proactiveMotivation = :proactiveMotivation, temperature = :temperature, " +
            "updatedAt = :updatedAt WHERE id = 1"
    )
    suspend fun updateOverlay(
        identity: String?,
        traits: String?,
        speechStyle: String?,
        catchphrases: String?,
        backstory: String?,
        taboos: String?,
        proactiveMotivation: String?,
        temperature: Float?,
        updatedAt: Long
    )

    /** 只改它对用户的称呼（字段级更新） */
    @Query("UPDATE persona_state SET userAlias = :userAlias, updatedAt = :updatedAt WHERE id = 1")
    suspend fun updateUserAlias(userAlias: String, updatedAt: Long)
}
