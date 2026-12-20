package com.mobius.agent.ai

import android.util.Log
import com.mobius.agent.data.local.dao.AgentToolDao
import com.mobius.agent.data.local.entity.AgentToolEntity
import com.mobius.agent.plugin.PluginHostApi
import com.mobius.agent.plugin.PluginManifest
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * agent 自造工具（声明式工具配方）
 *
 * 用户的要求：工具表里缺某个动作（例如提醒没有 update / delete 接口）时，
 * **agent 自己造出需要的接口**，不需要改 App 发版。
 *
 * 做法（方案 A）：
 * - 宿主把资源 × 完整 CRUD 暴露成可自省的目录（[HostResourceCatalog]）；
 * - agent 用 `tool.recipe.create` 写一份 JSON 配方（步骤 = 宿主 op + 参数映射）；
 * - 配方落 `agent_tools` 表，[tools] 每轮把它编成 [FishTool] 热注册进工具表；
 * - 执行时按配方逐步调用 [PluginHostApi]：capability 校验、参数校验、
 *   资源自带的副作用钩子（如改提醒后重排调度）全部照常生效。
 *
 * 这是「工具即数据」：不需要动态加载原生代码，安全、可审计、离线可用；
 * 带界面或复杂逻辑的工具仍走插件工厂（插件页面 JS 运行时）。
 */
