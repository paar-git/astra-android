package com.paar.astra.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val AstraViolet = Color(0xFF7C5CFF)
private val AstraTeal = Color(0xFF2EC4B6)

private val Light = lightColorScheme(primary = AstraViolet, secondary = AstraTeal)
private val Dark = darkColorScheme(primary = Color(0xFFB7A6FF), secondary = AstraTeal)

val EmergencyRed = Color(0xFFD32F2F)
val ResumeGreen = Color(0xFF2E7D32)

@Composable
fun AstraTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
