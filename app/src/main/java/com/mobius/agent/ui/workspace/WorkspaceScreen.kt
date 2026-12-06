package com.mobius.agent.ui.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.plugin.PluginRegistry
import com.mobius.agent.plugin.WorkspaceEntry
import com.mobius.agent.ui.components.GlassDialog
import com.mobius.agent.ui.components.GlassDialogActions
import com.mobius.agent.ui.components.SubPageTopBar
import com.mobius.agent.ui.plugin.PluginRenderer
import com.mobius.agent.ui.theme.themedWeight
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 工作区
 *
 * 槽位宿主：把 `workspace.entry` 里注册的插件画成入口列表。
 * 工作区里**没有**任何「记账 / 体重 / 打卡墙」的硬编码 ——
 * 加一个入口 = 装一个插件，不改这页代码。
 *
 * 管理态只做删除；要改要造，去聊天页说。
 */
@Composable
fun WorkspaceScreen(
    onOpenChat: () -> Unit,
    viewModel: WorkspaceViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hapticFeedback = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var pendingDelete by remember { mutableStateOf<WorkspaceEntry?>(null) }

    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    val opened = state.opened
    if (opened != null) {
        BackHandler { viewModel.closeOpened() }
        Scaffold(
            topBar = { SubPageTopBar(title = opened.title, onBack = { viewModel.closeOpened() }) },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            PluginRenderer(
                html = opened.html,
                pluginId = opened.id,
                manifest = opened.manifest,
                hostApi = viewModel.pluginHostApi(),
                pageHolder = viewModel.pageHolder,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    // 键盘弹起时整页上移，插件底部输入框不会被挡住
                    .imePadding(),
                onToast = { message ->
                    // 插件自己的 toast：先收起旧的，再显示新的
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(message)
                    }
                },
                onSummary = { text -> viewModel.pushSummary(opened.id, text) }
            )
        }
        return
    }

    BackHandler(enabled = state.manageMode) {
        viewModel.toggleManage()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "工作区",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = themedWeight(FontWeight.SemiBold)
                        )
                        Text(
                            text = if (state.manageMode) {
                                "删除就是唯一的控制手段，造错了也不疼"
                            } else {
                                "它替你维护的东西，都在这里"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    }
                    TextButton(
                        onClick = {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.toggleManage()
                        }
                    ) {
                        Text(if (state.manageMode) "完成" else "管理")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            items(state.entries, key = { it.pluginId }) { entry ->
                EntryRow(
                    entry = entry,
                    manageMode = state.manageMode,
                    deletable = viewModel.isDeletable(entry.pluginId),
                    onClick = { viewModel.open(entry) },
                    onDelete = { pendingDelete = entry }
                )
            }

            if (state.entries.isEmpty() && !state.loading) {
                item {
                    EmptyHint()
                }
            }

            item {
                AddPluginRow(
                    enabled = !state.manageMode,
                    onClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenChat()
                    }
                )
            }

            // agent 自己排的 timer 和它替你记着的事，本质上都是「到点它会来找你」，
            // 放在同一个提醒组件里，不再分成两张卡。
            if (state.agentTimers.isNotEmpty() || state.reminders.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    RemindersSection(
                        reminders = state.reminders,
                        agentTimers = state.agentTimers
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    pendingDelete?.let { target ->
        GlassDialog(
            onDismissRequest = { pendingDelete = null },
            title = "删掉「${target.label}」？",
            actions = {
                GlassDialogActions(
                    dismissLabel = "再想想",
                    onDismiss = { pendingDelete = null },
                    confirmLabel = "删掉",
                    onConfirm = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        pendingDelete = null
                        viewModel.delete(target)
                    }
                )
            }
        ) {
            Text(
                text = "它替你记的东西会一起消失。没装回来的话，这一页就空一块。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EntryRow(
    entry: WorkspaceEntry,
    manageMode: Boolean,
    deletable: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !manageMode, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = themedWeight(FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = entry.summary,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
                // 管理态：只读展示它申请的能力，没有逐项开关
                if (manageMode && entry.capabilities.isNotEmpty()) {
                    Text(
                        text = "能力：" + entry.capabilities.joinToString("、"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            if (manageMode) {
                if (deletable) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "删除 ${entry.label}",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    Text(
                        text = "不可删",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

@Composable
private fun AddPluginRow(enabled: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.size(10.dp))
            Column {
                Text(
                    text = "造一个新插件",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = themedWeight(FontWeight.SemiBold)
                )
                Text(
                    text = "跟它说想要什么，它写完就出现在上面",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun EmptyHint() {
    Text(
        text = "这里还空着。去聊天页跟它说一句，它就能造出第一个插件。",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp,
        modifier = Modifier.padding(vertical = 8.dp)
    )
}

/**
 * 提醒折叠区
 *
 * agent 自己排的 timer 和事件提醒放在同一张卡里 —— 对用户来说
 * 它们都是「它记着、到点会来找我」的事，不需要分成两个组件。
 * 默认折叠：提醒是「它替你记着的事」，不是每天要盯的清单。
 */
@Composable
private fun RemindersSection(
    reminders: List<com.mobius.agent.data.local.entity.EventEntity>,
    agentTimers: List<com.mobius.agent.data.local.entity.AgentTimerEntity>
) {
    var expanded by remember { mutableStateOf(false) }
    val format = remember { SimpleDateFormat("M月d日 HH:mm", Locale.CHINA) }
    val count = reminders.size + agentTimers.size

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.NotificationsNone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = "它记着的提醒（$count）",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(bottom = 12.dp)) {
                    agentTimers.forEach { timer ->
                        ReminderRow(
                            title = timer.name,
                            timeText = format.format(Date(timer.atMillis))
                        )
                    }
                    reminders.forEach { event ->
                        ReminderRow(
                            title = event.title,
                            timeText = format.format(Date(event.atMillis))
                        )
                    }
                }
            }
        }
    }
}

/** 一条提醒：左边是它记着的事，右边是下次找你的时间 */
@Composable
private fun ReminderRow(title: String, timeText: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = timeText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp
        )
    }
}
