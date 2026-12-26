package com.mobius.agent.ui.whale

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobius.agent.R
import com.mobius.agent.ai.FishMoodResolver
import com.mobius.agent.util.assetExists
import com.mobius.agent.ui.components.AmbientHalo
import com.mobius.agent.ui.components.AppCard
import com.mobius.agent.ui.components.AppCardTokens
import com.mobius.agent.ui.components.LocalHomeHazeState
import dev.chrisbanes.haze.hazeChild
import com.mobius.agent.ui.components.FishAnimation
import com.mobius.agent.ui.components.FishCanvas
import com.mobius.agent.ui.components.FoodCanvas
import com.mobius.agent.ui.components.InlineSectionLabel
import com.mobius.agent.ui.components.PrimaryButton
import com.mobius.agent.ui.components.iconBaselineOffset
import com.mobius.agent.ui.theme.CuteTextFont
import com.mobius.agent.ui.theme.MobiusMotion
import com.mobius.agent.ui.theme.tabularNumbers
import com.mobius.agent.ui.theme.themedWeight
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 首页舞台的素材高度（物理像素）上限
 *
 * 素材是「角色高度统一 768px、宽度按比例」的近景画布（角色已裁掉空白）。
 * 舞台容器按显示尺寸解码（见 FishCanvas 的 decodeHeightPx），贴上去 1:1 不糊；
 * 这个值只是解码上限，舞台本身不会超过它。
 *
 * 宽度由 ImageView（adjustViewBounds）按各素材比例自适应，
 * 所以不同动作的角色高度完全一致。
 *
 * 改这个值必须同步改 assets/pet/anim/all/ 下的素材分辨率。
 */
private const val HERO_STAGE_PX = 768

/** 能上台的动作里最宽的宽高比（StageCatalog 的隔离线：归一化宽度 ≤ 768px @ 512 高） */
private const val HERO_STAGE_MAX_ASPECT = 1.5f

/** 舞台高度下限（物理像素）—— 窄屏 / 低密度屏不能比原来还小 */
private const val HERO_STAGE_MIN_PX = 512f

/**
 * 舞台高度（设计值，dp）
 *
 * 用户 2026-12-13：首页窗口稍微小一点，但还是比原来大。
 * 「最宽的动作刚好放得下」算出来约 650px，偏满；收一圈到 228dp，
 * 在设计基准（411dp 宽）上是 598px，仍高于原来的 512px。
 */
private const val HERO_STAGE_DP = 228f

/**
 * 首页构图的设计基准宽度（dp）
 *
 * 首页是在 411dp 宽（1080×2400 @ 420dpi）上排的。背景图 `home_meadow` 是按**像素**裁切的
 * （ContentScale.Crop），不会跟着系统「显示大小」变；而名字、称号胶囊、台词气泡这些
 * dp 组件会。手机把显示尺寸调大 → 密度变大 → dp 组件整体变大、往下挤，背景不动，
 * 看上去就是「整个首页相对背景向下移了」。
 *
 * 所以首页按「屏幕 dp 宽度 / 411」把密度缩一下：360dp 的手机乘 0.875，
 * 组件和背景回到同一套构图；411dp 的手机不变。
 */
private const val HERO_DESIGN_WIDTH_DP = 411f

/**
 * 首页构图缩放：屏幕 dp 宽度 / 设计基准（411dp），夹在 0.8 ~ 1.25
 *
 * MainScreen 在首页外面包一层 `CompositionLocalProvider(LocalDensity provides …)`：
 * 密度乘这个系数、字体缩放原样保留。屏幕 dp 宽度变了（系统「显示大小」/ 换机型），
 * 首页也跟着整体缩放，和按像素裁切的背景图保持同一套构图。
 */
fun homeLayoutScale(screenWidthDp: Int): Float =
    (screenWidthDp / HERO_DESIGN_WIDTH_DP).coerceIn(0.8f, 1.25f)

