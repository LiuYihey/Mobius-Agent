package com.mobius.agent.ai

import com.mobius.agent.plugin.PluginDraftStore
import com.mobius.agent.plugin.PluginDraftTester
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
 * 1. **宿主工具** `plugin.*`：看、读规范、读 skill、写草稿、测试、推送、自检
 * 2. **插件工具**：每个已装插件在 manifest 里声明的工具，交给它自己的页面执行
 *
 * 装一个插件，agent 就多出几个工具 —— 这是「工作区是活的」的关键。
 *
 * 造插件：**草稿 → 测试 → 推送**。
 * 改已装插件：**读说明书 → 开更新会话（完整代码进草稿）→ 落盘 → 测试 → 推送 → 汇报**。
 * 没有「一次把整页源码塞进一个调用」的入口 —— 那条路是插件一直造不出来的根因。
 */
@Singleton
class PluginAgentTools @Inject constructor(
    private val registry: PluginRegistry,
    private val installer: PluginInstaller,
    private val pool: PluginWebViewPool,
    private val inspector: PluginInspector,
    private val hostApi: PluginHostApi,
    private val mailbox: Mailbox,
    private val draftStore: PluginDraftStore,
    private val draftTester: PluginDraftTester,
    private val toolRecipes: AgentToolRecipes
) {

    companion object {
        const val TOOL_PLUGIN_LIST = "plugin.list"
        const val TOOL_PLUGIN_GUIDE = "plugin.guide"
        const val TOOL_PLUGIN_REMOVE = "plugin.remove"
        const val TOOL_PLUGIN_RESTORE = "plugin.restore"
        const val TOOL_PLUGIN_INSPECT = "plugin.inspect"

        /** 直接调用插件声明的数据接口（读写），不用改插件代码 */
        const val TOOL_PLUGIN_DATA = "plugin.data"

        /** 看宿主资源目录：有哪些资源、操作、参数、能力与副作用钩子 */
        const val TOOL_HOST_DESCRIBE = "host.describe"

        /** agent 自造工具配方：用宿主资源操作组合成新工具，立刻生效 */
        const val TOOL_TOOL_RECIPE_CREATE = "tool.recipe.create"
        const val TOOL_TOOL_RECIPE_LIST = "tool.recipe.list"
        const val TOOL_TOOL_RECIPE_REMOVE = "tool.recipe.remove"

        /** 读内置的可视化 skill（造/改插件前先读） */
        const val TOOL_PLUGIN_SKILL = "plugin.skill"

        /** 装一个内置演示插件（卡路里、经期） */
        const val TOOL_PLUGIN_DEMO = "plugin.demo"

        /** 向用户提一个插件提案（用户确认后才可以造） */
        const val TOOL_PLUGIN_PROPOSE = "plugin.propose"

        /** 改已装插件：说明书 + 更新会话 */
        const val TOOL_UPDATE_SKILL = "plugin.update.skill"
        const val TOOL_PLUGIN_UPDATE = "plugin.update"

        /** 草稿工具前缀：落盘 / 查看 / 改 / 测试 / 推送 / 扔掉 */
        const val DRAFT_TOOL_PREFIX = "plugin.draft."
        const val TOOL_DRAFT_WRITE = "plugin.draft.write"
        const val TOOL_DRAFT_READ = "plugin.draft.read"
        const val TOOL_DRAFT_EDIT = "plugin.draft.edit"
        const val TOOL_DRAFT_LIST = "plugin.draft.list"
        const val TOOL_DRAFT_TEST = "plugin.draft.test"
        const val TOOL_DRAFT_PUBLISH = "plugin.draft.publish"
        const val TOOL_DRAFT_DISCARD = "plugin.draft.discard"

        /** 动手写插件的那一组工具：首轮不给，只有用户确认后的后台 loop 才有 */
        fun isBuildTool(name: String): Boolean =
            name.startsWith(DRAFT_TOOL_PREFIX) ||
                name == TOOL_PLUGIN_UPDATE ||
                name == TOOL_UPDATE_SKILL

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
     *
     * @param session 这一轮造/改插件的会话状态；首轮没有动手工具，传 null 即可
     */
    suspend fun tools(
        session: PluginBuildSession? = null,
        /** 本轮对话所在会话；提案卡片要落回这里，不能落到用户中途切过去的会话 */
        conversationId: Long = 0L
    ): List<FishTool> {
        val host = listOf(
            FishTool(
                name = TOOL_PLUGIN_LIST,
                description = "看工作区里装了哪些插件：id、版本、说明、声明的工具。改插件先从这里拿到 id。",
                parameters = emptySchema(),
                executor = { listText() }
            ),
            FishTool(
                name = TOOL_PLUGIN_GUIDE,
                description = "拿插件开发规范和最小模板（一次拿全）：manifest 骨架、页面协议、宿主数据接口。" +
                    "要造/改插件先读它，再读 plugin.skill。",
                parameters = emptySchema(),
                executor = { PluginGuide.TEXT }
            ),
            FishTool(
                name = TOOL_PLUGIN_SKILL,
                description = "读内置的可视化 skill：不同数据该用哪种图（趋势/占比/日历/倒数日/正数日…）、" +
                    "布局与配色硬规则、反例清单。**造或改插件页面之前先读它**，读完再动手。",
                parameters = emptySchema(),
                executor = {
                    session?.skillsRead?.add(PluginUpdateGate.SKILL_VIZ)
                    registry.readSkill(PluginUpdateGate.SKILL_VIZ)
                        ?: "没有找到这份 skill（可用的：${registry.skills().joinToString()}）"
                }
            ),
            FishTool(
                name = TOOL_UPDATE_SKILL,
                description = "读「改插件」的说明书：改一个已装插件要按哪几步走。" +
                    "没读它，plugin.update 不会把插件代码给你。",
                parameters = emptySchema(),
                executor = {
                    session?.skillsRead?.add(PluginUpdateGate.SKILL_UPDATE)
                    registry.readSkill(PluginUpdateGate.SKILL_UPDATE)
                        ?: "没有找到这份 skill（可用的：${registry.skills().joinToString()}）"
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_UPDATE,
                description = "打开更新会话：把一个**已装插件**的完整代码（manifest + 页面）读进草稿。" +
                    "只有这条路能读到已装插件的完整代码；读完再用 plugin.draft.* 看结构、改、测、推。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "id",
                            JSONObject().put("type", "string").put("description", "已装插件的 id，plugin.list 里看")
                        )
                    )
                    .put("required", JSONArray().put("id")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    val installed = registry.manifestOf(id) != null
                    val skillRead = session?.skillsRead?.contains(PluginUpdateGate.SKILL_UPDATE) == true
                    PluginUpdateGate.updateBlocker(skillRead, installed)?.let { return@FishTool it }
                    val result = draftStore.loadInstalled(id)
                    session?.updateSessions?.add(id)
                    session?.touchedDrafts?.add(id)
                    result
                }
            ),
            FishTool(
                name = TOOL_DRAFT_WRITE,
                description = "把内容落盘到草稿。part 填 manifest 或 html；" +
                    "append=true 追加到末尾，长页面可以分几次写完。" +
                    "写 manifest 时会顺手告诉你校验过没有。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id"))
                            .put(
                                "part",
                                JSONObject().put("type", "string")
                                    .put("enum", JSONArray().put("manifest").put("html"))
                                    .put("description", "写哪一部分")
                            )
                            .put("content", JSONObject().put("type", "string").put("description", "这一段内容"))
                            .put(
                                "append",
                                JSONObject().put("type", "boolean")
                                    .put("description", "true = 追加到末尾；不填 = 整份覆盖")
                            )
                    )
                    .put("required", JSONArray().put("id").put("part").put("content")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    sessionGuard(id, session)?.let { return@FishTool it }
                    skillGuard(session)?.let { return@FishTool it }
                    val result = draftStore.write(
                        id = id,
                        part = args.optString("part").trim(),
                        content = args.optString("content"),
                        append = args.optBoolean("append", false)
                    )
                    session?.touchedDrafts?.add(id)
                    result
                }
            ),
            FishTool(
                name = TOOL_DRAFT_READ,
                description = "查看草稿里已经落盘的内容。不给 offset / length 就是整份；" +
                    "想只看一段就填字符区间。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id"))
                            .put(
                                "part",
                                JSONObject().put("type", "string")
                                    .put("enum", JSONArray().put("manifest").put("html"))
                                    .put("description", "看哪一部分")
                            )
                            .put("offset", JSONObject().put("type", "integer").put("description", "从第几个字符开始"))
                            .put("length", JSONObject().put("type", "integer").put("description", "看多少字符"))
                    )
                    .put("required", JSONArray().put("id").put("part")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    sessionGuard(id, session)?.let { return@FishTool it }
                    draftStore.read(
                        id = id,
                        part = args.optString("part").trim(),
                        offset = args.optInt("offset", 0),
                        length = args.optInt("length", 0)
                    )
                }
            ),
            FishTool(
                name = TOOL_DRAFT_EDIT,
                description = "改草稿里的一段：把 find 换成 replace。find 要和现在写的内容一字不差，" +
                    "先 plugin.draft.read 看清楚再改；命中多处时给更长的上下文，或传 all=true。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id"))
                            .put(
                                "part",
                                JSONObject().put("type", "string")
                                    .put("enum", JSONArray().put("manifest").put("html"))
                                    .put("description", "改哪一部分")
                            )
                            .put("find", JSONObject().put("type", "string").put("description", "要被换掉的那段原文"))
                            .put("replace", JSONObject().put("type", "string").put("description", "换成什么"))
                            .put(
                                "all",
                                JSONObject().put("type", "boolean")
                                    .put("description", "true = 所有命中都换；不填只换第一处")
                            )
                    )
                    .put("required", JSONArray().put("id").put("part").put("find").put("replace")),
                executor = { args ->
                    val id = args.optString("id").trim()
                    if (id.isEmpty()) return@FishTool "需要插件 id"
                    sessionGuard(id, session)?.let { return@FishTool it }
                    skillGuard(session)?.let { return@FishTool it }
                    val result = draftStore.edit(
                        id = id,
                        part = args.optString("part").trim(),
                        find = args.optString("find"),
                        replace = args.optString("replace"),
                        all = args.optBoolean("all", false)
                    )
                    session?.touchedDrafts?.add(id)
                    result
                }
            ),
            FishTool(
                name = TOOL_DRAFT_LIST,
                description = "看草稿区里有哪些草稿、各写了多少、测过没有。",
                parameters = emptySchema(),
                executor = { draftStore.list() }
            ),
            FishTool(
                name = TOOL_DRAFT_TEST,
                description = "跑草稿测试：manifest 校验、页面协议、离屏渲染、工具试跑、接口声明核对。" +
                    "推送之前必须先过这一关；改完草稿要重新测。",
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
                    sessionGuard(id, session)?.let { return@FishTool it }
                    val snapshot = draftStore.snapshot(id)
                        ?: return@FishTool "草稿不完整：manifest 和 html 都要写好才能测。"
                    val result = draftTester.test(id, snapshot.manifestJson, snapshot.html)
                    draftStore.saveTest(id, draftStore.fingerprint(id), result.passed, result.report)
                    session?.touchedDrafts?.add(id)
                    result.report
                }
            ),
            FishTool(
                name = TOOL_DRAFT_PUBLISH,
                description = "把测过的草稿推送进工作区（装上或更新）。" +
                    "草稿在测试之后又改过、或者上次测试没过，都会拒绝 —— 先改好再 plugin.draft.test。",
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
                    sessionGuard(id, session)?.let { return@FishTool it }
                    val result = publishDraft(id, session)
                    session?.touchedDrafts?.add(id)
                    result
                }
            ),
            FishTool(
                name = TOOL_DRAFT_DISCARD,
                description = "把草稿扔掉：改到一半不想改了，就用它收场，然后汇报。",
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
                    val result = draftStore.discard(id)
                    session?.touchedDrafts?.remove(id)
                    session?.updateSessions?.remove(id)
                    result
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
                description = "布局自检（已装插件）：按 360/393/430dp 两套数据（示例/空态）离屏渲染，只报数字（横向溢出、点击区过小）。不是门禁。",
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
                name = TOOL_PLUGIN_DEMO,
                description = "装一个内置演示插件（写好的一整套：manifest + 页面），装完就能用。" +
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
                    "**只有对方确认之后才能动手写** —— 不要不打招呼就造。" +
                    "id 用反向域名（如 com.mobius.water）；要改已装插件就填它现有的 id。" +
                    "name 是中文名，reason 是你为什么觉得他需要，plan 是你打算做成什么样（一两句）。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id，反向域名"))
                            .put("name", JSONObject().put("type", "string").put("description", "中文名，4 字以内"))
                            .put(
                                "reason",
                                JSONObject().put("type", "string")
                                    .put("description", "为什么觉得他需要，一句话，不超过 20 字")
                            )
                            .put(
                                "plan",
                                JSONObject().put("type", "string")
                                    .put("description", "打算做成什么样，一句话，不超过 30 字")
                            )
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
                    // 改已装插件也走提案：id 已存在时这张卡就是「改它」的确认卡
                    mailbox.postProposal(id, name, reason, plan, conversationId)
                    "提案卡片已经摆到聊天里了，**不要再调用一次 plugin.propose**。" +
                        "现在用一句话告诉对方点「让它做」就行；他没确认之前不要动手造。"
                }
            ),
            FishTool(
                name = TOOL_PLUGIN_DATA,
                description = "直接读写插件的数据接口，不经过页面、也不用改插件代码。" +
                    "name 填宿主数据接口（如 todo.listToday / todo.update / todo.remove / ledger.update / weight.update / storage.put）" +
                    "或插件 manifest 里声明的页面工具（如 xxx.add）。" +
                    "**宿主认识的接口只要插件 capabilities 允许就能直接用，不受 manifest tools 清单限制**；" +
                    "日常记数据 / 改数据优先用它；要改插件的界面或逻辑再开草稿。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("id", JSONObject().put("type", "string").put("description", "插件 id"))
                            .put("name", JSONObject().put("type", "string").put("description", "数据接口名，如 todo.update / ledger.add"))
                            .put(
                                "params",
                                JSONObject().put("type", "object")
                                    .put("description", "接口参数，按接口约定")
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
                    val isRead = hostApi.isReadQuery(name)
                    // 权限边界是 capabilities：宿主认识的接口只要能力允许就能用，
                    // 不再要求 manifest 预先逐条列出 actions。
                    val capability = if (isRead) hostApi.readCapabilityOf(name) else hostApi.writeCapabilityOf(name)
                    val capabilityAllowed = capability != null && capability in manifest.capabilities
                    if (!declaredAsQuery && !declaredAsTool && !capabilityAllowed) {
                        return@FishTool "插件 $id 没有声明接口 $name，能力里也不允许调用它。可用的有：" +
                            (manifest.queries + manifest.tools.map { it.name }).joinToString(", ")
                    }

                    val params = args.optJSONObject("params") ?: JSONObject()
                    val direct = runCatching {
                        if (isRead) {
                            hostApi.queryForAgent(id, manifest, name, params)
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
                        if (pageEntry == null) {
                            "调用失败：${direct.exceptionOrNull()?.message}"
                        } else {
                            pool.callTool(id, pageEntry, name, params.toString())
                        }
                    }
                }
            ),
            FishTool(
                name = TOOL_HOST_DESCRIBE,
                description = "看宿主资源目录：每个资源（events 提醒 / todo / ledger / weight / day / cycle）支持哪些读写接口、" +
                    "参数、需要的能力和自动副作用。现有工具缺少某个动作（比如想改/删提醒但工具表里没有对应接口）时，" +
                    "先读它，再用 tool.recipe.create 自造一个工具配方，不需要改 App。",
                parameters = emptySchema(),
                executor = { HostResourceCatalog.describe() }
            ),
            FishTool(
                name = TOOL_TOOL_RECIPE_CREATE,
                description = "用声明式配方造一个新工具（立刻出现在你的工具表里，下一轮就能调用，不需要改 App）。" +
                    "先 host.describe 看可用 op。recipe 格式：{\"steps\":[{\"op\":\"events.update\",\"args\":{\"id\":\"\$id\",\"title\":\"\$title\"}}]}，" +
                    "args 里 \"\$参数名\" 取调用参数（没传就跳过该字段），其它值是字面量；steps 可以多步按顺序执行。" +
                    "参数 schema 放进 parameters；工具名带点命名空间（如 reminder.edit），上线时会变下划线，不能和已有工具撞名。" +
                    "只允许宿主资源目录里的 op（prefs / storage 是插件私有数据，不能做成独立配方）。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "name",
                                JSONObject().put("type", "string")
                                    .put("description", "工具名，如 reminder.edit / reminder.cancel")
                            )
                            .put(
                                "description",
                                JSONObject().put("type", "string")
                                    .put("description", "给模型看的工具说明：什么时候用、参数含义、返回什么")
                            )
                            .put(
                                "parameters",
                                JSONObject().put("type", "object")
                                    .put("description", "参数 JSON Schema（type=object，含 properties / required）")
                            )
                            .put(
                                "recipe",
                                JSONObject().put("type", "object")
                                    .put(
                                        "description",
                                        "配方：{\"steps\":[{\"op\":\"events.update\",\"args\":{\"id\":\"\$id\"}}]}"
                                    )
                            )
                    )
                    .put("required", JSONArray().put("name").put("description").put("recipe")),
                executor = { args ->
                    val name = args.optString("name").trim()
                    if (name.isEmpty()) return@FishTool "需要工具名 name"
                    recipeNameBlocker(name)?.let { return@FishTool it }
                    val description = args.optString("description").trim()
                    val parameters = args.optJSONObject("parameters") ?: args.optString("parameters")
                    val recipe = args.optJSONObject("recipe") ?: args.optString("recipe")
                    toolRecipes.create(name, description, parameters, recipe)
                }
            ),
            FishTool(
                name = TOOL_TOOL_RECIPE_LIST,
                description = "看已经自造了哪些工具配方（名字、说明、调用的宿主接口）。",
                parameters = emptySchema(),
                executor = { toolRecipes.list() }
            ),
            FishTool(
                name = TOOL_TOOL_RECIPE_REMOVE,
                description = "删掉一个自造的工具配方（不删用户数据）。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "name",
                            JSONObject().put("type", "string").put("description", "要删的工具名")
                        )
                    )
                    .put("required", JSONArray().put("name")),
                executor = { args ->
                    val name = args.optString("name").trim()
                    if (name.isEmpty()) return@FishTool "需要工具名 name"
                    toolRecipes.remove(name)
                }
            )
        )

        return host + dynamicTools() + toolRecipes.tools()
    }

    /**
     * L0 常驻（很短）；命中插件相关关键词时再追加已装插件详情。
     *
     * 规范与模板不塞在这里 —— 它们由 [TOOL_PLUGIN_GUIDE] / [TOOL_PLUGIN_SKILL] 交付，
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
                append("。它们声明的工具已经直接给你用；日常读写也可以走 plugin.data —— 宿主数据接口只要插件能力允许就能调，不受 manifest 动作清单限制。")
            }
            append("要造或改插件：这一轮只能用 plugin.propose 提个提案（对方点「让它做」后才会在后台真正动手写；")
            append("后台会读 plugin.skill / plugin.guide / plugin.update.skill，走草稿 → 测试 → 推送，这一轮工具表里没有草稿工具）。")
            append("工具表缺某个动作时：先 host.describe 看宿主资源目录，再用 tool.recipe.create 造工具配方（steps 可串联多个宿主接口，立即可用，不用改 App）。")
            append("提案必须有充分依据：对方的明确请求，或你从上下文确认的真实需要。")
        }

        if (rows.isEmpty()) return l0

        // 用户这句话里直接点了某个插件的名字：只给那一个的详情，别让它在重名/近名的插件里猜
        val named = rows.filter { it.name.isNotBlank() && userPrompt.contains(it.name) }
        if (named.isEmpty() && PLUGIN_KEYWORDS.none { userPrompt.contains(it) }) return l0

        val detail = if (named.isNotEmpty()) named else rows
        return buildString {
            appendLine(l0)
            appendLine()
            appendLine("【已装插件】")
            detail.forEach { manifest ->
                val slots = manifest.slots.joinToString(",") { it.slot }
                val tools = manifest.tools.joinToString(",") { it.name }.ifBlank { "无" }
                appendLine("- ${manifest.id} v${manifest.version}｜槽位：$slots｜工具：$tools｜能力：${manifest.capabilities.joinToString(",")}")
            }
            appendLine("- 改已装插件同样先用 plugin.propose（id 填它现有的 id）；对方确认后后台再走更新流程。")
            appendLine("- 数据在插件私有集合里时，入口用 summaryFrom 声明式聚合（宿主直接算，不经过页面）；")
            append("  查数据用 plugin.data，例如 plugin.data(id,\"storage.list\",{\"collection\":\"weights\"})。")
        }
    }

    /** 这次调用是不是纯查询 —— 用来判断 agent 是不是只在原地打转 */
    fun isReadOnlyCall(name: String, args: JSONObject): Boolean = when (name) {
        TOOL_PLUGIN_LIST, TOOL_PLUGIN_GUIDE, TOOL_PLUGIN_INSPECT, TOOL_PLUGIN_SKILL,
        TOOL_UPDATE_SKILL, TOOL_DRAFT_READ, TOOL_DRAFT_LIST, TOOL_DRAFT_TEST,
        TOOL_HOST_DESCRIBE, TOOL_TOOL_RECIPE_LIST -> true

        TOOL_PLUGIN_DATA -> hostApi.isReadQuery(args.optString("name").trim())
        TOOL_TOOL_RECIPE_CREATE, TOOL_TOOL_RECIPE_REMOVE -> false
        else -> toolRecipes.isReadOnly(name)
    }

    /**
     * 自造工具名不能和已有工具撞上线名
     *
     * 模型侧工具名会把点换成下划线（reminder.edit → reminder_edit），
     * 所以 reminder.update 会和内置的 reminder_update 撞名 —— 当场拒绝并提示换名。
     */
    private suspend fun recipeNameBlocker(name: String): String? {
        val wire = FishToolkit.wireToolName(name)
        val existing = linkedMapOf<String, String>()
        FishToolkit.BUILTIN_TOOL_NAMES.forEach { existing[FishToolkit.wireToolName(it)] = it }
        listOf(
            TOOL_PLUGIN_LIST, TOOL_PLUGIN_GUIDE, TOOL_PLUGIN_REMOVE, TOOL_PLUGIN_RESTORE,
            TOOL_PLUGIN_INSPECT, TOOL_PLUGIN_DATA, TOOL_PLUGIN_SKILL, TOOL_PLUGIN_DEMO,
            TOOL_PLUGIN_PROPOSE, TOOL_UPDATE_SKILL, TOOL_PLUGIN_UPDATE, TOOL_DRAFT_WRITE,
            TOOL_DRAFT_READ, TOOL_DRAFT_EDIT, TOOL_DRAFT_LIST, TOOL_DRAFT_TEST,
            TOOL_DRAFT_PUBLISH, TOOL_DRAFT_DISCARD, TOOL_HOST_DESCRIBE,
            TOOL_TOOL_RECIPE_CREATE, TOOL_TOOL_RECIPE_LIST, TOOL_TOOL_RECIPE_REMOVE
        ).forEach { existing[FishToolkit.wireToolName(it)] = it }
        registry.rows().forEach { row ->
            PluginManifests.parse(row.manifestJson)?.tools?.forEach { spec ->
                if (spec.name.isNotBlank()) {
                    existing[FishToolkit.wireToolName(spec.name)] = spec.name
                }
            }
        }
        val clash = existing[wire] ?: return null
        return "工具名 $name 上线后会变成 $wire，和已有工具 $clash 撞名；换一个名字（例如把 update 换成 edit），不要和已有工具重复。"
    }

    /**
     * 汇报闸门：本次动过的草稿必须测过、推过才能汇报。
     *
     * @return null = 可以汇报；否则是一句拒绝原因（会回灌给模型，让它继续把活干完）
     */
    suspend fun reportBlocker(session: PluginBuildSession): String? {
        val pending = session.touchedDrafts
            .filter { draftStore.exists(it) }
            .map { PluginUpdateGate.PendingDraft(it, draftStore.lastTest(it), draftStore.fingerprint(it)) }
        return PluginUpdateGate.reportBlocker(pending)
    }

    // ── 内部 ──

    /** 动已装插件的草稿之前必须已经开了更新会话。 */
    private suspend fun sessionGuard(id: String, session: PluginBuildSession?): String? {
        val installed = registry.manifestOf(id) != null
        val updateOpen = session?.updateSessions?.contains(id) == true
        return PluginUpdateGate.sessionBlocker(installed, updateOpen)
    }

    /** 动手写之前必须先读过可视化 skill。 */
    private fun skillGuard(session: PluginBuildSession?): String? =
        PluginUpdateGate.skillBlocker(session?.skillsRead?.contains(PluginUpdateGate.SKILL_VIZ) == true)

    private suspend fun listText(): String {
        val rows = registry.manifests()
        if (rows.isEmpty()) return "工作区还没有插件。"
        return rows.joinToString("\n") { manifest ->
            val tools = manifest.tools.joinToString(",") { it.name }.ifBlank { "无" }
            "${manifest.id} v${manifest.version}｜${manifest.name}｜${manifest.description}｜工具：$tools"
        }
    }

    /** 推送草稿：必须测过、且测的就是现在这一版。 */
    private suspend fun publishDraft(id: String, session: PluginBuildSession?): String {
        val snapshot = draftStore.snapshot(id)
            ?: return "草稿不完整：manifest 和 html 都要写好才能推送。"
        val fingerprint = draftStore.fingerprint(id)
        val test = draftStore.lastTest(id)
        PluginDraftStore.publishBlocker(test, fingerprint)?.let { blocker ->
            return if (test != null && !test.passed && test.fingerprint == fingerprint) {
                "$blocker\n${test.report}"
            } else {
                blocker
            }
        }

        var manifestJson = snapshot.manifestJson
        val installed = registry.manifestOf(id)
        if (installed != null) {
            val parsed = PluginManifests.parse(manifestJson)
                ?: return "manifest 不是合法 JSON"
            if (parsed.id != id) return "manifest 里的 id 和草稿 id 对不上"
            if (parsed.version == installed.version) {
                manifestJson = PluginManifests.bumpVersion(manifestJson)
            }
        }

        return when (val result = installer.install(manifestJson, snapshot.html)) {
            is PluginInstaller.Result.Ok -> {
                draftStore.clear(id)
                session?.touchedDrafts?.remove(id)
                session?.updateSessions?.remove(id)
                val warning = manifestWarnings(manifestJson)
                "装好了：${result.pluginId} v${result.version}。工作区入口已更新。" +
                    if (warning.isBlank()) "" else "\n⚠ $warning"
            }

            is PluginInstaller.Result.Err -> "没装成：${result.message}"
        }
    }

    /**
     * 装完自查 manifest 里最容易「看起来对、其实不生效」的字段
     *
     * 入口摘要有两条路（summaryFrom 声明式 / summaryQuery 查询式），
     * 两条都没写，工作区入口就会静默退化成静态 description。
     */
    private fun manifestWarnings(manifestJson: String): String {
        val manifest = PluginManifests.parse(manifestJson) ?: return ""
        val entry = manifest.slots.firstOrNull { it.slot == "workspace.entry" } ?: return ""
        val query = entry.summaryQuery
        val source = entry.summaryFrom

        if (query == null && source == null) {
            val hint = manifest.queries.firstOrNull { it.endsWith(".summary") }
            return if (hint != null) {
                "入口没写摘要来源，工作区只会显示静态说明；加 \"summaryQuery\":\"$hint\" 再推一次即可。"
            } else {
                "入口没写摘要来源，工作区只会显示静态说明；数据在插件私有集合里就用 " +
                    "\"summaryFrom\":{\"collection\":\"…\",\"field\":\"…\",\"sortBy\":\"…\"}，否则加 summaryQuery。"
            }
        }

        if (query != null &&
            manifest.queries.none { it == query } &&
            manifest.tools.none { it.name == query }
        ) {
            return "summaryQuery 里的 $query 没有在 queries 或 tools 里声明，入口拿不到数据；补上声明再推。"
        }

        if (source != null && "storage" !in manifest.capabilities) {
            return "summaryFrom 要读插件私有集合，但 capabilities 没有 storage；补上再推。"
        }

        return ""
    }

    private suspend fun dynamicTools(): List<FishTool> {
        val result = mutableListOf<FishTool>()
        val usedNames = mutableSetOf(
            TOOL_PLUGIN_LIST, TOOL_PLUGIN_GUIDE, TOOL_PLUGIN_REMOVE, TOOL_PLUGIN_RESTORE,
            TOOL_PLUGIN_INSPECT, TOOL_PLUGIN_DATA, TOOL_PLUGIN_SKILL,
            TOOL_PLUGIN_DEMO, TOOL_PLUGIN_PROPOSE,
            TOOL_UPDATE_SKILL, TOOL_PLUGIN_UPDATE,
            TOOL_DRAFT_WRITE, TOOL_DRAFT_READ, TOOL_DRAFT_EDIT,
            TOOL_DRAFT_LIST, TOOL_DRAFT_TEST, TOOL_DRAFT_PUBLISH, TOOL_DRAFT_DISCARD
        )

        registry.rows().forEach { row ->
            val manifest = PluginManifests.parse(row.manifestJson) ?: return@forEach
            val page = manifest.slots.firstOrNull { it.slot == "workspace.page" }?.entry
                ?: return@forEach

            manifest.tools.forEach { spec ->
                if (spec.name.isBlank()) return@forEach
                // 撞名（跟宿主工具或别的插件撞）不能静默丢掉 —— 换个带插件前缀的名字并记一条警告，
                // 否则模型会以为那个工具能用，插件页里也照样显示它。
                val toolName = if (usedNames.add(spec.name)) {
                    spec.name
                } else {
                    val prefixed = "${manifest.id}.${spec.name}"
                    if (!usedNames.add(prefixed)) return@forEach
                    android.util.Log.w("PluginAgentTools", "插件 ${manifest.id} 的工具 ${spec.name} 撞名，改用 $prefixed")
                    prefixed
                }
                result += FishTool(
                    name = toolName,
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
