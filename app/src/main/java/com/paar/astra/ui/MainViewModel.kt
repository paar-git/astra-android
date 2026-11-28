package com.paar.astra.ui

import android.app.Application
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.paar.astra.data.RunOutcome
import com.paar.astra.data.map
import com.paar.astra.data.Sources
import com.paar.astra.device.AgentService
import com.paar.astra.device.AgentStatus
import com.paar.astra.device.CarState
import com.paar.astra.graph
import com.paar.astra.notify.ConvMessage
import com.paar.astra.notify.Notifications
import com.paar.astra.tools.NotificationCache
import com.paar.astra.voice.SpeechPlayer
import com.paar.astra.voice.VoiceInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

data class ChatLine(val id: Long, val fromAstra: Boolean, val text: String, val error: Boolean = false)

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

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    fun describe(f: ApiResult.Failure): String = when (f.kind) {
        ApiResult.Kind.NotAvailable -> str(R.string.err_not_available)
        ApiResult.Kind.Unauthorized -> str(R.string.err_unauthorized)
        ApiResult.Kind.Network -> str(R.string.err_network)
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

    private var runId: String? = null
    private var runJob: Job? = null
    private var nextId = 0L
    private val player = SpeechPlayer()

    private val voice = VoiceInput(
        context = app,
        onPartial = { input = it },
        onResult = { text -> input = ""; send(text) },
        onError = { code ->
            listening = false
            if (code != SpeechRecognizer.ERROR_CLIENT) chatNotice = str(R.string.chat_voice_error)
        },
        onListening = { listening = it },
    )

    init {
        g.speech.resetVoiceProbe()
        if (g.api() != null) loadHistory()
    }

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

    fun send(text: String = input) {
        val clean = text.trim()
        if (clean.isEmpty() || thinking) return
        input = ""
        chatNotice = null
        chat += ChatLine(nextId++, fromAstra = false, text = clean)
        thinking = true
        val car = inCar.value
        runJob = viewModelScope.launch {
            val outcome = g.assistant.ask(
                text = clean,
                source = if (car) Sources.ANDROID_AUTO else Sources.ANDROID,
                inCar = car,
                onRunId = { runId = it },
            )
            runId = null
            thinking = false
            when (outcome) {
                is RunOutcome.Reply -> {
                    val reply = outcome.text.ifBlank { str(R.string.reply_empty) }
                    chat += ChatLine(nextId++, true, reply)
                    // Off-screen or in the car the answer also goes to the conversation notification.
                    if (!AstraApp.foreground || car) {
                        Notifications.postConversation(getApplication(), ConvMessage(reply, System.currentTimeMillis(), true), alert = true)
                    } else {
                        g.conversation.rememberReply(ConvMessage(reply, System.currentTimeMillis(), true))
                    }
                    if (g.settings.current.spokenReplies) speak(reply)
                }
                is RunOutcome.Failed -> chat += ChatLine(nextId++, true, str(R.string.reply_failed, outcome.error.orEmpty()), error = true)
                RunOutcome.Cancelled -> chat += ChatLine(nextId++, true, str(R.string.reply_cancelled))
                RunOutcome.TimedOut -> chat += ChatLine(nextId++, true, str(R.string.reply_timeout), error = true)
                is RunOutcome.Error -> chat += ChatLine(nextId++, true, describe(outcome.failure), error = true)
            }
        }
    }

    /** The stop button: cancels a running reply on the server and stops speech. */
    fun stop() {
        stopSpeaking()
        val id = runId
        if (thinking) {
            runJob?.cancel()
            thinking = false
            runId = null
            chat += ChatLine(nextId++, true, str(R.string.reply_cancelled))
            if (id != null) {
                val api = g.api() ?: return
                viewModelScope.launch { api.stopRun(id) }
            }
        }
    }

    private fun speak(text: String) {
        viewModelScope.launch {
            val file = g.speech.synthesize(text) ?: return@launch
            speaking = true
            player.play(file) { speaking = false }
        }
    }

    fun stopSpeaking() {
        player.stop()
        speaking = false
    }

    fun startListening() {
        if (!voice.available) { chatNotice = str(R.string.chat_voice_unavailable); return }
        stopSpeaking()
        chatNotice = null
        voice.start()
    }

    fun finishListening() = voice.finish()

    fun micDenied() { chatNotice = str(R.string.chat_mic_denied) }

    // ---------------- Owner controls ----------------

    var autonomy by mutableStateOf<Loadable<Autonomy>>(Loadable.Loading)
        private set
    var integrations by mutableStateOf<Loadable<List<Integration>>>(Loadable.Loading)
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
            val d = async { api.devices() }
            val h = async { api.activity(100) }
            autonomy = a.await().toLoadable()
            integrations = i.await().toLoadable()
            devices = d.await().toLoadable()
            activity = h.await().map { it.items }.toLoadable()
        }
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

    /** Called when the app comes to the foreground: make sure the device link runs. */
    fun onAppVisible() {
        val s = g.settings.current
        if (s.serviceEnabled && g.api() != null && !AgentStatus.state.value.running) AgentService.start(getApplication())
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
        voice.release()
        player.stop()
        super.onCleared()
    }
}
