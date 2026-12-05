package com.mobius.agent.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.ai.StickerCatalog
import com.mobius.agent.ai.StickerMarker
import com.mobius.agent.data.local.entity.ChatConversationEntity
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.ui.components.AmbientHalo
import com.mobius.agent.ui.components.FishCanvas
import androidx.compose.ui.window.Dialog
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.plugin.PluginRenderer
import com.mobius.agent.ui.components.TypewriterText
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.Spacing
import com.mobius.agent.ui.theme.themedWeight
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.sin

/**
 * 对话界面
 *
 * 取代原统计页：这里是大肥鱼与用户的聊天窗口。
 * 顶部展示大肥鱼当前状态（好感度 / 饱腹度 / 情绪），
 * 底部是输入框，右上角有「让大肥鱼说点什么」与「清空」两个操作。
 */
@Composable
fun ChatScreen(
    onOpenPersona: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val currentConversationId by viewModel.currentConversationId.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val hapticFeedback = LocalHapticFeedback.current

    // 对话记录抽屉：翻旧对话 / 删掉不要的
    var showHistory by remember { mutableStateOf(false) }

    // 系统照片选择器 —— 零运行时权限，选不到相册的其他内容
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            // 先挂到输入框，用户可以继续写配文再一起发
            viewModel.attachImage(uri)
        }
    }

    // 新消息或流式文本变化时滚到底
    //
    // 不要用 messages.size 当 index 算：列表前面还有「未配置」「记忆候选」
    // 这些条件项，算出来的位置本来就不准；直接滚到末尾，越界时 LazyList 会夹到最后一项。
    LaunchedEffect(messages.size, uiState.streamingText, uiState.isReplying) {
        if (messages.isNotEmpty() || uiState.streamingText.isNotEmpty() || uiState.isReplying) {
            listState.animateScrollToItem(Int.MAX_VALUE)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // ── 顶部：大肥鱼状态条 ──
        ChatHeader(
            fishName = uiState.fishName,
            onOpenPersona = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenPersona()
            },
            onNewConversation = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.startNewConversation()
            },
            onOpenHistory = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                showHistory = true
            }
        )

        // ── 消息列表 ──
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                horizontal = Spacing.lg,
                vertical = Spacing.md
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // 未配置 API 时的引导
            if (!uiState.isConfigured) {
                item {
                    NotConfiguredCard(onOpenAiSettings = onOpenAiSettings)
                }
            }

            // 空对话时的欢迎语
            // 撑满一屏并居中 —— 大肥鱼落在页面正中，而不是贴着顶部
            if (messages.isEmpty()) {
                item {
                    WelcomeCard(
                        modifier = if (uiState.isConfigured) {
                            Modifier.fillParentMaxSize()
                        } else {
                            Modifier
                        }
                    )
                }
            }

            // 候选记忆提示：大肥鱼想记住某件事，等用户点头
            if (uiState.pendingMemoryCount > 0) {
                item {
                    PendingMemoryBanner(
                        count = uiState.pendingMemoryCount,
                        onClick = onOpenMemory
                    )
                }
            }

            items(messages, key = { it.id }) { message ->
                ChatBubble(message, onConfirmProposal = { proposal ->
                    viewModel.confirmProposal(proposal.id, proposal.name, proposal.reason)
                }, onDismissProposal = { proposal ->
                    viewModel.dismissProposal(proposal.id, proposal.name)
                })
            }

            // 流式输出中的气泡
            if (uiState.streamingText.isNotEmpty()) {
                item {
                    ChatBubble(
                        ChatMessageEntity(
                            role = "FISH",
                            content = uiState.streamingText,
                            kind = "CHAT"
                        ),
                        isStreaming = true
                    )
                }
            }

            // 等待首个 token 时的加载态
            if (uiState.isReplying && uiState.streamingText.isEmpty()) {
                item { TypingIndicator(isWorking = uiState.isWorking) }
            }
        }

        // ── 错误提示 ──
        // 一行飘着的灰字太像日志了 —— 给它一张淡珊瑚底的卡片，
        // 让「出错了」这件事体面地出现在对话里。
        AnimatedVisibility(
            visible = uiState.errorMessage != null,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180))
        ) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(AppRadius.Control),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            ) {
                Text(
                    text = uiState.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(
                        horizontal = Spacing.md,
                        vertical = Spacing.sm
                    )
                )
            }
        }

        // ── 底部输入区 ──
        ChatInputBar(
            input = uiState.input,
            isReplying = uiState.isReplying,
            canSend = uiState.canSend,
            onInputChange = viewModel::updateInput,
            onSend = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.send()
            },
            onStop = viewModel::stopReplying,
            onTriggerProactive = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.triggerProactive()
            },
            onPickImage = {
                // 系统照片选择器：零运行时权限，用户只交出自己选中的那一张
                photoPicker.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            pendingImageUri = uiState.pendingImageUri,
            onRemoveImage = viewModel::removePendingImage
        )
    }

    // ── 对话记录抽屉 ──
    if (showHistory) {
        ConversationHistorySheet(
            conversations = conversations,
            currentId = currentConversationId,
            onDismiss = { showHistory = false },
            onSelect = { id ->
                showHistory = false
                viewModel.switchConversation(id)
            },
            onDelete = { id -> viewModel.deleteConversation(id) }
        )
    }
}

