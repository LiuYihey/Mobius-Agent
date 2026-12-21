package com.mobius.agent.ui.plugin

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.mobius.agent.plugin.PluginHostApi
import com.mobius.agent.plugin.PluginJavascriptBridge
import com.mobius.agent.plugin.PluginManifest
import com.mobius.agent.plugin.PluginPageFacade
import com.mobius.agent.ui.theme.AppWebFont
import com.mobius.agent.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 插件页渲染器
 *
 * 全部走沙箱 WebView：禁网络、禁文件访问、只加载**内存里的单文件 HTML**。
 * 数据只能通过 `window.Mobius` 桥走宿主白名单。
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
    val dark = LocalIsDarkTheme.current
    val theme = remember(
        manifest.theme, scheme.background, scheme.surface,
        scheme.surfaceVariant, scheme.onSurface, scheme.onSurfaceVariant, dark
    ) {
        val palette = pluginPalette(manifest.theme, dark)
        val baseBackground = if (dark) Color(0xFF121A24) else Color(0xFFFFFFFF)
        val baseSurface = if (dark) Color(0xFF17212D) else Color(0xFFFBFCFD)
        val baseVariant = if (dark) Color(0xFF1C2836) else Color(0xFFF3F6F9)
        PluginTheme(
            primary = palette.primary.toHex(),
            // 只给背景染很淡的主题色，不改变文字、卡片和 App 原生页面的层级。
            background = lerp(baseBackground, palette.primary, if (dark) 0.08f else 0.025f).toHex(),
            surface = lerp(baseSurface, palette.primary, if (dark) 0.055f else 0.012f).toHex(),
            surfaceVariant = lerp(baseVariant, palette.primary, if (dark) 0.10f else 0.075f).toHex(),
            text = scheme.onSurface.toHex(),
            textSecondary = scheme.onSurfaceVariant.toHex(),
            onPrimary = (if (dark) Color(0xFF101820) else Color.White).toHex(),
            accent = palette.accent.toHex(),
            positive = (if (dark) PositiveDark else PositiveLight).toHex(),
            caution = (if (dark) CautionDark else CautionLight).toHex(),
            info = palette.info.toHex(),
            warm = (if (dark) Color(0xFFF0B18D) else Color(0xFFA85E3C)).toHex()
        )
    }

    val enriched = remember(html, theme) { enrichHtml(html, theme) }
    // 主题也要进 key：切了深浅色之后，复用的 WebView 必须重载才能拿到新的 CSS 变量。
    // manifest 也要进 key：agent 只改 manifest（加能力 / 加工具）而页面字节不变时，
    // 复用旧 WebView 会让桥继续拿旧 manifest 做能力校验，新加的能力一直报「没申请」。
    val cacheKey = remember(pluginId, html, theme, manifest) {
        "$pluginId:${html.hashCode()}:${theme.hashCode()}:${manifest.hashCode()}"
    }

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

    // 数据在别处被改了（通常是 agent 写了数据）：通知可见页面重绘
    val dataVersion by hostApi.dataVersion.collectAsState()
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(dataVersion, cacheKey) {
        val web = webViewRef.value ?: return@LaunchedEffect
        if (dataVersion <= 0) return@LaunchedEffect
        runCatching {
            web.evaluateJavascript(
                "window.__dfOnChange && window.__dfOnChange();",
                null
            )
        }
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
                        // 可见页面上的写 = 用户自己动手 → 作为事件投进 agent 信箱
                        hostApi.mutate(pluginId, manifest, name, params, PluginHostApi.ORIGIN_USER)
                    }
                },
                emitImpl = { event, payload ->
                    hostApi.postPageEvent(pluginId, manifest.name, event, payload)
                }
            )

            fun create(): WebView = WebView(context).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                // Compose 里的 WebView 默认不在 touch 模式拿焦点，
                // 插件页里的输入框点了不弹键盘 —— 手动补上焦点能力
                isFocusable = true
                isFocusableInTouchMode = true
                // 只是补焦点，返回 false 不消费事件 —— 点击照常交给 WebView 自己处理，
                // 所以不需要再手动 performClick()
                @Suppress("ClickableViewAccessibility")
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

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? = AppWebFont.intercept(view?.context, request)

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

            val web = pageHolder?.acquire(cacheKey) { create() } ?: create()
            webViewRef.value = web
            web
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

// ========== 插件色系（深浅色各一版）=================
// 每个插件按 manifest.theme 选一个主色相，点缀和第二时间线由宿主统一提供。
// 色值只在宿主收口：agent 不需要写死十六进制，也不会选出荧光色或低对比字色。
private data class PluginPalette(
    val primary: Color,
    val accent: Color,
    val info: Color
)

