package com.mobius.agent.ui.focus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.mobius.agent.data.FishAnimationCatalog
import com.mobius.agent.data.local.entity.TravelJournalEntity
import com.mobius.agent.travel.TripOrchestrator
import com.mobius.agent.ui.components.FishVideo
import com.mobius.agent.ui.components.GlassDialog
import com.mobius.agent.ui.components.GlassDialogActions
import com.mobius.agent.ui.components.PrimaryButton
import com.mobius.agent.ui.components.SoftTextField
import com.mobius.agent.ui.components.iconBaselineOffset
import com.mobius.agent.ui.settings.TravelJournalViewModel
import com.mobius.agent.ui.theme.CuteChineseFont
import com.mobius.agent.ui.theme.CuteRewardTextStyle
import com.mobius.agent.ui.theme.PrimarySoft
import com.mobius.agent.ui.theme.TimerNumberFont
import com.mobius.agent.ui.theme.timerTextStyle
import com.mobius.agent.ui.theme.themedWeight
import com.mobius.agent.util.assetExists
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 专注模式全屏页面
 *
 * 三个阶段，同一块背景：
 * 1. **出发前** —— 目的地 + 推荐时长确认卡，按下「确认出发」才计时
 * 2. **计时中** —— 倒计时；出发即显示「在去 X 的路上」和细进度线
 * 3. **到点交付** —— 慢节奏展开：台词 → 卡片 → 日记逐行 → 相片 → 收下
 *
 * 筹备期（最后 10 分钟）对用户不可见：外观仍是「在途」，只在接近满格时换成「快到了」。
 */
