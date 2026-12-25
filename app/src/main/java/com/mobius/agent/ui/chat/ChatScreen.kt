package com.mobius.agent.ui.chat

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.border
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.paint
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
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
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.components.TypewriterText
import com.mobius.agent.ui.theme.themedWeight
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.BackHandler
import android.widget.Toast
import com.mobius.agent.util.MediaStoreSaver
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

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
    /**
     * 底栏此刻的显隐进度（0=完全收起，1=完全展开）
     *
     * 由 MainScreen 用键盘 inset 算好传进来，和底栏高度共用同一个值。
     * 不要再在这里叠一段 tween —— 两段动画错开就是「输入框先贴底、再被顶上去」的抖动来源。
     */
    bottomBarFraction: Float = 1f,
    /** 点气泡里的图片：交给 MainScreen 盖在整个页面最上层打开查看器 */
    onOpenImage: (String) -> Unit = {},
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
    val hasContent = messages.isNotEmpty() || uiState.streamingText.isNotEmpty() ||
        uiState.isReplying || uiState.isWorking || uiState.queuedOutgoing.isNotEmpty() ||
        uiState.activeUserBubble != null || uiState.queuedWaiting
    val density = androidx.compose.ui.platform.LocalDensity.current
    // 键盘高度要在组合期读成状态（WindowInsets.ime 是 @Composable 取值），
    // 再交给 snapshotFlow 逐帧观察 —— 键盘动画期间每一帧都会滚到底。
    val imeBottomState = androidx.compose.runtime.rememberUpdatedState(
        WindowInsets.ime.getBottom(density)
    )

    // 1) 来新消息（自己发的、它主动发的、落库的那条）：带动画滚到最新一条，
    //    用户第一时间就能看到。
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(Int.MAX_VALUE)
    }
    // 2) 流式输出：气泡在长高，必须**逐段钉住底部**（不用动画，否则每来一段都被打断），
    //    否则新吐出来的字会从输入框下面冒出来。
    LaunchedEffect(
        uiState.streamingText.length,
        uiState.isReplying,
        uiState.isWorking,
        uiState.queuedOutgoing.size,
        uiState.activeUserBubble != null,
        uiState.queuedWaiting
    ) {
        if (hasContent) listState.scrollToItem(Int.MAX_VALUE)
    }
    // 3) 键盘弹出 / 收起：视口高度每一帧都在变，同样要钉住底部，
    //    让最新那条始终停在输入框正上方（豆包 / 微信都是这个手感）。
    LaunchedEffect(listState, hasContent) {
        snapshotFlow { imeBottomState.value }
            .collect { if (hasContent) listState.scrollToItem(Int.MAX_VALUE) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // 底栏图标行高 56dp、底部留白 8dp；72dp 预留让输入栏与它保持约 8dp，
        // 不再额外空出一截。仅作用于聊天页。
        //
        // 留位直接跟着底栏的显隐进度走（键盘退多少就长回多少），
        // 不再单独跑一段 tween —— 否则底栏和留位各按自己的节奏动，输入框会先跳一下。
        val bottomSpace = (72.dp + navInset) * bottomBarFraction
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottomSpace)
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

            // 空对话时的欢迎语；刚发出第一条消息 / 排队中时不闪回欢迎页
            // 撑满一屏并居中 —— 大肥鱼落在页面正中，而不是贴着顶部
            if (messages.isEmpty() &&
                uiState.streamingText.isEmpty() &&
                !uiState.isReplying &&
                !uiState.isWorking &&
                uiState.queuedOutgoing.isEmpty() &&
                uiState.activeUserBubble == null &&
                !uiState.queuedWaiting
            ) {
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

            items(
                items = messages,
                key = { it.id },
                contentType = { it.role }
            ) { message ->
                ChatBubble(
                    message,
                    onImageClick = onOpenImage,
                    onConfirmProposal = { proposal, updatedContent ->
                        viewModel.confirmProposal(
                            message.id,
                            proposal.id,
                            proposal.name,
                            proposal.reason,
                            proposal.plan,
                            updatedContent,
                            // 标记 accepted 之前的原始卡片正文，中断时据此回退
                            originalContent = message.content
                        )
                    },
                    onDismissProposal = { proposal, updatedContent ->
                        viewModel.dismissProposal(
                            message.id, proposal.id, proposal.name, updatedContent
                        )
                    }
                )
            }

            // 刚开跑、用户消息还没落库时的临时气泡（避免排队气泡消失时闪一下）
            uiState.activeUserBubble?.let { bubble ->
                item(key = "active-user") {
                    ChatBubble(
                        ChatMessageEntity(
                            id = -bubble.token,
                            role = "USER",
                            content = bubble.text.ifBlank { if (bubble.hasImage) "（图片）" else "" },
                            kind = "CHAT"
                        )
                    )
                }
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

            // 等待首个 token 的加载态；后台 loop 在干活时也接着显示
            if ((uiState.isReplying || uiState.isWorking) && uiState.streamingText.isEmpty()) {
                item { TypingIndicator(isWorking = uiState.isWorking) }
            }

            // 已经发出、还在信箱排队的消息（例如别的会话正在回话时发来的）
            items(uiState.queuedOutgoing, key = { "queued-${it.token}" }) { queued ->
                ChatBubble(
                    ChatMessageEntity(
                        id = -queued.token,
                        role = "USER",
                        content = queued.text.ifBlank { if (queued.hasImage) "（图片）" else "" },
                        kind = "CHAT"
                    )
                )
            }

            // 当前会话的消息排在别的会话后面：一个气泡提示正在排队
            if (uiState.queuedWaiting) {
                item { TypingIndicator(queued = true) }
            }
        }

        // ── 造插件后台制作提示：只提示其它会话（原会话里已有「工作中」气泡，不再重复一条） ──
        AnimatedVisibility(
            visible = uiState.buildingPluginName != null &&
                uiState.buildingConversationId > 0L &&
                uiState.buildingConversationId != currentConversationId,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            val buildName = uiState.buildingPluginName.orEmpty()
            val originId = uiState.buildingConversationId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "「$buildName」正在原对话制作，你的消息会排队，完成后回复",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (originId > 0L) {
                    TextButton(
                        onClick = { viewModel.switchConversation(originId) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Text("查看", style = MaterialTheme.typography.labelLarge)
                    }
                }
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
            onStop = viewModel::onStopClicked,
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
                    useVideo = false,
                    decodeHeightPx = 192,
                    animate = false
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
            }

            IconButton(onClick = onOpenHistory) {
                Icon(
                    imageVector = Icons.Filled.History,
                    contentDescription = "对话记录",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            // 「开启新对话」：旧对话归档，它还记得聊过什么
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
    onImageClick: (String) -> Unit = {},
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
    // key 必须带 content：停止后卡片正文被回退成无状态原文时，本地临时 accepted 态也要跟着复位，
    // 否则 DB 已回退、UI 仍显示「已确认」，卡片看起来还是死的。
    var immediateProposalStatus by remember(message.id, message.content) {
        mutableStateOf<String?>(null)
    }
    val visibleProposal = proposal?.let {
        it.copy(status = immediateProposalStatus ?: it.status)
    }

    // 表情包：用模型自己选的那张（存在 action 字段里）。
    // 模型没选就不显示 —— 它自己读懂清单后决定用不用。
    val sticker = remember(message.action, isUser) {
        if (isUser) null
        else StickerMarker.resolve(message.action)
    }
    // 贴纸解码放到 IO 线程（带内存缓存）；槽位高度固定，滚动进出视口时布局不跳、主线程不卡。
    val stickerSlot = sticker != null && !isStreaming
    val stickerImage by produceState<ImageBitmap?>(
        initialValue = sticker?.let { StickerCatalog.peek(it.id)?.asImageBitmap() },
        sticker?.id,
        isStreaming
    ) {
        if (sticker != null && !isStreaming && value == null) {
            value = withContext(Dispatchers.IO) {
                val bitmap = StickerCatalog.load(context, sticker)
                    ?: StickerCatalog.bigFallback(sticker)?.let { StickerCatalog.load(context, it) }
                bitmap?.asImageBitmap()
            }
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
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                )
            }

            // 表情包：在气泡上方显示大肥鱼的表情
            // 优先用模型自己选的那张，没取到才退到同情绪的无文字大表情。
            //
            // 流式过程中不显示：此时正文还在打字，表情包会突然冒出来，
            // 而且模型可能选了几次才定稿。回复结束再一次性给出。
            // 固定占 120dp 高的槽位，贴纸异步加载完不会把下面的消息顶得跳一下。
            if (stickerSlot) {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .padding(bottom = 4.dp)
                ) {
                    stickerImage?.let { image ->
                        Image(
                            bitmap = image,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // 用户发的图：气泡里重画一遍（文件在私有目录，长期可读）
            // 先读图片头拿尺寸锁定占位大小，再在 IO 线程解码；滚动时不卡主线程也不跳布局。
            val imagePath = message.imageUri
            if (!imagePath.isNullOrBlank()) {
                val bounds = remember(imagePath) { MessageImageCache.bounds(imagePath) }
                val messageImage by produceState<ImageBitmap?>(
                    initialValue = MessageImageCache.peek(imagePath),
                    imagePath
                ) {
                    if (value == null) {
                        value = MessageImageCache.load(imagePath)
                    }
                }
                if (bounds != null && bounds[0] > 0 && bounds[1] > 0) {
                    val density = LocalDensity.current
                    val displaySize = remember(bounds[0], bounds[1], density) {
                        val maxW = with(density) { 200.dp.toPx() }
                        val maxH = with(density) { 240.dp.toPx() }
                        val srcW = bounds[0].toFloat()
                        val srcH = bounds[1].toFloat()
                        val scale = minOf(1f, maxW / srcW, maxH / srcH)
                        with(density) {
                            (srcW * scale).toDp() to (srcH * scale).toDp()
                        }
                    }
                    Box(
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .size(displaySize.first, displaySize.second)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onImageClick(imagePath) }
                    ) {
                        messageImage?.let { image ->
                            Image(
                                bitmap = image,
                                contentDescription = "发给它看的图",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

            // 只发图时库里存了占位正文「[图片]」—— 已经有图了，不再多画一行占位文字。
            // FISH 生图落库的是画面摘要（给历史检索用），气泡里图已经展示，同样不重复画注脚。
            val isGeneratedImageNote = !imagePath.isNullOrBlank() &&
                !isUser &&
                textWithoutProposal.trim()
                    .startsWith(com.mobius.agent.ai.FishBrain.GENERATED_IMAGE_NOTE_PREFIX)
            val hideImagePlaceholder = (!imagePath.isNullOrBlank() &&
                textWithoutProposal.trim() == com.mobius.agent.ai.FishBrain.IMAGE_PLACEHOLDER) ||
                isGeneratedImageNote
            if (textWithoutProposal.isNotBlank() && !hideImagePlaceholder) {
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
                        // 聊天气泡的文字必须能长按选中复制（标准聊天应用的基本能力）
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(
                                text = textWithoutProposal,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }

            visibleProposal?.let { item ->
                ProposalCard(
                    proposal = item,
                    onConfirm = {
                        if (item.status == null && immediateProposalStatus == null) {
                            immediateProposalStatus = "accepted"
                            onConfirmProposal(item, markProposalStatus(message.content, "accepted"))
                        }
                    },
                    onDismiss = {
                        if (item.status == null && immediateProposalStatus == null) {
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
/** 提案卡片配色 —— 和宣传片里的插件建议卡同一套：白底、蓝字、右对齐按钮。 */
private val ProposalCardBg = Color.White
private val ProposalAccent = Color(0xFF2F5D8C)
private val ProposalTitle = Color(0xFF1C2A38)
private val ProposalBody = Color(0xFF6B7A8B)
private val ProposalDone = Color(0xFF2F8F6B)

@Composable
private fun ProposalCard(
    proposal: PluginProposal,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        color = ProposalCardBg,
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, ProposalAccent.copy(alpha = 0.16f))
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ProposalAccent.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = ProposalAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "插件建议",
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = ProposalBody.copy(alpha = 0.82f)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = proposal.name,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = themedWeight(FontWeight.ExtraBold),
                        color = ProposalTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (proposal.reason.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = proposal.reason,
                    fontSize = 12.5.sp,
                    lineHeight = 22.sp,
                    color = ProposalBody,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (proposal.plan.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = proposal.plan,
                    fontSize = 12.5.sp,
                    lineHeight = 22.sp,
                    color = ProposalBody,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(11.dp))

            // 点完按钮：按钮淡出，「已确认，交给它」淡入
            AnimatedContent(
                targetState = proposal.status,
                transitionSpec = { fadeIn(tween(360)) togetherWith fadeOut(tween(160)) },
                label = "proposal_action"
            ) { status ->
                when (status) {
                    "accepted" -> ProposalHandledRow(text = "已确认，交给它", accepted = true)

                    "dismissed" -> ProposalHandledRow(text = "好，先不添加", accepted = false)

                    else -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProposalActionButton(text = "先不用", primary = false, onClick = onDismiss)
                        Spacer(modifier = Modifier.width(8.dp))
                        ProposalActionButton(text = "让它做", primary = true, onClick = onConfirm)
                    }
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
            !primary -> Color.Transparent
            pressed -> ProposalAccent.copy(alpha = 0.86f)
            else -> ProposalAccent
        },
        animationSpec = tween(120),
        label = "proposal_button_container"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "proposal_button_scale"
    )
    val shape = RoundedCornerShape(15.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .then(
                if (primary) {
                    Modifier.shadow(
                        elevation = 6.dp,
                        shape = shape,
                        ambientColor = ProposalAccent,
                        spotColor = ProposalAccent
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = themedWeight(FontWeight.Bold),
            color = if (primary) Color.White else ProposalAccent
        )
    }
}

@Composable
private fun ProposalHandledRow(text: String, accepted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End
    ) {
        Icon(
            imageVector = if (accepted) Icons.Filled.CheckCircle else Icons.Filled.Close,
            contentDescription = null,
            tint = if (accepted) ProposalDone else ProposalBody.copy(alpha = 0.62f),
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = themedWeight(FontWeight.Bold),
            color = if (accepted) ProposalDone else ProposalBody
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
private fun TypingIndicator(isWorking: Boolean = false, queued: Boolean = false) {
    // 排队等待：一句话说明还在队里；
    // 工作中固定一句话；其它等待穿插日常些的句子，每 2s 换一句。
    // 这里刻意不展示具体步骤 / 工具名 —— 用户只看得到「在做事」，看不到执行链。
    val waitingLines = remember(isWorking, queued) {
        if (queued) {
            listOf("大肥鱼消息排队中…")
        } else {
            val daily = listOf(
                "大肥鱼思考中…",
                "大肥鱼在翻记忆…",
                "大肥鱼打个草稿…",
                "大肥鱼发会儿呆…",
                "大肥鱼摸会儿鱼…",
                "大肥鱼马上来…"
            )
            if (isWorking) {
                // 后台工作中：「工作中」隔一句出现一次，比其它句子都频繁
                buildList {
                    daily.forEach { line ->
                        add("大肥鱼工作中…")
                        add(line)
                    }
                }
            } else {
                daily
            }
        }
    }
    var lineIndex by remember(isWorking, queued) { mutableIntStateOf(0) }
    LaunchedEffect(isWorking, queued) {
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
            useVideo = false,
            decodeHeightPx = 192,
            animate = false
        )
    }
}

/**
 * 聊天里用户图片的加载缓存
 *
 * 消息滑出视口后 composable 的 remember 会失效；没有全局缓存的话，
 * 每次滑回来都要在主线程重新解码原图，整段滚动就会一顿一顿地跳。
 */
private object MessageImageCache {
    private val bitmaps = LruCache<String, ImageBitmap>(24)
    private val bounds = LruCache<String, IntArray>(64)

    fun peek(path: String): ImageBitmap? = bitmaps.get(path)

    /** 只读图片头拿宽高（缓存），用于渲染前锁定占位尺寸 */
    fun bounds(path: String): IntArray? {
        bounds.get(path)?.let { return it }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, options) }.onFailure { return null }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        val size = intArrayOf(options.outWidth, options.outHeight)
        bounds.put(path, size)
        return size
    }

    suspend fun load(path: String): ImageBitmap? {
        bitmaps.get(path)?.let { return it }
        return withContext(Dispatchers.IO) {
            val size = bounds(path)
            val options = BitmapFactory.Options()
            if (size != null) {
                var sample = 1
                val maxDim = maxOf(size[0], size[1])
                while (maxDim / (sample * 2) >= 720) sample *= 2
                options.inSampleSize = sample
            }
            runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
                ?.asImageBitmap()
                ?.also { bitmaps.put(path, it) }
        }
    }
}

/**
 * 全屏查看器用：按屏幕量级重新解码原图
 *
 * 气泡里那份是降采样到 720px 的缓存，直接放大看会糊，这里另解一份。
 */
private fun decodeFullImage(path: String): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeFile(path, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options()
    var sample = 1
    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
    while (maxDim / (sample * 2) >= 2048) sample *= 2
    options.inSampleSize = sample
    return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()?.asImageBitmap()
}

/**
 * 聊天图片全屏查看器
 *
 * 点气泡里的图进来：双指缩放 / 拖动（带边界约束）、双击 1x↔2.5x、右上角关闭、底部居中「保存到相册」。
 * 存相册复用 [MediaStoreSaver]（API 29+ 走 MediaStore，零权限）。
 *
 * 视觉对齐系统相册：
 * - 顶栏 / 底栏各垫一层深色渐变遮罩，控件本身用深色半透明底 + 白色图标文字，
 *   不管图片多亮按钮都看得清
 * - 关闭按钮 44dp 圆形热区固定在右上角；保存按钮是底部居中的胶囊，不是透明文字按钮
 * - 加载中显示转圈，图片丢了才提示「图片已经不在了」
 *
 * 由 MainScreen 挂在最根层渲染（Scaffold 之后），才能盖住主底栏、状态栏区域也整屏压黑；
 * 打开期间 MainScreen 会把状态栏/手势条图标切成浅色。
 */
@Composable
internal fun ChatImageViewer(
    path: String,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember(path) { mutableStateOf(1f) }
    var offsetX by remember(path) { mutableStateOf(0f) }
    var offsetY by remember(path) { mutableStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    var loaded by remember(path) { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val fullImage by produceState<ImageBitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) { decodeFullImage(path) }
        loaded = true
    }

    BackHandler(onBack = onDismiss)
    // 铺满整屏的不透明黑底覆盖层：状态栏、手势条区域都压黑，把底下的页面整层盖住
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // 吞掉点击，避免穿透到下面的聊天气泡 / 底栏
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { }
    ) {
        if (fullImage != null) {
            Image(
                bitmap = fullImage!!,
                contentDescription = "查看图片",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
                    .pointerInput(path) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val bmp = fullImage ?: return@detectTransformGestures
                            val old = scale
                            val next = (old * zoom).coerceIn(1f, 5f)
                            val ratio = next / old
                            val cx = centroid.x - canvasSize.width / 2f
                            val cy = centroid.y - canvasSize.height / 2f
                            var nx = offsetX * ratio + cx * (1f - ratio) + pan.x
                            var ny = offsetY * ratio + cy * (1f - ratio) + pan.y
                            if (next <= 1.001f) {
                                nx = 0f
                                ny = 0f
                            }
                            val clamped = clampToImageBounds(next, nx, ny, bmp, canvasSize)
                            scale = next
                            offsetX = clamped.first
                            offsetY = clamped.second
                        }
                    }
                    .pointerInput(path) {
                        detectTapGestures(onDoubleTap = { tap ->
                            val bmp = fullImage ?: return@detectTapGestures
                            val targetScale = if (scale > 1.05f) 1f else 2.5f
                            val target = if (targetScale == 1f) {
                                0f to 0f
                            } else {
                                // 以双击点为中心放大：让点住的位置留在原地
                                val cx = tap.x - canvasSize.width / 2f
                                val cy = tap.y - canvasSize.height / 2f
                                clampToImageBounds(
                                    targetScale,
                                    cx * (1f - targetScale),
                                    cy * (1f - targetScale),
                                    bmp,
                                    canvasSize
                                )
                            }
                            val startScale = scale
                            val startX = offsetX
                            val startY = offsetY
                            scope.launch {
                                animate(0f, 1f, animationSpec = tween(220)) { t, _ ->
                                    scale = startScale + (targetScale - startScale) * t
                                    offsetX = startX + (target.first - startX) * t
                                    offsetY = startY + (target.second - startY) * t
                                }
                            }
                        })
                    }
            )
        } else if (!loaded) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(32.dp)
            )
        } else {
            Text(
                text = "图片已经不在了",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 顶栏：深色渐变遮罩 + 右上角圆形关闭
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.62f), Color.Transparent)
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable(onClickLabel = "关闭") { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "关闭",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        // 底栏：深色渐变遮罩 + 居中胶囊保存按钮
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                    )
                )
                .navigationBarsPadding()
                .padding(top = 32.dp, bottom = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            val saveEnabled = !saving && fullImage != null
            Row(
                modifier = Modifier
                    .height(46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(23.dp))
                    .clickable(enabled = saveEnabled, onClickLabel = "保存到相册") {
                        saving = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                val file = File(path)
                                if (!file.exists()) {
                                    "图片已经不在了"
                                } else {
                                    val ext = path.substringAfterLast('.', "jpg")
                                    MediaStoreSaver.saveImage(
                                        context = context,
                                        bytes = file.readBytes(),
                                        fileName = "mobius_chat_${System.currentTimeMillis()}.$ext",
                                        mimeType = com.mobius.agent.ai.FishBrain.imageMimeForPath(path)
                                    )
                                }
                            }
                            saving = false
                            Toast.makeText(
                                context,
                                if (result == null) "已存进相册" else "存相册失败：$result",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.SaveAlt,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (saving) "保存中…" else "保存到相册",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * 把平移量限制在「图片放大后超出屏幕的范围内」，拖不出黑边
 */
private fun clampToImageBounds(
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    bitmap: ImageBitmap,
    canvas: IntSize
): Pair<Float, Float> {
    if (canvas.width <= 0 || canvas.height <= 0 || scale <= 1f) return 0f to 0f
    val fit = minOf(
        canvas.width / bitmap.width.toFloat(),
        canvas.height / bitmap.height.toFloat()
    )
    val displayW = bitmap.width * fit
    val displayH = bitmap.height * fit
    val maxX = ((displayW * scale - canvas.width) / 2f).coerceAtLeast(0f)
    val maxY = ((displayH * scale - canvas.height) / 2f).coerceAtLeast(0f)
    return offsetX.coerceIn(-maxX, maxX) to offsetY.coerceIn(-maxY, maxY)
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
            // 发图给它看（系统照片选择器，不申请任何权限）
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
 * - 明确告诉它「删了就是真删」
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
                                Spacer(modifier = Modifier.height(4.dp))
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