/**
 * 大肥鱼养成界面（默认首页）
 * 展示大肥鱼形象、好感度、食物库存、投喂交互、成就，并提供开始专注入口
 */
@OptIn(
    dev.chrisbanes.haze.ExperimentalHazeApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)
@Composable
fun FishScreen(
    onNavigateToFocus: () -> Unit,
    viewModel: FishViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val hapticFeedback = LocalHapticFeedback.current

    // 每次回到首页都检查一次心里话是否过期：刚聊完天 / 有新的主动消息后要换一句接上上下文
    LaunchedEffect(Unit) { viewModel.refreshInnerThought() }

    // 舞台高度：设计值 228dp 换算成像素，同时保证最宽的动作（宽高比 1.5）也放得下、
    // 不被 ImageView 按宽度缩回去。
    //
    // 这里的 density 已经是**按构图缩放过**的（MainScreen 里包了 CompositionLocalProvider，
    // 见 [homeLayoutScale]）：缩放后屏幕在布局里恒等于 411dp 宽，
    // 所以可用宽度就是 (411 - 左右各 20dp) × density，不用再读真实屏宽。
    val density = LocalDensity.current.density
    val stagePx = remember(density) {
        val byWidth = ((HERO_DESIGN_WIDTH_DP - 40) * density / HERO_STAGE_MAX_ASPECT).roundToInt()
        val byDesign = (HERO_STAGE_DP * density).roundToInt()
        minOf(byDesign, byWidth)
            .coerceIn(HERO_STAGE_MIN_PX.toInt(), HERO_STAGE_PX)
            // 宽度约束放在夹取**之后**：低密度屏被下限（512px）夹高后，
            // 最宽的动作（宽高比 1.5）就放不下了，会被 ImageView 按宽度缩回去。
            .coerceAtMost(byWidth)
    }
    val stageSize = (stagePx / density).dp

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

    // 离开首页时把残留的错误状态清掉，否则下次进来 Snackbar 会再弹一遍
    DisposableEffect(Unit) {
        onDispose { viewModel.clearError() }
    }

    val accentColor = MaterialTheme.colorScheme.primary
    val cardColor = MaterialTheme.colorScheme.surface
    val textColor = MaterialTheme.colorScheme.onBackground
    val dimColor = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        val userFish = state.userFish

        if (state.isLoading) {
            // 正在加载大肥鱼数据 - 在 Column 外层显示，确保居中
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = accentColor)
            }
        } else if (userFish != null) {
            val displayedThought = state.innerThought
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
                        .padding(horizontal = 20.dp)
                        .padding(
                            // 首屏整体略下移，让名称 / 专注按钮与背景草地视觉锚点对齐；
                            // 大字体增加的高度由外层纵向滚动承接。
                            top = 24.dp,
                            bottom = 96.dp + WindowInsets.navigationBars
                                .asPaddingValues().calculateBottomPadding()
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // ── 身份 ──
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = userFish.name,
                            color = textColor,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = themedWeight(FontWeight.Bold)
                        )
                    }

                    // 舞台区高度 = 角色高度 + 一点余量 + 头顶气泡槽。
                    //
                    // 角色钉在舞台底部，气泡槽固定高度在头顶 ——
                    // 换台词（一行/两行）时角色位置绝对稳定，不会上下漂。
                    // 余量只给 12dp：舞台区比角色大一圈就会在角色下面留出一条空白，
                    // 看着像「人物悬在上面，下面空一块」。
                    val stageArea = stageSize + 8.dp
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomCenter
            ) {
                val density = LocalDensity.current
                val bubbleTextStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = CuteTextFont,
                    textAlign = TextAlign.Center
                )
                val textMeasurer = rememberTextMeasurer()
                val bubbleWidth = maxWidth * 0.86f
                val bubbleWidthPx = with(density) {
                    (bubbleWidth - 36.dp).roundToPx()
                }
                // 当前这句话实际要占多高
                val bubbleTextHeight = remember(
                    bubbleWidthPx,
                    bubbleTextStyle,
                    displayedThought
                ) {
                    if (displayedThought.isNullOrBlank()) 0 else textMeasurer.measure(
                        text = AnnotatedString(displayedThought),
                        style = bubbleTextStyle,
                        constraints = androidx.compose.ui.unit.Constraints(
                            maxWidth = bubbleWidthPx.coerceAtLeast(1)
                        )
                    ).size.height
                }
                // 槽位按**两行**预留：一句 / 两句切换时舞台高度不变，
                // 角色在屏幕上的位置绝对稳定；真超过两行才往下撑。
                // 样本故意写得够长，保证在这个宽度下一定会折成两行。
                val twoLineHeight = remember(bubbleWidthPx, bubbleTextStyle) {
                    textMeasurer.measure(
                        text = AnnotatedString(
                            "这一行字用来量出两行台词的高度所以要写得足够长让它在这个宽度下折成两行"
                        ),
                        style = bubbleTextStyle,
                        constraints = androidx.compose.ui.unit.Constraints(
                            maxWidth = bubbleWidthPx.coerceAtLeast(1)
                        ),
                        maxLines = 2
                    ).size.height
                }
                val bubbleSlot = maxOf(
                    with(density) { twoLineHeight.toDp() } + 44.dp,
                    with(density) { bubbleTextHeight.toDp() } + 44.dp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(stageArea + bubbleSlot),
                contentAlignment = Alignment.BottomCenter
            ) {
                // ── 心里话气泡：贴在 GIF 正上方 ──
                //
                // 槽位按两行预留，气泡**贴着槽底**（尾巴始终指着角色头顶）：
                // 一句话时上面多留一行空，两句话时往上长 —— 角色位置不动。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(bubbleSlot)
                        .align(Alignment.TopCenter),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    displayedThought?.let { line ->
                        FishSpeechBubble(
                            text = line,
                            accent = accentColor,
                            modifier = Modifier.fillMaxWidth(0.86f),
                            onClick = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.refreshInnerThought(force = true)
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
                    AmbientHalo(
                        modifier = Modifier.size(stageSize * 1.18f),
                        diameter = stageSize * 1.18f
                    )
                    // 星星点缀：两粒，克制
                    // 用比例定位（而不是固定 px），容器尺寸变了也不会跑偏
                    val twinkle by rememberInfiniteTransition(label = "twinkle").animateFloat(
                        initialValue = 0.25f,
                        targetValue = 0.85f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(2400, easing = LinearEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "twinkle_alpha"
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        listOf(0.16f to 0.18f, 0.74f to 0.66f).forEachIndexed { i, (fx, fy) ->
                            val a = if (i == 0) twinkle else 1f - twinkle
                            drawStar(
                                Offset(size.width * fx, size.height * fy),
                                3.5f,
                                com.mobius.agent.ui.theme.StarGold.copy(alpha = a * 0.55f)
                            )
                        }
                    }
                    FishAnimationArea(
                        animationPhase = state.animationPhase,
                        accentColor = accentColor,
                        stageSize = stageSize,
                        onFeedingComplete = { viewModel.onFeedingVideoCompleted() }
                    )
                }
            }
            } // BoxWithConstraints

                    // 称号 / 状态胶囊那一行已经拿掉，下方组件整体上移，
                    // 这里再收紧一点，让「开始专注」更靠近首屏中部。
                    Spacer(modifier = Modifier.height(14.dp))

                // ── 主行动：开始专注 ──
                // 放在角色正下方，而不是页面最底。
                //
                // 专注是这个 App 的核心功能 —— 首页第一眼就要能看到它、能点到它。
                // 之前放在最底部，用户得滚过档案/投喂/成就才能找到，
                // 核心入口被埋了（用户明确反馈过这点）。
                //
                // 拇指区原则仍然成立：它在屏幕下半部分，手指够得到。
                PrimaryButton(
                    text = "开始专注",
                    onClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNavigateToFocus()
                    },
                    enabled = true,
                    containerColor = accentColor,
                    height = 56.dp,
                    textStyle = MaterialTheme.typography.titleMedium,
                    pill = true
                )

                Spacer(modifier = Modifier.height(22.dp))

                // ── 陪伴档案 ──
                // 好感度 + 进度合成一张卡，取代旧版的两张卡
                val nextMilestone = viewModel.getNextMilestone(userFish.affinityLevel)
                val isMax = viewModel.isMaxMilestone(userFish.affinityLevel)
                // 进度按**当前档位区间**归一（(当前 - 档位起点) / (档位终点 - 档位起点)），
                // 否则跨档时进度条会从接近满格倒退回零头。
                val (tierStart, tierEnd) = affinityTierRange(userFish.affinityLevel)
                val progress = (
                    (userFish.affinityLevel - tierStart).toFloat() /
                        (tierEnd - tierStart).toFloat()
                    ).coerceIn(0f, 1f)
                val animatedProgress by animateFloatAsState(
                    targetValue = progress,
                    animationSpec = tween(500),
                    label = "affinity_progress"
                )

                val profileCornerRadius = 30.dp
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val wreathPainter = painterResource(R.drawable.profile_wreath)
                    val wreathAspect = wreathPainter.intrinsicSize.let { size ->
                        if (size.width > 0f && size.height > 0f) {
                            size.height / size.width
                        } else {
                            685f / 2095f
                        }
                    }
                    // 按素材 intrinsic 比例计算，不用 FillBounds 拉伸。
                    val wreathHeight = maxWidth * wreathAspect
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = wreathHeight),
                        contentAlignment = Alignment.Center
                    ) {
                        AppCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                // hazeChild 默认按矩形绘制；先按卡片形状裁切，
                                // 模糊、白色蒙层与 Card 圆角才是同一个整体。
                                .clip(RoundedCornerShape(profileCornerRadius))
                                .then(
                                    if (LocalHomeHazeState.current != null) {
                                        Modifier.hazeChild(state = LocalHomeHazeState.current!!) {
                                            blurRadius = 18.dp
                                            inputScale = dev.chrisbanes.haze.HazeInputScale.Auto
                                            noiseFactor = 0.02f
                                            backgroundColor = Color.White
                                            tints = listOf(
                                                dev.chrisbanes.haze.HazeTint(
                                                    Color.White.copy(alpha = 0.24f)
                                                )
                                            )
                                        }
                                    } else Modifier
                                ),
                            containerColor = Color.White.copy(alpha = 0.44f),
                            radius = profileCornerRadius,
                            border = false
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // 左右避开两侧花叶；上下给花环顶/底枝条留空间。
                                    .padding(start = 30.dp, end = 30.dp, top = 30.dp, bottom = 26.dp)
                            ) {
                                androidx.compose.foundation.layout.FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    InlineSectionLabel(text = "陪伴档案")
                                    // 称号而不是数值 —— 进度条已经表达了“走到哪了”。
                                    Text(
                                        text = viewModel.getAffinityTitle(userFish.affinityLevel),
                                        color = accentColor,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = { animatedProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp),
                                    color = accentColor,
                                    trackColor = dimColor.copy(alpha = 0.15f),
                                    strokeCap = StrokeCap.Round
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    // 不摆内部数值：只说「离下一档称号还差一点」
                                    text = if (isMax) {
                                        "已经是它最亲密的一档了"
                                    } else {
                                        "离「${viewModel.getAffinityTitle(nextMilestone)}」还差一点"
                                    },
                                    color = dimColor,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        // 装饰层不接收触摸，不阻挡卡片；卡片增高时仅增加容器高度。
                        Image(
                            painter = wreathPainter,
                            contentDescription = null,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxWidth()
                                .height(wreathHeight),
                            contentScale = ContentScale.Fit
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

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

                Spacer(modifier = Modifier.height(18.dp))

                // ── 成就（折叠）──
                // 6 张成就卡片平铺要占掉大半屏 —— 折叠起来，只在需要时展开
                var achievementsExpanded by remember { mutableStateOf(false) }
                val unlockedCount = state.achievements.count { it.unlockedAt != null }
                val totalCount = state.achievements.size

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            achievementsExpanded = !achievementsExpanded
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    InlineSectionLabel(text = "成就")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "$unlockedCount / $totalCount",
                            color = dimColor,
                            style = MaterialTheme.typography.bodySmall.tabularNumbers()
                        )
                        Icon(
                            imageVector = if (achievementsExpanded) {
                                Icons.Filled.ExpandLess
                            } else {
                                Icons.Filled.ExpandMore
                            },
                            contentDescription = if (achievementsExpanded) "收起成就" else "展开成就",
                            tint = dimColor,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                AnimatedVisibility(
                    visible = achievementsExpanded,
                    enter = fadeIn(animationSpec = tween(220)) +
                        expandVertically(animationSpec = tween(220)),
                    exit = fadeOut(animationSpec = tween(180)) +
                        shrinkVertically(animationSpec = tween(180))
                ) {
                    Column {
                        state.achievements.forEach { achievement ->
                            val isUnlocked = achievement.unlockedAt != null
                            AppCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                containerColor = cardColor,
                                elevation = 0.dp,
                                radius = 14.dp
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isUnlocked) {
                                            Icons.Filled.EmojiEvents
                                        } else {
                                            Icons.Filled.Lock
                                        },
                                        contentDescription = null,
                                        tint = if (isUnlocked) accentColor else dimColor,
                                        modifier = Modifier
                                            .size(24.dp)
                                            .offset(y = iconBaselineOffset(MaterialTheme.typography.titleSmall))
                                    )
                                    Spacer(modifier = Modifier.size(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = achievement.title,
                                            color = if (isUnlocked) accentColor else dimColor,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = achievement.description,
                                            color = if (isUnlocked) textColor else dimColor,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    if (isUnlocked) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(28.dp))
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
 * 首页台词气泡
 *
 * 贴在 GIF 头顶，尾巴朝下指着它。点一下换一句。
 *
 * 高度交给外层固定槽位控制，气泡自身按内容伸展 ——
 * 一行/两行切换时，角色在屏幕上的位置不会跟着动。
 */
@Composable
private fun FishSpeechBubble(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bubbleColor = MaterialTheme.colorScheme.surface
    Surface(
        shape = SpeechBubbleShape(),
        color = bubbleColor,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.18f)),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            // 可爱字体：台词是它在说话，不是系统提示
            fontFamily = CuteTextFont,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                // 底部多留一个尾巴的高度：那一段不写字，只留给曲线尾巴
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)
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
    private val cornerRadiusDp: Float = 20f,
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
 * 成就弹窗里的庆祝动作：它开心地蹦起来（animated WebP，透明底，循环播）
 *
 * 素材与首页同一套动作库，角色比例一致；API 28 以下自动退成同名的静态兜底图。
 */
private const val CELEBRATION_ANIM_PATH = "pet/anim/all/037_dianji-huiying-kaixin-yuedong.webp"
private const val CELEBRATION_STILL_PATH =
    "pet/anim/all/037_dianji-huiying-kaixin-yuedong_still.webp"

/**
 * 成就解锁庆祝弹窗
 *
 * 构图：一句话的庆祝信息 + 一个「它替你高兴」的动作 —— 角色在卡片顶部蹦起来，
 * 下面依次是「成就解锁」小标签、成就名、描述；右上角一个 × 关闭。
 * 关闭只有右上角 × 和系统返回键两条路：点 scrim 不会关，避免手抖错过庆祝。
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
    val density = LocalDensity.current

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
            // 仅允许右上角 × 或返回键关闭，避免手抖错过庆祝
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
                        .padding(horizontal = 32.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cardColor
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 16.dp),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp)
                                .padding(top = 24.dp, bottom = 30.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // 庆祝动作：它替你高兴地蹦起来
                            Box(
                                modifier = Modifier.size(172.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                // 一圈柔光把角色从卡片底色里托出来，不加任何粒子
                                Box(
                                    modifier = Modifier
                                        .size(160.dp)
                                        .background(
                                            brush = Brush.radialGradient(
                                                listOf(
                                                    accentColor.copy(alpha = 0.18f),
                                                    accentColor.copy(alpha = 0.06f),
                                                    Color.Transparent
                                                )
                                            ),
                                            shape = CircleShape
                                        )
                                )
                                FishAnimation(
                                    assetPath = CELEBRATION_ANIM_PATH,
                                    fallbackPath = CELEBRATION_STILL_PATH,
                                    loop = true,
                                    // 按显示尺寸解码：素材 768px 高、这里只显示 ~150dp，
                                    // 让解码器直接出 1:1 的帧，贴上去不糊
                                    decodeHeightPx = with(density) { 150.dp.roundToPx() },
                                    modifier = Modifier.size(150.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // 「成就解锁」小标签
                            Text(
                                text = "成就解锁",
                                color = accentColor,
                                style = MaterialTheme.typography.labelMedium,
                                letterSpacing = 2.sp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(accentColor.copy(alpha = 0.10f))
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Text(
                                text = achievement.title,
                                color = textColor,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = CuteTextFont,
                                    fontSize = 24.sp,
                                    lineHeight = 34.sp,
                                    fontWeight = FontWeight.Normal
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            // 描述单独一行，不再把「奖励」拼进同一串里折行
                            Text(
                                text = achievement.description,
                                color = dimColor,
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // 右上角关闭：弹窗唯一的可见出口（系统返回键同样能关）
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(
                                    onClickLabel = "关闭",
                                    onClick = {
                                        hapticFeedback.performHapticFeedback(
                                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove
                                        )
                                        onDismiss()
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭",
                                tint = dimColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 大肥鱼动画展示区
 * - eating + 视频可用：全屏播放进食视频，不叠加装饰（真实场景已足够丰富）
 * - 其他状态：图片 + 光晕/星星装饰
 * 不显示任何状态文字
 */
@Composable
private fun FishAnimationArea(
    animationPhase: String,
    accentColor: Color,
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

    val infiniteTransition = rememberInfiniteTransition(label = "glow")

    // 光晕呼吸效果（仅非视频模式使用）
    val glowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_alpha"
    )
    val glowScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(2500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_scale"
    )
    val starTwinkle by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "star_twinkle"
    )

    // 容器：素材是「角色高度 = 768px、宽度按比例」的画布（角色已裁掉空白）。
    // 容器**高度**由 stageSize 给出（按密度 + 屏宽反算，物理像素贴近素材高度）——
    // 接近 1:1 显示，运行时几乎零插值，边缘不糊。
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
                // 外层光晕（呼吸效果）
                Box(
                    modifier = Modifier
                        .size(stageSize * 0.86f * glowScale)
                        .background(color = accentColor.copy(alpha = glowAlpha), shape = CircleShape)
                )
                // 中层光晕
                Box(
                    modifier = Modifier
                        .size(stageSize * 0.95f)
                        .background(color = accentColor.copy(alpha = 0.08f), shape = CircleShape)
                )
            }
        }
        // 动画模式：填满容器；图片模式：固定尺寸 + 渐进过渡
        val targetFishSize = if (isAnimEating) 280.dp else 240.dp
        val fishSize by animateDpAsState(
            targetValue = targetFishSize,
            animationSpec = tween(durationMillis = 400),
            label = "fish_size"
        )
        FishCanvas(
            state = animationPhase,
            modifier = if (isAnimMode) {
                // 高度锁死 = 舞台高度（= stageSize），
                // 宽度按素材比例自适应。
                // 各动作的角色高度因此完全一致 —— 不会大一下小一下。
                Modifier.height(stageSize)
            } else {
                Modifier.size(fishSize)
            },
            interactive = !hideDecoration,  // 动画模式禁用触控倾斜
            useVideo = true,
            fitWidth = isAnimMode,
            // 首页固定常服：动作库只有常服一套 GIF，冬装没有配套动画。
            // 用户要求「选冬装后首页 GIF 不用变」—— 装扮只体现在聊天页。
            outfit = com.mobius.agent.data.FishOutfits.NORMAL,
            // 按舞台的实际像素高度解码：贴上去 1:1 不糊，上传给 GPU 的像素也最少。
            decodeHeightPx = if (isAnimMode) with(LocalDensity.current) { stageSize.roundToPx() } else null,
            onVideoCompletion = if (animationPhase == "eating") onFeedingComplete else null
        )
    }
}

