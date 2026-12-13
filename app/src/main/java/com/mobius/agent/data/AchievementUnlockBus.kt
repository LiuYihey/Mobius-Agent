package com.mobius.agent.data

import com.mobius.agent.data.local.entity.AffinityAchievementEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 成就解锁的进程级事件
 *
 * 成就可能在任何页面解锁（专注结束、喂饭），但庆祝弹窗只在首页。
 * 解锁方把新成就丢进来，首页订阅后**排队**一个一个弹。
 */
object AchievementUnlockBus {

    private val _unlocked = MutableStateFlow<List<AffinityAchievementEntity>>(emptyList())

    /** 待弹的成就队列 */
    val unlocked: StateFlow<List<AffinityAchievementEntity>> = _unlocked.asStateFlow()

    /** 新解锁了一批（空列表直接忽略） */
    fun emit(list: List<AffinityAchievementEntity>) {
        if (list.isEmpty()) return
        _unlocked.value = _unlocked.value + list
    }

    /** 弹完一个取走一个；队列空时返回 null */
    fun consumeOne(): AffinityAchievementEntity? {
        val current = _unlocked.value
        if (current.isEmpty()) return null
        _unlocked.value = current.drop(1)
        return current.first()
    }
}