/**
 * 顶部状态条
 *
 * 显示**名字**而不是称号 —— 名字是用户起的，是"我们之间"的凭证；
 * 称号是系统给的里程碑，放在档案卡里更合适。
 * 副标题给状态语义，不给「好感度 10 · 饱腹 70」这种内部数值。
 *
 * 图标层次：三颗图标里只有「人格卡」是主色（那是关于"她是谁"的入口），
 * 另外两颗（历史 / 新对话）是中性灰 —— 三个一样亮就没有层次了。
 * 底部一根发丝线把顶栏和消息列表分开。
 */
@Composable
private fun ChatHeader(
    fishName: String,
    onOpenPersona: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenHistory: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 大肥鱼头像（缩略）
                // 底衬用主色低透明度的圆，而不是灰块 —— 灰块让头像看起来像张贴纸。
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    FishCanvas(
                        state = "idle",
                        modifier = Modifier.fillMaxSize(),
                        useVideo = false
                    )
                }

                Spacer(modifier = Modifier.width(Spacing.md))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fishName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = themedWeight(FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = onOpenHistory) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = "对话记录",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // 「开启新对话」：旧对话归档，她还记得聊过什么
                IconButton(onClick = onNewConversation) {
                    Icon(
                        imageVector = Icons.Filled.AddComment,
                        contentDescription = "开启新对话",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // 人格卡：这颗是主色 —— 它是「关于她」的唯一入口
                IconButton(onClick = onOpenPersona) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = "人格卡",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )
        }
    }
}

/**
 * 一条插件提案
 *
 * agent 发现用户可能需要某个功能时，会先提出来 —— **用户点「让它做」之后**它才会去造。
 */
private data class PluginProposal(
    val id: String,
    val name: String,
    val reason: String,
    val plan: String
)

/** 提案标记：`⟦plugin-proposal:{...}⟧` */
private val PROPOSAL_PATTERN = Regex("⟦plugin-proposal:(\\{.*?\\})⟧", RegexOption.DOT_MATCHES_ALL)

/**
 * 「事情发生了」的消息类型
 *
 * 这些不是对话，是系统事件（专注结束、投喂完成、被拦截、睡醒、读后感）。
 * 渲染上要和聊天分开：居中、不带头像、字号更小 ——
 * 否则一屏里全是「谁在说话」，用户读不出节奏。
 */
private val EVENT_KINDS = setOf(
    "FOCUS_END",
    "FEED",
    "BLOCKED",
    "SLEEP",
    "READ_REPORT"
)

/** 从消息正文里拆出提案（并把标记从正文里去掉） */
private fun splitProposal(content: String): Pair<String, PluginProposal?> {
    val match = PROPOSAL_PATTERN.find(content) ?: return content to null
    val proposal = runCatching { JSONObject(match.groupValues[1]) }.getOrNull()?.let {
        PluginProposal(
            id = it.optString("id"),
            name = it.optString("name"),
            reason = it.optString("reason"),
            plan = it.optString("plan")
        )
    }
    return content.replace(match.value, "").trim() to proposal
}

/**
 * 单条消息气泡
 */
