package com.mobius.agent.ai

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 生图客户端
 *
 * 干一件事：**带参考图**生成一张旅行相片。
 *
 * ## 为什么参考图是强制的
 *
 * 没有参考图，模型就不知道画的是谁 —— 每次旅行出来的它会变成另一个人。
 * 所以每次调用都必须带参考图（当前装扮的立绘），
 * 这是「生图加进日记本」这件事能不能成立的前提。
 *
 * ## 两种协议
 *
 * 参考图怎么带，两家不一样，必须在客户端层区分：
 * - MiniMax：请求体是 JSON，参考图是 base64 data URI 塞在 `images[].image_url`
 * - OpenAI 原生：请求体是 multipart/form-data，参考图作为文件流传
 *
 * 用户已经不需要选厂商：客户端按 baseUrl / 模型自动挑协议，
 * 请求形状不对（400 / 415 / 422）时自动换另一种再试一次。
 */
class ImageGenClient @javax.inject.Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) {

    /**
     * 生成一张图
     *
     * @param config 生图配置
     * @param prompt 生图提示词（决定拍什么、什么风格）
     * @param referenceImage 参考图字节（PNG / JPEG）；**给 null 就是不带参考图的纯文生图**
     * @param referenceMime 参考图 MIME，如 image/png
     * @param aspectRatio 画幅比例，如 "3:4" —— MiniMax 专用
     * @param area 清晰度档位，如 "1K" —— MiniMax 专用
     * @return 生成的图片字节
     */
    suspend fun generate(
        config: ImageGenConfig,
        prompt: String,
        referenceImage: ByteArray? = null,
        referenceMime: String = "image/png",
        aspectRatio: String = "3:4",
        area: String = "1K"
    ): ByteArray = withContext(Dispatchers.IO) {
        if (!config.isValid) {
            throw AiException("生图 API 未配置完整")
        }

        // 不带参考图 = 纯文生图：edits 那套（尤其 multipart）没有图可传，一定不认，
        // 所以只发 JSON，并且先试配置里那个地址，形状不对再换 generations。
        if (referenceImage == null) {
            return@withContext generateFromText(config, prompt, aspectRatio, area)
        }

        // 用户不再选厂商，协议按地址 / 模型自动判断：
        // - MiniMax：固定走 JSON + base64
        // - OpenAI 风格的地址 / 模型：先试 multipart（原生 images.edit）
        // - 其它：先试 JSON，4xx 说明请求形状不对再换 multipart
        val attempts = when {
            config.baseUrl.contains("minimax", ignoreCase = true) ->
                listOf(ImageGenReferenceMode.JSON_BASE64)

            prefersMultipart(config) ->
                listOf(ImageGenReferenceMode.MULTIPART, ImageGenReferenceMode.JSON_BASE64)

            else ->
                listOf(ImageGenReferenceMode.JSON_BASE64, ImageGenReferenceMode.MULTIPART)
        }

        for ((index, mode) in attempts.withIndex()) {
            try {
                return@withContext when (mode) {
                    ImageGenReferenceMode.JSON_BASE64 -> postJson(
                        config = config,
                        prompt = prompt,
                        referenceImage = referenceImage,
                        referenceMime = referenceMime,
                        aspectRatio = aspectRatio,
                        area = area
                    )

                    ImageGenReferenceMode.MULTIPART -> postMultipart(
                        config = config,
                        prompt = prompt,
                        referenceImage = referenceImage,
                        referenceMime = referenceMime
                    )
                }
            } catch (e: ImageHttpFailure) {
                // 只有「请求体格式不对」这一类的 4xx 才值得换协议重试
                val canRetry = index < attempts.lastIndex && e.status in SHAPE_ERROR_STATUSES
                if (!canRetry) throw AiException(e.message ?: "生图失败")
            }
        }
        throw AiException("生图失败")
    }

