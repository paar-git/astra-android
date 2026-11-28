package com.paar.astra.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.paar.astra.graph

/** Starts the device service after boot / app update, only if the owner opted in. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val s = context.graph.settings.current
        if (s.startOnBoot && s.serviceEnabled && context.graph.api() != null) {
            AgentService.start(context)
        }
    }
}
