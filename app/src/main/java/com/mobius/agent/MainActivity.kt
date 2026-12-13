package com.mobius.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.mobius.agent.data.SeedData
import com.mobius.agent.data.local.dao.AffinityAchievementDao
import com.mobius.agent.data.local.dao.FishCatalogDao
import com.mobius.agent.data.local.dao.FoodCatalogDao
import com.mobius.agent.detection.AppDetectionManager
import com.mobius.agent.service.MobiusGuardService
import com.mobius.agent.service.KeepAliveManager
import com.mobius.agent.ui.MainScreen
import com.mobius.agent.ui.theme.MobiusTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 主 Activity
 * 应用入口，使用 Compose 构建 UI，使用 Hilt 进行依赖注入
 * 负责初始化种子数据、启动前台保活服务
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    companion object {
        /** Intent extra：专注模式防分心拉回标记，MobiusGuardService 检测到用户切屏时带上 */
        const val EXTRA_FOCUS_MODE_RECALL = "focus_mode_recall"

        /** Intent extra：桌宠点击后要打开聊天页 */
        const val EXTRA_OPEN_CHAT = "open_chat"

        /** Intent extra：桌宠双击后要打开投喂页 */
        const val EXTRA_OPEN_FEEDING = "open_feeding"

        // 事件值是单调递增的序号；0 表示没有待处理事件。
        // 多个收集者同时看到同一序号时，只有 compareAndSet 成功者执行导航。
        private val _navigateToFishEvent = MutableStateFlow(0L)

        /** 通知权限只主动问一次，被拒绝后不再反复弹 */
        private const val PREFS_NOTIFICATION = "mobius_notification"
        private const val KEY_NOTIFICATION_ASKED = "notifications_asked"
        val navigateToFishEvent = _navigateToFishEvent.asStateFlow()

        /** 触发跳转到大肥鱼 Tab */
        fun requestNavigateToFish() {
            _navigateToFishEvent.value += 1L
        }

        /** 原子领取指定序号的「去投喂」事件，避免旧序号被重复消费。 */
        fun consumeNavigateToFishEvent(eventId: Long): Boolean =
            eventId > 0L && _navigateToFishEvent.compareAndSet(eventId, 0L)

        /** 一次性导航事件流：MobiusGuardService 专注模式拉回时发射，MainScreen 跳 Focus 路由 */
        private val _focusRecallEvent = MutableStateFlow(0L)
        val focusRecallEvent = _focusRecallEvent.asStateFlow()

        /** 供 MobiusGuardService 调用：触发跳转回专注页 */
        fun requestFocusRecall() {
            _focusRecallEvent.value += 1L
        }

        /** 原子领取指定序号的专注拉回事件。 */
        fun consumeFocusRecallEvent(eventId: Long): Boolean =
            eventId > 0L && _focusRecallEvent.compareAndSet(eventId, 0L)

        /** 一次性导航事件流：桌宠点击后发射，MainScreen 跳 Chat 路由 */
        private val _navigateToChatEvent = MutableStateFlow(0L)
        val navigateToChatEvent = _navigateToChatEvent.asStateFlow()

        /** 供 DesktopPetService 调用：打开聊天页 */
        fun requestNavigateToChat() {
            _navigateToChatEvent.value += 1L
        }

        /** 原子领取指定序号的「去聊天」事件。 */
        fun consumeNavigateToChatEvent(eventId: Long): Boolean =
            eventId > 0L && _navigateToChatEvent.compareAndSet(eventId, 0L)
    }

    /** 通知权限：agent 的 timer 到点要靠通知栏提醒 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            getSharedPreferences(PREFS_NOTIFICATION, MODE_PRIVATE)
                .edit().putBoolean(KEY_NOTIFICATION_ASKED, true).apply()
        }

    /**
     * 只在第一次问：没有权限时 timer 到点只能在 App 里说话，通知栏收不到。
     * 用户拒绝过就不再反复弹（跟规则里「不骚扰」一致）。
     */
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val prefs = getSharedPreferences(PREFS_NOTIFICATION, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_NOTIFICATION_ASKED, false)) return
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchNavigationExtras(intent)
    }

    /**
     * 一次性分发外部导航。
     *
     * 处理后立刻移除 extra：Activity 因配置变更重建时会保留原 Intent，
     * 若再次读取这些标记，就会重复发射事件并覆盖用户当前所在页面。
     */
    private fun dispatchNavigationExtras(intent: Intent?) {
        intent ?: return
        // 专注模式防分心拉回：MobiusGuardService 检测到用户切屏后通过 Intent extra 通知
        if (intent.getBooleanExtra(EXTRA_FOCUS_MODE_RECALL, false)) {
            intent.removeExtra(EXTRA_FOCUS_MODE_RECALL)
            requestFocusRecall()
        }
        // 点通知 / 桌宠点击 → 打开聊天页
        if (intent.getBooleanExtra(EXTRA_OPEN_CHAT, false)) {
            intent.removeExtra(EXTRA_OPEN_CHAT)
            requestNavigateToChat()
        }
        // 桌宠双击 → 打开投喂页（大肥鱼 Tab）
        if (intent.getBooleanExtra(EXTRA_OPEN_FEEDING, false)) {
            intent.removeExtra(EXTRA_OPEN_FEEDING)
            requestNavigateToFish()
        }
    }

    override fun onStart() {
        super.onStart()
        // 主动消息要不要弹通知，看用户在不在聊天页
        AppVisibility.onForeground(true)
    }

    override fun onResume() {
        super.onResume()
        // 桌宠服务会因为「悬浮窗权限被撤 / 窗口挂不上」而自己停掉；
        // 用户在系统设置里重新授权回来时 App 已经在运行，onCreate 不会再跑一次，
        // 所以每次回到前台都补一次拉起（服务已在跑时是幂等的）。
        resumeDesktopPetIfEnabled()
    }

    override fun onStop() {
        super.onStop()
        AppVisibility.onForeground(false)
    }

    /** 大肥鱼形态目录 DAO */
    @Inject
    lateinit var fishCatalogDao: FishCatalogDao

    /** 食物目录 DAO */
    @Inject
    lateinit var foodFishCatalogDao: FoodCatalogDao

    /** 好感度成就 DAO */
    @Inject
    lateinit var achievementDao: AffinityAchievementDao

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 启用 edge-to-edge 沉浸式显示
        enableEdgeToEdge()
        // 不同 ROM 的 Activity 默认窗口动画可能把新页面从左上角带入；
        // 应用内部页面切换已全部取消转场，这里同步关闭窗口级入场/退场动画。
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        // 初始化守护开关状态（从 SharedPreferences 恢复）
        AppDetectionManager.init(this)
        setContent {
            MobiusTheme {
                MainScreen()
            }
        }
        // agent 的 timer 到点要靠通知栏提醒，所以首次启动问一次通知权限
        ensureNotificationPermission()
        // 主动节奏：抛硬币按作息窗口掷（见 CoinFlipPlanner），
        // agent 自己挂的 timer 落在 agent_timers 表里，进程重启也不丢。
        // 初始化所有种子数据
        initSeedData()
        // 清理旧版本可能仍在显示的专注守护通知；不再启动该前台服务。
        stopLegacyGuardService()
        // 用户开过桌宠：进程被杀 / 被划掉之后回到 App 就把服务拉起来，
        // 不然桌宠会「莫名消失」，得用户去设置里再拨一次开关。
        // （窗口只在桌面出现 —— 服务起来不等于窗口出现，见 DesktopPetService。）
        resumeDesktopPetIfEnabled()
        // 首次创建时分发；配置变更/重建由已恢复的 NavController 保留页面，
        // 即使系统再次交付原始 Intent，也不重复导航。
        if (savedInstanceState == null) {
            dispatchNavigationExtras(intent)
        }
    }

    /**
     * 初始化种子数据
     * 首次启动时插入：大肥鱼形态、食物目录、成就、格言
     */
    private fun initSeedData() {
        lifecycleScope.launch(Dispatchers.IO) {
            // 大肥鱼形态目录
            if (fishCatalogDao.getAllBreeds().isEmpty()) {
                fishCatalogDao.insertAll(SeedData.getSeedFishBreeds())
            }
            // 食物目录（只有大白饭一种）
            // 按 foodId 逐条补齐：老库里可能还留着已下架的食物行，
            // 多余的行不删（用户背包里可能还有存货），但目录本身要跟种子一致。
            val existingFoodIds = foodFishCatalogDao.getAllFoods()
                .map { it.foodId }
                .toSet()
            SeedData.getSeedFoods().forEach { seed ->
                if (seed.foodId !in existingFoodIds) {
                    foodFishCatalogDao.insertAll(listOf(seed))
                }
            }
            // 好感度成就
            // 按 milestone 逐条补齐：不能只在表空时插一次。
            // 否则版本更新新增的里程碑（如 milestone=200）对老用户永远不存在，
            // 而 milestone 是主键，重复插会直接冲突。
            val existingMilestones = achievementDao.getAllAchievements()
                .map { it.milestone }
                .toSet()
            SeedData.getSeedAchievements().forEach { seed ->
                if (seed.milestone in existingMilestones) {
                    // 已有记录：同步文案（标题/描述随版本调整）
                    achievementDao.updateTitle(seed.milestone, seed.title)
                    achievementDao.updateDescription(seed.milestone, seed.description)
                } else {
                    achievementDao.insertAll(listOf(seed))
                }
            }
        }
    }

    /** 停止新旧两个守护 Service 组件，并取消旧通知。 */
    private fun stopLegacyGuardService() {
        runCatching {
            stopService(Intent(this, MobiusGuardService::class.java))
            stopService(Intent(this, com.deepfocus.app.service.DeepFocusService::class.java))
            getSystemService(android.app.NotificationManager::class.java)
                .cancel(MobiusGuardService.NOTIFICATION_ID)
        }
        // 关掉「专注时强制锁机」的用户不该被重新注册保活 Job + 精确闹钟
        if (AppDetectionManager.isProtectionEnabled) {
            KeepAliveManager.schedule(this)
            KeepAliveManager.checkAccessibilityHealth(this)
        }
    }

    /**
     * 用户开过桌宠就把服务拉起来
     *
     * 服务是前台服务，Android 12+ 只允许在 App 可见时启动 —— 所以放在 Activity 里。
     * 没悬浮窗权限就不启（去设置页拨开关时会引导授权）。
     */
    private fun resumeDesktopPetIfEnabled() {
        val prefs = getSharedPreferences("mobius_pet", MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) return
        if (!com.mobius.agent.util.PermissionHelper.checkOverlayPermission(this)) return
        com.mobius.agent.pet.DesktopPetService.start(this)
    }
}
