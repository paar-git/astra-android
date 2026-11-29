package com.paar.astra.device

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.paar.astra.AstraApp
import com.paar.astra.graph

/**
 * The broadcasts that make Astra start by herself: a real boot, a "quick boot" and the ignition
 * (ACC on) signals that Chinese-style head units send when they wake from deep sleep.
 * Only actions on this explicit allowlist are acted on.
 */
object StartTriggers {

    enum class Trigger {
        /** Boot, quick boot or ignition on: connect, and in car mode bring Astra to the screen. */
        START,
        /** The app was updated: reconnect quietly, never pop up the screen. */
        UPDATE,
    }

    const val ACTION_BOOT = "android.intent.action.BOOT_COMPLETED"
    const val ACTION_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    /** Vendor boot / ignition broadcasts. Not protected by Android, so the effect stays harmless. */
    val WAKE_ACTIONS: Set<String> = setOf(
        "android.intent.action.QUICKBOOT_POWERON",
        "com.htc.intent.action.QUICKBOOT_POWERON",
        "android.intent.action.ACC_ON",
        "com.android.action.ACC_ON",
        "com.fyt.boot.ACCON",
        "com.microntek.bootcheck",
    )

    /** Some units repeat their wake broadcast; don't pop the screen up more than once a minute. */
    const val OPEN_DEBOUNCE_MS = 60_000L

    fun kind(action: String?): Trigger? = when (action) {
        null -> null
        ACTION_BOOT -> Trigger.START
        ACTION_PACKAGE_REPLACED -> Trigger.UPDATE
        in WAKE_ACTIONS -> Trigger.START
        else -> null
    }

    fun shouldStartService(startOnBoot: Boolean, serviceEnabled: Boolean, paired: Boolean): Boolean =
        startOnBoot && serviceEnabled && paired

    fun shouldOpenUi(
        trigger: Trigger,
        carUnit: Boolean,
        openOnStart: Boolean,
        canDrawOverlays: Boolean,
        alreadyVisible: Boolean,
        msSinceLastOpen: Long,
    ): Boolean = trigger == Trigger.START && carUnit && openOnStart && canDrawOverlays && !alreadyVisible &&
        msSinceLastOpen >= OPEN_DEBOUNCE_MS

    @Volatile private var lastOpenAt = 0L

    /** Shared by the manifest receivers and the service's runtime receiver. */
    fun handle(context: Context, action: String?) {
        val trigger = kind(action) ?: return
        val g = context.graph
        val s = g.settings.current
        if (shouldStartService(s.startOnBoot, s.serviceEnabled, g.api() != null)) AgentService.start(context)
        openUiIfWanted(context, trigger)
    }

    fun openUiIfWanted(context: Context, trigger: Trigger) {
        val s = context.graph.settings.current
        val now = System.currentTimeMillis()
        val open = shouldOpenUi(
            trigger,
            carUnit = s.carUnit,
            openOnStart = s.openOnStart,
            canDrawOverlays = Settings.canDrawOverlays(context),
            alreadyVisible = AstraApp.foreground,
            msSinceLastOpen = now - lastOpenAt,
        )
        if (!open) return
        // The launcher intent behaves like tapping Astra's icon: reuses the task if it exists.
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            context.startActivity(intent)
            lastOpenAt = now
        } catch (e: RuntimeException) {
            // Background start refused by this Android build: the service is still connected.
        }
    }
}
