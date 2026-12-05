package com.mobius.agent.ui.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.plugin.PluginRegistry
import com.mobius.agent.plugin.WorkspaceEntry
import com.mobius.agent.ui.components.AppCard
import com.mobius.agent.ui.components.AppCardTokens
import com.mobius.agent.ui.components.GlassDialog
import com.mobius.agent.ui.components.GlassDialogActions
import com.mobius.agent.ui.components.SubPageTopBar
import com.mobius.agent.ui.plugin.PluginRenderer
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.Spacing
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
 * 工作区**只负责展示和删除**：要改、要造、要和它说话，都去聊天页。
 * 这里没有任何和 agent 对话的入口。
 *
 * ── 排版层次（不用色块区分身份）────────────────────────────
 * 三件内置件是「主」：标题更大更重（16sp SemiBold）；
 * agent 自己造的插件是「次」：标题更小更轻（13sp Medium），
 * 下面多一行「它给你造的」说明。
 * 摘要里��数值用主色等宽数字突出，单位弱化成小字 ——
 * 摘要才是这页最重要的信息，它得先被看见。
 */
@Composable
fun WorkspaceScreen(
    viewModel: WorkspaceViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hapticFeedback = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // 删除二次确认：删了就是真删，但按钮本身不惊悚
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
            contentPadding = PaddingValues(
                start = Spacing.xl, end = Spacing.xl, top = Spacing.lg, bottom = Spacing.xxl
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "工作区",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = themedWeight(FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Text(
                            text = if (state.manageMode) {
                                "删除就是唯一的控制手段，造错了也不疼"
                            } else {
                                "它替你维护的东西，都在这里"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    ManageToggle(
                        managing = state.manageMode,
                        onClick = {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.toggleManage()
                        }
                    )
                }
                Spacer(modifier = Modifier.height(Spacing.md))
            }

            items(state.entries, key = { it.pluginId }) { entry ->
                EntryRow(
                    entry = entry,
                    manageMode = state.manageMode,
                    deletable = viewModel.isDeletable(entry.pluginId),
                    isBuiltin = PluginRegistry.BUILTIN_IDS.contains(entry.pluginId),
                    onClick = { viewModel.open(entry) },
                    onDelete = { pendingDelete = entry }
                )
            }

            if (state.entries.isEmpty() && !state.loading) {
                item {
                    EmptyHint()
                }
            }

            if (state.entries.isEmpty() && state.loading) {
                item {
                    LoadingHint()
                }
            }

            // agent 自己排的 timer 和它替你记着的事，本质上都是「到点它会来找你」，
            // 放在同一个提醒组件里，不再分成两张卡。
            if (state.agentTimers.isNotEmpty() || state.reminders.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(Spacing.sm))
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

    // 删除确认：说清楚会少什么，但语气不吓唬人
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

/**
 * 「管理」开关 —— 一枚描边胶囊
 *
 * 不是普通文字按钮：它是一个「模式开关」，
 * 进了管理态就变成主色实底，一眼知道现在处于哪种模式。
 */
@Composable
private fun ManageToggle(managing: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(AppRadius.CapsulePercent),
        color = if (managing) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        } else {
            Color.Transparent
        },
        border = BorderStroke(
            1.dp,
            if (managing) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = if (managing) "完成" else "管理",
            style = MaterialTheme.typography.labelLarge,
            color = if (managing) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(
                horizontal = Spacing.md,
                vertical = Spacing.sm
            )
        )
    }
}

/**
 * 一个入口
 *
 * 身份用**排版**区分，不用色块：
 * - 内置件：标题 16sp SemiBold（主）
 * - agent 造的：标题 13sp Medium + 「它给你造的」（次）
 */
@Composable
private fun EntryRow(
    entry: WorkspaceEntry,
    manageMode: Boolean,
    deletable: Boolean,
    isBuiltin: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    AppCard(
        modifier = Modifier.fillMaxWidth(),
        radius = AppCardTokens.RadiusLarge
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !manageMode, onClick = onClick)
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = if (isBuiltin) {
                        MaterialTheme.typography.titleMedium
                    } else {
                        MaterialTheme.typography.titleSmall
                    },
                    fontWeight = themedWeight(
                        if (isBuiltin) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                // 摘要：这页最重要的信息 —— 数值突出，单位弱化
                Text(
                    text = emphasizeNumbers(entry.summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isBuiltin) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = "它给你造的",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
                // 管理态：只读展示它申请的能力，没有逐项开关
                if (manageMode && entry.capabilities.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = "能力：" + entry.capabilities.joinToString("、"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            if (manageMode) {
                if (deletable) {
                    DeleteAction(onClick = onDelete)
                } else {
                    // 待办是内置件，不给删 —— 但可以改（去聊天页说）
                    Text(
                        text = "内置 · 不可删",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * 删除按钮
 *
 * 一眼可辨（写「删除」而不是一个垃圾桶图标）但不惊悚：
 * 珊瑚色描边 + 极淡的底，不做整块红。
 */
@Composable
private fun DeleteAction(onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(AppRadius.CapsulePercent),
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = Spacing.md,
                vertical = Spacing.sm
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(Spacing.xs))
            Text(
                text = "删除",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * 摘要排版 —— 数值突出，单位弱化
 *
 * 摘要是一串自由文本（插件自己写的），
 * 所以这里只做一件事：把其中的数字挑出来，
 * 用主色 + 等宽数字 + 半粗显示，单位降一档、缩小、变淡。
 * 「128 元」读起来是「128」先入眼，「元」退到后面。
 */
private val SUMMARY_NUMBER = Regex(
    "(\\d+(?:\\.\\d+)?)(\\s*)(元|笔|天|次|条|个|件|分钟|小时|秒|步|页|km|kg|%)?"
)

@Composable
private fun emphasizeNumbers(summary: String): AnnotatedString {
    val numberColor = MaterialTheme.colorScheme.primary
    val unitColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    return buildAnnotatedString {
        var last = 0
        for (m in SUMMARY_NUMBER.findAll(summary)) {
            append(summary.substring(last, m.range.first))
            withStyle(
                SpanStyle(
                    color = numberColor,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                )
            ) {
                append(m.groupValues[1])
            }
            append(m.groupValues[2])
            val unit = m.groupValues[3]
            if (unit.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        color = unitColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal
                    )
                ) {
                    append(unit)
                }
            }
            last = m.range.last + 1
        }
        append(summary.substring(last))
    }
}

/**
 * 空状态 —— 一句人话 + 一条路
 *
 * 不是「暂无数据」，而是告诉用户下一步该做什么：
 * 去聊天页说一句话，第一个插件就有了。
 */
@Composable
private fun EmptyHint() {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(AppRadius.Large),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Text(
                text = "这里还空着",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = themedWeight(FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = "去聊天页跟它说一句，它就能造出第一个插件。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 加载态 —— 说人话，不要干转圈
 */
@Composable
private fun LoadingHint() {
    Text(
        text = "正在把工作区铺开…",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = Spacing.sm)
    )
}

/**
 * 提醒折叠区
 *
 * agent 自己排的 timer（可以好几个）和事件提醒放在同一张卡里 ——
 * 对用户来说它们都是「它记着、到点会来找我」的事。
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

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        radius = AppCardTokens.RadiusLarge
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.NotificationsNone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(Spacing.sm))
                Text(
                    text = "它记着的提醒",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(Spacing.sm))
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "收起提醒" else "展开提醒",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(animationSpec = androidx.compose.animation.core.tween(220)) +
                    androidx.compose.animation.expandVertically(
                        animationSpec = androidx.compose.animation.core.tween(220)
                    ),
                exit = fadeOut(animationSpec = androidx.compose.animation.core.tween(180)) +
                    androidx.compose.animation.shrinkVertically(
                        animationSpec = androidx.compose.animation.core.tween(180)
                    )
            ) {
                Column {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    Column(modifier = Modifier.padding(vertical = Spacing.sm)) {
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
}

/** 一条提醒：左边是它记着的事，右边是下次找你的时间 */
@Composable
private fun ReminderRow(title: String, timeText: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = timeText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