@Composable
@androidx.annotation.OptIn(UnstableApi::class)
fun FocusScreen(
    onExit: () -> Unit,
    viewModel: FocusViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val hapticFeedback = LocalHapticFeedback.current
    val context = LocalContext.current

    // 进页面时接回还在跑的会话（Activity 重建 / 进程被杀后重进）；
    // 没有活跃会话就停在出发前，等用户自己按开始
    LaunchedEffect(Unit) {
        viewModel.resumeIfActive()
    }

    // 系统返回键不能直接 pop：那样专注会话会被无声结束。
    // 专注中弹确认，其它阶段与左上角箭头走同一套逻辑。
    BackHandler {
        when (uiState.phase) {
            FocusScreenPhase.SETUP -> {
                if (uiState.showDurationCard) viewModel.collapseDurationCard() else onExit()
            }
            FocusScreenPhase.DELIVERED -> {
                viewModel.dismissDelivery()
                onExit()
            }
            FocusScreenPhase.FOCUSING -> viewModel.requestExit()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF16283C),
                    0.45f to Color(0xFF0F1D2C),
                    1f to Color(0xFF0A141E)
                )
            )
    ) {
        // 视频全屏背景。海报不依赖数据库里的 userFish：
        // 进入路由的第一帧就能显示，避免数据返回前先露出深色底。
        val focusPath = remember { FishAnimationCatalog.FOCUS_VIDEO_PATH }
        val focusVideoExists = remember(focusPath) { context.assetExists(focusPath) }
        val poster = remember(focusPath) {
            runCatching {
                context.assets.open("videos/focus/poster.jpg").use { input ->
                    android.graphics.BitmapFactory.decodeStream(input)
                }
            }.getOrNull()
        }
        if (focusVideoExists) {
            FishVideo(
                videoPath = focusPath,
                modifier = Modifier.fillMaxSize(),
                loop = true,
                videoResizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                edgeFade = false,
                randomStart = false,
                volume = 0f,
                audioFocus = false,
                fallbackBitmap = poster,
                waitForFirstFrame = true
            )
        } else if (poster != null) {
            Image(
                bitmap = poster.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 顶部柔光
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp)
                .align(Alignment.TopCenter)
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF5B87B5).copy(alpha = 0.18f),
                                Color(0xFF5B87B5).copy(alpha = 0.06f),
                                Color.Transparent
                            ),
                            center = Offset(size.width / 2f, size.height * 0.12f),
                            radius = size.width * 0.95f
                        )
                    )
                }
        )

        // 顶部 / 底部渐变遮罩：白字压在亮视频上要有底
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0C1622).copy(alpha = 0.52f),
                            Color(0xFF0C1622).copy(alpha = 0.22f),
                            Color.Transparent
                        )
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0xFF0C1622).copy(alpha = 0.24f),
                            Color(0xFF0C1622).copy(alpha = 0.55f)
                        )
                    )
                )
        )

        when (uiState.phase) {
            FocusScreenPhase.SETUP -> SetupStage(
                state = uiState,
                onDestinationChange = viewModel::updateDestinationInput,
                onLetFishDecide = viewModel::letFishDecide,
                onPrepare = viewModel::prepareTrip,
                onCollapse = viewModel::collapseDurationCard,
                onClearError = viewModel::clearError,
                onStart = viewModel::startFocus
            )

            FocusScreenPhase.FOCUSING -> RunningStage(
                state = uiState,
                onClearError = viewModel::clearError
            )

            FocusScreenPhase.DELIVERED -> DeliveryStage(
                journal = uiState.deliveredJournal,
                onAccept = {
                    viewModel.dismissDelivery()
                    onExit()
                }
            )
        }

        // 返回键必须最后绘制：全屏 SetupStage 的可点击区域不能盖住它。
        IconButton(
            onClick = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                when (uiState.phase) {
                    FocusScreenPhase.SETUP -> {
                        if (uiState.showDurationCard) viewModel.collapseDurationCard() else onExit()
                    }
                    FocusScreenPhase.DELIVERED -> {
                        viewModel.dismissDelivery()
                        onExit()
                    }
                    FocusScreenPhase.FOCUSING -> viewModel.requestExit()
                }
            },
            modifier = Modifier
                .statusBarsPadding()
                .padding(start = 18.dp, top = 10.dp)
                .align(Alignment.TopStart)
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回",
                tint = Color.White.copy(alpha = 0.94f),
                modifier = Modifier.size(18.dp)
            )
        }

        // 奖励动画覆盖层（底部横幅）
        AnimatedVisibility(
            visible = uiState.showRewardAnimation,
            enter = fadeIn(tween(300)) + scaleIn(initialScale = 0.8f, animationSpec = tween(400)),
            exit = fadeOut(tween(600)),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 24.dp)
        ) {
            RewardBannerOverlay(foodName = uiState.lastReward?.displayName ?: "大白饭")
        }
    }

    // 退出确认
    if (uiState.showExitConfirm) {
        val remainingMinutes = if (uiState.plannedMinutes > 0) {
            ((uiState.plannedMinutes * 60_000L - uiState.elapsedMillis) / 60_000L)
                .toInt().coerceAtLeast(0)
        } else {
            0
        }
        ExitConfirmDialog(
            millisToNextReward = uiState.millisToNextReward,
            rewardsEarned = uiState.rewardsEarned,
            tripDestination = uiState.destination,
            tripRemainingMinutes = remainingMinutes,
            onConfirmExit = {
                viewModel.confirmExit()
                onExit()
            },
            onContinue = { viewModel.cancelExit() }
        )
    }
}

// ──────────────────────────────────────────────
// ① 出发前
// ──────────────────────────────────────────────

