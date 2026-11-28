package com.paar.astra.device

import android.content.Context
import android.util.Log
import androidx.car.app.connection.CarConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the phone is projecting to a car via Android Auto. Uses the official
 * [CarConnection] API; CONNECTION_TYPE_PROJECTION means Android Auto is active.
 */
object CarState {
    private val _inCar = MutableStateFlow(false)
    val inCar: StateFlow<Boolean> = _inCar.asStateFlow()

    /** Must be called on the main thread (observes LiveData). */
    fun start(context: Context) {
        try {
            CarConnection(context.applicationContext).type.observeForever { type ->
                _inCar.value = type == CarConnection.CONNECTION_TYPE_PROJECTION
            }
        } catch (e: RuntimeException) {
            Log.w("Astra", "Car connection state unavailable")
        }
    }
}
