package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * agent 自造的工具配方（Tool Recipe）
 *
 * 宿主把「资源 + 完整 CRUD」暴露成目录，agent 缺某个动作时用 JSON 配方
 * 把已有资源操作组合成一个新工具，热注册进自己的工具表 —— 不需要改 App 发版。
 *
 * - [parametersJson]：给模型看的参数 JSON Schema
 * - [recipeJson]：`{"steps":[{"op":"events.update","args":{"id":"$id",...}}]}`
 * - [capabilities]：执行时需要的宿主能力（逗号分隔，由步骤自动推导）
 */
@Entity(
    tableName = "agent_tools",
    indices = [Index(value = ["name"], unique = true)]
)
data class AgentToolEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 工具名（带点命名空间，如 reminder.edit；不能和内置工具冲突） */
    val name: String,

    /** 给模型看的工具说明 */
    val description: String,

    /** 参数的 JSON Schema 原文 */
    val parametersJson: String,

    /** 配方步骤（JSON） */
    val recipeJson: String,

    /** 执行所需 capability，逗号分隔 */
    val capabilities: String,

    val createdAt: Long,

    val updatedAt: Long
)