@Composable
private fun SetupStage(
    state: FocusUiState,
    onDestinationChange: (String) -> Unit,
    onLetFishDecide: () -> Unit,
    onPrepare: () -> Unit,
    onCollapse: () -> Unit,
    onClearError: () -> Unit,
    onStart: () -> Unit
) {
    val hapticFeedback = LocalHapticFeedback.current
    val destination = state.destinationInput.trim()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 82.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "今天想去哪？",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(20.dp))
            SoftTextField(
                value = state.destinationInput,
                onValueChange = onDestinationChange,
                label = null,
                placeholder = "例如：京都",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            TextButton(
                onClick = {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onLetFishDecide()
                },
                enabled = !state.isPickingDestination
            ) {
                Text(
                    text = if (state.isPickingDestination) "正在挑选…" else "让它自己决定",
                    color = Color.White.copy(alpha = if (state.isPickingDestination) 0.5f else 0.82f),
                    fontSize = 13.sp
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            state.errorMessage?.let { message ->
                FocusErrorBar(
                    message = message,
                    onDismiss = onClearError,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            AnimatedContent(
                targetState = state.showDurationCard,
                label = "trip_confirm_expand",
                transitionSpec = {
                    val spring = spring<androidx.compose.ui.unit.IntSize>(
                        dampingRatio = 0.78f,
                        stiffness = 380f
                    )
                    (fadeIn(tween(150)) + slideInVertically(
                        animationSpec = tween(190),
                        initialOffsetY = { it / 5 }
                    ) togetherWith fadeOut(tween(90))).using(
                        androidx.compose.animation.SizeTransform(clip = false) { _, _ -> spring }
                    )
                }
            ) { expanded ->
                if (expanded) {
                    TripDurationCard(
                        destination = destination,
                        city = state.cityName,
                        distanceKm = state.distanceKm,
                        minutes = state.selectedMinutes,
                        preparing = state.isPreparingTrip,
                        startEnabled = !state.isRunning && !state.isPreparingTrip,
                        onCollapse = onCollapse,
                        onStart = onStart
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .clip(RoundedCornerShape(27.dp))
                            .background(Color(0xFFF4F8FC))
                            .clickable(
                                enabled = destination.isNotEmpty() && !state.isPickingDestination,
                                onClick = {
                                    hapticFeedback.performHapticFeedback(
                                        HapticFeedbackType.TextHandleMove
                                    )
                                    onPrepare()
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "就去这里",
                            color = Color(0xFF234B72).copy(
                                alpha = if (destination.isEmpty()) 0.42f else 1f
                            ),
                            fontSize = 15.sp,
                            fontWeight = themedWeight(FontWeight.SemiBold)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TripDurationCard(
    destination: String,
    city: String?,
    distanceKm: Double?,
    minutes: Int,
    preparing: Boolean,
    startEnabled: Boolean,
    onCollapse: () -> Unit,
    onStart: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFFF7FAFD),
        shape = RoundedCornerShape(26.dp),
        shadowElevation = 12.dp,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = destination,
                    color = Color(0xFF293D52),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = themedWeight(FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (preparing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFF6D8DA8)
                    )
                } else {
                    Text(
                        text = "行程已就绪",
                        color = Color(0xFF6D8DA8),
                        fontSize = 11.sp,
                        fontWeight = themedWeight(FontWeight.Medium)
                    )
                }
            }
            val route = buildString {
                if (!city.isNullOrBlank()) append(city).append(" → ")
                append(destination)
                distanceKm?.let { append(" · ").append(formatDistance(it)).append(" km") }
            }
            Text(
                text = route,
                color = Color(0xFF8295A7),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp)
            )

            Row(
                modifier = Modifier.padding(top = 12.dp, bottom = 16.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = minutes.toString(),
                    color = Color(0xFF2D5B84),
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = themedWeight(FontWeight.Bold)
                )
                Text(
                    text = "分钟",
                    color = Color(0xFF71879B),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = 7.dp, bottom = 6.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFEAF0F4))
                        .clickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center
                ) {
                    Text("重新选择", color = Color(0xFF61778B), fontSize = 13.sp)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF315F89))
                        // 计时中 / 正在解析时长时不可点：双击「确认出发」会开出两段会话
                        .clickable(enabled = startEnabled, onClick = onStart),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "确认出发",
                        color = Color.White.copy(alpha = if (startEnabled) 1f else 0.5f),
                        fontSize = 14.sp,
                        fontWeight = themedWeight(FontWeight.Medium)
                    )
                }
            }
        }
    }
}

// ──────────────────────────────────────────────
// ② 计时中
// ──────────────────────────────────────────────

