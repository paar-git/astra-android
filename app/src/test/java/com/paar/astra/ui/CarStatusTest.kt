package com.paar.astra.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CarStatusTest {
    private fun of(
        listening: Boolean = false,
        transcribing: Boolean = false,
        thinking: Boolean = false,
        speaking: Boolean = false,
        running: Boolean = true,
        online: Boolean = true,
    ) = CarStatuses.of(listening, transcribing, thinking, speaking, running, online)

    @Test
    fun statusLine() {
        assertEquals(CarStatus.READY, of())
        assertEquals(CarStatus.LISTENING, of(listening = true))
        assertEquals(CarStatus.THINKING, of(transcribing = true))
        assertEquals(CarStatus.THINKING, of(thinking = true))
        assertEquals(CarStatus.SPEAKING, of(speaking = true))
        assertEquals(CarStatus.OFFLINE, of(online = false))
        assertEquals("link off (owner disabled it): not 'offline'", CarStatus.READY, of(running = false, online = false))
        assertEquals("what she's doing wins over connectivity", CarStatus.LISTENING, of(listening = true, online = false))
        assertEquals(CarStatus.LISTENING, of(listening = true, speaking = true))
    }
}
