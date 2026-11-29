package com.paar.astra.ui

/** The single status line on the car screen. */
enum class CarStatus { READY, LISTENING, THINKING, SPEAKING, OFFLINE }

object CarStatuses {
    /**
     * What Astra is doing right now, most important first. "Offline" only shows while the device
     * link is running and can't reach the server (it reconnects by itself).
     */
    fun of(
        listening: Boolean,
        transcribing: Boolean,
        thinking: Boolean,
        speaking: Boolean,
        linkRunning: Boolean,
        online: Boolean,
    ): CarStatus = when {
        listening -> CarStatus.LISTENING
        transcribing || thinking -> CarStatus.THINKING
        speaking -> CarStatus.SPEAKING
        linkRunning && !online -> CarStatus.OFFLINE
        else -> CarStatus.READY
    }
}
