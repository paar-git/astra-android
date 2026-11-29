package com.paar.astra.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Something Astra said on her own initiative (the `speak` tool), shown as her last reply. */
data class Announcement(val id: Long, val text: String)

/**
 * Astra speaking without being asked on this device (the `speak` tool, e.g. the owner asked on
 * WhatsApp to talk to him in the car). Same voice and ducking as the car conversation: her
 * server voice (on-device TTS fallback) with transient, duckable audio focus.
 */
class Announcer(context: Context, private val speech: SpeechSynth) {
    private val focus = AudioFocus(context)
    private val player = SpeechPlayer()
    private var nextId = 1L

    private val _last = MutableStateFlow<Announcement?>(null)
    /** The latest announcement; the car screen and chat show it as Astra's last reply. */
    val last: StateFlow<Announcement?> = _last.asStateFlow()

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** Whether the voice came from the server (false = on-device TTS). */
    data class Started(val serverVoice: Boolean)

    /**
     * Synthesizes [text] and starts playing it. Returns once playback has started (or null if
     * nothing could be played); it doesn't wait for her to finish talking.
     */
    suspend fun say(text: String): Started? {
        val file = speech.synthesize(text) ?: return null
        val serverVoice = file.extension == "mp3"
        return withContext(Dispatchers.Main) {
            focus.acquire()
            _playing.value = true
            player.play(file) {
                _playing.value = false
                focus.release()
            }
            if (player.isPlaying) {
                _last.value = Announcement(nextId++, text)
                Started(serverVoice)
            } else {
                null
            }
        }
    }

    fun stop() {
        player.stop()
        _playing.value = false
        focus.release()
    }
}
