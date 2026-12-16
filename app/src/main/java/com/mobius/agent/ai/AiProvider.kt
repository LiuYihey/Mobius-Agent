package com.mobius.agent.ai

/**
 * AI 服务商预设
 *
 * 大肥鱼不绑定任何一家厂商：所有走 OpenAI 兼容协议（`POST {base}{path}` + `Authorization: Bearer`）
 * 的服务都能接。用户在「设置 → 大肥鱼 AI」里选一个厂商填密钥即可，也可以选「自定义」手填地址。
 *
 * 为什么要预设而不是让用户抄地址：
 * - 各家 baseUrl 的路径前缀差别很大（有的要 /v1，有的要 /compatible-mode/v1，有的要 /api/paas/v4），
 *   抄错一个字符就是 404，用户很难自己排查。
 * - 部分厂商的 chat 路径不叫 /chat/completions（MiniMax 是 /text/chatcompletion_v2），
 *   这类差异无法靠"把地址粘对"解决。
 */
/**
 * 思考模式（reasoning）的 provider 协议形态
 *
 * 所有 provider 都走 OpenAI 兼容 `/chat/completions`，差别只在「怎么声明思考」、
 * 「思考内容回在哪个字段」以及「要不要回传给后续请求」。字段映射全部收在
 * [LlmClient] 边界，上层只认统一的 [LlmMessage.reasoningContent]。
 *
 * - [NONE]：不发思考字段，也不回传推理内容（其它 OpenAI 兼容端点对未知字段可能 400）
 * - [DEEPSEEK]：请求 `thinking: {"type": "enabled"}`；响应 `reasoning_content`；
 *   带 tools 的后续请求必须原样回传上一轮的 `reasoning_content`，不回传直接 400
 * - [MINIMAX]：请求 `reasoning_split: true` 把思考拆到 `reasoning_content`；
 *   多轮工具调用必须保留完整 assistant 响应（含 reasoning_content），
 *   否则 Interleaved Thinking 被打断，模型性能明显下降
 */
enum class ReasoningProfile {
    NONE,
    DEEPSEEK,
    MINIMAX
}

data class AiProvider(
    /** 唯一 id，持久化用 */
    val id: String,
    /** 接口根地址（不含 chat 路径） */
    val baseUrl: String,
    /** chat 路径（相对 baseUrl） */
    val chatPath: String = "/chat/completions",
    /** 建议的默认模型 */
    val defaultModel: String,
    /** 思考模式的协议形态（见 [ReasoningProfile]） */
    val reasoning: ReasoningProfile = ReasoningProfile.NONE,
    /** 是否需要 API Key（本地 Ollama 可留空） */
    val requiresKey: Boolean = true
)

/**
 * 内置厂商清单
 */
object AiProviders {

    const val CUSTOM_ID = "custom"

    /** DeepSeek 官方 */
    val DEEPSEEK = AiProvider(
        id = "deepseek",
        baseUrl = "https://api.deepseek.com",
        defaultModel = "deepseek-flash",
        reasoning = ReasoningProfile.DEEPSEEK
    )

    /** 月之暗面 Kimi */
    val MOONSHOT = AiProvider(
        id = "moonshot",
        baseUrl = "https://api.moonshot.cn/v1",
        defaultModel = "kimi-k2-turbo-preview"
    )

    /** 阿里通义千问（DashScope 兼容模式） */
    val QWEN = AiProvider(
        id = "qwen",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-plus"
    )

    /** 智谱 GLM */
    val ZHIPU = AiProvider(
        id = "zhipu",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash"
    )

    /** MiniMax（国际站，旧路径） */
    val MINIMAX = AiProvider(
        id = "minimax",
        baseUrl = "https://api.minimaxi.com/v1",
        chatPath = "/text/chatcompletion_v2",
        defaultModel = "MiniMax-M2",
        reasoning = ReasoningProfile.MINIMAX
    )

    /**
     * MiniMax 国内站（api.minimax.cn）
     *
     * 2026-11-18 用户给的配置：
     *   BASE_URL=https://api.minimax.cn/v1
     *   MODEL=MiniMax-M3.1-Flash
     *
     * 国内站的 `.cn` 域名走的是**标准 OpenAI 兼容路径** `/chat/completions`，
     * 跟国际站那个 `/text/chatcompletion_v2` 不是一回事 —— 所以单开一个预设，
     * 不能改老的（老用户还指着那个路径用）。
     *
     * 注意：key **不入库**。这里只放域名和模型名，
     * key 由用户在 App 设置页填，存进 SecureKeyStore 加密的 SharedPreferences。
     */
    val MINIMAX_CN = AiProvider(
        id = "minimax-cn",
        baseUrl = "https://api.minimax.cn/v1",
        defaultModel = "MiniMax-M3.1-Flash",
        reasoning = ReasoningProfile.MINIMAX
    )

    /** 腾讯混元 */
    val HUNYUAN = AiProvider(
        id = "hunyuan",
        baseUrl = "https://api.hunyuan.cloud.tencent.com/v1",
        defaultModel = "hunyuan-turbos-latest"
    )

    /** 字节豆包（火山方舟） */
    val DOUBAO = AiProvider(
        id = "doubao",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-1-5-pro-32k"
    )

    /** 百度千帆 */
    val QIANFAN = AiProvider(
        id = "qianfan",
        baseUrl = "https://qianfan.baidubce.com/v2",
        defaultModel = "ernie-4.5-turbo-128k"
    )

    /** 讯飞星火 */
    val SPARK = AiProvider(
        id = "spark",
        baseUrl = "https://spark-api-open.xf-yun.com/v1",
        defaultModel = "spark-max"
    )

    /** 硅基流动（聚合站，DeepSeek/Qwen 都有，便宜） */
    val SILICONFLOW = AiProvider(
        id = "siliconflow",
        baseUrl = "https://api.siliconflow.cn/v1",
        defaultModel = "deepseek-ai/DeepSeek-V3"
    )

    /** OpenAI 官方 */
    val OPENAI = AiProvider(
        id = "openai",
        baseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini"
    )

    /** Groq 高速推理 */
    val GROQ = AiProvider(
        id = "groq",
        baseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "llama-3.3-70b-versatile"
    )

    /** 本地 Ollama（离线，不联网） */
    val OLLAMA = AiProvider(
        id = "ollama",
        baseUrl = "http://10.0.2.2:11434/v1",
        defaultModel = "qwen3:8b",
        requiresKey = false
    )

    /** 自定义 —— 设置页唯一的对用户可见的预设（页面上不再列厂商，只让用户填地址） */
    val CUSTOM = AiProvider(
        id = CUSTOM_ID,
        baseUrl = "",
        defaultModel = "",
        requiresKey = true
    )

    /** 全部预设，按常见程度排序 */
    val ALL: List<AiProvider> = listOf(
        DEEPSEEK,
        MOONSHOT,
        QWEN,
        ZHIPU,
        MINIMAX,
        MINIMAX_CN,
        SILICONFLOW,
        DOUBAO,
        HUNYUAN,
        QIANFAN,
        SPARK,
        OPENAI,
        GROQ,
        OLLAMA,
        CUSTOM
    )

    /** 按 id 取预设 */
    fun byId(id: String?): AiProvider =
        ALL.firstOrNull { it.id == id } ?: CUSTOM
}