    /**
     * 纯文生图（不带参考图）
     *
     * 地址和带参考图时不是同一个：MiniMax 那套的文生图在 `/image_generation`，
     * `/images/edits` 没有 `images` 字段会直接报「images is required」；
     * OpenAI 那套在 `/images/generations`。第一个报「形状不对」就换下一个。
     */
    private fun generateFromText(
        config: ImageGenConfig,
        prompt: String,
        aspectRatio: String,
        area: String
    ): ByteArray {
        val endpoints = textEndpoints(config)
        var last: ImageHttpFailure? = null
        for ((index, endpoint) in endpoints.withIndex()) {
            try {
                return postJsonTextOnly(config, endpoint, prompt, aspectRatio, area)
            } catch (e: ImageHttpFailure) {
                last = e
                // 这里是在猜地址，404 也算「这个地址不对」，值得换下一个
                val canRetry = index < endpoints.lastIndex && e.status in ENDPOINT_ERROR_STATUSES
                if (!canRetry) throw AiException(e.message ?: "生图失败")
            }
        }
        throw AiException(last?.message ?: "生图失败")
    }

    /** 不带参考图时该往哪几个地址试 */
    private fun textEndpoints(config: ImageGenConfig): List<String> =
        ImageGenPayload.textOnlyEndpoints(config)

    /** 不带参考图的 JSON 请求 */
    private fun postJsonTextOnly(
        config: ImageGenConfig,
        endpoint: String,
        prompt: String,
        aspectRatio: String,
        area: String
    ): ByteArray {
        val connection = openConnection(endpoint, config.apiKey)
        try {
            connection.setRequestProperty("Content-Type", "application/json")
            val body = buildTextOnlyJsonBody(config, prompt, aspectRatio, area)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return readImage(connection)
        } finally {
            connection.disconnect()
        }
    }

    /** JSON + base64 协议（MiniMax） */
    private fun postJson(
        config: ImageGenConfig,
        prompt: String,
        referenceImage: ByteArray,
        referenceMime: String,
        aspectRatio: String,
        area: String
    ): ByteArray {
        val connection = openConnection(config.imageEndpoint, config.apiKey)
        try {
            connection.setRequestProperty("Content-Type", "application/json")
            val body = buildJsonBody(
                config = config,
                prompt = prompt,
                referenceImage = referenceImage,
                referenceMime = referenceMime,
                aspectRatio = aspectRatio,
                area = area
            )
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return readImage(connection)
        } finally {
            connection.disconnect()
        }
    }

    /** multipart/form-data 协议（OpenAI 原生 images.edit） */
    private fun postMultipart(
        config: ImageGenConfig,
        prompt: String,
        referenceImage: ByteArray,
        referenceMime: String
    ): ByteArray {
        val connection = openConnection(config.imageEndpoint, config.apiKey)
        try {
            connection.setRequestProperty("Content-Type", "multipart/form-data")
            writeMultipart(
                connection = connection,
                config = config,
                prompt = prompt,
                referenceImage = referenceImage,
                referenceMime = referenceMime
            )
            return readImage(connection)
        } finally {
            connection.disconnect()
        }
    }

    /** OpenAI 风格的地址 / 模型：multipart 优先 */
    private fun prefersMultipart(config: ImageGenConfig): Boolean {
        val base = config.baseUrl.lowercase()
        val model = config.model.lowercase()
        return base.contains("openai") ||
            model.startsWith("gpt-image") ||
            model.startsWith("dall-e")
    }

    private fun openConnection(endpoint: String, apiKey: String): HttpURLConnection =
        (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30_000
            // 生图比聊天慢得多（MiniMax 实测要几十秒）
            readTimeout = 180_000
            doOutput = true
            useCaches = false
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json")
        }

    /** 读响应；非 2xx 抛内部异常，带上状态码供上层决定是否换协议 */
    private fun readImage(connection: HttpURLConnection): ByteArray {
        val status = connection.responseCode
        val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

        if (status !in 200..299) {
            throw ImageHttpFailure(status, "生图失败（HTTP $status）：${extractError(text)}")
        }
        return parseImageBytes(text)
    }

    /**
     * 构造不带参考图的 JSON 请求体
     *
     * MiniMax-H3-Image 走统一 images/generations 协议（`size`）；
     * 老版 MiniMax 和 OpenAI 风格各自的字段差异交给 [ImageGenPayload] 判断。
     */
    private fun buildTextOnlyJsonBody(
        config: ImageGenConfig,
        prompt: String,
        aspectRatio: String,
        area: String
    ): String = ImageGenPayload.textOnlyBody(config, prompt, aspectRatio, area).toString()

    /** MiniMax 那套（认 aspect_ratio / area / response_format） */
    private fun isMiniMaxStyle(config: ImageGenConfig): Boolean {
        val base = config.baseUrl.lowercase()
        val model = config.model.lowercase()
        return base.contains("minimax") || model.contains("minimax") || model.contains("h3-image")
    }

