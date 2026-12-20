package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 聊天消息实体
 *
 * 统计页 → 对话页后，这里承载大肥鱼与用户的全部对话。
 *
 * [kind] 用于区分消息来源，决定气泡样式与是否进入上下文：
 * - USER      用户输入
 * - FISH      大肥鱼回复（正常对话）
 * - PROACTIVE 大肥鱼主动发起（掷骰触发时的自言自语）
 * - SYSTEM    系统事件（专注结束、投喂完成、被拦截等），作为上下文注入而非气泡
 */
@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /** 消息角色：USER / FISH / PROACTIVE / SYSTEM */
    val role: String,

    /** 消息内容 */
    val content: String,

    /** 消息类型细分：CHAT / PROACTIVE / FOCUS_END / FEED / BLOCKED / SLEEP / READ_REPORT */
    val kind: String = "CHAT",

    /** 触发本条消息的大肥鱼动作名（用于主动行为复盘） */
    val action: String? = null,

    /**
     * 用户发的图片的本地路径（filesDir 下的相对路径）
     *
     * 用户在聊天里选了图发给大肥鱼看 —— 图片落在本地，
     * 这里记下它的位置，气泡里重新画出来，模型那轮也能拿到。
     */
    val imageUri: String? = null,

    /**
     * 所属会话 id
     *
     * 「开启新对话」只是把旧对话归档 —— 消息都还在，
     * 只是换了个线程继续聊。null 表示还没归入会话（老数据）。
     */
    val conversationId: Long? = null,

    /** 创建时间戳 */
    val createdAt: Long = System.currentTimeMillis(),

    /**
     * 本轮最终回复的推理内容（DeepSeek / MiniMax thinking）
     *
     * 下一轮带 tools 回传历史时，assistant 消息必须带回 reasoning_content，
     * 否则 DeepSeek 会直接 400，也会打断跨轮 interleaved thinking。
     */
    val reasoningContent: String? = null,

    /**
     * 本轮工具链的隐藏 transcript（JSON 数组）
     *
     * 模型可见、UI 不可见：记录本轮 assistant tool_calls 与 tool 结果，
     * 下一轮原样回放进历史，保持多轮协议与思维链连续。
     */
    val turnTranscript: String? = null
)
