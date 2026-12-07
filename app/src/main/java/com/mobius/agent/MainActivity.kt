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

        /** 一次性导航事件流：「去投喂」时发射 true，MainScreen 收集后跳大肥鱼 Tab */
        private val _navigateToFishEvent = MutableStateFlow(false)

        /** 通知权限只主动问一次，被拒绝后不再反复弹 */
        private const val PREFS_NOTIFICATION = "mobius_notification"
        private const val KEY_NOTIFICATION_ASKED = "notifications_asked"
        val navigateToFishEvent = _navigateToFishEvent.asStateFlow()

        /** 触发跳转到大肥鱼 Tab */
        fun requestNavigateToFish() {
            _navigateToFishEvent.value = true
        }

        /** 供 MainScreen 消费后调用：重置标志，避免重复跳转 */
        fun requestNavigateToFishConsumed() {
            _navigateToFishEvent.value = false
        }

        /** 一次性导航事件流：MobiusGuardService 专注模式拉回时发射 true，MainScreen 跳 Focus 路由 */
        private val _focusRecallEvent = MutableStateFlow(false)
        val focusRecallEvent = _focusRecallEvent.asStateFlow()

        /** 供 MobiusGuardService 调用：触发跳转回专注页 */
        fun requestFocusRecall() {
            _focusRecallEvent.value = true
        }

        /** 供 MainScreen 消费后调用：重置标志 */
        fun requestFocusRecallConsumed() {
            _focusRecallEvent.value = false
        }

        /** 一次性导航事件流：桌宠点击后发射 true，MainScreen 跳 Chat 路由 */
        private val _navigateToChatEvent = MutableStateFlow(false)
        val navigateToChatEvent = _navigateToChatEvent.asStateFlow()

        /** 供 DesktopPetService 调用：打开聊天页 */
        fun requestNavigateToChat() {
            _navigateToChatEvent.value = true
        }

        /** 供 MainScreen 消费后调用：重置标志 */
        fun requestNavigateToChatConsumed() {
            _navigateToChatEvent.value = false
        }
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
        // 专注模式防分心拉回：MobiusGuardService 检测到用户切屏后通过 Intent extra 通知
        if (intent.getBooleanExtra(EXTRA_FOCUS_MODE_RECALL, false)) {
            requestFocusRecall()
        }
        // 点通知 / 桌宠点击 → 打开聊天页
        if (intent.getBooleanExtra(EXTRA_OPEN_CHAT, false)) {
            requestNavigateToChat()
        }
        // 桌宠双击 → 打开投喂页（大肥鱼 Tab）
        if (intent.getBooleanExtra(EXTRA_OPEN_FEEDING, false)) {
            requestNavigateToFish()
        }
    }

    override fun onStart() {
        super.onStart()
        // 主动消息要不要弹通知，看用户在不在聊天页
        AppVisibility.onForeground(true)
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
        // 处理冷启动时的专注模式拉回 Intent（进程被杀后重新拉起）
        if (intent?.getBooleanExtra(EXTRA_FOCUS_MODE_RECALL, false) == true) {
            requestFocusRecall()
        }
        // 处理冷启动时的「去聊天」Intent（点通知进来，进程未在运行时）
        if (intent?.getBooleanExtra(EXTRA_OPEN_CHAT, false) == true) {
            requestNavigateToChat()
        }
        // 处理冷启动时的「去投喂」Intent（桌宠双击，进程未在运行时）
        if (intent?.getBooleanExtra(EXTRA_OPEN_FEEDING, false) == true) {
            requestNavigateToFish()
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
        KeepAliveManager.schedule(this)
        KeepAliveManager.checkAccessibilityHealth(this)
    }
}
