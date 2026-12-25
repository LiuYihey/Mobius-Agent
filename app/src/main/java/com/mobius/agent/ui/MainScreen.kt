package com.mobius.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mobius.agent.MainActivity
import com.mobius.agent.R
import com.mobius.agent.ui.whale.FishScreen
import com.mobius.agent.ui.components.SimpleNavEntry
import com.mobius.agent.ui.components.SimpleNavigationBar
import com.mobius.agent.ui.whale.FishSelectionScreen
import com.mobius.agent.ui.focus.FocusScreen
import com.mobius.agent.ui.settings.SettingsScreen
import com.mobius.agent.ui.chat.ChatScreen
import com.mobius.agent.ui.chat.ChatImageViewer
import com.mobius.agent.ui.settings.AiSettingsScreen
import com.mobius.agent.ui.settings.PersonaScreen
import com.mobius.agent.ui.settings.MemoryScreen
import com.mobius.agent.ui.settings.ImageGenSettingsScreen
import com.mobius.agent.ui.settings.TravelJournalScreen
import com.mobius.agent.ui.settings.PetSettingsScreen
import com.mobius.agent.ui.settings.AboutMeScreen
import com.mobius.agent.ui.workspace.WorkspaceScreen
import dev.chrisbanes.haze.haze
import androidx.compose.runtime.getValue

/**
 * 底部导航项数据类
 */
sealed class BottomNavItem(
    val route: String,
    val title: String
) {
    /** 大肥鱼（默认首页） */
    object Fish : BottomNavItem("fish", "大肥鱼")

    /** 与大肥鱼对话（取代原统计页） */
    object Chat : BottomNavItem("chat", "聊天")

    /** 工作区（2026-11-28：待办页升级成插件槽位宿主） */
    object Todo : BottomNavItem("todo", "工作区")

    /** 设置 */
    object Settings : BottomNavItem("settings", "设置")
}

/**
 * 底部导航栏渲染用的数据（与路由表一一对应）
 *
 * 「大肥鱼」Tab 用 **DeepSeek 官方鲸鱼标志位图**（`ic_whale.png`）——
 * 爪印是 FocusCat 的遗留，水波纹太抽象；这个 App 的一切思考都来自 DeepSeek，
 * 用它的标志既有辨识度又点题。
 *
 * 位图是**品牌渐变**，不能跟着主题色 tint —— 所以这两项的 tint 都是
 * `Color.Unspecified`（不加 ColorFilter，保留原色）。
 * 选中态靠下方的蜜糖色胶囊 + 标签色区分。
 */
@Composable
private fun bottomNavEntries(
    selectedTint: Color,
    unselectedTint: Color
): List<SimpleNavEntry> = listOf(
    SimpleNavEntry(
        route = BottomNavItem.Fish.route,
        label = BottomNavItem.Fish.title,
        icon = painterResource(R.drawable.ic_whale),
        tintSelected = Color.Unspecified,
        tintUnselected = Color.Unspecified,
        // 位图比方形矢量窄，放大一点视觉重量才配得上旁边两个方块
        iconSize = 26.dp
    ),
    SimpleNavEntry(
        route = BottomNavItem.Chat.route,
        label = BottomNavItem.Chat.title,
        icon = rememberVectorPainter(Icons.Filled.Chat),
        tintSelected = selectedTint,
        tintUnselected = unselectedTint
    ),
    SimpleNavEntry(
        route = BottomNavItem.Todo.route,
        label = BottomNavItem.Todo.title,
        icon = rememberVectorPainter(Icons.Filled.Widgets),
        tintSelected = selectedTint,
        tintUnselected = unselectedTint
    ),
    SimpleNavEntry(
        route = BottomNavItem.Settings.route,
        label = BottomNavItem.Settings.title,
        icon = rememberVectorPainter(Icons.Filled.Settings),
        tintSelected = selectedTint,
        tintUnselected = unselectedTint
    )
)

/**
 * 主界面入口
 * 根据大肥鱼选择状态决定显示选择页还是主界面
 */
