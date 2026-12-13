package com.mobius.agent.data

import com.mobius.agent.data.local.entity.AffinityAchievementEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
        // 专注结束在后台线程发，首页在主线程取 —— 必须走 update 的 CAS，
        // 直接读 value 再写回会把这期间弹掉的那一档静默吞掉。
        _unlocked.update { it + list }
    }

    /** 弹完一个取走一个；队列空时返回 null */
    fun consumeOne(): AffinityAchievementEntity? {
        var head: AffinityAchievementEntity? = null
        _unlocked.update { current ->
            if (current.isEmpty()) {
                head = null
                current
            } else {
                head = current.first()
                current.drop(1)
            }
        }
        return head
    }
}
