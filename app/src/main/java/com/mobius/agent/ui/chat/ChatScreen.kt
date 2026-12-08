package com.mobius.agent.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.ai.StickerCatalog
import com.mobius.agent.ai.StickerMarker
import com.mobius.agent.data.local.entity.ChatConversationEntity
import com.mobius.agent.data.local.entity.ChatMessageEntity
import com.mobius.agent.ui.components.AmbientHalo
import com.mobius.agent.ui.components.FishCanvas
import com.mobius.agent.ui.components.MobiusConfirmDialog
import androidx.compose.ui.window.Dialog
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.plugin.PluginRenderer
import com.mobius.agent.ui.components.TypewriterText
import com.mobius.agent.ui.theme.themedWeight
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/**
 * 对话界面
 *
 * 取代原统计页：这里是大肥鱼与用户的聊天窗口。
 * 顶部展示大肥鱼当前状态，底部是图片入口、输入框与发送操作；
 * 对话记录可从右上角历史入口查看。
 */
@Composable
fun ChatScreen(
    onOpenPersona: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val currentConversationId by viewModel.currentConversationId.collectAsStateWithLifecycle()
    val workingConversationIds by com.mobius.agent.ai.AgentWorkState.workingConversationIds
        .collectAsStateWithLifecycle()
    val isBackgroundWorking = currentConversationId in workingConversationIds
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val imeVisible = WindowInsets.ime.getBottom(density) > 0
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // 底栏图标行高 56dp、底部留白 8dp；72dp 预留让输入栏与它保持约 8dp，
        // 不再额外空出一截。仅作用于聊天页。
        val bottomSpace = if (imeVisible) 0.dp else 72.dp + navInset
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottomSpace)
        ) {
        // ── 顶部：大肥鱼状态条 ──
        ChatHeader(
            fishName = uiState.fishName,
            isWorking = isBackgroundWorking,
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
        // 壁纸只铺在对话内容区，不延伸到顶栏、输入栏和底部导航；
        // 直接画在 LazyColumn 底层，固定不动，也不改变列表测量与滚动结构。
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // Crop 的超出部分不能画到顶栏、输入栏和底栏上。
                .clipToBounds()
                .paint(
                    painter = painterResource(com.mobius.agent.R.drawable.chat_sea),
                    sizeToIntrinsics = false,
                    contentScale = ContentScale.Crop
                ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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

            items(messages, key = { it.id }) { message ->
                ChatBubble(
                    message,
                    onConfirmProposal = { proposal, updatedContent ->
                        viewModel.confirmProposal(
                            message.id, proposal.id, proposal.name, updatedContent
                        )
                    },
                    onDismissProposal = { proposal, updatedContent ->
                        viewModel.dismissProposal(
                            message.id, proposal.id, proposal.name, updatedContent
                        )
                    }
                )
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
        AnimatedVisibility(
            visible = uiState.errorMessage != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Text(
                text = uiState.errorMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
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
            onPickImage = {
                // 系统照片选择器：零运行时权限，用户只交出自己选中的那一张
                photoPicker.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            hasPendingImage = uiState.pendingImageUri != null,
            onRemoveImage = viewModel::removePendingImage
        )
        }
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
 */
@Composable
private fun ChatHeader(
    fishName: String,
    isWorking: Boolean,
    onOpenPersona: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenHistory: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 大肥鱼头像（缩略）
            // 底衬用主色低透明度的圆，而不是灰块 —— 灰块让头像看起来像张贴纸。
            Box(
                modifier = Modifier
                    .size(44.dp)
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

            Spacer(modifier = Modifier.size(10.dp))

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = fishName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = themedWeight(FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = isWorking,
                    enter = fadeIn(tween(180)) + scaleIn(
                        initialScale = 0.86f,
                        animationSpec = tween(220)
                    ),
                    exit = fadeOut(tween(140)) + scaleOut(
                        targetScale = 0.88f,
                        animationSpec = tween(160)
                    )
                ) {
                    WorkingTitlePill()
                }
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
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(onClick = onOpenPersona) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = "人格卡",
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun WorkingTitlePill() {
    val transition = rememberInfiniteTransition(label = "working_pill")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "working_pill_phase"
    )
    Row(
        modifier = Modifier
            .padding(start = 7.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.09f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { index ->
            val alpha = 0.35f + 0.55f * (0.5f + 0.5f * sin((phase * 2f * PI) - index * 0.65f)).toFloat()
            Box(
                modifier = Modifier
                    .padding(horizontal = 1.5.dp)
                    .size(4.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = "工作版",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/** 一条等待用户确认的插件提案。 */
private data class PluginProposal(
    val id: String,
    val name: String,
    val reason: String,
    val plan: String,
    val status: String? = null
)

/** 提案标记：`⟦plugin-proposal:{...}⟧` */
private val PROPOSAL_PATTERN = Regex("⟦plugin-proposal:(\\{.*?\\})⟧", RegexOption.DOT_MATCHES_ALL)

/** 从消息正文里拆出提案，并把内部标记从气泡正文中去掉。 */
private fun splitProposal(content: String): Pair<String, PluginProposal?> {
    val match = PROPOSAL_PATTERN.find(content) ?: return content to null
    val proposal = runCatching { JSONObject(match.groupValues[1]) }.getOrNull()?.let {
        PluginProposal(
            id = it.optString("id"),
            name = it.optString("name"),
            reason = it.optString("reason"),
            plan = it.optString("plan"),
            status = it.optString("status").takeIf { status ->
                status == "accepted" || status == "dismissed"
            }
        )
    }
    return content.replace(match.value, "").trim() to proposal
}

/** 把用户的选择写回原提案标记；不新增聊天消息。 */
internal fun markProposalStatus(content: String, status: String): String {
    val match = PROPOSAL_PATTERN.find(content) ?: return content
    val marker = runCatching {
        JSONObject(match.groupValues[1]).put("status", status).toString()
    }.getOrNull() ?: return content
    return content.replaceRange(match.range, "⟦plugin-proposal:$marker⟧")
}

/**
 * 单条消息气泡
 */
@Composable
private fun ChatBubble(
    message: ChatMessageEntity,
    isStreaming: Boolean = false,
    onConfirmProposal: (PluginProposal, String) -> Unit = { _, _ -> },
    onDismissProposal: (PluginProposal, String) -> Unit = { _, _ -> }
) {
    val isUser = message.role == "USER"
    // 主动开口的消息用左侧色带标记，让用户一眼看出这是大肥鱼自己发起的
    val isProactive = message.kind == "PROACTIVE"
    val context = androidx.compose.ui.platform.LocalContext.current

    // 流式输出时，模型正在打的字里可能含表情标记
    // （[表情:st_xxx]）。直接显示会让用户看到这串符号被逐字打出来，
    // 所以渲染前先剥掉。等回复结束、消息落库后，
    // 正文里本来就没有标记了。
    val displayText = remember(message.content, isStreaming) {
        if (isStreaming) StickerMarker.stripMarkers(message.content) else message.content
    }
    val (textWithoutProposal, proposal) = remember(message.content) {
        splitProposal(message.content)
    }
    // 先立刻锁住按钮，再等 Room 的新内容流回来；连点不会发多封确认。
    var immediateProposalStatus by remember(message.id) { mutableStateOf<String?>(null) }
    val visibleProposal = proposal?.let {
        it.copy(status = immediateProposalStatus ?: it.status)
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
            Spacer(modifier = Modifier.size(8.dp))
        }

        Column(
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = 260.dp)
        ) {
            if (isProactive) {
                Text(
                    text = "大肥鱼主动说",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = 4.dp, bottom = 3.dp)
                )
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
                        .padding(bottom = 4.dp)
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
                            .clip(RoundedCornerShape(14.dp))
                            .padding(bottom = 4.dp)
                    )
                }
            }

            if (textWithoutProposal.isNotBlank()) {
                Surface(
                    color = if (isUser) {
                        // 原来的 12% 主色透明气泡在纯白背景上呈 #E5ECF1。
                        // 现在背后是海景，直接透明叠色会偏蓝；先与主题背景
                        // 合成不透明色，恢复无壁纸时的原样。
                        MaterialTheme.colorScheme.primary
                            .copy(alpha = 0.12f)
                            .compositeOver(MaterialTheme.colorScheme.background)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = 16.dp,
                        bottomStart = if (isUser) 16.dp else 5.dp,
                        bottomEnd = if (isUser) 5.dp else 16.dp
                    )
                ) {
                    // 流式回复用打字机效果（规范 4）：
                    // 每个字符 blur(6px) 渐显，单字 120ms，字间错开 30ms
                    if (isStreaming) {
                        TypewriterText(
                            text = displayText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    } else {
                        Text(
                            text = textWithoutProposal,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            visibleProposal?.let { item ->
                ProposalCard(
                    proposal = item,
                    onConfirm = {
                        if (item.status == null) {
                            immediateProposalStatus = "accepted"
                            onConfirmProposal(item, markProposalStatus(message.content, "accepted"))
                        }
                    },
                    onDismiss = {
                        if (item.status == null) {
                            immediateProposalStatus = "dismissed"
                            onDismissProposal(item, markProposalStatus(message.content, "dismissed"))
                        }
                    }
                )
            }
        }
    }
}

/** 插件推荐卡：确认后才创建；拒绝只改变卡片自身，不产生新消息。 */
@Composable
private fun ProposalCard(
    proposal: PluginProposal,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier
            .widthIn(min = 236.dp, max = 260.dp)
            .padding(top = 7.dp)
            .animateContentSize(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        ),
        tonalElevation = 1.dp,
        shadowElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(modifier = Modifier.width(9.dp))
                Column {
                    Text(
                        text = "插件建议",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                    )
                    Text(
                        text = proposal.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = themedWeight(FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (proposal.reason.isNotBlank()) {
                Spacer(modifier = Modifier.height(9.dp))
                Text(
                    text = proposal.reason,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (proposal.plan.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = proposal.plan,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
            )
            Spacer(modifier = Modifier.height(10.dp))

            when (proposal.status) {
                "accepted" -> ProposalHandledRow(
                    text = "已确认，接下来交给它",
                    accepted = true
                )

                "dismissed" -> ProposalHandledRow(
                    text = "好，先不添加",
                    accepted = false
                )

                else -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProposalActionButton(
                        text = "先不用",
                        primary = false,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    ProposalActionButton(
                        text = "让它做",
                        primary = true,
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProposalActionButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val container by animateColorAsState(
        targetValue = when {
            primary && pressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.82f)
            primary -> MaterialTheme.colorScheme.primary
            pressed -> MaterialTheme.colorScheme.surfaceVariant
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
        },
        animationSpec = tween(120),
        label = "proposal_button_container"
    )
    val contentColor = if (primary) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "proposal_button_scale"
    )

    Box(
        modifier = modifier
            .height(34.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(10.dp))
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = themedWeight(FontWeight.Medium),
            color = contentColor
        )
    }
}

@Composable
private fun ProposalHandledRow(text: String, accepted: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (accepted) Icons.Filled.CheckCircle else Icons.Filled.Close,
            contentDescription = null,
            tint = if (accepted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
            },
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
    // 工作中固定一句话；其它等待穿插日常些的句子，每 2s 换一句。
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
            delay(2000)
            lineIndex = (lineIndex + 1) % waitingLines.size
        }
    }

    // 头像呼吸：幅度很小，只让画面有点活气
    val avatarPulse = rememberInfiniteTransition(label = "typingAvatar")
    val avatarScale by avatarPulse.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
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
        Spacer(modifier = Modifier.size(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 5.dp, bottomEnd = 16.dp),
            modifier = Modifier.animateContentSize()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WaveDots()
                Spacer(modifier = Modifier.size(8.dp))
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
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        repeat(3) { index ->
            // 相位错开，形成从左往右扫过的小波
            val wave = sin(progress * 2f * PI.toFloat() - index * 1.1f)
            val lift = (wave + 1f) / 2f // 0..1
            Box(
                modifier = Modifier
                    .offset(y = (-5f * lift).dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f + 0.72f * lift)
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
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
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
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Key,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.size(8.dp))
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
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "我是吃白饭的大肥鱼",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = themedWeight(FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(6.dp))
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
 */
@Composable
private fun ChatInputBar(
    input: String,
    isReplying: Boolean,
    canSend: Boolean,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickImage: () -> Unit,
    hasPendingImage: Boolean,
    onRemoveImage: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Column {
            // 图片先挂在这里，配文可以继续改，最后一起发
            if (hasPendingImage) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 12.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.AddPhotoAlternate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "已添加一张图片",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onRemoveImage,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "移除图片",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
            // 发图给她看（系统照片选择器，不申请任何权限）
            IconButton(onClick = onPickImage, enabled = !isReplying) {
                Icon(
                    imageVector = Icons.Filled.AddPhotoAlternate,
                    contentDescription = "发一张图给它看",
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(22.dp)
                )
            }

            SoftTextField(
                value = input,
                onValueChange = onInputChange,
                label = null,
                modifier = Modifier.weight(1f),
                placeholder = "跟大肥鱼说点什么…",
                minLines = 1,
                maxLines = 4
            )

            Spacer(modifier = Modifier.size(6.dp))

            if (isReplying) {
                IconButton(onClick = onStop) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = "停止",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                IconButton(onClick = onSend, enabled = canSend) {
                    Icon(
                        imageVector = Icons.Filled.Send,
                        contentDescription = "发送",
                        tint = if (canSend) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            }
        }
    }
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
        MobiusConfirmDialog(
            title = "删掉这段对话？",
            message = "「${target.title.ifBlank { "这段对话" }}」的消息、工作记录，以及从这段对话里记住的事都会一起消失，没法恢复。",
            onDismiss = { pendingDelete = null },
            onConfirm = {
                onDelete(target.id)
                pendingDelete = null
            },
            cancelLabel = "算了",
            confirmLabel = "删掉"
        )
    }
}
