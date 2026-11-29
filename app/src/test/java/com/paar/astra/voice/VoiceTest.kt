package com.paar.astra.voice

import com.paar.astra.voice.EndOfSpeechDetector.Decision
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EndOfSpeechDetectorTest {
    private val frame = 30L

    /** Feeds [ms] of frames at [rms]; returns the first non-CONTINUE decision (or CONTINUE) and when. */
    private fun EndOfSpeechDetector.feed(rms: Double, ms: Long): Pair<Decision, Long> {
        var t = 0L
        while (t < ms) {
            t += frame
            val d = onFrame(rms, frame)
            if (d != Decision.CONTINUE) return d to t
        }
        return Decision.CONTINUE to t
    }

    @Test
    fun endsAboutOnePointTwoSecondsAfterSpeech() {
        val d = EndOfSpeechDetector()
        assertEquals(Decision.CONTINUE, d.feed(100.0, 600).first) // quiet cabin
        assertEquals(Decision.CONTINUE, d.feed(3000.0, 1500).first) // "what's the weather"
        assertTrue(d.heardSpeech)
        val (decision, after) = d.feed(100.0, 3000)
        assertEquals(Decision.END_OF_SPEECH, decision)
        assertTrue("ended after $after ms", after in 1_200L..1_260L)
    }

    @Test
    fun shortPausesBetweenWordsDoNotEndTheTurn() {
        val d = EndOfSpeechDetector()
        d.feed(100.0, 300)
        repeat(5) {
            assertEquals(Decision.CONTINUE, d.feed(2500.0, 600).first)
            assertEquals(Decision.CONTINUE, d.feed(120.0, 700).first)
        }
        assertTrue(d.heardSpeech)
    }

    @Test
    fun nothingSaidStopsAfterSixSeconds() {
        val d = EndOfSpeechDetector()
        val (decision, at) = d.feed(150.0, 10_000)
        assertEquals(Decision.NO_SPEECH, decision)
        assertEquals(6_000L, at)
        assertFalse(d.heardSpeech)
    }

    @Test
    fun aClickIsNotSpeech() {
        val d = EndOfSpeechDetector()
        d.feed(100.0, 300)
        d.feed(5000.0, 60) // door click, 2 frames
        val (decision, _) = d.feed(100.0, 8_000)
        assertEquals(Decision.NO_SPEECH, decision)
    }

    @Test
    fun steadyLoudCabinNoiseIsLearnedAsNoise() {
        val d = EndOfSpeechDetector()
        // Highway noise well above the absolute threshold, from the very first frame.
        assertEquals(Decision.NO_SPEECH, d.feed(900.0, 10_000).first)
        val d2 = EndOfSpeechDetector()
        d2.feed(900.0, 500)
        assertEquals(Decision.CONTINUE, d2.feed(4000.0, 1000).first)
        assertEquals(Decision.END_OF_SPEECH, d2.feed(900.0, 3000).first)
    }

    @Test
    fun neverRecordsMoreThanTwentySeconds() {
        val d = EndOfSpeechDetector()
        d.feed(100.0, 300)
        val (decision, _) = d.feed(3000.0, 30_000)
        assertEquals(Decision.MAX_DURATION, decision)
        assertEquals(20_010L, d.durationMs) // 667 frames of 30 ms
    }
}

class PcmAndWavTest {

    @Test
    fun rmsOfKnownSignals() {
        assertEquals(0.0, Pcm.rms(ShortArray(10)), 0.0)
        assertEquals(1000.0, Pcm.rms(shortArrayOf(1000, -1000, 1000, -1000)), 1e-9)
        assertEquals(0.0, Pcm.rms(ShortArray(4), 0), 0.0)
        assertEquals(3.0, Pcm.rms(shortArrayOf(3, 3, 99), 2), 1e-9)
    }

    @Test
    fun samplesAreLittleEndian() {
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0xFF.toByte(), 0xFF.toByte()), Pcm.toLittleEndian(shortArrayOf(0x1234, -1)))
        assertEquals(2, Pcm.toLittleEndian(shortArrayOf(1, 2, 3), 1).size)
    }

    @Test
    fun wavHeaderIs16kMono16Bit() {
        val pcm = ByteArray(32_000) { (it % 7).toByte() } // one second
        val wav = Wav.encode(pcm, sampleRate = 16_000, channels = 1)
        assertEquals(44 + pcm.size, wav.size)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size, b.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, b.getInt(16))
        assertEquals(1, b.getShort(20).toInt()) // PCM
        assertEquals(1, b.getShort(22).toInt()) // mono
        assertEquals(16_000, b.getInt(24))
        assertEquals(32_000, b.getInt(28)) // byte rate
        assertEquals(2, b.getShort(32).toInt()) // block align
        assertEquals(16, b.getShort(34).toInt()) // bits
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size, b.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun captureWorthSending() {
        assertTrue(MicCapture.Result(ByteArray(10), heardSpeech = true, stoppedByOwner = false, durationMs = 2000).worthSending)
        assertFalse(MicCapture.Result(ByteArray(10), heardSpeech = false, stoppedByOwner = false, durationMs = 6000).worthSending)
        assertTrue(MicCapture.Result(ByteArray(10), heardSpeech = false, stoppedByOwner = true, durationMs = 900).worthSending)
        assertFalse(MicCapture.Result(ByteArray(10), heardSpeech = false, stoppedByOwner = true, durationMs = 200).worthSending)
        assertFalse(MicCapture.Result(ByteArray(0), heardSpeech = true, stoppedByOwner = false, durationMs = 2000).worthSending)
    }
}
