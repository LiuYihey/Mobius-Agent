package com.mobius.agent.ai

/**
 * 把异常说成人话
 *
 * 错误不再挂在聊天页底部，而是写进工作日志，让 agent 事后能查到；
 * 日志里的原因同样要能看懂，所以保留主机名和下一步建议。
 */
object ErrorText {

    fun describe(e: Throwable): String {
        val raw = e.message.orEmpty()
        // 域名解析失败的原文是「Unable to resolve host "xxx": No address associated with hostname」，
        // 里面没有 "UnknownHost" 这个词（那是类名），只看 message 会漏判，结果把英文原文摆给用户。
        val host = Regex("Unable to resolve host \"([^\"]+)\"").find(raw)?.groupValues?.getOrNull(1)
        return when {
            e is java.net.UnknownHostException ||
                raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("No address associated with hostname", ignoreCase = true) ->
                if (host != null) {
                    "连不上 $host：域名解析失败。检查一下网络 / 代理 / VPN，或换个 API 地址。"
                } else {
                    "连不上 AI 服务：域名解析失败，检查一下网络或换个地址。"
                }

            raw.contains("failed to connect", ignoreCase = true) ||
                raw.contains("Connection refused", ignoreCase = true) ||
                raw.contains("Connection reset", ignoreCase = true) ||
                raw.contains("unexpected end of stream", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ||
                raw.contains("timed out", ignoreCase = true) ||
                raw.contains("UnknownHost", ignoreCase = true) ->
                "连不上 AI 服务。检查一下网络，或看看 API 地址对不对。"

            raw.startsWith("HTTP 401") || raw.startsWith("HTTP 403") ->
                "API 密钥不对或没权限，去「设置 → 大肥鱼 AI」换一个。"

            raw.startsWith("HTTP 429") -> "调用太频繁了，过一会儿再试。"

            raw.isBlank() -> "和大肥鱼说话失败了，稍后再试试"
            else -> raw
        }
    }
}
