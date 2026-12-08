package com.mobius.agent.plugin

import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * 注入到插件页的 `window.Mobius`
 *
 * 页面侧和隐藏执行器共用同一个桥 —— 保证「页面上能做的」和
 * 「agent 调工具时能做的」走的是同一套校验。
 *
 * 桥方法在 WebView 的 JS 线程被调用，实现方自己负责切线程。
 */
class PluginJavascriptBridge(
    private val pluginId: String,
    private val manifest: PluginManifest,
    private val themeJson: String = "{}",
    private val onToast: (String) -> Unit = {},
    /** 页面主动推入口摘要（数据变化后调一下，工作区入口立刻刷新） */
    private val onSummary: (String) -> Unit = {},
    private val queryImpl: (String, JSONObject) -> String,
    private val mutateImpl: (String, JSONObject) -> String,
    /** 页面把「用户刚做了什么」上报给宿主（进 agent 信箱，触发重新推理） */
    private val emitImpl: (String, JSONObject) -> Unit = { _, _ -> }
) {

    @JavascriptInterface
    fun query(name: String, paramsJson: String?): String = call {
        queryImpl(name, parseParams(paramsJson))
    }

    @JavascriptInterface
    fun mutate(name: String, paramsJson: String?): String = call {
        mutateImpl(name, parseParams(paramsJson))
    }

    /**
     * 用户在页面上做了一个动作
     *
     * 事件名用 `领域.动作`（todo.done / ledger.added / cycle.recorded …），
     * payload 带 agent 重新推理需要的事实。宿主会去抖合并，不会每点一下都跑一轮模型。
     */
    @JavascriptInterface
    fun emit(event: String?, payloadJson: String?) {
        val name = event?.trim().orEmpty()
        if (name.isEmpty()) return
        runCatching { emitImpl(name, parseParams(payloadJson)) }
    }

    /**
     * 页面把入口该显示的一行字推给宿主
     *
     * 比宿主反过来拉起页面去问一遍快得多，也不会因为页面没加载完而空着。
     */
    @JavascriptInterface
    fun setSummary(text: String?) {
        val clean = text?.trim().orEmpty()
        if (clean.isNotEmpty()) onSummary(clean)
    }

    @JavascriptInterface
    fun theme(): String = themeJson

    @JavascriptInterface
    fun toast(message: String) {
        onToast(message)
    }

    /** 页面自己实现 [PluginPageProtocol.HANDLE_TOOL] 时用；这里只暴露插件 id */
    @JavascriptInterface
    fun pluginId(): String = pluginId

    /** manifest 里的能力（只读展示用） */
    @JavascriptInterface
    fun capabilities(): String = manifest.capabilities.joinToString(",")

    private fun parseParams(json: String?): JSONObject =
        if (json.isNullOrBlank()) JSONObject() else JSONObject(json)

    private fun call(block: () -> String): String = try {
        block()
    } catch (e: Exception) {
        JSONObject()
            .put("error", e.message ?: "调用失败")
            .apply {
                if (e is PluginDeletionCancelledException) {
                    put("code", "deletion_cancelled")
                    put("cancelled", true)
                }
            }
            .toString()
    }
}

/**
 * 页面与宿主之间的工具执行约定
 *
 * 插件页面要实现 `window.__dfHandleTool(name, args)`，
 * 返回结果（对象 / Promise 均可）。宿主用它执行 manifest 里声明的工具。
 */
object PluginPageProtocol {
    const val HANDLE_TOOL = "__dfHandleTool"
    const val MOCK_HOOK = "__dfApplyMock"
}
