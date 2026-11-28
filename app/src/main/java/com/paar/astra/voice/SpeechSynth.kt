package com.paar.astra.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.paar.astra.data.ApiResult
import com.paar.astra.data.AstraApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Turns Astra's text into an audio file: her real voice from `/api/assistant/speech`
 * (ElevenLabs, MP3), or on-device TextToSpeech when the VPS answers 501/404 or is unreachable.
 * Files live in the app cache and are pruned.
 */
class SpeechSynth(private val context: Context, private val api: () -> AstraApi?) {
    private val dir = File(context.cacheDir, "speech").apply { mkdirs() }
    private val ttsMutex = Mutex()
    private var tts: TextToSpeech? = null

    /** Whether the last request used the server voice (false = local TTS fallback). */
    @Volatile var serverVoiceAvailable: Boolean? = null
        private set

    suspend fun synthesize(text: String): File? = withContext(Dispatchers.IO) {
        prune()
        val clean = text.take(MAX_CHARS)
        if (clean.isBlank()) return@withContext null
        val client = api()
        if (client != null && serverVoiceAvailable != false) {
            when (val r = client.speech(clean)) {
                is ApiResult.Ok -> if (r.value.isNotEmpty()) {
                    serverVoiceAvailable = true
                    val file = File(dir, "${UUID.randomUUID()}.mp3")
                    file.writeBytes(r.value)
                    return@withContext file
                }
                is ApiResult.Failure -> if (r.kind == ApiResult.Kind.NotAvailable) serverVoiceAvailable = false
            }
        }
        localTts(clean)
    }

    /** Lets a later call retry the server voice (e.g. after the VPS was updated). */
    fun resetVoiceProbe() { serverVoiceAvailable = null }

    private suspend fun engine(): TextToSpeech? {
        tts?.let { return it }
        val ready = CompletableDeferred<Boolean>()
        val created = withContext(Dispatchers.Main) {
            TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        }
        val ok = withTimeoutOrNull(10_000) { ready.await() } == true
        return if (ok) created.also { tts = it } else { created.shutdown(); null }
    }

    private suspend fun localTts(text: String): File? = ttsMutex.withLock {
        val engine = engine() ?: return null
        // Astra answers in Hebrew or English; pick the voice from the text itself.
        val locale = if (text.any { it in '֐'..'׿' }) Locale.forLanguageTag("he-IL") else Locale.US
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        val file = File(dir, "${UUID.randomUUID()}.wav")
        val id = file.name
        val done = CompletableDeferred<Boolean>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(false) }
        })
        if (engine.synthesizeToFile(text, null, file, id) != TextToSpeech.SUCCESS) return null
        val ok = withTimeoutOrNull(60_000) { done.await() } == true
        if (ok && file.length() > 0) file else null
    }

    private fun prune() {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
        files.drop(KEEP_FILES).forEach { it.delete() }
        files.take(KEEP_FILES).filter { it.lastModified() < cutoff }.forEach { it.delete() }
    }

    private companion object {
        const val MAX_CHARS = 4000
        const val KEEP_FILES = 20
    }
}
