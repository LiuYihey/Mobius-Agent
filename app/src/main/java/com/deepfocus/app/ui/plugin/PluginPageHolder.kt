package com.deepfocus.app.ui.plugin

import android.webkit.WebView
import com.deepfocus.app.plugin.PluginPageFacade

/**
 * 插件页 WebView 的复用槽
 *
 * 关掉插件页时不销毁 WebView —— 再点开同一个插件直接挂回原来的实例，
 * 没有重新 loadData、没有白屏，滚动位置和页面里的输入都还在。
 *
 * 只留一个：打开另一个插件时把旧的销毁。生命周期跟着工作区 ViewModel，
 * 不跨 Activity，所以不会把 Activity 泄漏出去。
 */
class PluginPageHolder {

    private var webView: WebView? = null
    private var key: String? = null

    /** 这个 key 对应的页面是否已经在内存里 */
    fun isCached(key: String): Boolean = webView != null && this.key == key

    /**
     * 取一个可用的 WebView
     *
     * 同一个 key 直接复用；换插件就把旧的销毁再建新的。
     */
    fun acquire(key: String, create: () -> WebView): WebView {
        val existing = webView
        if (existing != null && this.key == key) return existing

        existing?.let { destroy(it) }
        return create().also {
            webView = it
            this.key = key
        }
    }

    /** 页面离开组合时调用：保留实例，不销毁 */
    fun release(target: WebView) {
        if (webView !== target) destroy(target)
    }

    /** ViewModel 销毁时真正回收 */
    fun clear() {
        webView?.let { destroy(it) }
        webView = null
        key = null
    }

    private fun destroy(target: WebView) {
        runCatching {
            target.removeJavascriptInterface(PluginPageFacade.NATIVE_NAME)
            target.stopLoading()
            target.loadUrl("about:blank")
            target.destroy()
        }
    }
}
