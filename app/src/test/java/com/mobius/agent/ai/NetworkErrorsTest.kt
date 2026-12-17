package com.mobius.agent.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NetworkErrorsTest {

    @Test
    fun `域名解析失败按瞬时网络错误处理`() {
        assertTrue(NetworkErrors.isTransient(UnknownHostException("Unable to resolve host \"api.deepseek.com\"")))
        assertTrue(NetworkErrors.isTransient(IOException("Unable to resolve host \"api.deepseek.com\": No address associated with hostname")))
    }

    @Test
    fun `连接被拒绝或超时按瞬时网络错误处理`() {
        assertTrue(NetworkErrors.isTransient(ConnectException("failed to connect to api.deepseek.com")))
        assertTrue(NetworkErrors.isTransient(SocketTimeoutException("read timed out")))
        assertTrue(NetworkErrors.isTransient(IOException("Connection reset by peer")))
    }

    @Test
    fun `服务端临时错误会重试，参数和鉴权错误不重试`() {
        assertTrue(NetworkErrors.isTransient(AiException("HTTP 500: upstream error")))
        assertTrue(NetworkErrors.isTransient(AiException("HTTP 503: busy")))
        assertTrue(NetworkErrors.isTransient(AiException("HTTP 429: too many requests")))
        assertFalse(NetworkErrors.isTransient(AiException("HTTP 401: unauthorized")))
        assertFalse(NetworkErrors.isTransient(AiException("HTTP 400: bad request")))
        assertFalse(NetworkErrors.isTransient(AiException("HTTP 500: nope", retryable = false)))
    }

    @Test
    fun `业务异常不会被当成网络错误`() {
        assertFalse(NetworkErrors.isTransient(IllegalArgumentException("尚未配置 AI API")))
        assertFalse(NetworkErrors.isTransient(RuntimeException("解析失败")))
        assertFalse(NetworkErrors.isTransient(IOException("file not found")))
    }
}
