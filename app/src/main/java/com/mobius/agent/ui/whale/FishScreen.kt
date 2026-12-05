package com.mobius.agent.ui.whale

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.ai.FishMoodResolver
import com.mobius.agent.util.assetExists
import com.mobius.agent.ui.components.AmbientHalo
import com.mobius.agent.ui.components.AppCard
import com.mobius.agent.ui.components.AppCardTokens
import com.mobius.agent.ui.components.FishCanvas
import com.mobius.agent.ui.components.FoodCanvas
import com.mobius.agent.ui.components.GlassDialog
import com.mobius.agent.ui.components.GlassDialogActions
import com.mobius.agent.ui.components.InlineSectionLabel
import com.mobius.agent.ui.components.MilestoneTrack
import com.mobius.agent.ui.components.PrimaryButton
import com.mobius.agent.ui.components.StatusPill
import com.mobius.agent.ui.components.iconBaselineOffset
import com.mobius.agent.ui.theme.AppRadius
import com.mobius.agent.ui.theme.CuteTextFont
import com.mobius.agent.ui.theme.GlassCardDark
import com.mobius.agent.ui.theme.GlassCardLight
import com.mobius.agent.ui.theme.GlassStrokeDark
import com.mobius.agent.ui.theme.GlassStrokeLight
import com.mobius.agent.ui.theme.LocalIsDarkTheme
import com.mobius.agent.ui.theme.MobiusElevation
import com.mobius.agent.ui.theme.MobiusMotion
import com.mobius.agent.ui.theme.MobiusTints
import com.mobius.agent.ui.theme.Spacing
import com.mobius.agent.ui.theme.tabularNumbers
import com.mobius.agent.ui.theme.themedWeight

/**
 * 首页舞台的素材短边（物理像素）
 *
 * 素材是「短边统一、长边按比例」的近景画布（角色已裁掉空白）。
 * 运行时容器**高度**按这个值反算 dp，保证「容器物理像素 == 素材短边」，
 * 也就是 1:1 显示 —— 零插值，边缘锐利，角色不被裁切。
 *
 * 宽度由 ImageView（adjustViewBounds）按各素材比例自适应，
 * 所以不同动作的角色高度完全一致。
 *
 * 改这个值必须同步改 assets/pet/anim/all/ 下的素材分辨率
 * （由 tools/media/build_hero_assets.py 的 SHORT_EDGE 决定）。
 */
private const val HERO_STAGE_PX = 512

/**
 * 大肥鱼养成界面（默认首页）
 * 展示大肥鱼形象、好感度、食物库存、投喂交互、成就，并提供开始专注入口
 */
