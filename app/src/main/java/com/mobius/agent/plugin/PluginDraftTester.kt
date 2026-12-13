package com.mobius.agent.plugin

import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 草稿测试
 *
 * 「写完了再测试，测试通过再推送」里的那个测试。
 * 它真的把页面跑起来：离屏 WebView 加载草稿源码，收集 JS 报错，
 * 逐个试跑 manifest 声明的工具，并核对页面调的每个宿主接口
 * 在 manifest 里都声明过、能力也申请了。
 *
 * 桥走示例数据、写操作空转 —— 测试不会动真实数据。
 */
@Singleton
class PluginDraftTester @Inject constructor(
    private val pool: PluginWebViewPool,
    private val hostApi: PluginHostApi
) {

    data class Result(val passed: Boolean, val report: String)

    private companion object {
        /** 单文件页面不许引外部资源 */
        val EXTERNAL_RESOURCE = Regex(
            """(?i)(src|href)\s*=\s*["']\s*(https?:)?//|@import|url\(\s*["']?\s*https?://"""
        )

        /**
         * 页面「没实现这个工具」的说法各写各的（英文 unknown tool / 中文「不支持的工具」）
         *
         * 只认英文那一种会漏判 —— 预装待办的 `todo.setZone` 就是这么漏过去的。
         */
        val UNIMPLEMENTED_MARKS = listOf(
            "unknown tool", "unsupported", "not implemented",
            "不支持", "未实现", "没有实现"
        )
    }

    suspend fun test(id: String, manifestJson: String, html: String): Result {
        val fails = mutableListOf<String>()
        val warns = mutableListOf<String>()
        val notes = mutableListOf<String>()

        val manifest = PluginManifests.parse(manifestJson)
            ?: return Result(false, "❌ manifest 不是合法 JSON")
        PluginManifests.validate(manifest)?.let {
            return Result(false, "❌ manifest 校验没过：$it")
        }
        if (manifest.id != id) {
            fails += "manifest 里的 id 是 ${manifest.id}，和草稿 id $id 对不上"
        }

        // ── 静态检查 ──
        if (html.isBlank()) fails += "页面是空的"
        if (EXTERNAL_RESOURCE.containsMatchIn(html)) {
            fails += "页面引了外部资源（脚本 / 字体 / 图片），单文件页面不能联网"
        }
        if (!html.contains("__dfOnChange")) {
            fails += "页面没有 window.__dfOnChange：别处改了数据它不会重画"
        }
        if (manifest.tools.isNotEmpty() && !html.contains("__dfHandleTool")) {
            fails += "manifest 声明了工具，页面却没有 window.__dfHandleTool"
        }

        // ── 入口摘要：看起来对、其实不生效的那种坑 ──
        val entry = manifest.slots.firstOrNull { it.slot == "workspace.entry" }
        when {
            entry == null -> warns += "没有 workspace.entry 槽位：工作区里不会出现这个插件的入口"
            entry.summaryQuery == null && entry.summaryFrom == null ->
                warns += "入口没写摘要来源（summaryQuery / summaryFrom），工作区只会显示静态说明"

            entry.summaryQuery != null &&
                entry.summaryQuery !in manifest.queries &&
                manifest.tools.none { it.name == entry.summaryQuery } ->
                fails += "summaryQuery 里的 ${entry.summaryQuery} 没有在 queries 或 tools 里声明，入口拿不到数据"
        }
        if (entry?.summaryFrom != null && "storage" !in manifest.capabilities) {
            fails += "summaryFrom 要读插件私有集合，但 capabilities 没有 storage"
        }

        // ── 真跑一遍页面 ──
        val toolNames = manifest.tools.map { it.name }
        val probeRaw = pool.probeSource(id, manifest, html, mock = true, toolNames = toolNames)
        if (probeRaw == null) {
            fails += "页面没加载出来（离屏 WebView 里等不到 onPageFinished）"
        } else {
            val probe = runCatching { JSONObject(probeRaw) }.getOrNull()
            if (probe == null) {
                fails += "页面探针没返回可解析的结果"
            } else {
                val errors = probe.optJSONArray("errors")
                if (errors != null) {
                    for (i in 0 until errors.length()) {
                        fails += "页面报错：${errors.optString(i)}"
                    }
                }
                if (!probe.optBoolean("onChange")) fails += "window.__dfOnChange 不是函数"
                if (toolNames.isNotEmpty() && !probe.optBoolean("handleTool")) {
                    fails += "window.__dfHandleTool 不是函数"
                }

                val tools = probe.optJSONArray("tools")
                if (tools != null) {
                    for (i in 0 until tools.length()) {
                        val tool = tools.optJSONObject(i) ?: continue
                        val name = tool.optString("name")
                        val result = tool.optString("result")
                        when {
                            !tool.optBoolean("ok") -> fails += "工具 $name 试跑抛错：${tool.optString("error")}"
                            result.contains("unknown tool", ignoreCase = true) ||
                                UNIMPLEMENTED_MARKS.any { result.contains(it, ignoreCase = true) } ->
                                fails += "工具 $name 在页面里没有实现（返回：$result）"

                            else -> notes += "工具 $name 试跑通过"
                        }
                    }
                }

                val calls = probe.optJSONArray("calls")
                if (calls != null) {
                    val seen = mutableSetOf<String>()
                    for (i in 0 until calls.length()) {
                        val call = calls.optString(i)
                        if (!seen.add(call)) continue
                        val isQuery = call.startsWith("query:")
                        val name = call.substringAfter(':')
                        val capability = if (isQuery) {
                            hostApi.readCapabilityOf(name)
                        } else {
                            hostApi.writeCapabilityOf(name)
                        }
                        when {
                            capability == null -> fails += "页面调了宿主不认识的接口 $name"
                            capability !in manifest.capabilities ->
                                fails += "页面调了 $name，但 capabilities 没申请 $capability"

                            isQuery && name !in manifest.queries ->
                                fails += "页面查了 $name，但 manifest 的 queries 里没声明它"

                            else -> notes += "接口 $name 声明完整"
                        }
                    }
                }
            }
        }

        // ── 布局：三档宽度 × 示例/空态 ──
        val page = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
        if (page == null) {
            warns += "没有 workspace.page 槽位：点进工作区没有页面"
        } else {
            PluginInspector.WIDTHS.forEach { width ->
                listOf(true to "示例", false to "空态").forEach { (mock, label) ->
                    val raw = pool.measureSource(id, manifest, html, width, mock = mock)
                    val metrics = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (metrics == null) {
                        warns += "${width}dp $label：量测失败"
                    } else {
                        val overflow = metrics.optInt("horizontalOverflowPx")
                        val small = metrics.optInt("smallTargets")
                        if (overflow > 0) warns += "${width}dp $label：横向溢出 ${overflow}px"
                        if (small > 0) warns += "${width}dp $label：$small 处点击区小于 44dp"
                    }
                }
            }
        }

        val passed = fails.isEmpty()
        val report = buildString {
            appendLine(if (passed) "✅ 草稿 $id 测试通过，可以 plugin.draft.publish 推送。" else "❌ 草稿 $id 测试没过，改完再测。")
            fails.forEach { appendLine("❌ $it") }
            warns.forEach { appendLine("⚠ $it") }
            notes.forEach { appendLine("· $it") }
        }.trim()

        return Result(passed, report)
    }
}