    /**
     * 构造 JSON 请求体
     *
     * 参考图走 `images[].image_url`，是完整的 data URI。
     * MiniMax-H3-Image 的 edits 协议使用 `size`；老版 MiniMax 仍用 `aspect_ratio` + `area`。
     */
    private fun buildJsonBody(
        config: ImageGenConfig,
        prompt: String,
        referenceImage: ByteArray,
        referenceMime: String,
        aspectRatio: String,
        area: String
    ): String {
        val dataUri = "data:$referenceMime;base64," +
            Base64.encodeToString(referenceImage, Base64.NO_WRAP)
        return ImageGenPayload.referenceJsonBody(
            config = config,
            prompt = prompt,
            referenceDataUri = dataUri,
            aspectRatio = aspectRatio,
            area = area
        ).toString()
    }

    /**
     * 写 multipart 请求体（OpenAI 原生协议）
     *
     * 参考图作为文件流上传，字段名 `image`。
     */
    private fun writeMultipart(
        connection: HttpURLConnection,
        config: ImageGenConfig,
        prompt: String,
        referenceImage: ByteArray,
        referenceMime: String
    ) {
        val boundary = "----Mobius${System.currentTimeMillis()}"
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

        DataOutputStream(connection.outputStream).use { out ->
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
            out.writeBytes("${config.model}\r\n")

            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"prompt\"\r\n\r\n")
            out.writeBytes(prompt)

            out.writeBytes("--$boundary\r\n")
            out.writeBytes(
                "Content-Disposition: form-data; name=\"image\"; filename=\"reference.${extensionOf(referenceMime)}\"\r\n"
            )
            out.writeBytes("Content-Type: $referenceMime\r\n\r\n")
            out.write(referenceImage)
            out.writeBytes("\r\n")

            out.writeBytes("--$boundary--\r\n")
        }
    }

    /**
     * 从响应里取出图片字节
     *
     * 三种返回形式都认：
     * - `data[0].url` / `data[0].b64_json` —— OpenAI 风格（MiniMax 的 edits 也是这个形状）
     * - `data.image_urls[0]` / `data.image_base64[0]` —— MiniMax 文生图
     *
     * 另外 MiniMax 会用 HTTP 200 + `base_resp.status_code != 0` 报业务错误
     * （比如「unsupported model」），必须当失败处理，不然会走到「响应里没有图片」。
     */
    private fun parseImageBytes(responseText: String): ByteArray {
        val root = runCatching { JSONObject(responseText) }.getOrElse {
            throw AiException("生图响应解析失败：${it.message}")
        }

        root.optJSONObject("base_resp")?.let { resp ->
            val code = resp.optInt("status_code", 0)
            if (code != 0) {
                throw AiException("生图失败：${resp.optString("status_msg").ifBlank { "接口返回错误码 $code" }}")
            }
        }

        when (val data = root.opt("data")) {
            is org.json.JSONArray -> {
                val first = data.optJSONObject(0)
                    ?: throw AiException("生图响应里没有图片：${root.optString("error")}")
                first.optString("b64_json").takeIf { it.isNotBlank() }?.let { return decodeBase64(it) }
                first.optString("url").takeIf { it.isNotBlank() }?.let { return downloadImage(it) }
            }

            is JSONObject -> {
                data.optJSONArray("image_base64")?.optString(0)?.takeIf { it.isNotBlank() }
                    ?.let { return decodeBase64(it) }
                data.optJSONArray("image_urls")?.optString(0)?.takeIf { it.isNotBlank() }
                    ?.let { return downloadImage(it) }
            }

            else -> Unit
        }

        throw AiException("生图响应里没有图片：${extractError(responseText)}")
    }

    /** base64 → 字节 */
    private fun decodeBase64(b64: String): ByteArray =
        runCatching { Base64.decode(b64, Base64.DEFAULT) }
            .getOrElse { throw AiException("生图 base64 解码失败：${it.message}") }

    /** 下载图片字节 */
    private fun downloadImage(url: String): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 30_000
            readTimeout = 120_000
        }
        return try {
            val status = connection.responseCode
            if (status !in 200..299) {
                throw AiException("下载生图结果失败（HTTP $status）")
            }
            val buffer = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                input.copyTo(buffer)
            }
            buffer.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    /** 从错误响应里挖出可读信息 */
    private fun extractError(text: String): String {
        return runCatching {
            val root = JSONObject(text)
            root.optJSONObject("error")?.optString("message")
                ?: root.optString("message")
                ?: root.optString("detail")
                ?: text.take(200)
        }.getOrElse { text.take(200) }
    }

    /** MIME → 扩展名 */
    private fun extensionOf(mime: String): String =
        if (mime.contains("png")) "png" else "jpg"

    /**
     * 读 assets 里的参考图
     *
     * @param assetPath assets 下的相对路径，如 whale/bigfatfish.png
     */
    fun readAssetBytes(assetPath: String): ByteArray {
        return try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (e: Exception) {
            throw AiException("读不到参考图 $assetPath：${e.message}")
        }
    }
}

