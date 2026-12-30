package com.paar.astra.ui

import android.app.Application
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.paar.astra.AstraApp
import com.paar.astra.R
import com.paar.astra.data.ActivityItem
import com.paar.astra.data.ApiResult
import com.paar.astra.data.Autonomy
import com.paar.astra.data.BaseUrls
import com.paar.astra.data.DeviceSummary
import com.paar.astra.data.Integration
import com.paar.astra.data.IntegrationsView
import com.paar.astra.data.AstraApi
import com.paar.astra.data.RunOutcome
import com.paar.astra.data.map
import com.paar.astra.data.Sources
import com.paar.astra.device.AgentService
import com.paar.astra.device.AgentStatus
import com.paar.astra.device.CarState
import com.paar.astra.graph
import com.paar.astra.notify.ConvMessage
import com.paar.astra.notify.Notifications
import com.paar.astra.road.RoadCheckRequest
import com.paar.astra.road.RoadOutcome
import com.paar.astra.road.RoadPhrase
import com.paar.astra.tools.NotificationCache
import com.paar.astra.update.UpdateManager
import com.paar.astra.voice.AudioFocus
import com.paar.astra.voice.MicCapture
import com.paar.astra.voice.SpeechPlayer
import com.paar.astra.voice.VoiceInput
import com.paar.astra.voice.Wav
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class ChatLine(val id: Long, val fromAstra: Boolean, val text: String, val error: Boolean = false)

private const val SIGN_IN_TIMEOUT_MS = 10 * 60 * 1000L

sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val message: String) : Loadable<Nothing>
}

