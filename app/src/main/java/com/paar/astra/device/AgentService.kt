package com.paar.astra.device

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.paar.astra.R
import com.paar.astra.data.ApiResult
import com.paar.astra.data.CompleteRequest
import com.paar.astra.data.HeartbeatRequest
import com.paar.astra.data.Task
import com.paar.astra.graph
import com.paar.astra.notify.ConvMessage
import com.paar.astra.notify.Notifications
import com.paar.astra.tools.AndroidPhoneActions
import com.paar.astra.tools.AstraControlService
import com.paar.astra.tools.ToolCatalog
import com.paar.astra.tools.ToolExecutor
import com.paar.astra.tools.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone as an Astra "device", like the PC: heartbeats the tool catalog every 20 s,
 * long-polls the task queue, runs phone tools, and polls the inbox every 30 s.
 *
 * Foreground service type `specialUse`: it must stay connected for hours (dataSync is capped at
 * 6 h/day on Android 15 and may not start from BOOT_COMPLETED). Justified in the manifest.
 */
class AgentService : Service() {
    private var scope: CoroutineScope? = null
    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var ignitionReceiver: BroadcastReceiver? = null
    /** Set when connectivity comes back, so a failing loop retries in seconds, not after its backoff. */
    private val networkReturned = AtomicBoolean(false)
    private lateinit var executor: ToolExecutor

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        executor = ToolExecutor(AndroidPhoneActions(applicationContext), controlEnabled = { AstraControlService.running }) {
            graph.settings.current.readNotifications
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ID_STATUS, Notifications.status(this, getString(R.string.status_connecting)), type)
        } catch (e: RuntimeException) {
            // Foreground start not allowed right now (e.g. started from the background on 12+).
            stopSelf()
            return START_NOT_STICKY
        }
        if (graph.api() == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (scope == null) startLoops()
        wake.tryEmit(Unit)
        return START_STICKY
    }

    private fun startLoops() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        AgentStatus.update { it.copy(running = true) }
        registerNetworkCallback()
        registerIgnitionReceiver()
        s.launch { heartbeatLoop() }
        s.launch { claimLoop() }
        s.launch { inboxLoop() }
        s.launch { updateLoop() }
        // Entering or leaving the car: heartbeat right away so Astra switches to short voice answers.
        s.launch { CarState.inCar.drop(1).collect { wake.tryEmit(Unit) } }
        // Car head-unit mode switched: re-describe the device (tools + headUnit context) right away.
        s.launch { graph.settings.state.map { it.carUnit }.distinctUntilChanged().drop(1).collect { wake.tryEmit(Unit) } }
        s.launch {
            AgentStatus.state.collect { st ->
                val text = when {
                    st.emergencyStopped -> getString(R.string.status_stopped)
                    st.currentTool != null -> getString(R.string.status_running_tool, st.currentTool)
                    st.online -> getString(R.string.status_online)
                    else -> getString(R.string.status_offline)
                }
                Notifications.updateStatus(this@AgentService, text)
            }
        }
    }

    /** Sleeps up to [ms], waking early when the network comes back or the app nudges us. */
    private suspend fun pause(ms: Long) {
        withTimeoutOrNull(ms) { wake.first() }
    }

    private suspend fun heartbeatLoop() {
        val backoff = Backoff()
        while (currentCoroutineContextActive()) {
            val api = graph.api() ?: return
            if (!DeviceStatus.isOnline(this)) {
                AgentStatus.update { it.copy(online = false) }
                // The network callback wakes us as soon as it's back; this is only a safety net.
                pause(NO_NETWORK_WAIT_MS)
                continue
            }
            val settings = graph.settings.current
            val body = HeartbeatRequest(
                tools = ToolCatalog.specs(settings.readNotifications, carUnit = settings.carUnit),
                context = DeviceStatus.context(this),
            )
            when (val r = api.heartbeat(body)) {
                is ApiResult.Ok -> {
                    backoff.reset()
                    networkReturned.set(false)
                    val wasOffline = !AgentStatus.state.value.online
                    AgentStatus.update { it.copy(online = true, lastSync = System.currentTimeMillis(), endpointMissing = false) }
                    // Back online: nudge the claim and inbox loops out of their offline/backoff waits.
                    if (wasOffline) wake.tryEmit(Unit)
                    pause(HEARTBEAT_MS)
                }
                is ApiResult.Failure -> {
                    if (r.kind == ApiResult.Kind.Unauthorized) return
                    AgentStatus.update { it.copy(online = false, endpointMissing = r.kind == ApiResult.Kind.NotAvailable) }
                    when {
                        r.kind == ApiResult.Kind.NotAvailable -> pause(OFFLINE_WAIT_MS)
                        // Connectivity just came back (DNS/captive checks may lag): retry soon, from scratch.
                        networkReturned.getAndSet(false) -> { backoff.reset(); pause(RETRY_AFTER_NETWORK_MS) }
                        else -> pause(backoff.next())
                    }
                }
            }
        }
    }

    private suspend fun claimLoop() {
        val backoff = Backoff(baseMs = 5_000)
        while (currentCoroutineContextActive()) {
            val api = graph.api() ?: return
            if (!AgentStatus.state.value.online) {
                pause(5_000)
                continue
            }
            when (val r = api.claim(25)) {
                is ApiResult.Ok -> {
                    backoff.reset()
                    val response = r.value
                    if (response.blocked == "emergencyStop") {
                        AgentStatus.update { it.copy(emergencyStopped = true) }
                        pause(30_000)
                        continue
                    }
                    if (AgentStatus.state.value.emergencyStopped) AgentStatus.update { it.copy(emergencyStopped = false) }
                    response.task?.let { runTask(it) }
                    delay(200)
                }
                is ApiResult.Failure -> {
                    if (r.kind == ApiResult.Kind.Unauthorized) return
                    pause(if (r.kind == ApiResult.Kind.NotAvailable) OFFLINE_WAIT_MS else backoff.next())
                }
            }
        }
    }

    private suspend fun runTask(task: Task) {
        val api = graph.api() ?: return
        if (api.startTask(task.id, task.leaseId) !is ApiResult.Ok) return // Lease lost: never act.
        val tool = (task.payload?.get("tool") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val args = task.payload?.get("args") as? kotlinx.serialization.json.JsonObject
        val result: ToolResult = if (task.kind != "action" || tool == null) {
            ToolResult.failed("The Android device only runs \"action\" tasks with a tool name.")
        } else {
            AgentStatus.update { it.copy(currentTool = tool) }
            val renew: Job? = scope?.launch {
                while (isActive) {
                    delay(RENEW_MS)
                    api.renewTask(task.id, task.leaseId)
                }
            }
            try {
                withTimeout(TOOL_TIMEOUT_MS) { executor.execute(tool, args) }
            } catch (e: TimeoutCancellationException) {
                ToolResult.uncertain("The phone did not finish $tool in time; check its effect before retrying.")
            } finally {
                renew?.cancel()
                AgentStatus.update { it.copy(currentTool = null) }
            }
        }.bounded()
        // A completion that fails on the network is retried a few times; the lease expiry covers the rest.
        repeat(3) {
            val done = api.completeTask(task.id, CompleteRequest(task.leaseId, result.status, result.message, result.data))
            if (done is ApiResult.Ok || !(done as ApiResult.Failure).kind.isConnectivity) return
            delay(3_000)
        }
    }

    /**
     * Update checks: right after the first successful heartbeat (boot, or the link starting), then
     * every 6 hours. Wakes every 15 minutes and compares wall-clock time, because a head unit's
     * deep sleep pauses the monotonic clock that delay() uses.
     */
    private suspend fun updateLoop() {
        AgentStatus.state.first { it.online }
        graph.updates.checkIfDue(com.paar.astra.update.UpdateManager.START_GAP_MS)
        while (currentCoroutineContextActive()) {
            delay(UPDATE_WAKE_MS)
            if (AgentStatus.state.value.online) graph.updates.checkIfDue(com.paar.astra.update.UpdateManager.CHECK_INTERVAL_MS)
        }
    }

    private suspend fun inboxLoop() {
        while (currentCoroutineContextActive()) {
            val api = graph.api() ?: return
            if (AgentStatus.state.value.online) {
                pollInbox(this, api)
            }
            pause(INBOX_MS)
        }
    }

    private fun currentCoroutineContextActive() = scope?.isActive == true

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = networkBack()

            // Fires repeatedly (signal changes), so only act while we still think we're offline.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!AgentStatus.state.value.online && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) networkBack()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (e: RuntimeException) {
            // Too many callbacks or missing permission: loops still back off on their own.
        }
    }

    private fun networkBack() {
        networkReturned.set(true)
        wake.tryEmit(Unit)
    }

    /**
     * Ignition / screen-on while the process survives a head unit's deep sleep. Registered at
     * runtime because Android 8+ may not deliver these implicit broadcasts to the manifest.
     */
    private fun registerIgnitionReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                networkReturned.set(true)
                wake.tryEmit(Unit)
                StartTriggers.kind(intent.action)?.let { StartTriggers.openUiIfWanted(context, it) }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        StartTriggers.WAKE_ACTIONS.forEach(filter::addAction)
        try {
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            ignitionReceiver = receiver
        } catch (e: RuntimeException) {
            // Not fatal: the loops reconnect on their own.
        }
    }

    override fun onDestroy() {
        ignitionReceiver?.let { r -> try { unregisterReceiver(r) } catch (e: IllegalArgumentException) { /* not registered */ } }
        ignitionReceiver = null
        networkCallback?.let { cb -> getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        networkCallback = null
        scope?.cancel()
        scope = null
        AgentStatus.update { it.copy(running = false, online = false, currentTool = null) }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "com.paar.astra.action.STOP_AGENT"
        private const val HEARTBEAT_MS = 20_000L
        private const val INBOX_MS = 30_000L
        private const val RENEW_MS = 30_000L
        private const val OFFLINE_WAIT_MS = 300_000L
        private const val NO_NETWORK_WAIT_MS = 30_000L
        private const val RETRY_AFTER_NETWORK_MS = 3_000L
        private const val TOOL_TIMEOUT_MS = 120_000L
        private const val UPDATE_WAKE_MS = 15 * 60 * 1000L

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
            } catch (e: RuntimeException) {
                // ForegroundServiceStartNotAllowedException etc.: retried when the app is opened.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AgentService::class.java))
        }

        /** Fetches new inbox items and posts each into the Astra conversation notification. */
        suspend fun pollInbox(context: Context, api: com.paar.astra.data.AstraApi) {
            val settings = context.graph.settings
            when (val r = api.inbox(settings.inboxCursor)) {
                is ApiResult.Ok -> {
                    val firstSync = settings.inboxCursor == null
                    r.value.items.forEach { item ->
                        // On the very first sync, don't replay the whole backlog as notifications.
                        if (!firstSync || r.value.items.size <= 3) {
                            val text = listOfNotNull(item.title?.takeIf { it.isNotBlank() }, item.text.takeIf { it.isNotBlank() })
                                .joinToString(": ")
                            if (text.isNotBlank()) {
                                Notifications.postConversation(context, ConvMessage(text, System.currentTimeMillis(), fromAstra = true), alert = true)
                            }
                        }
                    }
                    r.value.cursor?.let { settings.inboxCursor = it }
                    if (r.value.cursor == null && firstSync) settings.inboxCursor = ""
                }
                is ApiResult.Failure -> Unit // 404/501 until the VPS ships the inbox; retried next round.
            }
        }
    }
}
