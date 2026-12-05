package com.deepfocus.app.pet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PetBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        com.mobius.agent.pet.PetBootReceiver().onReceive(context, intent)
    }
}

class PetBootActivity : com.mobius.agent.pet.PetBootActivity()
