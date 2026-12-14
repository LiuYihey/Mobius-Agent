package com.mobius.agent.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.AiConfig
import com.mobius.agent.ai.AiConfigStore
import com.mobius.agent.ai.AiProviders
import com.mobius.agent.ai.LlmClient
import com.mobius.agent.ai.LlmMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * AI 设置 UI 状态
 */
data class AiSettingsUiState(
    /** 选中的厂商 id */
    val providerId: String = AiConfigStore.DEFAULT_PROVIDER_ID,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val temperature: Float = 0.9f,
    val enabled: Boolean = true,
    /** 是否已保存过（决定是否显示掩码） */
    val hasSavedKey: Boolean = false,
    /** 之前存的密钥解不出来了（换机 / 恢复备份 / Keystore 被清）——要提示重填 */
    val keyLoadFailed: Boolean = false,
    val savedMessage: String? = null,
    val errorMessage: String? = null,
    /** 正在测试连通性 */
    val isTesting: Boolean = false,
    /** 测试结果 */
    val testResult: String? = null
) {
    /** 表单是否可提交 */
    val canSave: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() &&
            (apiKey.isNotBlank() || hasSavedKey)
}

/**
 * AI 设置 ViewModel
 *
 * 处理用户自填的 API 配置。密钥经 Keystore 加密后长期存储在本机。
 * 大肥鱼不绑定厂商 —— 所有 OpenAI 兼容端点都能接，这里只负责把预设填进表单。
 */
@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val aiConfigStore: AiConfigStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiSettingsUiState())
    val uiState: StateFlow<AiSettingsUiState> = _uiState.asStateFlow()

    init {
        val config = aiConfigStore.config.value
        _uiState.update {
            it.copy(
                providerId = config.providerId,
                baseUrl = config.baseUrl,
                apiKey = "",
                model = config.model,
                temperature = config.temperature,
                enabled = config.enabled,
                hasSavedKey = config.apiKey.isNotBlank(),
                keyLoadFailed = aiConfigStore.keyLoadFailed,
                errorMessage = if (aiConfigStore.keyLoadFailed) {
                    "之前存的密钥读不出来了（换机或恢复备份后常见），请重新填一次"
                } else null
            )
        }
    }

    fun updateBaseUrl(value: String) = _uiState.update {
        it.copy(baseUrl = value, savedMessage = null, errorMessage = null, testResult = null)
    }

    fun updateApiKey(value: String) = _uiState.update {
        it.copy(apiKey = value, savedMessage = null, errorMessage = null, testResult = null)
    }

    fun updateModel(value: String) = _uiState.update {
        it.copy(model = value, savedMessage = null, errorMessage = null, testResult = null)
    }

    fun updateTemperature(value: Float) = _uiState.update {
        it.copy(temperature = value, savedMessage = null, errorMessage = null, testResult = null)
    }

    fun toggleEnabled(value: Boolean) {
        aiConfigStore.setEnabled(value)
        _uiState.update { it.copy(enabled = value) }
    }

    /**
     * 页面不再让用户选厂商，但保存时要尽量沿用旧预设 id：
     * MiniMax 国际站的特殊 chat 路径、OpenAI 的 token 参数名都挂在预设上，
     * 地址能对上就继续用原 id，否则落到通用 "custom"。
     */
    private fun resolveProviderId(baseUrl: String): String {
        val normalized = baseUrl.trim().trimEnd('/')
        return AiProviders.ALL.firstOrNull {
            it.id != AiProviders.CUSTOM_ID &&
                it.baseUrl.isNotBlank() &&
                it.baseUrl.trimEnd('/') == normalized
        }?.id ?: AiProviders.CUSTOM_ID
    }

    /** 保存配置 */
    fun save() {
        val state = _uiState.value
        if (!state.canSave) {
            _uiState.update { it.copy(errorMessage = missingFieldMessage(state)) }
            return
        }
        // 密钥输入框为空时保留原有密钥
        val current = aiConfigStore.config.value
        val key = state.apiKey.ifBlank { current.apiKey }

        aiConfigStore.save(
            AiConfig(
                providerId = resolveProviderId(state.baseUrl),
                baseUrl = state.baseUrl.trim(),
                apiKey = key.trim(),
                model = state.model.trim(),
                temperature = state.temperature,
                enabled = state.enabled
            )
        )
        _uiState.update {
            it.copy(
                apiKey = "",
                hasSavedKey = true,
                keyLoadFailed = false,
                savedMessage = "已保存",
                errorMessage = null
            )
        }
    }

    /**
     * 测试连通性
     *
     * 发一句极短的请求，确认地址、密钥、模型名三者都对。
     * 换厂商后最怕的就是地址抄错或者模型名不存在，这里给一个即时反馈。
     */
    fun testConnection() {
        val state = _uiState.value
        if (!state.canSave) {
            _uiState.update { it.copy(errorMessage = missingFieldMessage(state)) }
            return
        }
        val current = aiConfigStore.config.value
        val key = state.apiKey.ifBlank { current.apiKey }

        val probe = AiConfig(
            providerId = resolveProviderId(state.baseUrl),
            baseUrl = state.baseUrl.trim(),
            apiKey = key.trim(),
            model = state.model.trim(),
            temperature = state.temperature,
            enabled = true
        )

        _uiState.update { it.copy(isTesting = true, testResult = null, errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 只要能拿到 200 且响应可解析，就说明地址 / 密钥 / 模型名都对。
                    // 部分思考型模型会把预算全花在推理上，正文为空，
                    // 这并不代表配置有问题，不能误报成「连不上」。
                    val reply = LlmClient.chatOnce(
                        probe,
                        listOf(LlmMessage("user", "只回复两个字：连上了"))
                    )
                    reply.trim().take(40)
                }
            }
            _uiState.update { st ->
                result.fold(
                    onSuccess = { text ->
                        // 探针就是让它回「连上了」，再拼一次前缀会变成「连上了：连上了」。
                        // 模型照做时只留结论，没照做时才把原文带上当证据。
                        val echo = text.contains("连上了")
                        st.copy(
                            isTesting = false,
                            testResult = when {
                                text.isBlank() -> "连上了：接口有响应"
                                echo -> "连上了"
                                else -> "连上了：$text"
                            }
                        )
                    },
                    onFailure = { e ->
                        st.copy(
                            isTesting = false,
                            testResult = null,
                            errorMessage = "连不上：${e.message?.take(200) ?: "未知错误"}"
                        )
                    }
                )
            }
        }
    }

    /**
     * 缺哪一项就说哪一项 —— 别一律报「请填写 API 地址和模型名」，
     * 用户明明只差一个 API Key 却被告知要填地址，会白折腾一趟。
     */
    private fun missingFieldMessage(state: AiSettingsUiState): String = when {
        state.baseUrl.isBlank() -> "请填写 API 地址"
        state.model.isBlank() -> "请填写模型名"
        state.keyLoadFailed -> "之前存的密钥读不出来了（换机或恢复备份后常见），请重新填一次"
        else -> "还要填 API Key"
    }
}
