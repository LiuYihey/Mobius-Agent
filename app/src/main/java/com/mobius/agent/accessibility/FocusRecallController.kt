package com.mobius.agent.accessibility

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import com.mobius.agent.MainActivity
import com.mobius.agent.util.FocusSessionState
import java.util.concurrent.atomic.AtomicLong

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

    /**
     * 上次拉回的时间（单调时钟，毫秒）
     *
     * 用 [SystemClock.elapsedRealtime] 而不是墙钟：系统时间被往回拨之后，
     * 墙钟算出来的间隔会一直小于冷却，锁机会**永久失效**。
     * 事件线程与周期检查可能同时进来，用 CAS 保证只有一方真正触发。
     */
    private val lastRecallAt = AtomicLong(0L)

    /**
     * 豁免包名：这些界面不算「切走」，不拉回。
     *
     * 除了系统 UI，还要放行来电 / 通话界面、闹钟、权限与安装弹窗 ——
     * 它们在专注中弹出时必须让用户能操作，否则用户连电话都接不了。
     */
    private val EXEMPT_PACKAGES = setOf(
        "com.android.systemui",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.incallui",
        "com.google.android.incallui",
        "com.android.deskclock",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    /**
     * 判断某个包名是否应该豁免（不算切走）
     *
     * 事件路径与周期检查都走这里，两边判定完全一致。
     *
     * @param packageName 前台包名
     * @param selfPackage 自己的包名
     * @param context 上下文；通话中一律豁免要靠它查音频 / 电话状态
     */
    fun isExempt(packageName: String?, selfPackage: String, context: Context): Boolean {
        if (packageName == null) return true
        if (packageName == selfPackage) return true
        if (packageName in EXEMPT_PACKAGES) return true
        // 系统 UI 的各种子包（状态栏、导航栏、通知面板、系统对话框）
        if (packageName.startsWith("com.android.systemui")) return true
        // 通话中一律豁免：来电 / 去电 / 会议必须让用户接得了
        if (isInCall(context)) return true
        return false
    }

    /**
     * 当前是否处于通话 / 会议中
     *
     * 音频模式命中 IN_CALL / IN_COMMUNICATION，或电话状态不是 IDLE，都算通话中。
     * 查不到（权限不足 / 服务缺失）时按「不在通话」处理，不影响正常锁机。
     */
    private fun isInCall(context: Context): Boolean = runCatching {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mode = audio?.mode ?: AudioManager.MODE_NORMAL
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            return@runCatching true
        }
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        telephony != null && telephony.callState != TelephonyManager.CALL_STATE_IDLE
    }.getOrDefault(false)

    /**
     * 执行拉回
     *
     * @param context 上下文
     * @return 是否真的拉回了（冷却期内会返回 false）
     */
    fun recall(context: Context): Boolean {
        // 只在专注进行中才拉回
        if (!FocusSessionState.isActive) return false

        val now = SystemClock.elapsedRealtime()
        val last = lastRecallAt.get()
        if (now - last < RECALL_COOLDOWN_MS) return false
        // 事件线程与轮询同时进来时只有一方抢到这次冷却窗口
        if (!lastRecallAt.compareAndSet(last, now)) return false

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
     * @param context 上下文（通话中豁免要靠它）
     * @return 是否应该拉回
     */
    fun shouldRecallOnEvent(
        event: AccessibilityEvent?,
        selfPackage: String,
        context: Context
    ): Boolean {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event?.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return false
        }
        val pkg = event.packageName?.toString() ?: return false
        return shouldRecallPackage(pkg, selfPackage, context)
    }

    /** 周期检查当前前台窗口时使用同一套豁免规则。 */
    fun shouldRecallPackage(
        packageName: String?,
        selfPackage: String,
        context: Context
    ): Boolean = !isExempt(packageName, selfPackage, context)
}
