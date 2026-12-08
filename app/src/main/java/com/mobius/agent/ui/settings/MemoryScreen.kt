package com.mobius.agent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.data.local.entity.FishMemoryEntity
import com.mobius.agent.ui.components.EmptyState
import com.mobius.agent.ui.components.MobiusConfirmDialog
import com.mobius.agent.ui.components.SubPageTopBar
import com.mobius.agent.ui.theme.themedWeight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 大肥鱼的记忆管理页
 *
 * 自动记住聊天中的喜好、习惯和近期安排；每条都可以直接删除。
 */
@Composable
fun MemoryScreen(
    onBack: () -> Unit = {},
    viewModel: MemoryViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val dateFormat = SimpleDateFormat("M月d日", Locale.CHINA)
    var pendingDelete by remember { mutableStateOf<FishMemoryEntity?>(null) }

    Scaffold(
        topBar = {
            SubPageTopBar(title = "大肥鱼的记忆", onBack = onBack)
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp)
        ) {
            item {
                SectionTitle("它记住的事（${uiState.confirmed.size}）")
            }

            if (uiState.confirmed.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Filled.Psychology,
                        title = "它还没记住关于你的事",
                        description = "跟它聊点你喜欢的、最近在忙什么 —— 它会自己记下来，下次接着聊。"
                    )
                }
            }

            items(uiState.confirmed, key = { it.id }) { memory ->
                ConfirmedCard(
                    memory = memory,
                    dateText = dateFormat.format(Date(memory.createdAt)),
                    onTogglePin = { viewModel.togglePinned(memory) },
                    onDelete = { pendingDelete = memory }
                )
            }

            item { Spacer(modifier = Modifier.height(32.dp)) }
        }
    }

    pendingDelete?.let { memory ->
        MobiusConfirmDialog(
            title = "要忘掉这件事吗？",
            message = "「${memory.content}」会从它的记忆里永远消失，以后再也想不起来，也找不回来。",
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                viewModel.dismiss(memory)
            },
            confirmLabel = "忘掉"
        )
    }
}

/** 小节标题 */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp)
    )
}

/** 已确认记忆卡片 */
@Composable
private fun ConfirmedCard(
    memory: FishMemoryEntity,
    dateText: String,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = memory.content,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onTogglePin) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = if (memory.isPinned) "取消置顶" else "长期记住",
                        tint = if (memory.isPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(4.dp)
                    )
                }
            }
            Text(
                text = "${kindLabel(memory.kind)} · $dateText · 提起过 ${memory.recallCount} 次",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onDelete) { Text("忘掉这条") }
        }
    }
}

/** 记忆类型的中文名 */
private fun kindLabel(kind: String): String = when (kind) {
    FishMemoryEntity.KIND_TODAY -> "今天的事"
    FishMemoryEntity.KIND_RELATION -> "关于你"
    FishMemoryEntity.KIND_TASK -> "要做的"
    else -> "我们之间"
}
