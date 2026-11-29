package com.paar.astra.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Records one spoken turn from the microphone with [AudioRecord] (16 kHz mono 16-bit PCM),
 * without Google speech services. Stops on end of speech, the no-speech timeout, the 20 s cap
 * or when [stop] is set (the owner tapped stop). The audio stays in memory only.
 */
object MicCapture {
    const val SAMPLE_RATE = 16_000
    private const val FRAME_MS = 30L
    private const val FRAME_SAMPLES = (SAMPLE_RATE * FRAME_MS / 1000).toInt()

    /** Shorter than this, a manual stop with no detected speech isn't worth transcribing. */
    private const val MIN_MANUAL_MS = 600L

    class Result(val pcm: ByteArray, val heardSpeech: Boolean, val stoppedByOwner: Boolean, val durationMs: Long) {
        val worthSending: Boolean get() = pcm.isNotEmpty() && (heardSpeech || (stoppedByOwner && durationMs >= MIN_MANUAL_MS))
    }

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Returns null when the microphone can't be opened (permission, busy, unsupported). */
    @SuppressLint("MissingPermission") // Checked by hasPermission() first.
    suspend fun record(
        context: Context,
        stop: AtomicBoolean,
        detector: EndOfSpeechDetector = EndOfSpeechDetector(),
        onSpeechStart: () -> Unit = {},
    ): Result? = withContext(Dispatchers.IO) {
        if (!hasPermission(context)) return@withContext null
        earcon()
        val recorder = open() ?: return@withContext null
        val out = ByteArrayOutputStream(SAMPLE_RATE * 2 * 5)
        val frame = ShortArray(FRAME_SAMPLES)
        var announced = false
        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) return@withContext null
            while (coroutineContext.isActive && !stop.get()) {
                val n = recorder.read(frame, 0, frame.size)
                if (n < 0) return@withContext null // ERROR_INVALID_OPERATION / DEAD_OBJECT
                if (n == 0) continue
                out.write(Pcm.toLittleEndian(frame, n))
                val decision = detector.onFrame(Pcm.rms(frame, n), n * 1000L / SAMPLE_RATE)
                if (!announced && detector.heardSpeech) {
                    announced = true
                    onSpeechStart()
                }
                if (decision != EndOfSpeechDetector.Decision.CONTINUE) break
            }
        } catch (e: IllegalStateException) {
            return@withContext null
        } finally {
            try { recorder.stop() } catch (e: IllegalStateException) { /* never started */ }
            recorder.release()
        }
        Result(out.toByteArray(), detector.heardSpeech, stop.get(), detector.durationMs)
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val size = maxOf(min, FRAME_SAMPLES * 2 * 8)
        // VOICE_RECOGNITION skips some voice processing; many head units only implement MIC.
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val r = try {
                AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            } catch (e: RuntimeException) {
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) return r
            r?.release()
        }
        return null
    }

    /** A short beep so the driver knows Astra is listening without looking at the screen. */
    private suspend fun earcon() {
        val tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 60) } catch (e: RuntimeException) { return }
        try {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            delay(180) // Let the beep finish so it isn't recorded as speech.
        } finally {
            tone.release()
        }
    }
}
