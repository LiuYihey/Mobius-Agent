package com.mobius.agent.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * OpenAI 兼容 LLM 客户端
 *
 * 用 [HttpURLConnection] 手写而非引入 Retrofit/OkHttp：
 * 请求形态固定（POST + JSON + SSE 流式），依赖越少 APK 越小、离线构建更稳。
 *
 * 支持两种模式：
 * - [chatStreamWithTools]：SSE 流式 + 工具调用，用于对话页的打字机效果
 * - [chatOnce] / [chatOnceWithTools]：一次性返回完整文本，用于主动行为等不需要打字的场景
 */
object LlmClient {

    /** 非流式请求的读超时：卡住的连接不能把整条链路挂到天亮 */
    private const val NON_STREAM_READ_TIMEOUT_MS = 120_000

    /** 流式请求两次读之间的上限：推理模型会边想边停，但不能无限期不吐字 */
    private const val STREAM_IDLE_TIMEOUT_MS = 180_000

    private const val TAG = "LlmClient"

    /** 上一次打日志的工具清单（清单不变就不重复打） */
    private var lastLoggedTools: String? = null

    /** DeepSeek 服务端联网搜索工具类型名（服务端自己执行，客户端不落地成工具调用） */
    private const val DEEPSEEK_WEB_SEARCH_TYPE = "deepseek_web_search"

    /**
     * 当前配置是否支持 DeepSeek 服务端联网搜索
     *
     * 只有 DeepSeek 官方 API（api.deepseek.com）的 deepseek-flash 模型支持；
     * 中转站 / 其它模型 / 其它厂商一律不加，避免请求里带未知工具类型直接 400。
     */
    internal fun supportsDeepSeekWebSearch(config: AiConfig): Boolean {
        val host = runCatching { java.net.URI(config.baseUrl.trim()).host }
            .getOrNull()
            ?.lowercase()
        if (host != "api.deepseek.com") return false
        return config.model.trim().lowercase().startsWith("deepseek-flash")
    }

    /** 服务端工具调用（如 deepseek_web_search）不应进入本地工具执行链 */
    private fun isServerSideToolCall(type: String, name: String): Boolean {
        val t = type.trim().lowercase()
        val n = name.trim().lowercase()
        return t == DEEPSEEK_WEB_SEARCH_TYPE || t == "deepseek_read_url" ||
            n == DEEPSEEK_WEB_SEARCH_TYPE || n == "deepseek_read_url"
    }

    /**
     * 在途 HTTP 连接及其所属协程 Job。
     *
     * Java 阻塞式 socket read 不会因为协程 cancel 立刻返回；仅靠 Job 完成回调 disconnect
     * 在部分 HttpURLConnection/SSL 栈上也可能晚于取消信号。停止用户轮时由 MailboxRunner
     * 按根 Job 主动断开对应连接，避免信箱任务长时间留在 LEASED。
     */
    private val activeConnections = ConcurrentHashMap<HttpURLConnection, Job>()

    /** 断开归属于 [rootJob] 协程树的在途 LLM 连接；不影响其他串行任务。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cancelRequestsForJob(rootJob: Job) {
        activeConnections.forEach { (connection, requestJob) ->
            var job: Job? = requestJob
            while (job != null) {
                if (job === rootJob) {
                    android.util.Log.i(TAG, "按停止信号断开在途 LLM 连接")
                    runCatching { connection.disconnect() }
                        .onFailure { android.util.Log.w(TAG, "断开 LLM 连接失败: ${it.message}") }
                    break
                }
                job = job.parent
            }
        }
    }

    /**
     * 取消息 / 增量里的 content 文本
     *
     * JSON 里的 `null` 会被 org.json 的 `optString` 转成**字符串 "null"**：
     * DeepSeek 的流式在工具调用分片里就发 `"content": null`，
     * 直接拼进正文，用户看到的就是「null加上了，今天的待办…」。
     * 所以统一走这里，null 一律当空串。
     */
    internal fun contentOf(obj: JSONObject?): String {
        if (obj == null || obj.isNull("content")) return ""
        return obj.optString("content")
    }

