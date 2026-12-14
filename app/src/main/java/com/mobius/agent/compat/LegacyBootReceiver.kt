package com.deepfocus.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // 显式校验 action：这两个都是系统受保护广播，第三方伪造的 intent
        // 如果 action 不对（或被清空）就直接丢弃，不让它继续往下走。
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        com.mobius.agent.service.BootReceiver().onReceive(context, intent)
    }
}