private fun pluginPalette(theme: String, dark: Boolean): PluginPalette = when (theme) {
    "mint" -> if (dark) {
        PluginPalette(Color(0xFF83D4BE), Color(0xFFF0B18D), Color(0xFF8FC7E8))
    } else {
        PluginPalette(Color(0xFF2F7A68), Color(0xFFB86B45), Color(0xFF397A96))
    }
    "peach" -> if (dark) {
        PluginPalette(Color(0xFFF0B18D), Color(0xFF83D4BE), Color(0xFF8FC7E8))
    } else {
        PluginPalette(Color(0xFFA85E3C), Color(0xFF2F7A68), Color(0xFF397A96))
    }
    "lavender" -> if (dark) {
        PluginPalette(Color(0xFFC4B5FD), Color(0xFFF0B18D), Color(0xFF8FC7E8))
    } else {
        PluginPalette(Color(0xFF65558F), Color(0xFFA85E3C), Color(0xFF397A96))
    }
    "rose" -> if (dark) {
        PluginPalette(Color(0xFFF0AEC3), Color(0xFF83D4BE), Color(0xFF8FC7E8))
    } else {
        PluginPalette(Color(0xFF9D4F68), Color(0xFF2F7A68), Color(0xFF397A96))
    }
    "sand" -> if (dark) {
        PluginPalette(Color(0xFFE5C27F), Color(0xFF83D4BE), Color(0xFF8FC7E8))
    } else {
        PluginPalette(Color(0xFF82602D), Color(0xFF2F7A68), Color(0xFF397A96))
    }
    else -> if (dark) {
        PluginPalette(Color(0xFF8FC7E8), Color(0xFFF0B18D), Color(0xFF83D4BE))
    } else {
        PluginPalette(Color(0xFF356D9C), Color(0xFFB86B45), Color(0xFF2F7A68))
    }
}

// 语义色只用来表达状态，不当装饰色用。浅色版按正文 4.5:1 起步（大字 3:1），
// 深色版在深底上提亮，保证同一套页面两套主题都读得清。
/** 成功 / 完成 / 在目标内：海绿 */
private val PositiveLight = Color(0xFF3D7A68)
private val PositiveDark = Color(0xFF689789)
/** 提醒 / 警示 / 超额：琥珀 */
private val CautionLight = Color(0xFF9A6410)
private val CautionDark = Color(0xFFF0B95E)

/**
 * 主题 token：插件样式统一靠它，不各写各的
 *
 * 分工：
 * - primary / bg / surface / surface-variant / text / text-secondary：明度分层
 * - accent：蜜桃暖色，全页唯一点缀色
 * - positive / caution / info：语义色，只表达状态
 * - on-primary：主色块上的文字色（主色按钮上的字靠它，不再写死）
 * - radius-sm / md / lg：圆角刻度，全插件共用 10 / 14 / 20
 */
private data class PluginTheme(
    val primary: String,
    val background: String,
    val surface: String,
    val surfaceVariant: String,
    val text: String,
    val textSecondary: String,
    val onPrimary: String,
    val accent: String,
    val positive: String,
    val caution: String,
    val info: String,
    val warm: String
) {
    fun toJson(): String = JSONObject()
        .put("primary", primary)
        .put("background", background)
        .put("surface", surface)
        .put("surfaceVariant", surfaceVariant)
        .put("text", text)
        .put("textSecondary", textSecondary)
        .put("onPrimary", onPrimary)
        .put("accent", accent)
        .put("positive", positive)
        .put("caution", caution)
        .put("info", info)
        .put("warm", warm)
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
          --df-on-primary: $onPrimary;
          --df-accent: $accent;
          --df-positive: $positive;
          --df-caution: $caution;
          --df-info: $info;
          --df-warm: $warm;
          --df-radius: 20px;
          --df-radius-sm: 10px;
          --df-radius-md: 14px;
          --df-radius-lg: 20px;
        }
    """.trimIndent()
}

private fun Color.toHex(): String =
    String.format("#%06X", 0xFFFFFF and toArgb())

/**
 * 注入 viewport + 主题变量 + 宿主接口门面
 */
private fun enrichHtml(html: String, theme: PluginTheme): String {
    val style = "<style>${theme.toCss()}\n${AppWebFont.CSS}\nhtml,body{margin:0;padding:0;" +
        "background:var(--df-bg);color:var(--df-text);}</style>"
    val viewport = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\">"
    val injection = viewport + style + PluginPageFacade.SCRIPT

    val headIndex = html.indexOf("<head>", ignoreCase = true)
    return if (headIndex >= 0) {
        html.substring(0, headIndex + 6) + injection + html.substring(headIndex + 6)
    } else {
        injection + html
    }
}
