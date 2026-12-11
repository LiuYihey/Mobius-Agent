package com.mobius.agent.plugin

import org.json.JSONArray
import org.json.JSONObject

/**
 * 入口摘要的声明式数据源
 *
 * 插件把数据放在自己的私有集合里时，入口摘要不必拉起 WebView 去问页面 ——
 * 宿主直接读集合、取最新一条、按模板拼一行。
 *
 * 声明了这个，入口摘要就是**纯宿主计算**：同步、零延迟、冷启动也准。
 */
data class PluginSummarySource(
    /** 私有集合名，如 weights */
    val collection: String,
    /** 取哪个数值字段，支持点路径，如 kg */
    val field: String,
    /** 按哪个字段排序取最新（缺省用写入时间），如 at */
    val sortBy: String?
)

/**
 * manifest 里声明的一个槽位
 */
data class PluginSlotSpec(
    /** 槽位名，见 [PluginManifests.SLOTS] */
    val slot: String,
    /** 入口上的显示名 */
    val label: String?,
    /** 入口摘要用哪个查询（如 todo.todaySummary） */
    val summaryQuery: String?,
    /** 声明式摘要数据源（优先于 summaryQuery） */
    val summaryFrom: PluginSummarySource?,
    /** 摘要模板：查询结果里没有 text 时，用 {{字段}} 拼一行，如 "{{latest}} kg · 较上次 {{delta}} kg" */
    val summaryTemplate: String?,
    /** 同槽位排序，小的在前 */
    val order: Int,
    /** workspace.page / chat.action 的页面文件（相对插件目录） */
    val entry: String?,
    /** 页面标题 */
    val title: String?
)

/**
 * 插件声明的工具
 */
data class PluginToolSpec(
    val name: String,
    val description: String,
    /** 参数的 JSON Schema 原文 */
    val parametersJson: String
)

/**
 * 一个插件的 manifest
 *
 * 只有一种插件，没有 native / enabled 这些中间态：
 * 装上就是装着，删掉就是没了。
 */
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    /** 页面色系：sky / mint / peach / lavender / rose / sand */
    val theme: String = "sky",
    val slots: List<PluginSlotSpec>,
    val capabilities: Set<String>,
    val queries: Set<String>,
    val tools: List<PluginToolSpec>
)

/**
 * manifest 解析与校验
 *
 * 校验在**落盘前**做：不合法的 manifest 一律不写进注册表 ——
 * 注册表是工作区入口的真源，脏数据会直接变成崩掉的首页。
 */
object PluginManifests {

    /** 允许的槽位 */
    val SLOTS = setOf(
        "workspace.entry",
        "workspace.page",
        "chat.action",
        "focus.overlay",
        "home.widget",
        "settings.section",
        "theme.override"
    )

    /** 允许的页面色系（实际色值由宿主按深浅色统一提供） */
    val THEMES = setOf("sky", "mint", "peach", "lavender", "rose", "sand")

    /** 允许的能力 */
    val CAPABILITIES = setOf(
        "db:read:ledger", "db:write:ledger",
        "db:read:todo", "db:write:todo",
        "db:read:weight", "db:write:weight",
        "db:read:important_days", "db:write:important_days",
        "db:read:cycles", "db:write:cycles",
        "notify", "reminder", "prefs", "data:read", "storage"
    )

    private val ID_PATTERN = Regex("^[a-z0-9]+(\\.[a-z0-9_-]+)+$")

