package com.paar.astra.device

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * Car head-unit mode: Astra runs standalone on the car's own Android multimedia system
 * (no phone, no Android Auto). Decides the default and the defaults that follow from it.
 */
object HeadUnit {

    /** On by default when the device can't make calls (no telephony) or Android says it is a car. */
    fun isCarUnitByDefault(hasTelephony: Boolean, uiModeType: Int): Boolean =
        !hasTelephony || uiModeType == Configuration.UI_MODE_TYPE_CAR

    fun detect(context: Context): Boolean {
        val telephony = try {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        } catch (e: RuntimeException) {
            true
        }
        val uiMode = context.getSystemService(UiModeManager::class.java)?.currentModeType ?: Configuration.UI_MODE_TYPE_NORMAL
        return isCarUnitByDefault(telephony, uiMode)
    }

    /** The name suggested at pairing: "Car" on a head unit, "<model> (Android)" on a phone. */
    fun defaultDeviceName(carUnit: Boolean, model: String?): String =
        if (carUnit) "Car" else "${model?.takeIf { it.isNotBlank() } ?: "Android"} (Android)"
}
