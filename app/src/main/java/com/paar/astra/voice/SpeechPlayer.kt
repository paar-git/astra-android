package com.paar.astra.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

/** Plays one speech file at a time with MediaPlayer (chat screen). */
class SpeechPlayer {
    private var player: MediaPlayer? = null

    fun play(file: File, onDone: () -> Unit = {}) {
        stop()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { stop(); onDone() }
            mp.setOnErrorListener { _, _, _ -> stop(); onDone(); true }
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            mp.release()
            onDone()
        }
    }

    val isPlaying: Boolean get() = player != null

    fun stop() {
        player?.let {
            try { it.stop() } catch (e: IllegalStateException) { /* not started */ }
            it.release()
        }
        player = null
    }
}