data class SetupState(
    val baseUrl: String,
    val deviceName: String,
    val pairingId: String? = null,
    val code: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    val settings = g.settings.state
    val agent = AgentStatus.state
    val inCar = CarState.inCar
    /** A newer VOID on the VPS and the progress of installing it. */
    val updates = g.updates.state

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    fun describe(f: ApiResult.Failure): String = when (f.kind) {
        ApiResult.Kind.NotAvailable -> str(R.string.err_not_available)
        ApiResult.Kind.Unauthorized -> str(R.string.err_unauthorized)
        ApiResult.Kind.Network -> str(R.string.err_network)
        ApiResult.Kind.NoInternet -> str(R.string.err_no_internet)
        ApiResult.Kind.TlsUntrusted -> str(R.string.err_tls_untrusted)
        ApiResult.Kind.ClockWrong -> {
            val parts = f.detail.orEmpty().split('|')
            val device = parts.getOrNull(0)?.toLongOrNull()
            val server = parts.getOrNull(1)?.toLongOrNull()
            if (device != null && server != null) {
                str(R.string.err_clock_wrong_dates, com.paar.astra.data.NetDiagnosis.day(device), com.paar.astra.data.NetDiagnosis.day(server))
            } else {
                str(R.string.err_clock_wrong)
            }
        }
        ApiResult.Kind.BadResponse -> str(R.string.err_bad_response)
        ApiResult.Kind.Http -> str(R.string.err_http, f.code, f.detail.orEmpty())
    }

    // ---------------- Setup / pairing ----------------

    var setup by mutableStateOf(SetupState(g.settings.current.baseUrl, g.settings.current.deviceName))
        private set

    fun updateSetup(baseUrl: String = setup.baseUrl, deviceName: String = setup.deviceName, code: String = setup.code) {
        setup = setup.copy(baseUrl = baseUrl, deviceName = deviceName, code = code.filter { it.isDigit() }.take(6), error = null)
    }

    fun backToServerStep() { setup = setup.copy(pairingId = null, code = "", error = null) }

    fun sendCode() {
        val url = BaseUrls.parse(setup.baseUrl) ?: run { setup = setup.copy(error = str(R.string.err_url_https)); return }
        val name = setup.deviceName.trim()
        if (name.isEmpty()) { setup = setup.copy(error = str(R.string.err_name_required)); return }
        val api = g.pairingApi(url.toString().trimEnd('/')) ?: return
        setup = setup.copy(busy = true, error = null)
        viewModelScope.launch {
            when (val r = api.pairStart(name.take(64))) {
                is ApiResult.Ok -> {
                    g.settings.setServer(url.toString().trimEnd('/'), name)
                    setup = setup.copy(busy = false, pairingId = r.value.pairingId)
                }
                is ApiResult.Failure -> setup = setup.copy(busy = false, error = pairingError(r))
            }
        }
    }

    fun finishPairing(onPaired: () -> Unit) {
        val pairingId = setup.pairingId ?: return
        if (setup.code.length != 6) { setup = setup.copy(error = str(R.string.err_code_format)); return }
        val api = g.pairingApi(g.settings.current.baseUrl) ?: return
        setup = setup.copy(busy = true, error = null)
        viewModelScope.launch {
            when (val r = api.pairFinish(pairingId, setup.code)) {
                is ApiResult.Ok -> {
                    g.tokens.set(r.value.token)
                    g.settings.setPaired(r.value.deviceId, r.value.name ?: setup.deviceName.trim())
                    setup = setup.copy(busy = false, pairingId = null, code = "")
                    if (g.settings.current.serviceEnabled) AgentService.start(getApplication())
                    onPaired()
                    loadHistory()
                }
                is ApiResult.Failure -> setup = setup.copy(busy = false, error = pairingError(r))
            }
        }
    }

    private fun pairingError(f: ApiResult.Failure): String = when {
        f.kind == ApiResult.Kind.NotAvailable -> str(R.string.err_pair_unavailable)
        f.code == 403 -> str(R.string.err_pair_wrong_code)
        f.code == 410 -> str(R.string.err_pair_expired)
        f.code == 429 -> str(R.string.err_pair_too_many)
        else -> describe(f)
    }

    // ---------------- Chat ----------------

    val chat = mutableStateListOf<ChatLine>()
    var input by mutableStateOf("")
    var thinking by mutableStateOf(false)
        private set
    var speaking by mutableStateOf(false)
        private set
    var listening by mutableStateOf(false)
        private set
    var chatNotice by mutableStateOf<String?>(null)
        private set
    /** Server speech-to-text is running on what the owner just said. */
    var transcribing by mutableStateOf(false)
        private set
    /** VOID's latest answer (or error), shown large on the car screen. */
    var lastReply by mutableStateOf<String?>(null)
        private set
    /** VOID is saying something on his own (the `speak` tool, e.g. asked from WhatsApp). */
    var announcing by mutableStateOf(false)
        private set
    /** The current question was spoken: answer by voice and, in conversation mode, listen again. */
    private var voiceTurn by mutableStateOf(false)

    private var runId: String? = null
    private var runJob: Job? = null
    private var speakJob: Job? = null
    private var micJob: Job? = null
    private val micStop = AtomicBoolean(false)
    /** The current listening uses the microphone + server transcription (not SpeechRecognizer). */
    private var serverListening = false
    /** The server said it has no speech recognition; use the phone's own from now on. */
    private var serverSttUnavailable = false
    private var nextId = 0L
    private val player = SpeechPlayer()
    private val focus = AudioFocus(app)

    private val voice = VoiceInput(
        context = app,
        onPartial = { input = it },
        onResult = { text -> input = ""; send(text, spoken = true) },
        onError = { code ->
            listening = false
            voiceTurn = false
            if (code != SpeechRecognizer.ERROR_CLIENT) chatNotice = str(R.string.chat_voice_error)
        },
        onListening = { listening = it },
    )

    init {
        g.speech.resetVoiceProbe()
        if (g.api() != null) loadHistory()
        // Music ducks while VOID listens, thinks about a spoken question, or speaks.
        viewModelScope.launch {
            snapshotFlow { listening || transcribing || speaking || (thinking && voiceTurn) }
                .distinctUntilChanged()
                .collect { busy -> if (busy) focus.acquire() else focus.release() }
        }
        viewModelScope.launch { g.announcer.playing.collect { announcing = it } }
        // What he says through the `speak` tool is his last reply too (car screen and chat).
        g.announcer.last.value?.let { lastReply = it.text }
        viewModelScope.launch {
            g.announcer.last.drop(1).filterNotNull().collect { a ->
                stopOwnSpeech()
                chat += ChatLine(nextId++, true, a.text)
                lastReply = a.text
                chatNotice = null
            }
        }
        viewModelScope.launch { g.updates.checkIfDue(UpdateManager.START_GAP_MS) }
    }

    /** The owner tapped "Update to 0.1.x". Downloads, verifies and opens the system installer. */
    fun installUpdate() = g.updates.startInstall()

    fun loadHistory() {
        val api = g.api() ?: return
        viewModelScope.launch {
            when (val r = api.chatHistory(50)) {
                is ApiResult.Ok -> {
                    chat.clear()
                    r.value.messages.forEach { m -> chat += ChatLine(nextId++, m.role == "assistant", m.text) }
                    chatNotice = null
                }
                is ApiResult.Failure -> chatNotice =
                    if (r.kind == ApiResult.Kind.NotAvailable) str(R.string.chat_history_unavailable) else describe(r)
            }
        }
    }

    fun send(text: String = input, spoken: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty() || thinking) return
        RoadPhrase.parse(clean)?.let { checkRoad(clean, it); return }
        input = ""
        chatNotice = null
        voiceTurn = spoken
        chat += ChatLine(nextId++, fromAstra = false, text = clean)
        thinking = true
        val androidAuto = inCar.value
        val carUnit = g.settings.current.carUnit
        runJob = viewModelScope.launch {
            val outcome = g.assistant.ask(
                text = clean,
                source = Sources.forRun(carUnit = carUnit, androidAuto = androidAuto),
                inCar = androidAuto || carUnit,
                onRunId = { runId = it },
            )
            runId = null
            thinking = false
            when (outcome) {
                is RunOutcome.Reply -> {
                    val reply = outcome.text.ifBlank { str(R.string.reply_empty) }
                    // Off-screen or in Android Auto the answer also goes to the conversation notification.
                    if (!AstraApp.foreground || androidAuto) {
                        Notifications.postConversation(getApplication(), ConvMessage(reply, System.currentTimeMillis(), true), alert = true)
                    } else {
                        g.conversation.rememberReply(ConvMessage(reply, System.currentTimeMillis(), true))
                    }
                    astraSays(reply, continueConversation = true)
                }
                is RunOutcome.Failed -> astraSays(str(R.string.reply_failed, outcome.error.orEmpty()), error = true)
                RunOutcome.Cancelled -> astraSays(str(R.string.reply_cancelled))
                RunOutcome.TimedOut -> astraSays(str(R.string.reply_timeout), error = true)
                is RunOutcome.Error -> astraSays(describe(outcome.failure), error = true)
            }
        }
    }

    // ---------------- Road check ----------------

    /** A check waiting for the location permission; the screen shows the system's question while it is set. */
    var roadPermissionFor by mutableStateOf<RoadCheckRequest?>(null)
        private set

    /** The "Check road" button. */
    fun checkRoad() {
        if (listening || transcribing || thinking) return
        val hebrew = java.util.Locale.getDefault().language in setOf("iw", "he")
        checkRoad(str(R.string.road_check), RoadCheckRequest(lang = if (hebrew) "he" else "en"))
    }

    private fun checkRoad(asked: String, request: RoadCheckRequest) {
        stopSpeaking()
        input = ""
        chatNotice = null
        chat += ChatLine(nextId++, fromAstra = false, text = asked)
        runRoadCheck(request)
    }

    private fun runRoadCheck(request: RoadCheckRequest) {
        voiceTurn = true // the answer is spoken, also after a tap
        thinking = true
        runJob = viewModelScope.launch {
            val outcome = g.roadCheck.run(request)
            thinking = false
            when (outcome) {
                is RoadOutcome.Answer -> astraSays(outcome.spoken)
                RoadOutcome.NeedsPermission -> { voiceTurn = false; roadPermissionFor = request }
                RoadOutcome.LocationOff -> astraSays(str(R.string.road_location_off), error = true)
                RoadOutcome.NoFix -> astraSays(str(R.string.road_no_fix), error = true)
                is RoadOutcome.Error -> astraSays(str(R.string.road_failed, describe(outcome.failure)), error = true)
            }
        }
    }

    /** His answer to the system's location question: the check goes on once, or says why it can't. */
    fun roadPermissionResult(granted: Boolean) {
        val request = roadPermissionFor ?: return
        roadPermissionFor = null
        if (granted) {
            if (!thinking) runRoadCheck(request)
        } else {
            voiceTurn = true
            astraSays(str(R.string.road_location_denied), error = true)
        }
    }

    /**
     * Shows VOID's line and, if wanted, speaks it. Answers are always spoken; errors and notices
     * too when the question was spoken or this is the car (nothing to read while driving). In conversation mode a spoken
     * question that got a real answer is followed by listening again once he finishes.
     */
    private fun astraSays(text: String, error: Boolean = false, continueConversation: Boolean = false) {
        chat += ChatLine(nextId++, true, text, error)
        lastReply = text
        val s = g.settings.current
        val listenAgain = continueConversation && voiceTurn && s.conversationMode
        val next: () -> Unit = {
            if (listenAgain && AstraApp.foreground) {
                startListening(auto = true)
            } else {
                voiceTurn = false
            }
        }
        if (s.spokenReplies && (continueConversation || voiceTurn || s.carUnit)) speak(text, onDone = next) else next()
    }

    /** The stop button: cancels listening, a running reply on the server, and speech. */
    fun stop() {
        voiceTurn = false
        cancelListening()
        stopSpeaking()
        val id = runId
        if (thinking) {
            runJob?.cancel()
            thinking = false
            runId = null
            chat += ChatLine(nextId++, true, str(R.string.reply_cancelled))
            lastReply = str(R.string.reply_cancelled)
            if (id != null) {
                val api = g.api() ?: return
                viewModelScope.launch { api.stopRun(id) }
            }
        }
    }

    /** [onDone] runs when playback ends by itself (or nothing could be played), not on stop. */
    private fun speak(text: String, onDone: () -> Unit = {}) {
        speakJob?.cancel()
        speaking = true // Covers the synthesis time too, so the status doesn't flash "Ready".
        speakJob = viewModelScope.launch {
            val file = g.speech.synthesize(text)
            if (file == null) {
                speaking = false
                onDone()
                return@launch
            }
            player.play(file) { speaking = false; onDone() }
        }
    }

    fun stopSpeaking() {
        stopOwnSpeech()
        g.announcer.stop()
    }

    private fun stopOwnSpeech() {
        speakJob?.cancel()
        speakJob = null
        player.stop()
        speaking = false
    }

    /**
     * Starts listening: records from the microphone and transcribes on the server with ElevenLabs
     * Scribe, which understands Hebrew, English and a mix far better than the phone's recognizer.
     * The phone's SpeechRecognizer is only used when the server can't transcribe.
     * [auto] = conversation mode re-listening: silence just ends it quietly.
     */
    fun startListening(auto: Boolean = false) {
        if (listening || transcribing) return
        stopSpeaking()
        chatNotice = null
        if (!g.settings.current.carUnit && voice.available && serverSttUnavailable) {
            serverListening = false
            voice.start()
            return
        }
        listenWithServerTranscription(auto)
    }

    private fun listenWithServerTranscription(auto: Boolean) {
        val api = g.api() ?: run { chatNotice = str(R.string.err_unauthorized); return }
        if (!MicCapture.hasPermission(getApplication())) { micDenied(); return }
        micStop.set(false)
        serverListening = true
        listening = true
        micJob = viewModelScope.launch {
            val heard = MicCapture.record(getApplication(), micStop)
            listening = false
            serverListening = false
            when {
                heard == null -> { voiceTurn = false; chatNotice = str(R.string.voice_mic_unavailable) }
                !heard.worthSending -> { voiceTurn = false; if (!auto) chatNotice = str(R.string.chat_voice_error) }
                else -> {
                    transcribing = true
                    val r = api.transcribe(Wav.encode(heard.pcm, MicCapture.SAMPLE_RATE))
                    transcribing = false
                    when (r) {
                        is ApiResult.Ok -> {
                            val text = r.value.text.trim()
                            if (text.isNotEmpty()) {
                                send(text, spoken = true)
                            } else {
                                voiceTurn = false
                                if (!auto) chatNotice = str(R.string.chat_voice_error)
                            }
                        }
                        is ApiResult.Failure -> {
                            voiceTurn = false
                            if (r.kind == ApiResult.Kind.NotAvailable) serverSttUnavailable = true
                            chatNotice = if (r.kind == ApiResult.Kind.NotAvailable) str(R.string.voice_transcribe_unavailable) else describe(r)
                        }
                    }
                }
            }
        }
    }

    /** Release of push-to-talk, or "stop" while listening: finish and send what was heard. */
    fun finishListening() {
        if (serverListening) micStop.set(true) else voice.finish()
    }

    private fun cancelListening() {
        if (serverListening || transcribing) {
            micJob?.cancel()
            micJob = null
        } else if (listening) {
            voice.release()
        }
        serverListening = false
        listening = false
        transcribing = false
    }

    /** The car screen's one big button: talk, send what was said, or stop VOID. */
    fun carMicTap() {
        when {
            listening -> finishListening()
            transcribing || thinking || speaking || announcing -> stop()
            else -> startListening()
        }
    }

    fun micDenied() { chatNotice = str(R.string.chat_mic_denied) }

    // ---------------- Owner controls ----------------

    var autonomy by mutableStateOf<Loadable<Autonomy>>(Loadable.Loading)
        private set
    var integrations by mutableStateOf<Loadable<List<Integration>>>(Loadable.Loading)
        private set
    /** Services to connect and their accounts (Settings > Connected accounts). */
    var accounts by mutableStateOf<Loadable<IntegrationsView>>(Loadable.Loading)
        private set
    /** The service whose sign-in is in progress, if any. */
    var connecting by mutableStateOf<String?>(null)
        private set
    var accountsNote by mutableStateOf<String?>(null)
        private set
    var devices by mutableStateOf<Loadable<List<DeviceSummary>>>(Loadable.Loading)
        private set
    var activity by mutableStateOf<Loadable<List<ActivityItem>>>(Loadable.Loading)
        private set
    var stopBusy by mutableStateOf(false)
        private set

    private fun <T> ApiResult<T>.toLoadable(): Loadable<T> = when (this) {
        is ApiResult.Ok -> Loadable.Ready(value)
        is ApiResult.Failure -> Loadable.Failed(describe(this))
    }

    fun refreshOwner() {
        val api = g.api() ?: return
        viewModelScope.launch {
            val a = async { api.autonomy() }
            val i = async { api.integrations() }
            val v = async { api.integrationsView() }
            val d = async { api.devices() }
            val h = async { api.activity(100) }
            autonomy = a.await().toLoadable()
            integrations = i.await().toLoadable()
            accounts = v.await().toLoadable()
            devices = d.await().toLoadable()
            activity = h.await().map { it.items }.toLoadable()
        }
    }

    /** Connect: open the provider's sign-in page, then wait for the server to finish it. */
    fun connectAccount(provider: String, open: (String) -> Unit) {
        val api = g.api() ?: return
        if (connecting != null) return
        connecting = provider
        accountsNote = null
        viewModelScope.launch {
            accountsNote = signIn(api, provider, open)
            connecting = null
            refreshOwner()
        }
    }

    /** Saves the app codes from the one-time setup, then goes straight to sign-in. */
    fun saveAppAndConnect(provider: String, clientId: String, clientSecret: String, open: (String) -> Unit) {
        val api = g.api() ?: return
        if (connecting != null) return
        connecting = provider
        accountsNote = null
        viewModelScope.launch {
            accountsNote = when (val r = api.saveAppCodes(provider, clientId, clientSecret)) {
                is ApiResult.Failure -> describe(r)
                is ApiResult.Ok -> signIn(api, provider, open)
            }
            connecting = null
            refreshOwner()
        }
    }

    fun disconnectAccount(id: String) {
        val api = g.api() ?: return
        viewModelScope.launch {
            accountsNote = when (val r = api.disconnectAccount(id)) {
                is ApiResult.Failure -> describe(r)
                is ApiResult.Ok -> str(R.string.accounts_disconnected)
            }
            refreshOwner()
        }
    }

    private suspend fun signIn(api: AstraApi, provider: String, open: (String) -> Unit): String {
        val started = when (val r = api.startSignIn(provider)) {
            is ApiResult.Failure -> return describe(r)
            is ApiResult.Ok -> r.value
        }
        if (!started.url.startsWith("https://") || started.state.isBlank()) return str(R.string.accounts_failed)
        open(started.url)
        val deadline = System.currentTimeMillis() + SIGN_IN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(2000)
            // A dropped poll (network blip while in the browser) is retried until the deadline.
            val status = (api.signInStatus(started.state) as? ApiResult.Ok)?.value ?: continue
            when (status.status) {
                "done" -> return str(R.string.accounts_connected, status.account.orEmpty())
                "error" -> return status.error ?: str(R.string.accounts_failed)
                "expired" -> return str(R.string.accounts_timeout)
            }
        }
        return str(R.string.accounts_timeout)
    }

    fun setEmergencyStop(stopped: Boolean) {
        val api = g.api() ?: return
        stopBusy = true
        viewModelScope.launch {
            when (val r = api.setStopped(stopped)) {
                is ApiResult.Ok -> {
                    AgentStatus.update { it.copy(emergencyStopped = stopped) }
                    autonomy = api.autonomy().toLoadable().let { l ->
                        if (l is Loadable.Failed) Loadable.Ready(Autonomy(stopped = stopped)) else l
                    }
                }
                is ApiResult.Failure -> autonomy = Loadable.Failed(describe(r))
            }
            stopBusy = false
        }
    }

    // ---------------- Preferences ----------------

    fun setServiceEnabled(on: Boolean) {
        g.settings.setServiceEnabled(on)
        if (on) AgentService.start(getApplication()) else AgentService.stop(getApplication())
    }

    fun setStartOnBoot(on: Boolean) = g.settings.setStartOnBoot(on)

    fun setReadNotifications(on: Boolean) {
        g.settings.setReadNotifications(on)
        if (!on) NotificationCache.clear()
    }

    fun setSpokenReplies(on: Boolean) {
        g.settings.setSpokenReplies(on)
        if (!on) stopSpeaking()
    }

    fun setCarUnit(on: Boolean) {
        stop()
        g.settings.setCarUnit(on)
    }

    fun setOpenOnStart(on: Boolean) = g.settings.setOpenOnStart(on)
    fun setConversationMode(on: Boolean) = g.settings.setConversationMode(on)

    /**
     * Called whenever VOID's screen is shown: make sure the device link runs. Starting it again
     * when it already runs just wakes its loops, so it reconnects right away after a deep sleep.
     */
    fun onAppVisible() {
        val s = g.settings.current
        if (s.serviceEnabled && g.api() != null) AgentService.start(getApplication())
        g.updates.onAppVisible()
        val api = g.api() ?: return
        viewModelScope.launch { AgentService.pollInbox(getApplication(), api) }
    }

    /** Voluntary re-pair: forget the token and go back to setup (server and name are kept). */
    fun repair() = unpair()

    fun unpair() {
        stop()
        g.unpair()
        chat.clear()
        setup = SetupState(g.settings.current.baseUrl, g.settings.current.deviceName)
    }

    override fun onCleared() {
        micJob?.cancel()
        voice.release()
        player.stop()
        focus.release()
        super.onCleared()
    }
}
