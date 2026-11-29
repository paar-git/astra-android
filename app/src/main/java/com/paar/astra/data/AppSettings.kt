package com.paar.astra.data

import android.content.Context
import android.os.Build
import com.paar.astra.device.HeadUnit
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
    /** Running standalone on the car's multimedia system (head unit), not on a phone. */
    val carUnit: Boolean,
    /** Car mode: bring Astra's screen up when the car starts. */
    val openOnStart: Boolean,
    /** After Astra answers a spoken question, listen again automatically. */
    val conversationMode: Boolean,
)

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("astra_settings", Context.MODE_PRIVATE)
    /** Detected once: no telephony or a car UI mode means this is most likely a head unit. */
    private val carUnitDetected = HeadUnit.detect(context)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsSnapshot> = _state.asStateFlow()
    val current: SettingsSnapshot get() = _state.value

    private fun flag(key: String, default: Boolean) = if (prefs.contains(key)) prefs.getBoolean(key, default) else default

    private fun read(): SettingsSnapshot {
        val carUnit = flag(K_CAR_UNIT, carUnitDetected)
        return snapshot(carUnit)
    }

    private fun snapshot(carUnit: Boolean) = SettingsSnapshot(
        baseUrl = prefs.getString(K_BASE_URL, null) ?: BaseUrls.DEFAULT,
        deviceName = prefs.getString(K_NAME, null) ?: HeadUnit.defaultDeviceName(carUnit, Build.MODEL),
        deviceId = prefs.getString(K_DEVICE_ID, null),
        paired = prefs.getBoolean(K_PAIRED, false),
        needsRepair = prefs.getBoolean(K_NEEDS_REPAIR, false),
        serviceEnabled = prefs.getBoolean(K_SERVICE, true),
        // On by default: after a restart Astra reconnects by herself (owner request 2026-11-29).
        startOnBoot = prefs.getBoolean(K_BOOT, true),
        readNotifications = prefs.getBoolean(K_READ_NOTIFICATIONS, false),
        spokenReplies = prefs.getBoolean(K_SPOKEN, true),
        carUnit = carUnit,
        // Unless the owner chose otherwise, these follow car mode.
        openOnStart = flag(K_OPEN_ON_START, carUnit),
        conversationMode = flag(K_CONVERSATION, carUnit),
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
    fun setCarUnit(value: Boolean) = edit { putBoolean(K_CAR_UNIT, value) }
    fun setOpenOnStart(value: Boolean) = edit { putBoolean(K_OPEN_ON_START, value) }
    fun setConversationMode(value: Boolean) = edit { putBoolean(K_CONVERSATION, value) }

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
        const val K_CAR_UNIT = "car_unit"
        const val K_OPEN_ON_START = "open_on_start"
        const val K_CONVERSATION = "conversation_mode"
    }
}
