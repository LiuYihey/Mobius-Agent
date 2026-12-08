package com.mobius.agent.plugin

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** 一条等待用户确认的插件删除。 */
data class PluginDeletionRequest(
    val id: String,
    val pluginId: String,
    val pluginName: String,
    val title: String,
    val message: String
)

/**
 * 把 WebView 桥接线程上的删除请求挂起，交给原生 Compose 弹窗处理。
 *
 * 同一时刻只允许一个待确认请求；重复请求直接按取消处理，避免叠弹窗。
 * 页面关闭或 ViewModel 清理时必须取消对应请求，不能让桥接线程一直等待。
 */
@Singleton
class PluginDeletionConfirmer @Inject constructor() {

    private data class ActiveRequest(
        val id: String,
        val pluginId: String,
        val continuation: CancellableContinuation<Boolean>
    )

    private val lock = Any()
    private var active: ActiveRequest? = null

    private val _pending = MutableStateFlow<PluginDeletionRequest?>(null)
    val pending: StateFlow<PluginDeletionRequest?> = _pending.asStateFlow()

    suspend fun awaitConfirmation(
        pluginId: String,
        pluginName: String,
        title: String,
        message: String
    ): Boolean {
        val request = PluginDeletionRequest(
            id = UUID.randomUUID().toString(),
            pluginId = pluginId,
            pluginName = pluginName,
            title = title,
            message = message
        )

        return suspendCancellableCoroutine { continuation ->
            val busy = synchronized(lock) {
                if (active != null) {
                    true
                } else {
                    active = ActiveRequest(request.id, pluginId, continuation)
                    _pending.value = request
                    false
                }
            }

            if (busy) {
                continuation.resume(false)
            } else {
                continuation.invokeOnCancellation { resolve(request.id, approved = false) }
            }
        }
    }

    fun confirm(requestId: String) = resolve(requestId, approved = true)

    fun dismiss(requestId: String) = resolve(requestId, approved = false)

    fun dismissForPlugin(pluginId: String) {
        val requestId = synchronized(lock) {
            active?.takeIf { it.pluginId == pluginId }?.id
        } ?: return
        resolve(requestId, approved = false)
    }

    fun cancelAll() {
        val requestId = synchronized(lock) { active?.id } ?: return
        resolve(requestId, approved = false)
    }

    private fun resolve(requestId: String, approved: Boolean) {
        val continuation = synchronized(lock) {
            val current = active ?: return
            if (current.id != requestId) return
            active = null
            _pending.value = null
            current.continuation
        }
        if (continuation.isActive) continuation.resume(approved)
    }
}

/** 用户在原生确认弹窗中取消；页面不得把它当成普通失败后继续软删除。 */
class PluginDeletionCancelledException : PluginException("已取消删除")
