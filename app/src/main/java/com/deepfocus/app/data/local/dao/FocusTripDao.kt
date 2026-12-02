package com.deepfocus.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepfocus.app.data.local.entity.FocusTripEntity

/**
 * 赛博旅游 DAO
 *
 * 「一次专注一行」，按 [FocusTripEntity.sessionId] 唯一。
 */
@Dao
interface FocusTripDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(trip: FocusTripEntity): Long

    /** 按会话查（唯一） */
    @Query("SELECT * FROM focus_trips WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getBySession(sessionId: Long): FocusTripEntity?

    /** 按 id 查 */
    @Query("SELECT * FROM focus_trips WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): FocusTripEntity?

    /** 最近交付的若干趟（游历本 / 追问用） */
    @Query(
        "SELECT * FROM focus_trips WHERE state = 'DELIVERED' " +
            "ORDER BY startedAt DESC LIMIT :limit"
    )
    suspend fun recentDelivered(limit: Int = 20): List<FocusTripEntity>

    /** 只改状态（中止 / 交付都走它） */
    @Query("UPDATE focus_trips SET state = :state WHERE id = :id")
    suspend fun updateState(id: Long, state: String)

    /** 交付时一次性写入三个产物 */
    @Query(
        "UPDATE focus_trips SET state = 'DELIVERED', plotJson = :plotJson, " +
            "reactionJson = :reactionJson, storyJson = :storyJson, imagePath = :imagePath " +
            "WHERE id = :id"
    )
    suspend fun markDelivered(
        id: Long,
        plotJson: String?,
        reactionJson: String?,
        storyJson: String?,
        imagePath: String?
    )

    /** 删掉某次专注对应的行（中止时不落库，这里只给清理用） */
    @Query("DELETE FROM focus_trips WHERE id = :id")
    suspend fun deleteById(id: Long)
}
