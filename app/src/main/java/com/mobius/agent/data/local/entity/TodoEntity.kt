package com.mobius.agent.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 今日待办
 *
 * 用户要求（2026-11-18）：
 * > 「增加一个 todo 菜单栏选项，这里可以添加今日 todo list，
 * > 大肥鱼会知道用户今天的计划。并且唤醒时督促用户完成，
 * > 大肥鱼的话可以通过通知栏让用户看到。」
 *
 * **「今日」是硬约束**：todo 是按天过的，不是无限 backlog。
 * 每条都记着是哪天的（[dayKey]，yyyyMMdd），
 * 跨天就不再是今天的待办了 —— 大肥鱼第二天醒来看到的是新的空清单，
 * 而不是昨天那堆没做完的（那属于「昨天没做完」，是另一回事）。
 */
@Entity(tableName = "todos")
data class TodoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /** 待办内容，一句话 */
    val content: String,

    /** 属于哪一天（yyyyMMdd，本地时区） */
    val dayKey: String,

    /** 是否已完成 */
    val done: Boolean = false,

    /**
     * 手动指定的分区：`hot`（重要）/ `chill`（佛系）
     *
     * null = 没手动分过，界面与桌宠按 [com.mobius.agent.data.TodoZones] 的关键词推导。
     * 手动分区必须落库 —— 之前只存在插件页面的 JS 内存里，重启就丢。
     */
    val zone: String? = null,

    /** 完成时间 */
    val doneAt: Long = 0L,

    /** 创建时间 */
    val createdAt: Long = System.currentTimeMillis()
)
