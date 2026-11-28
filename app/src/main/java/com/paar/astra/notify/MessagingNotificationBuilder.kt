package com.paar.astra.notify

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.paar.astra.R
import com.paar.astra.ui.MainActivity

/**
 * Builds the Android Auto compatible conversation notification, following
 * developer.android.com/training/cars/communication/notification-messaging:
 * MessagingStyle + a Reply action (SEMANTIC_ACTION_REPLY, one RemoteInput, no UI) and a
 * Mark-as-read action (SEMANTIC_ACTION_MARK_AS_READ, no UI). Both actions go to a Service.
 */
object MessagingNotificationBuilder {
    const val NOTIFICATION_ID = 1001
    const val REMOTE_INPUT_KEY = "astra_reply"
    const val ACTION_REPLY = "com.paar.astra.action.REPLY"
    const val ACTION_MARK_AS_READ = "com.paar.astra.action.MARK_AS_READ"
    private const val REQUEST_REPLY = 100
    private const val REQUEST_MARK_READ = 101
    private const val REQUEST_OPEN = 102

    fun build(context: Context, messages: List<ConvMessage>, alert: Boolean): Notification {
        val owner = Person.Builder().setName(context.getString(R.string.owner_self)).setKey("owner").build()
        val astra = Person.Builder().setName(context.getString(R.string.astra_name)).setKey("astra").build()

        val style = NotificationCompat.MessagingStyle(owner).setGroupConversation(false)
        messages.forEach { m -> style.addMessage(m.text, m.at, if (m.fromAstra) astra else owner) }

        val replyIntent = Intent(context, MessagingActionService::class.java).setAction(ACTION_REPLY)
        // FLAG_MUTABLE is required so Android Auto can attach the RemoteInput text (explicit intent).
        val replyPending = PendingIntent.getService(
            context, REQUEST_REPLY, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val replyAction = NotificationCompat.Action.Builder(R.drawable.ic_reply, context.getString(R.string.action_reply), replyPending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .addRemoteInput(RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel(context.getString(R.string.reply_hint)).build())
            .build()

        val readIntent = Intent(context, MessagingActionService::class.java).setAction(ACTION_MARK_AS_READ)
        val readPending = PendingIntent.getService(
            context, REQUEST_MARK_READ, readIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val readAction = NotificationCompat.Action.Builder(R.drawable.ic_check, context.getString(R.string.action_mark_read), readPending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val open = PendingIntent.getActivity(
            context, REQUEST_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(context, Notifications.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_astra)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .addAction(replyAction)
            .addInvisibleAction(readAction)
            .setOnlyAlertOnce(!alert)
            .setAutoCancel(true)
            .build()
    }
}
