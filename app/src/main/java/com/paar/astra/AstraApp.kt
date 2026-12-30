package com.paar.astra

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.paar.astra.data.AppSettings
import com.paar.astra.data.Assistant
import com.paar.astra.data.AstraApi
import com.paar.astra.data.BaseUrls
import com.paar.astra.data.KeystoreTokenStore
import com.paar.astra.data.TokenStore
import com.paar.astra.device.AgentService
import com.paar.astra.device.AgentStatus
import com.paar.astra.device.CarState
import com.paar.astra.notify.ConversationStore
import com.paar.astra.notify.Notifications
import com.paar.astra.road.OneShotLocation
import com.paar.astra.road.RoadCheck
import com.paar.astra.update.UpdateManager
import com.paar.astra.voice.Announcer
import com.paar.astra.voice.SpeechSynth

/** Process-wide singletons. Kept deliberately small; no DI framework needed for one module. */
class Graph(val app: Context) {
    val settings = AppSettings(app)
    val tokens: TokenStore = KeystoreTokenStore(app)
    val conversation = ConversationStore(app)
    val speech = SpeechSynth(app) { api() }
    val assistant = Assistant { api() }
    val roadCheck = RoadCheck({ api() }, { OneShotLocation.hasPermission(app) }) { OneShotLocation.take(app) { AstraApp.foreground } }
    val announcer = Announcer(app, speech)
    val updates = UpdateManager(app, { api() })

    @Volatile private var cachedApi: Pair<String, AstraApi>? = null

    /** API client for the configured server, or null when not paired / URL invalid. */
    fun api(): AstraApi? {
        val s = settings.current
        if (!s.paired || s.needsRepair || tokens.get() == null) return null
        return pairingApi(s.baseUrl)
    }

    /** Client usable before pairing (public pairing endpoints) and by [api]. */
    fun pairingApi(baseUrl: String): AstraApi? {
        cachedApi?.let { (url, api) -> if (url == baseUrl) return api }
        val url = BaseUrls.parse(baseUrl) ?: return null
        val api = AstraApi(url, tokenProvider = { tokens.get() }, onUnauthorized = ::onTokenRevoked)
        cachedApi = baseUrl to api
        return api
    }

    /** 401/403 from the VPS: stop talking to it and ask the owner to pair again. */
    fun onTokenRevoked() {
        if (!settings.current.paired || settings.current.needsRepair) return
        settings.markNeedsRepair()
        AgentStatus.update { it.copy(online = false) }
        AgentService.stop(app)
        Notifications.showRepairNeeded(app)
    }

    fun unpair() {
        AgentService.stop(app)
        tokens.set(null)
        settings.unpair()
        conversation.clear()
        AgentStatus.reset()
    }
}

class AstraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Companion.graph = Graph(this)
        Notifications.createChannels(this)
        CarState.start(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground = true }
            override fun onStop(owner: LifecycleOwner) { foreground = false }
        })
        // The device service is started by the activity (app opened) or BootReceiver (opt-in),
        // never here: this process also starts for the boot broadcast and the notification listener.
    }

    companion object {
        /** Holds only the application context, never an Activity. */
        @SuppressLint("StaticFieldLeak")
        lateinit var graph: Graph
            private set

        /** True while any VOID activity is visible. */
        @Volatile var foreground: Boolean = false
            private set
    }
}

val Context.graph: Graph get() = AstraApp.graph
