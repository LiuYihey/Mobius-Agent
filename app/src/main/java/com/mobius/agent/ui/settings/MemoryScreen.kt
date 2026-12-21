package com.mobius.agent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.data.local.entity.FishMemoryEntity
import com.mobius.agent.ui.components.EmptyState
import com.mobius.agent.ui.components.MobiusConfirmDialog
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.components.SubPageTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 大肥鱼的记忆记事本
 *
 * 人类可以直接写一条、删一条；大肥鱼在聊天里听到「请牢记 / 写入记忆」也会写进来。
 * 内容不限：约定、事件、偏好、称呼、习惯、关于你们之间的事都能记。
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
            SubPageTopBar(title = "记忆记事本", onBack = onBack)
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            // 人类也能往里写：记事本不是只读的画像
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    SoftTextField(
                        value = uiState.noteInput,
                        onValueChange = { viewModel.updateInput(it) },
                        label = "写一条想让大肥鱼记住的事",
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 1,
                        maxLines = 5
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = { viewModel.addNote() },
                            enabled = uiState.noteInput.isNotBlank()
                        ) {
                            Text("记进记事本")
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                item {
                    Text(
                        text = "记事本（${uiState.confirmed.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                if (uiState.confirmed.isEmpty()) {
                    item {
                        EmptyState(
                            icon = Icons.AutoMirrored.Filled.MenuBook,
                            title = "记事本还是空的",
                            description = "想让它记住什么，写在这里，或在聊天里说「请牢记…」。"
                        )
                    }
                }

                items(uiState.confirmed, key = { it.id }) { memory ->
                    NoteCard(
                        memory = memory,
                        dateText = dateFormat.format(Date(memory.createdAt)),
                        onDelete = { pendingDelete = memory }
                    )
                }

                item { Spacer(modifier = Modifier.height(32.dp)) }
            }
        }
    }

    pendingDelete?.let { memory ->
        MobiusConfirmDialog(
            title = "要从记事本里划掉这条吗？",
            message = "「${memory.content}」会从它的记忆里永远消失，以后再也想不起来，也找不回来。",
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                viewModel.dismiss(memory)
            },
            confirmLabel = "划掉"
        )
    }
}

/** 记事本里的一条 */
@Composable
private fun NoteCard(
    memory: FishMemoryEntity,
    dateText: String,
    onDelete: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = memory.content,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
            }
            // 正文与底部信息行之间留足呼吸感，避免贴着正文末行
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${authorLabel(memory.kind)} · $dateText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onDelete,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text("划掉这条") }
            }
        }
    }
}

/** 这条是谁写的 / 旧数据来源 */
private fun authorLabel(kind: String): String = when (kind) {
    FishMemoryEntity.KIND_NOTE_HUMAN -> "你写的"
    FishMemoryEntity.KIND_NOTE_FISH -> "大肥鱼写的"
    FishMemoryEntity.KIND_TODAY -> "以前记的 · 今天的事"
    FishMemoryEntity.KIND_RELATION -> "以前记的 · 关于你"
    FishMemoryEntity.KIND_TASK -> "以前记的 · 要做的"
    else -> "以前记的"
}
