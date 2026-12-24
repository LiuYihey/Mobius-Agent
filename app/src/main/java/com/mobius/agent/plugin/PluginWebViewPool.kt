package com.mobius.agent.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.view.View.MeasureSpec
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.mobius.agent.ui.theme.AppWebFont
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 隐藏 WebView 池
 *
 * 用途：
 * 1. **工具执行** —— 插件声明的工具在它自己的页面里跑（`__dfHandleTool`）
 * 2. **布局量测** —— 自检时按不同宽度渲染，只取数字
 *
 * 常驻上限 2 个（LRU），闲置 5 分钟销毁 —— 和设计里的池大小一致。
 * 页面显示用的 WebView 不在这池里（它跟随时机与导航），
 * 但两者都只加载同一个单文件 HTML，行为一致。
 */
@Singleton
class PluginWebViewPool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: PluginRegistry,
    private val hostApi: PluginHostApi,
    /** 页面执行工具时可能推入口摘要 —— Lazy 断掉 Resolver ↔ Pool 的构造环 */
    private val summaryLazy: dagger.Lazy<PluginSummaryResolver>
) {

    companion object {
        private const val MAX_RESIDENT = 2
        private const val IDLE_DESTROY_MS = 5 * 60 * 1000L
        private const val LOAD_TIMEOUT_MS = 6000L
        private const val TOOL_TIMEOUT_MS = 12_000L
    }

    private class Entry(val webView: WebView) {
        val loaded = CompletableDeferred<Unit>()
        var lastUsed = System.currentTimeMillis()
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** 池管理都在主线程；闲置清理也挂在主线程 Handler 上 */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val idlePurge = Runnable { purgeIdle() }

    /**
     * 执行插件声明的工具
     *
     * @return 插件返回的 JSON 字符串；出问题返回 `{"error":...}`
     */
    suspend fun callTool(
        pluginId: String,
        pageEntry: String,
        toolName: String,
        argsJson: String
    ): String = withTimeoutOrNull(TOOL_TIMEOUT_MS) {
        val nameLiteral = JSONObject.quote(toolName)
        val argsLiteral = argsJson.ifBlank { "{}" }

        val invoke = """
            (function(){
              try {
                var args = $argsLiteral;
                var result = window.__dfHandleTool
                  ? window.__dfHandleTool($nameLiteral, args)
                  : null;
                if (result && typeof result.then === 'function') {
                  window.__dfToolResult = '';
                  result.then(function(v){
                    window.__dfToolResult = JSON.stringify(v === undefined ? null : v);
                  }).catch(function(e){
                    window.__dfToolResult = JSON.stringify({ error: String((e && e.message) || e) });
                  });
                  return '__DF_PENDING__';
                }
                return JSON.stringify(result === undefined ? null : result);
              } catch (e) {
                return JSON.stringify({ error: String((e && e.message) || e) });
              }
            })()
        """.trimIndent()

        val first = evaluate(pluginId, pageEntry, invoke)
            ?: return@withTimeoutOrNull """{"error":"插件页面没有加载出来"}"""
        if (first != "__DF_PENDING__") return@withTimeoutOrNull first

        repeat(24) {
            delay(100)
            val value = evaluate(pluginId, pageEntry, "window.__dfToolResult || ''")
            if (!value.isNullOrBlank()) return@withTimeoutOrNull value
        }
        """{"error":"插件工具执行超时"}"""
    } ?: """{"error":"插件工具执行超时"}"""

    /**
     * 执行一段 JS 并拿回结果
     */
    suspend fun evaluate(
        pluginId: String,
        pageEntry: String,
        js: String,
        timeoutMs: Long = LOAD_TIMEOUT_MS + 2000
    ): String? = withTimeoutOrNull(timeoutMs) {
        val html = registry.pageHtml(pluginId, pageEntry) ?: return@withTimeoutOrNull null
        val manifest = registry.manifestOf(pluginId) ?: return@withTimeoutOrNull null

        withContext(Dispatchers.Main) {
            val entry = obtain(pluginId, html, manifest) ?: return@withContext null
            val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) { entry.loaded.await() }
            if (loaded == null) return@withContext null

            suspendCancellableCoroutine { cont ->
                entry.webView.evaluateJavascript(js) { raw ->
                    if (cont.isActive) cont.resume(decodeJsValue(raw))
                }
            }
        }
    }

    /**
     * 布局量测（已装插件）
     *
     * @param mock true = 塞示例数据；false = 空数据
     * @param widthDp 视口宽度
     * @return 数字指标（JSON 字符串）
     */
    suspend fun measure(
        pluginId: String,
        pageEntry: String,
        widthDp: Int,
        heightDp: Int = 780,
        mock: Boolean
    ): String? {
        val html = registry.pageHtml(pluginId, pageEntry) ?: return null
        val manifest = registry.manifestOf(pluginId) ?: return null
        return measureSource(pluginId, manifest, html, widthDp, heightDp, mock)
    }

    /**
     * 布局量测（给定 manifest + 页面源码）
     *
     * 草稿还没装进工作区，所以不能从注册表取 —— 直接给内容。
     */
    suspend fun measureSource(
        pluginId: String,
        manifest: PluginManifest,
        html: String,
        widthDp: Int,
        heightDp: Int = 780,
        mock: Boolean
    ): String? = withTimeoutOrNull(15000) {
        withContext(Dispatchers.Main) {
            val web = WebView(context)
            configure(web)

            val bridge = PluginJavascriptBridge(
                pluginId = pluginId,
                manifest = manifest,
                queryImpl = { name, params ->
                    if (mock) MockData.query(name, params) else EmptyData.query(name)
                },
                mutateImpl = { _, _ -> JSONObject().toString() }
            )
            web.addJavascriptInterface(bridge, PluginPageFacade.NATIVE_NAME)

            val loaded = CompletableDeferred<Unit>()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!loaded.isCompleted) loaded.complete(Unit)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = true

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? = AppWebFont.intercept(view?.context, request)
            }

            val density = context.resources.displayMetrics.density
            val w = (widthDp * density).toInt()
            val h = (heightDp * density).toInt()
            web.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
            web.layout(0, 0, w, h)

            web.loadDataWithBaseURL(
                "https://plugin.local/$pluginId/",
                enrichHtmlForMeasure(html),
                "text/html",
                "utf-8",
                null
            )

            val ok = withTimeoutOrNull(LOAD_TIMEOUT_MS) { loaded.await() }
            if (ok == null) {
                destroy(web)
                return@withContext null
            }

            val js = """
                (function(){
                  var d = document.documentElement;
                  var vw = window.innerWidth || d.clientWidth;
                  var overflow = 0, smallTargets = 0;
                  var els = document.querySelectorAll('*');
                  for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    var r = el.getBoundingClientRect();
                    if (r.width > 0 && (r.right > vw + 1 || r.left < -1)) overflow++;
                    var interactive = el.tagName === 'BUTTON' || el.tagName === 'A' ||
                      typeof el.onclick === 'function';
                    if (interactive && r.width > 0 && (r.height < 44 || r.width < 44)) smallTargets++;
                  }
                  return JSON.stringify({
                    viewportWidth: vw,
                    viewportHeight: window.innerHeight,
                    scrollWidth: d.scrollWidth,
                    scrollHeight: d.scrollHeight,
                    horizontalOverflowPx: Math.max(0, d.scrollWidth - vw),
                    overflowingElements: overflow,
                    smallTargets: smallTargets
                  });
                })()
            """.trimIndent()

            val raw = suspendCancellableCoroutine<String?> { cont ->
                web.evaluateJavascript(js) { value ->
                    if (cont.isActive) cont.resume(decodeJsValue(value))
                }
            }

            destroy(web)
            raw
        }
    }

    /**
     * 跑一遍页面（草稿测试用）
     *
     * 做四件事：
     * 1. 收集页面加载期间的 JS 报错；
     * 2. 记录页面调了哪些宿主接口（用来核对 manifest 有没有声明全）；
     * 3. 逐个试跑 manifest 声明的工具；
     * 4. 调一次 `__dfOnChange`，确认它不会抛错。
     *
     * 桥走示例数据、写操作空转 —— 测试不会动真实数据。
     *
     * @return JSON 字符串；页面没加载出来返回 null
     */
    suspend fun probeSource(
        pluginId: String,
        manifest: PluginManifest,
        html: String,
        mock: Boolean,
        toolNames: List<String>
    ): String? = withTimeoutOrNull(20000) {
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        withContext(Dispatchers.Main) {
            val web = WebView(context)
            configure(web)

            val bridge = PluginJavascriptBridge(
                pluginId = pluginId,
                manifest = manifest,
                queryImpl = { name, params ->
                    calls += "query:$name"
                    if (mock) MockData.query(name, params) else EmptyData.query(name)
                },
                mutateImpl = { name, _ ->
                    calls += "mutate:$name"
                    JSONObject().toString()
                }
            )
            web.addJavascriptInterface(bridge, PluginPageFacade.NATIVE_NAME)

            val loaded = CompletableDeferred<Unit>()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!loaded.isCompleted) loaded.complete(Unit)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = true

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? = AppWebFont.intercept(view?.context, request)
            }

            web.loadDataWithBaseURL(
                "https://plugin.local/$pluginId/",
                enrichHtmlForMeasure(html),
                "text/html",
                "utf-8",
                null
            )

            val ok = withTimeoutOrNull(LOAD_TIMEOUT_MS) { loaded.await() }
            if (ok == null) {
                destroy(web)
                return@withContext null
            }

            val names = org.json.JSONArray(toolNames).toString()
            val start = """
                (function(){
                  window.__dfProbe = '';
                  var out = {
                    errors: (window.__dfErrors || []).slice(0, 20),
                    handleTool: typeof window.__dfHandleTool === 'function',
                    onChange: typeof window.__dfOnChange === 'function',
                    tools: []
                  };
                  var names = $names;
                  var i = 0;
                  function done(){ window.__dfProbe = JSON.stringify(out); }
                  function next(){
                    if (i >= names.length) {
                      if (out.onChange) {
                        try { window.__dfOnChange(); }
                        catch (e) { out.errors.push('__dfOnChange 抛错：' + String((e && e.message) || e)); }
                      }
                      out.errors = (window.__dfErrors || []).slice(0, 20);
                      done();
                      return;
                    }
                    var name = names[i++];
                    if (!out.handleTool) {
                      out.tools.push({name: name, ok: false, error: '页面没有 window.__dfHandleTool'});
                      next();
                      return;
                    }
                    try {
                      var r = window.__dfHandleTool(name, {});
                      if (r && typeof r.then === 'function') {
                        r.then(function(v){
                          out.tools.push({name: name, ok: true, result: JSON.stringify(v === undefined ? null : v).slice(0, 200)});
                          next();
                        }).catch(function(e){
                          out.tools.push({name: name, ok: false, error: String((e && e.message) || e)});
                          next();
                        });
                        return;
                      }
                      out.tools.push({name: name, ok: true, result: JSON.stringify(r === undefined ? null : r).slice(0, 200)});
                      next();
                    } catch (e) {
                      out.tools.push({name: name, ok: false, error: String((e && e.message) || e)});
                      next();
                    }
                  }
                  next();
                  return '__DF_PENDING__';
                })()
            """.trimIndent()

            suspendCancellableCoroutine<String?> { cont ->
                web.evaluateJavascript(start) { value ->
                    if (cont.isActive) cont.resume(decodeJsValue(value))
                }
            }

            var raw: String? = null
            for (i in 0 until 60) {
                kotlinx.coroutines.delay(100)
                raw = suspendCancellableCoroutine<String?> { cont ->
                    web.evaluateJavascript("window.__dfProbe || ''") { value ->
                        if (cont.isActive) cont.resume(decodeJsValue(value))
                    }
                }?.takeIf { it.isNotBlank() }
                if (raw != null) break
            }

            destroy(web)
            val text = raw ?: return@withContext null
            runCatching {
                val json = JSONObject(text)
                json.put("calls", org.json.JSONArray(calls.toList()))
                json.toString()
            }.getOrDefault(text)
        }
    }

    // ── 池管理（以下都在主线程） ──

    private fun obtain(pluginId: String, html: String, manifest: PluginManifest): Entry? {
        purgeIdle()
        scheduleIdlePurge()

        entries[pluginId]?.let {
            it.lastUsed = System.currentTimeMillis()
            return it
        }

        if (entries.size >= MAX_RESIDENT) {
            val oldest = entries.minByOrNull { it.value.lastUsed }?.key ?: return null
            entries.remove(oldest)?.let { destroy(it.webView) }
        }

        val web = WebView(context)
        configure(web)

        val bridge = PluginJavascriptBridge(
            pluginId = pluginId,
            manifest = manifest,
            onSummary = { text -> summaryLazy.get().push(pluginId, text) },
            queryImpl = { name, params ->
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    hostApi.query(pluginId, manifest, name, params)
                }
            },
            mutateImpl = { name, params ->
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    hostApi.mutate(pluginId, manifest, name, params)
                }
            }
        )
        web.addJavascriptInterface(bridge, PluginPageFacade.NATIVE_NAME)

        val entry = Entry(web)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!entry.loaded.isCompleted) entry.loaded.complete(Unit)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = true

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? = AppWebFont.intercept(view?.context, request)
        }

        web.loadDataWithBaseURL(
            "https://plugin.local/$pluginId/",
            enrichHtmlForMeasure(html),
            "text/html",
            "utf-8",
            null
        )

        entries[pluginId] = entry
        return entry
    }

    private fun purgeIdle() {
        val now = System.currentTimeMillis()
        val idle = entries.filterValues { now - it.lastUsed > IDLE_DESTROY_MS }.keys.toList()
        idle.forEach { key -> entries.remove(key)?.let { destroy(it.webView) } }
    }

    /**
     * 闲置定时清理
     *
     * 光在 `obtain()` 里清是不够的 —— agent 最后一次调完工具之后池子就不会再被碰到，
     * 那两个 WebView 会一直常驻到进程被杀。这里每次取用都重新排一个定时清理。
     */
    private fun scheduleIdlePurge() {
        mainHandler.removeCallbacks(idlePurge)
        mainHandler.postDelayed(idlePurge, IDLE_DESTROY_MS + 1000L)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            databaseEnabled = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
    }

    private fun destroy(web: WebView) {
        runCatching {
            web.removeJavascriptInterface(PluginPageFacade.NATIVE_NAME)
            web.stopLoading()
            web.loadUrl("about:blank")
            web.destroy()
        }
    }

    private fun decodeJsValue(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return runCatching {
            when (val value = org.json.JSONTokener(raw).nextValue()) {
                is String -> value
                else -> value.toString()
            }
        }.getOrDefault(raw)
    }

    private fun enrichHtmlForMeasure(html: String): String {
        val style = """
            <style>
              :root {
                --df-primary: #356D9C; --df-bg: #FFFFFF; --df-surface: #FBFCFD;
                --df-surface-variant: #F3F6F9; --df-text: #1C2A38;
                --df-text-secondary: #6B7A8B; --df-accent: #B86B45; --df-info: #2F7A68;
                --df-positive: #3D7A68; --df-caution: #9A6410; --df-on-primary: #FFFFFF; --df-warm: #A85E3C;
                --df-radius: 20px; --df-radius-sm: 10px; --df-radius-md: 14px; --df-radius-lg: 20px;
              }
              ${AppWebFont.CSS}
              html, body {
                margin: 0; padding: 0; background: var(--df-bg); color: var(--df-text);
              }
            </style>
        """.trimIndent()
        val viewport = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0\">"
        // 报错收集器必须在页面自己的脚本之前注入，否则加载期的错就漏了
        val errorCollector = """
            <script>
            window.__dfErrors = [];
            window.addEventListener('error', function(e){
              window.__dfErrors.push(String((e && e.message) || (e && e.error) || e));
            });
            window.addEventListener('unhandledrejection', function(e){
              window.__dfErrors.push('未处理的 Promise：' + String((e && e.reason && e.reason.message) || (e && e.reason) || e));
            });
            </script>
        """.trimIndent()
        val injection = viewport + style + errorCollector + PluginPageFacade.SCRIPT
        val head = html.indexOf("<head>", ignoreCase = true)
        return if (head >= 0) {
            html.substring(0, head + 6) + injection + html.substring(head + 6)
        } else {
            injection + html
        }
    }
}

