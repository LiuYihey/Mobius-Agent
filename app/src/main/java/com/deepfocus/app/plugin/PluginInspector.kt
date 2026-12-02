package com.deepfocus.app.plugin

import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * 插件自检（布局量测）
 *
 * 只在离屏 WebView 里按三档宽度渲染，**只报数字**：
 * 视口、内容尺寸、横向溢出、溢出元素数、过小的点击区。
 * 不截图、不做门禁 —— 它自己看数字改，改完再跑一次就行。
 *
 * 每档宽度跑两遍：示例数据 + 空数据。
 * 空态最容易翻车（页脚贴底、空文案撑破卡片），必须单独看。
 */
@Singleton
class PluginInspector @Inject constructor(
    private val registry: PluginRegistry,
    private val pool: PluginWebViewPool
) {

    companion object {
        /** 三档常见屏宽（dp） */
        val WIDTHS = listOf(360, 393, 430)

        /** 宿主基线：给 agent 当参照，不是硬性门禁 */
        const val BASELINE_TEXT =
            "基线（dp/sp）：内边距 16 / 标题栏 56 / 列表行 60 / 圆角 20 / 正文 15 / 次要 13 / 段间距 24"
    }

    data class Metrics(
        val viewportWidth: Int,
        val viewportHeight: Int,
        val scrollWidth: Int,
        val scrollHeight: Int,
        val horizontalOverflowPx: Int,
        val overflowingElements: Int,
        val smallTargets: Int
    )

    /**
     * 跑一次自检
     *
     * @return 纯文本报告（数字 + 一句结论），给 agent 直接读
     */
    suspend fun inspect(pluginId: String): String {
        val manifest = registry.manifestOf(pluginId)
            ?: return "没找到插件 $pluginId"
        val page = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
            ?: return "插件 ${manifest.id} 没有 workspace.page，没法量测"

        val lines = mutableListOf<String>()
        lines += "${manifest.name}（${manifest.id} v${manifest.version}）"

        var worstOverflow = 0
        var worstOverflowElements = 0
        var worstSmallTargets = 0
        var measured = 0

        WIDTHS.forEach { width ->
            listOf(true to "示例", false to "空态").forEach { (mock, label) ->
                val raw = pool.measure(pluginId, page, width, mock = mock)
                val metrics = raw?.let { parse(it) }
                if (metrics == null) {
                    lines += "${width}dp $label：量测失败（页面没加载出来）"
                } else {
                    measured++
                    worstOverflow = max(worstOverflow, metrics.horizontalOverflowPx)
                    worstOverflowElements = max(worstOverflowElements, metrics.overflowingElements)
                    worstSmallTargets = max(worstSmallTargets, metrics.smallTargets)
                    lines += "${width}dp $label：" +
                        "视口 ${metrics.viewportWidth}×${metrics.viewportHeight}，" +
                        "内容 ${metrics.scrollWidth}×${metrics.scrollHeight}，" +
                        "横向溢出 ${metrics.horizontalOverflowPx}px，" +
                        "溢出元素 ${metrics.overflowingElements} 个，" +
                        "点击区<44dp ${metrics.smallTargets} 个"
                }
            }
        }

        lines += BASELINE_TEXT

        if (measured == 0) {
            lines += "结论：三档都没量出来，先确认页面能正常打开（检查 HTML 与 manifest 的 entry）。"
        } else {
            val verdicts = mutableListOf<String>()
            if (worstOverflow > 0) {
                verdicts += "窄屏有 ${worstOverflow}px 横向溢出（$worstOverflowElements 个元素越界），把固定宽度改成 100% 或 flex"
            }
            if (worstSmallTargets > 0) {
                verdicts += "有 $worstSmallTargets 处点击区小于 44dp，容易点不中"
            }
            if (verdicts.isEmpty()) {
                verdicts += "三档都没有横向溢出，点击区尺寸合格"
            }
            lines += "结论：${verdicts.joinToString("；")}。"
        }

        return lines.joinToString("\n")
    }

    private fun parse(raw: String): Metrics? = runCatching {
        val json = JSONObject(raw)
        Metrics(
            viewportWidth = json.optInt("viewportWidth"),
            viewportHeight = json.optInt("viewportHeight"),
            scrollWidth = json.optInt("scrollWidth"),
            scrollHeight = json.optInt("scrollHeight"),
            horizontalOverflowPx = json.optInt("horizontalOverflowPx"),
            overflowingElements = json.optInt("overflowingElements"),
            smallTargets = json.optInt("smallTargets")
        )
    }.getOrNull()
}
