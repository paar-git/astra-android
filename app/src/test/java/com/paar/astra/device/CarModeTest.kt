package com.paar.astra.device

import android.content.res.Configuration
import com.paar.astra.device.StartTriggers.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadUnitTest {

    @Test
    fun carModeIsOnWithoutTelephonyOrInCarUiMode() {
        assertTrue(HeadUnit.isCarUnitByDefault(hasTelephony = false, uiModeType = Configuration.UI_MODE_TYPE_NORMAL))
        assertTrue(HeadUnit.isCarUnitByDefault(hasTelephony = true, uiModeType = Configuration.UI_MODE_TYPE_CAR))
        assertTrue(HeadUnit.isCarUnitByDefault(hasTelephony = false, uiModeType = Configuration.UI_MODE_TYPE_CAR))
        assertFalse(HeadUnit.isCarUnitByDefault(hasTelephony = true, uiModeType = Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(HeadUnit.isCarUnitByDefault(hasTelephony = true, uiModeType = Configuration.UI_MODE_TYPE_TELEVISION))
    }

    @Test
    fun defaultNameAtPairing() {
        assertEquals("Car", HeadUnit.defaultDeviceName(carUnit = true, model = "px6"))
        assertEquals("Pixel 9 (Android)", HeadUnit.defaultDeviceName(carUnit = false, model = "Pixel 9"))
        assertEquals("Android (Android)", HeadUnit.defaultDeviceName(carUnit = false, model = " "))
    }
}

class StartTriggersTest {

    @Test
    fun onlyAllowlistedActionsTrigger() {
        assertEquals(Trigger.START, StartTriggers.kind("android.intent.action.BOOT_COMPLETED"))
        assertEquals(Trigger.UPDATE, StartTriggers.kind("android.intent.action.MY_PACKAGE_REPLACED"))
        for (a in listOf(
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.ACC_ON",
            "com.android.action.ACC_ON",
            "com.fyt.boot.ACCON",
            "com.microntek.bootcheck",
        )) {
            assertEquals(a, Trigger.START, StartTriggers.kind(a))
        }
        assertNull(StartTriggers.kind(null))
        assertNull(StartTriggers.kind(""))
        assertNull(StartTriggers.kind("android.intent.action.ACC_OFF"))
        assertNull(StartTriggers.kind("android.intent.action.SCREEN_ON"))
        assertNull(StartTriggers.kind("android.intent.action.boot_completed"))
        assertNull(StartTriggers.kind("com.evil.START_ASTRA"))
    }

    @Test
    fun serviceStartsOnlyWhenOptedInAndPaired() {
        assertTrue(StartTriggers.shouldStartService(startOnBoot = true, serviceEnabled = true, paired = true))
        assertFalse(StartTriggers.shouldStartService(startOnBoot = false, serviceEnabled = true, paired = true))
        assertFalse(StartTriggers.shouldStartService(startOnBoot = true, serviceEnabled = false, paired = true))
        assertFalse(StartTriggers.shouldStartService(startOnBoot = true, serviceEnabled = true, paired = false))
    }

    @Test
    fun screenOpensOnlyInCarModeWithOverlayPermission() {
        fun open(
            trigger: Trigger = Trigger.START,
            car: Boolean = true,
            openOnStart: Boolean = true,
            overlay: Boolean = true,
            visible: Boolean = false,
            since: Long = Long.MAX_VALUE,
        ) = StartTriggers.shouldOpenUi(trigger, car, openOnStart, overlay, visible, since)

        assertTrue(open())
        assertFalse("app updates never pop up the screen", open(trigger = Trigger.UPDATE))
        assertFalse("phones don't pop up", open(car = false))
        assertFalse(open(openOnStart = false))
        assertFalse("Android forbids background starts without the overlay grant", open(overlay = false))
        assertFalse(open(visible = true))
        assertFalse("repeated wake broadcasts are debounced", open(since = 5_000))
        assertTrue(open(since = StartTriggers.OPEN_DEBOUNCE_MS))
    }
}
