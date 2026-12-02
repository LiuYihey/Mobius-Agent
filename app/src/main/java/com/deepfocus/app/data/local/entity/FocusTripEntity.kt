package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次赛博旅游
 *
 * 一次专注 = 一趟旅行，[sessionId] 唯一 —— 进程被杀后重建时靠它判断
 * 「这趟是不是已经跑过了」，不会重复生成。
 *
 * 三个 JSON 产物分开放：
 * - [plotJson] 故事情节（第一步）
 * - [reactionJson] 她读到这趟经历时的反应（第二步，交付后注入聊天上下文）
 * - [storyJson] 日记正文（第三步，只给界面看，不进上下文）
 *
 * 起飞/筹备/交付时刻**不存**，全部由 [startedAt] + [plannedMinutes] 现算。
 */
@Entity(
    tableName = "focus_trips",
    indices = [Index(value = ["sessionId"], unique = true)]
)
data class FocusTripEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 对应 focus_sessions.id */
    val sessionId: Long,

    /** 目的地名 */
    val destination: String,

    /** 目的地来源：user / fish */
    val destinationSource: String,

    /** 目标专注时长 T（分钟） */
    val plannedMinutes: Int,

    /** 专注开始时间戳 */
    val startedAt: Long,

    /** 状态：NOT_STARTED / IN_FLIGHT / PREPARING / DELIVERED / ABORTED */
    val state: String,

    /** 日记正文（第三步产物） */
    val storyJson: String? = null,

    /** 故事情节（第一步产物） */
    val plotJson: String? = null,

    /** agent reaction（第二步产物） */
    val reactionJson: String? = null,

    /** 交付后的正式图片路径 */
    val imagePath: String? = null,

    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATE_NOT_STARTED = "NOT_STARTED"
        const val STATE_IN_FLIGHT = "IN_FLIGHT"
        const val STATE_PREPARING = "PREPARING"
        const val STATE_DELIVERED = "DELIVERED"
        const val STATE_ABORTED = "ABORTED"

        const val SOURCE_USER = "user"
        const val SOURCE_FISH = "fish"
    }
}