/**
 * 自检用的示例数据
 */
private object MockData {
    fun query(name: String, params: JSONObject): String = when (name) {
        "todo.listToday" -> JSONObject().put(
            "items",
            org.json.JSONArray()
                .put(JSONObject().put("id", 1).put("content", "把季度复盘写完并同步给全组").put("done", false))
                .put(JSONObject().put("id", 2).put("content", "给妈妈打个电话").put("done", true))
                .put(JSONObject().put("id", 3).put("content", "提交报销单（附发票和行程单）").put("done", false))
        ).toString()

        "todo.todaySummary" -> JSONObject().put("text", "今天 2 件没做").toString()
        "ledger.summary" -> JSONObject().put("text", "本月 1,284 元").toString()
        "ledger.sumByCategory" -> JSONObject().put(
            "items",
            org.json.JSONArray()
                .put(JSONObject().put("category", "餐饮").put("totalCents", 81200))
                .put(JSONObject().put("category", "交通").put("totalCents", 21000))
        ).put("totalCents", 102200).toString()
        "weight.summary" -> JSONObject().put("text", "53.2 kg").toString()
        "prefs.get" -> JSONObject().put("value", "7").toString()
        "storage.list" -> JSONObject().put(
            "items",
            org.json.JSONArray()
                .put(
                    JSONObject()
                        .put("_id", 1)
                        .put("value", 7.5)
                        .put("title", "示例记录")
                        .put("at", System.currentTimeMillis() - 86_400_000L)
                )
                .put(
                    JSONObject()
                        .put("_id", 2)
                        .put("value", 8)
                        .put("title", "第二条示例")
                        .put("at", System.currentTimeMillis())
                )
        ).toString()

        else -> JSONObject().put("text", "示例").toString()
    }
}

/**
 * 自检用的空数据
 */
private object EmptyData {
    fun query(name: String): String = when (name) {
        "todo.listToday", "storage.list" -> JSONObject()
            .put("items", org.json.JSONArray())
            .toString()

        else -> JSONObject().put("text", "").toString()
    }
}