@Composable
private fun ChatBubble(
    message: ChatMessageEntity,
    isStreaming: Boolean = false,
    onConfirmProposal: (PluginProposal) -> Unit = {},
    onDismissProposal: (PluginProposal) -> Unit = {}
) {
    val isUser = message.role == "USER"
    // 主动开口的消息用一行极轻的标记 + 一层主色描边区分：
    // 一眼能看出「这是她自己起的头」，但绝不喧哗。
    val isProactive = message.kind == "PROACTIVE"
    // 事件提醒：专注结束、投喂完成这类「事情发生了」——
    // 不是对话，所以居中、不占头像位、字号更小。
    val isEvent = message.kind in EVENT_KINDS
    val context = androidx.compose.ui.platform.LocalContext.current

    // 流式输出时，模型正在打的字里可能含表情标记
    // （[表情:st_xxx]）。直接显示会让用户看到这串符号被逐字打出来，
    // 所以渲染前先剥掉。等回复结束、消息落库后，
    // 正文里本来就没有标记了。
    val displayText = remember(message.content, isStreaming) {
        if (isStreaming) StickerMarker.stripMarkers(message.content) else message.content
    }

    // 插件提案：正文里带一个标记，渲染成一张可确认的卡片
    val (textWithoutProposal, proposal) = remember(message.content) {
        splitProposal(message.content)
    }

    // 事件提醒：居中的一条窄条 —— 它是「通知」，不是「谁在说话」
    if (isEvent) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(AppRadius.Bubble),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                ),
                modifier = Modifier.widthIn(max = 280.dp)
            ) {
                Text(
                    text = textWithoutProposal,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(
                        horizontal = Spacing.md,
                        vertical = Spacing.sm
                    )
                )
            }
        }
        return
    }

    // 表情包：用模型自己选的那张（存在 action 字段里）。
    // 模型没选就不显示 —— 她自己读懂清单后决定用不用。
    // seed 用消息 id，保证同一条消息每次重组都是同一张脸，不会闪。
    val sticker = remember(message.action, isUser) {
        if (isUser) null
        else StickerMarker.resolve(message.action)
    }
    val stickerBitmap = remember(sticker, message.id) {
        sticker?.let { StickerCatalog.load(context, it, message.id.toInt()) }
    }
    // 这张取不到时退到同情绪的无文字大立绘（st_{情绪}_big）——
    // 情绪对得上，比随便换一张别的情绪强。
    val fallbackBitmap = remember(sticker, stickerBitmap) {
        if (stickerBitmap != null) null
        else sticker?.let { s ->
            StickerCatalog.bigFallback(s)?.let { StickerCatalog.load(context, it) }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            FishAvatar()
            Spacer(modifier = Modifier.width(Spacing.sm))
        }

        Column(
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            if (isProactive) {
                // 「她先开口」：一个小圆点 + 一行极轻的字
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(
                        start = Spacing.xs,
                        bottom = Spacing.xs
                    )
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.75f))
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(
                        text = "她先开口",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                    )
                }
            }

            // 表情包：在气泡上方显示大肥鱼的表情
            // 优先用模型自己选的那张（stickerBitmap），
            // 没有才退到同情绪的无文字大表情（fallbackBitmap）
            //
            // 流式过程中不显示：此时正文还在打字，表情包会突然冒出来，
            // 而且模型可能选了几次才定稿。回复结束再一次性给出。
            val shownBitmap = if (isStreaming) null else (stickerBitmap ?: fallbackBitmap)
            if (shownBitmap != null) {
                Image(
                    bitmap = shownBitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .size(120.dp)
                        .padding(bottom = Spacing.xs)
                )
            }

            // 用户发的图：气泡里重画一遍（文件在私有目录，长期可读）
            val imagePath = message.imageUri
            if (!imagePath.isNullOrBlank()) {
                val bitmap = remember(imagePath) {
                    runCatching { android.graphics.BitmapFactory.decodeFile(imagePath) }.getOrNull()
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "发给它看的图",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .widthIn(max = 200.dp)
                            .heightIn(max = 240.dp)
                            .clip(RoundedCornerShape(AppRadius.Control))
                            .padding(bottom = Spacing.xs)
                    )
                }
            }

            // 气泡：圆角 18dp，尾巴那一角收到 8dp ——
            // 用户在右（右下角收口），大肥鱼在左（左下角收口）。
            // 方向和直觉一致，不用读也知道自己说了什么。
            Surface(
                color = when {
                    isUser -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    isProactive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(
                    topStart = AppRadius.Bubble,
                    topEnd = AppRadius.Bubble,
                    bottomStart = if (isUser) AppRadius.Bubble else AppRadius.Small,
                    bottomEnd = if (isUser) AppRadius.Small else AppRadius.Bubble
                ),
                border = if (isProactive) {
                    androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                    )
                } else {
                    null
                }
            ) {
                // 流式回复用打字机效果（规范 4）：
                // 每个字符 blur(6px) 渐显，单字 120ms，字间错开 30ms
                if (isStreaming) {
                    TypewriterText(
                        text = displayText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(
                            horizontal = Spacing.md,
                            vertical = Spacing.sm
                        )
                    )
                } else {
                    Text(
                        text = textWithoutProposal,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(
                            horizontal = Spacing.md,
                            vertical = Spacing.sm
                        )
                    )
                }
            }

            // 提案卡片：用户点「让它做」，agent 才会去造这个插件
            proposal?.let { item ->
                ProposalCard(
                    proposal = item,
                    onConfirm = { onConfirmProposal(item) },
                    onDismiss = { onDismissProposal(item) }
                )
            }
        }
    }
}

