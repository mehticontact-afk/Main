package com.example.sessionmeter

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AutoStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (AutoStart.isEnabled(context)) {
            AutoStart.registerNetworkTrigger(context)
            AutoStart.startService(context)
        }
    }
}