@Composable
fun MainScreen(
    mainViewModel: MainViewModel = hiltViewModel()
) {
    val state by mainViewModel.state.collectAsStateWithLifecycle()

    // 当前装扮：换装后所有 FishCanvas 一起换，不用重启
    val outfit by mainViewModel.outfit.collectAsStateWithLifecycle(
        initialValue = com.mobius.agent.data.FishOutfits.NORMAL
    )

    // 初始状态与主界面之间直接切换，不产生整页位移或淡入。
    AnimatedContent(
        targetState = state,
        transitionSpec = {
            androidx.compose.animation.EnterTransition.None togetherWith
                androidx.compose.animation.ExitTransition.None
        },
        label = "main_state"
    ) { currentState ->
        when (currentState) {
            MainUiState.Loading -> {
                // 不做开屏动画：数据一查好就进主界面。
                // 这里只留一层底色，避免白屏闪一下。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                )
            }

            MainUiState.NeedFishSelection -> {
                FishSelectionScreen(
                    onFishCreated = { mainViewModel.checkFishExistence() }
                )
            }

            MainUiState.Ready -> {
                // 装扮从这里注入：首页 / 聊天 / 头像 / 生图预览都读同一个 LocalFishOutfit
                androidx.compose.runtime.CompositionLocalProvider(
                    com.mobius.agent.ui.components.LocalFishOutfit provides outfit
                ) {
                    MainTabScreen()
                }
            }        }
    }
}

/**
 * 主界面（底部导航 + 各页面）
 */