@Composable
fun FishScreen(
    onNavigateToFocus: () -> Unit,
    viewModel: FishViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val hapticFeedback = LocalHapticFeedback.current

    // 舞台边长（dp）—— 按素材像素数与当前屏幕密度反算，保证 1:1 显示。
    //
    // 素材是 512x512，运行时只有「容器物理像素 == 512」才不产生任何插值。
    // 固定写 170.dp 只在 3x 屏上成立（170*3=510），在 2.75x / 4x 屏上就会偏。
    // 所以这里按实际 density 换算，跨机型都精确 1:1。
    val density = LocalDensity.current.density
    val stageSize = with(LocalDensity.current) {
        (HERO_STAGE_PX / density).dp
    }

    // 成就解锁 - 全屏庆祝弹窗
    if (state.newlyUnlockedAchievement != null) {
        AchievementCelebrationDialog(
            achievement = state.newlyUnlockedAchievement!!,
            onDismiss = { viewModel.clearAchievementPopup() }
        )
    }

    // 错误提示
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearError()
        }
    }

    // 页面配色统一走 MaterialTheme.colorScheme / 组件库：
    // 这里只保留两个高频语义别名（品牌色、次级文字），不再另立一套本地色板。
    val accentColor = MaterialTheme.colorScheme.primary
    val dimColor = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val userFish = state.userFish
        val breed = state.breed

        if (state.isLoading) {
            // 正在加载大肥鱼数据 - 在 Column 外层显示，确保居中
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = accentColor)
            }
        } else if (userFish == null) {
            // 未选择大肥鱼 - 富空状态：沉睡大肥鱼插画 + 引导文案
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(Spacing.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // 沉睡大肥鱼矢量插画
                FishCanvas(
                    state = "sleeping",
                    modifier = Modifier.size(160.dp)
                )
                Spacer(modifier = Modifier.height(Spacing.xl))
                Text(
                    text = "还没有领养大肥鱼",
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        } else {
            // 保存滚动状态
            val scrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = Spacing.xl)
                        .padding(top = Spacing.sm, bottom = Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // ── 身份 ──
                    // 一块淡桃底的圆角容器：名字是用户起的，是「我们之间」的凭证，
                    // 所以给她一块属于自己的、暖一点的地盘。
                    // 暖色只出现在这一处 —— 再往下就是冷静的数据区。
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AppRadius.XLarge))
                            .background(MobiusTints.peach())
                            .padding(horizontal = Spacing.lg, vertical = Spacing.md)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = userFish.name,
                                color = MaterialTheme.colorScheme.onBackground,
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = themedWeight(FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(Spacing.xs))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Text(
                                    text = viewModel.getAffinityTitle(userFish.affinityLevel),
                                    color = dimColor,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                state.statusPill?.let { pill ->
                                    StatusPill(text = pill, accent = accentColor)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(Spacing.lg))

                    // 舞台区高度 = 角色高度 + 一点余量 + 头顶气泡槽。
                    //
                    // 角色钉在舞台底部，气泡槽固定高度在头顶 ——
                    // 换台词（一行/两行）时角色位置绝对稳定，不会上下漂。
                    // 余量只给 12dp：舞台区比角色大一圈就会在角色下面留出一条空白，
                    // 看着像「人物悬在上面，下面空一块」。
                    val stageArea = stageSize + 12.dp
                    val bubbleSlot = 92.dp
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(stageArea + bubbleSlot),
                contentAlignment = Alignment.BottomCenter
            ) {
                // ── 台词气泡：贴在 GIF 正上方 ──
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(bubbleSlot)
                        // 气泡与舞台之间留 8dp：尾巴指着她，但不要挤在一起
                        .padding(bottom = Spacing.sm)
                        .align(Alignment.TopCenter),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    state.idleLine?.let { line ->
                        FishSpeechBubble(
                            text = line,
                            modifier = Modifier.fillMaxWidth(0.86f),
                            onClick = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.refreshIdleLine()
                            }
                        )
                    }
                }

                // ── 角色舞台 ──
                // 大肥鱼是这一页的主角，放在视觉中心。
                //
                // 角色本身的高度按素材短边像素反算（stageSize），
                // 保证 1:1 显示：运行时零插值，边缘锐利，角色完整不被裁。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(stageArea),
                    contentAlignment = Alignment.Center
                ) {
                    // 氛围光晕：让大肥鱼从背景里"浮"出来。
                    // 直径要比角色的视觉尺寸更大 —— 光晕太小就藏在角色后面看不见了。
                    // 1.26 倍：光晕边缘刚好落在角色轮廓之外，
                    // 形成"她站在一团光里"的纵深，而不是贴着纸面。
                    //
                    // 舞台装饰只保留这一处光晕：星星统一在 FishAnimationArea 里画，
                    // 这里不再叠第二套光晕 + 第二块星星 Canvas，
                    // 免得页面上出现"两团光晕"和两套闪烁节奏。
                    AmbientHalo(
                        modifier = Modifier.size(stageSize * 1.26f),
                        diameter = stageSize * 1.26f
                    )
                    FishAnimationArea(
                        animationPhase = state.animationPhase,
                        stageSize = stageSize,
                        onFeedingComplete = { viewModel.onFeedingVideoCompleted() }
                    )
                }
            }

                    Spacer(modifier = Modifier.height(Spacing.xxl))

                // ── 主行动：开始专注 ──
                // 放在角色正下方，而不是页面最底。
                //
                // 专注是这个 App 的核心功能 —— 首页第一眼就要能看到它、能点到它。
                // 之前放在最底部，用户得滚过档案/投喂/成就才能找到，
                // 核心入口被埋了（用户明确反馈过这点）。
                //
                // 拇指区原则仍然成立：它在屏幕下半部分，手指够得到。
                // 上下各留 32dp / 24dp：主按钮要有呼吸空间，
                // 不要贴着上一块内容，更不要贴着下一张卡。
                PrimaryButton(
                    text = "开始专注",
                    onClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNavigateToFocus()
                    },
                    enabled = true,
                    height = 56.dp,
                    textStyle = MaterialTheme.typography.titleMedium,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                )

                Spacer(modifier = Modifier.height(Spacing.xl))

                // ── 陪伴档案 ──
                // 好感度 + 里程碑合成一张卡，取代旧版的两张卡。
                //
                // 这一块回答的是「离下一档还差多少」——
                // 所以进度做成**细刻度**而不是一根粗进度条：
                // 粗进度条只说「大概到一半」，刻度能一格一格地看。
                val nextMilestone = viewModel.getNextMilestone(userFish.affinityLevel)
                val isMax = viewModel.isMaxMilestone(userFish.affinityLevel)
                val endpoint = if (isMax) viewModel.getMaxMilestone() else nextMilestone
                val shownAffinity = userFish.affinityLevel.coerceAtMost(endpoint)
                val remaining = (endpoint - userFish.affinityLevel).coerceAtLeast(0)
                val nextTitle = viewModel.getAffinityTitle(endpoint)

                // 本档进度：在「上一档 → 下一档」这一段里走了多少
                val milestoneStops = listOf(
                    0,
                    FishMoodResolver.AFFINITY_SHY,
                    FishMoodResolver.AFFINITY_FAMILIAR,
                    FishMoodResolver.AFFINITY_CLOSE,
                    FishMoodResolver.AFFINITY_BONDED
                )
                val prevMilestone = milestoneStops.last { it <= userFish.affinityLevel }
                val bandSpan = (endpoint - prevMilestone).coerceAtLeast(1)
                val bandProgress =
                    ((userFish.affinityLevel - prevMilestone).toFloat() / bandSpan)
                        .coerceIn(0f, 1f)
                val animatedProgress by animateFloatAsState(
                    targetValue = bandProgress,
                    animationSpec = tween(MobiusMotion.DurationSlow),
                    label = "affinity_progress"
                )

                // 卡片不加阴影：层级靠背景明度差（L1 surface 比画布低 1.2%）
                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    radius = AppCardTokens.RadiusLarge
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.lg)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            InlineSectionLabel(text = "陪伴档案")
                            // 下一档的称号 —— 比甩一个数字有用：
                            // 用户要的是「我们会变成什么样」，不是内部计数器
                            Text(
                                text = nextTitle,
                                color = accentColor,
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        Spacer(modifier = Modifier.height(Spacing.lg))

                        // 卡片内块：比卡片再低一档的冷调底（1–3% 明度差），
                        // 把数值与刻度托起来 —— 页面底 → 卡片 → 卡片内块，
                        // 三层各差一点点，不靠阴影堆。
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(AppRadius.Control))
                                .background(MobiusTints.blue())
                                .padding(Spacing.lg)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Text(
                                        text = "$shownAffinity",
                                        color = MaterialTheme.colorScheme.onBackground,
                                        style = MaterialTheme.typography.headlineMedium
                                            .tabularNumbers(),
                                        fontWeight = themedWeight(FontWeight.SemiBold)
                                    )
                                    Spacer(modifier = Modifier.width(Spacing.xs))
                                    Text(
                                        text = "/ $endpoint",
                                        color = dimColor,
                                        style = MaterialTheme.typography.bodySmall
                                            .tabularNumbers(),
                                        modifier = Modifier.padding(bottom = 5.dp)
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = "好感度",
                                        color = dimColor,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(bottom = 5.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(Spacing.md))
                                MilestoneTrack(
                                    progress = animatedProgress,
                                    modifier = Modifier.fillMaxWidth(),
                                    accent = accentColor,
                                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                                    knobInnerColor = MobiusTints.blue()
                                )
                                Spacer(modifier = Modifier.height(Spacing.sm))
                                Text(
                                    text = if (isMax) {
                                        "已经是最深的一档了，她哪也不去"
                                    } else {
                                        "距「$nextTitle」还差 $remaining 点"
                                    },
                                    color = dimColor,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(Spacing.xl))

                // ── 大肥鱼粮仓 ──
                // 和「成就」同一套极简折叠样式：只有标题 + 右上角「n 碗」。
                // 展开后是一排碗，点碗先弹确认，避免误触直接喂掉。
                var granaryExpanded by remember { mutableStateOf(false) }
                val bowls = remember(state.foodInventory) {
                    state.foodInventory
                        .filter { it.count > 0 }
                        .flatMap { item -> List(item.count) { item.foodId } }
                }
                GranarySection(
                    fishName = state.userFish?.name ?: "大肥鱼",
                    bowls = bowls,
                    expanded = granaryExpanded,
                    isFeeding = state.isFeeding,
                    dimColor = dimColor,
                    onToggle = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        granaryExpanded = !granaryExpanded
                    },
                    onFeed = { foodId -> viewModel.feedFish(foodId) }
                )

                Spacer(modifier = Modifier.height(Spacing.xl))

                // ── 成就（折叠）──
                // 6 张成就卡片平铺要占掉大半屏 —— 折叠起来，只在需要时展开。
                // 展开后不再是「卡里套卡」，而是一张卡里的列表行（行间一根发丝线），
                // 层级更干净。
                var achievementsExpanded by remember { mutableStateOf(false) }
                val unlockedCount = state.achievements.count { it.unlockedAt != null }
                val totalCount = state.achievements.size

                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    radius = AppCardTokens.RadiusLarge
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SectionToggleHeader(
                            title = "成就",
                            badge = "$unlockedCount / $totalCount",
                            expanded = achievementsExpanded,
                            expandable = totalCount > 0,
                            onToggle = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                achievementsExpanded = !achievementsExpanded
                            }
                        )

                        AnimatedVisibility(
                            visible = achievementsExpanded,
                            enter = fadeIn(animationSpec = tween(MobiusMotion.DurationBase)) +
                                expandVertically(animationSpec = tween(MobiusMotion.DurationBase)),
                            exit = fadeOut(animationSpec = tween(MobiusMotion.DurationFast)) +
                                shrinkVertically(animationSpec = tween(MobiusMotion.DurationFast))
                        ) {
                            Column {
                                state.achievements.forEachIndexed { index, achievement ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant
                                                .copy(alpha = 0.45f),
                                            modifier = Modifier.padding(horizontal = Spacing.lg)
                                        )
                                    }
                                    AchievementRow(
                                        title = achievement.title,
                                        description = achievement.description,
                                        unlocked = achievement.unlockedAt != null,
                                        accentColor = accentColor,
                                        dimColor = dimColor
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(Spacing.xxl))
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

/**
 * 次级折叠卡的标题行
 *
 * 「成就」和「粮仓」共用这一行：
 * 左边一个安静的分区标题，右边是计数 + 一个能看懂的展开箭头。
 * 箭头外圈有一层淡底 —— 折叠时它就是「这里可以展开」的暗示。
 */
@Composable
private fun SectionToggleHeader(
    title: String,
    badge: String,
    expanded: Boolean,
    expandable: Boolean,
    onToggle: () -> Unit
) {
    val dimColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = expandable, onClick = onToggle)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        InlineSectionLabel(text = title)
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = badge,
            color = dimColor,
            style = MaterialTheme.typography.bodySmall.tabularNumbers()
        )
        if (expandable) {
            Spacer(modifier = Modifier.width(Spacing.sm))
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (expanded) {
                        Icons.Filled.ExpandLess
                    } else {
                        Icons.Filled.ExpandMore
                    },
                    contentDescription = if (expanded) "收起$title" else "展开$title",
                    tint = dimColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * 成就列表的一行
 */
@Composable
private fun AchievementRow(
    title: String,
    description: String,
    unlocked: Boolean,
    accentColor: Color,
    dimColor: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (unlocked) {
                Icons.Filled.EmojiEvents
            } else {
                Icons.Filled.Lock
            },
            contentDescription = null,
            tint = if (unlocked) accentColor else dimColor,
            modifier = Modifier
                .size(22.dp)
                .offset(y = iconBaselineOffset(MaterialTheme.typography.titleSmall))
        )
        Spacer(modifier = Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (unlocked) accentColor else dimColor,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = description,
                color = if (unlocked) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    dimColor
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (unlocked) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * 首页台词气泡
 *
 * 贴在 GIF 头顶，尾巴朝下指着她。点一下换一句。
 *
 * 高度交给外层固定槽位控制，气泡自身按内容伸展 ——
 * 一行/两行切换时，角色在屏幕上的位置不会跟着动。
 *
 * ── 玻璃质感 ────────────────────────────────────────────────
 * 气泡压在角色身上，用实心卡 + 8dp 投影会显得"贴了一张纸"。
 * 现在换成毛玻璃 token：半透明填充 + 主色低透明度描边，
 * 阴影去掉 —— 层级靠填充与描边表达，不靠投影堆叠。
 */
@Composable
private fun FishSpeechBubble(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val dark = LocalIsDarkTheme.current
    val bubbleColor = if (dark) GlassCardDark else GlassCardLight
    val bubbleStroke = if (dark) GlassStrokeDark else GlassStrokeLight
    Surface(
        shape = SpeechBubbleShape(),
        color = bubbleColor,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, bubbleStroke),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            // 正文 16sp：台词是她在说话，不是系统提示
            style = MaterialTheme.typography.bodyLarge,
            // 可爱字体：台词是她在说话，不是系统提示
            fontFamily = CuteTextFont,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                // 底部多留一个尾巴的高度：那一段不写字，只留给曲线尾巴
                .padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = 24.dp)
        )
    }
}