/**
 * 当前好感度所在的档位区间（起点, 终点）
 *
 * 阈值取自 [com.mobius.agent.ai.FishMoodResolver] 的里程碑常量 ——
 * 这里只是本地拼一份区间，不去动 ai/ 那边的解析器。
 */
private fun affinityTierRange(affinity: Int): Pair<Int, Int> = when {
    affinity < FishMoodResolver.AFFINITY_SHY -> 0 to FishMoodResolver.AFFINITY_SHY
    affinity < FishMoodResolver.AFFINITY_FAMILIAR ->
        FishMoodResolver.AFFINITY_SHY to FishMoodResolver.AFFINITY_FAMILIAR
    affinity < FishMoodResolver.AFFINITY_CLOSE ->
        FishMoodResolver.AFFINITY_FAMILIAR to FishMoodResolver.AFFINITY_CLOSE
    affinity < FishMoodResolver.AFFINITY_BONDED ->
        FishMoodResolver.AFFINITY_CLOSE to FishMoodResolver.AFFINITY_BONDED
    else -> FishMoodResolver.AFFINITY_BONDED to FishMoodResolver.AFFINITY_DEVOTED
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
 * 和「成就」保持同一套极简折叠样式：只有标题 + 右上角「n 碗」。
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

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = count > 0, onClick = onToggle)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            InlineSectionLabel(text = "大肥鱼粮仓")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "$count 碗",
                    color = dimColor,
                    style = MaterialTheme.typography.bodySmall.tabularNumbers()
                )
                if (count > 0) {
                    Icon(
                        imageVector = if (expanded) {
                            Icons.Filled.ExpandLess
                        } else {
                            Icons.Filled.ExpandMore
                        },
                        contentDescription = if (expanded) "收起粮仓" else "展开粮仓",
                        tint = dimColor,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .size(20.dp)
                    )
                }
            }
        }

        if (count == 0) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "专注满 30 分钟，就能带一份大白饭回来",
                style = MaterialTheme.typography.bodySmall,
                color = dimColor
            )
        } else {
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(animationSpec = tween(220)) +
                    expandVertically(animationSpec = tween(220)),
                exit = fadeOut(animationSpec = tween(180)) +
                    shrinkVertically(animationSpec = tween(180))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(bowlScroll)
                        .padding(top = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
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

    val foodIdToFeed = pendingFeedFoodId
    if (foodIdToFeed != null) {
        AlertDialog(
            onDismissRequest = { pendingFeedFoodId = null },
            title = {
                Text(
                    text = "投喂大白饭",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = themedWeight(FontWeight.SemiBold)
                )
            },
            text = {
                Text(
                    text = "是否确认要投喂“$fishName”一碗大白饭？",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingFeedFoodId = null
                        onFeed(foodIdToFeed)
                    }
                ) {
                    Text(
                        text = "投喂",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = themedWeight(FontWeight.SemiBold)
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingFeedFoodId = null }) {
                    Text(
                        text = "取消",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(AppCardTokens.RadiusLarge)
        )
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