/**
 * 提案卡片
 *
 * 「要不要给你造一个？」—— 只有用户点了「让它做」，agent 才会动手。
 */
@Composable
private fun ProposalCard(
    proposal: PluginProposal,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier
            .widthIn(max = 280.dp)
            .padding(top = Spacing.sm),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(AppRadius.Control),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
        )
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Text(
                text = "「${proposal.name}」",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = themedWeight(FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (proposal.reason.isNotBlank()) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = proposal.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (proposal.plan.isNotBlank()) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = proposal.plan,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                )
            }
            Spacer(modifier = Modifier.height(Spacing.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                TextButton(onClick = onConfirm) {
                    Text("让它做", color = MaterialTheme.colorScheme.primary)
                }
                TextButton(onClick = onDismiss) {
                    Text("先不用", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * 等待首个 token 的加载态
 *
 * 不是一根干巴巴的转圈：头像在轻轻呼吸，气泡里三点依次浮起，
 * 旁边轮流冒出一句它此刻在干嘛 —— 等待的几秒也像它真的在旁边。
 */
@Composable
private fun TypingIndicator(isWorking: Boolean = false) {
    // 工作中固定一句话；其它等待穿插日常些的句子，每 3.6s 换一句。
    // 这里刻意不展示具体步骤 / 工具名 —— 用户只看得到「在做事」，看不到执行链。
    val waitingLines = remember(isWorking) {
        if (isWorking) {
            listOf("大肥鱼工作中…")
        } else {
            listOf(
                "大肥鱼思考中…",
                "大肥鱼在翻记忆…",
                "大肥鱼打个草稿…",
                "大肥鱼发会儿呆…",
                "大肥鱼摸会儿鱼…",
                "大肥鱼马上来…"
            )
        }
    }
    var lineIndex by remember(isWorking) { mutableIntStateOf(0) }
    LaunchedEffect(isWorking) {
        lineIndex = 0
        while (waitingLines.size > 1) {
            // 3.6s 换一句：太快的切换像在刷进度条，反而催人
            delay(3600)
            lineIndex = (lineIndex + 1) % waitingLines.size
        }
    }

    // 头像呼吸：幅度很小，只让画面有点活气
    val avatarPulse = rememberInfiniteTransition(label = "typingAvatar")
    val avatarScale by avatarPulse.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typingAvatarScale"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        FishAvatar(
            modifier = Modifier.graphicsLayer {
                scaleX = avatarScale
                scaleY = avatarScale
            }
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(
                topStart = AppRadius.Bubble,
                topEnd = AppRadius.Bubble,
                bottomStart = AppRadius.Small,
                bottomEnd = AppRadius.Bubble
            ),
            modifier = Modifier.animateContentSize()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WaveDots()
                Spacer(modifier = Modifier.width(Spacing.sm))
                AnimatedContent(
                    targetState = lineIndex,
                    transitionSpec = {
                        (fadeIn(tween(200)) + slideInVertically { it / 2 }) togetherWith
                            (fadeOut(tween(140)) + slideOutVertically { -it / 2 })
                    },
                    label = "typingLine"
                ) { index ->
                    // 阶段切换时列表长度会变（工作中 1 条 / 其它 6 条），
                    // 退场动画里可能还拿着旧下标 —— 这里必须安全取值，否则会越界崩溃。
                    Text(
                        text = waitingLines.getOrNull(index) ?: waitingLines.first(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 三个依次浮起的小点，像一个很轻的呼吸波 */
@Composable
private fun WaveDots() {
    val transition = rememberInfiniteTransition(label = "typingDots")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "typingDotsProgress"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        repeat(3) { index ->
            // 相位错开，形成从左往右扫过的小波
            val wave = sin(progress * 2f * PI.toFloat() - index * 1.1f)
            val lift = (wave + 1f) / 2f // 0..1
            Box(
                modifier = Modifier
                    .offset(y = (-4f * lift).dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f + 0.45f * lift)
                    )
            )
        }
    }
}

/** 聊天里复用的小头像：等待态和普通气泡用同一张脸 */
@Composable
private fun FishAvatar(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center
    ) {
        FishCanvas(
            state = "idle",
            modifier = Modifier.fillMaxSize(),
            useVideo = false
        )
    }
}

/**
 * 未配置 API 的引导条
 *
 * 旧版是一整块灰底大卡片，视觉权重压过了大肥鱼本身 ——
 * 用户进来第一眼看到的是"你还没配 API"，而不是"我在这儿"。
 *
 * 改成一条轻量提示：一行话 + 一个文字链接，安静地待着。
 */
@Composable
private fun NotConfiguredCard(onOpenAiSettings: () -> Unit) {
    val hapticFeedback = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(AppRadius.Control)
            )
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Key,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = "还没连上脑子",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "去配置",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenAiSettings()
            }
        )
    }
}

/**
 * 候选记忆提示条
 *
 * 大肥鱼从你说的话里捡到了可能值得记的事，先放着。
 * 你点头它才真的记住 —— 假装记住了比没记住更伤。
 */
@Composable
private fun PendingMemoryBanner(count: Int, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f),
        shape = RoundedCornerShape(AppRadius.Control),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "大肥鱼想记住 $count 件事",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "去看看",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * 空对话时的欢迎语
 *
 * 只有形象 + 一句话。不放副标题、不放合规说明 ——
 * 留白本身就把视线落到中间那条鱼上。
 * 合规提示已挪到设置页底部（见 `SettingsScreen`）。
 */
@Composable
private fun WelcomeCard(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 16.dp)
        ) {
            // 光晕托底：让大肥鱼从空白的对话区里"浮"出来
            Box(
                modifier = Modifier.size(200.dp),
                contentAlignment = Alignment.Center
            ) {
                AmbientHalo(
                    modifier = Modifier.size(190.dp),
                    diameter = 190.dp
                )
                FishCanvas(
                    state = "idle",
                    modifier = Modifier.size(160.dp),
                    useVideo = false
                )
            }
            Spacer(modifier = Modifier.height(Spacing.lg))
            Text(
                text = "我是吃白饭的大肥鱼",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = themedWeight(FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = "不找我聊天也行，反正我也在摸鱼。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 底部输入区
 *
 * 层次从左到右：
 * 两颗「安静」图标（让她先开口 / 发图）→ 输入框 → 一颗实心发送键。
 * 发送键是唯一的高亮 —— 一屏只有一个明确的落点。
 * 正在回复时，同一颗键变成「停止」，位置不变，手感不变。
 */
@Composable
private fun ChatInputBar(
    input: String,
    isReplying: Boolean,
    canSend: Boolean,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onTriggerProactive: () -> Unit,
    onPickImage: () -> Unit,
    pendingImageUri: android.net.Uri?,
    onRemoveImage: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )

            // 图片先挂在这里，配文可以继续改，最后一起发
            if (pendingImageUri != null) {
                PendingImageCard(
                    uri = pendingImageUri,
                    onRemove = onRemoveImage
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                verticalAlignment = Alignment.Bottom
            ) {
            // 让大肥鱼主动开口
            QuietIconButton(
                imageVector = Icons.Filled.Chat,
                contentDescription = "让大肥鱼说点什么",
                enabled = !isReplying,
                onClick = onTriggerProactive
            )

            // 发图给她看（系统照片选择器，不申请任何权限）
            QuietIconButton(
                imageVector = Icons.Filled.AddPhotoAlternate,
                contentDescription = "发一张图给它看",
                enabled = !isReplying,
                onClick = onPickImage
            )

            Spacer(modifier = Modifier.width(Spacing.xs))

            SoftTextField(
                value = input,
                onValueChange = onInputChange,
                label = null,
                modifier = Modifier.weight(1f),
                placeholder = "跟大肥鱼说点什么…",
                minLines = 1,
                maxLines = 4
            )

            Spacer(modifier = Modifier.width(Spacing.sm))

            if (isReplying) {
                // 停止：同一颗键、同一个位置 —— 用户不用重新找
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = onStop),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = "停止",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else {
                // 发送：可发时实心主色，不可用时是一枚安静的灰圆
                val sendEnabled = canSend
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (sendEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        )
                        .clickable(enabled = sendEnabled, onClick = onSend),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "发送",
                        tint = if (sendEnabled) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            }
        }
    }
}

/**
 * 安静的图标按钮
 *
 * 不画实心块，只在图标背后垫一层很淡的圆底 ——
 * 它们是辅助动作，不该跟发送键抢注意力。
 * 禁用时连底色一起淡掉。
 */
@Composable
private fun QuietIconButton(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(
                if (enabled) {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                } else {
                    Color.Transparent
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = if (enabled) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
            },
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * 待发送图片的预览卡
 *
 * 之前只是一行「已添加一张图片」的文字 —— 用户根本不知道选了什么。
 * 现在给一张真正的小缩略图卡片，右上角一个 × 去掉它。
 */
@Composable
private fun PendingImageCard(
    uri: android.net.Uri,
    onRemove: () -> Unit
) {
    val thumbnail = rememberUriThumbnail(uri)
    Box(
        modifier = Modifier.padding(
            start = Spacing.lg,
            end = Spacing.lg,
            top = Spacing.sm
        )
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(AppRadius.Control))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = "待发送的图片",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.AddPhotoAlternate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            // 移除角标
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "移除图片",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

/**
 * 读取待发送图片的缩略图
 *
 * inSampleSize 取 4：不整张塞进内存，也够看清画面。
 * 解码放在 IO 线程，不卡输入框。
 */
@Composable
private fun rememberUriThumbnail(uri: android.net.Uri): androidx.compose.ui.graphics.ImageBitmap? {
    val context = androidx.compose.ui.platform.LocalContext.current
    val bitmap by androidx.compose.runtime.produceState<
        androidx.compose.ui.graphics.ImageBitmap?
    >(initialValue = null, uri) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                val options = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = 4
                }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream, null, options)
                }?.asImageBitmap()
            }.getOrNull()
        }
    }
    return bitmap
}