@Composable
private fun MainTabScreen() {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val hapticFeedback = LocalHapticFeedback.current

    // 统一的 Tab 切换导航：底部导航与首页卡片入口使用同一套逻辑，
    // 保证从首页进入大肥鱼后，底部点首页能正常返回（行为一致）
    // 硬约束：所有 Tab 导航必须经此 helper，禁止直接 navController.navigate 切 Tab
    val navigateToTab: (String) -> Unit = { route ->
        // 所有一级 Tab 都走同一套官方恢复逻辑。不要手动 pop 到某个 destination：
        // 一级页面可能带有保存状态，手动 pop 与 restoreState 混用会出现
        // “目标页已选中但当前内容没变”，旧插件详情也可能残留在 ViewModel 中。
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val currentRoute = currentDestination?.route

    // 键盘弹出时收起底栏（返回键交给系统先收键盘）
    //
    // 底栏的让位不能由「切状态 → 播一段 180ms 动画」驱动：
    // 键盘收完的瞬间输入框已经贴到底部，180ms 后底栏才展开把它顶上去，
    // 画面就会先变长、再缩回来 —— 用户看到的就是「菜单栏先消失再闪出来」。
    //
    // 改成直接用键盘 inset 换算进度：键盘退到哪儿，底栏就让出多少位置，
    // 两者共用同一条曲线，输入框只会单调下滑，不会回头。
    // 键盘高度记在 imePeak 里，收完 300ms 后清零，换一个高度的输入法也不会算错。
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    var imePeak by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(imeBottomPx) {
        if (imeBottomPx > imePeak) {
            imePeak = imeBottomPx
        } else if (imeBottomPx <= 0) {
            // 收起的收尾帧里 inset 会短暂闪一下 0，等它稳定再清零峰值
            kotlinx.coroutines.delay(300)
            imePeak = 0
        }
    }
    val navBottomInset = WindowInsets.navigationBars
        .asPaddingValues()
        .calculateBottomPadding()
    // 底栏自身高度：图标行 + 底部留白 + 系统导航条
    val bottomBarHeight = 72.dp + navBottomInset
    val bottomBarHeightPx = with(density) { bottomBarHeight.roundToPx() }.coerceAtLeast(1)
    // 键盘占掉的高度先从底栏额度里扣：扣满之前底栏完全让位，之后才逐步回来
    val imeSlotFraction = when {
        imeBottomPx <= 0 -> 1f
        imePeak <= 0 -> 0f
        else -> ((imePeak - imeBottomPx).toFloat() / bottomBarHeightPx).coerceIn(0f, 1f)
    }
    // 「键盘在不在」只用于重设软键盘模式，别每帧都设
    val isImeVisible = imeBottomPx > 0

    // 收集「去投喂」导航事件：StateFlow 持续收集，即使 MainActivity 已在前台也能响应
    val navigateToFish by com.mobius.agent.MainActivity.navigateToFishEvent.collectAsStateWithLifecycle()
    LaunchedEffect(navigateToFish) {
        if (com.mobius.agent.MainActivity.consumeNavigateToFishEvent(navigateToFish)) {
            // 只有原子领取成功的收集者执行一次，重建/重复事件不会二次导航。
            navigateToTab(BottomNavItem.Fish.route)
        }
    }

    // 收集「专注模式拉回」事件：无障碍服务（AppMonitorService）检测到用户切屏时触发
    // 用户切到其他应用 → 服务拉回 MainActivity → MainScreen 跳到 Focus 路由
    val focusRecall by com.mobius.agent.MainActivity.focusRecallEvent.collectAsStateWithLifecycle()
    LaunchedEffect(focusRecall) {
        if (com.mobius.agent.MainActivity.consumeFocusRecallEvent(focusRecall)) {
            // 跳到 Focus 路由（全屏页，非 Tab；若已在 Focus 页则 launchSingleTop 保证不重复创建）
            navController.navigate("focus") {
                launchSingleTop = true
            }
        }
    }

    // 收集「桌宠点击」事件：DesktopPetService 发射 → 跳到 Chat 路由
    val navigateToChat by com.mobius.agent.MainActivity.navigateToChatEvent.collectAsStateWithLifecycle()
    LaunchedEffect(navigateToChat) {
        if (com.mobius.agent.MainActivity.consumeNavigateToChatEvent(navigateToChat)) {
            // 与底栏共用 Tab 回退逻辑，通知进入聊天后四个 Tab 仍可确定性切换。
            navigateToTab(BottomNavItem.Chat.route)
        }
    }

    // 主动消息要不要弹通知，取决于用户此刻在不在聊天页
    LaunchedEffect(currentRoute) {
        com.mobius.agent.AppVisibility.onRoute(currentRoute)
    }
    val isFullScreen = currentRoute == "focus"
    val activity = remember(currentRoute) {
        generateSequence(navController.context) { ctx ->
            (ctx as? android.content.ContextWrapper)?.baseContext
        }.firstOrNull { it is android.app.Activity } as? android.app.Activity
    }
    // edge-to-edge 下由 Compose 的 imePadding 消费键盘 inset。
    // adjustResize 会让 DecorView 再缩一次，形成输入框与键盘之间的大空白。
    //
    // 不能只在切路由时设一次：从别的 App 切回来时窗口会重新布局，
    // 那一瞬间生效的可能是默认的 adjustResize —— 表现就是「输入一半切屏，
    // 回来后输入框和键盘之间多出一大截空白，切一下菜单栏又好了」。
    // 所以回到前台、键盘状态变化时都要重新钉一遍。
    val chatRoute = BottomNavItem.Chat.route
    val applySoftInputMode: () -> Unit = remember(activity, currentRoute) {
        {
            activity?.window?.setSoftInputMode(
                if (currentRoute == chatRoute) {
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                } else {
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                }
            )
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, currentRoute, activity) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            // ON_START 比 ON_RESUME 更早：赶在恢复后的第一帧布局之前把模式钉住，
            // 否则切屏回来会先按旧模式排一次（窗口缩一下），下一帧才纠正 —— 顶部条就是那样跳的
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START ||
                event == androidx.lifecycle.Lifecycle.Event.ON_RESUME
            ) {
                applySoftInputMode()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        applySoftInputMode()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // 不在这里改回 ADJUST_RESIZE：effect 重启（换路由 / 配置变化）时那一帧会按错模式布局
        }
    }
    LaunchedEffect(isImeVisible, currentRoute) { applySoftInputMode() }
    // 键盘弹出时收起底栏：大厂标准做法，输入框直接贴在键盘上方，
    // 不再让底栏占位把输入框顶出一个奇怪的空白。
    val homeHazeState = remember { dev.chrisbanes.haze.HazeState() }
    // 二级页（设置子页）也是沉浸的：它们有自己的返回栏，
    // 再挂一层底部 Tab 会让内容被压住半截，也让人误以为还能在 Tab 间跳。
    val subPageRoutes = setOf(
        "ai_settings", "persona", "journals", "image_settings", "memory", "pet", "about_me"
    )
    val isSubPage = currentRoute in subPageRoutes

    // 路由级的底栏显隐（全屏页 / 二级页不挂底栏），单独用一段短淡出
    val bottomBarRouteFraction by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (!isFullScreen && !isSubPage) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(160),
        label = "bottom_bar_route"
    )
    // 底栏此刻的实际显隐进度：键盘让位 × 路由显隐。
    // 聊天页按同一个值给底栏留位，两边永远同步，不存在「底栏回来了但留位还没动」。
    val bottomBarFraction = imeSlotFraction * bottomBarRouteFraction

    // 聊天图片全屏查看器：挂在最根层，才能盖住浮动底栏、铺满整屏
    var viewerImagePath by remember { mutableStateOf<String?>(null) }

    // 查看器打开时整屏是黑底：状态栏/手势条图标切成浅色，关掉再还原（各页面都是浅色底）
    val sysBarView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        val window = generateSequence(sysBarView.context as android.content.Context?) {
            (it as? android.content.ContextWrapper)?.baseContext
        }.filterIsInstance<android.app.Activity>().firstOrNull()?.window ?: return@SideEffect
        val lightIcons = viewerImagePath != null
        androidx.core.view.WindowCompat.getInsetsController(window, sysBarView).apply {
            isAppearanceLightStatusBars = !lightIcons
            isAppearanceLightNavigationBars = !lightIcons
        }
    }

    // 底栏数据要在组合期构造（位图要走 painterResource）
    val navScheme = MaterialTheme.colorScheme
    val navEntries = bottomNavEntries(
        selectedTint = navScheme.primary,
        unselectedTint = navScheme.onSurfaceVariant
    )

    Box(modifier = Modifier.fillMaxSize()) {
        // 背景常驻 MainTabScreen 根层，不随 currentRoute 条件卸载。
        // 否则首页 → 聊天/其他 Tab 时 painter 被销毁，返回首页会出现白底和重新加载闪烁。
        androidx.compose.foundation.Image(
            painter = painterResource(R.drawable.home_meadow),
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                // 只控制透明度，不按路由移出组合： painter 与 haze 状态始终保留。
                .alpha(
                    if (currentRoute == null || currentRoute == BottomNavItem.Fish.route) 1f else 0f
                )
                .then(Modifier.haze(homeHazeState)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop
        )
        Scaffold(
        containerColor = Color.Transparent,
        // 底部 inset 交给浮动底栏自己处理，避免 Scaffold 和底栏各算一次，
        // 键盘关闭时输入框和底栏之间会多出一截空白。
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        bottomBar = {
            // 高度每一帧都由 bottomBarFraction 算出来，没有独立的一段展开动画 ——
            // 键盘退多少，底栏就回来多少，两者共用同一条曲线。
            if (bottomBarFraction > 0.001f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(bottomBarHeight * bottomBarFraction)
                        .clipToBounds(),
                    // 内容贴底对齐：高度长出来时是「从键盘后面升上来」，不是从上往下掉
                    contentAlignment = androidx.compose.ui.Alignment.BottomCenter
                ) {
                    // 简洁底栏：自绘（非 M3 NavigationBar）
                    // M3 的 NavigationBar 会把底部系统手势 inset 挤进固定高度，
                    // 导致图标上方留白被压没、选中胶囊被裁切，故改为自绘以精确控制留白。
                    // 尝试过液态玻璃（多层 Canvas 模拟折射），在纯色背景上只呈现"脏边缘"，
                    // 反而破坏了简洁感，故回退到此方案。
                    SimpleNavigationBar(
                        // 高度不满时按自身完整高度排版、贴底裁切 ——
                        // 不加这一句，子组件会被压扁，图标和文字跟着挤变形
                        modifier = Modifier.wrapContentHeight(
                            align = androidx.compose.ui.Alignment.Bottom,
                            unbounded = true
                        ),
                        hazeState = when (currentRoute) {
                            BottomNavItem.Fish.route -> homeHazeState
                            else -> null
                        },
                        items = navEntries,
                        selectedRoute = currentDestination?.hierarchy
                            ?.firstOrNull { dest -> navEntries.any { it.route == dest.route } }
                            ?.route,
                        onSelect = { route ->
                            // Tab 切换是高频轻操作，按项目触觉规范使用 TextHandleMove（轻震）
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            navigateToTab(route)
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = BottomNavItem.Fish.route,
            // 全屏专注路由下面不再垫浅色主题背景；交叉淡入时也不会闪白。
            modifier = if (currentDestination?.route == "focus") {
                Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A141E))
            } else if (isFullScreen || isSubPage) {
                Modifier.fillMaxSize()
            } else if (currentRoute == BottomNavItem.Fish.route ||
                currentRoute == BottomNavItem.Chat.route
            ) {
                // 首页和聊天自己处理顶部/底栏 inset：
                // 首页壁纸延伸到浮动底栏后，聊天壁纸则只保留在消息区。
                Modifier.fillMaxSize()
            } else {
                Modifier.padding(innerPadding)
            },
            // 全屏页不应用 bottom padding，让视频真正铺满全屏。
            // 二级页同理：它有自己的 Scaffold，自己管系统栏 inset，
            // 这里再补一层会变成双倍底部留白。
            // NavHost 不承担任何页面转场。Navigation Compose 2.7 的组合动画
            // 在快速切换/状态恢复时可能残留位移，表现为新页面从左上角飞入；
            // 彻底移除转场，避免偶发位移、淡入黑屏和白色间隙。
            enterTransition = { androidx.compose.animation.EnterTransition.None },
            exitTransition = { androidx.compose.animation.ExitTransition.None },
            popEnterTransition = { androidx.compose.animation.EnterTransition.None },
            popExitTransition = { androidx.compose.animation.ExitTransition.None }
        ) {
            // 大肥鱼养成（默认首页）
            composable(BottomNavItem.Fish.route) {
                // 构图缩放：首页按「屏幕 dp 宽度 / 411」整体缩放（密度乘系数、字体缩放原样保留），
                // 和上面那张按像素裁切的背景图保持同一套构图 ——
                // 手机把系统「显示大小」调大时，dp 组件不会相对背景往下挤。
                val baseDensity = androidx.compose.ui.platform.LocalDensity.current
                val layoutScale = com.mobius.agent.ui.whale.homeLayoutScale(
                    androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
                )
                androidx.compose.runtime.CompositionLocalProvider(
                    com.mobius.agent.ui.components.LocalHomeHazeState provides homeHazeState,
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                        density = baseDensity.density * layoutScale,
                        fontScale = baseDensity.fontScale
                    )
                ) {
                    FishScreen(
                        onNavigateToFocus = {
                            navController.navigate("focus") { launchSingleTop = true }
                        }
                    )
                }
            }
            // 与大肥鱼对话（取代原统计页）
            composable(BottomNavItem.Chat.route) {
                ChatScreen(
                    onOpenPersona = { navController.navigate("persona") },
                    onOpenAiSettings = { navController.navigate("ai_settings") },
                    // 底栏的显示进度由这里统一算，聊天页据此给输入栏留位置 ——
                    // 两边用同一个值 + 同一条曲线，才不会出现「底栏没了但输入栏还留着空位」。
                    bottomBarFraction = bottomBarFraction,
                    onOpenImage = { viewerImagePath = it }
                )
            }
            // 工作区（插件槽位宿主；只展示与删除，没有和 agent 对话的入口）
            composable(BottomNavItem.Todo.route) {
                WorkspaceScreen(
                    onOpenChat = { navigateToTab(BottomNavItem.Chat.route) }
                )
            }
            // 设置
            composable(BottomNavItem.Settings.route) {
                SettingsScreen(
                    onNavigateToAiSettings = {
                        navController.navigate("ai_settings")
                    },
                    onNavigateToPersona = {
                        navController.navigate("persona")
                    },
                    onNavigateToJournals = {
                        navController.navigate("journals")
                    },
                    onNavigateToImageSettings = {
                        navController.navigate("image_settings")
                    },
                    onNavigateToMemory = {
                        navController.navigate("memory")
                    },
                    onNavigateToPet = {
                        navController.navigate("pet")
                    },
                    onNavigateToAboutMe = {
                        navController.navigate("about_me")
                    }
                )
            }
            // 关于我（城市 / 生日）
            composable(route = "about_me") {
                AboutMeScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 专注模式（全屏，无底部导航）
            composable(route = "focus") {
                FocusScreen(
                    onExit = { navController.popBackStack() }
                )
            }
            // API 配置
            composable(route = "ai_settings") {
                AiSettingsScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 大肥鱼人格卡
            composable(route = "persona") {
                PersonaScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 游历本（大肥鱼的旅行日记）
            composable(route = "journals") {
                TravelJournalScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 生图 API 配置（独立于聊天）
            composable(route = "image_settings") {
                ImageGenSettingsScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 大肥鱼的记忆
            composable(route = "memory") {
                MemoryScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            // 桌面大肥鱼（桌宠）
            composable(route = "pet") {
                PetSettingsScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }
        }

        // 聊天图片全屏查看器：盖在 Scaffold（含浮动底栏）之上的最顶层
        viewerImagePath?.let { path ->
            ChatImageViewer(path = path, onDismiss = { viewerImagePath = null })
        }
    }
}
