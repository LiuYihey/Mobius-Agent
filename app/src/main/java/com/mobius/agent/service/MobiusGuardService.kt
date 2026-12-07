package com.mobius.agent.service

import android.content.Intent
import android.os.IBinder

/**
 * 旧版专注守护前台服务的兼容壳。
 *
 * 专注期间的窗口检测与拉回已经移到 [com.mobius.agent.accessibility.AppMonitorService]，
 * 不再需要常驻通知、UsageStats 轮询或 AlarmManager 反复拉起本服务。
 * 保留类名是为了让旧版本已注册的组件、START_STICKY 和系统重启请求都能安全落地。
 */
open class MobiusGuardService : android.app.Service() {

    override fun onCreate() {
        super.onCreate()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** 旧版通知 ID，供升级时主动取消残留通知。 */
        const val NOTIFICATION_ID = 1001
    }
}