/**
 * 对话记录抽屉
 *
 * 用户的诉求：「可以开启新的对话，但大肥鱼记忆是连贯的，
 * 开启新对话只是让用户比较好的归档而已」。
 * 所以这里给三件事：
 * - 看旧对话（点一条切回去）
 * - 删掉不要的（连带这段对话里大肥鱼记住的事一起删）
 * - 明确告诉她「删了就是真删」
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationHistorySheet(
    conversations: List<ChatConversationEntity>,
    currentId: Long,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    var pendingDelete by remember { mutableStateOf<ChatConversationEntity?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "对话记录",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = themedWeight(FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "开新对话不会让它失忆 —— 旧对话只是归档，它还记得聊过什么。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (conversations.isEmpty()) {
                Text(
                    text = "还没有对话记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(conversations, key = { it.id }) { conversation ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelect(conversation.id) }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conversation.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (conversation.id == currentId) {
                                        themedWeight(FontWeight.SemiBold)
                                    } else {
                                        themedWeight(FontWeight.Normal)
                                    },
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                                Text(
                                    text = if (conversation.id == currentId) {
                                        "当前对话"
                                    } else {
                                        conversation.summary?.take(40)?.ifBlank { "—" } ?: "—"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            IconButton(onClick = { pendingDelete = conversation }) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "删除这段对话",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 二次确认：删了就是真删（消息 + 这段对话里抽出来的记忆一起消失）
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删掉这段对话？") },
            text = {
                Text("对话记录和这段对话里大肥鱼记住的事会一起消失，没法恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(target.id)
                    pendingDelete = null
                }) {
                    Text("删掉", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("算了")
                }
            }
        )
    }
}
