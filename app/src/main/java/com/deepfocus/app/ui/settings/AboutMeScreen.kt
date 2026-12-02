package com.deepfocus.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deepfocus.app.ui.components.PrimaryButton
import com.deepfocus.app.ui.components.SoftTextField
import com.deepfocus.app.ui.components.SubPageTopBar

/**
 * 关于我
 *
 * 只放**能算的结构化事实**：城市（算距离）、生日（算岁数）。
 * 「我不喜欢香菜」这种偏好不在这里 —— 那是聊天里说的，走记忆。
 */
@Composable
fun AboutMeScreen(
    onBack: () -> Unit = {},
    viewModel: AboutMeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.successMessage) {
        state.successMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = { SubPageTopBar(title = "关于我", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Text(
                text = "只记能用上的事。聊天里说的喜好，它自己记在记忆里。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )

            Spacer(modifier = Modifier.height(20.dp))

            SoftTextField(
                value = state.city,
                onValueChange = viewModel::updateCity,
                label = "所在城市",
                placeholder = "例如：杭州",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "用来算赛博穿越的距离。查不到的城市按 60 分钟兜底。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "生日（选填）",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SoftTextField(
                    value = state.birthdayMonth,
                    onValueChange = viewModel::updateBirthdayMonth,
                    label = "月",
                    placeholder = "3",
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                SoftTextField(
                    value = state.birthdayDay,
                    onValueChange = viewModel::updateBirthdayDay,
                    label = "日",
                    placeholder = "12",
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "它会在生日当天用自己的话跟你说一句。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(20.dp))

            SoftTextField(
                value = state.nickname,
                onValueChange = viewModel::updateNickname,
                label = "它怎么称呼你",
                placeholder = "例如：阿哲",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "它会用这个称呼叫你。留空就用默认称呼。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(20.dp))

            SoftTextField(
                value = state.aboutMe,
                onValueChange = viewModel::updateAboutMe,
                label = "介绍一下自己（选填）",
                placeholder = "例如：我是一名研究生，最近在准备答辩，容易熬夜。",
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 6
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "这段话会作为背景注入对话，让它更懂你。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )

            if (state.errorMessage != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = state.errorMessage.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            PrimaryButton(
                text = "保存",
                onClick = viewModel::save,
                enabled = !state.isSaving && !state.isLoading,
                loading = state.isSaving
            )
        }
    }
}
