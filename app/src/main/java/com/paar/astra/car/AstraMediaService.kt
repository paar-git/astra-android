package com.paar.astra.car

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.paar.astra.R
import com.paar.astra.data.ApiResult
import com.paar.astra.data.RunOutcome
import com.paar.astra.data.Sources
import com.paar.astra.device.CarState
import com.paar.astra.graph
import com.paar.astra.notify.ConvMessage
import com.paar.astra.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future

/**
 * "Astra" in the Android Auto media launcher (officially supported media category).
 *
 * - Voice search ("play <question> on Astra") arrives as a MediaItem with a search query: the
 *   query is sent to Astra as an assistant run and her spoken reply is the audio that plays.
 * - Browsable root "Talk to Astra" lists an "update" item and her recent replies.
 * Exported because Android Auto must bind it; [onConnect] only accepts trusted controllers.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class AstraMediaService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        // The car (Android Auto) bound Astra: make sure the device link is up too, so her
        // messages reach the car and phone actions work without opening the app first.
        val s = graph.settings.current
        if (s.serviceEnabled && graph.api() != null && !com.paar.astra.device.AgentStatus.state.value.running) {
            com.paar.astra.device.AgentService.start(this)
        }
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaLibrarySession.Builder(this, player, Callback())
            .setSessionActivity(open)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private fun folder(id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build(),
        )
        .build()

    private fun playable(id: String, title: String, subtitle: String? = null, uri: Uri? = null) = MediaItem.Builder()
        .setMediaId(id)
        .apply { if (uri != null) setUri(uri) }
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(getString(R.string.astra_name))
                .setSubtitle(subtitle)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .build(),
        )
        .build()

    private fun talkChildren(): ImmutableList<MediaItem> {
        val items = mutableListOf(playable(ID_BRIEFING, getString(R.string.car_briefing_title), getString(R.string.car_briefing_subtitle)))
        graph.conversation.recentReplies().asReversed().forEach { reply ->
            items += playable("$PREFIX_REPLY${reply.at}", reply.text.take(80), getString(R.string.car_recent_reply))
        }
        return ImmutableList.copyOf(items)
    }

    /** Turns a requested item into a playable one with Astra's voice as the audio. */
    private suspend fun resolve(item: MediaItem): MediaItem {
        val query = item.requestMetadata.searchQuery
        return when {
            query != null -> ask(query.ifBlank { getString(R.string.briefing_prompt) })
            item.mediaId == ID_BRIEFING -> ask(getString(R.string.briefing_prompt))
            item.mediaId.startsWith(PREFIX_ASK) -> ask(item.mediaId.removePrefix(PREFIX_ASK))
            item.mediaId.startsWith(PREFIX_REPLY) -> {
                val at = item.mediaId.removePrefix(PREFIX_REPLY).toLongOrNull()
                val reply = graph.conversation.recentReplies().firstOrNull { it.at == at }
                speak(item.mediaId, reply?.text ?: getString(R.string.car_reply_missing), null)
            }
            else -> item
        }
    }

    private suspend fun ask(question: String): MediaItem {
        val outcome = graph.assistant.ask(question, Sources.ANDROID_AUTO, inCar = CarState.inCar.value)
        val answer = when (outcome) {
            is RunOutcome.Reply -> outcome.text.ifBlank { getString(R.string.reply_empty) }
            is RunOutcome.Failed -> getString(R.string.reply_failed, outcome.error ?: "")
            RunOutcome.Cancelled -> getString(R.string.reply_cancelled)
            RunOutcome.TimedOut -> getString(R.string.reply_timeout)
            is RunOutcome.Error -> when (outcome.failure.kind) {
                ApiResult.Kind.NotAvailable -> getString(R.string.err_not_available)
                ApiResult.Kind.Unauthorized -> getString(R.string.err_unauthorized)
                else -> getString(R.string.reply_offline)
            }
        }
        val now = System.currentTimeMillis()
        if (outcome is RunOutcome.Reply) graph.conversation.rememberReply(ConvMessage(answer, now, fromAstra = true))
        return speak("$PREFIX_ANSWER$now", answer, question)
    }

    private suspend fun speak(id: String, text: String, question: String?): MediaItem {
        val file = graph.speech.synthesize(text)
        return playable(id, text.take(80), question, file?.let { Uri.fromFile(it) })
    }

    private inner class Callback : MediaLibrarySession.Callback {

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val trusted = controller.packageName == packageName ||
                controller.packageName in TRUSTED_CONTROLLERS ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller)
            return if (trusted) super.onConnect(session, controller) else MediaSession.ConnectionResult.reject()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ID_ROOT, getString(R.string.astra_name)), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val children = when (parentId) {
                ID_ROOT -> ImmutableList.of(folder(ID_TALK, getString(R.string.car_talk_to_astra)))
                ID_TALK -> talkChildren()
                else -> ImmutableList.of()
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(children, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = when (mediaId) {
                ID_ROOT -> folder(ID_ROOT, getString(R.string.astra_name))
                ID_TALK -> folder(ID_TALK, getString(R.string.car_talk_to_astra))
                else -> talkChildren().firstOrNull { it.mediaId == mediaId }
            }
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE),
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            session.notifySearchResultChanged(browser, query, 1, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = Futures.immediateFuture(
            LibraryResult.ofItemList(
                ImmutableList.of(playable("$PREFIX_ASK$query", getString(R.string.car_ask_title, query))),
                params,
            ),
        )

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.map { resolve(it) }.toMutableList()
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // "Play Astra" with nothing queued: in the car, ask her for a short update;
            // elsewhere just replay her latest reply (never starts a run unprompted).
            val item = if (CarState.inCar.value) {
                ask(getString(R.string.briefing_prompt))
            } else {
                val last = graph.conversation.recentReplies().lastOrNull()
                speak("$PREFIX_REPLY${last?.at ?: 0}", last?.text ?: getString(R.string.car_reply_missing), null)
            }
            MediaSession.MediaItemsWithStartPosition(listOf(item), 0, C.TIME_UNSET)
        }
    }

    private companion object {
        const val ID_ROOT = "root"
        const val ID_TALK = "talk"
        const val ID_BRIEFING = "briefing"
        const val PREFIX_REPLY = "reply:"
        const val PREFIX_ASK = "ask:"
        const val PREFIX_ANSWER = "answer:"

        /** Android Auto, system UI and Google voice controllers that may browse/control Astra. */
        val TRUSTED_CONTROLLERS = setOf(
            "com.google.android.projection.gearhead",
            "com.android.systemui",
            "com.google.android.googlequicksearchbox",
            "com.google.android.carassistant",
            "com.google.android.apps.automotive.templates.host",
        )
    }
}