/**
 * 气泡轮廓：圆角矩形 + 一条平滑的曲线尾巴
 *
 * 之前的尾巴是单独画的小三角：直线边、没有阴影、边框也不跟着走，
 * 看起来像贴在气泡下面的一个纸片。现在把尾巴并进同一条轮廓，
 * 边框和投影会自然绕着尾巴走，收口处也用贝塞尔曲线过渡。
 */
private class SpeechBubbleShape(
    private val cornerRadiusDp: Float = AppRadius.Bubble.value,
    private val tailWidthDp: Float = 22f,
    private val tailHeightDp: Float = 12f
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val tailWidth = with(density) { tailWidthDp.dp.toPx() }
        val tailHeight = with(density) { tailHeightDp.dp.toPx() }
        val width = size.width
        // 尾巴从「气泡主体」的底边往下伸，主体高度要扣掉尾巴
        val bodyHeight = (size.height - tailHeight).coerceAtLeast(0f)
        val radius = with(density) { cornerRadiusDp.dp.toPx() }
            .coerceAtMost(bodyHeight / 2f)
        val doubleRadius = radius * 2f
        val tailCenterX = width / 2f

        val path = Path().apply {
            moveTo(radius, 0f)
            lineTo(width - radius, 0f)
            arcTo(
                Rect(width - doubleRadius, 0f, width, doubleRadius),
                -90f, 90f, false
            )
            lineTo(width, bodyHeight - radius)
            arcTo(
                Rect(width - doubleRadius, bodyHeight - doubleRadius, width, bodyHeight),
                0f, 90f, false
            )
            // 底边走到尾巴右根，再沿着曲线收进尾尖、从左根回来
            lineTo(tailCenterX + tailWidth / 2f, bodyHeight)
            cubicTo(
                tailCenterX + tailWidth * 0.30f, bodyHeight + tailHeight * 0.45f,
                tailCenterX + tailWidth * 0.22f, bodyHeight + tailHeight,
                tailCenterX, bodyHeight + tailHeight
            )
            cubicTo(
                tailCenterX - tailWidth * 0.22f, bodyHeight + tailHeight,
                tailCenterX - tailWidth * 0.30f, bodyHeight + tailHeight * 0.45f,
                tailCenterX - tailWidth / 2f, bodyHeight
            )
            lineTo(radius, bodyHeight)
            arcTo(
                Rect(0f, bodyHeight - doubleRadius, doubleRadius, bodyHeight),
                90f, 90f, false
            )
            lineTo(0f, radius)
            arcTo(
                Rect(0f, 0f, doubleRadius, doubleRadius),
                180f, 90f, false
            )
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * 成就解锁全屏庆祝弹窗 - 带粒子效果和弹性动画
 */
@Composable
private fun AchievementCelebrationDialog(
    achievement: com.mobius.agent.data.local.entity.AffinityAchievementEntity,
    onDismiss: () -> Unit
) {
    val accentColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onBackground
    val dimColor = MaterialTheme.colorScheme.onSurfaceVariant
    val cardColor = MaterialTheme.colorScheme.surface
    val hapticFeedback = LocalHapticFeedback.current

    // 进场动画
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        hapticFeedback.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        kotlinx.coroutines.delay(100)
        visible = true
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            // 成就解锁是用户长期投入的高峰时刻，禁止点击 scrim 误关
            // 仅允许"太棒了！"按钮或返回键关闭，避免手抖错过庆祝
            dismissOnClickOutside = false,
            dismissOnBackPress = true,
            // 用满屏宽：平台默认宽度只有屏幕的 65%~80%，
            // 成就名 + 描述会被挤成两三行短句，读起来支离破碎。
            // 铺满后一行放得下，庆祝信息才是「一句话」。
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            // 成就弹窗：不添加任何全屏背景层 / Lottie 粒子（用户硬约束）
            // 仅保留居中卡片浮于 Dialog 默认 scrim 之上，干净克制
            androidx.compose.animation.AnimatedVisibility(
                visible = visible,
                enter = androidx.compose.animation.fadeIn() +
                    androidx.compose.animation.scaleIn(
                        initialScale = 0.5f,
                        // 「点赞」式微弹（规范 9：380/18 → dampingRatio 0.46 / stiffness 380）
                        animationSpec = MobiusMotion.MicroBounce
                    )
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 32.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(AppRadius.XLarge),
                    colors = CardDefaults.cardColors(
                        containerColor = cardColor
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = MobiusElevation.Raised),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 28.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // 庆祝图标（矢量 Material Icon，替代 emoji）
                        Icon(
                            imageVector = Icons.Filled.Celebration,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "成就解锁",
                            color = accentColor,
                            style = MaterialTheme.typography.labelLarge,
                            letterSpacing = 2.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = achievement.title,
                            color = textColor,
                            style = MaterialTheme.typography.headlineMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(Spacing.md))
                        // 描述单独一行，不再把「奖励」拼进同一串里折行
                        Text(
                            text = achievement.description,
                            color = dimColor,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(26.dp))
                        PrimaryButton(
                            text = "太棒了！",
                            onClick = {
                                hapticFeedback.performHapticFeedback(
                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove
                                )
                                onDismiss()
                            },
                            enabled = true, containerColor = accentColor, height = 48.dp
                        )
                    }
                }
            }
        }
    }
}