@Singleton
class AgentToolRecipes @Inject constructor(
    private val dao: AgentToolDao,
    private val hostApi: PluginHostApi
) {

    companion object {
        private const val TAG = "AgentToolRecipes"
    }

    /** 最近一次加载的配方（给非 suspend 的 isReadOnly 用） */
    @Volatile
    private var cached: List<ToolRecipeSpec.ParsedRecipe> = emptyList()

    /** 当前全部配方工具（每轮现读，建完下一轮立刻可用） */
    suspend fun tools(): List<FishTool> {
        val recipes = loadRecipes()
        cached = recipes
        return recipes.map { recipe ->
            FishTool(
                name = recipe.name,
                description = recipe.description + "（agent 自造工具配方）",
                parameters = runCatching { JSONObject(recipe.parametersJson) }
                    .getOrDefault(JSONObject().put("type", "object").put("properties", JSONObject())),
                executor = { args ->
                    try {
                        execute(recipe, args)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "工具 ${recipe.name} 执行失败：${e.message}"
                    }
                }
            )
        }
    }

    /** 这个自造工具是不是纯只读（收敛检测用） */
    fun isReadOnly(name: String): Boolean =
        cached.firstOrNull { it.name == name }
            ?.let { recipe -> recipe.steps.all { HostResourceCatalog.isReadOp(it.op) } }
            ?: false

    /** 造一个新工具配方 */
    suspend fun create(
        name: String,
        description: String,
        parameters: Any?,
        recipe: Any?
    ): String {
        val parametersJson = when (parameters) {
            is JSONObject -> parameters.toString()
            is String -> parameters
            else -> ""
        }
        val recipeJson = when (recipe) {
            is JSONObject -> recipe.toString()
            is String -> recipe
            else -> ""
        }
        val parsed = try {
            ToolRecipeSpec.parse(name, description, parametersJson, recipeJson)
        } catch (e: IllegalArgumentException) {
            return "没造出来：${e.message}"
        }
        if (dao.getByName(parsed.name) != null) {
            return "已经有同名工具 ${parsed.name}；要改配方先 tool.recipe.remove 删掉再重建，或换个名字。"
        }
        val now = System.currentTimeMillis()
        dao.upsert(
            AgentToolEntity(
                name = parsed.name,
                description = parsed.description,
                parametersJson = parsed.parametersJson,
                recipeJson = ToolRecipeSpec.serializeSteps(parsed.steps),
                capabilities = parsed.capabilities.joinToString(","),
                createdAt = now,
                updatedAt = now
            )
        )
        refreshCache()
        return "造好了工具 ${parsed.name}：${parsed.description}（宿主接口：" +
            parsed.steps.joinToString(" → ") { it.op } +
            "；能力：${parsed.capabilities.joinToString(", ")}）。" +
            "它已经出现在你的工具表里，下一轮可以直接调用，不需要改 App。"
    }

    /** 看已有哪些自造工具 */
    suspend fun list(): String {
        val recipes = loadRecipes()
        cached = recipes
        if (recipes.isEmpty()) {
            return "还没有自造的工具配方。缺动作时先 host.describe 看宿主资源目录，再用 tool.recipe.create 造一个。"
        }
        return recipes.joinToString("\n") { recipe ->
            "- ${recipe.name}：${recipe.description}（${recipe.steps.joinToString(" → ") { it.op }}）"
        }
    }

    /** 删掉一个自造工具 */
    suspend fun remove(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "需要工具名"
        val removed = dao.deleteByName(trimmed)
        refreshCache()
        return if (removed > 0) "删掉了工具配方 $trimmed。" else "没有叫 $trimmed 的工具配方；先用 tool.recipe.list 看看。"
    }

    private suspend fun refreshCache() {
        cached = loadRecipes()
    }

    private suspend fun loadRecipes(): List<ToolRecipeSpec.ParsedRecipe> =
        dao.getAll().mapNotNull { entity ->
            runCatching {
                ToolRecipeSpec.parse(entity.name, entity.description, entity.parametersJson, entity.recipeJson)
            }.onFailure {
                Log.w(TAG, "跳过无效工具配方 ${entity.name}：${it.message}")
            }.getOrNull()
        }

    private suspend fun execute(recipe: ToolRecipeSpec.ParsedRecipe, callArgs: JSONObject): String {
        val manifest = PluginManifest(
            id = PluginHostApi.RECIPE_PLUGIN_ID,
            name = "agent 工具配方",
            version = "1.0.0",
            description = "agent 自造工具",
            slots = emptyList(),
            capabilities = recipe.capabilities,
            queries = emptySet(),
            tools = emptyList()
        )
        val results = mutableListOf<String>()
        recipe.steps.forEachIndexed { index, step ->
            val params = ToolRecipeSpec.resolveArgs(step, callArgs)
            val result = try {
                if (hostApi.isReadQuery(step.op)) {
                    hostApi.queryForAgent(PluginHostApi.RECIPE_PLUGIN_ID, manifest, step.op, params)
                } else {
                    hostApi.mutate(PluginHostApi.RECIPE_PLUGIN_ID, manifest, step.op, params)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException("第 ${index + 1} 步 ${step.op} 失败：${e.message}", e)
            }
            results += result
        }
        return if (results.size == 1) {
            results.first()
        } else {
            val array = JSONArray()
            results.forEach { raw ->
                array.put(runCatching { JSONObject(raw) }.getOrElse { raw })
            }
            JSONObject().put("ok", true).put("results", array).toString()
        }
    }
}

/**
 * 工具配方的解析、校验与参数映射（纯函数，方便单测）
 *
 * 配方格式：
 * ```json
 * {"steps":[{"op":"events.update","args":{"id":"$id","title":"$title","note":"$note"}}]}
 * ```
 * - `$参数名` 从工具调用参数里取值；调用时没传就跳过该字段（支持局部更新）
 * - 其它值是字面量
 * - 只允许 [HostResourceCatalog] 里列出的宿主 op；能力由 op 自动推导
 */
internal object ToolRecipeSpec {

    private const val MAX_NAME_LENGTH = 48
    private const val MAX_DESCRIPTION_LENGTH = 400
    private const val MAX_STEPS = 8
    private val NAME_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
    private val PARAM_REF_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val RESERVED_PREFIXES = listOf("plugin.", "host.", "tool.", "context.", "agent.")

    data class Step(val op: String, val args: JSONObject)

    data class ParsedRecipe(
        val name: String,
        val description: String,
        val parametersJson: String,
        val steps: List<Step>,
        val capabilities: Set<String>
    )

    fun parse(
        name: String,
        description: String,
        parametersJson: String,
        recipeJson: String
    ): ParsedRecipe {
        val toolName = name.trim()
        if (toolName.isEmpty()) fail("name 不能为空")
        if (toolName.length > MAX_NAME_LENGTH) fail("工具名太长（最多 $MAX_NAME_LENGTH 字）")
        if (!NAME_REGEX.matches(toolName)) {
            fail("工具名要用小写字母/数字/下划线并带点命名空间，例如 reminder.edit")
        }
        if (RESERVED_PREFIXES.any { toolName.startsWith(it) }) {
            fail("工具名不能以 ${RESERVED_PREFIXES.joinToString(" / ")} 开头（宿主保留前缀）")
        }

        val desc = description.trim()
        if (desc.isEmpty()) fail("description 不能为空")
        if (desc.length > MAX_DESCRIPTION_LENGTH) fail("description 太长（最多 $MAX_DESCRIPTION_LENGTH 字）")

        val schema = normalizeSchema(parametersJson)
        val propNames = schema.optJSONObject("properties")
            ?.keys()
            ?.asSequence()
            ?.toSet()
            .orEmpty()

        val root = parseObject(recipeJson, "recipe")
        val stepsArray = root.optJSONArray("steps") ?: fail("recipe 需要 steps 数组")
        if (stepsArray.length() == 0) fail("steps 不能为空")
        if (stepsArray.length() > MAX_STEPS) fail("steps 最多 $MAX_STEPS 步")

        val steps = mutableListOf<Step>()
        val capabilities = linkedSetOf<String>()
        for (index in 0 until stepsArray.length()) {
            val item = stepsArray.optJSONObject(index) ?: fail("steps[$index] 要是对象")
            val op = item.optString("op").trim()
            if (op.isEmpty()) fail("steps[$index] 需要 op")
            if (!HostResourceCatalog.isAllowedOp(op)) {
                fail(
                    "steps[$index] 的 op「$op」不在宿主资源目录里" +
                        "（先用 host.describe 看可用 op；prefs / storage 是插件私有数据，不能做成独立配方）"
                )
            }
            val args = item.optJSONObject("args") ?: JSONObject()
            val keys = args.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                when (val value = args.get(key)) {
                    is String -> if (value.startsWith("$")) {
                        val param = value.substring(1)
                        if (!PARAM_REF_REGEX.matches(param)) {
                            fail("steps[$index].args.$key 的参数引用「$value」不合法")
                        }
                        if (param !in propNames) {
                            fail("steps[$index].args.$key 引用了参数 $param，但 parameters.properties 里没有它")
                        }
                    }

                    is Number, is Boolean -> Unit
                    else -> fail("steps[$index].args.$key 只支持字面量（字符串/数字/布尔）或 \"\$参数名\"")
                }
            }
            steps += Step(op, args)
            HostResourceCatalog.opCapability(op)?.let { capabilities += it }
        }
        return ParsedRecipe(
            name = toolName,
            description = desc,
            parametersJson = schema.toString(),
            steps = steps,
            capabilities = capabilities
        )
    }

    /** 把配方步骤按调用参数映射成宿主接口的实际参数 */
    fun resolveArgs(step: Step, callArgs: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = step.args.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = step.args.get(key)
            if (value is String && value.startsWith("$")) {
                val param = value.substring(1)
                if (callArgs.has(param) && !callArgs.isNull(param)) {
                    out.put(key, callArgs.get(param))
                }
            } else {
                out.put(key, value)
            }
        }
        return out
    }

    fun serializeSteps(steps: List<Step>): String {
        val array = JSONArray()
        steps.forEach { step ->
            array.put(JSONObject().put("op", step.op).put("args", step.args))
        }
        return JSONObject().put("steps", array).toString()
    }

    private fun normalizeSchema(raw: String): JSONObject {
        val text = raw.trim()
        if (text.isEmpty()) {
            return JSONObject().put("type", "object").put("properties", JSONObject())
        }
        val schema = parseObject(text, "parameters")
        val type = schema.optString("type").trim()
        if (type.isNotEmpty() && type != "object") {
            fail("parameters 要是 type=object 的 JSON Schema")
        }
        schema.put("type", "object")
        if (schema.optJSONObject("properties") == null) {
            schema.put("properties", JSONObject())
        }
        if (schema.has("required") && schema.opt("required") !is JSONArray) {
            fail("parameters.required 要是字符串数组")
        }
        return schema
    }

    private fun parseObject(raw: String, what: String): JSONObject {
        val text = raw.trim()
        if (text.isEmpty()) fail("$what 不能为空")
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) fail("$what 不是合法 JSON 对象")
        return runCatching { JSONObject(text.substring(start, end + 1)) }
            .getOrElse { fail("$what 不是合法 JSON 对象") }
    }

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
}
