package com.mobius.agent.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.mobius.agent.AppVisibility
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 判断异常是不是「等一下就能自己好」的网络问题
 *
 * 纯逻辑抽出来，方便单测覆盖；不碰 Android API。
 */
internal object NetworkErrors {

    private val transientHints = listOf(
        "unable to resolve host",
        "no address associated with hostname",
        "failed to connect",
        "connection refused",
        "connection reset",
        "unexpected end of stream",
        "timeout",
        "timed out",
        "broken pipe",
        "network is unreachable",
        "software caused connection abort",
        "connection closed",
        "socket closed",
        "stream was reset"
    )

    fun isTransient(e: Throwable): Boolean {
        if (e is AiException) {
            val message = e.message.orEmpty()
            // 5xx / 429 是服务端临时问题，退避后重试；4xx 参数/密钥错误重试也没用
            return e.retryable &&
                (message.startsWith("HTTP 5") || message.startsWith("HTTP 429"))
        }
        if (e is UnknownHostException ||
            e is ConnectException ||
            e is SocketTimeoutException ||
            e is NoRouteToHostException ||
            e is SocketException
        ) {
            return true
        }
        if (e is IOException) {
            val raw = e.message.orEmpty().lowercase()
            return transientHints.any { raw.contains(it) }
        }
        return false
    }
}

/**
 * 后台生成时的网络自愈重试
 *
 * 放到后台后，系统可能短暂限制联网（DNS 解析失败、连接被系统掐断）。
 * 直接把错误丢给用户会让人白等一趟 —— 这里退避重试，等网络恢复后自动接着把回复跑完。
 *
 * 退避策略：
 * - 后台：1s → 2s → 4s → 8s → 15s → 30s 封顶，并且一旦回到前台立刻再试一次；
 * - 前台且网络已验证：最多连续 4 次仍失败就放弃（大概率是地址 / 密钥配置问题）；
 * - 前台但没有可用网络：继续等网络恢复，不把「暂时没网」当失败。
 */
@Singleton
class NetworkRetry @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "NetworkRetry"
        private val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
        private const val FOREGROUND_MAX_WAIT_MS = 4_000L
        private const val MAX_FOREGROUND_FAILURES = 4
    }

    private fun hasValidatedNetwork(): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    /**
     * 执行一次网络请求；遇到瞬时网络异常时按策略重试。
     *
     * @param onReset 重试前清掉半截流式输出，避免重试结果和上一次残留拼在一起
     */
    suspend fun <T> execute(
        onReset: () -> Unit = {},
        block: suspend () -> T
    ): T {
        var failures = 0
        var foregroundFailures = 0
        while (true) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!NetworkErrors.isTransient(e)) throw e
                val foreground = AppVisibility.state.value.inForeground
                val validated = if (foreground) hasValidatedNetwork() else false
                if (foreground && validated) foregroundFailures++ else foregroundFailures = 0
                if (foreground && validated && foregroundFailures >= MAX_FOREGROUND_FAILURES) {
                    Log.w(TAG, "前台网络正常但连续失败 $foregroundFailures 次，停止重试：${e.message}")
                    throw e
                }
                val backoff = BACKOFF_MS[failures.coerceAtMost(BACKOFF_MS.lastIndex)]
                val waitMs = if (foreground) minOf(backoff, FOREGROUND_MAX_WAIT_MS) else backoff
                failures++
                onReset()
                Log.w(TAG, "网络暂时不可用（第 $failures 次），${waitMs}ms 后重试：${e.message}")
                if (foreground) {
                    delay(waitMs)
                } else {
                    // 后台时只要用户切回前台就立刻再试，不用等满退避
                    withTimeoutOrNull(waitMs) {
                        AppVisibility.state.filter { it.inForeground }.first()
                    }
                }
            }
        }
    }
}
