package com.paar.astra.notify

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.RemoteInput
import com.paar.astra.R
import com.paar.astra.data.ApiResult
import com.paar.astra.data.RunOutcome
import com.paar.astra.data.Sources
import com.paar.astra.device.CarState
import com.paar.astra.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handles Reply and Mark-as-read from the conversation notification (phone shade or Android
 * Auto). Not exported: only our own PendingIntents can start it. A reply becomes an assistant
 * run; Astra's answer is appended to the same conversation so the car reads it aloud.
 */
class MessagingActionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            MessagingNotificationBuilder.ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(MessagingNotificationBuilder.REMOTE_INPUT_KEY)
                    ?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    active.incrementAndGet()
                    scope.launch {
                        try {
                            handleReply(applicationContext, text)
                        } finally {
                            if (active.decrementAndGet() == 0) stopSelf(startId)
                        }
                    }
                    return START_NOT_STICKY
                }
            }
            MessagingNotificationBuilder.ACTION_MARK_AS_READ -> {
                graph.conversation.markRead()
                Notifications.cancelConversation(this)
            }
        }
        if (active.get() == 0) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        suspend fun handleReply(context: Context, text: String) {
            // Show the owner's reply right away (Android Auto expects the conversation updated).
            Notifications.postConversation(context, ConvMessage(text, System.currentTimeMillis(), fromAstra = false), alert = false)
            val inCar = CarState.inCar.value
            val outcome = context.graph.assistant.ask(
                text = text,
                source = if (inCar) Sources.ANDROID_AUTO else Sources.ANDROID,
                inCar = inCar,
            )
            val answer = when (outcome) {
                is RunOutcome.Reply -> outcome.text.ifBlank { context.getString(R.string.reply_empty) }
                is RunOutcome.Failed -> context.getString(R.string.reply_failed, outcome.error ?: "")
                RunOutcome.Cancelled -> context.getString(R.string.reply_cancelled)
                RunOutcome.TimedOut -> context.getString(R.string.reply_timeout)
                is RunOutcome.Error -> when (outcome.failure.kind) {
                    ApiResult.Kind.NotAvailable -> context.getString(R.string.err_not_available)
                    ApiResult.Kind.Unauthorized -> context.getString(R.string.err_unauthorized)
                    else -> context.getString(R.string.reply_offline)
                }
            }
            Notifications.postConversation(context, ConvMessage(answer, System.currentTimeMillis(), fromAstra = true), alert = true)
        }
    }
}
