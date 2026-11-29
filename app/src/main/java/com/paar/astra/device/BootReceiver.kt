package com.paar.astra.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot / app update (system-protected broadcasts). Starts the device service if the owner
 * opted in and, on a car head unit, opens Astra's screen.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        StartTriggers.handle(context, intent.action)
    }
}

/**
 * Head-unit quick boot and ignition (ACC on) broadcasts, which vendors send without a
 * permission. Filtered to [StartTriggers.WAKE_ACTIONS]; all it can do is start Astra.
 */
class IgnitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in StartTriggers.WAKE_ACTIONS) return
        StartTriggers.handle(context, action)
    }
}
