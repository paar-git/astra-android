package com.paar.astra.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Non-secret preferences. The token lives in [TokenStore], never here. */
data class SettingsSnapshot(
    val baseUrl: String,
    val deviceName: String,
    val deviceId: String?,
    val paired: Boolean,
    val needsRepair: Boolean,
    val serviceEnabled: Boolean,
    val startOnBoot: Boolean,
    val readNotifications: Boolean,
    val spokenReplies: Boolean,
)

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("astra_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsSnapshot> = _state.asStateFlow()
    val current: SettingsSnapshot get() = _state.value

    private fun read() = SettingsSnapshot(
        baseUrl = prefs.getString(K_BASE_URL, null) ?: BaseUrls.DEFAULT,
        deviceName = prefs.getString(K_NAME, null) ?: defaultDeviceName(),
        deviceId = prefs.getString(K_DEVICE_ID, null),
        paired = prefs.getBoolean(K_PAIRED, false),
        needsRepair = prefs.getBoolean(K_NEEDS_REPAIR, false),
        serviceEnabled = prefs.getBoolean(K_SERVICE, true),
        // On by default: after a restart Astra reconnects by herself (owner request 2026-11-29).
        startOnBoot = prefs.getBoolean(K_BOOT, true),
        readNotifications = prefs.getBoolean(K_READ_NOTIFICATIONS, false),
        spokenReplies = prefs.getBoolean(K_SPOKEN, true),
    )

    private fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _state.value = read()
    }

    fun setServer(baseUrl: String, deviceName: String) = edit {
        putString(K_BASE_URL, baseUrl)
        putString(K_NAME, deviceName)
    }

    fun setPaired(deviceId: String, name: String) = edit {
        putString(K_DEVICE_ID, deviceId)
        putString(K_NAME, name)
        putBoolean(K_PAIRED, true)
        putBoolean(K_NEEDS_REPAIR, false)
        remove(K_INBOX_CURSOR)
    }

    fun markNeedsRepair() {
        if (!current.needsRepair) edit { putBoolean(K_NEEDS_REPAIR, true) }
    }

    fun unpair() = edit {
        remove(K_DEVICE_ID)
        putBoolean(K_PAIRED, false)
        putBoolean(K_NEEDS_REPAIR, false)
        remove(K_INBOX_CURSOR)
    }

    fun setServiceEnabled(value: Boolean) = edit { putBoolean(K_SERVICE, value) }
    fun setStartOnBoot(value: Boolean) = edit { putBoolean(K_BOOT, value) }
    fun setReadNotifications(value: Boolean) = edit { putBoolean(K_READ_NOTIFICATIONS, value) }
    fun setSpokenReplies(value: Boolean) = edit { putBoolean(K_SPOKEN, value) }

    var inboxCursor: String?
        get() = prefs.getString(K_INBOX_CURSOR, null)
        set(value) { prefs.edit().putString(K_INBOX_CURSOR, value).apply() }

    private companion object {
        const val K_BASE_URL = "base_url"
        const val K_NAME = "device_name"
        const val K_DEVICE_ID = "device_id"
        const val K_PAIRED = "paired"
        const val K_NEEDS_REPAIR = "needs_repair"
        const val K_SERVICE = "service_enabled"
        const val K_BOOT = "start_on_boot"
        const val K_READ_NOTIFICATIONS = "read_notifications"
        const val K_SPOKEN = "spoken_replies"
        const val K_INBOX_CURSOR = "inbox_cursor"

        fun defaultDeviceName(): String {
            val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            return "$model (Android)"
        }
    }
}
