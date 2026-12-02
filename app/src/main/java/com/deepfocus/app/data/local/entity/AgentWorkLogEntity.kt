package com.deepfocus.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 工作记录（核心会话执行过程）
 *
 * 与聊天消息**分表存放**：
 * - `chat_messages` 只放用户看得到的「对话」；
 * - 这张表放工具调用、自检数字这类「工作」过程，聊天页永远不显示。
 *
 * 它存在的意义：
 * 1. 用户追问「上次那个插件你是怎么改的」时有据可查；
 * 2. 下一轮行动层可以读最近几条，知道之前做过什么；
 * 3. 排查问题时不用翻 logcat。
 */
@Entity(tableName = "agent_work_logs")
data class AgentWorkLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /** 所属会话 id（删会话时一起删） */
    val conversationId: Long?,

    /** 用户当次的原话 */
    val userRequest: String,

    /** 行动层交给对话层的事实要点 */
    val summary: String,

    /** 执行记录 JSON：[{tool, args, result}]，已截断，避免把整页 HTML 塞进库 */
    val traceJson: String,

    /** 创建时间戳 */
    val createdAt: Long = System.currentTimeMillis()
)
