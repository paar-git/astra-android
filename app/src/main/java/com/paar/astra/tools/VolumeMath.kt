package com.paar.astra.tools

import kotlin.math.roundToInt

/** Converts between Astra's 0-100 volume and Android's per-device stream index (0..max). */
object VolumeMath {
    fun toIndex(percent: Int, max: Int): Int {
        if (max <= 0) return 0
        return (percent.coerceIn(0, 100) * max / 100.0).roundToInt().coerceIn(0, max)
    }

    fun toPercent(index: Int, max: Int): Int {
        if (max <= 0) return 0
        return (index.coerceIn(0, max) * 100.0 / max).roundToInt()
    }
}
