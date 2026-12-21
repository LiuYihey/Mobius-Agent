package com.mobius.agent.ui.theme

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.mobius.agent.R

/**
 * 插件 WebView 页面的应用字体支持
 *
 * 字体直接复用 res/font 里的寒蝉半圆体，不往 assets 再复制一份；
 * WebView 仍保持禁文件访问、禁联网，字体走 shouldInterceptRequest 从本地资源返回。
 */
object AppWebFont {
    private const val FAMILY = "ChillRound"
    private const val FONT_HOST = "plugin.local"
    private const val FONT_PATH = "/__mobius_font/chill_round_m.ttf"
    private const val FONT_URL = "https://$FONT_HOST$FONT_PATH"

    /** 注入页面 <head> 的样式：注册字体并让所有元素统一使用（覆盖页面自带 font-family） */
    val CSS: String = "@font-face{font-family:'$FAMILY';src:url('$FONT_URL') format('truetype');" +
        "font-style:normal;font-display:swap;}" +
        "html,body{line-height:1.65 !important;}" +
        "*,*::before,*::after{font-family:'$FAMILY',-apple-system,BlinkMacSystemFont," +
        "'PingFang SC','Noto Sans SC',sans-serif !important;}"

    /** 给 WebViewClient.shouldInterceptRequest 调用：只响应应用字体路径，其余放行 */
    fun intercept(context: Context?, request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url ?: return null
        if (context == null || url.host != FONT_HOST || url.path != FONT_PATH) return null
        return runCatching {
            WebResourceResponse(
                "font/ttf",
                null,
                200,
                "OK",
                mapOf("Cache-Control" to "public, max-age=31536000"),
                context.resources.openRawResource(R.font.chill_round_m)
            )
        }.getOrNull()
    }
}
