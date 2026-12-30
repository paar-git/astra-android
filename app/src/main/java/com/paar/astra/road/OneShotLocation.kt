package com.paar.astra.road

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * A single location fix, only while VOID is on the screen and only for a road check the owner just
 * asked for. Uses the platform LocationManager: car units may have no Google Play services. There is
 * no background permission, no repeated updates, and nothing is kept.
 */
object OneShotLocation {
    val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    private const val FIRST_TIMEOUT_MS = 10_000L
    private const val NEXT_TIMEOUT_MS = 4_000L

    fun hasPermission(context: Context): Boolean = PERMISSIONS.any { granted(context, it) }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("InlinedApi") // just the name "fused", and only added where it exists
    /** GPS first: only it is precise enough to tell a road from the one beside it, and it has a bearing. */
    fun providers(enabled: Collection<String>, precise: Boolean, sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (precise) add(LocationManager.GPS_PROVIDER)
        if (sdk >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { it in enabled }

    suspend fun take(context: Context, foreground: () -> Boolean): RoadFix {
        if (!foreground() || !hasPermission(context)) return RoadFix.None
        val manager = context.getSystemService(LocationManager::class.java) ?: return RoadFix.None
        if (!LocationManagerCompat.isLocationEnabled(manager)) return RoadFix.Off
        val providers = providers(manager.getProviders(true), granted(context, Manifest.permission.ACCESS_FINE_LOCATION))
        providers.forEachIndexed { i, provider ->
            val location = withTimeoutOrNull(if (i == 0) FIRST_TIMEOUT_MS else NEXT_TIMEOUT_MS) { fix(context, manager, provider) }
            // He may have left the app while the GPS was searching.
            if (!foreground()) return RoadFix.None
            if (location != null) return RoadFix.Found(location.forRoadCheck(SystemClock.elapsedRealtimeNanos()))
        }
        return RoadFix.None
    }

    @SuppressLint("MissingPermission") // take() checked it; a permission withdrawn since then is caught.
    private suspend fun fix(context: Context, manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, cancel, ContextCompat.getMainExecutor(context)) {
                    if (cont.isActive) cont.resume(it)
                }
            } catch (e: SecurityException) {
                if (cont.isActive) cont.resume(null)
            } catch (e: IllegalArgumentException) {
                if (cont.isActive) cont.resume(null) // the provider disappeared
            }
        }
}

/** Only what the check needs; an accuracy or bearing the system didn't measure is left out, not guessed. */
fun Location.forRoadCheck(nowElapsedNanos: Long): RoadLocation = RoadLocation(
    lat = latitude,
    lng = longitude,
    ageMs = ((nowElapsedNanos - elapsedRealtimeNanos) / 1_000_000).coerceAtLeast(0),
    accuracyM = if (hasAccuracy()) accuracy.toDouble() else null,
    headingDeg = if (hasBearing()) bearing.toDouble() else null,
    speedMps = if (hasSpeed()) speed.toDouble() else null,
)
