package com.deepfocus.app.ui.plugin

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.deepfocus.app.plugin.PluginHostApi
import com.deepfocus.app.plugin.PluginJavascriptBridge
import com.deepfocus.app.plugin.PluginManifest
import com.deepfocus.app.plugin.PluginPageFacade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * 插件页渲染器
 *
 * 全部走沙箱 WebView：禁网络、禁文件访问、只加载**内存里的单文件 HTML**。
 * 数据只能通过 `window.DeepFocus` 桥走宿主白名单。
 *
 * 为什么不用 file:// 加载：
 * 那需要打开 allowFileAccess，插件就能顺着相对路径摸到别的文件。
 * 单文件 HTML 直接 loadDataWithBaseURL 是权限最小的一种做法。
 *
 * 打开体验：
 * - 传 [pageHolder] 时，关掉再点开同一个插件会复用原来的 WebView，
 *   不重新加载，滚动位置和页面状态都在；
 * - 页面加载完做一次 160ms 淡入，避免白底闪一下。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PluginRenderer(
    html: String,
    pluginId: String,
    manifest: PluginManifest,
    hostApi: PluginHostApi,
    modifier: Modifier = Modifier,
    pageHolder: PluginPageHolder? = null,
    onToast: (String) -> Unit = {},
    onSummary: (String) -> Unit = {}
) {
    val scheme = MaterialTheme.colorScheme
    val theme = remember(
        scheme.primary, scheme.background, scheme.surface,
        scheme.surfaceVariant, scheme.onSurface, scheme.onSurfaceVariant
    ) {
        PluginTheme(
            primary = scheme.primary.toHex(),
            background = scheme.background.toHex(),
            surface = scheme.surface.toHex(),
            surfaceVariant = scheme.surfaceVariant.toHex(),
            text = scheme.onSurface.toHex(),
            textSecondary = scheme.onSurfaceVariant.toHex(),
            accent = scheme.primary.toHex()
        )
    }

    val enriched = remember(html, theme) { enrichHtml(html, theme) }
    val cacheKey = remember(pluginId, html) { "$pluginId:${html.hashCode()}" }

    // 复用的页面已经加载过，直接可见；新页面等 onPageFinished 再淡入
    var loaded by remember(cacheKey) {
        mutableStateOf(pageHolder?.isCached(cacheKey) == true)
    }
    val alpha by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(160),
        label = "pluginPageAlpha"
    )
    // 页面加载失败也要露出来 —— 空白比看不见更好排查
    LaunchedEffect(cacheKey) {
        delay(1500)
        loaded = true
    }

    AndroidView(
        modifier = modifier.graphicsLayer { this.alpha = alpha },
        factory = { context ->
            val handler = Handler(Looper.getMainLooper())
            val bridge = PluginJavascriptBridge(
                pluginId = pluginId,
                manifest = manifest,
                themeJson = theme.toJson(),
                onToast = { message -> handler.post { onToast(message) } },
                onSummary = { text -> handler.post { onSummary(text) } },
                queryImpl = { name, params ->
                    runBlocking(Dispatchers.IO) {
                        hostApi.query(pluginId, manifest, name, params)
                    }
                },
                mutateImpl = { name, params ->
                    runBlocking(Dispatchers.IO) {
                        hostApi.mutate(pluginId, manifest, name, params)
                    }
                }
            )

            fun create(): WebView = WebView(context).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                // Compose 里的 WebView 默认不在 touch 模式拿焦点，
                // 插件页里的输入框点了不弹键盘 —— 手动补上焦点能力
                isFocusable = true
                isFocusableInTouchMode = true
                setOnTouchListener { view, event ->
                    if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                        view.requestFocus()
                    }
                    false
                }

                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    // 沙箱三件套：不许读文件、不许读 content、不许联网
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

                webViewClient = object : WebViewClient() {
                    // 页面里任何跳转都拦掉：插件不该把用户带走
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = true

                    override fun onPageFinished(view: WebView?, url: String?) {
                        handler.post { loaded = true }
                    }
                }

                addJavascriptInterface(bridge, PluginPageFacade.NATIVE_NAME)
                loadDataWithBaseURL(
                    "https://plugin.local/$pluginId/",
                    enriched,
                    "text/html",
                    "utf-8",
                    null
                )
            }

            pageHolder?.acquire(cacheKey) { create() } ?: create()
        },
        onRelease = { webView ->
            if (pageHolder != null) {
                // 留住实例，下次点开同一个插件直接复用
                pageHolder.release(webView)
            } else {
                runCatching {
                    webView.removeJavascriptInterface(PluginPageFacade.NATIVE_NAME)
                    webView.loadUrl("about:blank")
                    webView.destroy()
                }
            }
        }
    )
}

/**
 * 主题 token：插件样式统一靠它，不各写各的
 */
private data class PluginTheme(
    val primary: String,
    val background: String,
    val surface: String,
    val surfaceVariant: String,
    val text: String,
    val textSecondary: String,
    val accent: String
) {
    fun toJson(): String = JSONObject()
        .put("primary", primary)
        .put("background", background)
        .put("surface", surface)
        .put("surfaceVariant", surfaceVariant)
        .put("text", text)
        .put("textSecondary", textSecondary)
        .put("accent", accent)
        .put("radius", 20)
        .toString()

    fun toCss(): String = """
        :root {
          --df-primary: $primary;
          --df-bg: $background;
          --df-surface: $surface;
          --df-surface-variant: $surfaceVariant;
          --df-text: $text;
          --df-text-secondary: $textSecondary;
          --df-accent: $accent;
          --df-radius: 20px;
        }
    """.trimIndent()
}

private fun androidx.compose.ui.graphics.Color.toHex(): String =
    String.format("#%06X", 0xFFFFFF and toArgb())

/**
 * 注入 viewport + 主题变量 + 宿主接口门面
 */
private fun enrichHtml(html: String, theme: PluginTheme): String {
    val style = "<style>${theme.toCss()}\nhtml,body{margin:0;padding:0;background:var(--df-bg);color:var(--df-text);" +
        "font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Noto Sans SC',sans-serif;}</style>"
    val viewport = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\">"
    val injection = viewport + style + PluginPageFacade.SCRIPT

    val headIndex = html.indexOf("<head>", ignoreCase = true)
    return if (headIndex >= 0) {
        html.substring(0, headIndex + 6) + injection + html.substring(headIndex + 6)
    } else {
        injection + html
    }
}
