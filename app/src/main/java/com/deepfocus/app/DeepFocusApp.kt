package com.deepfocus.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.deepfocus.app.ai.FishNotifier
import com.deepfocus.app.ai.ProactiveWorker
import com.deepfocus.app.ai.WakeSchedule
import com.deepfocus.app.detection.AppDetectionManager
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
class DeepFocusApp : Application(), Configuration.Provider {

    /** 应用级协程作用域，用于跑常驻的后台任务 */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Hilt EntryPoint，用于在 Application 中获取仓库实例 */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppDetectionEntryPoint {
        /** Agent 自管理唤醒：由它自己决定下一次什么时候醒来 */
        fun wakeSchedule(): WakeSchedule

        /** 插件注册表：首启释放预装件（通知 Worker 可能先于用户打开工作区） */
        fun pluginRegistry(): com.deepfocus.app.plugin.PluginRegistry

        /** 事件调度：启动时把没到点的提醒排上 */
        fun eventScheduler(): com.deepfocus.app.events.EventScheduler

        /** 经期预测对账 */
        fun cyclePredictor(): com.deepfocus.app.events.CyclePredictor

        /** 进程内主动行为调度（10 分钟一跳 + 随机抖动） */
        fun proactiveScheduler(): com.deepfocus.app.ai.ProactiveScheduler
    }

    override fun onCreate() {
        super.onCreate()
        // 初始化守护开关状态（从 SharedPreferences 恢复）
        AppDetectionManager.init(this)
        val entryPoint = EntryPointAccessors.fromApplication(
            this,
            AppDetectionEntryPoint::class.java
        )
        createNotificationChannel()
        // 主动消息渠道（用户能看见的那种）
        FishNotifier.createChannel(this)

        // 主动行为恢复「随机间隔 + 本地掷骰」的主循环：
        // - 进程内 10 分钟一跳（带 ±20% 抖动），App 活着时更灵敏；
        // - WorkManager 每 30 分钟兜底，App 不在也能醒。
        // agent 自己的 set_wakeup 只是一条可选的一次性计划，不再是每轮必排的定时器。
        applicationScope.launch {
            runCatching { entryPoint.proactiveScheduler().start(applicationScope) }
        }
        ProactiveWorker.schedule(this)

        // 插件预装释放 + 事件提醒排程 + 经期对账。
        // 必须在这里做一次：通知 Worker 可能在用户没打开工作区之前就被系统拉起。
        applicationScope.launch {
            runCatching { entryPoint.pluginRegistry().ensurePreinstalledReleased() }
            runCatching { entryPoint.cyclePredictor().reconcile() }
            runCatching { entryPoint.eventScheduler().scheduleAll() }
        }

        // 后台唤醒不再排固定周期：由 WakeSchedule 按 agent 指定的时刻排一次性任务。
        // 进程被系统杀掉也没关系，WorkManager 到点会把进程拉起来。
        //
        // 另外排一条每晚 01:00 的入睡任务：整理上下文 + 把起床唤醒排到 07:00。
        com.deepfocus.app.ai.NightlySleepWorker.schedule(this)
    }

    /**
     * WorkManager 用 Hilt 造 Worker
     *
     * 不实现这个，[ProactiveWorker] 的 @AssistedInject 依赖就注入不进去。
     */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    /**
     * 创建通知渠道
     * 渠道 ID: deep_focus_service
     * P2：minSdk=26 (O)，SDK_INT >= O 检查冗余已移除
     *
     * 需求 2：应用已取消一切用户可见通知（含通知权限申请）。
     * 此渠道仅供前台服务自身的"常驻通知"使用 —— Android 要求前台服务
     * 必须关联一条通知才能保持存活，但它不会打扰用户（IMPORTANCE_MIN，无声无角标）。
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
        /** 前台服务常驻通知渠道 ID（唯一保留的通知渠道） */
        const val NOTIFICATION_CHANNEL_ID = "deep_focus_service"
    }
}
