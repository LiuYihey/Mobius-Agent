package com.mobius.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 「用户现在在不在聊天页」
 *
 * 主动消息要不要弹通知，全看这一个状态：
 * 用户正盯着聊天页的时候再弹一条通知是纯打扰；人不在的时候不弹就等于没说。
 *
 * 三个来源一起维护：
 * - [onForeground]：Activity 生命周期（进程内）；
 * - [onRoute]：底部导航当前路由；
 * - 进程被 WorkManager 拉起、UI 根本没起来时，默认就是「不在」。
 */
object AppVisibility {

    data class State(
        val inForeground: Boolean = false,
        val route: String? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 聊天页的路由名（与 ui/MainScreen 的 BottomNavItem.Chat 对应） */
    const val ROUTE_CHAT = "chat"

    fun onForeground(inForeground: Boolean) {
        _state.update { it.copy(inForeground = inForeground) }
    }

    fun onRoute(route: String?) {
        _state.update { it.copy(route = route) }
    }

    /** 用户此刻是不是正开着聊天页 */
    val isOnChatPage: Boolean
        get() = _state.value.inForeground && _state.value.route == ROUTE_CHAT

    /** 用户此刻是不是在 App 里（不管哪一页） */
    val isInApp: Boolean
        get() = _state.value.inForeground
}
