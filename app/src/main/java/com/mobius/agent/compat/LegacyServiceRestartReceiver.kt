package com.deepfocus.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ServiceRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val forwarded = Intent(intent).apply {
            component = null
            `package` = context.packageName
            action = when (action) {
                "com.deepfocus.app.action.SERVICE_WATCHDOG" ->
                    "com.mobius.agent.action.SERVICE_WATCHDOG"
                "com.deepfocus.app.action.SERVICE_RESTART" ->
                    "com.mobius.agent.action.SERVICE_RESTART"
                "com.deepfocus.app.action.KEEPALIVE_ALARM" ->
                    com.mobius.agent.service.KeepAliveManager.ACTION_KEEPALIVE_ALARM
                else -> action
            }
        }
        com.mobius.agent.service.ServiceRestartReceiver().onReceive(context, forwarded)
    }
}