/**
 * 大肥鱼动画展示区
 * - eating + 视频可用：全屏播放进食视频，不叠加装饰（真实场景已足够丰富）
 * - 其他状态：图片 + 星星装饰
 *
 * 舞台的光晕由外层的 [AmbientHalo] 统一负责，这里不再画第二套光晕，
 * 避免页面上出现「两团光晕」；星星只保留这一处 Canvas 与一套闪烁节奏。
 * 不显示任何状态文字
 */
@Composable
private fun FishAnimationArea(
    animationPhase: String,
    stageSize: Dp,
    onFeedingComplete: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 喂食动作和登场短剧都在 FishCanvas 内部选（那边有统一的重抽逻辑），
    // 这里只需要判断「有没有登场短剧可用」来决定要不要进沉浸模式。
    //
    // 登场短剧：从「有出场感 / 有表现力」的动作里挑，
    // 并且**必须过 StageCatalog 白名单** ——
    // 白名单只保留「角色高度与其他动作一致」的，
    // 横向摊得太开的动作（躺着的、举风筝的）已隔离，
    // 否则上台时会出现「大一下小一下」。
    val appearanceScenes = remember {
        com.mobius.agent.pet.PetActionLibrary.ALL
            .filter { action ->
                action.tags.any {
                    it == com.mobius.agent.pet.PetActionTag.ENTER ||
                        it == com.mobius.agent.pet.PetActionTag.TRICK ||
                        it == com.mobius.agent.pet.PetActionTag.MOOD ||
                        it == com.mobius.agent.pet.PetActionTag.PLAY
                }
            }
            .filter { it.id in com.mobius.agent.pet.StageCatalog.STAGE_ACTIONS }
            .map { it to com.mobius.agent.pet.PetActionLibrary.assetPath(it) }
            .filter { (_, path) -> context.assetExists(path) }
    }
    // eating 状态 → 纯动画模式，不画装饰。
    //
    // 不用判断「动作抽到了没」—— 动作在 FishCanvas 内部选，
    // 那一帧还没抽到时会先显示静态立绘兜底，
    // 这里如果跟着退化成装饰模式，会有一次明显的模式跳变。
    val isAnimEating = animationPhase == "eating"
    // 任何动画模式（eating 或登场短剧）都隐藏装饰层，避免光晕/星星叠加破坏沉浸感
    val isAnimMode = isAnimEating || (animationPhase == "idle" && appearanceScenes.isNotEmpty())
    val hideDecoration = isAnimMode

    val infiniteTransition = rememberInfiniteTransition(label="decoration")

    // 星星闪烁 —— 舞台装饰只剩这一条动效
    val starTwinkle by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "star_twinkle"
    )

    // 容器：素材是「短边 = 512px、长边按比例」的画布（角色已裁掉空白）。
    // 容器**高度**由 stageSize 给出（按密度反算，物理像素正好 512）——
    // 1:1 显示，运行时零插值，边缘不糊。
    // 宽度交给内部的 ImageView（adjustViewBounds）按素材比例自适应。
    //
    // **不加背景色**：底层是氛围光晕，加了就把光晕盖死，
    // 角色会重新"贴"回纸面上（这是之前"贴纸感"的根源）。
    //
    // 旧版这里是 16:9 + scale(1.4f) + clipToBounds()，
    // 等效 2.1 倍运行时双线性插值（糊），而且放大的部分被裁掉（显示不全）。
    // 现在这些全部去掉 —— 放大交给离线转码，运行时只做 1:1。
    Box(
        modifier = if (isAnimMode) {
            Modifier
                .fillMaxWidth()
                .height(stageSize)
        } else {
            Modifier.size(280.dp)
        },
        contentAlignment = Alignment.Center
    ) {
        // 装饰层用 AnimatedVisibility 平滑淡入淡出，避免进食瞬间硬切
        // 视频模式（eating/idle）下隐藏装饰，保持纯白背景沉浸感
        AnimatedVisibility(
            visible = !hideDecoration,
            enter = fadeIn(animationSpec = tween(400)),
            exit = fadeOut(animationSpec = tween(400))
        ) {
            Box(contentAlignment = Alignment.Center) {
                // Neo-minimalism：仅保留 3 颗点缀星星（从 6 颗精简），更克制
                // 位置用比例，换容器尺寸也不会跑偏
                Canvas(modifier = Modifier.size(stageSize)) {
                    listOf(0.18f to 0.2f, 0.8f to 0.62f, 0.42f to 0.86f)
                        .forEachIndexed { index, (fx, fy) ->
                            val alpha = (starTwinkle + index * 0.2f) % 1f
                            drawStar(
                                Offset(size.width * fx, size.height * fy),
                                3.5f,
                                com.mobius.agent.ui.theme.StarGold.copy(alpha = alpha * 0.5f)
                            )
                        }
                }
                // 光晕由外层 AmbientHalo 统一提供，这里不再叠第二套
            }
        }
        // 动画模式：填满容器；图片模式：固定尺寸 + 渐进过渡
        val targetFishSize = if (isAnimEating) 280.dp else 240.dp
        val catSize by animateDpAsState(
            targetValue = targetFishSize,
            animationSpec = tween(durationMillis = 400),
            label = "cat_size"
        )
        FishCanvas(
            state = animationPhase,
            modifier = if (isAnimMode) {
                // 高度锁死 = 素材短边像素（= stageSize），
                // 宽度按素材比例自适应。
                // 各动作的角色高度因此完全一致 —— 不会大一下小一下。
                Modifier.height(stageSize)
            } else {
                Modifier.size(catSize)
            },
            interactive = !hideDecoration,  // 动画模式禁用触控倾斜
            useVideo = true,
            fitWidth = isAnimMode,
            // 首页固定常服：动作库只有常服一套 GIF，冬装没有配套动画。
            // 用户要求「选冬装后首页 GIF 不用变」—— 装扮只体现在聊天页。
            outfit = com.mobius.agent.data.FishOutfits.NORMAL,
            onVideoCompletion = if (animationPhase == "eating") onFeedingComplete else null
        )
    }
}

