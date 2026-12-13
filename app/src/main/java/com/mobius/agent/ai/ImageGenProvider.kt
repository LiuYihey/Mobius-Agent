package com.mobius.agent.ai

/**
 * 生图厂商预设
 *
 * 与聊天厂商（[AiProvider]）是**两套独立的清单** —— 用户可能聊天用一家、生图用另一家。
 *
 * 预设只留真正会被读到的三样：id、地址、默认模型（外加生图路径）。
 * 协议由 [ImageGenClient] 按地址 / 模型自己判，不挂在预设上。
 *
 * @param id 唯一 id，持久化用
 * @param baseUrl 接口根地址（不含生图路径）
 * @param defaultModel 建议的默认模型
 * @param imagePath 生图路径（相对 baseUrl）
 */
data class ImageGenProvider(
    /** 唯一 id，持久化用 */
    val id: String,
    /** 接口根地址（不含生图路径） */
    val baseUrl: String,
    /** 建议的默认模型 */
    val defaultModel: String,
    /** 生图路径（相对 baseUrl） */
    val imagePath: String = "/images/edits"
)

/**
 * 参考图的传递方式
 *
 * 两种协议长得不一样，必须在客户端层区分 —— 否则参考图根本送不进去，
 * 角色一致性就断了。
 *
 * - [JSON_BASE64]：请求体是 JSON，参考图以 data URI 塞在 `images[].image_url`。
 *   MiniMax 走这个。
 * - [MULTIPART]：请求体是 multipart/form-data，参考图作为文件流上传。
 *   OpenAI 原生 `images.edit` 走这个。
 */
enum class ImageGenReferenceMode {
    /** JSON + base64 data URI（MiniMax） */
    JSON_BASE64,

    /** multipart/form-data 文件上传（OpenAI 原生） */
    MULTIPART
}

/**
 * 内置生图厂商清单
 */
object ImageGenProviders {

    const val CUSTOM_ID = "custom"

    /** MiniMax —— H3-Image */
    private val MINIMAX = ImageGenProvider(
        id = "minimax",
        baseUrl = "https://api.minimax.cn/v1",
        defaultModel = "MiniMax-H3-Image"
    )

    /** OpenAI 原生 —— 兼容 /v1/images/edits */
    private val OPENAI = ImageGenProvider(
        id = "openai",
        baseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-image-1"
    )

    /**
     * 自定义 —— 设置页唯一写入的 id。
     *
     * 协议不再由预设决定，[ImageGenClient] 会按地址 / 模型自动选 JSON 或 multipart，
     * 所以用户只需要填 Base URL、Key、模型名。
     */
    val CUSTOM = ImageGenProvider(
        id = CUSTOM_ID,
        baseUrl = "",
        defaultModel = ""
    )

    /** 旧预设 + 自定义，保留旧 id 让已保存的配置还能读出来 */
    val ALL: List<ImageGenProvider> = listOf(MINIMAX, OPENAI, CUSTOM)

    /** 按 id 取预设，取不到就回落到自定义 */
    fun byId(id: String?): ImageGenProvider =
        ALL.firstOrNull { it.id == id } ?: CUSTOM

    /**
     * 归一化持久化的 providerId：旧的 minimax / openai 也能读，
     * 未知 id 一律落到 "custom"，不会崩。
     */
    fun normalizeId(id: String?): String =
        if (id != null && ALL.any { it.id == id }) id else CUSTOM_ID
}