@Composable
private fun BoxScope.RunningStage(
    state: FocusUiState,
    onClearError: () -> Unit
) {
    val remainingMillis = (state.plannedMinutes * 60_000L - state.elapsedMillis).coerceAtLeast(0L)
    // 老会话可能没有目标时长（v18 或建行程失败）—— 没有计划就显示已过时间，别硬凑倒计时
    val displayMillis = if (state.plannedMinutes > 0) remainingMillis else state.elapsedMillis

    // 所有档位出发即在路上；最后 10 分钟进入筹备，接近终点时只留「快到了」。
    val inFlight = state.destination != null &&
        state.elapsedMillis >= TripOrchestrator.TAKEOFF_MINUTES * 60_000L
    val travelLine = when {
        !inFlight -> null
        state.nearArrival -> "快到了"
        else -> "在去${state.destination}的路上"
    }
    val showProgress = inFlight && !state.nearArrival

    FocusTimer(
        displayMillis = displayMillis,
        fishName = state.userFish?.name ?: "大肥鱼",
        foodCount = state.rewardsEarned,
        travelLine = travelLine,
        showProgress = showProgress,
        progress = state.inFlightProgress,
        modifier = Modifier
            .statusBarsPadding()
            .padding(top = 56.dp)
            .align(Alignment.TopCenter)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 40.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 锁机没生效（守护开关关 / 无障碍被撤）时给一句轻提示，不拦开始
        if (!state.lockActive) {
            Text(
                text = "锁机没生效：切到别的 App 不会被拉回来",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        state.errorMessage?.let { message ->
            FocusErrorBar(
                message = message,
                onDismiss = onClearError,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        // 本地台词气泡
        AnimatedVisibility(
            visible = state.companionLine != null,
            enter = fadeIn(tween(400)) + scaleIn(initialScale = 0.9f, animationSpec = tween(400)),
            exit = fadeOut(tween(600)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Surface(
                color = Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(18.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, Color.White.copy(alpha = 0.24f)
                )
            ) {
                Text(
                    text = state.companionLine.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.94f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp)
                )
            }
        }
    }
}

/**
 * 错误 / 提示条（出发前与计时中共用）
 *
 * 点一下就清掉，免得一句旧提示挂一整段专注。
 */
@Composable
private fun FocusErrorBar(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Text(
        text = message,
        color = Color(0xFFFFC1B8),
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = modifier.clickable(onClick = onDismiss)
    )
}

// ──────────────────────────────────────────────
// ③ 到点交付（慢节奏）
// ──────────────────────────────────────────────

/**
 * 交付节奏（D9）
 *
 * 0ms 台词 → 700ms 卡片上滑 → 1400ms 日记 → 2600ms 相片 → 3200ms 收下。
 * 全程可点一下跳过 —— 急着走的人不该被动画拦着。
 */
@Composable
private fun DeliveryStage(
    journal: TravelJournalEntity?,
    onAccept: () -> Unit
) {
    var stage by remember { mutableIntStateOf(0) }

    // 交付迟迟不回来（没配 AI / 日记正文为空 / 生图卡住）时不能无限转圈：
    // 超时后给一张兜底卡片和「收下」按钮，用户走得掉。
    var timedOut by remember { mutableStateOf(false) }

    val image = remember(journal?.imagePath) {
        TravelJournalViewModel.decodeImage(journal?.imagePath)
    }

    LaunchedEffect(Unit) {
        stage = 1
        delay(700)
        stage = 2
        delay(700)
        stage = 3
        if (image != null) {
            delay(1200)
            stage = 4
        }
        delay(600)
        stage = 5
    }

    LaunchedEffect(journal) {
        if (journal != null) return@LaunchedEffect
        delay(DELIVERY_TIMEOUT_MS)
        timedOut = true
        stage = 5
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            // 点哪里都能直接看到最后一屏
            .clickable {
                stage = 5
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Spacer(modifier = Modifier.height(56.dp))

        AnimatedVisibility(
            visible = stage >= 1,
            enter = fadeIn(tween(600))
        ) {
            Text(
                text = "我回来啦",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        if (journal == null) {
            if (!timedOut) {
                // 到点时上一轮筹备可能还在收尾（尤其是生图）。
                // 此时不能显示“没留下日记”，那是误导；等 commit 完成后同一位置自然展开。
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.dp,
                    color = Color.White.copy(alpha = 0.72f)
                )
                return@Column
            }

            // 兜底卡片：交付确实没成（没配 AI / 正文为空 / 写库失败），不能让用户卡在这一页
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF14263A).copy(alpha = 0.92f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, Color.White.copy(alpha = 0.14f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = "这趟没留下日记",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = themedWeight(FontWeight.SemiBold)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "它玩得太开心，忘了写下来。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.9f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            PrimaryButton(
                text = "收下",
                onClick = onAccept,
                containerColor = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(48.dp))
            return@Column
        }

        AnimatedVisibility(
            visible = stage >= 2,
            enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(tween(500))
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF14263A).copy(alpha = 0.92f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, Color.White.copy(alpha = 0.14f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = journal.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = themedWeight(FontWeight.SemiBold)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append("去了 ${journal.destination}")
                            if (journal.mood.isNotBlank()) append(" · 心情 ${journal.mood}")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.62f)
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    // 日记按它自己写的段落整段显示；文字区限高，超出的在卡片里滑，
                    // 卡片本身不撑高 —— 相片和「收下」的位置不受日记长短影响
                    AnimatedVisibility(
                        visible = stage >= 3,
                        enter = fadeIn(tween(500))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = DIARY_MAX_HEIGHT)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = journal.content,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.9f),
                                lineHeight = 25.sp
                            )
                        }
                    }

                    if (image != null) {
                        AnimatedVisibility(
                            visible = stage >= 4,
                            enter = fadeIn(tween(700))
                        ) {
                            Column {
                                Spacer(modifier = Modifier.height(12.dp))
                                Image(
                                    bitmap = image.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 280.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        AnimatedVisibility(
            visible = stage >= 5,
            enter = fadeIn(tween(400))
        ) {
            PrimaryButton(
                text = "收下",
                onClick = onAccept,
                containerColor = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(48.dp))
    }

    // 到点彩带：到点先来一阵，日记卡到位再来一阵，叠在卡片上方
    CelebrationConfetti(modifier = Modifier.fillMaxSize(), burstKey = journal != null)
    }
}

/**
 * 日记文字区的最高高度
 *
 * 超过就在卡片里滑，卡片本身不撑高 —— 相片和「收下」不会被长日记顶到屏外。
 */
private val DIARY_MAX_HEIGHT = 180.dp

/** 交付页最多等多久（毫秒）；超时后渲染兜底卡片 + 「收下」，不让用户无限转圈 */
private const val DELIVERY_TIMEOUT_MS = 15_000L

// ──────────────────────────────────────────────
// 计时器
// ──────────────────────────────────────────────

/** 计时器左右边距：计时数字与奖励文案共用同一套可用宽度 */
private val TIMER_SIDE_PADDING = 24.dp

/**
 * 计时数字的墨迹最多探到基线以下多少（按字号比例）
 *
 * 寒蝉半圆体的数字与冒号实测最多下探 1.1% 字号，这里留到 2%。
 */
private const val TIMER_INK_BELOW_BASELINE = 0.02f

/**
 * 奖励文案的墨迹最多高出基线多少（按字号比例）
 *
 * 寒蝉半圆体全部汉字实测最高 88.4% 字号（数字 71.2%），这里留到 90%。
 */
private const val REWARD_INK_ABOVE_BASELINE = 0.90f

/** 计时数字底边与奖励文案顶边之间的间隙 */
private val TIMER_REWARD_GAP = 6.dp

/**
 * 专注倒计时
 *
 * 显示**还剩多久**（D1）—— 从「过了多久」改成「还剩多久」。
 * 圆润数字 + 按可用宽度自动缩放，保证单行；tnum 让跳秒不抖。
 */
@Composable
private fun FocusTimer(
    displayMillis: Long,
    fishName: String,
    foodCount: Int,
    travelLine: String?,
    showProgress: Boolean,
    progress: Float,
    modifier: Modifier = Modifier
) {
    val timeText = formatElapsedTime(displayMillis)
    val rewardText = buildCuteRewardText(fishName, foodCount, themedWeight(FontWeight.Bold))

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter
    ) {
        val density = LocalDensity.current
        val baseStyle = timerTextStyle().copy(
            color = Color.White,
            shadow = Shadow(
                color = Color(0xFF0E2036).copy(alpha = 0.52f),
                offset = Offset(0f, 2f),
                blurRadius = 10f
            )
        )
        val textMeasurer = rememberTextMeasurer()
        val estimatedWidthPx = remember(timeText) {
            textMeasurer.measure(
                text = timeText,
                style = baseStyle,
                constraints = Constraints()
            ).size.width
        }
        val availableWidthPx = with(density) { maxWidth.toPx() }
        val fittedFontSize = remember(estimatedWidthPx, availableWidthPx) {
            if (estimatedWidthPx <= 0f || availableWidthPx <= 0f) {
                baseStyle.fontSize
            } else {
                val ratio = (availableWidthPx * 0.88f) / estimatedWidthPx
                (baseStyle.fontSize.value * ratio).coerceIn(26f, baseStyle.fontSize.value).sp
            }
        }
        val timerFontPx = with(density) { fittedFontSize.toPx() }

        val timerStyle = baseStyle.copy(
            fontSize = fittedFontSize,
            lineHeight = fittedFontSize * 1.05f,
            letterSpacing = (fittedFontSize.value * 0.02f).sp
        )
        val rewardStyle = CuteRewardTextStyle.copy(
            color = PrimarySoft,
            lineHeight = 26.sp,
            shadow = Shadow(
                color = Color(0xFF0E2036).copy(alpha = 0.44f),
                offset = Offset(0f, 2f),
                blurRadius = 8f
            )
        )

        // 两行都按 Column 的真实约束量一遍，拿到基线后再排布。
        // 奖励文案不再用「字号 × 系数」的负偏移去猜计时数字的下伸部 ——
        // 那套系数是按 Baloo 2 的大下伸部调的，换成寒蝉半圆体后数字不下伸，
        // 同一个偏移就把文案顶进数字里。改成按基线对齐后，换字体、换字号、
        // 换系统字体缩放都不会再压到数字上。
        val innerWidthPx = (availableWidthPx - with(density) { TIMER_SIDE_PADDING.toPx() * 2 })
            .toInt().coerceAtLeast(0)
        val timerLayout = remember(timeText, timerStyle, innerWidthPx) {
            textMeasurer.measure(
                text = timeText,
                style = timerStyle,
                constraints = Constraints(maxWidth = innerWidthPx),
                maxLines = 1,
                softWrap = false
            )
        }
        val rewardLayout = remember(rewardText, rewardStyle, innerWidthPx) {
            textMeasurer.measure(
                text = rewardText,
                style = rewardStyle,
                constraints = Constraints(maxWidth = innerWidthPx),
                maxLines = 2
            )
        }
        // 数字坐在基线上（实测最多下探 1.1% 字号），汉字墨迹顶在基线之上
        // （实测最高 88.4% 字号）；两处都留了余量，再在中间留一条固定间隙。
        val rewardShift = with(density) {
            val timerInkBottom = timerLayout.firstBaseline + timerFontPx * TIMER_INK_BELOW_BASELINE
            val rewardInkTop = timerLayout.size.height +
                rewardLayout.firstBaseline - CuteRewardTextStyle.fontSize.toPx() * REWARD_INK_ABOVE_BASELINE
            (timerInkBottom + TIMER_REWARD_GAP.toPx() - rewardInkTop).roundToInt()
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = TIMER_SIDE_PADDING)
        ) {
            Text(
                text = timeText,
                style = timerStyle,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center
            )

            Text(
                text = rewardText,
                style = rewardStyle,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.offset { IntOffset(0, rewardShift) }
            )

            if (travelLine != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = travelLine,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = Color.White.copy(alpha = 0.88f),
                        shadow = Shadow(
                            color = Color(0xFF0E2036).copy(alpha = 0.46f),
                            offset = Offset(0f, 1f),
                            blurRadius = 6f
                        )
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }

            if (showProgress) {
                Spacer(modifier = Modifier.height(10.dp))
                // 细进度线，低对比度：只是「在走」，不抢计时数字的注意力
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(Color.White.copy(alpha = 0.18f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(2.dp)
                            .background(Color.White.copy(alpha = 0.55f))
                    )
                }
            }
        }
    }
}

// ──────────────────────────────────────────────
// 其余组件
// ──────────────────────────────────────────────

/**
 * 构造「XX已获得 N 份大白饭」文案
 */
private fun buildCuteRewardText(
    fishName: String,
    foodCount: Int,
    boldWeight: FontWeight
): AnnotatedString =
    buildAnnotatedString {
        appendCute(fishName, boldWeight)
        appendCute("已获得", boldWeight)
        appendCute("  ", boldWeight)
        withStyle(
            SpanStyle(
                fontFamily = TimerNumberFont,
                fontWeight = boldWeight,
                fontSize = 21.sp,
                fontFeatureSettings = "tnum"
            )
        ) {
            append(foodCount.toString())
        }
        appendCute("  ", boldWeight)
        appendCute("份大白饭", boldWeight)
    }

/** 按字符集分段追加：统一寒蝉半圆体，汉字与数字分别保留原字重层级 */
private fun AnnotatedString.Builder.appendCute(text: String, boldWeight: FontWeight) {
    var buffer = StringBuilder()
    var bufferIsCjk: Boolean? = null
    fun flush() {
        val s = buffer.toString()
        if (s.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    fontFamily = if (bufferIsCjk == true) CuteChineseFont else TimerNumberFont,
                    fontWeight = if (bufferIsCjk == true) FontWeight.Normal else boldWeight
                )
            ) {
                append(s)
            }
        }
        buffer = StringBuilder()
    }
    text.forEach { ch ->
        val isCjk = ch.code in 0x4E00..0x9FFF || ch.code in 0x3000..0x303F || ch.code in 0xFF00..0xFFEF
        if (bufferIsCjk != null && bufferIsCjk != isCjk) flush()
        bufferIsCjk = isCjk
        buffer.append(ch)
    }
    flush()
}

/**
 * 奖励横幅
 */
@Composable
private fun RewardBannerOverlay(foodName: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "reward_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF14263A).copy(alpha = 0.78f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        ),
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .scale(pulse)
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Filled.EmojiEvents,
                contentDescription = null,
                tint = com.mobius.agent.ui.theme.StarGold,
                modifier = Modifier
                    .size(22.dp)
                    .offset(y = iconBaselineOffset(MaterialTheme.typography.labelLarge))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "为大肥鱼赢得 $foodName x1",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = themedWeight(FontWeight.SemiBold),
                color = Color.White.copy(alpha = 0.96f)
            )
        }
    }
}

