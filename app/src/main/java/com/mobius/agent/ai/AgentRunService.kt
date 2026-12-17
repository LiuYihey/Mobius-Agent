package com.mobius.agent.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mobius.agent.MainActivity
import com.mobius.agent.R

/**
 * agent 生成期间的前台保活服务
 *
 * 用户把 App 放到后台后，普通进程可能被系统冻结或限制联网，
 * 正在输出的回复就会莫名其妙断掉（典型表现是 DNS 解析失败）。
 * 生成期间挂一个低打扰的常驻通知，让进程保持前台优先级继续把回复跑完；
 * 一轮结束（或信箱空闲）立刻停掉，不留常驻通知。
 */
class AgentRunService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "启动生成保活前台服务失败：${e.message}")
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_CHAT, true)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("大肥鱼")
            .setContentText("正在回复，马上就好")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    companion object {
        private const val TAG = "AgentRunService"
        const val CHANNEL_ID = "mobius_agent_run"
        const val NOTIFICATION_ID = 2020

        fun ensureChannel(context: Context) {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "大肥鱼处理中",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "回复生成时保持后台继续输出"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }

        /** 拉起保活服务；后台启动被系统拒绝时静默跳过（不影响正常生成） */
        fun start(context: Context) {
            runCatching {
                val app = context.applicationContext
                ensureChannel(app)
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, AgentRunService::class.java)
                )
            }.onFailure {
                Log.w(TAG, "拉起生成保活服务失败：${it.message}")
            }
        }

        fun stop(context: Context) {
            runCatching {
                val app = context.applicationContext
                app.stopService(Intent(app, AgentRunService::class.java))
            }
        }
    }
}
