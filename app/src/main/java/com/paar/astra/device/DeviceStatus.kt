package com.paar.astra.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.paar.astra.AstraApp
import com.paar.astra.BuildConfig
import com.paar.astra.data.DeviceContext
import com.paar.astra.graph

/** Snapshot of the phone's state for heartbeats and the phone_status tool. */
object DeviceStatus {

    data class Battery(val percent: Int, val charging: Boolean)

    fun battery(context: Context): Battery {
        val bm = context.getSystemService(BatteryManager::class.java)
        val percent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        // Sticky broadcast read: no receiver is actually registered.
        val sticky: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val fallback = sticky?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) level * 100 / scale else null
        }
        return Battery(percent ?: fallback ?: 0, charging)
    }

    fun networkType(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "bluetooth"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun ringerMode(context: Context): String = when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
        AudioManager.RINGER_MODE_NORMAL -> "normal"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        AudioManager.RINGER_MODE_SILENT -> "silent"
        else -> "unknown"
    }

    /** Android Auto is projecting, or this device *is* the car (head-unit mode). */
    fun inCar(context: Context): Boolean = CarState.inCar.value || context.graph.settings.current.carUnit

    fun context(context: Context): DeviceContext {
        val battery = battery(context)
        val carUnit = context.graph.settings.current.carUnit
        return DeviceContext(
            inCar = CarState.inCar.value || carUnit,
            foreground = AstraApp.foreground,
            battery = battery.percent,
            charging = battery.charging,
            appVersion = BuildConfig.VERSION_NAME,
            headUnit = carUnit,
        )
    }
}