/**
 * 退出确认
 *
 * 有行程且还没到点：先算「还有几分钟到」，因为这时候退出会把整趟作废。
 */
@Composable
private fun ExitConfirmDialog(
    millisToNextReward: Long,
    rewardsEarned: Int,
    tripDestination: String?,
    tripRemainingMinutes: Int,
    onConfirmExit: () -> Unit,
    onContinue: () -> Unit
) {
    val intervalMs = FocusUiState.REWARD_INTERVAL_MS
    val minutesLeft = (millisToNextReward / 60000).toInt()
    val hasTrip = tripDestination != null && tripRemainingMinutes > 0

    GlassDialog(
        onDismissRequest = onContinue,
        title = if (hasTrip) {
            "还有 $tripRemainingMinutes 分钟就到$tripDestination"
        } else {
            "确定要退出专注吗？"
        },
        actions = {
            GlassDialogActions(
                dismissLabel = "确定结束",
                onDismiss = onConfirmExit,
                confirmLabel = "继续专注",
                onConfirm = onContinue
            )
        }
    ) {
        val msg = when {
            hasTrip -> "现在结束，这趟就白跑了。"
            millisToNextReward >= intervalMs ->
                "本次专注已为大肥鱼赢得 $rewardsEarned 份大白饭，确定退出吗？"

            minutesLeft > 0 ->
                "还有 $minutesLeft 分钟就可以为大肥鱼获得下一份大白饭奖励，确定要退出吗？"

            else -> "马上就能为大肥鱼获得下一份大白饭奖励，再坚持一下！确定要退出吗？"
        }
        Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = com.mobius.agent.ui.theme.CuteTextFont,
                fontSize = 13.sp,
                lineHeight = 23.sp
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 距离展示：1900 → 1,900 */
private fun formatDistance(km: Double): String {
    val rounded = km.roundToInt()
    val raw = rounded.toString()
    val sb = StringBuilder()
    raw.forEachIndexed { index, ch ->
        if (index > 0 && (raw.length - index) % 3 == 0) sb.append(',')
        sb.append(ch)
    }
    return sb.toString()
}

/**
 * 格式化时长为 HH:MM:SS
 *
 * millis 可能为负（系统时间被往回调），此时钳制为 0。
 */
private fun formatElapsedTime(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%02d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

/** 一阵彩带播多久（毫秒） */
private const val CONFETTI_DURATION_MS = 2800f

/**
 * 彩带的一小片
 *
 * 全部用固定种子生成 —— 每次到点都是同一场「雨」，
 * 录屏、截图、复现都对得上，不会因为随机而每次不一样。
 */
private data class ConfettiPiece(
    val x: Float,
    val delay: Float,
    val fall: Float,
    val sway: Float,
    val swayFreq: Float,
    val rot: Float,
    val rotSpeed: Float,
    val size: Float,
    val color: Color,
    val round: Boolean
)

/**
 * 到点彩带
 *
 * 交付态播一次：纸片从屏幕上方落下、左右摆、自转、末段淡出。
 * 不用 Lottie —— 自己画可控，也不会因为资源解析失败而静默不显示。
 *
 * @param burstKey 变了就重播一次（到点一遍，日记卡到位再一遍）
 */
@Composable
private fun CelebrationConfetti(modifier: Modifier = Modifier, burstKey: Boolean) {
    val pieces = remember {
        val rnd = Random(20261210)
        val palette = listOf(
            Color(0xFFFFA043),
            Color(0xFF60A0F9),
            Color(0xFFC084FC),
            Color(0xFFFFD166),
            Color(0xFF34D399),
            Color(0xFFFF7A90)
        )
        List(72) {
            ConfettiPiece(
                x = rnd.nextFloat(),
                delay = rnd.nextFloat() * 0.28f,
                fall = 0.80f + rnd.nextFloat() * 0.55f,
                sway = 10f + rnd.nextFloat() * 34f,
                swayFreq = 1.2f + rnd.nextFloat() * 2.4f,
                rot = rnd.nextFloat() * 360f,
                rotSpeed = (rnd.nextFloat() - 0.5f) * 1000f,
                size = 7f + rnd.nextFloat() * 10f,
                color = palette[rnd.nextInt(palette.size)],
                round = rnd.nextFloat() < 0.3f
            )
        }
    }
    var played by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(burstKey) {
        played = 0f
        var last = 0L
        while (played < 1f) {
            withFrameNanos { now ->
                if (last != 0L) {
                    // 主线程被生图 / 写库占住时，单帧间隔会非常大；
                    // 钳住它，动画就停在原地等，而不是一口气跳到结尾。
                    val deltaMs = ((now - last) / 1_000_000L).coerceAtMost(40L)
                    played = (played + deltaMs / CONFETTI_DURATION_MS).coerceAtMost(1f)
                }
                last = now
            }
        }
    }
    Canvas(modifier) {
        val p = played
        if (p >= 1f) return@Canvas
        val w = size.width
        val h = size.height
        pieces.forEach { c ->
            val t = (p - c.delay) / (1f - c.delay)
            if (t <= 0f) return@forEach
            val y = -0.06f * h + t * c.fall * h
            if (y > h + 48f) return@forEach
            val x = c.x * w + sin(t * c.swayFreq * 6.2832f) * c.sway
            val alpha = (min(1f, t / 0.05f) * min(1f, (1f - t) / 0.2f)).coerceIn(0f, 1f)
            val s = c.size.dp.toPx()
            rotate(c.rot + c.rotSpeed * t, Offset(x, y)) {
                if (c.round) {
                    drawCircle(c.color, radius = s * 0.5f, center = Offset(x, y), alpha = alpha)
                } else {
                    drawRoundRect(
                        color = c.color,
                        topLeft = Offset(x - s * 0.5f, y - s * 0.26f),
                        size = Size(s, s * 0.52f),
                        cornerRadius = CornerRadius(s * 0.12f),
                        alpha = alpha
                    )
                }
            }
        }
    }
}
