package com.paar.astra.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.paar.astra.BuildConfig
import com.paar.astra.data.ApiResult
import com.paar.astra.data.AstraApi
import com.paar.astra.data.ReleaseManifest
import com.paar.astra.notify.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Where the update flow is; drives the banner on the main and car screens. */
sealed interface UpdatePhase {
    data object Idle : UpdatePhase
    /** [percent] is null until the first bytes arrive. */
    data class Downloading(val percent: Int?) : UpdatePhase
    /** The owner must allow "Install unknown apps" for Astra; we continue when he comes back. */
    data object NeedsPermission : UpdatePhase
    /** The system installer was opened. */
    data object Installing : UpdatePhase
    data class Failed(val reason: Reason) : UpdatePhase

    enum class Reason { DOWNLOAD, MISMATCH, INSTALLER }
}

data class UpdateState(val available: ReleaseManifest? = null, val phase: UpdatePhase = UpdatePhase.Idle)

/**
 * In-app updates from the owner's VPS (the GitHub repo is private, so the car can't download
 * from there). Checks the published manifest, notifies once per version, and on the owner's tap
 * downloads, verifies size + SHA-256 and hands the APK to the system installer. Never installs
 * silently: Android always shows its own install confirmation.
 *
 * Android itself rejects an update signed with a different key than the installed app, so a
 * tampered APK can't replace Astra even if it got past the hash check.
 */
class UpdateManager(
    private val app: Context,
    private val api: () -> AstraApi?,
    private val installedVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
) {
    private val prefs = app.getSharedPreferences("astra_updates", Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, DIR)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkLock = Mutex()
    private var installJob: Job? = null
    /** The verified APK waiting for the install permission. */
    @Volatile private var pendingFile: File? = null

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** Checks the VPS if the last check is older than [minGapMs]. Safe to call often. */
    suspend fun checkIfDue(minGapMs: Long) = checkLock.withLock {
        val now = System.currentTimeMillis()
        if (!UpdateRules.isDue(now, prefs.getLong(K_LAST_CHECK, 0), minGapMs)) return@withLock
        val client = api() ?: return@withLock
        when (val r = client.latestAndroidRelease()) {
            is ApiResult.Ok -> {
                prefs.edit().putLong(K_LAST_CHECK, now).apply()
                apply(UpdateRules.offer(r.value, installedVersionCode))
            }
            // 404: nothing published (or an old VPS). Not an error worth showing.
            is ApiResult.Failure -> if (r.kind == ApiResult.Kind.NotAvailable) {
                prefs.edit().putLong(K_LAST_CHECK, now).apply()
                apply(null)
            }
        }
    }

    private fun apply(offer: ReleaseManifest?) {
        val previous = _state.value.available
        _state.update { s ->
            when {
                offer == null -> UpdateState()
                previous?.versionCode == offer.versionCode -> s.copy(available = offer)
                else -> UpdateState(available = offer)
            }
        }
        if (offer == null) {
            clearDownloads()
            return
        }
        if (prefs.getLong(K_NOTIFIED_CODE, 0) < offer.versionCode) {
            if (Notifications.showUpdateAvailable(app, offer.version)) {
                prefs.edit().putLong(K_NOTIFIED_CODE, offer.versionCode).apply()
            }
        }
    }

    /** The owner tapped "Update": download (if needed), verify, then open the system installer. */
    fun startInstall() {
        val release = _state.value.available ?: return
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            val file = File(dir, release.file)
            val ready = if (UpdateRules.matches(file, release.size, release.sha256)) file else download(release, file)
            if (ready != null) install(ready)
        }
    }

    private suspend fun download(release: ReleaseManifest, file: File): File? {
        val client = api() ?: return fail(UpdatePhase.Reason.DOWNLOAD)
        clearDownloads()
        dir.mkdirs()
        setPhase(UpdatePhase.Downloading(null))
        var lastPercent = -1
        val r = client.downloadAndroidRelease(release.file, file) { done ->
            // A wrong or endless body: stop as soon as it is larger than announced.
            if (done > release.size) throw java.io.IOException("larger than the manifest")
            val p = UpdateRules.percent(done, release.size)
            if (p != null && p != lastPercent) {
                lastPercent = p
                setPhase(UpdatePhase.Downloading(p))
            }
        }
        if (r !is ApiResult.Ok) {
            file.delete()
            return fail(UpdatePhase.Reason.DOWNLOAD)
        }
        if (!UpdateRules.matches(file, release.size, release.sha256)) {
            file.delete() // Never keep, let alone install, a file that isn't the published one.
            return fail(UpdatePhase.Reason.MISMATCH)
        }
        return file
    }

    private suspend fun install(file: File) = withContext(Dispatchers.Main) {
        val pm = app.packageManager
        if (!pm.canRequestPackageInstalls()) {
            pendingFile = file
            setPhase(UpdatePhase.NeedsPermission)
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(settings)
                return@withContext
            } catch (e: ActivityNotFoundException) {
                // Some head units hide this screen; the system installer then asks by itself.
            }
        }
        pendingFile = null
        val uri = FileProvider.getUriForFile(app, "${app.packageName}$AUTHORITY_SUFFIX", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, AstraApi.APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(intent)
            setPhase(UpdatePhase.Installing)
        } catch (e: ActivityNotFoundException) {
            fail(UpdatePhase.Reason.INSTALLER)
        } catch (e: SecurityException) {
            fail(UpdatePhase.Reason.INSTALLER)
        }
    }

    /** Astra's screen is visible again: continue an install that waited for the permission. */
    fun onAppVisible() {
        val file = pendingFile ?: return
        if (_state.value.phase != UpdatePhase.NeedsPermission || !app.packageManager.canRequestPackageInstalls()) return
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            val release = _state.value.available
            if (release != null && UpdateRules.matches(file, release.size, release.sha256)) install(file) else fail(UpdatePhase.Reason.MISMATCH)
        }
    }

    private fun setPhase(phase: UpdatePhase) = _state.update { it.copy(phase = phase) }

    private fun fail(reason: UpdatePhase.Reason): File? {
        setPhase(UpdatePhase.Failed(reason))
        return null
    }

    private fun clearDownloads() {
        pendingFile = null
        dir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        /** Cache subfolder shared with the FileProvider paths (res/xml/update_paths.xml). */
        const val DIR = "updates"
        const val AUTHORITY_SUFFIX = ".updates"
        const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        /** App start and the first heartbeat often coincide: one check covers both. */
        const val START_GAP_MS = 10 * 60 * 1000L
        private const val K_LAST_CHECK = "last_check"
        private const val K_NOTIFIED_CODE = "notified_code"
    }
}