    /** 思考模式的推理增量（reasoning_content 与 content 同级，工具轮里也可能是 null） */
    internal fun reasoningOf(obj: JSONObject?): String {
        if (obj == null || obj.isNull("reasoning_content")) return ""
        return obj.optString("reasoning_content")
    }

    /**
     * 一次性对话（非流式）
     *
     * 读超时 120 秒：卡住的连接不能让调用方无限等下去。
     */
    suspend fun chatOnce(
        config: AiConfig,
        messages: List<LlmMessage>
    ): String = withContext(Dispatchers.IO) {
        val connection = openCancellableConnection(config, NON_STREAM_READ_TIMEOUT_MS)
        try {
            connection.outputStream.use { out ->
                out.write(buildRequestBody(config, messages, stream = false).toByteArray())
                out.flush()
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                val errorBody = connection.errorStream?.let { readAll(it) }.orEmpty()
                throw AiException("HTTP $status: ${errorBody.take(300)}")
            }

            val text = readAll(connection.inputStream)
            // 非流式响应：choices[0].message.content
            return@withContext runCatching {
                val json = JSONObject(text)
                val choices = json.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    contentOf(choices.getJSONObject(0).optJSONObject("message"))
                } else {
                    ""
                }
            }.getOrElse { throw AiException("响应解析失败: ${it.message}") }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 流式对话 + 工具调用
     *
     * 为什么要有这个版本：
     * 聊天页要的是**打字机效果**（边收边显示），
     * 但大肥鱼还得能自己查事实、自己定状态词 —— 这需要 tools。
     * [chatOnceWithTools] 不流式，所以这里把两件事合起来：
     * 流式收正文，同时把 tool_calls 分片攒起来。
     *
     * SSE 里 tool_calls 是**分片**的：第一个分片带 id/name，
     * 后面几个分片只带 arguments 的片段，按 `index` 归位。
     *
     * @return 若是纯文本回复返回 [StreamTurn.Text]；若是工具调用返回 [StreamTurn.ToolCalls]
     */
    suspend fun chatStreamWithTools(
        config: AiConfig,
        messages: List<LlmMessage>,
        tools: List<FishTool>,
        onChunk: (String) -> Unit
    ): StreamTurn = withContext(Dispatchers.IO) {
        val connection = openCancellableConnection(config, STREAM_IDLE_TIMEOUT_MS)
        try {
            connection.outputStream.use { out ->
                out.write(
                    buildRequestBody(config, messages, stream = true, tools = tools).toByteArray()
                )
                out.flush()
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                val errorBody = connection.errorStream?.let { readAll(it) }.orEmpty()
                android.util.Log.e(
                    "LlmClient",
                    "stream HTTP $status msgs=${messages.size} tools=${tools.size} body=${errorBody.take(500)}"
                )
                throw AiException("HTTP $status: ${errorBody.take(300)}")
            }

            val builder = StringBuilder()
            val reasoning = StringBuilder()
            var detailsBuffer = ""
            // index -> (id, name, argsBuilder)
            val toolAcc = LinkedHashMap<Int, Triple<String, String, StringBuilder>>()
            var sawDone = false
            var finishReason: String? = null

            val reader = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") {
                    sawDone = true
                    break
                }
                if (payload.isEmpty()) continue

                val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                // 部分端点会用 200 + SSE error 载荷报错，不能当成正常空回复
                val error = json.optJSONObject("error")
                if (error != null) {
                    val message = error.optString("message").ifEmpty { error.toString() }
                    throw AiException("流式错误: ${message.take(300)}")
                }
                val choices = json.optJSONArray("choices") ?: continue
                if (choices.length() == 0) continue
                val choice = choices.getJSONObject(0)
                if (!choice.isNull("finish_reason")) {
                    choice.optString("finish_reason").takeIf { it.isNotEmpty() }?.let {
                        finishReason = it
                    }
                }
                val delta = choice.optJSONObject("delta") ?: continue

                // 推理增量：不进气泡，但必须攒起来回传（不回传会 400 / 打断思考）
                val reasoningDelta = reasoningOf(delta)
                if (reasoningDelta.isNotEmpty()) {
                    reasoning.append(reasoningDelta)
                } else {
                    // 有些端点（MiniMax reasoning_details）按「到目前为止的完整文本」推送，
                    // 用 detailsBuffer 取新增部分，避免重复累积
                    val detailText = reasoningDetailsText(delta)
                    if (detailText.isNotEmpty()) {
                        val added = if (detailText.length > detailsBuffer.length &&
                            detailText.startsWith(detailsBuffer)
                        ) detailText.substring(detailsBuffer.length) else detailText
                        if (added.isNotEmpty()) {
                            reasoning.append(added)
                            detailsBuffer = detailText
                        }
                    }
                }

                // 正文增量（content 可能是 null，见 contentOf）
                contentOf(delta).takeIf { it.isNotEmpty() }?.let {
                    builder.append(it)
                    onChunk(it)
                }

                // 工具调用分片
                val calls = delta.optJSONArray("tool_calls") ?: continue
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i)
                    val index = c.optInt("index", i)
                    val existing = toolAcc[index]
                    val id = c.optString("id").ifEmpty { existing?.first ?: "" }
                    val fn = c.optJSONObject("function")
                    val name = fn?.optString("name")?.ifEmpty { existing?.second } ?: existing?.second ?: ""
                    // 服务端内置工具（deepseek_web_search）由服务端执行，不能当成本地工具调用
                    if (isServerSideToolCall(c.optString("type"), name)) continue
                    val argsFragment = fn?.optString("arguments").orEmpty()
                    val argsBuilder = existing?.third ?: StringBuilder()
                    argsBuilder.append(argsFragment)
                    toolAcc[index] = Triple(id, name, argsBuilder)
                }
            }

            // 既没有 [DONE] 也没有 finish_reason：连接被中途掐断，半截文本不能当完整回复落库
            if (!sawDone && finishReason == null) {
                throw AiException("流式响应提前中断", retryable = true)
            }
            // 长度截断时工具调用参数不完整，执行半截工具比直接报错更危险
            if (finishReason == "length" && toolAcc.isNotEmpty()) {
                throw AiException("工具调用被长度限制截断", retryable = false)
            }

            if (toolAcc.isNotEmpty()) {
                val parsed = toolAcc.map { (_, acc) ->
                    val args = runCatching { JSONObject(acc.third.toString()) }
                        .getOrElse { JSONObject() }
                    // 模型回的是上线名（todo_add），换回真实工具名（todo.add）再交给上层执行
                    ToolCall(
                        id = acc.first,
                        name = FishToolkit.realToolName(acc.second, tools),
                        arguments = args
                    )
                }
                return@withContext if (parsed.isNotEmpty()) {
                    StreamTurn.ToolCalls(parsed, builder.toString(), reasoning.toString())
                } else {
                    StreamTurn.Text(builder.toString(), reasoning.toString())
                }
            }
            StreamTurn.Text(builder.toString(), reasoning.toString())
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 带工具的一次对话（非流式）
     *
     * 模型要么回一段文本（[LlmTurn.Text]），
     * 要么回若干个 tool_calls（[LlmTurn.ToolCalls]）——
     * 调用方执行完工具后，把结果塞回 messages 再调一轮。
     */
    suspend fun chatOnceWithTools(
        config: AiConfig,
        messages: List<LlmMessage>,
        tools: List<FishTool>
    ): LlmTurn = withContext(Dispatchers.IO) {
        val connection = openCancellableConnection(config, NON_STREAM_READ_TIMEOUT_MS)
        try {
            connection.outputStream.use { out ->
                out.write(
                    buildRequestBody(config, messages, stream = false, tools = tools).toByteArray()
                )
                out.flush()
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                val errorBody = connection.errorStream?.let { readAll(it) }.orEmpty()
                throw AiException("HTTP $status: ${errorBody.take(300)}")
            }

            val text = readAll(connection.inputStream)
            return@withContext runCatching {
                val json = JSONObject(text)
                json.optJSONObject("error")?.let { error ->
                    val message = error.optString("message").ifEmpty { error.toString() }
                    throw AiException("接口错误: ${message.take(300)}")
                }
                val choices = json.optJSONArray("choices")
                    ?: return@runCatching LlmTurn.Text("")
                val message = choices.getJSONObject(0).optJSONObject("message")
                    ?: return@runCatching LlmTurn.Text("")
                val messageReasoning = reasoningOf(message).ifEmpty { reasoningDetailsText(message) }

                val calls = message.optJSONArray("tool_calls")
                if (calls != null && calls.length() > 0) {
                    val parsed = buildList {
                        for (i in 0 until calls.length()) {
                            val c = calls.getJSONObject(i)
                            val fn = c.optJSONObject("function") ?: continue
                            if (isServerSideToolCall(c.optString("type"), fn.optString("name"))) continue
                            val argsText = fn.optString("arguments")
                            val args = runCatching { JSONObject(argsText) }.getOrElse { JSONObject() }
                            add(
                                ToolCall(
                                    id = c.optString("id"),
                                    // 同流式：上线名换回真实工具名
                                    name = FishToolkit.realToolName(fn.optString("name"), tools),
                                    arguments = args
                                )
                            )
                        }
                    }
                    if (parsed.isNotEmpty()) {
                        LlmTurn.ToolCalls(parsed, messageReasoning)
                    } else {
                        LlmTurn.Text(contentOf(message), messageReasoning)
                    }
                } else {
                    LlmTurn.Text(contentOf(message), messageReasoning)
                }
            }.getOrElse {
                if (it is AiException) throw it
                throw AiException("响应解析失败: ${it.message}")
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 打开连接并把它绑定到当前协程：用户点停止后，cancel 不一定能立刻打断阻塞中的
     * HttpURLConnection 读；在 Job 完成时主动 disconnect，可让 socket 读马上抛异常。
     */
    private suspend fun openCancellableConnection(
        config: AiConfig,
        readTimeoutMs: Int
    ): HttpURLConnection {
        val connection = openConnection(config, readTimeoutMs)
        val requestJob = currentCoroutineContext()[Job]
        if (requestJob != null) {
            activeConnections[connection] = requestJob
            requestJob.invokeOnCompletion { cause ->
                activeConnections.remove(connection)
                android.util.Log.i(TAG, "请求 Job 结束，关闭连接 cause=${cause?.javaClass?.simpleName}")
                runCatching { connection.disconnect() }
            }
        }
        return connection
    }

    private fun openConnection(config: AiConfig, readTimeoutMs: Int): HttpURLConnection {
        val url = URL(config.chatEndpoint)
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            // 两次读之间的最大间隔：流式给 STREAM_IDLE_TIMEOUT_MS（推理模型会边想边停，
            // 但真卡死不能没有上限 —— 信箱只有这一个消费者，永久阻塞会把所有主动消息停摆）。
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            setRequestProperty("Accept", "application/json, text/event-stream")
        }
    }

    internal fun buildRequestBody(
        config: AiConfig,
        messages: List<LlmMessage>,
        stream: Boolean,
        tools: List<FishTool> = emptyList()
    ): String {
        val messagesArray = JSONArray()
        messages.forEach { msg ->
            val obj = JSONObject().put("role", msg.role)
            if (msg.role == "assistant" && !msg.toolCalls.isNullOrEmpty()) {
                // assistant 回传工具调用：必须带 tool_calls 数组，
                // 否则下一条 tool 消息找不到对应的 id（MiniMax 报 2013）
                obj.put("content", msg.content)
                val calls = JSONArray()
                msg.toolCalls.forEach { call ->
                    calls.put(
                        JSONObject()
                            .put("id", call.id)
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    // 回传历史里的工具调用也得上线名（按去重后的那张表）：
                                    // 接口按同一套规则校验
                                    .put(
                                        "name",
                                        FishToolkit.wireNames(tools)[call.name]
                                            ?: FishToolkit.wireToolName(call.name)
                                    )
                                    .put("arguments", call.arguments.toString())
                            )
                    )
                }
                obj.put("tool_calls", calls)
            } else if (msg.role == "tool") {
                // tool 消息必须带 tool_call_id，指向它回应的那次调用
                obj.put("tool_call_id", msg.toolCallId.orEmpty())
                obj.put("content", msg.content)
            } else if (msg.imageBase64 != null) {
                // 多模态：content 是 parts 数组，而不是字符串。
                // 顺序固定「先文字后图」—— 模型先读到问题，再看图。
                val parts = JSONArray()
                if (msg.content.isNotBlank()) {
                    parts.put(
                        JSONObject().put("type", "text").put("text", msg.content)
                    )
                }
                parts.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject().put(
                                "url",
                                "data:${msg.imageMime};base64,${msg.imageBase64}"
                            )
                        )
                )
                obj.put("content", parts)
            } else {
                obj.put("content", msg.content)
            }
            // 思考模式的推理内容回传：DeepSeek 带 tools 的后续请求不回传直接 400；
            // MiniMax 不回传会打断 Interleaved Thinking，模型性能明显下降。
            // 只对声明了思考协议的 provider 发，其它 OpenAI 兼容端点收到未知字段可能 400。
            if (msg.role == "assistant") {
                when (reasoningProfile(config)) {
                    // DeepSeek 要求历史里的每条 assistant 都带 reasoning_content（没有就空串），
                    // 缺字段会直接 400，跨轮思维链也会断
                    ReasoningProfile.DEEPSEEK ->
                        obj.put("reasoning_content", msg.reasoningContent.orEmpty())
                    ReasoningProfile.MINIMAX ->
                        if (!msg.reasoningContent.isNullOrBlank()) {
                            obj.put("reasoning_content", msg.reasoningContent)
                        }
                    ReasoningProfile.NONE -> Unit
                }
            }
            messagesArray.put(obj)
        }
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", messagesArray)
            .put("stream", stream)

        // 不传 token 上限：模型自己决定写多长。
        // 之前每条链路各塞一个「够用就行」的数字（64 / 4096 / 16384），
        // 写插件这种大活儿就是被这些数字掐断的。

        // 思考字段按 provider 的协议形态声明；思考恒开，不提供关闭。
        // 思考模式下 temperature 不生效，所以请求里不再发送温度。
        when (reasoningProfile(config)) {
            ReasoningProfile.DEEPSEEK ->
                body.put("thinking", JSONObject().put("type", "enabled"))

            ReasoningProfile.MINIMAX ->
                body.put("reasoning_split", true)

            ReasoningProfile.NONE -> Unit
        }

        // 工具清单。非空才传 —— 有些 provider 不接受空 tools 数组。
        if (tools.isNotEmpty()) {
            val schema = FishToolkit.toJsonSchema(tools)
            // DeepSeek 官方 API + deepseek-flash：附带服务端联网搜索工具，模型自己决定何时搜
            val webSearch = supportsDeepSeekWebSearch(config)
            if (webSearch) {
                schema.put(JSONObject().put("type", DEEPSEEK_WEB_SEARCH_TYPE))
            }
            // 清单变了才打一次：接口因为 schema 不合规回 400 时，靠这几条日志一眼定位。
            // logcat 单行放不下整份清单（约 4KB 上限），所以按工具逐条打。
            val text = schema.toString()
            if (text != lastLoggedTools) {
                lastLoggedTools = text
                android.util.Log.d("LlmClient", "tools=${schema.length()} webSearch=$webSearch")
                for (i in 0 until schema.length()) {
                    android.util.Log.d("LlmClient", "tool[$i]=${schema.getJSONObject(i)}")
                }
            }
            body.put("tools", schema)
            // 服务端内置工具不能出现在 tool_choice 里，带联网搜索时不显式指定（默认 auto 行为)
            if (!webSearch) body.put("tool_choice", "auto")
        }

        return body.toString()
    }

    /**
     * 当前配置该用哪套思考协议
     *
     * 先按地址 / 模型名识别（覆盖自定义与中转地址），识别不出再回落到 preset 声明。
     * 上层永远只处理统一的 reasoningContent，字段差异全在这里映射。
     */
    internal fun reasoningProfile(config: AiConfig): ReasoningProfile {
        val base = config.baseUrl.lowercase()
        val model = config.model.lowercase()
        if (base.contains("deepseek") || model.contains("deepseek")) return ReasoningProfile.DEEPSEEK
        if (base.contains("minimax") || model.contains("minimax")) return ReasoningProfile.MINIMAX
        return config.provider.reasoning
    }

    /**
     * reasoning_details 里的文本
     *
     * MiniMax 开启 reasoning_split 后可能把思考放到这个数组里；它的 text 是
     * 「到目前为止的完整文本」，流式解析要取增量。
     */
    internal fun reasoningDetailsText(obj: JSONObject?): String {
        val arr = obj?.optJSONArray("reasoning_details") ?: return ""
        return buildString {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val text = item.optString("text")
                if (text.isNotEmpty()) append(text)
            }
        }
    }

    private fun readAll(stream: java.io.InputStream): String {
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

/**
 * 流式对话的结果
 *
 * 与非流式的 [LlmTurn] 同构，只是工具调用是从 SSE 分片里攒出来的。
 */
sealed interface StreamTurn {
    /** 模型回了一段正文 */
    data class Text(
        val content: String,
        /** 思考模式的推理内容；带 tools 的后续请求必须原样回传 */
        val reasoningContent: String = ""
    ) : StreamTurn

    /** 模型要调工具 */
    data class ToolCalls(
        val calls: List<ToolCall>,
        /** 与同一轮 tool_calls 一起返回的正文；首轮可能已经是一句自然回应。 */
        val content: String = "",
        /** 同一轮的推理内容，回传时必须带上 */
        val reasoningContent: String = ""
    ) : StreamTurn
}

/**
 * 一条对话消息
 *
 * 为什么要专门建个类型，不能用 `Pair<String, String>`：
 * OpenAI 兼容协议的**工具回传**有两个硬要求，
 * 光靠「角色 + 文本」表达不了 ——
 *
 * 1. 模型回了 tool_calls 之后，下一条 assistant 消息必须**原样带上**
 *    那个 `tool_calls` 数组（含 id、name、arguments）。
 * 2. 每条 tool 消息必须带 `tool_call_id`，
 *    指向它回应的是哪一次调用。
 *
 * 不带这两个字段，MiniMax 会直接 400：
 * `invalid params, tool result's tool id() not found (2013)`。
 *
 * @param role system / user / assistant / tool
 * @param content 正文
 * @param toolCalls assistant 消息里回传给模型的工具调用（其它角色为 null）
 * @param toolCallId tool 消息对应的调用 id
 * @param imageBase64 随消息一起发给模型的图片（base64，不含 data: 前缀）。
 *   非空时 content 会变成 OpenAI 兼容的 content-parts 数组。
 * @param imageMime 图片 MIME，如 image/jpeg
 */
data class LlmMessage(
    val role: String,
    val content: String,
    val toolCalls: List<ToolCall>? = null,
    val toolCallId: String? = null,
    val imageBase64: String? = null,
    val imageMime: String = "image/jpeg",
    /**
     * 思考模式的推理内容
     *
     * DeepSeek 思考模式（默认开启）在**带 tools 的请求**里要求：后续每一次请求都要把
     * 上一轮 assistant 的 `reasoning_content` 原样回传，不回传直接 400。
     * 不带 tools 的请求回传了也会被忽略，所以统一带上最省心。
     */
    val reasoningContent: String? = null
)

/**
 * AI 调用异常
 *
 * @param retryable 失败载荷是否适合在错误条上给「重试」。
 * 「信还在后台跑、回复稍后会落库」这类超时不能给重试 —— 重试会让同一句话重复入库。
 */
class AiException(
    message: String,
    val retryable: Boolean = true
) : Exception(message)
