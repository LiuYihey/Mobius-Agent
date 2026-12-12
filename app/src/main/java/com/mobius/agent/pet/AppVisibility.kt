package com.mobius.agent.pet

/**
 * 我们自己的 App 是否在前台
 *
 * 桌宠只停留在手机桌面 —— 进了 App 必须立刻收起来。
 * 这个判断不依赖任何权限：Activity 生命周期是进程内的事，
 * 由 [com.mobius.agent.MobiusApp] 的 `ActivityLifecycleCallbacks` 维护。
 */
object AppVisibility {

    /** 是否有 Activity 处于前台 */
    @Volatile
    var inForeground: Boolean = false
        private set

    internal fun onForeground() {
        inForeground = true
    }

    internal fun onBackground() {
        inForeground = false
    }
}
