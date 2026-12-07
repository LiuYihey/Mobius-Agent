package com.mobius.agent.accessibility

import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.mobius.agent.MainActivity
import com.mobius.agent.util.FocusSessionState

/**
 * 专注锁机的拉回执行器
 *
 * ## 为什么不能直接 startActivity
 *
 * Android 10（API 29）起，后台启动 Activity 受 **BAL（Background Activity
 * Launch）** 限制。前台服务发 `startActivity` 把 App 拉回前台，
 * 在多数机型上会被系统**静默拦截** —— 不抛异常，就是没反应。
 * 于是「专注锁机」看起来在跑，实际根本拉不回来。
 *
 * 无障碍服务由系统托管，在窗口事件和周期前台检查中发现用户离开后，
 * 直接把现有 MainActivity 任务拉回前台。事件与轮询都汇到 [recall]，
 * 冷却时间避免短时间内重复启动。
 */
object FocusRecallController {

    /** 两次拉回之间的最小间隔（毫秒） */
    private const val RECALL_COOLDOWN_MS = 1500L

    /** 上次拉回的时间 */
    @Volatile
    private var lastRecallAt = 0L

    /**
     * 只豁免状态栏、通知面板等系统界面。桌面、设置和其它应用都算离开。
     * 授权发生在开始专注之前，因此专注中不需要给系统设置开例外。
     */
    private val EXEMPT_PACKAGES = setOf("com.android.systemui")

    /**
     * 判断某个包名是否应该豁免（不算切走）
     *
     * @param packageName 前台包名
     * @param selfPackage 自己的包名
     */
    fun isExempt(packageName: String?, selfPackage: String): Boolean {
        if (packageName == null) return true
        if (packageName == selfPackage) return true
        if (packageName in EXEMPT_PACKAGES) return true
        // 系统 UI 的各种子包（状态栏、导航栏、通知面板、系统对话框）
        if (packageName.startsWith("com.android.systemui")) return true
        return false
    }

    /**
     * 执行拉回
     *
     * @param context 上下文
     * @return 是否真的拉回了（冷却期内会返回 false）
     */
    fun recall(context: Context): Boolean {
        // 只在专注进行中才拉回
        if (!FocusSessionState.isActive) return false

        val now = System.currentTimeMillis()
        if (now - lastRecallAt < RECALL_COOLDOWN_MS) return false
        lastRecallAt = now

        return try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(MainActivity.EXTRA_FOCUS_MODE_RECALL, true)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            // 启动失败静默忽略，下次轮询会重试
            false
        }
    }

    /**
     * 无障碍事件里判断要不要拉回
     *
     * @param event 无障碍事件
     * @param selfPackage 自己的包名
     * @return 是否应该拉回
     */
    fun shouldRecallOnEvent(event: AccessibilityEvent?, selfPackage: String): Boolean {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event?.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return false
        }
        val pkg = event.packageName?.toString() ?: return false
        return shouldRecallPackage(pkg, selfPackage)
    }

    /** 周期检查当前前台窗口时使用同一套豁免规则。 */
    fun shouldRecallPackage(packageName: String?, selfPackage: String): Boolean =
        !isExempt(packageName, selfPackage)
}
