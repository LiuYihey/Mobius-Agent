package com.mobius.agent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.mobius.agent.ai.AgentLoopWorker
import com.mobius.agent.ai.FishNotifier
import com.mobius.agent.detection.AppDetectionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Application 入口类
 * 使用 Hilt 进行依赖注入，注意：数据库初始化由 Hilt 处理，不在此处手动初始化
 */
@HiltAndroidApp
class MobiusApp : Application(), Configuration.Provider {

    /** 应用级协程作用域，用于跑常驻的后台任务 */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Hilt EntryPoint，用于在 Application 中获取仓库实例 */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppDetectionEntryPoint {
        /** agent 信箱的唯一消费者 */
        fun mailboxRunner(): com.mobius.agent.ai.MailboxRunner

        /** agent timer 调度（可以同时挂多个） */
        fun timerScheduler(): com.mobius.agent.ai.TimerScheduler

        /** 抛硬币规划（按作息窗口掷） */
        fun coinFlipPlanner(): com.mobius.agent.ai.CoinFlipPlanner

        /** 插件注册表：首启释放预装件（通知 Worker 可能先于用户打开工作区） */
        fun pluginRegistry(): com.mobius.agent.plugin.PluginRegistry

        /** 事件调度：启动时把没到点的提醒排上 */
        fun eventScheduler(): com.mobius.agent.events.EventScheduler

        /** 经期预测对账 */
        fun cyclePredictor(): com.mobius.agent.events.CyclePredictor
    }

    override fun onCreate() {
        super.onCreate()
        // 桌宠只停留在手机桌面：App 一进前台就要立刻收起来。
        // 用 Activity 生命周期判断，不依赖任何权限。
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0

            override fun onActivityStarted(activity: android.app.Activity) {
                if (started++ == 0) {
                    com.mobius.agent.pet.AppVisibility.onForeground()
                    com.mobius.agent.pet.PetEventBus.emit(
                        com.mobius.agent.pet.PetEventBus.AppVisibilityChanged(true)
                    )
                }
            }

            override fun onActivityStopped(activity: android.app.Activity) {
                if (--started <= 0) {
                    started = 0
                    com.mobius.agent.pet.AppVisibility.onBackground()
                    com.mobius.agent.pet.PetEventBus.emit(
                        com.mobius.agent.pet.PetEventBus.AppVisibilityChanged(false)
                    )
                }
            }

            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })

        // 先恢复旧版本地设置，再初始化依赖它们的商店和服务。
        com.mobius.agent.data.LegacyPrefsMigrator.migrate(this)
        // 初始化守护开关状态（从 SharedPreferences 恢复）
        AppDetectionManager.init(this)
        val entryPoint = EntryPointAccessors.fromApplication(
            this,
            AppDetectionEntryPoint::class.java
        )
        createNotificationChannel()
        // 主动消息渠道（用户能看见的那种）
        FishNotifier.createChannel(this)

        // 所有会触发 agent 的东西都先落信箱，再由唯一一个消费者排队处理：
        // - 进程活着：这条常驻循环处理；
        // - 进程不在：AgentLoopWorker（WorkManager）到点把进程拉起来处理。
        applicationScope.launch {
            runCatching { entryPoint.mailboxRunner().start() }
            // 只在没有计划时排一次：计划一旦定下就别重掷，否则「随机时刻」每次开 App 都漂
            runCatching { entryPoint.coinFlipPlanner().ensurePlan() }
        }
        AgentLoopWorker.schedule(this)

        // 插件预装释放 + 事件提醒排程 + 经期对账 + timer 重排。
        // 必须在这里做一次：通知 Worker 可能在用户没打开工作区之前就被系统拉起。
        applicationScope.launch {
            runCatching { entryPoint.pluginRegistry().ensurePreinstalledReleased() }
            runCatching { entryPoint.cyclePredictor().reconcile() }
            runCatching { entryPoint.eventScheduler().scheduleAll() }
            runCatching { entryPoint.timerScheduler().sync() }
        }
    }

    /**
     * WorkManager 用 Hilt 造 Worker
     *
     * 不实现这个，Worker 的 @AssistedInject 依赖就注入不进去。
     */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            // 我们自己的保活 Job 固定用 id 42001（KeepAliveManager.JOB_ID），
            // 把 WorkManager 的 job id 限制在它下面，两边不会互相顶掉。
            .setJobSchedulerJobIdRange(0, 41999)
            .build()

    /**
     * 创建通知渠道
     * 渠道 ID: mobius_service
     * P2：minSdk=26 (O)，SDK_INT >= O 检查冗余已移除
     *
     * 此渠道仅供桌面大肥鱼的前台服务通知使用（IMPORTANCE_MIN，无声无角标）。
     * 专注锁机由无障碍服务执行，不再显示常驻守护通知。
     */
    private fun createNotificationChannel() {
        val channelId = NOTIFICATION_CHANNEL_ID
        val name = getString(R.string.notification_channel_name)
        val descriptionText = getString(R.string.notification_channel_desc)
        val importance = NotificationManager.IMPORTANCE_MIN
        val channel = NotificationChannel(channelId, name, importance).apply {
            description = descriptionText
            // 守护服务通知不应发出声音
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
        }
        val notificationManager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        /** 前台服务常驻通知渠道 ID */
        const val NOTIFICATION_CHANNEL_ID = "mobius_service"
    }
}
