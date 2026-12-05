package com.mobius.agent.pet

import com.mobius.agent.data.repository.TodoRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 取全局共享 [TodoRepository] 的 Hilt 入口
 *
 * 桌宠是 Service —— 拿不到构造注入。
 * 用 EntryPoint 从 Application 上下文取单例，
 * 跟 [PetPlayEngineEntryPoint] 一个路子。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface PetTodoEntryPoint {
    fun todoRepository(): TodoRepository
}
