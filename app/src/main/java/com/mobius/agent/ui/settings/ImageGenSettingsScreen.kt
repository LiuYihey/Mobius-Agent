package com.mobius.agent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mobius.agent.ai.ImageGenConfig
import com.mobius.agent.ai.ImageGenConfigStore
import com.mobius.agent.ai.ImageGenProviders
import com.mobius.agent.ui.components.PrimaryButton
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.components.SubPageTopBar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 生图 API 配置页
 *
 * **与聊天 API 完全独立** —— 聊天用一家、生图可以用另一家。
 * 不再让用户选厂商，只填三样：Base URL、API Key、模型名。
 * 参考图协议由客户端按地址 / 模型自动判断。
 *
 * 保存后游历本里就能给日记「画一张旅行相片」了。
 */
@Composable
fun ImageGenSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: ImageGenSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.saved) {
        if (state.saved) {
            snackbarHostState.showSnackbar("已保存")
            viewModel.clearSaved()
        }
    }

    Scaffold(
        topBar = { SubPageTopBar(title = "生图 API", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SoftTextField(
                value = state.baseUrl,
                onValueChange = viewModel::updateBaseUrl,
                label = "Base URL",
                placeholder = "https://api.openai.com/v1",
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            SoftTextField(
                value = state.apiKey,
                onValueChange = viewModel::updateApiKey,
                label = "API Key",
                placeholder = if (state.hasSavedKey) "已保存，留空则不修改" else "sk-...",
                singleLine = true,
                // 密钥不明文上屏（与聊天 API 配置页一致）
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            SoftTextField(
                value = state.model,
                onValueChange = viewModel::updateModel,
                label = "模型",
                placeholder = "例如 gpt-image-1",
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            state.errorMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            PrimaryButton(
                text = "保存",
                onClick = { viewModel.save() },
                enabled = state.baseUrl.isNotBlank() &&
                    (state.apiKey.isNotBlank() || state.hasSavedKey) &&
                    state.model.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "每次生图会向接口发送当前装扮参考图。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 生图配置 UI 状态
 */
data class ImageGenSettingsUiState(
    val baseUrl: String = ImageGenConfigStore.DEFAULT_BASE_URL,
    val apiKey: String = "",
    val model: String = ImageGenConfigStore.DEFAULT_MODEL,
    /** 是否已保存过密钥（决定输入框占位提示） */
    val hasSavedKey: Boolean = false,
    val errorMessage: String? = null,
    val saved: Boolean = false
)

/**
 * 生图配置 ViewModel
 */
@HiltViewModel
class ImageGenSettingsViewModel @Inject constructor(
    private val store: ImageGenConfigStore
) : ViewModel() {

    private val _state = MutableStateFlow(
        store.config.value.let {
            ImageGenSettingsUiState(
                baseUrl = it.baseUrl,
                // 密钥不明文回填：输入框留空，保存时沿用已存的密钥
                apiKey = "",
                model = it.model,
                hasSavedKey = it.apiKey.isNotBlank()
            )
        }
    )
    val state: StateFlow<ImageGenSettingsUiState> = _state.asStateFlow()

    fun updateBaseUrl(value: String) {
        _state.update { it.copy(baseUrl = value.trim(), errorMessage = null) }
    }

    fun updateApiKey(value: String) {
        _state.update { it.copy(apiKey = value.trim(), errorMessage = null) }
    }

    fun updateModel(value: String) {
        _state.update { it.copy(model = value.trim(), errorMessage = null) }
    }

    fun save() {
        val s = _state.value
        // 密钥输入框为空时保留原有密钥
        val key = s.apiKey.ifBlank { store.config.value.apiKey }
        if (s.baseUrl.isBlank() || key.isBlank() || s.model.isBlank()) {
            _state.update { it.copy(errorMessage = "三项都要填") }
            return
        }
        viewModelScope.launch {
            store.save(
                ImageGenConfig(
                    providerId = ImageGenProviders.CUSTOM_ID,
                    baseUrl = s.baseUrl,
                    apiKey = key,
                    model = s.model,
                    enabled = true
                )
            )
            _state.update { it.copy(apiKey = "", hasSavedKey = true, saved = true) }
        }
    }

    fun clearSaved() {
        _state.update { it.copy(saved = false) }
    }
}