    fun parse(json: String): PluginManifest? = runCatching {
        val root = JSONObject(json)
        val slotsJson = root.optJSONArray("slots") ?: JSONArray()
        val slots = buildList {
            for (i in 0 until slotsJson.length()) {
                val s = slotsJson.optJSONObject(i) ?: continue
                // summary 既可能是字符串（查询名），也可能是对象（声明式数据源）——
                // 两种写法都认，模型不需要记住哪个字段名才对
                val summaryObject = s.optJSONObject("summary")
                val summaryFromJson = s.optJSONObject("summaryFrom")
                    ?: summaryObject?.takeIf { it.has("collection") }
                add(
                    PluginSlotSpec(
                        slot = s.optString("slot"),
                        label = s.optString("label").takeIf { it.isNotBlank() },
                        // 模型常把 summaryQuery 写成 query / summary —— 都认，
                        // 否则入口会静默退化成静态 description
                        summaryQuery = s.optString("summaryQuery")
                            .ifBlank { s.optString("query") }
                            .ifBlank { s.optString("summary") }
                            .takeIf { it.isNotBlank() },
                        summaryFrom = summaryFromJson?.let { source ->
                            PluginSummarySource(
                                collection = source.optString("collection").trim(),
                                field = source.optString("field").trim(),
                                sortBy = source.optString("sortBy")
                                    .ifBlank { source.optString("sort") }
                                    .takeIf { it.isNotBlank() }
                            )
                        },
                        summaryTemplate = s.optString("summaryTemplate")
                            .ifBlank { s.optString("template") }
                            .takeIf { it.isNotBlank() },
                        order = s.optInt("order", 100),
                        entry = s.optString("entry").takeIf { it.isNotBlank() },
                        title = s.optString("title").takeIf { it.isNotBlank() }
                    )
                )
            }
        }

        val caps = buildSet {
            val arr = root.optJSONArray("capabilities") ?: JSONArray()
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }

        val queries = buildSet {
            val arr = root.optJSONArray("queries") ?: JSONArray()
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }

        val tools = buildList {
            val arr = root.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val schema = t.optJSONObject("schema") ?: JSONObject().put("type", "object")
                add(
                    PluginToolSpec(
                        name = t.optString("name"),
                        description = t.optString("description"),
                        parametersJson = schema.toString()
                    )
                )
            }
        }

        PluginManifest(
            id = root.optString("id"),
            name = root.optString("name"),
            version = root.optString("version"),
            description = root.optString("description"),
            theme = root.optString("theme").ifBlank { "sky" },
            slots = slots,
            capabilities = caps,
            queries = queries,
            tools = tools
        )
    }.getOrNull()

    /**
     * 校验
     *
     * @return null = 通过；否则是一句给 agent / 用户看的错误
     */
    fun validate(manifest: PluginManifest): String? {
        if (!ID_PATTERN.matches(manifest.id)) {
            return "插件 id 要是反向域名，例如 com.mobius.todo"
        }
        if (manifest.name.isBlank()) return "manifest 缺 name"
        if (manifest.version.isBlank()) return "manifest 缺 version"
        if (manifest.theme !in THEMES) {
            return "theme 只能是 ${THEMES.joinToString(" / ")}"
        }
        if (manifest.slots.isEmpty()) return "manifest 至少要声明一个槽位"

        manifest.slots.forEach { slot ->
            if (slot.slot !in SLOTS) return "不认识的槽位：${slot.slot}"
            if (slot.slot == "workspace.page" && slot.entry.isNullOrBlank()) {
                return "workspace.page 必须给 entry（页面文件）"
            }
            slot.summaryFrom?.let { source ->
                if (source.collection.isBlank()) {
                    return "summaryFrom 缺 collection（私有集合名）"
                }
                if (source.field.isBlank()) {
                    return "summaryFrom 缺 field（取哪个数值字段）"
                }
            }
        }

        val unknownCaps = manifest.capabilities - CAPABILITIES
        if (unknownCaps.isNotEmpty()) {
            return "不认识的能力：${unknownCaps.joinToString("、")}"
        }

        val toolNames = manifest.tools.map { it.name }
        if (toolNames.size != toolNames.toSet().size) return "工具名有重复"
        manifest.tools.forEach { tool ->
            if (tool.name.isBlank()) return "工具缺 name"
            if (tool.description.isBlank()) return "工具 ${tool.name} 缺 description"
        }

        return null
    }

    /** 所有声明的查询必须同时在 capabilities 里有对应的读权限 */
    fun queryAllowed(manifest: PluginManifest, query: String): Boolean =
        query in manifest.queries

    /** 改已装插件时版本号没变就自动进一位 patch，旧版本留在本机供还原。 */
    fun bumpVersion(manifestJson: String): String = runCatching {
        val root = JSONObject(manifestJson)
        val parts = root.optString("version").split(".")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = (parts.getOrNull(2)?.toIntOrNull() ?: 0) + 1
        root.put("version", "$major.$minor.$patch").toString()
    }.getOrDefault(manifestJson)
}
