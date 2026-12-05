package com.deepfocus.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        com.mobius.agent.service.BootReceiver().onReceive(context, intent)
    }
}