/**
 * 绘制小星星装饰
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStar(
    center: Offset,
    radius: Float,
    color: Color
) {
    val path = Path().apply {
        for (i in 0..4) {
            val angle = (i * 144 - 90).toDouble() * Math.PI / 180
            val x = center.x + (radius * Math.cos(angle)).toFloat()
            val y = center.y + (radius * Math.sin(angle)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    drawPath(path = path, color = color)
}

/**
 * 大肥鱼粮仓
 *
 * 和「成就」保持同一套次级卡样式：一张卡 + 一个可点的标题行。
 * 展开后是一排碗，点任意一碗先弹确认，避免误触直接喂掉。
 */
@Composable
private fun GranarySection(
    fishName: String,
    bowls: List<String>,
    expanded: Boolean,
    isFeeding: Boolean,
    dimColor: Color,
    onToggle: () -> Unit,
    onFeed: (String) -> Unit
) {
    val count = bowls.size
    val bowlScroll = rememberScrollState()
    var pendingFeedFoodId by remember { mutableStateOf<String?>(null) }

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        radius = AppCardTokens.RadiusLarge
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SectionToggleHeader(
                title = "大肥鱼粮仓",
                badge = "$count 碗",
                expanded = expanded,
                expandable = count > 0,
                onToggle = onToggle
            )

            if (count == 0) {
                Text(
                    text = "专注满 30 分钟，就能带一份大白饭回来",
                    style = MaterialTheme.typography.bodySmall,
                    color = dimColor,
                    modifier = Modifier.padding(
                        start = Spacing.lg,
                        end = Spacing.lg,
                        bottom = Spacing.md
                    )
                )
            } else {
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(animationSpec = tween(MobiusMotion.DurationBase)) +
                        expandVertically(animationSpec = tween(MobiusMotion.DurationBase)),
                    exit = fadeOut(animationSpec = tween(MobiusMotion.DurationFast)) +
                        shrinkVertically(animationSpec = tween(MobiusMotion.DurationFast))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(bowlScroll)
                            .padding(
                                start = Spacing.lg,
                                end = Spacing.lg,
                                bottom = Spacing.md
                            ),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        bowls.forEach { foodId ->
                            GranaryBowl(
                                foodId = foodId,
                                enabled = !isFeeding,
                                onClick = { pendingFeedFoodId = foodId }
                            )
                        }
                    }
                }
            }
        }
    }

    val foodIdToFeed = pendingFeedFoodId
    if (foodIdToFeed != null) {
        // 用项目自研的 GlassDialog 取代原生 AlertDialog：
        // 原生遮罩是纯黑半透明、弹窗是直角矩形，和 App 的冷调圆润体系割裂。
        GlassDialog(
            onDismissRequest = { pendingFeedFoodId = null },
            title = "投喂大白饭",
            actions = {
                GlassDialogActions(
                    dismissLabel = "取消",
                    onDismiss = { pendingFeedFoodId = null },
                    confirmLabel = "投喂",
                    onConfirm = {
                        pendingFeedFoodId = null
                        onFeed(foodIdToFeed)
                    }
                )
            }
        ) {
            Text(
                text = "是否确认要投喂“$fishName”一碗大白饭？",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 粮仓里的一只碗：透明底，点击先弹确认 */
@Composable
private fun GranaryBowl(
    foodId: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.9f else 1f,
        animationSpec = MobiusMotion.MicroBounce,
        label = "granary_bowl_press"
    )
    val hapticFeedback = LocalHapticFeedback.current

    Box(
        modifier = Modifier
            .size(48.dp)
            .scale(scale)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null
            ) {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        FoodCanvas(
            foodId = foodId,
            modifier = Modifier.fillMaxSize(),
            size = 48
        )
    }
}
