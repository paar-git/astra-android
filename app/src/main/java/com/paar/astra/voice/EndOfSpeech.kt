package com.paar.astra.voice

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Decides when to stop recording from per-frame loudness (RMS of 16-bit samples). Pure, so it
 * is unit-tested. The noise floor adapts to the cabin (engine, fan, ducked music): it is
 * calibrated on the first frames, follows quieter frames quickly and louder ones slowly.
 */
class EndOfSpeechDetector(
    private val silenceAfterSpeechMs: Long = 1_200,
    private val noSpeechTimeoutMs: Long = 6_000,
    private val maxDurationMs: Long = 20_000,
    /** Speech must add up to this much before a following silence can end the turn. */
    private val minSpeechMs: Long = 150,
    /** Absolute floor for "this is speech" (16-bit RMS). */
    private val minSpeechRms: Double = 350.0,
    /** A frame is speech when it is this many times louder than the noise floor. */
    private val noiseRatio: Double = 2.5,
    private val calibrationMs: Long = 150,
) {
    enum class Decision { CONTINUE, END_OF_SPEECH, NO_SPEECH, MAX_DURATION }

    private var elapsedMs = 0L
    private var speechMs = 0L
    private var silenceMs = 0L
    private var noiseFloor = 0.0
    private var calibrationSum = 0.0
    private var calibrationFrames = 0

    val heardSpeech: Boolean get() = speechMs >= minSpeechMs
    val durationMs: Long get() = elapsedMs

    fun onFrame(rms: Double, frameMs: Long): Decision {
        elapsedMs += frameMs
        if (elapsedMs <= calibrationMs) {
            calibrationSum += rms
            calibrationFrames++
            noiseFloor = calibrationSum / calibrationFrames
        } else {
            val threshold = max(minSpeechRms, noiseFloor * noiseRatio)
            val loud = rms > threshold
            if (loud) {
                speechMs += frameMs
                silenceMs = 0
            } else {
                silenceMs += frameMs
            }
            // Down fast (to the quiet between words), up slowly, and not at all during speech.
            val rate = when {
                rms < noiseFloor -> 0.3
                loud -> 0.0
                else -> 0.05
            }
            noiseFloor += (rms - noiseFloor) * rate
        }
        return when {
            heardSpeech && silenceMs >= silenceAfterSpeechMs -> Decision.END_OF_SPEECH
            elapsedMs >= maxDurationMs -> Decision.MAX_DURATION
            !heardSpeech && elapsedMs >= noSpeechTimeoutMs -> Decision.NO_SPEECH
            else -> Decision.CONTINUE
        }
    }
}

object Pcm {
    fun rms(samples: ShortArray, count: Int = samples.size): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count)
    }

    /** 16-bit little-endian bytes, the layout WAV expects. */
    fun toLittleEndian(samples: ShortArray, count: Int = samples.size): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}

object Wav {
    const val HEADER_BYTES = 44

    /** Wraps 16-bit little-endian PCM in a RIFF/WAVE header, entirely in memory. */
    fun encode(pcm: ByteArray, sampleRate: Int = 16_000, channels: Int = 1): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val out = ByteArray(HEADER_BYTES + pcm.size)
        fun ascii(at: Int, s: String) = s.forEachIndexed { i, c -> out[at + i] = c.code.toByte() }
        fun int32(at: Int, v: Int) { for (i in 0..3) out[at + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        fun int16(at: Int, v: Int) { for (i in 0..1) out[at + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        ascii(0, "RIFF")
        int32(4, 36 + pcm.size)
        ascii(8, "WAVE")
        ascii(12, "fmt ")
        int32(16, 16) // PCM fmt chunk size
        int16(20, 1) // format: PCM
        int16(22, channels)
        int32(24, sampleRate)
        int32(28, byteRate)
        int16(32, blockAlign)
        int16(34, bitsPerSample)
        ascii(36, "data")
        int32(40, pcm.size)
        pcm.copyInto(out, HEADER_BYTES)
        return out
    }
}
