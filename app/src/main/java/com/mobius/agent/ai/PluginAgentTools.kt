package com.mobius.agent.ai

import com.mobius.agent.plugin.PluginHostApi
import com.mobius.agent.plugin.PluginInspector
import com.mobius.agent.plugin.PluginInstaller
import com.mobius.agent.plugin.PluginManifests
import com.mobius.agent.plugin.PluginRegistry
import com.mobius.agent.plugin.PluginWebViewPool
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 插件相关的 agent 工具
 *
 * 两类：
 * 1. **宿主工具** `plugin.*`：看、读、造、改、删、自检
 * 2. **插件工具**：每个已装插件在 manifest 里声明的工具，交给它自己的页面执行
 *
 * 装一个插件，agent 就多出几个工具 —— 这是「工作区是活的」的关键。
 */
@Singleton
class PluginAgentTools @Inject constructor(
    private val registry: PluginRegistry,
    private val installer: PluginInstaller,
    private val pool: PluginWebViewPool,
    private val inspector: PluginInspector,
    private val hostApi: PluginHostApi,
    private val mailbox: Mailbox
) {

    companion object {
        const val TOOL_PLUGIN_LIST = "plugin.list"
        const val TOOL_PLUGIN_GUIDE = "plugin.guide"
        const val TOOL_PLUGIN_READ = "plugin.read"
        const val TOOL_PLUGIN_CREATE = "plugin.create"
        const val TOOL_PLUGIN_UPDATE = "plugin.update"
        const val TOOL_PLUGIN_REMOVE = "plugin.remove"
        const val TOOL_PLUGIN_RESTORE = "plugin.restore"
        const val TOOL_PLUGIN_INSPECT = "plugin.inspect"

        /** 直接调用插件声明的数据接口（读写），不用改插件代码 */
        const val TOOL_PLUGIN_DATA = "plugin.data"

        /** 读内置的可视化 skill（造/改插件前先读） */
        const val TOOL_PLUGIN_SKILL = "plugin.skill"

        /** 装一个内置演示插件（卡路里、经期） */
        const val TOOL_PLUGIN_DEMO = "plugin.demo"

        /** 向用户提一个插件提案（用户确认后才可以造） */
        const val TOOL_PLUGIN_PROPOSE = "plugin.propose"

        /** 聊到这些词时才注入 L1 细节，平时只留一句 L0 */
        private val PLUGIN_KEYWORDS = listOf(
            "插件", "工作区", "页面", "卡片", "界面", "做一个", "造一个", "加一个",
            "记账", "体重", "经期", "打卡", "待办", "统计", "曲线", "记录", "提醒",
            // 图片与吃喝：照片分析、热量记录同样要把插件上下文喂给 agent
            "这张图", "照片", "拍的", "图片", "吃了", "吃的", "食物", "热量", "卡路里", "早餐", "午餐", "晚餐"
        )
    }

    private fun emptySchema(): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject())
        .put("required", JSONArray())

    /**
     * 当前可用的全部工具（宿主 + 插件声明）
     */
    suspend fun tools(): List<FishTool> {
        val host = listOf(
            FishTool(
                name = TOOL_PLUGIN_LIST,
                description = "看工作区里装了哪些插件：id、版本、说明、声明的工具。",
                parameters = emptySchema(),
                executor = { listText() }
            ),
            FishTool(
                name = TOOL_PLUGIN_GUIDE,
                description = "拿插件开发规范和最小模板（一次拿全）。" +
                    "要造/改插件先调它，然后直接 plugin.create / plugin.update；" +
                    "不用为了看写法去读别人的插件源码。",
                parameters = emptySchema(),
                executor = { PluginGuide.TEXT }
            ),
            FishTool(
                name = TOOL_PLUGIN_READ,
                description = "读一个已装插件的源码：默认只给 manifest，part=html 才给页面。" +
                    "只在要改它已有的具体实现时用；造新插件看 plugin.guide 就够了。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "id",
                                JSONObject().put("type", "string").put("description", "插件 id")
                            )
                            .put(
                                "part",
                                JSONObject()
                                    .put("type", "string")
                                    .put("enum", JSONArray().put("manifest").put("html").put("all"))
                                    .put("description", "manifest（默认）| html | all")
                            )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    when (args.optString("part", "manifest").trim()) {
                        "html" -> installer.readHtml(id) ?: "没装这个插件，或者它的页面文件不在。"
                        "all" -> installer.readSource(id) ?: "没装这个插件，或者它的页面文件不在。"
                        else -> installer.readManifest(id) ?: "没装这个插件。"
                    }
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_CREATE,
                description = "造一个新插件并立刻装进工作区。参数是 manifest（JSON 字符串）和 html（完整单文件页面）。" +
                    "没看过规范就先调 plugin.guide，一次写全，写完可以 plugin.inspect 看数字。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "manifest",
                                JSONObject().put("type", "string")
                                    .put("description", "manifest 的 JSON 字符串")
                            )
                            .put(
                                "html",
                                JSONObject().put("type", "string")
                                    .put("description", "单文件 HTML/CSS/JS 全文")
                            )
                    )
                    .put("required", JSONArray().put("manifest").put("html")),
                executor = { args -> installFromArgs(args, forceId = null) }
            ),
            FishTool(
                name = TOOL_PLUGIN_UPDATE,
                description = "改一个已装插件：传新的 manifest；只改槽位/入口/能力时不用传 html，" +
                    "会自动沿用原页面。版本号没变会自动进位，旧版本留在本机供还原。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string"))
                            .put("manifest", JSONObject().put("type", "string"))
                            .put(
                                "html",
                                JSONObject().put("type", "string")
                                    .put("description", "可选；不传就沿用当前页面")
                            )
                    )
                    .put("required", JSONArray().put("id").put("manifest")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    installFromArgs(args, forceId = id)
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_REMOVE,
                description = "删掉一个插件。只清插件自己的目录、私有数据、槽位、工具和它设的提醒；宿主表里的数据留着。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "id",
                            JSONObject().put("type", "string").put("description", "插件 id")
                        )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    when (val result = installer.delete(id)) {
                        is PluginInstaller.Result.Ok -> "删掉了，入口已经消失。数据还在。"
                        is PluginInstaller.Result.Err -> "没删成：${result.message}"
                    }
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_RESTORE,
                description = "把插件还原到上一次安装前的版本。改坏了、页面空白、工具返回 null 时先用它救回来。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "id",
                            JSONObject().put("type", "string").put("description", "插件 id")
                        )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    when (val result = installer.restorePrevious(id)) {
                        is PluginInstaller.Result.Ok -> "还原好了：${result.pluginId} v${result.version}"
                        is PluginInstaller.Result.Err -> "没还原成：${result.message}"
                    }
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_INSPECT,
                description = "布局自检：按 360/393/430dp 两套数据（示例/空态）离屏渲染，只报数字（横向溢出、点击区过小）。不是门禁。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "id",
                            JSONObject().put("type", "string").put("description", "插件 id")
                        )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    inspector.inspect(id)
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_SKILL,
                description = "读内置的可视化 skill：不同数据该用哪种图（趋势/占比/日历/倒数日/正数日…）、" +
                    "布局与配色硬规则、反例清单。**造或改插件页面之前先读它**，读完再动手，" +
                    "不要凭感觉写一堆列表卡片。",
                parameters = emptySchema(),
                executor = {
                    val text = registry.readSkill("plugin-viz")
                    text ?: "没有找到这份 skill（可用的：${registry.skills().joinToString()}）"
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_DEMO,
                description = "装一个内置演示插件（写好的一整套：manifest + 页面），装完就能用、也能当参考改。" +
                    "现在有：com.mobius.calorie（拍照算卡路里）、com.mobius.cycle（经期记录与预测）。" +
                    "用户说「要个算卡路里的 / 经期的」可以直接装，不用从零写。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "演示插件 id，例如 com.mobius.calorie")
                        )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要演示插件 id，可用的：${registry.demoCases().joinToString()}"
                    when (val result = installer.installDemo(id)) {
                        is PluginInstaller.Result.Ok ->
                            "装好了：${result.pluginId} v${result.version}。它的工具现在可以用了。"

                        is PluginInstaller.Result.Err -> "没装成：${result.message}"
                    }
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_PROPOSE,
                description = "向用户提一个插件提案：告诉对方「我发现你可能需要 X，要我造吗」。" +
                    "**只有对方确认之后才能 plugin.create** —— 不要不打招呼就造。" +
                    "id 用反向域名（如 com.mobius.water），name 是中文名，reason 是你为什么觉得他需要，" +
                    "plan 是你打算做成什么样（一两句）。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id，反向域名"))
                            .put("name", JSONObject().put("type", "string").put("description", "中文名"))
                            .put("reason", JSONObject().put("type", "string").put("description", "为什么觉得他需要"))
                            .put("plan", JSONObject().put("type", "string").put("description", "打算做成什么样"))
                    )
                    .put("required", JSONArray().put("id").put("name").put("reason")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    val name = args.optString("name").trim()
                    val reason = args.optString("reason").trim()
                    val plan = args.optString("plan").trim()
                    if (id.isEmpty() || name.isEmpty() || reason.isEmpty()) {
                        return@FishTool "需要 id、name、reason"
                    }
                    if (registry.manifestOf(id) != null) {
                        return@FishTool "已经有这个插件了，直接用或 plugin.update。"
                    }
                    mailbox.postProposal(id, name, reason, plan)
                    "提案已经摆到聊天里了。等对方点「让它做」再 plugin.create；" +
                        "他没确认之前不要动手造。"
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_DATA,
                description = "直接读写插件声明的数据接口，不经过页面、也不用改插件代码。" +
                    "name 填 manifest 里 queries 或 tools 声明过的名字（例如 ledger.add / todo.add / ledger.summary）。" +
                    "日常记数据优先用它；要改插件的界面或逻辑再用 plugin.update。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id"))
                            .put("name", JSONObject().put("type", "string").put("description", "数据接口名，如 ledger.add"))
                            .put(
                                "params",
                                JSONObject().put("type", "object")
                                    .put("description", "接口参数，按 manifest 里的约定")
                            )
                    )
                    .put("required", JSONArray().put("id").put("name")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    val name = args.optString("name").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    if (name.isEmpty()) return@FishTool "需要接口名"

                    val manifest = registry.manifestOf(id)
                        ?: return@FishTool "没装这个插件：$id"

                    val declaredAsQuery = name in manifest.queries
                    val declaredAsTool = manifest.tools.any { it.name == name }
                    if (!declaredAsQuery && !declaredAsTool) {
                        return@FishTool "插件 $id 没声明接口 $name。可用的有：" +
                            (manifest.queries + manifest.tools.map { it.name }).joinToString(", ")
                    }

                    val params = args.optJSONObject("params") ?: JSONObject()
                    val direct = runCatching {
                        if (hostApi.isReadQuery(name)) {
                            hostApi.query(id, manifest, name, params)
                        } else {
                            hostApi.mutate(id, manifest, name, params)
                        }
                    }
                    if (direct.isSuccess) {
                        direct.getOrThrow()
                    } else {
                        // 插件自己的 tool 可能不是宿主白名单里的名字 ——
                        // 这种情况再交给它的页面处理器（和模型直接调插件工具同一条路）。
                        val pageEntry = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
                            ?: manifest.slots.firstOrNull { it.slot == "chat.action" }?.entry
                        if (pageEntry == null) {
                            "调用失败：${direct.exceptionOrNull()?.message}"
                        } else {
                            pool.callTool(id, pageEntry, name, params.toString())
                        }
                    }
                }
            )
        )

        return host + dynamicTools()
    }

    /**
     * L0 常驻（很短）；命中插件相关关键词时再追加已装插件详情。
     *
     * 规范与模板不再塞在这里 —— 它们由 [TOOL_PLUGIN_GUIDE] 一次交付，
     * 否则同一套说法在提示词里出现三遍，模型反而不知道该听谁的。
     */
    suspend fun contextFor(userPrompt: String): String {
        val rows = registry.manifests()
        val l0 = buildString {
            if (rows.isEmpty()) {
                append("工作区现在没有插件。")
            } else {
                append("工作区有 ${rows.size} 个插件：")
                append(rows.joinToString("、") { "${it.name}(${it.id} v${it.version})" })
                append("。它们声明的工具已经直接给你用；日常读写也可以走 plugin.data。")
            }
            append("要造/改插件：先 plugin.guide 拿规范和模板，再 plugin.create / plugin.update 一次交付；")
            append("提案必须对应当前用户请求，不要把其它查询中发现的需求混进这一轮。")
        }

        if (rows.isEmpty() || PLUGIN_KEYWORDS.none { userPrompt.contains(it) }) return l0

        return buildString {
            appendLine(l0)
            appendLine()
            appendLine("【已装插件】")
            rows.forEach { manifest ->
                val slots = manifest.slots.joinToString(",") { it.slot }
                val tools = manifest.tools.joinToString(",") { it.name }.ifBlank { "无" }
                appendLine("- ${manifest.id} v${manifest.version}｜槽位：$slots｜工具：$tools｜能力：${manifest.capabilities.joinToString(",")}")
            }
            appendLine("- 改入口摘要、能力或槽位：plugin.update 只传 manifest，不传 html 会沿用原页面。")
            appendLine("- 数据在插件私有集合里时，入口用 summaryFrom 声明式聚合（宿主直接算，不经过页面）；")
            appendLine("  查数据用 plugin.data，例如 plugin.data(id,\"storage.list\",{\"collection\":\"weights\"})。")
            append("- 只改页面某处再读 part=html；改整页就重写完整的一份，不要回写截断过的副本。")
        }
    }

    /** 这次调用是不是纯查询 —— 用来判断 agent 是不是只在原地打转 */
    fun isReadOnlyCall(name: String, args: JSONObject): Boolean = when (name) {
        TOOL_PLUGIN_LIST, TOOL_PLUGIN_GUIDE, TOOL_PLUGIN_READ, TOOL_PLUGIN_INSPECT,
        TOOL_PLUGIN_SKILL -> true

        TOOL_PLUGIN_DATA -> hostApi.isReadQuery(args.optString("name").trim())
        else -> false
    }

    // ── 内部 ──

    private suspend fun listText(): String {
        val rows = registry.manifests()
        if (rows.isEmpty()) return "工作区还没有插件。"
        return rows.joinToString("\n") { manifest ->
            val tools = manifest.tools.joinToString(",") { it.name }.ifBlank { "无" }
            "${manifest.id} v${manifest.version}｜${manifest.name}｜${manifest.description}｜工具：$tools"
        }
    }

    private suspend fun installFromArgs(args: JSONObject, forceId: String?): String {
        val manifestText = textOf(args.opt("manifest"))
        if (manifestText.isEmpty()) return "manifest 是空的"

        // 只改 manifest（入口/能力/槽位）时不要求重发整页 HTML：
        // 直接沿用磁盘上的原页面，省 token 也更不容易改坏页面
        val html = textOf(args.opt("html")).ifEmpty {
            if (forceId == null) return "html 是空的"
            registry.pageHtml(forceId, "ui/index.html")
                ?: return "找不到原页面，改这个插件要一起带上 html"
        }

        var manifestJson = manifestText
        if (forceId != null) {
            val parsed = PluginManifests.parse(manifestJson)
                ?: return "manifest 不是合法 JSON"
            if (parsed.id != forceId) return "manifest 里的 id 和要改的插件对不上"
            val installed = registry.manifestOf(forceId)
            if (installed != null && parsed.version == installed.version) {
                manifestJson = bumpVersion(manifestText)
            }
        }

        return when (val result = installer.install(manifestJson, html)) {
            is PluginInstaller.Result.Ok -> {
                val warning = manifestWarnings(manifestJson)
                "装好了：${result.pluginId} v${result.version}。工作区入口已更新。" +
                    if (warning.isBlank()) {
                        "建议再跑一次 plugin.inspect 看数字。"
                    } else {
                        "\n⚠ $warning"
                    }
            }

            is PluginInstaller.Result.Err -> "没装成：${result.message}"
        }
    }

    /**
     * 装完自查 manifest 里最容易「看起来对、其实不生效」的字段
     *
     * 入口摘要有两条路（summaryFrom 声明式 / summaryQuery 查询式），
     * 两条都没写，工作区入口就会静默退化成静态 description。
     * 把这条以可执行的建议回给模型，它能在同一轮里自己改好。
     */
    private fun manifestWarnings(manifestJson: String): String {
        val manifest = PluginManifests.parse(manifestJson) ?: return ""
        val entry = manifest.slots.firstOrNull { it.slot == "workspace.entry" } ?: return ""
        val query = entry.summaryQuery
        val source = entry.summaryFrom

        if (query == null && source == null) {
            val hint = manifest.queries.firstOrNull { it.endsWith(".summary") }
            return if (hint != null) {
                "入口没写摘要来源，工作区只会显示静态说明；加 \"summaryQuery\":\"$hint\" 再 update 一次即可。"
            } else {
                "入口没写摘要来源，工作区只会显示静态说明；数据在插件私有集合里就用 " +
                    "\"summaryFrom\":{\"collection\":\"…\",\"field\":\"…\",\"sortBy\":\"…\"}，否则加 summaryQuery。"
            }
        }

        if (query != null &&
            manifest.queries.none { it == query } &&
            manifest.tools.none { it.name == query }
        ) {
            return "summaryQuery 里的 $query 没有在 queries 或 tools 里声明，入口拿不到数据；补上声明再 update。"
        }

        if (source != null && "storage" !in manifest.capabilities) {
            return "summaryFrom 要读插件私有集合，但 capabilities 没有 storage；补上再 update。"
        }

        return ""
    }

    private fun textOf(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is JSONObject, is JSONArray -> value.toString()
        else -> value.toString().trim()
    }

    private fun bumpVersion(manifestJson: String): String = runCatching {
        val root = JSONObject(manifestJson)
        val parts = root.optString("version").split(".")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = (parts.getOrNull(2)?.toIntOrNull() ?: 0) + 1
        root.put("version", "$major.$minor.$patch").toString()
    }.getOrDefault(manifestJson)

    private suspend fun dynamicTools(): List<FishTool> {
        val result = mutableListOf<FishTool>()
        val usedNames = mutableSetOf(
            TOOL_PLUGIN_LIST, TOOL_PLUGIN_GUIDE, TOOL_PLUGIN_READ, TOOL_PLUGIN_CREATE,
            TOOL_PLUGIN_UPDATE, TOOL_PLUGIN_REMOVE, TOOL_PLUGIN_RESTORE,
            TOOL_PLUGIN_INSPECT, TOOL_PLUGIN_DATA, TOOL_PLUGIN_SKILL,
            TOOL_PLUGIN_DEMO, TOOL_PLUGIN_PROPOSE
        )

        registry.rows().forEach { row ->
            val manifest = PluginManifests.parse(row.manifestJson) ?: return@forEach
            val page = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
                ?: manifest.slots.firstOrNull { it.slot == "chat.action" }?.entry
                ?: return@forEach

            manifest.tools.forEach { spec ->
                if (spec.name.isBlank() || !usedNames.add(spec.name)) return@forEach
                result += FishTool(
                    name = spec.name,
                    description = "${spec.description}（来自插件 ${manifest.name}）",
                    parameters = runCatching { JSONObject(spec.parametersJson) }
                        .getOrDefault(emptySchema()),
                    executor = { args ->
                        pool.callTool(
                            pluginId = manifest.id,
                            pageEntry = page,
                            toolName = spec.name,
                            argsJson = args.toString()
                        )
                    }
                )
            }
        }
        return result
    }
}