/**
 * 生图协议与请求体（纯逻辑，单测可直接覆盖）
 *
 * - MiniMax-H3-Image：统一走 `/images/generations`（纯文生图）和 `/images/edits`（带参考图），
 *   请求体用 `size`（如 880x1184 / 1024x1024），不再使用老的 `/image_generation` +
 *   `aspect_ratio`/`area`，否则不带参考图会直接被接口拒绝。
 * - 老版 MiniMax 模型：保留原协议。
 * - OpenAI 风格地址/模型：`/images/generations` 只带通用字段。
 */
internal object ImageGenPayload {

    fun isH3(config: ImageGenConfig): Boolean {
        val model = config.model.lowercase()
        return model.contains("h3-image") || model.contains("h3_image")
    }

    fun h3Size(aspectRatio: String): String = when (aspectRatio.trim()) {
        "1:1" -> "1024x1024"
        "4:3" -> "1184x880"
        "16:9" -> "1184x666"
        "9:16" -> "666x1184"
        "3:4", "" -> "880x1184"
        else -> "880x1184"
    }

    fun textOnlyEndpoints(config: ImageGenConfig): List<String> {
        val base = config.baseUrl.trimEnd('/')
        return when {
            isH3(config) -> listOf(config.generationEndpoint).distinct()
            isLegacyMiniMax(config) ->
                listOf(if (base.endsWith("/image_generation")) base else "$base/image_generation")
            else -> listOf(config.generationEndpoint, config.imageEndpoint).distinct()
        }
    }

    fun textOnlyBody(
        config: ImageGenConfig,
        prompt: String,
        aspectRatio: String,
        area: String
    ): JSONObject {
        val body = JSONObject()
            .put("model", config.model)
            .put("prompt", prompt)
            .put("n", 1)
        when {
            isH3(config) -> body
                .put("size", h3Size(aspectRatio))
                .put("response_format", "url")
            isLegacyMiniMax(config) -> body
                .put("aspect_ratio", aspectRatio)
                .put("area", area)
                .put("response_format", "url")
            else -> Unit
        }
        return body
    }

    fun referenceJsonBody(
        config: ImageGenConfig,
        prompt: String,
        referenceDataUri: String,
        aspectRatio: String,
        area: String
    ): JSONObject {
        val images = org.json.JSONArray().put(
            JSONObject().put("image_url", referenceDataUri)
        )
        val body = JSONObject()
            .put("model", config.model)
            .put("prompt", prompt)
            .put("images", images)
            .put("n", 1)
        return when {
            isH3(config) -> body
                .put("size", h3Size(aspectRatio))
                .put("response_format", "url")
            else -> body
                // 老的 MiniMax 协议：aspect_ratio / area 与 size 互斥
                .put("aspect_ratio", aspectRatio)
                .put("area", area)
                .put("response_format", "url")
        }
    }

    private fun isLegacyMiniMax(config: ImageGenConfig): Boolean {
        val base = config.baseUrl.lowercase()
        val model = config.model.lowercase()
        return base.contains("minimax") || model.contains("minimax") || model.contains("h3-image")
    }
}

/** 生图请求的 HTTP 失败，带状态码供上层决定是否换协议重试 */
private class ImageHttpFailure(
    val status: Int,
    message: String
) : Exception(message)

/** 请求形状不对时常见的 4xx：400 参数错误 / 415 类型不支持 / 422 无法处理 */
private val SHAPE_ERROR_STATUSES = setOf(400, 415, 422)

/** 纯文生图是在两个地址之间猜，404（没这个路径）也算「换一个地址再试」 */
private val ENDPOINT_ERROR_STATUSES = SHAPE_ERROR_STATUSES + 404
